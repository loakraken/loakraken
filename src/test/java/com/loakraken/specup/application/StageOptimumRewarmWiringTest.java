package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.market.application.MarketCache;
import com.loakraken.market.application.MarketQueryService;
import com.loakraken.market.application.RefiningMaterialPriceService;
import com.loakraken.market.application.RefiningMaterialPricesStored;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * 단계 풀이 다시 채우기의 알림 연결(코드 리뷰 #1459 지적 2). 예열이 Spring 이벤트로 보낸 저장 알림이 실제 컨텍스트에서 패키지 안 리스너(onStored)에
 * 닿아 실행 하나를 돌린다. 스위치가 꺼져 있으면 같은 알림에 아무것도 돌지 않는다.
 */
class StageOptimumRewarmWiringTest {
  private static final Instant AT = Instant.parse("2026-12-09T01:00:00Z");

  @Test
  void 예열의_저장_알림은_컨텍스트에서_리스너에_닿아_실행_하나를_돌린다() throws Exception {
    var specUp = mock(SpecUpService.class);
    when(specUp.stageRewarmEnabled()).thenReturn(true);
    when(specUp.drainRecentStages()).thenReturn(List.of());
    var meters = new SimpleMeterRegistry();
    try (var context = context(specUp, meters)) {
      context.publishEvent(new RefiningMaterialPricesStored(AT));
      verify(specUp, timeout(10_000)).drainRecentStages();
      // 운영 생성자는 기동 뒤 첫 실행에 단계표 전체를 함께 읽는다.
      verify(specUp, timeout(10_000)).allStages();
      var rewarm = context.getBean(StageOptimumRewarm.class);
      long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      while (meters.get("loakraken.spec_up.stage_rewarm.run").timer().count() < 1
          && System.nanoTime() < deadline) Thread.sleep(10);
      assertThat(meters.get("loakraken.spec_up.stage_rewarm.run").timer().count()).isEqualTo(1);
      context.close();
      assertThat(rewarm.awaitStopped(Duration.ofSeconds(10))).as("컨텍스트를 닫으면 멈춘다").isTrue();
    }
  }

  @Test
  void 스위치가_꺼져_있으면_같은_알림에_아무것도_돌지_않는다() throws Exception {
    var specUp = mock(SpecUpService.class);
    when(specUp.stageRewarmEnabled()).thenReturn(false);
    var meters = new SimpleMeterRegistry();
    try (var context = context(specUp, meters)) {
      context.publishEvent(new RefiningMaterialPricesStored(AT));
      Thread.sleep(200);
      assertThat(meters.get("loakraken.spec_up.stage_rewarm.run").timer().count()).isZero();
      verify(specUp, org.mockito.Mockito.never()).allStages();
    }
  }

  private static AnnotationConfigApplicationContext context(
      SpecUpService specUp, SimpleMeterRegistry meters) {
    var materials =
        new RefiningMaterialPriceService(mock(MarketQueryService.class), mock(MarketCache.class));
    var context = new AnnotationConfigApplicationContext();
    context.registerBean(
        StageOptimumRewarm.class,
        () -> new StageOptimumRewarm(specUp, materials, meters, 85, Duration.ofSeconds(4)));
    context.refresh();
    return context;
  }
}
