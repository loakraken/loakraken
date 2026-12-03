package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.RefiningMaterialPriceService;
import com.loakraken.market.application.RelicBookPriceService;
import com.loakraken.specup.domain.SpecUpCost;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 추천 순서 단계 상세(#840, 코드 리뷰 #1208): 같은 각인을 이어 올린 단계(2→4)는 각인서 10권, 줄 금액이 단계 비용과 다르면 줄만 비우고, 추천 순서를 만든
 * 뒤 캐릭터를 다시 불러왔으면 추천 순서를 한 번 다시 받고 그래도 다르면 줄을 만들지 않는다.
 */
class SpecUpStepDetailTest {
  private static final Instant AT = Instant.parse("2026-12-01T00:00:00Z");
  private static final Instant LATER = Instant.parse("2026-12-01T00:05:00Z");

  private final SpecUpService specUp = mock(SpecUpService.class);
  private final CombatPowerSimulationService simulator = mock(CombatPowerSimulationService.class);
  private final RelicBookPriceService books = mock(RelicBookPriceService.class);
  private final SpecUpGoalService goals = mock(SpecUpGoalService.class);
  private final MarketAuctionService auctions = mock(MarketAuctionService.class);
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final SpecUpDetailService details =
      new SpecUpDetailService(
          specUp,
          simulator,
          auctions,
          books,
          mock(RefiningMaterialPriceService.class),
          meters,
          goals);

  SpecUpStepDetailTest() {
    when(specUp.enabled()).thenReturn(true);
    when(goals.path(anyString(), any(), anyInt(), any())).thenReturn(path());
    snapshotAt(AT);
    when(books.icon(anyString())).thenReturn(Optional.empty());
  }

  @Test
  void 같은_각인을_이어_올린_단계는_앞_단계_레벨부터_각인서_권수를_센다() {
    when(books.price("원한")).thenReturn(Optional.of(new RelicBookPriceService.Price(111_000, AT)));
    var detail = stepTwo();
    assertThat(detail.combatPowerBefore()).isEqualByComparingTo("4509.06");
    assertThat(detail.combatPowerAfter()).isEqualByComparingTo("4563.27");
    assertThat(detail.candidate().cost().amount()).isEqualTo(1_110_000L);
    assertThat(detail.candidate().from()).isEqualTo("2레벨");
    // 2→4는 두 레벨 = 5권 × 2(지금 장비 기준 0→4의 20권이 아님).
    assertThat(detail.market()).hasSize(1);
    assertThat(detail.market().getFirst().quantity()).isEqualTo(10);
    assertThat(detail.market().getFirst().price()).isEqualTo(111_000L);
    assertThat(detail.fetchedAt()).isEqualTo(AT);
    assertThat(count("step_rows_dropped")).isZero();
  }

  @Test
  void 줄_금액이_단계_비용과_다르면_줄만_비우고_단계_값은_그대로다() {
    // 추천 순서를 만든 뒤 각인서 시세가 올랐다: 10권 = 1,200,000 ≠ 단계 비용 1,110,000.
    when(books.price("원한")).thenReturn(Optional.of(new RelicBookPriceService.Price(120_000, AT)));
    var detail = stepTwo();
    assertThat(detail.market()).isNull();
    assertThat(detail.candidate().cost().amount()).isEqualTo(1_110_000L);
    assertThat(detail.combatPowerAfter()).isEqualByComparingTo("4563.27");
    assertThat(count("step_rows_dropped")).isEqualTo(1);
  }

  @Test
  void 추천_순서를_만든_뒤_캐릭터를_다시_불러왔으면_한_번_다시_받고_그래도_다르면_줄을_만들지_않는다() {
    when(books.price("원한")).thenReturn(Optional.of(new RelicBookPriceService.Price(111_000, AT)));
    snapshotAt(LATER);
    var detail = stepTwo();
    verify(goals, times(2)).path(anyString(), any(), anyInt(), any());
    assertThat(detail.market()).isNull();
    assertThat(detail.stats()).isEmpty();
    assertThat(detail.candidate().cost().amount()).isEqualTo(1_110_000L);
    assertThat(count("step_gear_changed")).isEqualTo(1);
  }

  /**
   * 전투력 우선(DELTA)의 귀속 칸 이어 올리기는 앞 단계에서 산 보석을 빼는 차이다(계산 검증 #1208 P2: 7→8 = 335,003 − 110,001). 줄은 단계
   * 비용을 따라 BUY 8 + SELL 7이고 합이 단계 비용과 같다(줄을 비우지 않음).
   */
  @Test
  void 단계_비용이_차이면_보석_줄은_사는_레벨과_앞_레벨_판매다() {
    when(auctions.cachedGems())
        .thenReturn(List.of(cell(7, 110_001), cell(8, 335_003), cell(6, 36_207)));
    when(goals.path(anyString(), any(), anyInt(), any()))
        .thenReturn(
            path(
                gemStep(
                    2,
                    "GEM_LEVEL:0:8",
                    "7레벨",
                    "8레벨",
                    SpecUpCost.gem(335_003, null, true),
                    225_002L)));
    var detail = stepTwo(SpecUpGoalService.Pick.DELTA);
    verify(goals)
        .path(
            anyString(),
            org.mockito.ArgumentMatchers.eq(SpecUpGoalService.Pick.DELTA),
            anyInt(),
            any());
    assertThat(detail.candidate().cost().amount()).isEqualTo(225_002L);
    assertThat(detail.market()).hasSize(2);
    assertThat(detail.market().get(0).role()).isEqualTo("BUY");
    assertThat(detail.market().get(0).price()).isEqualTo(335_003L);
    assertThat(detail.market().get(1).role()).isEqualTo("SELL");
    assertThat(detail.market().get(1).price()).isEqualTo(110_001L);
    assertThat(count("step_rows_dropped")).isZero();

    // 효율(EFFICIENCY)의 귀속 칸은 단계마다 전부: 같은 줄이 BUY 하나.
    when(goals.path(anyString(), any(), anyInt(), any()))
        .thenReturn(
            path(
                gemStep(
                    2,
                    "GEM_LEVEL:0:8",
                    "7레벨",
                    "8레벨",
                    SpecUpCost.gem(335_003, null, true),
                    335_003L)));
    var full = stepTwo();
    assertThat(full.market()).hasSize(1);
    assertThat(full.market().getFirst().price()).isEqualTo(335_003L);

    // 빈 칸(지금 장비에 보석 없음)을 채우는 단계: 겁화 BUY 하나, emptySlot.
    when(goals.path(anyString(), any(), anyInt(), any()))
        .thenReturn(
            path(
                gemStep(
                    2,
                    "GEM_LEVEL:3:6",
                    "빈 칸",
                    "6레벨 겁화",
                    SpecUpCost.gem(36_207, null, false),
                    36_207L)));
    var fill = stepTwo();
    assertThat(fill.candidate().emptySlot()).isTrue();
    assertThat(fill.market()).hasSize(1);
    assertThat(fill.market().getFirst().itemName()).startsWith("6레벨");
    assertThat(count("step_rows_dropped")).isZero();
  }

  /** 두 읽기 사이에 캐릭터를 다시 불러왔지만 추천 순서를 한 번 다시 받으니 같은 장비면 줄을 만든다(코드 리뷰 #1208 P3). */
  @Test
  void 추천_순서를_다시_받아_장비가_같아지면_줄을_만든다() {
    when(books.price("원한")).thenReturn(Optional.of(new RelicBookPriceService.Price(111_000, AT)));
    var older = mock(CharacterResult.class, RETURNS_DEEP_STUBS);
    when(older.fetchedAt()).thenReturn(LATER);
    var same = mock(CharacterResult.class, RETURNS_DEEP_STUBS);
    when(same.fetchedAt()).thenReturn(AT);
    when(simulator.snapshot(anyString())).thenReturn(older, same);
    var detail = stepTwo();
    verify(goals, times(2)).path(anyString(), any(), anyInt(), any());
    assertThat(detail.market()).hasSize(1);
    assertThat(detail.market().getFirst().quantity()).isEqualTo(10);
    assertThat(count("step_gear_changed")).isZero();
  }

  /**
   * 거꾸로 시세(9레벨이 지금 8레벨보다 쌈): 전투력 우선의 9→10 단계 비용은 칸 누적 − 이미 낸 비용 = 600,000이지만 BUY 10 − SELL 9 =
   * 610,000이라 같은 단계에 다른 합계를 보이지 않도록 줄을 비운다(계산 검증 #1208 판단). Δ·비용은 그대로다.
   */
  @Test
  void 거꾸로_시세에서_줄_합계가_단계_비용과_다르면_줄을_비운다() {
    when(auctions.cachedGems())
        .thenReturn(List.of(cell(8, 400_000), cell(9, 390_000), cell(10, 1_000_000)));
    when(goals.path(anyString(), any(), anyInt(), any()))
        .thenReturn(
            path(
                gemStep(
                    2,
                    "GEM_LEVEL:0:10",
                    "9레벨",
                    "10레벨",
                    SpecUpCost.gem(1_000_000, 400_000L, false),
                    600_000L)));
    var detail = stepTwo(SpecUpGoalService.Pick.DELTA);
    assertThat(detail.candidate().cost().amount()).isEqualTo(600_000L);
    assertThat(detail.market()).isNull();
    assertThat(count("step_rows_dropped")).isEqualTo(1);
  }

  @Test
  void 마지막_단계_뒤는_404다() {
    assertThatThrownBy(
            () -> details.stepDetail("캐릭터", SpecUpGoalService.Pick.EFFICIENCY, 30, Set.of(), 3))
        .isInstanceOf(BusinessException.class)
        .extracting(exception -> ((BusinessException) exception).errorCode())
        .isEqualTo(SpecUpErrorCode.SPEC_UP_CANDIDATE_NOT_FOUND);
  }

  private SpecUpDetailService.Detail stepTwo() {
    return stepTwo(SpecUpGoalService.Pick.EFFICIENCY);
  }

  private SpecUpDetailService.Detail stepTwo(SpecUpGoalService.Pick pick) {
    return details.stepDetail("캐릭터", pick, 30, Set.of(), 2);
  }

  private void snapshotAt(Instant at) {
    var snapshot = mock(CharacterResult.class, RETURNS_DEEP_STUBS);
    when(snapshot.fetchedAt()).thenReturn(at);
    when(simulator.snapshot(anyString())).thenReturn(snapshot);
  }

  private double count(String outcome) {
    var counter =
        meters.find("loakraken.spec_up.detail_mismatch").tag("outcome", outcome).counter();
    return counter == null ? 0 : counter.count();
  }

  private static MarketAuctionService.GemCell cell(int level, long price) {
    return new MarketAuctionService.GemCell(
        "겁화",
        level,
        level + "레벨 겁화의 보석",
        new com.loakraken.market.application.AuctionPort.AuctionCell(price, 5, AT),
        null,
        MarketAuctionService.Status.READY);
  }

  private static SpecUpGoalService.Step gemStep(
      int order, String id, String from, String to, SpecUpCost cost, Long extra) {
    return new SpecUpGoalService.Step(
        order,
        id,
        "GEM_LEVEL",
        "보석",
        from,
        to,
        null,
        null,
        null,
        null,
        new BigDecimal("31.44"),
        new BigDecimal("4540.50"),
        cost,
        null,
        null,
        extra,
        List.of());
  }

  private static SpecUpGoalService.Path path() {
    return path(null);
  }

  /** second가 있으면 2단계를 그것으로 바꾼다. */
  private static SpecUpGoalService.Path path(SpecUpGoalService.Step replace) {
    var first =
        new SpecUpGoalService.Step(
            1,
            "EQUIPMENT_QUALITY:0:100",
            "EQUIPMENT_QUALITY",
            "무기",
            "품질 90",
            "품질 100",
            null,
            null,
            null,
            null,
            new BigDecimal("9.06"),
            new BigDecimal("4509.06"),
            SpecUpCost.QUALITY_COST_UNCONFIRMED,
            null,
            null,
            null,
            List.of());
    var second =
        new SpecUpGoalService.Step(
            2,
            "ENGRAVING_LEVEL:원한:4",
            "ENGRAVING_LEVEL",
            "원한 각인",
            "2레벨",
            "4레벨",
            null,
            RelicBookPriceService.GRADE,
            null,
            null,
            new BigDecimal("54.21"),
            new BigDecimal("4563.27"),
            SpecUpCost.engravingBooks(111_000, 2),
            null,
            SpecUpCost.efficiency(new BigDecimal("54.21"), 1_110_000L),
            1_110_000L,
            List.of());
    return new SpecUpGoalService.Path(
        "캐릭터",
        "서버",
        "직업",
        new BigDecimal("4500.00"),
        new BigDecimal("4563.27"),
        "EFFICIENCY",
        30,
        "NO_CANDIDATE",
        null,
        null,
        SpecUpGoalService.PATH_RULE_VERSION,
        "sim",
        AT,
        AT,
        List.of(first, replace == null ? second : replace),
        List.of(),
        null,
        null,
        null,
        false,
        null,
        null,
        null,
        false,
        false);
  }
}
