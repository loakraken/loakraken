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
 * 스펙업 스위치는 요청(또는 요청 밖 일) 처음에 한 번 읽어 아래로 넘긴다(PM 총괄 12-07 S8). 묶음 캐릭터(스텁 원문)로 본다.
 *
 * <ul>
 *   <li>줄 상세 목록·추천 순서·예열 한 번은 스위치마다 설정을 한 번만 읽는다(줄·후보 수와 상관없음). 목록은 만든 뒤 지문까지 두 번 이하.
 *   <li>스위치마다: 두 요청 사이에 바꾸면 둘째 요청의 답이 바뀌고, 되돌리면 다음 요청이 처음 답과 같다.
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

  private Counting install(Map<String, Object> values) {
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
  void 줄_상세_목록과_추천_순서와_예열은_스위치마다_설정을_한_번만_읽는다() {
    when(auctions.cachedGems()).thenReturn(List.of());
    var snapshot = sample.sample();
    var source = install(BASE);

    var detail =
        readsDuring(
            source, () -> specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 200, null, true));
    assertThat(detail).isEqualTo(each(1));

    // 줄이 여럿인 답이어야 '줄마다 다시 읽지 않음'을 가른다.
    assertThat(specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 200, null, true).candidates())
        .hasSizeGreaterThan(5);

    for (var pick : SpecUpGoalService.Pick.values()) {
      var path = readsDuring(source, () -> goal.uncachedPath(snapshot, pick, 8));
      assertThat(path).as("%s", pick).isEqualTo(each(1));
    }

    // 예열은 요청 밖 일: 세 순서를 돌아도 일 처음에 한 번.
    var warm =
        readsDuring(source, () -> goal.warmUp(snapshot, System.nanoTime() + 60_000_000_000L));
    assertThat(warm).isEqualTo(each(1));

    // 목록(캐시 길): 만들기 전 지문과 만든 뒤 지문(만드는 동안 바뀐 스위치를 보는 확인)까지 두 번 이하.
    var list =
        readsDuring(
            source, () -> specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 20, null, false));
    assertThat(list.values()).allMatch(times -> times >= 1 && times <= 2);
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

  /**
   * 한 요청씩: 줄 상세 목록 두 기준, 추천 순서 두 기준, 목록 캐시 키(요청이 처음에 읽은 스위치로 만드는 지문). 묶음 캐릭터에는 상급 재련·아바타 등급 줄이 없어 그
   * 두 스위치는 캐시 키로 갈린다(다음 요청이 옛 스위치로 만든 목록을 다시 쓰지 않음). 그 줄 값이 요청 사이에 바뀌는 것은
   * SpecUpAvatarGradeRowsIntegrationTest와 SpecUpAdvancedRefineSwitchIntegrationTest가 본다.
   */
  private Supplier<String> answers(CharacterResult snapshot) {
    return () -> {
      var efficiency = specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 200, null, true);
      var kraken = specUp.guide(snapshot, SpecUpService.Sort.KRAKEN, 200, null, true);
      var path = goal.uncachedPath(snapshot, SpecUpGoalService.Pick.EFFICIENCY, 8);
      var krakenPath = goal.uncachedPath(snapshot, SpecUpGoalService.Pick.KRAKEN, 8);
      // 시간 상한으로 잘린 순서는 두 번 계산이 다를 수 있어 비교에 쓰지 않는다.
      assertThat(path.stopReasonCode()).isNotEqualTo("TIME_LIMIT");
      assertThat(krakenPath.stopReasonCode()).isNotEqualTo("TIME_LIMIT");
      var key = specUp.guideSignature(snapshot, SpecUpService.Sort.EFFICIENCY, null);
      return efficiency + "\n" + kraken + "\n" + path + "\n" + krakenPath + "\n" + key;
    };
  }

  @ParameterizedTest(name = "{0}={1}")
  @MethodSource("flips")
  void 두_요청_사이에_스위치를_바꾸면_둘째_요청이_바뀌고_되돌리면_처음과_같다(String key, String flipped) {
    when(auctions.cachedGems()).thenReturn(List.of());
    var snapshot = sample.sample();
    var answers = answers(snapshot);

    install(BASE);
    var first = answers.get();

    var changed = new HashMap<>(BASE);
    changed.put(key, flipped);
    install(changed);
    var second = answers.get();
    assertThat(second).as("%s=%s", key, flipped).isNotEqualTo(first);

    install(BASE);
    assertThat(answers.get()).as("%s 되돌림", key).isEqualTo(first);
  }
}
