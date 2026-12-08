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
import com.loakraken.market.application.AvatarPriceStorePort;
import com.loakraken.market.application.MarketAuctionService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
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
 * 스펙업 아바타 등급 줄의 Δ크라켄 점수(PM 총괄·계산 검증 12-04). 점수 입력의 아바타 % 합을 그 부위의 (목표 − 지금)만큼 바꿔 다시 잰다. 시세가 있는
 * 줄(AVATAR_BUY)은 KRAKEN ① 10만 골드당 순위에 들고, 시세가 없는 줄은 꼬리(②)다(F1). 아바타 줄을 넣어도 다른 줄의 상대 순서는 그대로다. 점수
 * 입력과 시뮬레이터가 지금 %를 다르게 읽으면(덧입기만 있는 부위) Δ 없이 이유를 준다. 공식 호출 0.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spec-up.enabled=true",
      "kraken-score.enabled=true",
      "combat-power-sim.enabled=true",
      "combat-power-sim.avatar-grade.enabled=true",
      "spec-up.avatar-grade.enabled=true"
    })
class SpecUpAvatarGradeKrakenIntegrationTest {
  private static final String SERVER = "아바타점수서버";
  private static final String NAME = "아바타점수";
  private static final String HEAD = "머리 아바타";
  private static final String TOP = "상의 아바타";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired ConfigurableEnvironment environment;
  @Autowired com.loakraken.specup.application.SpecUpService specUp;
  @Autowired AvatarPriceStorePort avatarStore;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;
  @MockitoBean com.loakraken.market.application.MarketPricesPort marketPrices;

  private final JsonMapper mapper = new JsonMapper();
  private String className;

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    for (var pattern : List.of("*아바타점수*", "market:avatar-price:*", "spec-up*")) {
      var keys = redis.keys(pattern);
      if (keys != null && !keys.isEmpty()) redis.delete(keys);
    }
  }

  @Test
  void 시세_있는_줄은_10만_골드당_순위에_들고_없는_줄은_꼬리이며_다른_줄_순서는_그대로다() throws Exception {
    // 상의 안쪽 영웅 1%, 머리 안쪽 희귀 0.5%: 점수 입력과 시뮬레이터가 같은 합(5.5%)을 읽는다.
    search(
        avatars -> {
          inner(avatars, TOP).put("Tooltip", tooltip(avatars, TOP).replace("+2.00%", "+1.00%"));
          inner(avatars, HEAD).put("Tooltip", tooltip(avatars, HEAD).replace("+2.00%", "+0.50%"));
        });
    var now = Instant.now();
    price(AvatarPrice.Part.TOP, AvatarPrice.Grade.LEGENDARY, 70_000L, now);
    price(AvatarPrice.Part.HEAD, AvatarPrice.Grade.HERO, 8_000L, now);
    // 머리 전설은 시세 없음 → PENDING.
    var on = guide("KRAKEN").path("candidates");
    var rows = new HashMap<String, JsonNode>();
    for (var row : on)
      if (row.path("id").asString().startsWith("AVATAR_GRADE:"))
        rows.put(row.path("id").asString(), row);
    assertThat(rows.keySet())
        .containsExactlyInAnyOrder(
            "AVATAR_GRADE:TOP:LEGENDARY", "AVATAR_GRADE:HEAD:HERO", "AVATAR_GRADE:HEAD:LEGENDARY");
    for (var row : rows.values()) {
      var id = row.path("id").asString();
      assertThat(row.path("deltaKrakenScore").isNull()).as(id).isFalse();
      assertThat(row.path("deltaKrakenScore").decimalValue()).as(id).isPositive();
      assertThat(
              row.path("krakenScoreReasonCode").isNull()
                  || row.path("krakenScoreReasonCode").isMissingNode())
          .as(id)
          .isTrue();
    }
    // 같은 부위에서 전설이 영웅보다 크다.
    assertThat(rows.get("AVATAR_GRADE:HEAD:LEGENDARY").path("deltaKrakenScore").decimalValue())
        .isGreaterThan(rows.get("AVATAR_GRADE:HEAD:HERO").path("deltaKrakenScore").decimalValue());
    // 시세 있는 줄: 10만 골드당 = Δ ÷ 비용 × 100,000(①). 시세 없는 줄은 10만 골드당 없음(②, 꼬리).
    for (var id : List.of("AVATAR_GRADE:TOP:LEGENDARY", "AVATAR_GRADE:HEAD:HERO")) {
      var row = rows.get(id);
      assertThat(row.at("/cost/code").asString()).isEqualTo("AVATAR_BUY");
      var per100k = row.path("krakenScorePer100kGold");
      assertThat(per100k.isNull()).as(id).isFalse();
      var expected =
          row.path("deltaKrakenScore")
              .decimalValue()
              .multiply(BigDecimal.valueOf(100_000))
              .divide(BigDecimal.valueOf(row.at("/cost/amount").asLong()), 2, RoundingMode.HALF_UP);
      // 응답의 Δ는 소수 둘째 자리로 반올림한 값이고 10만 골드당은 반올림 전 Δ로 낸다: 차이는 0.005 × 100,000 ÷ 비용 안(+ 반올림 0.01).
      var tolerance =
          BigDecimal.valueOf(500)
              .divide(BigDecimal.valueOf(row.at("/cost/amount").asLong()), 4, RoundingMode.UP)
              .add(new BigDecimal("0.01"));
      assertThat(per100k.decimalValue().subtract(expected).abs())
          .as(id + " " + per100k)
          .isLessThanOrEqualTo(tolerance);
    }
    var pending = rows.get("AVATAR_GRADE:HEAD:LEGENDARY");
    assertThat(pending.at("/cost/code").asString()).isEqualTo("PRICE_PENDING");
    assertThat(pending.path("krakenScorePer100kGold").isNull()).isTrue();
    // F1: 순위(10만 골드당 있음)는 꼬리보다 앞이고, 시세 없는 아바타 줄은 순위 줄 뒤다.
    int lastRanked = -1;
    int pendingAt = -1;
    for (int i = 0; i < on.size(); i++) {
      if (!on.get(i).path("krakenScorePer100kGold").isNull()) lastRanked = i;
      if ("AVATAR_GRADE:HEAD:LEGENDARY".equals(on.get(i).path("id").asString())) pendingAt = i;
    }
    assertThat(pendingAt).isGreaterThan(lastRanked);
    for (var id : List.of("AVATAR_GRADE:TOP:LEGENDARY", "AVATAR_GRADE:HEAD:HERO"))
      assertThat(indexOf(on, id)).isLessThanOrEqualTo(lastRanked);
    int totalOn = guide("KRAKEN").path("total").asInt();

    // 아바타 줄을 끄면 다른 줄의 상대 순서가 같고, 순위 수는 시세 있는 아바타 줄 둘만큼 적다.
    var off = new MapPropertySource("avatar-off", Map.of("spec-up.avatar-grade.enabled", "false"));
    environment.getPropertySources().addFirst(off);
    specUp.rebindSwitchesForTest();
    try {
      var offData = guide("KRAKEN");
      assertThat(ids(offData.path("candidates"))).isEqualTo(withoutAvatars(ids(on)));
      assertThat(offData.path("total").asInt()).isEqualTo(totalOn - 2);
    } finally {
      environment.getPropertySources().remove("avatar-off");
      specUp.rebindSwitchesForTest();
    }
    org.mockito.Mockito.verifyNoInteractions(marketPrices);
  }

  @Test
  void 덧입기만_있는_부위가_있으면_점수_입력과_시뮬레이터가_달라_Δ_없이_이유를_준다() throws Exception {
    // 머리 안쪽 아바타를 빼면 겉(덧입기) 1%만 남는다: 시뮬레이터는 0%, 점수 입력은 그 1%를 센다.
    search(avatars -> avatars.remove(indexOfInner(avatars, HEAD)));
    var rows = new ArrayList<JsonNode>();
    for (var row : guide("KRAKEN").path("candidates"))
      if (row.path("id").asString().startsWith("AVATAR_GRADE:")) rows.add(row);
    assertThat(rows).isNotEmpty();
    for (var row : rows) {
      var id = row.path("id").asString();
      assertThat(row.path("deltaKrakenScore").isNull()).as(id).isTrue();
      assertThat(row.path("krakenScoreReasonCode").asString())
          .as(id)
          .isEqualTo("KRAKEN_SCORE_AVATAR_MISMATCH");
      assertThat(row.path("krakenScoreReason").asString()).as(id).contains("아바타").isNotBlank();
      // 전투력은 그대로 시뮬레이터 값(점수만 비움).
      assertThat(row.path("status").asString()).as(id).isEqualTo("OK");
    }
  }

  private void price(AvatarPrice.Part part, AvatarPrice.Grade grade, Long gold, Instant at) {
    avatarStore.save(
        new AvatarPrice.Key(className, part, grade),
        new AvatarPrice.Entry(gold, at),
        Duration.ofHours(7));
  }

  private static int indexOf(JsonNode candidates, String id) {
    for (int i = 0; i < candidates.size(); i++)
      if (id.equals(candidates.get(i).path("id").asString())) return i;
    return -1;
  }

  private static List<String> ids(JsonNode candidates) {
    var out = new ArrayList<String>();
    for (var row : candidates) out.add(row.path("id").asString());
    return out;
  }

  private static List<String> withoutAvatars(List<String> ids) {
    return ids.stream().filter(id -> !id.startsWith("AVATAR_GRADE:")).toList();
  }

  private static ObjectNode inner(ArrayNode avatars, String type) {
    return (ObjectNode) avatars.get(indexOfInner(avatars, type));
  }

  private static String tooltip(ArrayNode avatars, String type) {
    return inner(avatars, type).path("Tooltip").asString();
  }

  private static int indexOfInner(ArrayNode avatars, String type) {
    for (int i = 0; i < avatars.size(); i++)
      if (type.equals(avatars.get(i).path("Type").asString())
          && avatars.get(i).path("IsInner").asBoolean()) return i;
    throw new AssertionError(type);
  }

  /** 공식 응답 모양 원문(네 부위 전설, 겉 영웅은 덧입기)을 고쳐 캐릭터로 넣는다. */
  private void search(Consumer<ArrayNode> edit) throws Exception {
    var raw =
        mapper.readTree(
            new ClassPathResource("combat-power/avatar-grade-real-20261129.json")
                .getContentAsString(StandardCharsets.UTF_8));
    edit.accept((ArrayNode) raw.path("ArmoryAvatars"));
    when(auctions.cachedGems()).thenReturn(List.of());
    // 점수를 켜면 연마 교체 줄이 생기고 그 비용이 연마 시세를 읽는다(이 시험은 시세 없음).
    var missing =
        new MarketAuctionService.PolishPrice(MarketAuctionService.PolishStatus.MISSING, null, null);
    when(auctions.polishPrice(
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any(),
            org.mockito.ArgumentMatchers.any()))
        .thenReturn(missing);
    when(auctions.cachedPolishPrice(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any()))
        .thenReturn(missing);
    className = raw.at("/ArmoryProfile/CharacterClassName").asString();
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
    org.mockito.Mockito.clearInvocations(marketPrices);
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

  private JsonNode guide(String sort) throws Exception {
    return data(
        get(
            "/api/v1/characters/spec-up?sort="
                + sort
                + "&limit=200&characterName="
                + encode(NAME)));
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

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
