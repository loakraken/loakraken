package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.WarmupCharacterPort;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 스펙업 예열(PM 총괄 12-01 조건): 결과를 ok·timeout·error·skipped로 남기고, 실패해도 예외를 밖으로 던지지 않는다. 스위치가 꺼져 있으면 돌지
 * 않는다.
 */
class SpecUpWarmupTest {
  private final SpecUpGoalService goal = mock(SpecUpGoalService.class);
  private final SpecUpService specUp = mock(SpecUpService.class);
  private final WarmupCharacterPort port = mock(WarmupCharacterPort.class);
  private final CharacterResult sample = mock(CharacterResult.class);

  @Test
  void 다_돌면_ok이고_마감을_넘기면_timeout이다() {
    when(port.sample()).thenReturn(sample);
    when(goal.warmUp(any(), anyLong()))
        .thenReturn(new SpecUpGoalService.Warmed(3, 30, "STEP_LIMIT", false));
    assertThat(warmup(true, port).run()).isEqualTo("ok");
    when(goal.warmUp(any(), anyLong()))
        .thenReturn(new SpecUpGoalService.Warmed(1, 12, "TIME_LIMIT", true));
    assertThat(warmup(true, port).run()).isEqualTo("timeout");
  }

  @Test
  void 실패하면_error를_남기고_예외를_던지지_않는다() {
    when(port.sample()).thenThrow(new IllegalStateException("묶음 원문을 읽지 못함"));
    assertThat(warmup(true, port).run()).isEqualTo("error");
    verify(goal, never()).warmUp(any(), anyLong());
    org.mockito.Mockito.doReturn(sample).when(port).sample();
    when(goal.warmUp(any(), anyLong())).thenThrow(new IllegalArgumentException("계산 실패"));
    assertThat(warmup(true, port).run()).isEqualTo("error");
  }

  @Test
  void 묶음_캐릭터가_없으면_skipped다() {
    assertThat(warmup(true, null).run()).isEqualTo("skipped");
  }

  @Test
  void 스위치가_꺼져_있으면_준비_완료_때_돌지_않는다() throws Exception {
    when(specUp.enabled()).thenReturn(true);
    warmup(false, port).onReady();
    when(specUp.enabled()).thenReturn(false);
    warmup(true, port).onReady();
    Thread.sleep(200);
    verify(port, never()).sample();
    verify(goal, never()).warmUp(any(), anyLong());
  }

  @Test
  void 켜져_있으면_준비_완료_때_뒤에서_한_번_돈다() throws Exception {
    when(specUp.enabled()).thenReturn(true);
    when(port.sample()).thenReturn(sample);
    when(goal.warmUp(any(), anyLong()))
        .thenReturn(new SpecUpGoalService.Warmed(3, 30, "STEP_LIMIT", false));
    var called = new java.util.concurrent.CountDownLatch(1);
    when(goal.warmUp(any(), anyLong()))
        .thenAnswer(
            invocation -> {
              // 준비 완료를 부른 스레드가 아니라 낮은 우선순위 데몬 스레드에서 돈다.
              assertThat(Thread.currentThread().getName()).isEqualTo("spec-up-warmup");
              assertThat(Thread.currentThread().isDaemon()).isTrue();
              assertThat(Thread.currentThread().getPriority()).isEqualTo(Thread.MIN_PRIORITY);
              called.countDown();
              return new SpecUpGoalService.Warmed(3, 30, "STEP_LIMIT", false);
            });
    warmup(true, port).onReady();
    assertThat(called.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
  }

  @SuppressWarnings("unchecked")
  private SpecUpWarmup warmup(boolean enabled, WarmupCharacterPort port) {
    ObjectProvider<WarmupCharacterPort> provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(port);
    return new SpecUpWarmup(goal, specUp, provider, enabled, Duration.ofSeconds(15));
  }
}
