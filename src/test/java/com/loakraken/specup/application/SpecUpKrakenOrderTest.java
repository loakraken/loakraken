package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.specup.domain.SpecUpCost;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * KRAKEN 정렬 묶음: ① 10만 골드당 → ② Δ > 0·0골드 → ③ Δ > 0·비용 모름 → ④ 나머지(비교 기준 B와 같음, PM 판정 10-18 15:18).
 */
class SpecUpKrakenOrderTest {
  @Test
  void 비용_0골드와_비용_모름은_비용_있는_후보_뒤에서_함께_Δ_큰_순이다() {
    var candidates =
        new ArrayList<>(
            List.of(
                candidate("unknown-big", "50", SpecUpCost.REFINE_PRICE_PENDING),
                candidate("priced-low", "10", SpecUpCost.refineExpected(100_000)),
                candidate("free-small", "1", SpecUpCost.refineExpected(0)),
                candidate("priced-high", "10", SpecUpCost.refineExpected(10_000)),
                candidate("free-big", "5", SpecUpCost.refineExpected(0)),
                candidate("none", null, SpecUpCost.refineExpected(10_000)),
                candidate("unknown-small", "2", SpecUpCost.REFINE_COST_UNCONFIRMED)));
    candidates.sort(SpecUpService.order(SpecUpService.Sort.KRAKEN));
    assertThat(candidates)
        .extracting(SpecUpService.Candidate::id)
        .containsExactly(
            "priced-high",
            "priced-low",
            "unknown-big",
            "free-big",
            "unknown-small",
            "free-small",
            "none");
  }

  @Test
  void Δ는_toFixed처럼_정확값에서_효율은_Intl처럼_가장_짧은_표기에서_반올림한다() {
    // 비교 기준 B 원본: ▲Δ = toFixed(2)(이진 정확값, 1.005 → "1.00").
    // 효율 = Intl.NumberFormat 둘째 자리(가장 짧은 십진 표기, 1.005 → "1.01").
    assertThat(SpecUpKrakenScore.round2(1.005)).isEqualByComparingTo("1.00");
    assertThat(SpecUpKrakenScore.round2(0.125)).isEqualByComparingTo("0.13");
    assertThat(SpecUpKrakenScore.roundEfficiency(1.005)).isEqualByComparingTo("1.01");
    assertThat(SpecUpKrakenScore.roundEfficiency(0.125)).isEqualByComparingTo("0.13");
    assertThat(SpecUpKrakenScore.roundEfficiency(1.625 / 1e5 * 1e5)).isEqualByComparingTo("1.62");
    // 10만 골드당: Δ 1.005 ÷ 10만 골드 × 10만 = 1.005 → 1.01(Intl). 같은 Δ의 표시는 1.00(toFixed).
    var tie =
        candidate("tie", "1.00", SpecUpCost.refineExpected(100_000))
            .withKraken(SpecUpKrakenScore.round2(1.005), 1.005, SpecUpCost.refineExpected(100_000));
    assertThat(tie.deltaKrakenScore()).isEqualByComparingTo("1.00");
    assertThat(tie.krakenScorePer100kGold()).isEqualByComparingTo("1.01");
  }

  /** KRAKEN: 10만 골드당 화면 값이 둘째 자리에서 같아도 반올림 전 값이 큰 줄이 먼저다(비교 기준 B 원본 정렬과 같음, 계산 검증 11-01). */
  @Test
  void KRAKEN_정렬은_반올림_전_10만_골드당으로_가른다() {
    // raw 1.2 ÷ 185,301 × 10만 = 0.6476 · raw 1.2 ÷ 184,141 × 10만 = 0.6517 → 화면은 둘 다 0.65
    var low =
        candidate("a-low", "1.20", SpecUpCost.refineExpected(185_301))
            .withKraken(new BigDecimal("1.20"), 1.2, SpecUpCost.refineExpected(185_301));
    var high =
        candidate("b-high", "1.20", SpecUpCost.refineExpected(184_141))
            .withKraken(new BigDecimal("1.20"), 1.2, SpecUpCost.refineExpected(184_141));
    assertThat(low.krakenScorePer100kGold()).isEqualByComparingTo(high.krakenScorePer100kGold());
    var candidates = new ArrayList<>(List.of(low, high));
    candidates.sort(SpecUpService.order(SpecUpService.Sort.KRAKEN));
    assertThat(candidates)
        .extracting(SpecUpService.Candidate::id)
        .containsExactly("b-high", "a-low");
  }

  /**
   * 효율 순: 화면 값이 둘째 자리에서 같아도(0.6476 · 0.6517 → 0.65) 반올림 전 비율이 큰 줄이 먼저다(Δ·id로 가지 않음, 계산 검증 11-01).
   */
  @Test
  void 효율_순은_반올림_전_비율로_가른다() {
    var delta = new BigDecimal("38.45");
    var candidates =
        new ArrayList<>(
            List.of(
                efficient("a-pricier", delta, 593_698L), efficient("b-cheaper", delta, 590_003L)));
    assertThat(candidates.get(0).combatPowerPer10kGold())
        .isEqualByComparingTo(candidates.get(1).combatPowerPer10kGold());
    candidates.sort(SpecUpService.order(SpecUpService.Sort.EFFICIENCY));
    assertThat(candidates)
        .extracting(SpecUpService.Candidate::id)
        .containsExactly("b-cheaper", "a-pricier");
  }

  /**
   * F1(PM 총괄 12-02): 순위 = 골드당 값이 있는 줄. KRAKEN의 정렬 키는 묶음 ①(10만 골드당)뿐이다. Δk > 0이어도 골드당 값이 없으면(묶음 ②)
   * 꼬리다. 키가 있는 줄은 정렬에서 늘 앞이라, 키가 있는 줄은 예전 정렬의 앞부분과 같다.
   */
  @Test
  void KRAKEN_정렬_키는_10만_골드당뿐이다() {
    var priced = candidate("priced", "10", SpecUpCost.refineExpected(10_000));
    var unknownPositive = candidate("unknown-positive", "0.01", SpecUpCost.REFINE_COST_UNCONFIRMED);
    var unknownZero = candidate("unknown-zero", "0", SpecUpCost.REFINE_COST_UNCONFIRMED);
    var negative = candidate("negative", "-1", SpecUpCost.REFINE_COST_UNCONFIRMED);
    var none = candidate("none", null, SpecUpCost.REFINE_COST_UNCONFIRMED);
    var efficientOnly = efficient("efficient-only", new BigDecimal("5"), 50_000L);
    var kraken = SpecUpService.Sort.KRAKEN;
    assertThat(SpecUpService.hasRankKey(kraken, priced)).isTrue();
    assertThat(SpecUpService.hasRankKey(kraken, unknownPositive)).isFalse();
    assertThat(SpecUpService.hasRankKey(kraken, efficientOnly)).isFalse();
    assertThat(SpecUpService.hasRankKey(kraken, unknownZero)).isFalse();
    assertThat(SpecUpService.hasRankKey(kraken, negative)).isFalse();
    assertThat(SpecUpService.hasRankKey(kraken, none)).isFalse();
    // 효율만 있는 줄은 EFFICIENCY에서는 키가 있다.
    assertThat(SpecUpService.hasRankKey(SpecUpService.Sort.EFFICIENCY, efficientOnly)).isTrue();
    var candidates =
        new ArrayList<>(
            List.of(none, unknownZero, efficientOnly, negative, unknownPositive, priced));
    candidates.sort(SpecUpService.order(kraken));
    // 꼬리도 같은 순서: 묶음 ②(Δ > 0) 다음 ③(Δ 큰 순, 그다음 효율).
    assertThat(candidates)
        .extracting(SpecUpService.Candidate::id)
        .containsExactly(
            "priced", "unknown-positive", "unknown-zero", "negative", "efficient-only", "none");
    assertThat(candidates.subList(0, 1))
        .allMatch(candidate -> SpecUpService.hasRankKey(kraken, candidate));
    assertThat(candidates.subList(1, 6))
        .noneMatch(candidate -> SpecUpService.hasRankKey(kraken, candidate));
  }

  private static SpecUpService.Candidate efficient(String id, BigDecimal delta, long amount) {
    var cost = SpecUpCost.refineExpected(amount);
    return new SpecUpService.Candidate(
        id,
        "EQUIPMENT_REFINE",
        id,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        "OK",
        delta,
        null,
        cost,
        SpecUpCost.efficiency(delta, cost.amount()),
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null,
        null);
  }

  private static SpecUpService.Candidate candidate(String id, String delta, SpecUpCost cost) {
    return new SpecUpService.Candidate(
            id,
            "EQUIPMENT_REFINE",
            id,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            "UNSUPPORTED",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null)
        .withKraken(delta == null ? null : new BigDecimal(delta), cost);
  }
}
