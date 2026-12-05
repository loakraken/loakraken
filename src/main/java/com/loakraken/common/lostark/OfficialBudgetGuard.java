package com.loakraken.common.lostark;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 공식 API 예산 설정 검사(보안 12-05, 공식 한도 300 대비). 분당 예산(lostark.requests-per-minute)을 운영 환경 값으로 바꿀 수 있게
 * 되어, 예산과 맞지 않는 몫을 넣으면 시작하지 않는다.
 *
 * <ul>
 *   <li>사용자 몫을 남기는 예약(reserve)은 모두 예산보다 작아야 한다. 같거나 크면 그 작업은 한 번도 부르지 못하거나, 사용자 몫이 남지 않는다.
 *   <li>기능·방문자별 분당 몫(cap)은 예산 이하여야 한다.
 *   <li>작업별 하루 상한은 0 이상, 그 작업의 분당 상한 × 1,440 이하여야 한다.
 * </ul>
 *
 * 다른 모듈의 설정 값은 이름으로만 읽는다(모듈 사이 의존 없음). 기본값은 각 설정의 기본값과 같다. 코드에 고정된 예약(시세 예열·매물 채우기 40, 재료 검색 30)도
 * 함께 본다.
 */
@Component
public class OfficialBudgetGuard {
  /** 코드에 고정된 예약 가운데 가장 큰 값(시세 예열·거래량 예열·매물 채우기 40). */
  static final int FIXED_RESERVE = 40;

  /** 설정 이름 → 기본값. 예산보다 작아야 한다. */
  static final Map<String, Integer> RESERVES = new LinkedHashMap<>();

  /** 설정 이름 → 기본값. 예산 이하여야 한다. */
  static final Map<String, Integer> CAPS = new LinkedHashMap<>();

  /** 하루 분 수. 하루 상한은 자기 분당 상한 × 이 값을 넘지 못한다(넘으면 하루 상한이 아무 일도 하지 않는 오타). */
  static final int MINUTES_PER_DAY = 1440;

  /**
   * 하루 상한 설정 이름 → (기본값, 그 작업의 분당 상한 이름, 그 기본값). 0 이상, 분당 상한 × 1,440 이하여야 한다(보안 #1339·#1341). 하루 수는
   * Valkey에서 모든 인스턴스를 합해 세고 분당 상한은 인스턴스마다 세므로, 인스턴스가 여럿이면 이 경계는 실제로 닿을 수 있는 하루 수보다 작다(보수적). 목적은 하루
   * 상한이 아무 일도 하지 않게 되는 오타를 막는 것이다.
   */
  static final Map<String, Daily> DAILY = new LinkedHashMap<>();

  record Daily(int fallback, String perMinute, int perMinuteFallback) {}

  static {
    RESERVES.put("stats.collector.reserve", 40);
    RESERVES.put("market.auction-search.reserve", 30);
    RESERVES.put("market.gem-filter.reserve", 40);
    RESERVES.put("official-watch.reserve", 40);
    RESERVES.put("shop-notice.reserve", 40);
    RESERVES.put("character.roster-combat-power.reserve", 30);
    CAPS.put("lostark.client-limit.official-per-minute", 20);
    CAPS.put("lostark.client-limit.material-search-all-per-minute", 36);
    CAPS.put("market.auction-search.quota-per-minute", 20);
    CAPS.put("market.gem-filter.quota-per-minute", 10);
    CAPS.put("market.warmup.max-calls-per-minute", 15);
    CAPS.put("market.volume-warmup.max-calls-per-minute", 15);
    CAPS.put("lostark.client-limit.board-fill-per-minute", 10);
    CAPS.put("lostark.client-limit.board-fill-all-per-minute", 40);
    DAILY.put(
        "market.volume-warmup.max-calls-per-day",
        new Daily(2000, "market.volume-warmup.max-calls-per-minute", 15));
    DAILY.put(
        "market.warmup.boot-pass.max-calls-per-day",
        new Daily(200, "market.warmup.max-calls-per-minute", 15));
  }

  /** 검사를 끄는 설정은 두지 않는다(코드 리뷰 #1339 P3: 운영에서 꺼지지 않게). 예산을 일부러 아주 작게 둔 시험은 이 빈을 바꿔 끼운다. */
  public OfficialBudgetGuard(Environment environment, LostArkProperties properties) {
    check(properties.requestsPerMinute(), name -> value(environment, name));
  }

  /** 맞지 않는 값이 있으면 IllegalStateException(시작하지 않음). 값은 숫자만 알리고 키는 남기지 않는다. */
  static void check(int budget, java.util.function.Function<String, Integer> values) {
    var problems = new ArrayList<String>();
    if (FIXED_RESERVE >= budget) problems.add("fixed reserve " + FIXED_RESERVE + " >= budget");
    RESERVES.forEach(
        (name, fallback) -> {
          var value = values.apply(name);
          int reserve = value == null ? fallback : value;
          if (reserve < 0 || reserve >= budget) problems.add(name + "=" + reserve + " >= budget");
        });
    CAPS.forEach(
        (name, fallback) -> {
          var value = values.apply(name);
          int cap = value == null ? fallback : value;
          if (cap < 1 || cap > budget) problems.add(name + "=" + cap + " > budget");
        });
    DAILY.forEach(
        (name, daily) -> {
          var value = values.apply(name);
          int perDay = value == null ? daily.fallback() : value;
          var minuteValue = values.apply(daily.perMinute());
          long ceiling =
              (long) (minuteValue == null ? daily.perMinuteFallback() : minuteValue)
                  * MINUTES_PER_DAY;
          if (perDay < 0) problems.add(name + "=" + perDay + " < 0");
          else if (perDay > ceiling)
            problems.add(name + "=" + perDay + " > " + daily.perMinute() + " x " + MINUTES_PER_DAY);
        });
    if (!problems.isEmpty())
      throw new IllegalStateException(
          "공식 API 예산 " + budget + "과 맞지 않는 설정이 있어 시작하지 않습니다: " + String.join(", ", problems));
  }

  private static Integer value(Environment environment, String name) {
    return environment.getProperty(name, Integer.class);
  }
}
