package com.loakraken.character.presentation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.loakraken.CharacterTestFixture;
import com.loakraken.TestcontainersConfiguration;
import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** 캐릭터 캐시 메모가 꺼지면 읽을 때마다 새 객체라 검색 응답을 다시 쓰지 않고(새 객체로 놓침), 응답은 그대로다. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "character.snapshot-memo.enabled=false")
class SearchResponseReuseMemoOffIntegrationTest {
  private static final String NAME = "응답재사용메모꺼짐";
  @LocalServerPort int port;
  @Autowired StringRedisTemplate redis;
  @Autowired MeterRegistry registry;
  @MockitoBean CharacterDetailsPort details;

  @AfterEach
  void 정리() {
    redis.delete("character:v11:" + NAME + ":armory");
  }

  @Test
  void 메모가_꺼지면_다시_쓰지_않고_응답은_같다() throws Exception {
    var profile =
        new CharacterProfile(
            NAME, "루페온", "바드", 70, new BigDecimal("1700"), null, 300, null, null, null, List.of());
    var loadout = new CharacterLoadout(List.of(), null, null, null, null, null);
    when(details.fetchArmory(NAME))
        .thenReturn(
            new FetchedCharacter(CharacterTestFixture.details(profile, loadout, null), "{}", "[]"));
    var bodies = new java.util.ArrayList<String>();
    for (int i = 0; i < 3; i++) {
      var response = get();
      assertThat(response.statusCode()).isEqualTo(200);
      bodies.add(response.body());
    }
    assertThat(bodies.get(1)).isEqualTo(bodies.get(0)).isEqualTo(bodies.get(2));
    assertThat(count("hit", "none")).isZero();
    assertThat(count("miss", "absent")).isEqualTo(1);
    assertThat(count("miss", "new_object")).isEqualTo(2);
  }

  private double count(String outcome, String reason) {
    var counter =
        registry
            .find("loakraken.character.search_response_reuse")
            .tag("outcome", outcome)
            .tag("reason", reason)
            .counter();
    return counter == null ? 0 : counter.count();
  }

  private HttpResponse<String> get() throws Exception {
    var path =
        "/api/v1/characters/search?includeSiblings=false&characterName="
            + URLEncoder.encode(NAME, StandardCharsets.UTF_8);
    try (var client = HttpClient.newHttpClient()) {
      return client.send(
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
    }
  }
}
