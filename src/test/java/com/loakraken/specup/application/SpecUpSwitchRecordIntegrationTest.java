package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.loakraken.TestcontainersConfiguration;
import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.WarmupCharacterPort;
import com.loakraken.market.application.MarketAuctionService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 스펙업 스위치는 api가 시작할 때 한 번 읽고 요청은 설정을 읽지 않는다(PM 총괄 12-07 S8·S12). 묶음 캐릭터(스텁 원문)로 본다.
 *
 * <ul>
 *   <li>줄 상세 목록·목록(캐시 길)·추천 순서·예열은 스위치 설정을 한 번도 읽지 않는다.
 *   <li>설정 원천을 더해도 다시 읽기 전에는 답이 그대로다(시작할 때 읽은 값을 씀).
 *   <li>스위치마다: 바꾸고 다시 읽으면(시험 전용) 답이 바뀌고, 되돌리고 다시 읽으면 처음 답과 같다. 시험마다 원천을 빼고 다시 읽어 같은 맥락을 쓰는 다음 시험에
 *       바뀐 값이 남지 않는다.
 * </ul>
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spec-up.enabled=true",
      "kraken-score.enabled=true",
      "combat-power-sim.enabled=true",
      "combat-power-sim.avatar-grade.enabled=true",
      "spec-up.support-order.enabled=true",
      "spec-up.polish-cp.enabled=true",
      "spec-up.stone-cp.enabled=true",
      "spec-up.karma-cp.enabled=true",
      "spec-up.polish-path.enabled=true"
    })
class SpecUpSwitchRecordIntegrationTest {
  private static final String SOURCE = "switch-record-test";

  /** 스펙업 요청이 읽는 스위치와 이 시험의 기본값(위 properties와 같음). */
  private static final Map<String, Object> BASE =
      Map.ofEntries(
          Map.entry("spec-up.arm-guard.enabled", "true"),
          Map.entry("spec-up.advanced-refine-cost.enabled", "false"),
          Map.entry("spec-up.polish-cp.enabled", "true"),
          Map.entry("spec-up.stone-cp.enabled", "true"),
          Map.entry("spec-up.avatar-grade.enabled", "false"),
          Map.entry("spec-up.karma-cp.enabled", "true"),
          Map.entry("spec-up.polish-path.enabled", "true"),
          Map.entry("spec-up.support-order.enabled", "true"),
          Map.entry("spec-up.core-path.enabled", "false"),
          Map.entry("spec-up.removed-kinds", ""),
          Map.entry("combat-power.kill.spec-up", "false"),
          Map.entry("combat-power.raw-shape-guard.enforce", "false"));

  @Autowired SpecUpService specUp;
  @Autowired SpecUpGoalService goal;
  @Autowired WarmupCharacterPort sample;
  @Autowired ConfigurableEnvironment environment;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;

  @AfterEach
  void 정리() {
    environment.getPropertySources().remove(SOURCE);
    specUp.rebindSwitchesForTest();
  }

  /** 맨 앞 설정 원천: 값을 주고, 위 스위치를 몇 번 읽었는지 센다. */
  static final class Counting extends MapPropertySource {
    final Map<String, Integer> reads = new ConcurrentHashMap<>();

    Counting(Map<String, Object> values) {
      super(SOURCE, values);
    }

    @Override
    public Object getProperty(String name) {
      if (BASE.containsKey(name)) reads.merge(name, 1, Integer::sum);
      return super.getProperty(name);
    }
  }

  /** 설정 원천을 바꾸고 스위치를 다시 읽는다(시험 전용, 운영은 시작할 때 한 번). */
  private Counting install(Map<String, Object> values) {
    var source = installWithoutRebind(values);
    specUp.rebindSwitchesForTest();
    return source;
  }

  private Counting installWithoutRebind(Map<String, Object> values) {
    environment.getPropertySources().remove(SOURCE);
    var source = new Counting(values);
    environment.getPropertySources().addFirst(source);
    return source;
  }

  /** 일 하나를 돌리는 동안 스위치마다 읽은 횟수(설정 한 번 읽기가 원천을 몇 번 부르는지로 나눔). */
  private Map<String, Integer> readsDuring(Counting source, Runnable work) {
    source.reads.clear();
    // 설정 한 번 읽기가 이 원천을 몇 번 부르는지(Spring 내부 사정)를 먼저 잰다.
    environment.getProperty("spec-up.arm-guard.enabled", Boolean.class, true);
    int perLookup = source.reads.getOrDefault("spec-up.arm-guard.enabled", 0);
    assertThat(perLookup).as("원천이 설정 읽기를 본다").isPositive();
    source.reads.clear();
    work.run();
    var result = new HashMap<String, Integer>();
    for (var key : BASE.keySet()) {
      int raw = source.reads.getOrDefault(key, 0);
      assertThat(raw % perLookup).as(key).isZero();
      result.put(key, raw / perLookup);
    }
    return result;
  }

  private static Map<String, Integer> each(int times) {
    var result = new HashMap<String, Integer>();
    for (var key : BASE.keySet()) result.put(key, times);
    return result;
  }

  @Test
  void 줄_상세_목록과_목록과_추천_순서와_예열은_스위치_설정을_읽지_않는다() {
    when(auctions.cachedGems()).thenReturn(List.of());
    var snapshot = sample.sample();
    var source = install(BASE);

    var detail =
        readsDuring(
            source, () -> specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 200, null, true));
    assertThat(detail).isEqualTo(each(0));

    // 줄이 여럿인 답이어야 '줄마다 다시 읽지 않음'을 가른다.
    assertThat(specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 200, null, true).candidates())
        .hasSizeGreaterThan(5);

    for (var pick : SpecUpGoalService.Pick.values()) {
      var path = readsDuring(source, () -> goal.uncachedPath(snapshot, pick, 8));
      assertThat(path).as("%s", pick).isEqualTo(each(0));
    }

    // 예열은 요청 밖 일: 세 순서를 돌아도 읽지 않는다.
    var warm =
        readsDuring(source, () -> goal.warmUp(snapshot, System.nanoTime() + 60_000_000_000L));
    assertThat(warm).isEqualTo(each(0));

    // 목록(캐시 길): 만들기 전 지문과 만든 뒤 지문 모두 시작할 때 읽은 한 벌을 쓴다(S8에서는 두 번까지 읽었다).
    var list =
        readsDuring(
            source, () -> specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 20, null, false));
    assertThat(list).isEqualTo(each(0));
  }

  /** 다시 읽기 없이 설정 원천만 더하면 답이 그대로다 — 스위치는 시작할 때 읽은 값이다(PM 총괄 12-07 S12 조건 3). */
  @ParameterizedTest(name = "{0}={1}")
  @MethodSource("flips")
  void 다시_읽지_않으면_설정_원천을_더해도_답이_그대로다(String key, String flipped) {
    when(auctions.cachedGems()).thenReturn(List.of());
    var snapshot = sample.sample();
    var answers = answers(snapshot);

    install(BASE);
    var first = answers.get();

    var changed = new HashMap<>(BASE);
    changed.put(key, flipped);
    installWithoutRebind(changed);
    var second = answers.get();
    assertThat(second.text()).as("%s=%s, 다시 읽지 않음", key, flipped).isEqualTo(first.text());
  }

  static Stream<Arguments> flips() {
    return Stream.of(
        Arguments.of("spec-up.arm-guard.enabled", "false"),
        Arguments.of("spec-up.advanced-refine-cost.enabled", "true"),
        Arguments.of("spec-up.polish-cp.enabled", "false"),
        Arguments.of("spec-up.stone-cp.enabled", "false"),
        Arguments.of("spec-up.avatar-grade.enabled", "true"),
        Arguments.of("spec-up.karma-cp.enabled", "false"),
        Arguments.of("spec-up.polish-path.enabled", "false"),
        Arguments.of("spec-up.support-order.enabled", "false"),
        Arguments.of(
            "spec-up.removed-kinds",
            "EQUIPMENT_ADVANCED_REFINE,EQUIPMENT_QUALITY,POLISH,ABILITY_STONE,KARMA_LEVEL"),
        Arguments.of("combat-power.kill.spec-up", "true"));
  }

  /** 한 요청의 답: 줄 상세 목록 두 기준, 추천 순서 두 기준, 목록 캐시 키(요청이 처음에 읽은 스위치로 만드는 지문). */
  record Answer(
      SpecUpService.Guide efficiency,
      SpecUpService.Guide kraken,
      SpecUpGoalService.Path path,
      SpecUpGoalService.Path krakenPath,
      String key) {
    String text() {
      return efficiency + "\n" + kraken + "\n" + path + "\n" + krakenPath + "\n" + key;
    }

    /** 목록 줄 가운데 이 종류(빼기 종류: 팔 보호구 재련은 ARM_GUARD). */
    List<SpecUpService.Candidate> rows(String kind) {
      return efficiency.candidates().stream()
          .filter(
              row ->
                  kind.equals(
                      SpecUpRemovedKinds.kindOf(
                          row.kind(), row.change() == null ? null : row.change().kind().name())))
          .toList();
    }

    boolean steps(String kind) {
      return Stream.concat(path.steps().stream(), krakenPath.steps().stream())
          .anyMatch(step -> kind.equals(step.kind()));
    }

    /** 이 종류 줄이 있고 하나라도 Δ전투력을 낸다. */
    boolean rowsWithCp(String kind) {
      return rows(kind).stream().anyMatch(row -> row.deltaCombatPower() != null);
    }
  }

  private Supplier<Answer> answers(CharacterResult snapshot) {
    return () -> {
      var efficiency = specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 200, null, true);
      var kraken = specUp.guide(snapshot, SpecUpService.Sort.KRAKEN, 200, null, true);
      var path = goal.uncachedPath(snapshot, SpecUpGoalService.Pick.EFFICIENCY, 8);
      var krakenPath = goal.uncachedPath(snapshot, SpecUpGoalService.Pick.KRAKEN, 8);
      // 시간 상한으로 잘린 순서는 두 번 계산이 다를 수 있어 비교에 쓰지 않는다.
      assertThat(path.stopReasonCode()).isNotEqualTo("TIME_LIMIT");
      assertThat(krakenPath.stopReasonCode()).isNotEqualTo("TIME_LIMIT");
      var key = specUp.guideSignature(snapshot, SpecUpService.Sort.EFFICIENCY, null);
      return new Answer(efficiency, kraken, path, krakenPath, key);
    };
  }

  /** 지문의 스위치 칸(ag pc sc kc pp so acg pf av 순서). */
  private static final java.util.regex.Pattern AVATAR_ON =
      java.util.regex.Pattern.compile("(ag|-)(pc|-)(sc|-)(kc|-)(pp|-)(so|-)(acg|-)(pf|-)av");

  private static final java.util.regex.Pattern SWITCHES =
      java.util.regex.Pattern.compile(":(ag|-)(pc|-)(sc|-)(kc|-)(pp|-)(so|-)(acg|-)(pf|-)(av|-)");

  /** 스위치마다 그 스위치가 바꾸는 칸을 계산 결과에서 본다(코드 리뷰 #1401 P3-1: 지문만 바뀌고 계산은 옛 값인 경우를 가른다). */
  private static void affected(String key, Answer before, Answer after) {
    switch (key) {
      case "spec-up.arm-guard.enabled" -> {
        assertThat(before.rows("ARM_GUARD")).isNotEmpty();
        assertThat(after.rows("ARM_GUARD")).isEmpty();
        assertThat(after.steps("ARM_GUARD")).isFalse();
      }
      case "spec-up.polish-cp.enabled" -> {
        assertThat(before.rowsWithCp("POLISH")).isTrue();
        assertThat(after.rows("POLISH")).isNotEmpty();
        assertThat(after.rowsWithCp("POLISH")).isFalse();
      }
      // 묶음 캐릭터는 스톤·카르마 스위치를 켜도 그 줄에 Δ전투력이 나오지 않아 지문 칸으로 본다. 줄 값이 요청 사이에 바뀌는 것은
      // SpecUpStoneCpIntegrationTest·SpecUpKarmaCpIntegrationTest의 전환 시험이 본다.
      case "spec-up.stone-cp.enabled" -> {
        assertThat(SWITCHES.matcher(before.key()).results().map(m -> m.group(3)))
            .containsOnly("sc");
        assertThat(SWITCHES.matcher(after.key()).results().map(m -> m.group(3))).containsOnly("-");
      }
      case "spec-up.karma-cp.enabled" -> {
        assertThat(SWITCHES.matcher(before.key()).results().map(m -> m.group(4)))
            .containsOnly("kc");
        assertThat(SWITCHES.matcher(after.key()).results().map(m -> m.group(4))).containsOnly("-");
        assertThat(after.steps("KARMA_LEVEL")).isFalse();
      }
      case "spec-up.polish-path.enabled" -> {
        assertThat(before.steps("POLISH")).isTrue();
        assertThat(after.steps("POLISH")).isFalse();
      }
      case "spec-up.support-order.enabled" -> {
        assertThat(before.kraken().supportOrderAvailable()).isTrue();
        assertThat(before.krakenPath().pick()).isEqualTo("KRAKEN");
        assertThat(after.kraken().supportOrderAvailable()).isFalse();
        assertThat(after.krakenPath().pick()).isEqualTo("EFFICIENCY");
      }
      case "spec-up.removed-kinds" -> {
        for (var kind : List.of("EQUIPMENT_QUALITY", "ABILITY_STONE", "KARMA_LEVEL", "POLISH")) {
          assertThat(after.rows(kind)).as(kind).isEmpty();
          assertThat(after.steps(kind)).as(kind).isFalse();
        }
        assertThat(
                List.of("EQUIPMENT_QUALITY", "ABILITY_STONE", "KARMA_LEVEL", "POLISH").stream()
                    .anyMatch(kind -> !before.rows(kind).isEmpty()))
            .isTrue();
      }
      case "combat-power.kill.spec-up" -> {
        assertThat(before.efficiency().candidates()).isNotEmpty();
        assertThat(after.efficiency().candidates()).isEmpty();
        assertThat(after.kraken().krakenSortUnavailableReason())
            .isEqualTo("GAME_UPDATE_UNSUPPORTED");
      }
      // 묶음 캐릭터에 줄이 없는 둘은 요청이 읽은 스위치가 지문에 들어간 칸으로 본다.
      case "spec-up.advanced-refine-cost.enabled" -> {
        assertThat(before.key()).contains("adv-off");
        assertThat(after.key()).doesNotContain("adv-off");
      }
      case "spec-up.avatar-grade.enabled" -> {
        assertThat(AVATAR_ON.matcher(before.key()).find()).isFalse();
        assertThat(AVATAR_ON.matcher(after.key()).find()).isTrue();
      }
      default -> throw new AssertionError("no field check for " + key);
    }
  }

  @ParameterizedTest(name = "{0}={1}")
  @MethodSource("flips")
  void 스위치를_바꾸고_다시_읽으면_답이_바뀌고_되돌리면_처음과_같다(String key, String flipped) {
    when(auctions.cachedGems()).thenReturn(List.of());
    var snapshot = sample.sample();
    var answers = answers(snapshot);

    install(BASE);
    var first = answers.get();

    var changed = new HashMap<>(BASE);
    changed.put(key, flipped);
    install(changed);
    var second = answers.get();
    assertThat(second.text()).as("%s=%s", key, flipped).isNotEqualTo(first.text());
    affected(key, first, second);

    install(BASE);
    var back = answers.get();
    assertThat(back.text()).as("%s 되돌림", key).isEqualTo(first.text());
    affected(key, back, second);
  }
}
