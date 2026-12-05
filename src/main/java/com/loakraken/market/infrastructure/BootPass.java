package com.loakraken.market.infrastructure;

import java.util.Set;

/**
 * 시세 표 칸 예열의 기동 뒤 첫 판이 끝났는지(PM 총괄 12-05). 받을 칸을 다 받았거나(refreshed·idle), 경매장 스위치가 꺼져 받을 일이 없으면(off)
 * 끝난다. 분당 상한(capped)·사용자 채우기 잠금(busy)·실패(failed)면 다음 틱에 이어 받는다.
 */
final class BootPass {
  private BootPass() {}

  private static final Set<String> DONE = Set.of("refreshed", "idle", "off");

  static boolean done(String outcome) {
    return DONE.contains(outcome);
  }
}
