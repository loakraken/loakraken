package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.CharacterLoadout.EffectGrade;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 팔찌 모델(#327): 계산 검증 표본(baseline-a-bracelet-2026-10-11.json)의 전투력 기여 %(표본 A 12.60·c02 16.86·c01
 * 15.38, 계산 검증 정정)와 추가 피해 +3.50% 한 줄 빼기(3,345.24 → 3,257.54)를 공식 문구 형식 입력으로 맞춘다. 전투 특성 합 T와 도약 P는
 * 표본 줄별 배수에서 나온 값이다.
 */
class CombatPowerBraceletModelTest {
  private static CombatPowerBraceletModel.Coefficients coefficients;

  @BeforeAll
  static void 계수() throws IOException {
    try (var input =
        new ClassPathResource("combat-power/bracelet-coefficients.json").getInputStream()) {
      coefficients = new JsonMapper().readValue(input, CombatPowerBraceletModel.Coefficients.class);
    }
  }

  @Test
  void 표본_A_팔찌_기여와_추가_피해_한_줄_빼기() {
    var model =
        model(
            2469,
            70,
            List.of(
                "특화 +81",
                "전투자원 자연 회복량 +8.00%",
                "치명타 피해 +8.40%",
                "추가 피해 +3.50%",
                "추가 피해가 2.5% 증가한다.\n악마 및 대악마 계열 피해량이 2.5% 증가한다."));
    assertThat(contribution(model)).isEqualByComparingTo("12.60");
    // 추가 피해 +3.50%(중) = 2.6922 → 3,345.24 / 1.026922 = 3,257.54(두 출처 일치 값).
    var removed =
        model.factor(Map.of(3, CombatPowerBraceletModel.option(coefficients, "없음", null)));
    assertThat(
            new BigDecimal("3345.24").multiply(removed.ratio()).setScale(2, RoundingMode.HALF_UP))
        .isEqualByComparingTo("3257.54");
    // 같은 줄을 상(4.00%)으로 바꾸면 1.030768 / 1.026922.
    var upgraded =
        model.factor(Map.of(3, CombatPowerBraceletModel.option(coefficients, "추가 피해", "HIGH")));
    assertThat(upgraded.ratio().setScale(6, RoundingMode.HALF_UP))
        .isEqualByComparingTo(
            new BigDecimal("1.030768").divide(new BigDecimal("1.026922"), 6, RoundingMode.HALF_UP));
    // 0 계수 옵션은 빼도 그대로다.
    var zero = model.factor(Map.of(1, CombatPowerBraceletModel.option(coefficients, "없음", null)));
    assertThat(zero.ratio()).isEqualByComparingTo("1");
  }

  @Test
  void c02_팔찌_기여와_소수점_없는_숫자_표기() {
    var manbae =
        model(
            2601,
            70,
            List.of(
                "치명 +95",
                "신속 +118",
                "치명타 피해가 8.4% 증가한다.\n공격이 치명타로 적중 시 적에게 주는 피해가 1.5% 증가한다.",
                "치명타 피해 +10.00%",
                "추가 피해가 3.5% 증가한다.\n악마 및 대악마 계열 피해량이 2.5% 증가한다."));
    // 전투 특성 두 줄(치명 +95·신속 +118)은 모델 식 (1 + 0.0003·T)대로 함께 뺀다 → 16.86(계산 검증 회신: 표본 16.83은 줄별 배수 곱
    // 오류).
    assertThat(contribution(manbae)).isEqualByComparingTo("16.86");
    // c01: 공식 문구 "3%"·"5%"(소수점 없음)도 3.0·5.0 옵션으로 읽는다.
    var c01 =
        model(
            2625,
            70,
            List.of(
                "신속 +120",
                "특화 +117",
                "적에게 주는 피해가 3% 증가한다.",
                "치명타 적중률이 5% 증가한다.\n공격이 치명타로 적중 시 적에게 주는 피해가 1.5% 증가한다.",
                "백어택 스킬이 적에게 주는 피해가 3% 증가한다."));
    // c01 공식 치특신 합 T = 576 + 1,852 + 197 = 2,625, 도약 70 → 15.38(계산 검증 정정).
    assertThat(contribution(c01)).isEqualByComparingTo("15.38");
  }

  @Test
  void 모르는_옵션은_그_줄만_계산하지_않고_무기_공격력은_W_항으로_넘긴다() {
    var model = model(2469, 70, List.of("특화 +81", "무기 공격력 +7200", "알 수 없는 새 옵션 효과가 3% 증가한다."));
    assertThat(model.lines().get(2).kind()).isEqualTo(CombatPowerBraceletModel.Kind.UNKNOWN);
    assertThat(model.without()).isNull();
    var weapon = model.factor(Map.of(1, CombatPowerBraceletModel.option(coefficients, "없음", null)));
    assertThat(weapon.ratio()).isEqualByComparingTo("1");
    assertThat(weapon.weaponFlatDelta()).isEqualByComparingTo("-7200");
    assertThat(model.factor(Map.of(2, CombatPowerBraceletModel.option(coefficients, "없음", null))))
        .isNull();
    // 힘·민첩·지능 +N은 0이 아니라 재련 모델 S 항으로 넘긴다(계산 검증 #332 회신).
    var main = model(2469, 70, List.of("민첩 +15360"));
    assertThat(main.lines().get(0).kind()).isEqualTo(CombatPowerBraceletModel.Kind.MAIN_STAT);
    assertThat(
            main.factor(Map.of(0, CombatPowerBraceletModel.option(coefficients, "없음", null)))
                .mainStatDelta())
        .isEqualByComparingTo("-15360");
  }

  /** 공식 툴팁 문구(실제 원문)의 띄어쓰기는 표와 다르다: '매 초마다'(표 '매 초 마다'), '증가한다. (최대'(표 '증가한다.(최대'). */
  static final String STACK_LINE =
      "공격 적중 시 매 초마다 10초 동안 무기 공격력이 1320, 공격 및 이동 속도가 1% 증가한다. (최대 6중첩)";

  @Test
  void 띄어쓰기가_표와_달라도_공식_문구를_그_계열_등급으로_읽는다() {
    // 전에는 계열 식이 맞지 않아 0 키워드('공격 및 이동 속도')로 떨어져 0으로 읽었다(계산 검증 11-01 P0).
    var line = CombatPowerBraceletModel.parse(coefficients, STACK_LINE);
    assertThat(line.kind()).isEqualTo(CombatPowerBraceletModel.Kind.SPECIAL);
    assertThat(line.pct()).isEqualByComparingTo("2.14");
    // 'X.0%'와 'X%'도 같은 값으로 본다.
    assertThat(CombatPowerBraceletModel.parse(coefficients, "적에게 주는 피해가 3.0% 증가한다.").kind())
        .isEqualTo(CombatPowerBraceletModel.parse(coefficients, "적에게 주는 피해가 3% 증가한다.").kind());
    assertThat(CombatPowerBraceletModel.compact("증가한다. (최대 6중첩) 3.0%")).isEqualTo("증가한다.(최대6중첩)3%");
  }

  @Test
  void 무기_공격력_중첩_줄을_바꾸면_그_줄_값으로_나눈다() {
    var model =
        model(
            2469,
            70,
            List.of(
                "치명 +106",
                "특화 +116",
                STACK_LINE,
                "치명타 적중률이 3.4% 증가한다.\n공격이 치명타로 적중 시 적에게 주는 피해가 1.5% 증가한다.",
                "스킬의 재사용 대기 시간이 2% 증가하지만, 적에게 주는 피해가 4.5% 증가한다."));
    // 치명타 적중률 + 치명타 시 피해 LOW(3.5%)로 바꾸면 1.035 ÷ 1.0214 = 1.0133(두 비교 기준 같은 값). 전에는 지금 줄을 0으로 읽어
    // 1.035.
    var replaced =
        model.factor(
            Map.of(2, CombatPowerBraceletModel.option(coefficients, "치명타 적중률 + 치명타 시 피해", "LOW")));
    assertThat(replaced.ratio())
        .isCloseTo(
            new BigDecimal("1.0133"),
            org.assertj.core.data.Offset.offset(new BigDecimal("0.0001")));
    // 재사용 대기 시간 줄도 계열로 읽는다(빠지거나 0이 아님).
    assertThat(
            CombatPowerBraceletModel.parse(
                    coefficients, "스킬의 재사용 대기 시간이 2% 증가하지만, 적에게 주는 피해가 4.5% 증가한다.")
                .kind())
        .isEqualTo(CombatPowerBraceletModel.Kind.SPECIAL);
  }

  @Test
  void 계열_식은_계열_문구마다_한_번만_만들어_같은_식을_쓴다() throws Exception {
    // 전에는 모델을 만들 때마다 팔찌 줄 × 계열마다 식을 다시 컴파일했다(스펙업 목록·상세 시간의 약 16%).
    for (var family : coefficients.families()) {
      var first = regex(family);
      assertThat(regex(family)).as(family.name()).isSameAs(first);
      // 계수를 다시 읽어 만든 같은 문구의 계열도 같은 식을 쓴다.
      var copy =
          new CombatPowerBraceletModel.Family(family.name(), family.pattern(), family.grades());
      assertThat(regex(copy)).as(family.name()).isSameAs(first);
    }
  }

  @Test
  void 기억한_계열_식은_전에_만들던_식과_같고_계열_등급_문구를_그대로_읽는다() throws Exception {
    for (var family : coefficients.families()) {
      assertThat(regex(family).pattern()).as(family.name()).isEqualTo(reference(family.pattern()));
      for (var grade : family.grades().entrySet()) {
        var line = CombatPowerBraceletModel.parse(coefficients, family.text(grade.getKey()));
        assertThat(line.kind())
            .as("%s %s", family.name(), grade.getKey())
            .isEqualTo(CombatPowerBraceletModel.Kind.SPECIAL);
        assertThat(line.pct())
            .as("%s %s", family.name(), grade.getKey())
            .isEqualByComparingTo(grade.getValue().pct());
      }
    }
  }

  @Test
  void 계열_식_기억은_한도를_넘지_않고_넘친_문구도_맞춘다() {
    // 전역 기억은 건드리지 않고 같은 기억을 따로 만들어 본다(코드 리뷰 #1373 P3).
    var builds = new java.util.concurrent.atomic.AtomicInteger();
    int limit = 5;
    var memo =
        new CombatPowerBraceletModel.PatternMemo(
            limit,
            text -> {
              builds.incrementAndGet();
              return CombatPowerBraceletModel.Family.build(text);
            });
    var texts = new ArrayList<String>();
    for (int i = 0; i < limit + 3; i++) texts.add("시험 계열 " + i + "의 피해가 {x}% 증가한다.");
    for (var text : texts) {
      var regex = memo.get(text);
      assertThat(regex.pattern()).isEqualTo(reference(text));
      assertThat(
              regex.matcher(CombatPowerBraceletModel.compact(text.replace("{x}", "1.5"))).matches())
          .isTrue();
    }
    assertThat(memo.size()).isEqualTo(limit);
    assertThat(builds).hasValue(texts.size());
    // 기억한 문구는 다시 만들지 않고, 넘친 문구는 부를 때마다 만든다(맞추는 결과는 같다).
    for (var text : texts) assertThat(memo.get(text).pattern()).isEqualTo(reference(text));
    assertThat(builds).hasValue(texts.size() + 3);
    assertThat(memo.size()).isEqualTo(limit);
  }

  @Test
  void 여러_스레드가_함께_불러도_계열마다_식을_꼭_한_번_만든다() throws Exception {
    var builds = new java.util.concurrent.atomic.AtomicInteger();
    var memo =
        new CombatPowerBraceletModel.PatternMemo(
            CombatPowerBraceletModel.PATTERN_LIMIT,
            text -> {
              builds.incrementAndGet();
              return CombatPowerBraceletModel.Family.build(text);
            });
    var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
    try {
      var start = new java.util.concurrent.CountDownLatch(1);
      var futures = new ArrayList<java.util.concurrent.Future<List<Pattern>>>();
      for (int t = 0; t < 8; t++)
        futures.add(
            pool.submit(
                () -> {
                  start.await();
                  var out = new ArrayList<Pattern>();
                  for (var family : coefficients.families()) out.add(memo.get(family.pattern()));
                  return out;
                }));
      start.countDown();
      var first = futures.get(0).get();
      for (var future : futures) {
        var got = future.get();
        for (int i = 0; i < got.size(); i++) assertThat(got.get(i)).isSameAs(first.get(i));
      }
      assertThat(builds).hasValue(coefficients.families().size());
      assertThat(memo.size()).isEqualTo(coefficients.families().size());
    } finally {
      pool.shutdownNow();
    }
  }

  private static Pattern regex(CombatPowerBraceletModel.Family family) throws Exception {
    var method = CombatPowerBraceletModel.Family.class.getDeclaredMethod("regex");
    method.setAccessible(true);
    return (Pattern) method.invoke(family);
  }

  /** 고치기 전 Family.regex()가 부를 때마다 만들던 식. */
  private static String reference(String pattern) {
    var normalized = CombatPowerBraceletModel.compact(pattern);
    var builder = new StringBuilder("^");
    int at = 0;
    var holes = Pattern.compile("\\{[xy]\\}").matcher(normalized);
    while (holes.find()) {
      builder
          .append(Pattern.quote(normalized.substring(at, holes.start())))
          .append("(\\d+(?:\\.\\d+)?)");
      at = holes.end();
    }
    return builder.append(Pattern.quote(normalized.substring(at))).append('$').toString();
  }

  private static BigDecimal contribution(CombatPowerBraceletModel.Model model) {
    var without = model.without();
    return BigDecimal.ONE
        .subtract(without.ratio())
        .multiply(BigDecimal.valueOf(100))
        .setScale(2, RoundingMode.HALF_UP);
  }

  private static CombatPowerBraceletModel.Model model(
      int combatStats, int leap, List<String> effects) {
    var bracelet =
        new CharacterLoadout.Equipment(
            "팔찌",
            "테스트 팔찌",
            null,
            "고대",
            new CharacterLoadout.EquipmentDetail(
                null,
                null,
                null,
                4,
                new CharacterLoadout.PointBonus("도약", 18),
                List.of(),
                List.of(),
                List.of(),
                effects.stream()
                    .map(text -> new CharacterLoadout.BraceletEffect(text, EffectGrade.MID))
                    .toList()));
    var loadout =
        new CharacterLoadout(
            List.of(bracelet),
            null,
            null,
            null,
            new CharacterLoadout.ArkPassive(
                "진화", true, List.of(new CharacterLoadout.PassivePoint("도약", leap, "")), List.of()),
            null,
            List.of());
    // 치명·특화·신속 합이 combatStats가 되게 나눠 둔다.
    var stats = new ArrayList<CharacterProfile.Stat>();
    stats.add(new CharacterProfile.Stat("치명", String.valueOf(combatStats - 200), List.of()));
    stats.add(new CharacterProfile.Stat("특화", "100", List.of()));
    stats.add(new CharacterProfile.Stat("신속", "100", List.of()));
    return CombatPowerBraceletModel.of(coefficients, loadout, stats);
  }
}
