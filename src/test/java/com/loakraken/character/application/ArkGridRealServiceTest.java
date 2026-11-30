package com.loakraken.character.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.CharacterTestFixture;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.KrakenScoreEngine;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 아크 그리드 젬 실 효율(#520): 고정 자료 l01~l07(공식 원문에서 만든 입력)의 실 효율이 같은 시각 비교 기준 B의 젬 실 효율(전체·질서·혼돈, 줄별)과
 * 끝자리까지 같은지 본다(딜러 5명, 서포터 2명).
 */
class ArkGridRealServiceTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final ArkGridRealService SERVICE = new ArkGridRealService(tables());

  private static KrakenScoreEngine.Tables tables() {
    try {
      var doc = read("reference-tables");
      return new KrakenScoreEngine.Tables(doc.path("savedAt").asString(""), doc.path("tables"));
    } catch (IOException exception) {
      throw new IllegalStateException(exception);
    }
  }

  private static JsonNode read(String id) throws IOException {
    return MAPPER.readTree(
        new ClassPathResource("kraken-score/" + id + ".json")
            .getContentAsString(StandardCharsets.UTF_8));
  }

  /** 고정 자료 원문의 직업·아크 패시브 효과 설명으로 캐릭터 정보를 만든다(역할 판정 근거). */
  private static com.loakraken.character.domain.CharacterDetails details(JsonNode raw) {
    var effects = new ArrayList<CharacterLoadout.PassiveEffect>();
    for (var e : raw.path("ArkPassive").path("Effects"))
      effects.add(
          new CharacterLoadout.PassiveEffect(
              e.path("Name").asString(""),
              e.path("Description").asString("").replaceAll("<[^>]*>", ""),
              null));
    var profile =
        new CharacterProfile(
            "표본",
            "서버",
            raw.path("ArmoryProfile").path("CharacterClassName").asString(""),
            70,
            new BigDecimal("1700"),
            null,
            null,
            null,
            null,
            null,
            List.of());
    var loadout =
        new CharacterLoadout(
            List.of(),
            null,
            null,
            null,
            new CharacterLoadout.ArkPassive("", true, List.of(), effects),
            null);
    return CharacterTestFixture.details(profile, loadout, List.of());
  }

  private static void assertPercent(String what, JsonNode expected, BigDecimal actual) {
    if (expected == null || expected.isNull() || expected.isMissingNode())
      assertThat(actual).as(what).isNull();
    else
      assertThat(actual)
          .as(what)
          .isNotNull()
          .isEqualByComparingTo(BigDecimal.valueOf(expected.asDouble()));
  }

  @ParameterizedTest
  @ValueSource(strings = {"l01", "l02", "l03", "l04", "l05", "l06", "l07"})
  void 젬_실_효율이_비교_기준과_끝자리까지_같다(String id) throws IOException {
    var doc = read(id);
    var raw = doc.path("raw");
    var real = SERVICE.compute(details(raw), KrakenScoreInputMapper.from(raw));
    var expected = doc.path("expectedGemEfficiency");
    assertThat(real.status()).as(id).isEqualTo(ArkGridRealEfficiency.Status.OK);
    var total = expected.path("전체");
    assertPercent(id + " 전체", total.path("efficiency"), real.percent());
    assertPercent(id + " 옵션", total.path("optionEfficiency"), real.optionsPercent());
    assertPercent(id + " 포인트", total.path("pointEfficiency"), real.pointsPercent());
    assertThat(real.options()).hasSize(total.path("lines").size());
    for (int i = 0; i < real.options().size(); i++) {
      var want = total.path("lines").get(i);
      var got = real.options().get(i);
      assertThat(got.name()).isEqualTo(want.path("name").asString(""));
      assertThat(got.level()).isEqualTo(want.path("level").asInt());
      assertPercent(id + " " + got.name(), want.path("efficiency"), got.percent());
    }
    for (var series : real.series()) {
      var want = expected.path(series.series());
      assertPercent(id + " " + series.series(), want.path("efficiency"), series.percent());
      assertPercent(
          id + " " + series.series() + " 옵션",
          want.path("optionEfficiency"),
          series.optionsPercent());
      assertPercent(
          id + " " + series.series() + " 포인트",
          want.path("pointEfficiency"),
          series.pointsPercent());
      assertThat(series.options()).hasSize(want.path("lines").size());
      for (int i = 0; i < series.options().size(); i++)
        assertPercent(
            id + " " + series.series() + " " + series.options().get(i).name(),
            want.path("lines").get(i).path("efficiency"),
            series.options().get(i).percent());
    }
    // 비교 기준에 계열 값이 있으면 우리도 그 계열이 있다.
    for (var name : List.of("질서", "혼돈"))
      if (expected.path(name).isObject())
        assertThat(real.series()).extracting(ArkGridRealEfficiency.Series::series).contains(name);
  }

  @Test
  void 입력이_없거나_역할을_모르면_UNSUPPORTED이고_수치는_비고_목록은_빈_배열이다() throws IOException {
    var raw = read("l01").path("raw");
    var pending = SERVICE.compute(details(raw), null);
    assertThat(pending.status()).isEqualTo(ArkGridRealEfficiency.Status.UNSUPPORTED);
    assertThat(pending.reasonCode()).isEqualTo("INPUT_PENDING");
    assertThat(pending.percent()).isNull();
    assertThat(pending.options()).isEmpty();
    assertThat(pending.series()).isEmpty();
    // 서포터 가능 직업인데 깨달음 노드가 없으면 판정하지 못한다.
    var bard =
        CharacterTestFixture.details(
            new CharacterProfile(
                "표본",
                "서버",
                "바드",
                70,
                new BigDecimal("1700"),
                null,
                null,
                null,
                null,
                null,
                List.of()),
            new CharacterLoadout(List.of(), null, null, null, null, null),
            List.of());
    assertThat(SERVICE.compute(bard, KrakenScoreInputMapper.from(raw)).reasonCode())
        .isEqualTo("ROLE_UNKNOWN");
    // 아크 그리드 코어가 없으면 계산하지 않는다.
    var empty = KrakenScoreInputMapper.from(MAPPER.readTree("{}"));
    assertThat(SERVICE.compute(details(raw), empty).reasonCode()).isEqualTo("UNAVAILABLE");
  }

  /**
   * 점수 입력을 읽지 못한 이유는 실패한 부분만 이름 붙이고 CHARACTER_DATA_UNREADABLE(PM 총괄 11-30, #1180 코드 리뷰 P3): 완갑 칸 하나
   * → '팔 보호구 정보를 …', 무기도 → '무기와 팔 보호구 정보를 …'. 예전 문장('무기나 아크 패시브 정보가 없어')은 완갑이 원인일 때 틀렸다.
   */
  @Test
  void 점수_입력을_읽지_못하면_실패한_부분만_이름_붙인다() throws IOException {
    var raw = read("l01").path("raw");
    var input = KrakenScoreInputMapper.from(raw);
    ((tools.jackson.databind.node.ObjectNode) input.at("/armory/equipment/vambrace"))
        .putNull("baseAtkFlat");
    var guard = SERVICE.compute(details(raw), input);
    assertThat(guard.reasonCode()).isEqualTo("CHARACTER_DATA_UNREADABLE");
    assertThat(guard.reason()).isEqualTo("팔 보호구 정보를 읽지 못해 계산하지 않았습니다.");
    assertThat(guard.percent()).isNull();
    ((tools.jackson.databind.node.ObjectNode) input.at("/armory/equipment/weapon")).putNull("stat");
    assertThat(SERVICE.compute(details(raw), input).reason())
        .isEqualTo("무기와 팔 보호구 정보를 읽지 못해 계산하지 않았습니다.");
    ((tools.jackson.databind.node.ObjectNode) input.at("/arkPassive/leap")).putNull("points");
    assertThat(SERVICE.compute(details(raw), input).reason())
        .isEqualTo("무기, 아크 패시브와 팔 보호구 정보를 읽지 못해 계산하지 않았습니다.");
    // 그 이유 문장은 전투력 이유 분류에서도 같은 코드로 읽힌다.
    assertThat(com.loakraken.character.domain.CombatPowerReasons.classify(guard.reason()).code())
        .isEqualTo("CHARACTER_DATA_UNREADABLE");
  }

  /**
   * 읽지 못한 칸 표시(unparsed)도 부분 이름으로 말한다(#1181 표시): 스톤 보너스 → '어빌리티 스톤', Type 없는 장비 → '장비 종류', 카르마 →
   * '아크 패시브'. '와/과'는 바로 앞 이름의 받침을 따른다. 정수 넘침처럼 어느 부분인지 모르는 표시가 하나라도 있으면 '캐릭터 정보를 …'.
   */
  @Test
  void 읽지_못한_칸_표시도_부분_이름으로_말한다() throws IOException {
    var raw = read("l01").path("raw");
    var input = KrakenScoreInputMapper.from(raw);
    // 실제 원문에는 표시가 없다(비면 칸 자체가 없을 수 있음) — 빈 목록을 만들고 하나씩 더한다.
    assertThat(input.path("unparsed").isEmpty()).isTrue();
    var unparsed = ((tools.jackson.databind.node.ObjectNode) input).putArray("unparsed");
    unparsed.add("abilityStone.attackbonus");
    var stone = SERVICE.compute(details(raw), input);
    assertThat(stone.reasonCode()).isEqualTo("CHARACTER_DATA_UNREADABLE");
    assertThat(stone.reason()).isEqualTo("어빌리티 스톤 정보를 읽지 못해 계산하지 않았습니다.");
    unparsed.add(KrakenScoreInputMapper.UNPARSED_VAMBRACE_COUNT);
    assertThat(SERVICE.compute(details(raw), input).reason())
        .isEqualTo("어빌리티 스톤과 팔 보호구 정보를 읽지 못해 계산하지 않았습니다.");
    unparsed.add("arkPassive.evolution.karma");
    unparsed.add(KrakenScoreInputMapper.UNPARSED_EQUIPMENT_TYPE);
    assertThat(SERVICE.compute(details(raw), input).reason())
        .isEqualTo("아크 패시브, 어빌리티 스톤, 팔 보호구와 장비 종류 정보를 읽지 못해 계산하지 않았습니다.");
    unparsed.add(KrakenScoreInputMapper.UNPARSED_NUMBER_OVERFLOW);
    var overflow = SERVICE.compute(details(raw), input);
    assertThat(overflow.reasonCode()).isEqualTo("CHARACTER_DATA_UNREADABLE");
    assertThat(overflow.reason()).isEqualTo("캐릭터 정보를 읽지 못해 계산하지 않았습니다.");
    assertThat(overflow.percent()).isNull();
  }

  @Test
  void 젬_효과_수치가_비면_0퍼센트_대신_계산하지_않는다() throws IOException {
    // 코드 리뷰 10-25: 젬 효과가 비면 그 옵션이 0%로 나왔다(실제 예: 공격력 Lv.28 = 1.02%).
    var raw = read("l01").path("raw");
    var input = KrakenScoreInputMapper.from(raw);
    assertThat(SERVICE.compute(details(raw), input).status())
        .isEqualTo(ArkGridRealEfficiency.Status.OK);
    ((tools.jackson.databind.node.ObjectNode) input.path("arkGrid").path("gemEffects").path(0))
        .putNull("effect");
    var missing = SERVICE.compute(details(raw), input);
    // 캐릭터 공식 정보(젬 효과 수치)를 읽지 못함: CHARACTER_DATA_UNREADABLE(프론트 11-30, 이 한 경우만). 코어 없음 등은
    // UNAVAILABLE 그대로.
    assertThat(missing.reasonCode()).isEqualTo("CHARACTER_DATA_UNREADABLE");
    assertThat(missing.percent()).isNull();
  }
}
