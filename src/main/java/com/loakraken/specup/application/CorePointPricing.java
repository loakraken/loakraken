package com.loakraken.specup.application;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.market.application.ArkGridGemPriceService;
import com.loakraken.specup.domain.SpecUpCost;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * 아크 그리드 코어 포인트를 목표까지 올리는 방법과 그 비용·기대 전투력 변화(스펙업 코어 줄, PM 총괄 12-01). 목록은 이 인터페이스만 부른다: 지금 구현은 젬
 * 교체({@link GemSwapCorePointPricing})이고, 게임 업데이트로 방법이 바뀌면 구현만 바꾼다.
 */
public interface CorePointPricing {
  /**
   * 목표 하나를 맞추는 교체 가정: 비용, 그 교체의 기대 전투력 변화율(%, 성공한 끝에 대한 조건부 기대값 — 바꾸는 젬의 옵션이 빠지는 것까지), 바꾸는 젬의 공식
   * 번호(Index)·새 젬 종류·등급(HERO·RARE).
   */
  record Swap(
      SpecUpCost cost,
      double expectedGainPct,
      int gemIndex,
      String type,
      String grade,
      /**
       * 성공한 끝을 크라켄 점수가 읽는 값으로 묶은 분포(가중 합 1): 바꾼 뒤 코어 포인트와 공격력·추가 피해·보스 피해 젬 효과 레벨 합. 상태의 옵션 레벨을 읽지
       * 못하면 null(Δ크라켄 점수 없음, PM 총괄 12-02 계획 (a) 2단계).
       */
      Map<Outcome, Double> outcomes) {}

  /**
   * 교체 끝 하나가 크라켄 점수 입력에 주는 값: 바꾼 뒤 실제 코어 포인트(구간으로 내리지 않음)와 세 젬 효과의 레벨 합. 딜러는 공격력·추가 피해·보스 피해,
   * 서포터(support)는 아군 공격 강화·아군 피해 강화·낙인력(서포터 점수식이 읽는 젬 효과, 계산 검증 12-04).
   */
  record Outcome(
      int point,
      int attack,
      int addDamage,
      int bossDamage,
      int allyAttack,
      int allyDamage,
      int brand,
      boolean support) {
    /** 끝을 도는 순서(PM 총괄 12-06): 분포의 합은 이 순서로 더한다. 기록의 해시 값은 자바 명세가 정하지 않으므로 해시 맵의 순서에 기대지 않는다. */
    static final java.util.Comparator<Outcome> ORDER =
        java.util.Comparator.comparingInt(Outcome::point)
            .thenComparingInt(Outcome::attack)
            .thenComparingInt(Outcome::addDamage)
            .thenComparingInt(Outcome::bossDamage)
            .thenComparing(Outcome::support)
            .thenComparingInt(Outcome::allyAttack)
            .thenComparingInt(Outcome::allyDamage)
            .thenComparingInt(Outcome::brand);

    /** 딜러 끝. */
    public Outcome(int point, int attack, int addDamage, int bossDamage) {
      this(point, attack, addDamage, bossDamage, 0, 0, 0, false);
    }

    /** 서포터 끝. */
    static Outcome support(int point, int allyAttack, int allyDamage, int brand) {
      return new Outcome(point, 0, 0, 0, allyAttack, allyDamage, brand, true);
    }
  }

  /**
   * 서포터 교체의 값(PM 총괄·계산 검증 12-04): 성공한 끝 분포의 기대 Δ서포터 점수(반올림 전). 잴 수 없으면 null. 서포터는 시뮬레이터 전투력이 없어 이
   * 값으로 교체를 고른다.
   */
  @FunctionalInterface
  interface SupportValuer {
    Double expectedDelta(Map<Outcome, Double> outcomes);
  }

  /** 코어 하나의 목표 포인트마다 교체 가정. 값을 매길 수 있는 목표만 들어 있고(없으면 그 줄은 비용 미확정 그대로), 캐시만 읽고 공식 호출은 없다. */
  Map<Integer, Swap> swaps(
      CharacterResult snapshot, CharacterLoadout.GridSlot core, List<Integer> targetPoints);

  /**
   * swaps와 같고, 서포터면 supportValuer로 교체 값을 잰다(없으면 서포터는 빈 값). 딜러는 supportValuer를 쓰지 않는다(값이 예전과 같음).
   */
  default Map<Integer, Swap> swaps(
      CharacterResult snapshot,
      CharacterLoadout.GridSlot core,
      List<Integer> targetPoints,
      SupportValuer supportValuer) {
    return swaps(snapshot, core, targetPoints);
  }

  /** 목록 캐시 지문 꼬리: 비용에 쓰는 시세가 바뀌면 달라진다. 쓸 시세가 없으면 빈 글(지문이 예전과 같음). */
  String signature();

  /**
   * 요청 하나의 시세 읽기(PM 총괄 12-07 S9a)가 한 번 읽어 두는 젬 시세. 캐시를 읽지 못했으면 빈 값이고, 그러면 그 요청은 {@link #gemPrices}로
   * 지금처럼 읽는다. 기본은 젬 시세를 쓰지 않는 구현이라 빈 목록.
   */
  default Optional<List<ArkGridGemPriceService.Price>> gemPricesUnlessError() {
    return Optional.of(List.of());
  }

  /**
   * gemPricesUnlessError와 같고, 젬 교체 순위 스캔을 source(요청 하나의 스냅숏 묶음, #1418)에서 읽는다. 기본은 source를 쓰지 않는다.
   */
  default Optional<List<ArkGridGemPriceService.Price>> gemPricesUnlessError(
      com.loakraken.market.application.MarketSnapshotSource source) {
    return gemPricesUnlessError();
  }

  /** 지금처럼 읽는 젬 시세(읽지 못하면 빈 목록). 기본은 빈 목록. */
  default List<ArkGridGemPriceService.Price> gemPrices() {
    return List.of();
  }

  /** swaps와 같고, 젬 시세를 prices에서 받는다(요청 하나의 시세 읽기, 필요할 때만 부름). 기본은 prices를 쓰지 않는다. */
  default Map<Integer, Swap> swaps(
      CharacterResult snapshot,
      CharacterLoadout.GridSlot core,
      List<Integer> targetPoints,
      SupportValuer supportValuer,
      Supplier<List<ArkGridGemPriceService.Price>> prices) {
    return swaps(snapshot, core, targetPoints, supportValuer);
  }

  /** signature와 같고, 젬 시세를 prices에서 받는다. 기본은 prices를 쓰지 않는다. */
  default String signature(List<ArkGridGemPriceService.Price> prices) {
    return signature();
  }
}
