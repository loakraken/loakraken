package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import com.loakraken.market.application.AvatarPrice;
import com.loakraken.market.application.MarketAuctionService;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 스펙업 아바타 등급 줄(PM 총괄 12-04). 부위마다 지금 등급(툴팁 주스탯 %)보다 높은 영웅·전설을 목표로 한 줄씩이고, 전투력은 시뮬레이터 AVATAR_GRADE와
 * 같은 값이다. 비용은 미확정이라 효율 순위 밖이고 추천 순서·목표 경로에는 없다. 공식 응답 모양의 원문(네 부위 전설)에서 상의를 영웅으로, 머리 안쪽 아바타를 빼
 * 덧입기(0%)만 남긴다. 공식 호출 0.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spec-up.enabled=true",
      "combat-power-sim.enabled=true",
      "combat-power-sim.avatar-grade.enabled=true",
      "spec-up.avatar-grade.enabled=true"
    })
class SpecUpAvatarGradeRowsIntegrationTest {
  private static final String SERVER = "아바타줄서버";
  private static final String NAME = "아바타줄";
  private static final String HEAD = "머리 아바타";
  private static final String TOP = "상의 아바타";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired ConfigurableEnvironment environment;
  @Autowired com.loakraken.specup.application.SpecUpService specUp;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;
  // 거래소 공식 검색(아바타 시세 채우기가 쓰는 길). 요청 경로는 부르지 않는다.
  @MockitoBean com.loakraken.market.application.MarketPricesPort marketPrices;
  @Autowired com.loakraken.market.application.AvatarPriceStorePort avatarStore;
  private String className;

  private final JsonMapper mapper = new JsonMapper();

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    var keys = redis.keys("*아바타줄*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
    var avatarKeys = redis.keys("market:avatar-price:*");
    if (avatarKeys != null && !avatarKeys.isEmpty()) redis.delete(avatarKeys);
  }

  @Test
  void 부위마다_더_높은_등급_줄을_내고_전투력은_시뮬레이터와_같으며_비용은_저장된_아바타_시세다() throws Exception {
    search();
    // 예열이 채운 칸(시험이 직접 넣음): 상의 전설 70,000(방금), 머리 영웅 매물 없음. 머리 전설은 없음 → PENDING + 원함.
    var now = java.time.Instant.now();
    var topLegendary =
        new AvatarPrice.Key(className, AvatarPrice.Part.TOP, AvatarPrice.Grade.LEGENDARY);
    var headHero = new AvatarPrice.Key(className, AvatarPrice.Part.HEAD, AvatarPrice.Grade.HERO);
    var headLegendary =
        new AvatarPrice.Key(className, AvatarPrice.Part.HEAD, AvatarPrice.Grade.LEGENDARY);
    avatarStore.save(
        topLegendary, new AvatarPrice.Entry(70_000L, now), java.time.Duration.ofHours(7));
    avatarStore.save(headHero, new AvatarPrice.Entry(null, now), java.time.Duration.ofHours(7));
    org.mockito.Mockito.clearInvocations(marketPrices);
    var candidates = guide().path("candidates");
    var avatars = new ArrayList<JsonNode>();
    int lastPriced = -1;
    int firstAvatar = Integer.MAX_VALUE;
    for (int i = 0; i < candidates.size(); i++) {
      var candidate = candidates.get(i);
      if (!candidate.path("combatPowerPer10kGold").isNull()) lastPriced = i;
      if (!"AVATAR_GRADE".equals(candidate.path("kind").asString())) {
        // 아바타가 아닌 줄의 변경에는 새 필드(part)가 없다(예전 응답 글과 같음).
        assertThat(candidate.path("change").has("part")).as(candidate.toString()).isFalse();
        continue;
      }
      avatars.add(candidate);
      firstAvatar = Math.min(firstAvatar, i);
    }
    // 상의 영웅 → 전설 한 줄, 머리 덧입기만(0%) → 영웅·전설 두 줄. 전설인 무기·하의는 줄이 없다.
    assertThat(avatars)
        .extracting(row -> row.path("id").asString())
        .containsExactlyInAnyOrder(
            "AVATAR_GRADE:TOP:LEGENDARY", "AVATAR_GRADE:HEAD:HERO", "AVATAR_GRADE:HEAD:LEGENDARY");
    var expected =
        Map.of(
            "AVATAR_GRADE:TOP:LEGENDARY", List.of(TOP, "영웅", "전설", "TOP", "LEGENDARY"),
            "AVATAR_GRADE:HEAD:HERO", List.of(HEAD, "없음", "영웅", "HEAD", "HERO"),
            "AVATAR_GRADE:HEAD:LEGENDARY", List.of(HEAD, "없음", "전설", "HEAD", "LEGENDARY"));
    for (var row : avatars) {
      var id = row.path("id").asString();
      var want = expected.get(id);
      assertThat(row.path("target").asString()).as(id).isEqualTo(want.get(0));
      assertThat(row.path("from").asString()).as(id).isEqualTo(want.get(1));
      assertThat(row.path("to").asString()).as(id).isEqualTo(want.get(2));
      assertThat(row.at("/change/kind").asString()).as(id).isEqualTo("AVATAR_GRADE");
      assertThat(row.at("/change/part").asString()).as(id).isEqualTo(want.get(3));
      assertThat(row.at("/change/grade").asString()).as(id).isEqualTo(want.get(4));
      assertThat(row.path("status").asString()).as(id).isEqualTo("OK");
      assertThat(row.at("/cost/basis").asString()).as(id).contains("아바타").isNotBlank();
      switch (id) {
        case "AVATAR_GRADE:TOP:LEGENDARY" -> {
          assertThat(row.at("/cost/code").asString()).isEqualTo("AVATAR_BUY");
          assertThat(row.at("/cost/status").asString()).isEqualTo("OK");
          assertThat(row.at("/cost/amount").asLong()).isEqualTo(70_000L);
          assertThat(row.at("/cost/basis").asString()).contains("빼지 않아");
          assertThat(row.path("combatPowerPer10kGold").isNull()).isFalse();
        }
        case "AVATAR_GRADE:HEAD:HERO" -> {
          assertThat(row.at("/cost/code").asString()).isEqualTo("AVATAR_NO_LISTING");
          assertThat(row.at("/cost/status").asString()).isEqualTo("UNKNOWN");
          assertThat(row.at("/cost/amount").isNull()).isTrue();
          assertThat(row.path("combatPowerPer10kGold").isNull()).isTrue();
        }
        default -> {
          assertThat(row.at("/cost/code").asString()).as(id).isEqualTo("PRICE_PENDING");
          assertThat(row.at("/cost/status").asString()).as(id).isEqualTo("PENDING");
          assertThat(row.at("/cost/amount").isNull()).as(id).isTrue();
          assertThat(row.path("combatPowerPer10kGold").isNull()).as(id).isTrue();
        }
      }
      // 전투력은 같은 부위·등급의 시뮬레이터 변경과 같다(계산 검증이 볼 값).
      var simulated =
          data(
              simulate(
                  "[{\"kind\":\"AVATAR_GRADE\",\"part\":\""
                      + want.get(3)
                      + "\",\"grade\":\""
                      + want.get(4)
                      + "\"}]"));
      assertThat(simulated.path("partial").asBoolean()).as(simulated.toString()).isFalse();
      assertThat(row.path("deltaCombatPower").decimalValue())
          .as(id)
          .isEqualByComparingTo(simulated.path("delta").decimalValue())
          .isPositive();
    }
    // 같은 부위에서 전설이 영웅보다 크다.
    assertThat(delta(avatars, "AVATAR_GRADE:HEAD:LEGENDARY"))
        .isGreaterThan(delta(avatars, "AVATAR_GRADE:HEAD:HERO"));
    // 시세가 있는 아바타 줄은 효율 순위에 들고(효율 있는 줄 사이), 비용 모름·대기 줄은 그 뒤.
    int pricedAvatar = -1;
    int unpricedAvatar = Integer.MAX_VALUE;
    for (int i = 0; i < candidates.size(); i++) {
      var id = candidates.get(i).path("id").asString();
      if ("AVATAR_GRADE:TOP:LEGENDARY".equals(id)) pricedAvatar = i;
      else if (id.startsWith("AVATAR_GRADE:")) unpricedAvatar = Math.min(unpricedAvatar, i);
    }
    assertThat(pricedAvatar).isBetween(0, lastPriced);
    assertThat(unpricedAvatar).isGreaterThan(lastPriced);
    assertThat(firstAvatar).isLessThanOrEqualTo(pricedAvatar);
    // 값이 없던 칸만 원함으로 남는다(요청 경로는 공식 검색을 부르지 않음).
    assertThat(avatarStore.wantedSince(now.minusSeconds(60)))
        .extracting(want -> want.key().id())
        .containsExactly(headLegendary.id());
    org.mockito.Mockito.verifyNoInteractions(marketPrices);

    // 줄 상세(웹 카드)도 200이고 목록과 같은 Δ.
    for (var row : avatars) {
      var id = row.path("id").asString();
      var detail =
          data(
              get(
                  "/api/v1/characters/spec-up/candidates/"
                      + encode(id)
                      + "?characterName="
                      + encode(NAME)));
      assertThat(detail.at("/candidate/id").asString()).isEqualTo(id);
      assertThat(detail.at("/candidate/deltaCombatPower").decimalValue())
          .isEqualByComparingTo(row.path("deltaCombatPower").decimalValue());
    }

    // 목록에만: 추천 순서(세 기준)의 단계에 아바타가 없다.
    for (var sort : List.of("EFFICIENCY", "DELTA", "KRAKEN")) {
      var path =
          data(
              get(
                  "/api/v1/characters/spec-up/path?sort="
                      + sort
                      + "&limit=30&characterName="
                      + encode(NAME)));
      assertThat(path.toString()).as(sort).doesNotContain("AVATAR_GRADE");
    }
  }

  @Test
  void 스위치가_꺼지면_아바타_줄이_없다() throws Exception {
    search();
    var off = new MapPropertySource("avatar-off", Map.of("spec-up.avatar-grade.enabled", "false"));
    environment.getPropertySources().addFirst(off);
    specUp.rebindSwitchesForTest();
    try {
      var candidates = guide().path("candidates");
      assertThat(candidates.isEmpty()).isFalse();
      assertThat(candidates.toString()).doesNotContain("AVATAR_GRADE");
    } finally {
      environment.getPropertySources().remove("avatar-off");
      specUp.rebindSwitchesForTest();
    }
    // 다시 켜면 캐시된 꺼진 목록을 주지 않는다(목록 캐시 키에 스위치가 든다).
    assertThat(guide().path("candidates").toString()).contains("AVATAR_GRADE:TOP:LEGENDARY");
  }

  private static BigDecimal delta(List<JsonNode> rows, String id) {
    return rows.stream()
        .filter(row -> id.equals(row.path("id").asString()))
        .findFirst()
        .orElseThrow()
        .path("deltaCombatPower")
        .decimalValue();
  }

  /** 공식 응답 모양 원문(네 부위 전설, 겉 영웅은 덧입기)에서 상의를 영웅으로, 머리 안쪽 아바타를 뺀다. */
  private void search() throws Exception {
    var raw =
        mapper.readTree(
            new ClassPathResource("combat-power/avatar-grade-real-20261129.json")
                .getContentAsString(StandardCharsets.UTF_8));
    var avatars = (ArrayNode) raw.path("ArmoryAvatars");
    for (int i = avatars.size() - 1; i >= 0; i--) {
      var item = (ObjectNode) avatars.get(i);
      if (!item.path("IsInner").asBoolean()) continue;
      if (HEAD.equals(item.path("Type").asString())) avatars.remove(i);
      else if (TOP.equals(item.path("Type").asString()))
        item.put("Tooltip", item.path("Tooltip").asString().replace("+2.00%", "+1.00%"));
    }
    when(auctions.cachedGems()).thenReturn(List.of());
    className = raw.at("/ArmoryProfile/CharacterClassName").asString();
    // 아바타 칸 키는 공식 직업 목록 안의 값만 쓴다(이 원문의 직업이 목록 안인지 먼저 본다).
    assertThat(AvatarPrice.CLASSES).contains(className);
    var profile =
        new CharacterProfile(
            NAME,
            SERVER,
            className,
            70,
            new BigDecimal("1770.00"),
            new BigDecimal(raw.at("/ArmoryProfile/CombatPower").asString().replace(",", "")),
            null,
            null,
            null,
            null,
            stats(raw));
    var details = CharacterTestFixture.details(profile, ArmoryRawFixtures.loadout(raw), List.of());
    when(detailsPort.fetch(anyString()))
        .thenReturn(new FetchedCharacter(details, "{}", "[]", KrakenScoreInputMapper.from(raw)));
    var response = get("/api/v1/characters/search?characterName=" + encode(NAME));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    var grades = mapper.readTree(response.body()).at("/data/avatarGrades");
    assertThat(grades.get(1).path("grade").asString()).as(grades.toString()).isEqualTo("NONE");
    assertThat(grades.get(2).path("grade").asString()).as(grades.toString()).isEqualTo("HERO");
  }

  /** 원문 프로필 특성(글꼴 태그는 수집 경로처럼 뗀다, SimulateAvatarGradeIntegrationTest와 같음). */
  private static List<CharacterProfile.Stat> stats(JsonNode raw) {
    var stats = new ArrayList<CharacterProfile.Stat>();
    for (var stat : raw.path("ArmoryProfile").path("Stats")) {
      var tooltip = new ArrayList<String>();
      for (var line : stat.path("Tooltip")) tooltip.add(line.asString().replaceAll("<[^>]*>", ""));
      if ("공격력".equals(stat.path("Type").asString()) && tooltip.isEmpty())
        tooltip.add("힘, 민첩, 지능과 무기 공격력을 기반으로 증가한 기본 공격력은 180000 입니다.");
      stats.add(
          new CharacterProfile.Stat(
              stat.path("Type").asString(), stat.path("Value").asString(), tooltip));
    }
    return stats;
  }

  private JsonNode guide() throws Exception {
    return data(
        get("/api/v1/characters/spec-up?sort=EFFICIENCY&limit=200&characterName=" + encode(NAME)));
  }

  private JsonNode data(HttpResponse<String> response) throws Exception {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    SiteNames.assertAbsent(response.body());
    return mapper.readTree(response.body()).path("data");
  }

  private HttpResponse<String> get(String pathAndQuery) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> simulate(String changes) throws Exception {
    var body = "{\"characterName\": \"" + NAME + "\", \"changes\": " + changes + "}";
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(
                    URI.create(
                        "http://localhost:" + port + "/api/v1/characters/combat-power/simulate"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
