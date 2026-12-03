package com.loakraken.stats.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.stats.application.DailySnapshotPort;
import com.loakraken.stats.application.DailySnapshotService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** 일별 스냅숏 작업: 창 밖·오늘 있음·임대 없음이면 만들지 않고, 실패하면 하루 최대 횟수까지만 다시 한다. 확인 주기마다 처리정지 목록을 반영한다. */
class DailySnapshotJobTest {
  private final DailySnapshotService service = mock(DailySnapshotService.class);
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> ops = mock(ValueOperations.class);

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private DailySnapshotJob job;

  @BeforeEach
  void setUp() {
    when(redis.opsForValue()).thenReturn(ops);
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);
    when(service.today()).thenReturn(LocalDate.of(2026, 12, 3));
    when(service.inWindow()).thenReturn(true);
    when(service.applyExclusion()).thenReturn(new DailySnapshotPort.Purged(0, 0));
    job = new DailySnapshotJob(service, redis, Clock.systemUTC(), registry);
  }

  @Test
  void 창_밖이면_만들지_않는다() {
    when(service.inWindow()).thenReturn(false);
    assertThat(job.run("schedule")).isFalse();
    verify(service, never()).build();
  }

  @Test
  void 오늘_있으면_만들지_않는다() {
    when(service.builtToday()).thenReturn(true);
    assertThat(job.run("schedule")).isFalse();
    verify(service, never()).build();
  }

  @Test
  void 다른_인스턴스가_임대를_잡았으면_만들지_않는다() {
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
    when(ops.get(DailySnapshotJob.LEASE)).thenReturn("other");
    assertThat(job.run("schedule")).isFalse();
    verify(service, never()).build();
  }

  /** 처리정지 반영은 임대를 잡은 인스턴스만 한다(코드 리뷰 #1281 P3-1: 다른 인스턴스의 만들기와 겹치지 않게). */
  @Test
  void 임대를_못_잡으면_처리정지_반영도_하지_않는다() {
    when(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(false);
    when(ops.get(DailySnapshotJob.LEASE)).thenReturn("other");
    job.check();
    verify(service, never()).applyExclusion();
    verify(service, never()).build();
  }

  @Test
  void 만들면_성공_지표를_남긴다() {
    when(service.build())
        .thenReturn(new DailySnapshotPort.Built(10, 3, new DailySnapshotPort.Purged(0, 0)));
    assertThat(job.run("schedule")).isTrue();
    assertThat(registry.counter("loakraken.stats.daily_snapshot_run", "outcome", "built").count())
        .isEqualTo(1);
  }

  @Test
  void 실패하면_하루_최대_횟수까지만_다시_하고_확인마다_처리정지_목록을_반영한다() {
    when(service.build()).thenThrow(new DataAccessResourceFailureException("db"));
    job.run("schedule");
    for (int i = 0; i < 10; i++) job.check();
    verify(service, times(DailySnapshotJob.MAX_ATTEMPTS_PER_DAY)).build();
    verify(service, times(10)).applyExclusion();
    assertThat(registry.counter("loakraken.stats.daily_snapshot_run", "outcome", "failed").count())
        .isEqualTo(DailySnapshotJob.MAX_ATTEMPTS_PER_DAY);
  }

  @Test
  void 날이_바뀌면_횟수를_다시_센다() {
    when(service.build()).thenThrow(new DataAccessResourceFailureException("db"));
    for (int i = 0; i < 8; i++) job.run("retry");
    when(service.today()).thenReturn(LocalDate.of(2026, 12, 4));
    job.run("schedule");
    verify(service, times(DailySnapshotJob.MAX_ATTEMPTS_PER_DAY + 1)).build();
  }
}
