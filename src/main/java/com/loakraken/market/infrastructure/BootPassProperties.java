package com.loakraken.market.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 시세 표 칸 예열의 기동 뒤 첫 판(보석·장신구) 하루(KST) 공식 호출 상한(보안·PM 총괄 12-05). 재시작이 천천히 이어져도 첫 판마다 표 전체를 다시 받지 않게,
 * 모든 인스턴스가 Valkey 카운터 하나를 나눠 쓴다. 넘거나 카운터를 읽지 못하면 첫 판을 끝내고 평소 속도로 돌아간다.
 *
 * @param maxCallsPerDay 첫 판 하루 공식 호출 상한(기본 200 = 표 한 판 최대 44칸의 약 네 번). 0이면 첫 판을 하지 않는다
 */
@ConfigurationProperties("market.warmup.boot-pass")
public record BootPassProperties(@DefaultValue("200") int maxCallsPerDay) {
  public BootPassProperties {
    if (maxCallsPerDay < 0) throw new IllegalArgumentException("첫 판 하루 호출 상한은 0 이상이어야 합니다.");
  }
}
