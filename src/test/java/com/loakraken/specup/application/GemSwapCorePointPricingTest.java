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

  /** 바꾼 뒤 코어 포인트 = base + 새 젬 포인트(1~5), 의지력 효율 minWill 이상이면 맞음. */
  private static CombatPowerSimulationService.GemSwapEvaluator evaluator(int base, int minWill) {
    return new CombatPowerSimulationService.GemSwapEvaluator(
        0,
        0,
        "안정",
        List.of("공격력", "추가 피해", "보스 피해", "낙인력"),
        minWill,
        new int[6],
        List.of(),
        List.of(),
        new int[] {base},
        null);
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
    var costs = pricing(prices(100_000, 100_000_000)).costs(dealer(), CORE, List.of(14, 15));
    assertThat(costs).containsOnlyKeys(14, 15);
    var c14 = costs.get(14);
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
    assertThat(costs.get(15).exact()).isGreaterThan(c14.exact());
  }

  @Test
  void 닿을_수_없거나_의지력이_맞지_않거나_시세가_없거나_서포터면_값이_없다() throws Exception {
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString()))
        .thenReturn(evaluator(10, 1));
    // 17 = 10 + 7: 새 젬 포인트는 5까지라 닿을 수 없다.
    assertThat(pricing(prices(100_000, 50_000)).costs(dealer(), CORE, List.of(17))).isEmpty();
    // 시세가 없다.
    assertThat(pricing(List.of()).costs(dealer(), CORE, List.of(14))).isEmpty();
    // 서포터는 젬 순위처럼 매기지 않는다(비용 미확정 그대로).
    assertThat(pricing(prices(100_000, 50_000)).costs(character("l07", "바드"), CORE, List.of(14)))
        .isEmpty();
    // 의지력 효율 6 이상이어야 맞음 → 어느 끝도 맞지 않는다.
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString()))
        .thenReturn(evaluator(10, 6));
    assertThat(pricing(prices(100_000, 50_000)).costs(dealer(), CORE, List.of(14))).isEmpty();
  }

  @Test
  void 등급_가운데_더_싼_쪽을_고른다() throws Exception {
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString()))
        .thenReturn(evaluator(10, 1));
    var heroCheap = pricing(prices(1_000, 100_000_000)).costs(dealer(), CORE, List.of(14)).get(14);
    var rareCheap = pricing(prices(100_000_000, 1_000)).costs(dealer(), CORE, List.of(14)).get(14);
    assertThat(heroCheap.exact())
        .isCloseTo(expectedGold("HERO", 4, 1_000), org.assertj.core.data.Offset.offset(1e-6));
    assertThat(rareCheap.exact())
        .isCloseTo(expectedGold("RARE", 4, 1_000), org.assertj.core.data.Offset.offset(1e-6));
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
