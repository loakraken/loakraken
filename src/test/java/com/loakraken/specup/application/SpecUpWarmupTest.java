package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.WarmupCharacterPort;
import java.time.Duration;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

/**
 * 스펙업 예열(PM 총괄 12-01 조건): 결과를 ok·timeout·error·skipped로 남기고, 실패해도 예외를 밖으로 던지지 않는다. 스위치가 꺼져 있으면 돌지
 * 않는다. 보석·재련 시세가 비어 있었으면 기다렸다가 한 번만 다시 돈다(#1234 P3).
 */
class SpecUpWarmupTest {
  private final SpecUpGoalService goal = mock(SpecUpGoalService.class);
  private final SpecUpService specUp = mock(SpecUpService.class);
  private final WarmupCharacterPort port = mock(WarmupCharacterPort.class);
  private final CharacterResult sample = mock(CharacterResult.class);

  private static SpecUpGoalService.Warmed priced(int runs, int steps, String stop, boolean late) {
    return new SpecUpGoalService.Warmed(runs, steps, stop, late, 30, true);
  }

  @Test
  void 다_돌면_ok이고_마감을_넘기면_timeout이다() {
    when(port.sample()).thenReturn(sample);
    when(goal.warmUp(any(), anyLong())).thenReturn(priced(3, 30, "STEP_LIMIT", false));
    assertThat(warmup(true, port).run()).isEqualTo("ok");
    when(goal.warmUp(any(), anyLong())).thenReturn(priced(1, 12, "TIME_LIMIT", true));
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
  void 시세가_비어_있었으면_기다렸다가_한_번만_다시_돈다() {
    when(port.sample()).thenReturn(sample);
    // 보석 시세 칸 0, 재련 시세 없음 → 첫 번째는 덜 데워짐. 다시 돌 때도 비어 있어도 더 돌지 않는다.
    when(goal.warmUp(any(), anyLong()))
        .thenReturn(new SpecUpGoalService.Warmed(3, 8, "NO_CANDIDATE", false, 0, false));
    var slept = new ArrayList<Duration>();
    var warmup = warmup(true, port);
    warmup.sleeper(
        duration -> {
          slept.add(duration);
          return true;
        });
    assertThat(warmup.warm()).isEqualTo(2);
    assertThat(slept).containsExactly(Duration.ofSeconds(90));
    verify(goal, times(2)).warmUp(any(), anyLong());
  }

  @Test
  void 보석이나_재련_한쪽만_비어도_다시_돈다() {
    when(port.sample()).thenReturn(sample);
    when(goal.warmUp(any(), anyLong()))
        .thenReturn(new SpecUpGoalService.Warmed(3, 20, "STEP_LIMIT", false, 30, false))
        .thenReturn(new SpecUpGoalService.Warmed(3, 20, "STEP_LIMIT", false, 0, true));
    var warmup = warmup(true, port);
    warmup.sleeper(duration -> true);
    assertThat(warmup.warm()).isEqualTo(2);
    var again = warmup(true, port);
    again.sleeper(duration -> true);
    assertThat(again.warm()).isEqualTo(2);
  }

  @Test
  void 시세가_있었거나_실패했거나_기다림이_끊기면_다시_돌지_않는다() {
    when(port.sample()).thenReturn(sample);
    when(goal.warmUp(any(), anyLong())).thenReturn(priced(3, 30, "STEP_LIMIT", false));
    var priced = warmup(true, port);
    priced.sleeper(
        duration -> {
          throw new AssertionError("시세가 있었으면 기다리지 않는다");
        });
    assertThat(priced.warm()).isEqualTo(1);

    when(goal.warmUp(any(), anyLong())).thenThrow(new IllegalArgumentException("계산 실패"));
    var failed = warmup(true, port);
    failed.sleeper(
        duration -> {
          throw new AssertionError("실패하면 기다리지 않는다");
        });
    assertThat(failed.warm()).isEqualTo(1);

    org.mockito.Mockito.reset(goal);
    when(goal.warmUp(any(), anyLong()))
        .thenReturn(new SpecUpGoalService.Warmed(3, 8, "NO_CANDIDATE", false, 0, false));
    var interrupted = warmup(true, port);
    interrupted.sleeper(duration -> false);
    assertThat(interrupted.warm()).isEqualTo(1);
    verify(goal, times(1)).warmUp(any(), anyLong());
  }

  @Test
  void 다시_돌기_지연이_0이면_다시_돌지_않는다() {
    when(port.sample()).thenReturn(sample);
    when(goal.warmUp(any(), anyLong()))
        .thenReturn(new SpecUpGoalService.Warmed(3, 8, "NO_CANDIDATE", false, 0, false));
    var warmup = warmup(true, port, Duration.ZERO);
    warmup.sleeper(
        duration -> {
          throw new AssertionError("0이면 기다리지 않는다");
        });
    assertThat(warmup.warm()).isEqualTo(1);
    verify(goal, times(1)).warmUp(any(), anyLong());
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
    var called = new java.util.concurrent.CountDownLatch(1);
    when(goal.warmUp(any(), anyLong()))
        .thenAnswer(
            invocation -> {
              // 준비 완료를 부른 스레드가 아니라 낮은 우선순위 데몬 스레드에서 돈다.
              assertThat(Thread.currentThread().getName()).isEqualTo("spec-up-warmup");
              assertThat(Thread.currentThread().isDaemon()).isTrue();
              assertThat(Thread.currentThread().getPriority()).isEqualTo(Thread.MIN_PRIORITY);
              called.countDown();
              return priced(3, 30, "STEP_LIMIT", false);
            });
    warmup(true, port).onReady();
    assertThat(called.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
  }

  private SpecUpWarmup warmup(boolean enabled, WarmupCharacterPort port) {
    return warmup(enabled, port, Duration.ofSeconds(90));
  }

  @SuppressWarnings("unchecked")
  private SpecUpWarmup warmup(boolean enabled, WarmupCharacterPort port, Duration retryDelay) {
    ObjectProvider<WarmupCharacterPort> provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(port);
    return new SpecUpWarmup(goal, specUp, provider, enabled, Duration.ofSeconds(15), retryDelay);
  }
}
