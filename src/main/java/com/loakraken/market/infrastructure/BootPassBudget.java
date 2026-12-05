package com.loakraken.market.infrastructure;

import com.loakraken.market.application.MarketCache;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.stereotype.Component;

/**
 * 첫 판 하루(KST) 공식 호출 몫(보안·PM 총괄 12-05). 호출 한 번마다 Valkey 카운터를 1 올리고, 상한을 넘으면 되돌린 뒤 거절한다. 카운터를 읽지 못하면
 * 거절한다(장애 때 닫히는 쪽, 거래량 예열의 하루 상한과 같은 규칙).
 */
@Component
class BootPassBudget {
  private static final ZoneId KST = ZoneId.of("Asia/Seoul");

  private final MarketCache cache;
  private final BootPassProperties properties;
  private final Clock clock;

  BootPassBudget(MarketCache cache, BootPassProperties properties, Clock clock) {
    this.cache = cache;
    this.properties = properties;
    this.clock = clock;
  }

  /** 예열 분당 상한을 먼저 보고, 지나면 첫 판 하루 몫을 잡는다. 하루 몫에서 막히면 capped를 켠다(그 첫 판을 끝내라는 뜻). */
  java.util.function.BooleanSupplier allow(
      java.util.function.BooleanSupplier perMinute,
      java.util.concurrent.atomic.AtomicBoolean capped) {
    return () -> {
      if (!perMinute.getAsBoolean()) return false;
      if (take()) return true;
      capped.set(true);
      return false;
    };
  }

  /** 첫 판 호출 한 번을 잡는다. 오늘 몫이 남았으면 true. */
  boolean take() {
    if (properties.maxCallsPerDay() == 0) return false;
    var today = LocalDate.now(clock.withZone(KST));
    long total = cache.addBootPassCalls(today, 1);
    if (total == Long.MAX_VALUE) return false;
    if (total > properties.maxCallsPerDay()) {
      cache.addBootPassCalls(today, -1);
      return false;
    }
    return true;
  }
}
