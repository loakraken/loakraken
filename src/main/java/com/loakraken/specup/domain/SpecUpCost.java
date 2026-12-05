package com.loakraken.specup.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 후보 비용(#315). unit은 금액 단위(문자열, 지금은 GOLD뿐, 스톤 등 개수 단위가 들어올 수 있음). status: OK(금액 있음), PENDING(시세 칸을
 * 아직 관측하지 못함), UNKNOWN(비용 근거가 없음). 같은 code는 늘 같은 basis 문장이다.
 */
public record SpecUpCost(
    String unit,
    Long amount,
    String status,
    String code,
    String basis,
    Double exact,
    java.time.Instant priceObservedAt,
    Boolean stale,
    Long itemPrice,
    BigDecimal pheonCount) {
  /** pheonCount 없는 비용(코어 젬 교체 비용만 pheonCount가 있다). */
  public SpecUpCost(
      String unit,
      Long amount,
      String status,
      String code,
      String basis,
      Double exact,
      java.time.Instant priceObservedAt,
      Boolean stale,
      Long itemPrice) {
    this(unit, amount, status, code, basis, exact, priceObservedAt, stale, itemPrice, null);
  }

  /**
   * itemPrice: 새로 사는 품목 자체의 가격(지금 품목 판매가를 빼기 전, 보석·연마만, 없으면 null). 추천 순서가 같은 칸을 이어 바꿀 때 거래 가능한 품목은
   * '새 가격 − 앞 단계에서 산 품목 가격'으로 단계 비용을 잰다(PM 총괄 11-19, 비교 기준과 같음). 응답에는 나가지 않는다.
   */
  public SpecUpCost(
      String unit,
      Long amount,
      String status,
      String code,
      String basis,
      Double exact,
      java.time.Instant priceObservedAt,
      Boolean stale) {
    this(unit, amount, status, code, basis, exact, priceObservedAt, stale, null);
  }

  public SpecUpCost withItemPrice(Long price) {
    return new SpecUpCost(
        unit, amount, status, code, basis, exact, priceObservedAt, stale, price, pheonCount);
  }

  /** exact는 반올림 전 금액(카르마·스톤 기대 골드처럼 정수가 아닌 비용). 정수 비용이면 amount와 같다. 효율은 이 값으로 나눈다. */
  public SpecUpCost(String unit, Long amount, String status, String code, String basis) {
    this(unit, amount, status, code, basis, amount == null ? null : amount.doubleValue());
  }

  public SpecUpCost(
      String unit, Long amount, String status, String code, String basis, Double exact) {
    this(unit, amount, status, code, basis, exact, null, null);
  }

  /**
   * 보석 비용에 쓴 시세의 관측 시각(목표·지금 가운데 이른 쪽)과 마지막 관측 값을 썼는지(stale — 3분 칸이 없어 이전 시세를 씀, 지금 시세처럼 보이면 안 된다,
   * PM 총괄 10-25).
   */
  public SpecUpCost withPrice(java.time.Instant observedAt, boolean stale) {
    return new SpecUpCost(
        unit, amount, status, code, basis, exact, observedAt, stale, itemPrice, pheonCount);
  }

  /**
   * 코어 젬 교체 비용의 기준 문장(같은 code는 늘 같은 문장). 어떤 젬으로 바꾸는지는 줄의 coreGemSwap에 있다(PM 총괄 12-01 계획 (a) 1단계).
   */
  public static final String CORE_GEM_SWAP_BASIS =
      "젬 하나를 사서 가공해 바꿔 이 포인트를 맞출 때의 기대 비용(젬 시세·가공 골드)과 기대 전투력·크라켄 점수 변화예요. 바꾸는 젬의 옵션이 빠지는 것까지 넣었어요. 페온은 골드에 넣지 않았고, 이 방법으로 셈한 기대 비용이라 실제보다 높을 수 있어요.";

  /**
   * 아크 그리드 코어 포인트를 젬 교체로 맞출 기대 골드(PM 총괄 12-01). gold = 기대 젬 수 × (젬 1개 시세 + 기대 가공 골드), 페온은 골드에 넣지 않고
   * pheonCount(기대 페온 수, 소수 둘째 자리)로 따로 준다. 반올림 전 값으로 효율을 잰다.
   */
  public static SpecUpCost coreGemSwap(double gold, double pheon, java.time.Instant observedAt) {
    return new SpecUpCost(
        "GOLD",
        Math.round(gold),
        "OK",
        "CORE_GEM_SWAP_EXPECTED",
        CORE_GEM_SWAP_BASIS,
        gold,
        observedAt,
        false,
        null,
        BigDecimal.valueOf(pheon).setScale(2, RoundingMode.HALF_UP));
  }

  /** 서포터 코어 젬 교체 비용의 기준 문장(서포터는 전투력 계산이 없어 점수만 말한다, 계산 검증 12-04). */
  public static final String CORE_GEM_SWAP_SUPPORT_BASIS =
      "젬 하나를 사서 가공해 바꿔 이 포인트를 맞출 때의 기대 비용(젬 시세·가공 골드)과 기대 서포터 점수 변화예요. 바꾸는 젬의 옵션이 빠지는 것까지 넣었어요. 페온은 골드에 넣지 않았고, 이 방법으로 셈한 기대 비용이라 실제보다 높을 수 있어요.";

  /**
   * 서포터 코어 젬 교체 기대 골드(PM 총괄·계산 검증 12-04): 비용 식은 딜러와 같고(역할과 상관없음) code·기준 문장만 서포터용이다(같은 code는 늘 같은
   * 문장).
   */
  public static SpecUpCost coreGemSwapSupport(
      double gold, double pheon, java.time.Instant observedAt) {
    return new SpecUpCost(
        "GOLD",
        Math.round(gold),
        "OK",
        "CORE_GEM_SWAP_EXPECTED_SUPPORT",
        CORE_GEM_SWAP_SUPPORT_BASIS,
        gold,
        observedAt,
        false,
        null,
        BigDecimal.valueOf(pheon).setScale(2, RoundingMode.HALF_UP));
  }

  /** 깨달음 카르마 레벨 기대 골드(반올림 전 값으로 효율 계산). */
  public static SpecUpCost karma(double gold) {
    return new SpecUpCost(
        "GOLD",
        Math.round(gold),
        "OK",
        "KARMA_EXPECTED",
        "단계마다 성공 확률과 실패 시 장인의 기운(천장)으로 구한 기대 시도 수에 시도당 900골드를 곱해 더한 값이에요.",
        gold);
  }

  /** 어빌리티 스톤 목표 조합 기대 골드 = 기대 키트 수(1 ÷ 목표 조합 확률) × 돌 1개 50골드(반올림 전 값으로 효율 계산). */
  public static SpecUpCost stone(double gold) {
    return new SpecUpCost(
        "GOLD",
        Math.round(gold),
        "OK",
        "STONE_EXPECTED_KITS",
        "공식 확률 공개(어빌리티 스톤 자동 세공, 세공 기회 10회)로 구한 목표 조합 기대 돌(키트) 수에 돌 1개 50골드를 곱한 값이에요(페온 제외).",
        gold);
  }

  public static final SpecUpCost PRICE_PENDING =
      new SpecUpCost(
          "GOLD", null, "PENDING", "PRICE_PENDING", "보석 시세를 아직 받지 못했어요. 잠시 뒤 다시 확인해 주세요.");
  public static final SpecUpCost NO_PRICE_SOURCE =
      new SpecUpCost(
          "GOLD", null, "UNKNOWN", "NO_PRICE_SOURCE", "이 종류 보석은 시세 표에 없어 비용을 계산하지 않았어요.");
  public static final SpecUpCost QUALITY_COST_UNCONFIRMED =
      new SpecUpCost(
          "GOLD",
          null,
          "UNKNOWN",
          "QUALITY_COST_UNCONFIRMED",
          "품질 업그레이드 비용(공식 확률·비용)을 아직 확인하지 않아 비용을 계산하지 않았어요.");
  public static final SpecUpCost BOOK_COUNT_UNCONFIRMED =
      new SpecUpCost(
          "GOLD",
          null,
          "UNKNOWN",
          "BOOK_COUNT_UNCONFIRMED",
          "각인 레벨당 필요한 각인서 수를 아직 확인하지 않아 비용을 계산하지 않았어요.");

  /** 재련 계획(업화·전율 일반 재련 11~25단계)이 다루지 않는 재련 후보(상급 재련, 계열을 모르는 장비). */
  public static final SpecUpCost REFINE_COST_UNCONFIRMED =
      new SpecUpCost(
          "GOLD",
          null,
          "UNKNOWN",
          "REFINE_COST_UNCONFIRMED",
          "재련 계획(업화·전율 일반 재련 11~25단계)이 다루지 않는 항목이라 비용을 계산하지 않았어요.");

  /** 장신구 연마 교체(#575): 연마 옵션을 바꾼 장신구의 매물 시세를 아직 쓰지 않는다. */
  public static final SpecUpCost POLISH_COST_UNCONFIRMED =
      new SpecUpCost(
          "GOLD",
          null,
          "UNKNOWN",
          "POLISH_COST_UNCONFIRMED",
          "연마 옵션을 바꾼 장신구의 매물 시세를 아직 받지 않아 비용을 계산하지 않았어요.");

  /**
   * 장신구 연마 교체 비용(비교 기준 B와 같은 규칙): 목표 연마 조합 장신구의 즉시 구매 최저가 − 지금 장신구 조합의 즉시 구매 최저가(지금 장신구가 거래 가능할
   * 때만), 0보다 작으면 0. 시세 칸은 고대·4티어·품질 조건 없음, 그 연마 값들이 있는 매물(다른 줄 허용).
   */
  public static SpecUpCost polish(long amount, boolean currentSubtracted) {
    return currentSubtracted
        ? new SpecUpCost(
            "GOLD",
            amount,
            "OK",
            "POLISH_UPGRADE",
            "목표 연마 조합 장신구의 즉시 구매 최저가에서 지금 장신구 조합의 즉시 구매 최저가를 뺐어요(품질 조건 없음, 판매 수수료는 빼지 않음).")
        : new SpecUpCost(
            "GOLD",
            amount,
            "OK",
            "POLISH_BUY",
            "목표 연마 조합 장신구의 즉시 구매 최저가예요(품질 조건 없음). 지금 장신구는 거래할 수 없어 빼지 않았어요.");
  }

  /** 연마 조합 시세 칸을 아직 채우지 못했을 때(채우기 스위치가 켜져 있을 때만). */
  public static final SpecUpCost POLISH_PRICE_PENDING =
      new SpecUpCost(
          "GOLD", null, "PENDING", "PRICE_PENDING", "장신구 매물 시세를 아직 받지 못했어요. 잠시 뒤 다시 확인해 주세요.");

  /** 목표 연마 조합 매물이 지금 없을 때. */
  public static final SpecUpCost POLISH_NO_LISTING =
      new SpecUpCost(
          "GOLD", null, "UNKNOWN", "POLISH_NO_LISTING", "이 연마 조합의 장신구 매물이 지금 없어 비용을 계산하지 않았어요.");

  /** 어빌리티 스톤(#575): 목표 조합까지의 기대 세공 비용을 아직 넣지 않았다. */
  public static final SpecUpCost STONE_COST_UNCONFIRMED =
      new SpecUpCost(
          "GOLD",
          null,
          "UNKNOWN",
          "STONE_COST_UNCONFIRMED",
          "목표 조합 어빌리티 스톤을 만드는 기대 비용을 아직 확인하지 않아 비용을 계산하지 않았어요.");

  /** 깨달음 카르마 레벨(#575). */
  public static final SpecUpCost KARMA_COST_UNCONFIRMED =
      new SpecUpCost(
          "GOLD",
          null,
          "UNKNOWN",
          "KARMA_COST_UNCONFIRMED",
          "깨달음 카르마 레벨을 올리는 비용(확률·골드)을 아직 확인하지 않아 비용을 계산하지 않았어요.");

  /** 아크 그리드 코어 포인트(PM 총괄 12-01): 포인트는 장착 젬(코어 포인트·의지력)으로 오르고 코어 등급은 시세가 없어, 올리는 비용을 아직 계산하지 않는다. */
  public static final SpecUpCost CORE_COST_UNCONFIRMED =
      new SpecUpCost(
          "GOLD",
          null,
          "UNKNOWN",
          "CORE_COST_UNCONFIRMED",
          "코어 포인트를 올리는 비용(젬 교체·가공)을 아직 확인하지 않아 비용을 계산하지 않았어요.");

  /** 아바타 등급(PM 총괄 12-04): 아바타 시세(거래소)를 아직 쓰지 않아 올리는 비용을 계산하지 않는다. */
  public static final SpecUpCost AVATAR_COST_UNCONFIRMED =
      new SpecUpCost(
          "GOLD",
          null,
          "UNKNOWN",
          "AVATAR_COST_UNCONFIRMED",
          "아바타를 사는 비용(거래소 시세)을 아직 받지 않아 비용을 계산하지 않았어요.");

  /** 아바타 칸 시세를 아직 받지 못했거나 6시간이 지났을 때(예열이 채움). code·status는 보석과 같은 PRICE_PENDING(새 값 없음). */
  public static final SpecUpCost AVATAR_PRICE_PENDING =
      new SpecUpCost(
          "GOLD", null, "PENDING", "PRICE_PENDING", "아바타 시세를 아직 받지 못했어요. 잠시 뒤 다시 확인해 주세요.");

  /** 그 직업·부위·등급의 거래소 아바타 매물이 지금 없을 때. */
  public static final SpecUpCost AVATAR_NO_LISTING =
      new SpecUpCost(
          "GOLD",
          null,
          "UNKNOWN",
          "AVATAR_NO_LISTING",
          "이 부위·등급의 거래소 아바타 매물이 지금 없어 비용을 계산하지 않았어요.");

  /**
   * 아바타 등급 줄 비용(PM 총괄 12-04): 그 직업이 입을 수 있는 그 부위·등급 거래소 아바타의 즉시 구매 최저가. 지금 아바타 판매가는 빼지 않아(거래 가능 여부를
   * 알 수 없음) 실제보다 높을 수 있다(계산 검증 12-04, 연마 POLISH_BUY와 같음).
   */
  public static SpecUpCost avatarBuy(long amount, java.time.Instant observedAt) {
    return new SpecUpCost(
            "GOLD",
            amount,
            "OK",
            "AVATAR_BUY",
            "이 직업이 입을 수 있는 그 부위·등급 거래소 아바타의 즉시 구매 최저가예요. 지금 아바타 판매가는 빼지 않아 실제보다 높을 수 있어요.")
        .withPrice(observedAt, false);
  }

  /** 팔 보호구(완갑) 재련(#575). */
  public static final SpecUpCost ARM_GUARD_COST_UNCONFIRMED =
      new SpecUpCost(
          "GOLD",
          null,
          "UNKNOWN",
          "ARM_GUARD_COST_UNCONFIRMED",
          "팔 보호구 재련 비용(확률·재료)을 아직 확인하지 않아 비용을 계산하지 않았어요.");

  /**
   * 팔 보호구(완갑) 재련 기대 비용: 단계마다 회차별 최적 전략(시도마다 쓸 숨결 수를 골라 기대 비용 최소, 용암·빙하는 싼 숨결부터)의 기대 소모 × 재료 1개 즉시
   * 구매 최저가 + 기대 골드의 합. 성장 지원·책은 없다.
   */
  public static SpecUpCost armGuardExpected(long amount) {
    return new SpecUpCost(
        "GOLD",
        amount,
        "OK",
        "ARM_GUARD_EXPECTED",
        "단계마다 시도마다 숨결(용암·빙하) 사용 개수를 골라 기대 비용이 가장 작은 방법(장인의 기운·실패 횟수는 각 단계 0에서 시작)의 기대 소모에 재료 1개 즉시 구매 최저가를 곱하고 골드를 더한 값이에요."
            + " 장비 성장(경험치) 비용과 실링은 넣지 않았어요.");
  }

  /**
   * 상급 재련 기대 비용(계산 검증 명세 2026-11-22): 10단계 구간마다 정확한 기대 턴 수(일반·무료·선조·강화 선조) × 턴 종류별 1회 비용(재료 1개 즉시
   * 구매 최저가 + 골드)의 합. 턴 종류마다 숨결·책 사용을 하나씩 골라 기대 비용이 가장 작은 조합(숨결·책 시세가 없으면 그 재료를 쓰는 조합은 빼고). 같은 코드는
   * 같은 문장이라, 고른 조합·담금질 단계는 문장에 넣지 않는다.
   */
  public static SpecUpCost advancedRefineExpected(long amount) {
    return new SpecUpCost(
        "GOLD",
        amount,
        "OK",
        "ADVANCED_REFINE_EXPECTED",
        "10단계 구간마다 일반·무료·선조 턴의 기대 횟수에 턴마다 재료 1개 즉시 구매 최저가와 골드를 곱해 더한 상급 재련 기대 비용이에요(턴 종류마다 숨결·책 사용을 골라 기대 비용이 가장 작은 조합, 시세가 없는 숨결·책은 쓰지 않음)."
            + " 지금 단계의 상급 경험치·선조 구슬은 0으로 가정했어요. 실링, 장비 성장(경험치) 비용과 10·20·30단계를 넘는 담금질 재료(귀속)는 넣지 않았어요."
            + " 일부 값(10~40단계 1회 재료, 나베르 뒤 선조 확률)은 아직 한 곳에서만 확인한 값이에요.");
  }

  /** 재련 재료 시세 예열 전이거나 필요한 재료 시세가 없을 때. code·status는 보석과 같은 PRICE_PENDING(새 값 없음). */
  public static final SpecUpCost REFINE_PRICE_PENDING =
      new SpecUpCost(
          "GOLD", null, "PENDING", "PRICE_PENDING", "재련 재료 시세를 아직 받지 못했어요. 잠시 뒤 다시 확인해 주세요.");

  /**
   * 일반 재련 기대 비용: 단계마다 회차별 최적 전략(시도마다 숨결·책 사용을 골라 기대 비용 최소, 장인의 기운·실패 횟수는 각 단계 0에서 시작)의 기대 소모 × 재료
   * 1개 즉시 구매 최저가 + 기대 골드의 합. 업화(티어 4) 1~18단계는 성장 지원으로 재련 돌파 골드 20% 감소(재료·실링은 그대로) — 공식 공지 13307
   * (2025-12-10)과 게임 가이드 '재련'(2026-07-14 수정, 10-25 확인)의 현재 규칙.
   */
  public static SpecUpCost refineExpected(long amount) {
    return new SpecUpCost(
        "GOLD",
        amount,
        "OK",
        "REFINE_EXPECTED",
        "단계마다 시도마다 숨결·책 사용을 골라 기대 비용이 가장 작은 방법(장인의 기운·실패 횟수는 각 단계 0에서 시작)의 기대 소모에 재료 1개 즉시 구매 최저가를 곱하고 골드를 더한 값이에요."
            + " 업화 18단계까지는 성장 지원 20% 적용(재련 골드만). 장비 성장(경험치) 비용은 넣지 않았어요.");
  }

  /**
   * 거래소(경매장) 판매 수수료: 판매 금액 전체의 5%, 1골드 미만 올림(계산 검증 10-11 20:35, 두 출처 이상). 레이드 경매 분배금 규칙(10만 골드
   * 초과분)과 다르다.
   */
  public static long exchangeSaleFee(long price) {
    return BigDecimal.valueOf(price)
        .multiply(EXCHANGE_FEE)
        .setScale(0, RoundingMode.CEILING)
        .longValue();
  }

  public static final BigDecimal EXCHANGE_FEE = new BigDecimal("0.05");

  /**
   * 보석 비용(10-18 판정, 10-11 판정 (a) 대체): 목표 레벨 즉시 구매 최저가 − 지금 보석 즉시 구매 최저가(판매 수수료는 빼지 않음 — 수수료를 넣은 실제
   * 부담은 줄 상세 SELL 줄의 sellFeeGold). 지금 보석이 귀속이면 팔 수 없어 빼지 않는다. 0보다 작으면 0.
   */
  public static SpecUpCost gem(long nextPrice, Long currentPrice, boolean currentBound) {
    return gemCost(nextPrice, currentPrice, currentBound).withItemPrice(nextPrice);
  }

  private static SpecUpCost gemCost(long nextPrice, Long currentPrice, boolean currentBound) {
    if (currentBound)
      return new SpecUpCost(
          "GOLD",
          nextPrice,
          "OK",
          "GEM_BUY_BOUND",
          "목표 레벨 보석의 즉시 구매 최저가예요(지금 보석은 귀속이라 판매가를 빼지 않음).");
    if (currentPrice == null)
      return new SpecUpCost("GOLD", nextPrice, "OK", "GEM_BUY", "목표 레벨 보석의 즉시 구매 최저가예요.");
    return new SpecUpCost(
        "GOLD",
        Math.max(0, nextPrice - currentPrice),
        "OK",
        "GEM_UPGRADE",
        "목표 레벨 보석 즉시 구매 최저가에서 지금 보석의 즉시 구매 최저가를 뺐어요(판매 수수료는 빼지 않음).");
  }

  /** 유물 각인 레벨 1당 각인서 권수(공식 가이드 '각인', 검증 표본 spec-up/cost-rules-2026-10-12.json, L30). */
  public static final int BOOKS_PER_LEVEL = 5;

  /** 각인서 시세 예열 전이거나 시세가 없을 때. code·status는 보석과 같은 PRICE_PENDING(새 값 없음, PM-백엔드 10-12 04:08). */
  public static final SpecUpCost BOOK_PRICE_PENDING =
      new SpecUpCost(
          "GOLD", null, "PENDING", "PRICE_PENDING", "각인서 시세를 아직 받지 못했어요. 잠시 뒤 다시 확인해 주세요.");

  /** 유물 각인 +1 비용 = 5권 × 유물 각인서 1권 즉시 구매 최저가. */
  public static SpecUpCost engravingBooks(long unitPrice) {
    return engravingBooks(unitPrice, 1);
  }

  /** 유물 각인 +levels 비용 = 5권 × levels × 1권 즉시 구매 최저가(다단계 누적 줄). 같은 code는 같은 문장. */
  public static SpecUpCost engravingBooks(long unitPrice, int levels) {
    return new SpecUpCost(
        "GOLD",
        unitPrice * BOOKS_PER_LEVEL * levels,
        "OK",
        "ENGRAVING_BOOK_BUY",
        "유물 각인서(각인 레벨 1당 5권, 올리는 레벨 수만큼)의 즉시 구매 최저가 합이에요.");
  }

  /** 1만 골드당 전투력(소수 둘째 자리). 비용이 없거나 0 이하면 null. */
  /**
   * 정렬·고르기용 효율: Δ × 10,000 ÷ 비용(반올림 없음, 소수 12자리). 화면 값(efficiency, 둘째 자리)으로 고르면 0.6476·0.6517이 같아져
   * 뒤 기준(id)으로 갈린다(계산 검증 11-01). 비용이 0 이하이거나 모르면 null(efficiency와 같은 조건).
   */
  public static BigDecimal rankEfficiency(BigDecimal delta, Long amount) {
    if (delta == null || amount == null || amount <= 0) return null;
    return delta
        .multiply(BigDecimal.valueOf(10_000))
        .divide(BigDecimal.valueOf(amount), 12, RoundingMode.HALF_UP);
  }

  public static BigDecimal efficiency(BigDecimal delta, Long amount) {
    if (delta == null || amount == null || amount <= 0) return null;
    return delta
        .multiply(BigDecimal.valueOf(10_000))
        .divide(BigDecimal.valueOf(amount), 2, RoundingMode.HALF_UP);
  }
}
