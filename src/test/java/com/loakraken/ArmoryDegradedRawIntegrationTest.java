package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.loakraken.market.application.MarketAuctionService;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 2부 대비 관대한 읽기(PM 총괄 12-01): 공식 armory 원문의 정해 둔 칸이 바뀐 형태(빈 문자열·다른 종류·정수인 실수)로 와도 검색 전체가 502가 되지
 * 않는다. 그 칸만 비워 읽고, 프로필·장비 목록은 그대로 보이며, 막기 스위치가 꺼져 있어도 모든 전투력·스펙업 화면이 숫자 없이
 * GAME_UPDATE_UNSUPPORTED다. 저장 효율도 비운다. 소수가 남는 실수는 오늘처럼 오류다. 공식 API는 이 시험의 대역 서버다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spec-up.enabled=true",
      "kraken-score.enabled=true",
      "combat-power-sim.enabled=true",
      "combat-power-sim.gem-ranking.enabled=true",
      "crit-speed.enabled=true"
    })
@DirtiesContext
class ArmoryDegradedRawIntegrationTest {
  private static final String SERVER = "원문형태서버";
  private static final String CODE = "GAME_UPDATE_UNSUPPORTED";
  private static final String SENTENCE = "게임 업데이트로 바뀐 캐릭터 정보라 아직 계산하지 않아요";
  private static final JsonMapper MAPPER = new JsonMapper();
  private static volatile String armory = "null";
  private static final HttpServer SERVER_STUB = stub();
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired org.springframework.core.env.ConfigurableEnvironment environment;
  @Autowired com.loakraken.specup.application.SpecUpService specUp;
  @MockitoBean MarketAuctionService auctions;
  private static final String SWITCHES = "armory-degraded-raw-test";

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry properties) {
    properties.add(
        "lostark.base-url", () -> "http://127.0.0.1:" + SERVER_STUB.getAddress().getPort());
    properties.add("lostark.api-key", () -> "local-test-token");
  }

  @AfterAll
  static void stop() {
    SERVER_STUB.stop(0);
  }

  @BeforeEach
  @AfterEach
  void 정리() {
    environment.getPropertySources().remove(SWITCHES);
    specUp.rebindSwitchesForTest();
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    var keys = redis.keys("*원문형태*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  /**
   * PM 총괄 12-02(web #2251 짝): 팔찌 실 효율은 팔찌를 읽지 못하면 CHARACTER_DATA_UNREADABLE(웹이 '팔찌 없음 0%'로 그리지 않게),
   * 원문에 팔찌가 정말 없을 때만 UNAVAILABLE, 그대로면 OK다. 응답 모양은 그대로다.
   */
  @Test
  void 팔찌를_읽지_못하면_팔찌_실_효율은_읽지_못함이고_없을_때만_팔찌_없음이다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    var unread = "원문형태팔찌읽기";
    serve(
        unread,
        raw -> {
          for (var item : raw.path("ArmoryEquipment"))
            if ("팔찌".equals(item.path("Type").asString("")))
              ((ObjectNode) item)
                  .put("Tooltip", item.path("Tooltip").asString("").replace("팔찌 효과", "팔찌 효괴"));
        });
    var unreadCard = ok(get("/api/v1/characters/search?characterName=" + encode(unread)));
    assertThat(unreadCard.at("/braceletEfficiency").isObject()).isTrue();
    assertThat(unreadCard.at("/braceletEfficiency/real/status").asString())
        .isEqualTo("UNSUPPORTED");
    assertThat(unreadCard.at("/braceletEfficiency/real/reasonCode").asString())
        .isEqualTo("CHARACTER_DATA_UNREADABLE");
    assertThat(unreadCard.at("/braceletEfficiency/real/percent").isNull()).isTrue();

    var none = "원문형태팔찌없음";
    serve(
        none,
        raw -> {
          var equipment = (tools.jackson.databind.node.ArrayNode) raw.path("ArmoryEquipment");
          for (int i = equipment.size() - 1; i >= 0; i--)
            if ("팔찌".equals(equipment.get(i).path("Type").asString(""))) equipment.remove(i);
        });
    var noneCard = ok(get("/api/v1/characters/search?characterName=" + encode(none)));
    // 팔찌가 없어도 팔찌 칸은 있다(PM 총괄 12-02, 계산 검증 web #2251): 전투력 기여 쪽은 숫자·줄 없이 UNSUPPORTED·UNAVAILABLE이고,
    // 실 효율은
    // '팔찌 없음'(UNAVAILABLE, 역할 있음)이다. 예전에는 칸이 null이라 실 효율의 '팔찌 없음'이 응답에 닿지 않았다.
    var noneSection = noneCard.path("braceletEfficiency");
    assertThat(noneSection.isObject()).as(noneSection.toString()).isTrue();
    assertThat(noneSection.path("status").asString()).isEqualTo("UNSUPPORTED");
    assertThat(noneSection.path("reasonCode").asString()).isEqualTo("UNAVAILABLE");
    assertThat(noneSection.path("percent").isNull()).isTrue();
    assertThat(noneSection.path("lines").isArray()).isTrue();
    assertThat(noneSection.path("lines").size()).isZero();
    assertThat(noneSection.at("/real/status").asString()).isEqualTo("UNSUPPORTED");
    assertThat(noneSection.at("/real/reasonCode").asString()).isEqualTo("UNAVAILABLE");
    assertThat(noneSection.at("/real/percent").isNull()).isTrue();
    assertThat(noneSection.at("/real/role").asString()).isIn("DEALER", "SUPPORT");

    var normal = "원문형태팔찌그대로";
    serve(normal, raw -> {});
    var normalCard = ok(get("/api/v1/characters/search?characterName=" + encode(normal)));
    assertThat(normalCard.at("/braceletEfficiency/real/status").asString()).isEqualTo("OK");
    assertThat(normalCard.at("/braceletEfficiency/real/percent").isNumber()).isTrue();
    // 팔찌가 있으면 예전 그대로 전투력 기여 쪽 줄이 있다.
    assertThat(normalCard.at("/braceletEfficiency/lines").size()).isPositive();
  }

  @Test
  void 아크_패시브가_빈_문자열이면_검색은_200이고_모든_전투력_화면이_막히며_저장_효율은_비어_있다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    var name = "원문형태캐";
    serve(name, raw -> raw.put("ArkPassive", ""));

    var card = ok(get("/api/v1/characters/search?characterName=" + encode(name)));

    // 프로필·장비 목록은 그대로 보인다.
    assertThat(card.at("/characterName").asString()).isEqualTo(name);
    assertThat(card.at("/itemLevel").isNumber()).isTrue();
    assertThat(card.at("/loadout/equipment").size())
        .isEqualTo(raw().path("ArmoryEquipment").size())
        .isPositive();
    // 막기 스위치는 꺼져 있다. 그래도 카드의 계산 값은 모두 숫자 없이 같은 이유다.
    for (var path : List.of("/braceletEfficiency", "/arkGridEfficiency", "/krakenScore")) {
      var section = card.at(path);
      if (section.isMissingNode() || section.isNull()) continue;
      assertThat(section.path("status").asString()).as(path).isEqualTo("UNSUPPORTED");
      assertThat(section.path("reasonCode").asString()).as(path).isEqualTo(CODE);
    }
    assertThat(card.at("/krakenScore/score").isNull()).isTrue();

    var simulate =
        ok(
            post(
                "/api/v1/characters/combat-power/simulate",
                "{\"characterName\":\"" + name + "\",\"changes\":[" + gemChange() + "]}"));
    assertThat(simulate.path("after").isNull()).isTrue();
    assertThat(simulate.path("delta").isNull()).isTrue();
    assertThat(simulate.path("contributions"))
        .isNotEmpty()
        .allMatch(row -> CODE.equals(row.path("reasonCode").asString()))
        .allMatch(row -> SENTENCE.equals(row.path("basis").asString()));
    var contributions =
        ok(get("/api/v1/characters/combat-power/contributions?characterName=" + encode(name)));
    assertThat(contributions.path("items"))
        .allMatch(row -> CODE.equals(row.path("reasonCode").asString()));
    var guide = ok(get("/api/v1/characters/spec-up?characterName=" + encode(name) + "&limit=5"));
    assertThat(guide.path("candidates").size()).isZero();
    assertThat(guide.path("krakenSortUnavailableReason").asString()).isEqualTo(CODE);
    var path = ok(get("/api/v1/characters/spec-up/path?limit=1&characterName=" + encode(name)));
    assertThat(path.path("stopReasonCode").asString()).isEqualTo(CODE);
    assertThat(path.path("steps").size()).isZero();
    var goal =
        ok(
            get(
                "/api/v1/characters/spec-up/goal?characterName="
                    + encode(name)
                    + "&targetCombatPower=999999999"));
    assertThat(goal.path("stopReasonCode").asString()).isEqualTo(CODE);
    assertThat(goal.path("finalCombatPower").isNull()).isTrue();
    var ranking =
        ok(
            post(
                "/api/v1/characters/combat-power/gem-ranking",
                "{\"characterName\":\"" + name + "\",\"grade\":\"HERO\"}"));
    assertThat(ranking.path("reasonCode").asString()).isEqualTo(CODE);
    assertThat(ranking.path("rows").size()).isZero();
    var crit = post("/api/v1/characters/crit-speed", "{\"characterName\":\"" + name + "\"}");
    assertThat(crit.statusCode()).as(crit.body()).isEqualTo(422);
    assertThat(MAPPER.readTree(crit.body()).path("code").asString()).isEqualTo(CODE);

    // 저장 효율은 계산하지 않고 비운다(판정은 남긴다).
    var row = storedEfficiency(name);
    assertThat(row.get("shape_verdict").toString()).contains("D1_DEGRADED_FIELD");
    for (var column :
        List.of(
            "bracelet_efficiency_pct",
            "ark_grid_gem_pct",
            "bracelet_real_pct",
            "ark_grid_real_pct")) assertThat(row.get(column)).as(column).isNull();
  }

  @Test
  void 같은_원문을_오늘_모양으로_받으면_계산하고_효율을_저장한다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    var name = "원문형태대조";
    serve(name, raw -> {});

    var card = ok(get("/api/v1/characters/search?characterName=" + encode(name)));

    assertThat(card.toString()).doesNotContain(CODE);
    assertThat(card.at("/krakenScore/status").asString()).isEqualTo("OK");
    var row = storedEfficiency(name);
    assertThat(String.valueOf(row.get("shape_verdict"))).doesNotContain("D1_DEGRADED_FIELD");
    assertThat(
            java.util.stream.Stream.of(
                    "bracelet_efficiency_pct",
                    "ark_grid_gem_pct",
                    "bracelet_real_pct",
                    "ark_grid_real_pct")
                .map(row::get))
        .anyMatch(java.util.Objects::nonNull);
  }

  @Test
  void 포인트_값이_정수인_실수면_읽고_막으며_소수가_남으면_오늘처럼_오류다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    var whole = "원문형태정수";
    serve(
        whole,
        raw -> {
          for (var point : raw.path("ArkPassive").path("Points"))
            ((ObjectNode) point).put("Value", point.path("Value").asInt() + 0.0);
        });
    var card = ok(get("/api/v1/characters/search?characterName=" + encode(whole)));
    assertThat(card.at("/krakenScore/reasonCode").asString()).isEqualTo(CODE);
    assertThat(card.at("/loadout/arkPassive/points/0/value").asInt())
        .isEqualTo(raw().path("ArkPassive").path("Points").get(0).path("Value").asInt());

    var fraction = "원문형태소수";
    serve(
        fraction,
        raw -> ((ObjectNode) raw.path("ArkPassive").path("Points").get(0)).put("Value", 0.5));
    var error = get("/api/v1/characters/search?characterName=" + encode(fraction));
    assertThat(error.statusCode()).as(error.body()).isEqualTo(502);
    assertThat(MAPPER.readTree(error.body()).path("code").asString())
        .isEqualTo("LOST_ARK_API_ERROR");
  }

  /**
   * 2부 대비(PM 총괄 12-08, 공지 13608): 2부에 없어지는 칸이 빠진 원문 — 장비 품질, 장신구 연마 효과, 어빌리티 스톤, 아크 패시브 랭크·레벨 설명.
   * 룬·카드는 이 표본에 처음부터 없다. 표본의 보석·아크 그리드는 이미 판정(H6·H7)에 걸리므로 두 원문 모두에서 뺀다(없는 것은 오늘의 모양). 2부 날 켜는 막기
   * 스위치를 켜 두고: 대조 원문은 막히지 않고, 2부 원문은 검색 200·프로필·장비 목록 그대로에 판정이 품질(H2)·연마(H3)뿐이며 모든 전투력 화면이 숫자 없이
   * GAME_UPDATE_UNSUPPORTED다.
   */
  @Test
  void 이부에_없어지는_칸이_빠진_원문도_검색은_200이고_막기를_켜면_모든_전투력_화면이_막힌다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    environment
        .getPropertySources()
        .addFirst(
            new org.springframework.core.env.MapPropertySource(
                SWITCHES, Map.of("combat-power.raw-shape-guard.enforce", "true")));
    specUp.rebindSwitchesForTest();

    var control = "원문형태이부대조";
    serve(control, ArmoryDegradedRawIntegrationTest::withoutGemsAndGrid);
    var controlCard = ok(get("/api/v1/characters/search?characterName=" + encode(control)));
    assertThat(String.valueOf(storedEfficiency(control).get("shape_verdict")))
        .doesNotContainPattern("H\\d");
    assertThat(controlCard.toString()).doesNotContain(CODE);
    var controlGuide =
        ok(get("/api/v1/characters/spec-up?characterName=" + encode(control) + "&limit=5"));
    assertThat(controlGuide.toString()).doesNotContain(CODE);

    var name = "원문형태이부";
    serve(
        name,
        raw -> {
          withoutGemsAndGrid(raw);
          withoutRemovedSystems(raw);
        });
    var card = ok(get("/api/v1/characters/search?characterName=" + encode(name)));
    assertThat(card.at("/characterName").asString()).isEqualTo(name);
    assertThat(card.at("/itemLevel").isNumber()).isTrue();
    assertThat(card.at("/loadout/equipment").size())
        .isEqualTo(controlCard.at("/loadout/equipment").size() - 1)
        .isPositive();
    var verdict = String.valueOf(storedEfficiency(name).get("shape_verdict"));
    assertThat(verdict)
        .contains(
            com.loakraken.character.domain.RawShapeGuard.QUALITY,
            com.loakraken.character.domain.RawShapeGuard.POLISH)
        .doesNotContain("H6", "H7");
    // 리뷰 P3(#1444): 있어야 할 칸이 빠지면 건너뛰지 말고 실패한다. 이 원문은 아크 그리드를 뺐으므로 아크 그리드 효율 칸은 없는 것이 맞다.
    var grid = card.at("/arkGridEfficiency");
    assertThat(grid.isMissingNode() || grid.isNull()).as("/arkGridEfficiency 없음").isTrue();
    for (var path : List.of("/braceletEfficiency", "/krakenScore")) {
      var section = card.at(path);
      assertThat(section.isMissingNode() || section.isNull()).as(path + " 있음").isFalse();
      assertThat(section.path("status").asString()).as(path).isEqualTo("UNSUPPORTED");
      assertThat(section.path("reasonCode").asString()).as(path).isEqualTo(CODE);
    }
    assertThat(card.at("/krakenScore/score").isNull()).isTrue();
    var contributions =
        ok(get("/api/v1/characters/combat-power/contributions?characterName=" + encode(name)));
    assertThat(contributions.path("items"))
        .allMatch(row -> CODE.equals(row.path("reasonCode").asString()));
    var guide = ok(get("/api/v1/characters/spec-up?characterName=" + encode(name) + "&limit=5"));
    assertThat(guide.path("candidates").size()).isZero();
    assertThat(guide.path("krakenSortUnavailableReason").asString()).isEqualTo(CODE);
    var ranking =
        ok(
            post(
                "/api/v1/characters/combat-power/gem-ranking",
                "{\"characterName\":\"" + name + "\",\"grade\":\"HERO\"}"));
    assertThat(ranking.path("reasonCode").asString()).isEqualTo(CODE);
    assertThat(ranking.path("rows").size()).isZero();
    var crit = post("/api/v1/characters/crit-speed", "{\"characterName\":\"" + name + "\"}");
    assertThat(crit.statusCode()).as(crit.body()).isEqualTo(422);
    assertThat(MAPPER.readTree(crit.body()).path("code").asString()).isEqualTo(CODE);
  }

  /** 표본의 보석·아크 그리드를 뺀다(그 칸이 없는 것은 오늘의 모양이라 판정에 걸리지 않는다). */
  private static void withoutGemsAndGrid(ObjectNode raw) {
    raw.remove("ArmoryGem");
    raw.remove("ArkGrid");
  }

  /** 2부에 없어지는 칸을 뺀다: 품질 값, 장신구 연마 효과 칸, 어빌리티 스톤, 포인트의 랭크·레벨 설명. */
  private static void withoutRemovedSystems(ObjectNode raw) {
    var equipment = (tools.jackson.databind.node.ArrayNode) raw.path("ArmoryEquipment");
    for (int i = equipment.size() - 1; i >= 0; i--) {
      var item = (ObjectNode) equipment.get(i);
      if ("어빌리티 스톤".equals(item.path("Type").asString(""))) {
        equipment.remove(i);
        continue;
      }
      var tooltip = (ObjectNode) MAPPER.readTree(item.path("Tooltip").asString("{}"));
      var head = tooltip.path("Element_001").path("value");
      if (head.isObject()) ((ObjectNode) head).remove("qualityValue");
      var polish = new java.util.ArrayList<String>();
      for (var e : tooltip.properties())
        if (e.getValue().path("value").path("Element_000").asString("").contains("연마 효과"))
          polish.add(e.getKey());
      polish.forEach(tooltip::remove);
      item.put("Tooltip", MAPPER.writeValueAsString(tooltip));
    }
    for (var point : raw.path("ArkPassive").path("Points"))
      ((ObjectNode) point).put("Description", "");
  }

  /**
   * 리뷰 P3, PM 총괄 12-01: 관대하게 읽은 조회는 장비 요약·수집품·연마 줄을 쓰지 않는다. 비운 칸이 통계에서 '없음'으로 읽히지 않게 예전 행을 그대로
   * 둔다(효율 행에는 판정만 남는다).
   */
  @Test
  void 관대하게_읽은_조회는_저장된_장비_요약을_바꾸지_않는다() throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    var name = "원문형태요약";
    serve(name, raw -> {});
    ok(get("/api/v1/characters/search?characterName=" + encode(name)));
    storedEfficiency(name);
    // 요약은 효율 행 다음에 쓰이므로 행이 생길 때까지 기다린다(효율 행만 보고 읽으면 가끔 0행).
    var before = awaitSummaryRows(name, 1);
    assertThat(before).hasSize(1);

    // 캐시를 비우고 같은 캐릭터를 바뀐 모양으로 다시 조회한다.
    var keys = redis.keys("*원문형태*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
    serve(name, raw -> raw.put("ArkPassive", ""));
    ok(get("/api/v1/characters/search?characterName=" + encode(name)));
    for (int i = 0;
        i < 100 && !String.valueOf(storedEfficiency(name).get("shape_verdict")).contains("D1");
        i++) Thread.sleep(50);
    assertThat(String.valueOf(storedEfficiency(name).get("shape_verdict")))
        .contains("D1_DEGRADED_FIELD");
    // 작업자의 나머지 쓰기가 있었다면 끝났을 만큼 기다린 뒤 본다.
    Thread.sleep(500);

    assertThat(summaryRows(name)).isEqualTo(before);
  }

  /**
   * 장비 요약 행이 count개가 될 때까지 기다린다(최대 5초). 작업자는 효율 행을 먼저 쓰고 요약을 그 뒤에 쓰므로, 효율 행이 보였다고 요약이 있는 것은
   * 아니다(12-02 전체 시험에서 본 간헐 실패).
   */
  private List<Map<String, Object>> awaitSummaryRows(String name, int count) throws Exception {
    var rows = summaryRows(name);
    for (int i = 0; i < 100 && rows.size() != count; i++) {
      Thread.sleep(50);
      rows = summaryRows(name);
    }
    return rows;
  }

  private List<Map<String, Object>> summaryRows(String name) {
    return jdbc.sql(
            """
        SELECT s.summary_id, s.observed_at, s.last_confirmed_at, s.ark_passive_title, s.features_hash
        FROM character_equipment_summary s JOIN characters c ON c.character_id = s.character_id
        WHERE c.server_name = :s AND c.character_name = :n ORDER BY s.summary_id
        """)
        .param("s", SERVER)
        .param("n", name)
        .query()
        .listOfRows();
  }

  /** 저장된 효율 행(쓰기는 작업자에서 하므로 관측 시각이 생길 때까지 기다린다). */
  private Map<String, Object> storedEfficiency(String name) throws Exception {
    Map<String, Object> row = Map.of();
    for (int i = 0; i < 100; i++) {
      var rows =
          jdbc.sql(
                  """
              SELECT bracelet_efficiency_pct, ark_grid_gem_pct, bracelet_real_pct,
                ark_grid_real_pct, shape_verdict, efficiency_observed_at
              FROM characters WHERE server_name = :s AND character_name = :n
              """)
              .param("s", SERVER)
              .param("n", name)
              .query()
              .listOfRows();
      if (!rows.isEmpty() && rows.getFirst().get("efficiency_observed_at") != null)
        return rows.getFirst();
      Thread.sleep(50);
    }
    assertThat(row).as("효율 행이 저장되지 않음").isNotEmpty();
    return row;
  }

  private static JsonNode raw() throws Exception {
    return MAPPER
        .readTree(
            new ClassPathResource("kraken-score/l01.json")
                .getContentAsString(StandardCharsets.UTF_8))
        .path("raw");
  }

  /** 표본 A 원문을 이름만 바꾸고 change를 적용해 대역 서버가 내게 한다. */
  private static void serve(String name, Consumer<ObjectNode> change) throws Exception {
    var raw = (ObjectNode) raw();
    var profile = (ObjectNode) raw.path("ArmoryProfile");
    profile.put("CharacterName", name);
    profile.put("ServerName", SERVER);
    // 익명화한 표본 원문은 프로필 숫자가 없어 공식 응답 모양으로 채운다.
    profile.put("CharacterLevel", 70);
    profile.put("ItemAvgLevel", "1,770.00");
    profile.put("CombatPower", "4,070.75");
    change.accept(raw);
    armory = MAPPER.writeValueAsString(raw);
  }

  private String gemChange() throws Exception {
    var gem = raw().path("ArmoryGem").path("Gems").get(0);
    int level = gem.path("Level").asInt();
    return "{\"kind\":\"GEM_LEVEL\",\"slot\":"
        + gem.path("Slot").asInt()
        + ",\"level\":"
        + (level >= 10 ? 9 : level + 1)
        + "}";
  }

  private static HttpServer stub() {
    try {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/",
          exchange -> {
            var path = exchange.getRequestURI().getPath();
            var json = path.endsWith("/siblings") ? "[]" : armory;
            var bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
          });
      server.start();
      return server;
    } catch (java.io.IOException exception) {
      throw new IllegalStateException(exception);
    }
  }

  private JsonNode ok(HttpResponse<String> response) throws Exception {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return MAPPER.readTree(response.body()).path("data");
  }

  private HttpResponse<String> get(String pathAndQuery) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> post(String path, String body) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
