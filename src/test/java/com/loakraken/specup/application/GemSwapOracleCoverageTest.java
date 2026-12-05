package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.loakraken.CharacterTestFixture;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import com.loakraken.market.application.ArkGridGemPriceService;
import com.loakraken.market.application.ArkGridGemPriceSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 코어 젬 교체 비용의 결과 고정을 넓힌다(코드 리뷰 #1346 P3 둘). (1) 딜러 경로: 전투력 변화율로 고르고 끝 분포 열쇠가 공격력·추가 피해·보스 피해다. 같은 끝
 * 열쇠 캐시를 쓰므로 16진 기준 자료로 고정한다. (2) 높은 목표: 바꾼 뒤 포인트가 17~20까지 닿게 기본 포인트를 올려, 목표 15~20이 모두 줄을 낸다. 기준
 * 자료는 모두 끝 열쇠 캐시를 넣기 전 코드(de44bf91)에 이 시험을 붙여 돌린 출력이다.
 */
class GemSwapOracleCoverageTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final Instant AT = Instant.parse("2026-12-01T09:00:00Z");
  static final String DEALER_ORDER = "specup/dealer-swap-oracle.txt";
  static final String DEALER_CHAOS_HIGH = "specup/dealer-swap-oracle-chaos-high.txt";
  static final String SUPPORT_CHAOS_HIGH = "specup/support-swap-oracle-chaos-high.txt";

  private static final List<String> DEALER_OPTIONS = List.of("공격력", "추가 피해", "보스 피해", "낙인력");
  private static final List<String> SUPPORT_OPTIONS = List.of("아군 공격 강화", "아군 피해 강화", "낙인력", "공격력");

  private final CombatPowerSimulationService simulator = mock(CombatPowerSimulationService.class);

  /**
   * 젬·종류마다 다른 평가표. 이름 쌍마다 표가 달라(쌍 번호와 순서에 따라 기울기) 전투력 변화율이 젬·종류·상태마다 다르고, 기본 포인트는 baseFrom부터 젬·종류에
   * 따라 0~2를 더한다.
   */
  private static CombatPowerSimulationService.GemSwapEvaluator evaluator(
      int gem, String type, List<String> options, int baseFrom) {
    int seed = gem * 7 + type.length() * 3 + type.charAt(0) % 5;
    var core = new double[6];
    for (int p = 1; p <= 5; p++) core[p] = 1 + 0.002 * p + 0.0005 * (seed % 4) * p;
    var gems = new java.util.HashMap<String, double[][]>();
    int pair = 0;
    for (int i = 0; i < options.size(); i++)
      for (int j = i + 1; j < options.size(); j++) {
        var table = new double[6][6];
        for (int a = 1; a <= 5; a++)
          for (int b = 1; b <= 5; b++)
            table[a][b] = 1 + 0.001 * (a + b) + 0.0004 * pair * a - 0.0002 * (seed % 3) * b;
        gems.put(
            CombatPowerSimulationService.GemSwapEvaluator.pairKey(options.get(i), options.get(j)),
            table);
        pair++;
      }
    var levels = new java.util.HashMap<String, Integer>();
    for (int i = 0; i < options.size(); i++) levels.put(options.get(i), 5 + (seed + 3 * i) % 7);
    return new CombatPowerSimulationService.GemSwapEvaluator(
        0,
        gem,
        type,
        options,
        1 + seed % 3,
        new int[6],
        List.of(core),
        // 이름 순서가 고정된 맵: Map.copyOf는 JVM마다 도는 순서가 달라 딜러 변화율(meanGainPct의 합)의 마지막 비트가 흔들린다.
        List.of(java.util.Collections.unmodifiableMap(new java.util.TreeMap<>(gems))),
        new int[] {baseFrom + seed % 3},
        null,
        java.util.Collections.singletonList(Map.copyOf(levels)));
  }

  private static final CharacterLoadout.GridSlot ORDER_CORE =
      new CharacterLoadout.GridSlot(
          0,
          null,
          "질서의 해 코어 : 시험",
          10,
          "유물",
          List.of(
              new CharacterLoadout.GridGem(0, null, true, "영웅"),
              new CharacterLoadout.GridGem(1, null, true, "희귀"),
              new CharacterLoadout.GridGem(2, null, true, "영웅")),
          null,
          null);

  private static final CharacterLoadout.GridSlot CHAOS_CORE =
      new CharacterLoadout.GridSlot(
          1,
          null,
          "혼돈의 달 코어 : 시험",
          17,
          "유물",
          List.of(
              new CharacterLoadout.GridGem(0, null, true, "희귀"),
              new CharacterLoadout.GridGem(1, null, true, "영웅"),
              new CharacterLoadout.GridGem(2, null, true, "희귀")),
          null,
          null);

  private static List<ArkGridGemPriceService.Price> orderPrices() {
    var list = new ArrayList<ArkGridGemPriceService.Price>();
    long step = 0;
    for (var type : GemRankingService.ORDER_TYPES) {
      list.add(new ArkGridGemPriceService.Price(1, type, "영웅", 90_000 + 7_000 * step, AT));
      list.add(new ArkGridGemPriceService.Price(2, type, "희귀", 20_000 + 3_000 * step, AT));
      step++;
    }
    return list;
  }

  private static List<ArkGridGemPriceService.Price> chaosPrices() {
    var list = new ArrayList<ArkGridGemPriceService.Price>();
    long step = 0;
    for (var type : GemRankingService.CHAOS_TYPES) {
      list.add(new ArkGridGemPriceService.Price(1, type, "영웅", 110_000 + 9_000 * step, AT));
      list.add(new ArkGridGemPriceService.Price(2, type, "희귀", 18_000 + 4_000 * step, AT));
      step++;
    }
    return list;
  }

  /** 정해진 순서로 더하는 Δ서포터 점수(끝마다 값이 다르게). */
  private static final class Valuer implements CorePointPricing.SupportValuer {
    @Override
    public Double expectedDelta(Map<CorePointPricing.Outcome, Double> outcomes) {
      double sum = 0;
      for (var entry :
          outcomes.entrySet().stream()
              .sorted(Comparator.comparing(e -> e.getKey().toString()))
              .toList()) {
        var key = entry.getKey();
        double value =
            0.11 * key.point()
                + 0.031 * key.allyAttack()
                + 0.017 * key.allyDamage()
                + 0.023 * key.brand()
                - 1.7;
        sum += entry.getValue() * value;
      }
      return sum;
    }
  }

  private String run(
      List<String> options,
      int baseFrom,
      ArkGridGemPriceSource source,
      CharacterResult character,
      CharacterLoadout.GridSlot core,
      List<Integer> targets,
      CorePointPricing.SupportValuer valuer,
      String name)
      throws Exception {
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString()))
        .thenAnswer(call -> evaluator(call.getArgument(2), call.getArgument(3), options, baseFrom));
    var pricing = new GemSwapCorePointPricing(simulator, source);
    var swaps =
        valuer == null
            ? pricing.swaps(character, core, targets)
            : pricing.swaps(character, core, targets, valuer);
    var actual = GemSwapSupportOracleTest.render(swaps);
    // 고치기 전 코드에서 이 파일을 기준 자료로 만든다(build 아래에 남김).
    var written = Path.of("build", "oracle-" + name + ".txt");
    Files.createDirectories(written.getParent());
    Files.writeString(written, actual, StandardCharsets.UTF_8);
    assertThat(swaps).isNotEmpty();
    return actual;
  }

  private static String oracle(String path) throws Exception {
    var oracle = new ClassPathResource(path);
    assertThat(oracle.exists()).as("oracle " + path).isTrue();
    // 작업 사본의 줄 끝(CRLF)과 상관없이 비교한다.
    return oracle.getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n");
  }

  @Test
  void 딜러_질서_코어의_교체_비용과_끝_분포는_고치기_전_결과와_글자까지_같다() throws Exception {
    var actual =
        run(
            DEALER_OPTIONS,
            9,
            GemSwapOracleCoverageTest::orderPrices,
            character("소서리스"),
            ORDER_CORE,
            List.of(11, 12, 13, 14, 15, 16),
            null,
            "dealer-order");
    // 딜러 줄은 전투력 변화율이 있고 끝 열쇠는 딜러 젬 효과로 만든다.
    assertThat(actual).contains("support=false").doesNotContain("support=true");
    assertThat(actual).isEqualTo(oracle(DEALER_ORDER));
  }

  @Test
  void 딜러_혼돈_코어의_높은_목표도_고치기_전_결과와_글자까지_같다() throws Exception {
    var actual =
        run(
            DEALER_OPTIONS,
            13,
            GemSwapOracleCoverageTest::chaosPrices,
            character("소서리스"),
            CHAOS_CORE,
            List.of(15, 16, 17, 18, 19, 20),
            null,
            "dealer-chaos-high");
    assertThat(actual).contains("target=17 ", "target=18 ", "target=19 ", "target=20 ");
    assertThat(actual).isEqualTo(oracle(DEALER_CHAOS_HIGH));
  }

  @Test
  void 서포터_혼돈_코어의_높은_목표도_고치기_전_결과와_글자까지_같다() throws Exception {
    var actual =
        run(
            SUPPORT_OPTIONS,
            13,
            GemSwapOracleCoverageTest::chaosPrices,
            character("바드"),
            CHAOS_CORE,
            List.of(15, 16, 17, 18, 19, 20),
            new Valuer(),
            "support-chaos-high");
    assertThat(actual).contains("target=17 ", "target=18 ", "target=19 ", "target=20 ");
    assertThat(actual).isEqualTo(oracle(SUPPORT_CHAOS_HIGH));
  }

  /** 서포터 경우와 같은 원문(서포터 각성 노드가 있는 바드). 직업 이름만 바꾸면 서포터 직업이 아니라 딜러로 판정된다. */
  private static CharacterResult character(String className) throws Exception {
    var raw =
        MAPPER
            .readTree(
                new ClassPathResource("kraken-score/l07.json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    var profile =
        new CharacterProfile(
            "코어비용",
            "서버",
            className,
            70,
            new BigDecimal("1770.00"),
            new BigDecimal("4070.75"),
            null,
            null,
            null,
            null,
            List.of());
    return new CharacterResult(
        CharacterTestFixture.details(profile, ArmoryRawFixtures.loadout(raw), List.of()), AT);
  }
}
