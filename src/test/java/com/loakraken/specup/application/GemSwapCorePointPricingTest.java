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
import com.loakraken.character.domain.ArkGridGemProcessing;
import com.loakraken.character.domain.ArkGridGemTables;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import com.loakraken.market.application.ArkGridGemPriceService;
import com.loakraken.market.application.ArkGridGemPriceSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 코어 줄 비용 = 젬 교체 기대 비용(PM 총괄 12-01). 끝 분포(젬 순위와 같은 표)에서 '바꾼 뒤 코어 포인트 ≥ 목표 ∧ 의지력 맞음' 확률 p를 구하고, T는
 * p가 가장 큰 것, 비용 = (1 ÷ p) × (젬 시세 + 기대 가공 골드), 기대 페온 = (1 ÷ p) × 등급별 페온. 젬·종류·등급 가운데 가장 싼 것.
 */
class GemSwapCorePointPricingTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final Instant AT = Instant.parse("2026-12-01T09:00:00Z");
  private final CombatPowerSimulationService simulator = mock(CombatPowerSimulationService.class);
  private final ArkGridGemTables tables = ArkGridGemTables.load();
  private final ArkGridGemProcessing processing =
      new ArkGridGemProcessing(ArkGridGemProcessing.rules());

  private static final List<String> OPTIONS = List.of("공격력", "추가 피해", "보스 피해", "낙인력");

  /** 바꾼 뒤 코어 포인트 = base + 새 젬 포인트(1~5), 의지력 효율 minWill 이상이면 맞음. 전투력 비율은 1(변화 없음). */
  private static CombatPowerSimulationService.GemSwapEvaluator evaluator(int base, int minWill) {
    return evaluator(base, minWill, 0, 0);
  }

  /**
   * 전투력 비율 = (1 + coreStep × 새 포인트) × (1 + gemStep × (두 효과 레벨 합) − gemLoss). 옛 젬의 옵션이 빠지는 것은
   * gemLoss로 흉내 낸다.
   */
  private static CombatPowerSimulationService.GemSwapEvaluator evaluator(
      int base, int minWill, double gemStep, double gemLoss) {
    var core = new double[6];
    for (int p = 1; p <= 5; p++) core[p] = 1 + 0.002 * p;
    var gems = new java.util.HashMap<String, double[][]>();
    for (int i = 0; i < OPTIONS.size(); i++)
      for (int j = i + 1; j < OPTIONS.size(); j++) {
        var table = new double[6][6];
        for (int a = 1; a <= 5; a++)
          for (int b = 1; b <= 5; b++) table[a][b] = 1 + gemStep * (a + b) - gemLoss;
        gems.put(
            CombatPowerSimulationService.GemSwapEvaluator.pairKey(OPTIONS.get(i), OPTIONS.get(j)),
            table);
      }
    return new CombatPowerSimulationService.GemSwapEvaluator(
        0,
        0,
        "안정",
        OPTIONS,
        minWill,
        new int[6],
        List.of(core),
        List.of(java.util.Map.copyOf(gems)),
        new int[] {base},
        null);
  }

  /** 시험이 따로 구하는 조건부 기대 변화율: 같은 표, 성공한 끝(새 포인트 ≥ need)에서 T는 성공 확률이 가장 큰 것. */
  private double expectedGain(
      String grade, int need, CombatPowerSimulationService.GemSwapEvaluator evaluator) {
    double bestP = 0;
    double gain = Double.NaN;
    for (var table : tables.all(grade, false)) {
      double p = 0;
      double sum = 0;
      for (int w = 1; w <= 5; w++)
        for (int pt = need; pt <= 5; pt++)
          for (int e1 = 1; e1 <= 5; e1++)
            for (int e2 = 1; e2 <= 5; e2++) {
              int t = processing.index(new int[] {w, pt, e1, e2});
              double weight = table.terminal()[t] / processing.permutations(t);
              // 이름 쌍 12가지를 고르게: 이 시험의 표는 이름과 상관없어 한 쌍과 같다.
              double ratio = evaluator.ratio(w, pt, OPTIONS.get(0), e1, OPTIONS.get(1), e2);
              p += weight;
              sum += weight * (ratio - 1) * 100;
            }
      if (p > bestP + 1e-15) {
        bestP = p;
        gain = sum / p;
      }
    }
    return gain;
  }

  private static final CharacterLoadout.GridSlot CORE =
      new CharacterLoadout.GridSlot(
          0,
          null,
          "질서의 해 코어 : 시험",
          10,
          "유물",
          List.of(new CharacterLoadout.GridGem(0, null, true, "영웅")),
          null,
          null);

  private GemSwapCorePointPricing pricing(List<ArkGridGemPriceService.Price> prices) {
    ArkGridGemPriceSource source = () -> prices;
    return new GemSwapCorePointPricing(simulator, source);
  }

  private static List<ArkGridGemPriceService.Price> prices(long hero, long rare) {
    var list = new ArrayList<ArkGridGemPriceService.Price>();
    for (var type : GemRankingService.ORDER_TYPES) {
      list.add(new ArkGridGemPriceService.Price(1, type, "영웅", hero, AT));
      list.add(new ArkGridGemPriceService.Price(2, type, "희귀", rare, AT));
    }
    return list;
  }

  /** 시험이 따로 구하는 기대 비용: 같은 표에서 p를 다시 세고 T는 p가 가장 큰 것. */
  private double expectedGold(String grade, int need, long price) {
    double bestP = 0;
    double gold = Double.NaN;
    for (var table : tables.all(grade, false)) {
      double p = 0;
      for (int w = 1; w <= 5; w++)
        for (int pt = 1; pt <= 5; pt++)
          for (int e1 = 1; e1 <= 5; e1++)
            for (int e2 = 1; e2 <= 5; e2++) {
              if (pt < need) continue;
              int t = processing.index(new int[] {w, pt, e1, e2});
              p += table.terminal()[t] / processing.permutations(t);
            }
      if (p > bestP + 1e-15) {
        bestP = p;
        gold = (price + table.expectedGold()) / p;
      }
    }
    return gold;
  }

  @Test
  void 목표를_맞출_기대_비용은_같은_표에서_구한_값과_같고_목표가_높을수록_비싸다() throws Exception {
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString()))
        .thenReturn(evaluator(10, 1));
    // 희귀가 훨씬 비싸면 영웅만 고른다.
    var costs = pricing(prices(100_000, 100_000_000)).swaps(dealer(), CORE, List.of(14, 15));
    assertThat(costs).containsOnlyKeys(14, 15);
    var c14 = costs.get(14).cost();
    assertThat(c14.code()).isEqualTo("CORE_GEM_SWAP_EXPECTED");
    assertThat(c14.status()).isEqualTo("OK");
    assertThat(c14.basis())
        .isEqualTo(com.loakraken.specup.domain.SpecUpCost.CORE_GEM_SWAP_BASIS)
        .contains("페온은 골드에 넣지 않았고")
        .contains("실제보다 높을 수 있어요");
    assertThat(c14.priceObservedAt()).isEqualTo(AT);
    // 14 = 10 + 새 젬 포인트 4 이상.
    assertThat(c14.exact())
        .isCloseTo(expectedGold("HERO", 4, 100_000), org.assertj.core.data.Offset.offset(1e-6));
    assertThat(c14.amount()).isEqualTo(Math.round(c14.exact()));
    // 기대 페온 = 기대 젬 수 × 영웅 12.
    double gems14 = c14.exact() / (100_000 + bestTableGold("HERO", 4));
    assertThat(c14.pheonCount())
        .isEqualByComparingTo(
            BigDecimal.valueOf(gems14 * 12).setScale(2, java.math.RoundingMode.HALF_UP));
    // 15는 포인트 5가 필요해 더 비싸다.
    assertThat(costs.get(15).cost().exact()).isGreaterThan(c14.exact());
  }

  @Test
  void 닿을_수_없거나_의지력이_맞지_않거나_시세가_없거나_서포터면_값이_없다() throws Exception {
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString()))
        .thenReturn(evaluator(10, 1));
    // 17 = 10 + 7: 새 젬 포인트는 5까지라 닿을 수 없다.
    assertThat(pricing(prices(100_000, 50_000)).swaps(dealer(), CORE, List.of(17))).isEmpty();
    // 시세가 없다.
    assertThat(pricing(List.of()).swaps(dealer(), CORE, List.of(14))).isEmpty();
    // 서포터는 젬 순위처럼 매기지 않는다(비용 미확정 그대로).
    assertThat(pricing(prices(100_000, 50_000)).swaps(character("l07", "바드"), CORE, List.of(14)))
        .isEmpty();
    // 의지력 효율 6 이상이어야 맞음 → 어느 끝도 맞지 않는다.
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString()))
        .thenReturn(evaluator(10, 6));
    assertThat(pricing(prices(100_000, 50_000)).swaps(dealer(), CORE, List.of(14))).isEmpty();
  }

  @Test
  void 등급_가운데_더_싼_쪽을_고른다() throws Exception {
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString()))
        .thenReturn(evaluator(10, 1));
    var heroCheap =
        pricing(prices(1_000, 100_000_000)).swaps(dealer(), CORE, List.of(14)).get(14).cost();
    var rareCheap =
        pricing(prices(100_000_000, 1_000)).swaps(dealer(), CORE, List.of(14)).get(14).cost();
    assertThat(heroCheap.exact())
        .isCloseTo(expectedGold("HERO", 4, 1_000), org.assertj.core.data.Offset.offset(1e-6));
    assertThat(rareCheap.exact())
        .isCloseTo(expectedGold("RARE", 4, 1_000), org.assertj.core.data.Offset.offset(1e-6));
  }

  /** 계획 (a) 1단계: 기대 변화율은 같은 표·같은 T에서 시험이 따로 센 조건부 기대값과 같고, 가정한 교체(젬 번호·종류·등급)를 준다. */
  @Test
  void 기대_변화율은_성공한_끝의_조건부_기대값이고_가정한_교체를_준다() throws Exception {
    var evaluator = evaluator(10, 1, 0.003, 0);
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString())).thenReturn(evaluator);

    var swap = pricing(prices(100_000, 100_000_000)).swaps(dealer(), CORE, List.of(14)).get(14);

    assertThat(swap.expectedGainPct())
        .isCloseTo(expectedGain("HERO", 4, evaluator), org.assertj.core.data.Offset.offset(1e-9))
        .isPositive();
    assertThat(swap.gemIndex()).isZero();
    assertThat(swap.grade()).isEqualTo("HERO");
    assertThat(GemRankingService.ORDER_TYPES).contains(swap.type());
  }

  /** 빠른 평균(meanGainPct)은 이름 순서가 다른 쌍까지 ratio()를 12번 부른 평균과 같다(표가 비대칭일 때). */
  @Test
  void 빠른_평균은_순서_있는_이름_쌍_12가지_ratio_평균과_같다() {
    var core = new double[6];
    for (int p = 1; p <= 5; p++) core[p] = 1 + 0.002 * p;
    var gems = new java.util.HashMap<String, double[][]>();
    int k = 0;
    for (int i = 0; i < OPTIONS.size(); i++)
      for (int j = i + 1; j < OPTIONS.size(); j++) {
        var table = new double[6][6];
        for (int a = 1; a <= 5; a++)
          for (int b = 1; b <= 5; b++) table[a][b] = 1 + 0.003 * a + 0.001 * b + 0.0005 * k;
        gems.put(
            CombatPowerSimulationService.GemSwapEvaluator.pairKey(OPTIONS.get(i), OPTIONS.get(j)),
            table);
        k++;
      }
    var evaluator =
        new CombatPowerSimulationService.GemSwapEvaluator(
            0,
            0,
            "안정",
            OPTIONS,
            1,
            new int[6],
            List.of(core),
            List.of(java.util.Map.copyOf(gems)),
            new int[] {10},
            null);
    for (int e1 = 1; e1 <= 5; e1++)
      for (int e2 = 1; e2 <= 5; e2++) {
        double sum = 0;
        for (var a : OPTIONS)
          for (var b : OPTIONS)
            if (!a.equals(b)) sum += (evaluator.ratio(3, 4, a, e1, b, e2) - 1) * 100;
        assertThat(evaluator.meanGainPct(3, 4, e1, e2))
            .isCloseTo(sum / 12, org.assertj.core.data.Offset.offset(1e-12));
      }
  }

  /** 코어 포인트 → 효과 구간 시작(사이 포인트는 아래 구간, 등급 상한까지). 크라켄 점수 코어 표는 구간 포인트만 있다. */
  @Test
  void 코어_포인트는_효과_구간_시작으로_내리고_등급_상한에서_멈춘다() {
    assertThat(GemSwapCorePointPricing.tierPoint(15, "유물")).isEqualTo(14);
    assertThat(GemSwapCorePointPricing.tierPoint(16, "고대")).isEqualTo(14);
    assertThat(GemSwapCorePointPricing.tierPoint(17, "고대")).isEqualTo(17);
    assertThat(GemSwapCorePointPricing.tierPoint(19, "유물")).isEqualTo(19);
    assertThat(GemSwapCorePointPricing.tierPoint(23, "고대")).isEqualTo(20);
    assertThat(GemSwapCorePointPricing.tierPoint(16, "전설")).isEqualTo(14);
    assertThat(GemSwapCorePointPricing.tierPoint(12, "영웅")).isEqualTo(10);
  }

  /**
   * 계획 (a) 2단계: 고른 교체의 끝 분포는 가중 합 1이고, 끝마다 세 젬 효과 레벨 = 상태 레벨 + 새 두 옵션(이름이 맞을 때). 새 옵션 둘 가운데 적어도 하나는
   * 세 효과 가운데 하나라 상태 레벨 그대로인 끝은 없다. 포인트는 구간 시작이다.
   */
  @Test
  void 교체_끝_분포는_가중_합이_1이고_레벨은_상태_레벨에_새_옵션을_더한_값이다() throws Exception {
    var plain = evaluator(10, 1, 0.003, 0);
    var withLevels =
        new CombatPowerSimulationService.GemSwapEvaluator(
            0,
            0,
            "안정",
            OPTIONS,
            1,
            new int[6],
            plain.coreRatios(),
            plain.gemsRatios(),
            new int[] {10},
            null,
            java.util.Collections.singletonList(
                java.util.Map.of("공격력", 10, "추가 피해", 20, "보스 피해", 5, "낙인력", 7)));
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString())).thenReturn(withLevels);

    var swap = pricing(prices(100_000, 100_000_000)).swaps(dealer(), CORE, List.of(14)).get(14);

    var outcomes = swap.outcomes();
    assertThat(outcomes).isNotEmpty();
    assertThat(outcomes.values().stream().mapToDouble(Double::doubleValue).sum())
        .isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-9));
    for (var key : outcomes.keySet()) {
      // 바꾼 뒤 포인트 14·15는 모두 구간 14(유물).
      assertThat(key.point()).isEqualTo(14);
      assertThat(key.attack()).isBetween(10, 15);
      assertThat(key.addDamage()).isBetween(20, 25);
      assertThat(key.bossDamage()).isBetween(5, 10);
      int raised =
          (key.attack() > 10 ? 1 : 0)
              + (key.addDamage() > 20 ? 1 : 0)
              + (key.bossDamage() > 5 ? 1 : 0);
      assertThat(raised).isBetween(1, 2);
    }
    // 상태 레벨을 모르는 평가표(예전 생성자)는 분포가 없다.
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString())).thenReturn(plain);
    assertThat(
            pricing(prices(100_000, 100_000_000))
                .swaps(dealer(), CORE, List.of(14))
                .get(14)
                .outcomes())
        .isNull();
  }

  /** PM 총괄 12-01 (1): 젬·종류·등급 가운데 골드당 기대 이득이 가장 큰 교체(가장 싼 교체가 아님). */
  @Test
  void 골드당_기대_이득이_가장_큰_교체를_고른다() throws Exception {
    // 안정: 거의 이득 없음(싸다), 견고: 이득이 크다(조금 비싸다).
    when(simulator.gemSwapEvaluator(
            any(), anyInt(), anyInt(), org.mockito.ArgumentMatchers.eq("안정")))
        .thenReturn(evaluator(10, 1, 0.0001, 0));
    when(simulator.gemSwapEvaluator(
            any(), anyInt(), anyInt(), org.mockito.ArgumentMatchers.eq("견고")))
        .thenReturn(evaluator(10, 1, 0.01, 0));
    var list = new ArrayList<ArkGridGemPriceService.Price>();
    list.add(new ArkGridGemPriceService.Price(1, "안정", "영웅", 100_000, AT));
    list.add(new ArkGridGemPriceService.Price(2, "견고", "영웅", 120_000, AT));

    var swap = pricing(list).swaps(dealer(), CORE, List.of(14)).get(14);

    assertThat(swap.type()).isEqualTo("견고");
    // 가장 싼 교체(안정)보다 비싸다.
    var cheapest = pricing(list.subList(0, 1)).swaps(dealer(), CORE, List.of(14)).get(14);
    assertThat(swap.cost().exact()).isGreaterThan(cheapest.cost().exact());
    assertThat(swap.expectedGainPct() / swap.cost().exact())
        .isGreaterThan(cheapest.expectedGainPct() / cheapest.cost().exact());
  }

  /** 바꾸는 젬의 옵션이 빠져 모든 교체가 손해면 덜 잃는 교체를 그 값(음수) 그대로 준다(PM 총괄 12-01). */
  @Test
  void 모든_교체가_손해면_덜_잃는_교체를_음수_그대로_준다() throws Exception {
    when(simulator.gemSwapEvaluator(
            any(), anyInt(), anyInt(), org.mockito.ArgumentMatchers.eq("안정")))
        .thenReturn(evaluator(10, 1, 0.001, 0.08));
    when(simulator.gemSwapEvaluator(
            any(), anyInt(), anyInt(), org.mockito.ArgumentMatchers.eq("견고")))
        .thenReturn(evaluator(10, 1, 0.001, 0.03));
    var list = new ArrayList<ArkGridGemPriceService.Price>();
    list.add(new ArkGridGemPriceService.Price(1, "안정", "영웅", 1_000, AT));
    list.add(new ArkGridGemPriceService.Price(2, "견고", "영웅", 500_000, AT));

    var swap = pricing(list).swaps(dealer(), CORE, List.of(14)).get(14);

    assertThat(swap.expectedGainPct()).isNegative();
    // 싼 안정이 아니라 덜 잃는 견고.
    assertThat(swap.type()).isEqualTo("견고");
  }

  private double bestTableGold(String grade, int need) {
    double bestP = 0;
    double gold = Double.NaN;
    for (var table : tables.all(grade, false)) {
      double p = 0;
      for (int w = 1; w <= 5; w++)
        for (int pt = need; pt <= 5; pt++)
          for (int e1 = 1; e1 <= 5; e1++)
            for (int e2 = 1; e2 <= 5; e2++) {
              int t = processing.index(new int[] {w, pt, e1, e2});
              p += table.terminal()[t] / processing.permutations(t);
            }
      if (p > bestP + 1e-15) {
        bestP = p;
        gold = table.expectedGold();
      }
    }
    return gold;
  }

  /** 표본 A 원문(l01, 딜러)의 스냅숏(역할 판정에만 쓴다). */
  private static CharacterResult dealer() throws Exception {
    return character("l01", "블레이드");
  }

  private static CharacterResult character(String id, String className) throws Exception {
    var raw =
        MAPPER
            .readTree(
                new ClassPathResource("kraken-score/" + id + ".json")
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
