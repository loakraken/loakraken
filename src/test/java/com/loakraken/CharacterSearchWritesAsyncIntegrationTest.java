package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 검색 쓰기 스위치 on(character.search-writes-async=on): 응답 뒤 작업자가 관측 이력을 먼저 쓰고 카드를 쓴다. 카드 쓰기는 캐릭터 행이 없으면
 * 조용히 건너뛰므로, 효율 관측 시각이 채워졌다는 것은 이력(캐릭터 행)이 카드보다 먼저 쓰였다는 뜻이다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "character.search-writes-async=on")
class CharacterSearchWritesAsyncIntegrationTest {
  private static final String NAME = "비동기쓰기캐릭터";
  @LocalServerPort private int port;
  @Autowired private StringRedisTemplate redis;
  @Autowired private JdbcClient jdbc;
  @MockitoBean private CharacterDetailsPort detailsPort;

  @BeforeEach
  @AfterEach
  void 정리() {
    redis.delete("character:v11:" + NAME + ":armory");
    redis.delete("character:v1:" + NAME + ":missing");
    jdbc.sql(
            "DELETE FROM character_title_observation WHERE character_id IN (SELECT character_id FROM characters WHERE character_name = :name)")
        .param("name", NAME)
        .update();
    jdbc.sql(
            "DELETE FROM character_observation WHERE character_id IN (SELECT character_id FROM characters WHERE character_name = :name)")
        .param("name", NAME)
        .update();
    jdbc.sql("DELETE FROM characters WHERE character_name = :name").param("name", NAME).update();
  }

  @Test
  void 원정대_제외_검색은_응답_뒤_작업자가_관측_이력을_쓰고_그_행에_카드를_쓴다() throws Exception {
    when(detailsPort.fetchArmory(NAME)).thenReturn(fetched());
    var path = "/api/v1/characters/search?includeSiblings=false&characterName=" + encode(NAME);
    assertThat(request(path).statusCode()).isEqualTo(200);
    assertThat(request(path).statusCode()).isEqualTo(200);
    long deadline = System.nanoTime() + 10_000_000_000L;
    while (cardObserved() == 0 && System.nanoTime() < deadline) Thread.sleep(50);
    assertThat(cardObserved()).isEqualTo(1);
    // 두 번째 요청은 캐시 적중이라 관측 점은 하나다.
    assertThat(
            jdbc.sql(
                    "SELECT COUNT(*) FROM character_observation o JOIN characters c ON c.character_id = o.character_id WHERE c.character_name = :name")
                .param("name", NAME)
                .query(Long.class)
                .single())
        .isEqualTo(1);
  }

  private long cardObserved() {
    return jdbc.sql(
            "SELECT COUNT(*) FROM characters WHERE character_name = :name AND efficiency_observed_at IS NOT NULL")
        .param("name", NAME)
        .query(Long.class)
        .single();
  }

  private FetchedCharacter fetched() {
    var profile =
        new CharacterProfile(
            NAME,
            "루페온",
            "바드",
            70,
            new BigDecimal("1700.5"),
            new BigDecimal("12345"),
            300,
            null,
            null,
            null,
            List.of());
    var loadout =
        new CharacterLoadout(
            List.of(new CharacterLoadout.Equipment("무기", "테스트 무기", "icon", "고대", null)),
            null,
            null,
            null,
            null,
            null);
    return new FetchedCharacter(
        com.loakraken.CharacterTestFixture.details(profile, loadout, null), "{}", null);
  }

  private String encode(String text) {
    return URLEncoder.encode(text, StandardCharsets.UTF_8);
  }

  private HttpResponse<String> request(String path) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      return client.send(
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
    }
  }
}
