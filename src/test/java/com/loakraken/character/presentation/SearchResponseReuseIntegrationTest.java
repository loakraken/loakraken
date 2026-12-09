package com.loakraken.character.presentation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.CharacterTestFixture;
import com.loakraken.TestcontainersConfiguration;
import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.CharacterViewService;
import com.loakraken.character.application.CombatPowerGuard;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검색 응답 다시 쓰기(PM 총괄 12-09 (B))의 HTTP 응답 전체가 다시 쓰지 않을 때와 같은지: 고정 자료 전부(점수 고정 자료 19벌, 장비 원문 5벌, 관대하게
 * 읽은 판정으로 막힌 1벌)에서 상태·헤더(Content-Type·길이·나눠 보내기·압축)·본문 바이트가 같다. 첫 요청(새로 만듦)과 두 번째 요청(다시 씀) 모두, 압축
 * 요청과 아닌 요청 모두.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SearchResponseReuseIntegrationTest {
  private static final JsonMapper MAPPER = new JsonMapper();
  private static final String PREFIX = "응답재사용";
  private static final String REQUEST_ID = "reuse-test-0001";

  /** 점수 고정 자료 전부(딜러·서포터, 표본 A·B). */
  private static final List<String> IDS =
      List.of(
          "g01", "g02", "g03", "g04", "g05", "g06", "g07", "l01", "l02", "l03", "l04", "l05", "l06",
          "l07", "m01", "m02", "m03", "m04", "m05");

  /** 장비 원문 고정 자료(공식 응답 모양). */
  private static final List<String> RAWS =
      List.of(
          "fixtures/armory-guard-full.json",
          "combat-power/avatar-grade-high-20261129.json",
          "combat-power/avatar-grade-real-20261129.json",
          "combat-power/avatar-grade-mid-20261129.json",
          "combat-power/avatar-grade-no-armguard-20261129.json");

  @LocalServerPort int port;
  @Autowired StringRedisTemplate redis;
  @Autowired MeterRegistry registry;
  @MockitoBean CharacterDetailsPort details;
  @MockitoSpyBean SearchResponseReuse reuse;
  @MockitoSpyBean CharacterViewService views;
  @Autowired RequestMappingHandlerAdapter adapter;

  @AfterEach
  void 정리() {
    var keys = redis.keys("character:v11:" + PREFIX + "*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  @Test
  void 고정_자료_전부에서_다시_쓴_응답이_새로_만든_응답과_HTTP_전체가_같다() throws Exception {
    var characters = characters();
    for (var entry : characters.entrySet())
      when(details.fetchArmory(entry.getKey())).thenReturn(entry.getValue());

    // 기준: 다시 쓰기를 건너뛴 응답(변환기가 본문을 직렬화). 첫 요청으로 캐릭터 캐시를 채운 뒤 메모 값으로 다시 받는다.
    doReturn(null).when(reuse).reuse(anyString(), any(), anyBoolean(), anyBoolean(), any());
    doAnswer(invocation -> invocation.getArgument(4))
        .when(reuse)
        .keep(anyString(), any(), anyBoolean(), anyBoolean(), any(), any());
    var expected = new LinkedHashMap<String, List<Snapshot>>();
    for (var name : characters.keySet()) {
      get(name, false);
      expected.put(name, List.of(get(name, false), get(name, true)));
    }
    reset(reuse);
    double hitsBefore = count("hit", "none");
    double absentBefore = count("miss", "absent");

    // 다시 쓰기 켬: 첫 요청은 새로 만들어 들고(그 바이트로 쓰고), 다음 요청부터 다시 쓴다.
    int blocked = 0;
    for (var name : characters.keySet()) {
      var want = expected.get(name);
      var first = get(name, false);
      var second = get(name, false);
      var gzip = get(name, true);
      assertThat(first.status()).as(name).isEqualTo(200);
      first.assertSameAs(want.get(0), name + " 첫 요청");
      second.assertSameAs(want.get(0), name + " 다시 씀");
      gzip.assertSameAs(want.get(1), name + " 다시 씀(압축)");
      assertThat(gzip.headers()).as(name).containsEntry("content-encoding", List.of("gzip"));
      if (name.endsWith("막힘")) {
        assertThat(new String(second.body(), StandardCharsets.UTF_8))
            .contains(CombatPowerGuard.code());
        blocked++;
      }
    }
    assertThat(blocked).isEqualTo(1);
    int n = characters.size();
    assertThat(count("miss", "absent") - absentBefore).isEqualTo(n);
    assertThat(count("hit", "none") - hitsBefore).isEqualTo(2.0 * n);
    // 다시 써도 조회수는 요청마다 센다(기준 3번 + 켬 3번).
    for (var entry : characters.entrySet())
      verify(views, times(6))
          .record(entry.getKey(), entry.getValue().details().profile().serverName());
  }

  @Test
  void 새로_받아_채운_다음_두_번째_검색부터_다시_쓴다() throws Exception {
    // 채운 요청이 저장한 글을 푼 값(메모에 든 객체)으로 답하므로 두 번째 검색이 같은 객체를 받는다(계산 검증 #1478 1회차: 예전엔 세 번째부터 맞음).
    var name = PREFIX + "채움";
    when(details.fetchArmory(name))
        .thenReturn(
            character(
                name,
                new CharacterLoadout(List.of(), null, null, null, null, null),
                null,
                null,
                null));
    double hits = count("hit", "none");
    double absent = count("miss", "absent");
    double fresh = count("miss", "new_object");
    var first = get(name, false);
    var second = get(name, false);
    assertThat(first.status()).isEqualTo(200);
    second.assertSameAs(first, "채운 다음 두 번째 검색");
    assertThat(count("miss", "absent") - absent).isEqualTo(1);
    assertThat(count("hit", "none") - hits).isEqualTo(1);
    assertThat(count("miss", "new_object") - fresh).isZero();
  }

  @Test
  void 바이트는_JSON_변환기와_같은_JsonMapper로_만든다() {
    // 지금 앱 설정은 쓰기 쪽이 기본값과 같아 다른 JsonMapper로 만들어도 바이트가 같다. 변환기와 같은 것을 쓰는지를 따로 묶어 둔다.
    var converter =
        adapter.getMessageConverters().stream()
            .filter(c -> c instanceof JacksonJsonHttpMessageConverter)
            .map(c -> ((JacksonJsonHttpMessageConverter) c).getMapper())
            .findFirst()
            .orElseThrow();
    assertThat(ReflectionTestUtils.getField(reuse, "mapper")).isSameAs(converter);
  }

  @Test
  void 원정대_검색은_다시_쓰지_않는다() throws Exception {
    var name = PREFIX + "원정대";
    when(details.fetch(name))
        .thenReturn(
            character(
                name,
                new CharacterLoadout(List.of(), null, null, null, null, null),
                null,
                null,
                List.of()));
    for (int i = 0; i < 2; i++) {
      var response =
          send(
              "/api/v1/characters/search?includeSiblings=true&characterName=" + encode(name),
              false);
      assertThat(response.status()).isEqualTo(200);
    }
    verify(reuse, never()).reuse(anyString(), any(), anyBoolean(), anyBoolean(), any());
  }

  private Map<String, FetchedCharacter> characters() throws Exception {
    var docs = new LinkedHashMap<String, JsonNode>();
    for (var id : IDS)
      docs.put(
          id,
          MAPPER.readTree(
              new ClassPathResource("kraken-score/" + id + ".json")
                  .getContentAsString(StandardCharsets.UTF_8)));
    for (var file : RAWS)
      docs.put(
          file.substring(file.lastIndexOf('/') + 1, file.length() - ".json".length()),
          MAPPER
              .createObjectNode()
              .set(
                  "raw",
                  MAPPER.readTree(
                      new ClassPathResource(file).getContentAsString(StandardCharsets.UTF_8))));
    var out = new LinkedHashMap<String, FetchedCharacter>();
    int i = 0;
    for (var doc : docs.values()) {
      var raw = doc.path("raw");
      JsonNode input;
      CharacterLoadout loadout;
      if (raw.isMissingNode()) {
        input = doc.path("input");
        loadout = new CharacterLoadout(List.of(), null, null, null, null, null);
      } else {
        input = KrakenScoreInputMapper.from(raw);
        loadout = ArmoryRawFixtures.loadout(raw);
      }
      var name = PREFIX + String.format("%02d", i++);
      out.put(name, character(name, loadout, input, null, null));
      // 장비 원문 첫 벌은 관대하게 읽은 판정으로 한 번 더: 막기 스위치와 상관없이 카드가 막힌 응답.
      if (i == IDS.size() + 1)
        out.put(
            PREFIX + "막힘",
            character(PREFIX + "막힘", loadout, input, List.of(CombatPowerGuard.DEGRADED), null));
    }
    return out;
  }

  /** siblings가 null이면 원정대 없는 결과(장비 검색), 아니면 원정대 포함 결과. */
  private static FetchedCharacter character(
      String name,
      CharacterLoadout loadout,
      JsonNode input,
      List<String> verdict,
      List<com.loakraken.character.domain.CharacterSibling> siblings) {
    var profile =
        new CharacterProfile(
            name, "루페온", "바드", 70, new BigDecimal("1700"), null, 300, null, null, null, List.of());
    return new FetchedCharacter(
        CharacterTestFixture.details(profile, loadout, siblings), "{}", "[]", input, verdict);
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

  private Snapshot get(String name, boolean gzip) throws Exception {
    return send(
        "/api/v1/characters/search?includeSiblings=false&characterName=" + encode(name), gzip);
  }

  private Snapshot send(String path, boolean gzip) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("X-Request-Id", REQUEST_ID)
            .GET();
    if (gzip) request.header("Accept-Encoding", "gzip");
    try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
      var response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
      var headers = new TreeMap<String, List<String>>();
      // Date만 요청마다 다르다(요청 ID는 같은 값을 보낸다).
      response
          .headers()
          .map()
          .forEach(
              (k, v) -> {
                if (!k.equalsIgnoreCase("date")) headers.put(k.toLowerCase(), v);
              });
      var body = response.body();
      if (headers.getOrDefault("content-encoding", List.of()).contains("gzip"))
        body = new GZIPInputStream(new ByteArrayInputStream(body)).readAllBytes();
      return new Snapshot(response.statusCode(), headers, body);
    }
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  /** 상태·헤더(Date 뺌)·본문(압축이면 푼 바이트). */
  record Snapshot(int status, Map<String, List<String>> headers, byte[] body) {
    void assertSameAs(Snapshot expected, String what) {
      assertThat(status).as(what + " 상태").isEqualTo(expected.status());
      assertThat(headers).as(what + " 헤더").isEqualTo(expected.headers());
      assertThat(new String(body, StandardCharsets.UTF_8))
          .as(what + " 본문")
          .isEqualTo(new String(expected.body(), StandardCharsets.UTF_8));
      assertThat(body).as(what + " 본문 바이트").isEqualTo(expected.body());
    }
  }
}
