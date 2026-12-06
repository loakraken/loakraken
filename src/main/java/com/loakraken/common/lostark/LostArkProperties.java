package com.loakraken.common.lostark;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 공식 API 호출 설정. 분당 예산·동시 호출은 운영 환경 값으로 바꿀 수
 * 있다(LOSTARK_REQUESTS_PER_MINUTE·LOSTARK_MAX_CONCURRENT_REQUESTS, 기본 90·4). 공식 한도는 운영 클라이언트 기준
 * 300회/분이다(12-05). 잘못 넣어도 한도를 넘지 않게 시작할 때 상한을 검사한다(보안 12-05).
 */
@ConfigurationProperties("lostark")
public record LostArkProperties(
    @DefaultValue("https://developer-lostark.game.onstove.com") URI baseUrl,
    @DefaultValue("") String apiKey,
    @DefaultValue("3s") Duration connectTimeout,
    @DefaultValue("5s") Duration readTimeout,
    @DefaultValue("90") int requestsPerMinute,
    @DefaultValue("4") int maxConcurrentRequests,
    @DefaultValue("5m") Duration summaryTtl) {
  /** 분당 예산 상한: 공식 한도 300의 95%. 넘으면 시작하지 않는다. */
  public static final int MAX_REQUESTS_PER_MINUTE = 285;

  /** 인스턴스당 동시 호출 상한. 넘으면 시작하지 않는다. */
  public static final int MAX_CONCURRENT_REQUESTS = 16;

  public LostArkProperties {
    if (connectTimeout.isNegative()
        || connectTimeout.isZero()
        || readTimeout.isNegative()
        || readTimeout.isZero()
        || summaryTtl.isNegative()
        || summaryTtl.isZero()
        || requestsPerMinute < 1
        || maxConcurrentRequests < 1) {
      throw new IllegalArgumentException("외부 API 타임아웃, TTL 및 호출 제한은 양수여야 합니다.");
    }
    if (requestsPerMinute > MAX_REQUESTS_PER_MINUTE
        || maxConcurrentRequests > MAX_CONCURRENT_REQUESTS)
      throw new IllegalArgumentException(
          "공식 API 분당 예산은 "
              + MAX_REQUESTS_PER_MINUTE
              + ", 동시 호출은 "
              + MAX_CONCURRENT_REQUESTS
              + " 이하여야 합니다.");
  }

  @Override
  public String toString() {
    return "LostArkProperties[apiKey=REDACTED]";
  }
}
