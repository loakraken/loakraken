package com.loakraken;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 시험용: 미터가 등록 때 요청한 분포 설정(이름별)을 모은다. SimpleMeterRegistry는 히스토그램 버킷을 만들지 않으므로(서버의 Prometheus는 만듦)
 * 요청한 설정으로 히스토그램 여부를 확인한다. 미터를 등록하기 전에 부른다.
 */
public final class MeterDistributions {
  private MeterDistributions() {}

  public static Map<String, DistributionStatisticConfig> capture(MeterRegistry registry) {
    var configs = new ConcurrentHashMap<String, DistributionStatisticConfig>();
    registry
        .config()
        .meterFilter(
            new MeterFilter() {
              @Override
              public DistributionStatisticConfig configure(
                  Meter.Id id, DistributionStatisticConfig config) {
                configs.put(id.getName(), config);
                return config;
              }
            });
    return configs;
  }
}
