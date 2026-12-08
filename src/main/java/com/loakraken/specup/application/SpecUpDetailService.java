package com.loakraken.specup.application;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CombatPowerGemModel;
import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.RefiningMaterialPriceService;
import com.loakraken.market.application.RelicBookPriceService;
import com.loakraken.specup.application.SpecUpService.Candidate;
import com.loakraken.specup.domain.SpecUpCost;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

/**
 * 스펙업 후보 줄 상세(#544). 목록과 같은 캐릭터 캐시로 목록을 다시 만들어 그 후보를 찾고(값이 목록과 같다), 시세 캐시로 사는 품목·재련 재료 내역을 붙인다. 공식
 * API를 부르지 않는다. 근거가 없는 칸은 넣지 않는다.
 */
@Service
public class SpecUpDetailService {
  static final String BOOK_GRADE = RelicBookPriceService.GRADE;

  private final SpecUpService specUp;
  private final CombatPowerSimulationService simulator;
  private final MarketAuctionService auctions;
  private final RelicBookPriceService books;
  private final RefiningMaterialPriceService materials;
  private final MeterRegistry meters;
  private final SpecUpGoalService goals;

  public SpecUpDetailService(
      SpecUpService specUp,
      CombatPowerSimulationService simulator,
      MarketAuctionService auctions,
      RelicBookPriceService books,
      RefiningMaterialPriceService materials,
      MeterRegistry meters,
      SpecUpGoalService goals) {
    this.goals = goals;
    this.specUp = specUp;
    this.simulator = simulator;
    this.auctions = auctions;
    this.books = books;
    this.materials = materials;
    this.meters = meters;
  }

  /** 바뀌는 스탯 하나. 근거가 있는 것만 낸다. */
  public record Stat(String name, BigDecimal before, BigDecimal after, String unit) {}

  /** 재련 재료 하나. unitPrice·gold는 시세가 없으면 null(priceStatus PENDING). */
  public record Material(
      String itemName,
      String icon,
      BigDecimal quantity,
      BigDecimal unitPrice,
      BigDecimal gold,
      String priceStatus,
      String priceBasis) {}

  /**
   * 사거나 파는 품목 하나(보석·각인서). role: BUY(사는 품목) 또는 SELL(지금 보석, 최저가를 비용에서 뺀 경우). price는 1개 즉시 구매 최저가,
   * quantity는 필요한 개수(각인서 5권). SELL만: expectedSalePrice = 최저가 − 판매 수수료, sellFeeGold = 판매 수수료(비용에는 넣지
   * 않음).
   */
  public record Market(
      String role,
      String itemName,
      String icon,
      String grade,
      Long price,
      int quantity,
      Long expectedSalePrice,
      Long sellFeeGold,
      Long listedCount,
      Instant observedAt) {}

  /** 일반 재련 후보만. breath: NONE(숨결 없음) 또는 MAX(최대 사용) — 비용에 쓴 쪽. */
  public record Refine(
      int fromStage,
      int toStage,
      String breath,
      BigDecimal expectedAttempts,
      Integer firstAttemptSuccessRateBp) {}

  public record Detail(
      String characterName,
      Instant fetchedAt,
      Instant pricesAt,
      Candidate candidate,
      BigDecimal combatPowerBefore,
      BigDecimal combatPowerAfter,
      List<Stat> stats,
      List<Material> materials,
      BigDecimal goldFee,
      List<Market> market,
      Refine refine) {}

  public Detail detail(String characterName, String candidateId) {
    return detail(characterName, candidateId, null);
  }

  /**
   * includeCooldownGems가 false면 목록과 같이 작열(쿨) 보석 후보를 빼고 찾는다(목록에서 빠진 후보는 상세도 404). null이면 모든 후보에서
   * 찾는다.
   */
  public Detail detail(String characterName, String candidateId, Boolean includeCooldownGems) {
    return detail(characterName, candidateId, includeCooldownGems, Set.of());
  }

  /** free: 0골드로 셀 재련 재료 묶음(#1157) — 목록과 같은 값을 줘야 목록 비용과 내역 금액이 맞는다(#554). */
  public Detail detail(
      String characterName,
      String candidateId,
      Boolean includeCooldownGems,
      Set<com.loakraken.specup.domain.FreeCurrency> free) {
    if (!specUp.enabled()) throw new BusinessException(SpecUpErrorCode.SPEC_UP_DISABLED);
    SpecUpService.countFree(meters, "detail", free);
    var snapshot = simulator.snapshot(characterName);
    var reads = specUp.marketReads();
    var built = build(snapshot, candidateId, includeCooldownGems, free, reads);
    // 목록을 만든 뒤 내역을 읽는 사이에 시세 캐시가 갱신되면 금액이 어긋난다. 한 번만 다시 만든다(같은 요청의 새 읽기 한 벌: 새로 읽되 이미 실패한
    // 저장소는 확인 읽기 없이 지금 길로, #1403 P2).
    if (!built.consistent()) {
      mismatch("retry");
      built = build(snapshot, candidateId, includeCooldownGems, free, reads.fresh());
      // 두 번째도 어긋나면 틀린 금액을 내보내지 않는다(#554). 시세가 바뀌어 목록의 그 후보도 바뀐 것이라 같은 404로 목록을 다시 부르게 한다.
      if (!built.consistent()) {
        mismatch("rejected");
        throw new BusinessException(SpecUpErrorCode.SPEC_UP_CANDIDATE_NOT_FOUND);
      }
    }
    return built.detail();
  }

  private record Built(Detail detail, boolean consistent) {}

  /** 목록 비용과 내역 금액이 어긋난 횟수. outcome: retry(다시 만듦)·rejected(두 번 어긋나 404). */
  private void mismatch(String outcome) {
    meters.counter("loakraken.spec_up.detail_mismatch", "outcome", outcome).increment();
  }

  private Built build(
      CharacterResult snapshot,
      String candidateId,
      Boolean includeCooldownGems,
      Set<com.loakraken.specup.domain.FreeCurrency> free,
      SpecUpMarketReads reads) {
    // 목록과 내역이 이 만들기의 시세 읽기 하나를 같이 쓴다(PM 총괄 12-07 S9a). 다시 만들 때는 새 한 벌을 받는다(새로 읽음).
    var guide =
        specUp.guide(
            snapshot,
            SpecUpService.Sort.DELTA,
            Integer.MAX_VALUE,
            includeCooldownGems == null ? Boolean.TRUE : includeCooldownGems,
            true,
            free,
            reads,
            candidateId);
    var candidate =
        guide.candidates().stream()
            .filter(item -> item.id().equals(candidateId))
            .findFirst()
            .orElseThrow(() -> new BusinessException(SpecUpErrorCode.SPEC_UP_CANDIDATE_NOT_FOUND));
    var before = guide.combatPower();
    var after =
        before == null || candidate.deltaCombatPower() == null
            ? null
            : before.add(candidate.deltaCombatPower());
    var loadout = snapshot.details().loadout();
    var parts = candidateId.split(":");
    List<Stat> stats = List.of();
    List<Material> materialRows = null;
    BigDecimal goldFee = null;
    List<Market> market = null;
    Refine refine = null;
    boolean consistent = true;
    switch (candidate.kind()) {
      case "GEM_LEVEL" -> {
        stats = gemStats(candidate);
        market =
            gemMarket(
                loadout,
                Integer.parseInt(parts[1]),
                Integer.parseInt(parts[2]),
                candidate,
                reads::gems);
        consistent = matches(candidate.cost(), gemTotal(market));
      }
      case "ENGRAVING_LEVEL" -> {
        market =
            bookMarket(
                parts[1], candidate.grade(), bookLevels(loadout, parts[1], parts[2]), reads::books);
        consistent = matches(candidate.cost(), bookTotal(market));
      }
      case "EQUIPMENT_REFINE" -> {
        var item = loadout.equipment().get(Integer.parseInt(parts[1]));
        var rows =
            refineRows(
                item,
                item.detail().refineLevel(),
                Integer.parseInt(parts[2]),
                SpecUpService.withFree(reads.materials(), free),
                candidate.cost());
        materialRows = rows.materials();
        goldFee = rows.goldFee();
        refine = rows.refine();
        consistent = rows.consistent();
      }
      default -> {}
    }
    return new Built(
        new Detail(
            guide.characterName(),
            guide.fetchedAt(),
            guide.pricesAt(),
            candidate,
            before,
            after,
            stats,
            materialRows,
            goldFee,
            market,
            refine),
        consistent);
  }

  private record RefineRows(
      List<Material> materials, BigDecimal goldFee, Refine refine, boolean consistent) {}

  /** 일반 재련·완갑 from→to 내역(재련 계획). 팔 보호구(완갑)는 완갑 단계표로 같은 회차별 최적 내역을 만든다(숨결 두 가지). */
  private RefineRows refineRows(
      CharacterLoadout.Equipment item,
      int from,
      int to,
      java.util.Optional<RefiningMaterialPriceService.Prices> refinePrices,
      SpecUpCost cost) {
    var breakdown =
        "완갑".equals(item.type())
            ? specUp.armGuardBreakdown(from, to, refinePrices)
            : specUp.refineBreakdown(item, from, to, refinePrices);
    var plan = breakdown.plan();
    List<Material> rows = null;
    BigDecimal goldFee = null;
    boolean consistent = true;
    if (plan != null) {
      rows = materialRows(plan, breakdown.prices());
      goldFee = plan.expectedGold().setScale(2, RoundingMode.HALF_UP);
      consistent = matches(cost, breakdown.cost().amount());
    }
    var stage = plan == null || plan.stages().isEmpty() ? null : plan.stages().getFirst();
    // 여러 단계 줄이면 기대 시도는 단계마다의 합, 첫 시도 확률은 첫 단계(#585).
    BigDecimal attempts = null;
    if (plan != null && !plan.stages().isEmpty()) {
      attempts = BigDecimal.ZERO;
      for (var each : plan.stages()) attempts = attempts.add(each.expectedAttempts());
      attempts = attempts.setScale(2, RoundingMode.HALF_UP);
    }
    return new RefineRows(
        rows,
        goldFee,
        new Refine(
            from,
            to,
            plan == null ? null : breakdown.breath() ? "OPTIMAL" : "NONE",
            attempts,
            stage == null ? null : stage.firstAttemptSuccessRateBp()),
        consistent);
  }

  /**
   * 추천 순서 n번째 단계 상세(#840): 그 순서의 앞 단계를 모두 적용한 상태 기준. 같은 요청 조건(sort·limit·0골드 재료)의 추천 순서를 같은 캐시·계산
   * 자리로 받아(캐시가 지났으면 다시 계산, 추천 순서와 같은 오류) 그 단계를 후보 줄 모양으로 돌려준다. 전투력 전은 앞 단계의 후(1단계는 지금), 후·Δ·비용은 그
   * 단계 값 그대로라 추천 순서 줄과 같다. 시세·재료 줄은 그 단계의 from→to로 만든다(앞 단계에서 올린 레벨부터). 줄로 다시 구한 금액이 단계 비용과 다르면(추천
   * 순서 캐시 뒤 시세 갱신) 틀린 금액을 보이지 않도록 그 줄만 비운다. 공식 API를 부르지 않는다.
   */
  public Detail stepDetail(
      String characterName,
      SpecUpGoalService.Pick pick,
      int limit,
      Set<com.loakraken.specup.domain.FreeCurrency> free,
      int order) {
    if (!specUp.enabled()) throw new BusinessException(SpecUpErrorCode.SPEC_UP_DISABLED);
    return stepDetail(
        characterName,
        free,
        order,
        () -> StepSource.of(goals.path(characterName, pick, limit, free)));
  }

  /**
   * 목표 경로 n번째 단계 상세(추천 순서 단계 상세와 같은 규칙, PM 총괄 12-01): 같은 목표·0골드 재료의 목표 경로를 같은 캐시·계산 자리로 받는다(캐시가
   * 지났으면 다시 계산, 목표 경로와 같은 오류).
   */
  public Detail goalStepDetail(
      String characterName,
      java.math.BigDecimal target,
      Set<com.loakraken.specup.domain.FreeCurrency> free,
      int order) {
    if (!specUp.enabled()) throw new BusinessException(SpecUpErrorCode.SPEC_UP_DISABLED);
    return stepDetail(
        characterName, free, order, () -> StepSource.of(goals.goal(characterName, target, free)));
  }

  /** 단계 상세가 읽는 경로 답(추천 순서 또는 목표 경로)의 몫. */
  record StepSource(
      String characterName,
      BigDecimal combatPower,
      Instant fetchedAt,
      Instant pricesAt,
      List<SpecUpGoalService.Step> steps) {
    static StepSource of(SpecUpGoalService.Path path) {
      return new StepSource(
          path.characterName(),
          path.combatPower(),
          path.fetchedAt(),
          path.pricesAt(),
          path.steps());
    }

    static StepSource of(SpecUpGoalService.Goal goal) {
      return new StepSource(
          goal.characterName(),
          goal.combatPower(),
          goal.fetchedAt(),
          goal.pricesAt(),
          goal.steps());
    }
  }

  private Detail stepDetail(
      String characterName,
      Set<com.loakraken.specup.domain.FreeCurrency> free,
      int order,
      java.util.function.Supplier<StepSource> load) {
    var path = load.get();
    // 줄은 경로를 만든 장비로 만든다(코드 리뷰 #1208 P2): 두 읽기 사이에 캐릭터를 다시 불러왔으면 경로를 한 번 다시 받는다(새 장비의 경로). 그래도
    // 다르면 그 장비의 줄을 만들지 않는다(단계 값만).
    var snapshot = simulator.snapshot(characterName);
    if (!java.util.Objects.equals(snapshot.fetchedAt(), path.fetchedAt())) {
      path = load.get();
      snapshot = simulator.snapshot(characterName);
    }
    boolean sameGear = java.util.Objects.equals(snapshot.fetchedAt(), path.fetchedAt());
    if (!sameGear) mismatch("step_gear_changed");
    SpecUpGoalService.Step step = null;
    SpecUpGoalService.Step previous = null;
    for (var each : path.steps()) {
      if (each.order() == order) step = each;
      if (each.order() == order - 1) previous = each;
    }
    if (step == null) throw new BusinessException(SpecUpErrorCode.SPEC_UP_CANDIDATE_NOT_FOUND);
    var before = order == 1 ? path.combatPower() : previous.combatPowerAfter();
    var cost = stepCost(step);
    var loadout = snapshot.details().loadout();
    var parts = step.candidateId().split(":");
    Integer from = sameGear ? leadingNumber(step.from()) : null;
    List<Stat> stats = List.of();
    List<Material> materialRows = null;
    BigDecimal goldFee = null;
    List<Market> market = null;
    Refine refine = null;
    BigDecimal pctFrom = null;
    BigDecimal pctTo = null;
    String gemType = null;
    boolean emptySlot = false;
    switch (step.kind()) {
      case "GEM_LEVEL" -> {
        int slot = Integer.parseInt(parts[1]);
        var gem = gem(loadout, slot);
        int to = Integer.parseInt(parts[2]);
        // 지금 장비에 보석이 없는 칸은 빈 칸이다: 그 칸을 채우는 단계("빈 칸"에서)와 앞 단계에서 채운 보석을 이어 올리는 단계는 목록 '보석 장착'과
        // 같은 겁화 시세·계수로 만든다(계산 검증 #1208 메모).
        if (sameGear && gem == null && EMPTY_FROM.equals(step.from())) from = 0;
        if (from != null) {
          var kind = gem == null ? CombatPowerGemModel.EMPTY_SLOT_KIND : gemKind(gem);
          var priceKind =
              gem == null ? CombatPowerGemModel.EMPTY_SLOT_KIND : priceKind(loadout, gem);
          var coefficients = specUp.gemCoefficients();
          var tier = kind == null || coefficients == null ? null : coefficients.tierOf(kind);
          emptySlot = from == 0;
          pctFrom = emptySlot ? BigDecimal.ZERO : SpecUpService.baseAttackPct(tier, from);
          pctTo = SpecUpService.baseAttackPct(tier, to);
          gemType =
              gem == null
                  ? "DAMAGE"
                  : SpecUpService.gemType(kind, SpecUpService.gemEffects(loadout).get(slot));
          if (pctFrom != null && pctTo != null)
            stats = List.of(new Stat("기본 공격력", pctFrom, pctTo, "%"));
          market = stepGemMarket(priceKind, from, to, cost);
          if (!matches(cost, gemTotal(market))) market = stepRowsDropped(null);
        }
      }
      case "ENGRAVING_LEVEL" -> {
        int to = Integer.parseInt(parts[2]);
        var grade = step.grade();
        if (from != null && BOOK_GRADE.equals(grade)) {
          market = bookMarket(parts[1], grade, Math.max(1, to - from));
          if (!matches(cost, bookTotal(market))) market = stepRowsDropped(null);
        }
      }
      case "EQUIPMENT_REFINE" -> {
        var index = Integer.parseInt(parts[1]);
        if (from != null && index >= 0 && index < loadout.equipment().size()) {
          var rows =
              refineRows(
                  loadout.equipment().get(index),
                  from,
                  Integer.parseInt(parts[2]),
                  SpecUpService.withFree(materials.cached(), free),
                  cost);
          refine = rows.refine();
          if (rows.consistent()) {
            materialRows = rows.materials();
            goldFee = rows.goldFee();
          } else stepRowsDropped(null);
        }
      }
      default -> {}
    }
    var delta = step.deltaCombatPower();
    var percent =
        delta == null || before == null || before.signum() == 0
            ? null
            : delta.multiply(BigDecimal.valueOf(100)).divide(before, 3, RoundingMode.HALF_UP);
    var candidate =
        new Candidate(
            step.candidateId(),
            step.kind(),
            step.target(),
            step.from(),
            step.to(),
            step.icon(),
            step.grade(),
            step.skillName(),
            null,
            step.change(),
            delta == null ? "UNSUPPORTED" : "OK",
            delta,
            percent,
            cost,
            step.combatPowerPer10kGold(),
            null,
            null,
            null,
            "GEM_LEVEL".equals(step.kind()) ? Boolean.valueOf(emptySlot) : null,
            pctFrom,
            pctTo,
            step.deltaKrakenScore(),
            step.krakenScorePer100kGold(),
            gemType,
            null,
            null,
            null,
            null);
    return new Detail(
        path.characterName(),
        path.fetchedAt(),
        path.pricesAt(),
        candidate,
        before,
        step.combatPowerAfter(),
        stats,
        materialRows,
        goldFee,
        market,
        refine);
  }

  /**
   * 그 단계 하나의 비용(추천 순서 줄의 extraCost와 같은 금액): 보석 칸 비용(cost)은 처음 보석에서 누적이라, 앞 단계에서 올린 레벨부터의 단계 비용을 쓴다.
   * 단계 비용을 모르면(extraCost null) 줄의 cost 그대로.
   */
  static SpecUpCost stepCost(SpecUpGoalService.Step step) {
    var cost = step.cost();
    var extra = step.extraCost();
    if (cost == null || extra == null || extra.equals(cost.amount())) return cost;
    return new SpecUpCost(
        cost.unit(),
        extra,
        cost.status(),
        cost.code(),
        cost.basis(),
        null,
        cost.priceObservedAt(),
        cost.stale());
  }

  /** 단계 상세의 시세·재료 줄을 비운 횟수(줄 금액이 단계 비용과 다름). */
  private <T> T stepRowsDropped(T empty) {
    mismatch("step_rows_dropped");
    return empty;
  }

  /** 빈 보석 칸을 채우는 단계의 from 라벨(목록 '보석 장착' 후보와 같음). */
  static final String EMPTY_FROM = "빈 칸";

  /**
   * 단계 보석 시세 줄: to 레벨 BUY, 단계 비용이 BUY 값보다 작으면(앞 단계에서 산 보석·처음 보석을 빼는 단계) from 레벨 SELL. 어느 쪽인지는 그 단계
   * 비용이 정한다(추천 순서 기준마다 귀속 칸의 이어 올리기 비용이 다름: 효율은 단계마다 전부, 전투력 우선은 차이 — 계산 검증 #1208 메모). 빈 칸(from 0)은
   * BUY만.
   */
  List<Market> stepGemMarket(String kind, int from, int to, SpecUpCost cost) {
    if (kind == null) return null;
    var cells = new HashMap<String, MarketAuctionService.GemCell>();
    for (var cell : auctions.cachedGems()) cells.put(cell.kind() + ":" + cell.level(), cell);
    var buy = cells.get(kind + ":" + to);
    if (buy == null || buy.cell() == null || buy.cell().minBuyPrice() == null) return null;
    long buyPrice = buy.cell().minBuyPrice();
    var rows = new ArrayList<Market>();
    rows.add(
        new Market(
            "BUY",
            buy.itemName(),
            null,
            null,
            buyPrice,
            1,
            null,
            null,
            buy.cell().totalCount(),
            buy.cell().observedAt()));
    boolean credit = from >= 1 && cost != null && cost.amount() != null && cost.amount() < buyPrice;
    if (credit) {
      var sell = cells.get(kind + ":" + from);
      if (sell == null || sell.cell() == null || sell.cell().minBuyPrice() == null) return null;
      long price = sell.cell().minBuyPrice();
      rows.add(
          new Market(
              "SELL",
              sell.itemName(),
              null,
              null,
              price,
              1,
              price - SpecUpCost.exchangeSaleFee(price),
              SpecUpCost.exchangeSaleFee(price),
              sell.cell().totalCount(),
              sell.cell().observedAt()));
    }
    return List.copyOf(rows);
  }

  /** "7레벨"·"+19" 같은 단계 라벨의 앞 숫자(없으면 null). */
  static Integer leadingNumber(String label) {
    if (label == null) return null;
    var matcher = java.util.regex.Pattern.compile("^\\+?(\\d{1,3})").matcher(label);
    return matcher.find() ? Integer.valueOf(matcher.group(1)) : null;
  }

  /** 금액이 있는 후보는 내역으로 다시 구한 금액과 같아야 한다. 비용이 OK가 아니면 비교하지 않는다. */
  static boolean matches(SpecUpCost cost, Long total) {
    if (cost == null || !"OK".equals(cost.status())) return true;
    return cost.amount().equals(total);
  }

  /** 보석: 기본 공격력 %(공식 보석 효과 확인값, 목록 후보의 baseAttackPctFrom·To와 같음). */
  static List<Stat> gemStats(Candidate candidate) {
    if (candidate.baseAttackPctFrom() == null || candidate.baseAttackPctTo() == null)
      return List.of();
    return List.of(
        new Stat("기본 공격력", candidate.baseAttackPctFrom(), candidate.baseAttackPctTo(), "%"));
  }

  /**
   * 보석 시세 줄: 목표 레벨 칸(BUY), 비용에서 지금 보석 최저가를 뺀 경우(GEM_UPGRADE) 지금 레벨 칸(SELL). 시세 종류는 목록 비용과 같다(광휘는 그
   * 칸 효과의 종류, 빈 칸은 겁화). 칸을 아직 받지 못했으면 그 줄은 넣지 않는다.
   */
  List<Market> gemMarket(CharacterLoadout loadout, int slot, int next, Candidate candidate) {
    return gemMarket(loadout, slot, next, candidate, auctions::cachedGems);
  }

  /** gems: 쓸 보석 시세 표(줄 상세는 목록을 만든 시세 읽기의 표). 줄을 만들 때만 부른다. */
  private List<Market> gemMarket(
      CharacterLoadout loadout,
      int slot,
      int next,
      Candidate candidate,
      Supplier<List<MarketAuctionService.GemCell>> gems) {
    String kind = CombatPowerGemModel.EMPTY_SLOT_KIND;
    int level = 0;
    if (!Boolean.TRUE.equals(candidate.emptySlot()) && loadout.gems() != null) {
      var gem = gem(loadout, slot);
      if (gem == null || gem.level() == null) return null;
      kind = priceKind(loadout, gem);
      level = gem.level();
    }
    return gemMarket(kind, level, next, candidate.cost(), gems);
  }

  /** 칸의 보석(없으면 null). */
  static CharacterLoadout.Gem gem(CharacterLoadout loadout, int slot) {
    if (loadout.gems() == null) return null;
    return loadout.gems().items().stream()
        .filter(item -> item != null && Integer.valueOf(slot).equals(item.slot()))
        .findFirst()
        .orElse(null);
  }

  /** 보석 이름의 종류(겁화·작열 등, 모르면 null). */
  static String gemKind(CharacterLoadout.Gem gem) {
    var matcher = gem.name() == null ? null : SpecUpService.GEM.matcher(gem.name());
    return matcher != null && matcher.find() ? matcher.group(2) : null;
  }

  /** 시세 칸 종류(목록 비용과 같음: 광휘는 그 칸 효과의 종류). */
  static String priceKind(CharacterLoadout loadout, CharacterLoadout.Gem gem) {
    return SpecUpService.priceKind(gemKind(gem), SpecUpService.gemEffects(loadout).get(gem.slot()));
  }

  /** level 보석을 next로 바꾸는 시세 줄: next 칸 BUY, 비용이 GEM_UPGRADE면 level 칸 SELL. */
  List<Market> gemMarket(String kind, int level, int next, SpecUpCost cost) {
    return gemMarket(kind, level, next, cost, auctions::cachedGems);
  }

  private List<Market> gemMarket(
      String kind,
      int level,
      int next,
      SpecUpCost cost,
      Supplier<List<MarketAuctionService.GemCell>> gems) {
    if (kind == null) return null;
    var cells = new HashMap<String, MarketAuctionService.GemCell>();
    for (var cell : gems.get()) cells.put(cell.kind() + ":" + cell.level(), cell);
    var rows = new ArrayList<Market>();
    var buy = cells.get(kind + ":" + next);
    if (buy != null && buy.cell() != null && buy.cell().minBuyPrice() != null)
      rows.add(
          new Market(
              "BUY",
              buy.itemName(),
              null,
              null,
              buy.cell().minBuyPrice(),
              1,
              null,
              null,
              buy.cell().totalCount(),
              buy.cell().observedAt()));
    if (cost != null && "GEM_UPGRADE".equals(cost.code())) {
      var sell = cells.get(kind + ":" + level);
      if (sell != null && sell.cell() != null && sell.cell().minBuyPrice() != null) {
        long price = sell.cell().minBuyPrice();
        rows.add(
            new Market(
                "SELL",
                sell.itemName(),
                null,
                null,
                price,
                1,
                price - SpecUpCost.exchangeSaleFee(price),
                SpecUpCost.exchangeSaleFee(price),
                sell.cell().totalCount(),
                sell.cell().observedAt()));
      }
    }
    return rows.isEmpty() ? null : List.copyOf(rows);
  }

  /** 시세 줄로 다시 구한 보석 비용(목록 SpecUpCost.gem과 같은 식: 사는 최저가 − 파는 최저가). 사는 줄이 없으면 null. */
  static Long gemTotal(List<Market> market) {
    if (market == null) return null;
    Long buy = null;
    Long sale = null;
    for (var row : market) {
      if ("BUY".equals(row.role())) buy = row.price();
      if ("SELL".equals(row.role())) sale = row.price();
    }
    if (buy == null) return null;
    return sale == null ? buy : Math.max(0, buy - sale);
  }

  /** 유물 각인서 1권 시세 × 5권(목록 비용과 같음). 유물이 아니거나 시세가 없으면 null. */
  /** 올리는 레벨 수(다단계 누적 줄이면 2 이상). 지금 레벨을 모르면 1. */
  static int bookLevels(CharacterLoadout loadout, String engravingName, String next) {
    if (loadout.engravings() == null) return 1;
    for (var engraving : loadout.engravings().arkPassiveEffects())
      if (engraving != null && engravingName.equals(engraving.name()) && engraving.level() != null)
        return Math.max(1, Integer.parseInt(next) - engraving.level());
    return 1;
  }

  List<Market> bookMarket(String engravingName, Candidate candidate) {
    return bookMarket(engravingName, candidate, 1);
  }

  /** levels: 올리는 레벨 수 — 권수 = 5 × levels(목록 비용과 같음). */
  List<Market> bookMarket(String engravingName, Candidate candidate, int levels) {
    return bookMarket(engravingName, candidate.grade(), levels);
  }

  List<Market> bookMarket(String engravingName, String grade, int levels) {
    return bookMarket(engravingName, grade, levels, books::price, books::icon);
  }

  /** 줄 상세: 목록과 같은 이 요청의 각인서 시세 한 벌로 낸다(코드 리뷰 #1403 P3-2). 등급이 맞을 때만 읽는다. */
  private List<Market> bookMarket(
      String engravingName,
      String grade,
      int levels,
      Supplier<RelicBookPriceService.Snapshot> snapshot) {
    if (!BOOK_GRADE.equals(grade)) return null;
    var scan = snapshot.get();
    return bookMarket(engravingName, grade, levels, scan::price, scan::icon);
  }

  private static List<Market> bookMarket(
      String engravingName,
      String grade,
      int levels,
      java.util.function.Function<String, java.util.Optional<RelicBookPriceService.Price>> prices,
      java.util.function.Function<String, java.util.Optional<String>> icons) {
    if (!BOOK_GRADE.equals(grade)) return null;
    var price = prices.apply(engravingName).orElse(null);
    if (price == null) return null;
    return List.of(
        new Market(
            "BUY",
            BOOK_GRADE + " " + engravingName + " 각인서",
            icons.apply(engravingName).orElse(null),
            BOOK_GRADE,
            price.unitPrice(),
            SpecUpCost.BOOKS_PER_LEVEL * levels,
            null,
            null,
            null,
            price.observedAt()));
  }

  static Long bookTotal(List<Market> market) {
    if (market == null) return null;
    var row = market.getFirst();
    return row.price() * row.quantity();
  }

  /**
   * 재련 재료 내역: 비용에 쓴 계획의 기대 소모(0개 재료는 뺌) × 재료 1개 즉시 구매 최저가. 수량·단가·금액은 소수 둘째 자리 반올림이고, 목록 비용은 반올림 전
   * 값의 합 + 골드를 올림한 값이다.
   */
  static List<Material> materialRows(
      com.loakraken.refining.domain.RefiningPlan plan, RefiningMaterialPriceService.Prices prices) {
    var rows = new ArrayList<Material>();
    for (var quantity : plan.expectedMaterials()) {
      if (quantity.amount().signum() == 0) continue;
      var unit = prices == null ? null : prices.unit(quantity.name()).orElse(null);
      rows.add(
          new Material(
              quantity.name(),
              null,
              quantity.amount().setScale(2, RoundingMode.HALF_UP),
              unit == null ? null : unit.setScale(2, RoundingMode.HALF_UP),
              unit == null
                  ? null
                  : quantity.amount().multiply(unit).setScale(2, RoundingMode.HALF_UP),
              unit == null ? "PENDING" : "OK",
              unit == null ? null : "MARKET_MIN_UNIT"));
    }
    return List.copyOf(rows);
  }
}
