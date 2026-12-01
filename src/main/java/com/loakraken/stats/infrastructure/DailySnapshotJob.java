package com.loakraken.stats.infrastructure;

import com.loakraken.stats.application.DailySnapshotService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 랭킹·통계 일별 스냅숏(일일 배치 ②). 매일 03:10(KST)에 오늘 것이 없으면 만들고, 실패하면 확인 주기(10분)마다 05:00 전까지 하루 {@value
 * #MAX_ATTEMPTS_PER_DAY}번까지 다시 한다. 여러 인스턴스 중 임대를 잡은 하나만 한다. 공식 API를 부르지 않는다. 기본 꺼짐
 * (stats.daily-snapshot.enabled, 운영은 api에만 켬).
 *
 * <p>확인 주기마다 처리정지 목록을 반영한다(목록 캐릭터의 순위 줄 지우기, 창과 상관없이).
 */
@Component
@ConditionalOnProperty(prefix = "stats.daily-snapshot", name = "enabled", havingValue = "true")
class DailySnapshotJob {
  private static final Logger log = LoggerFactory.getLogger(DailySnapshotJob.class);
  static final String LEASE = "stats:lease:daily-snapshot";

  /** 하루에 만들기를 시도하는 최대 횟수(정해진 시각 한 번 + 다시 하기). 넘으면 그날은 비워 둔다. */
  static final int MAX_ATTEMPTS_PER_DAY = 6;

  private final String holder = UUID.randomUUID().toString();
  private final DailySnapshotService snapshots;
  private final StringRedisTemplate redis;
  private final Clock clock;
  private final Timer timer;
  private final MeterRegistry registry;
  private final AtomicLong lastSuccess = new AtomicLong();
  private LocalDate attemptsOn;
  private int attempts;

  DailySnapshotJob(
      DailySnapshotService snapshots,
      StringRedisTemplate redis,
      Clock clock,
      MeterRegistry registry) {
    this.snapshots = snapshots;
    this.redis = redis;
    this.clock = clock;
    this.registry = registry;
    this.timer =
        Timer.builder("loakraken.stats.daily_snapshot")
            .description("랭킹·통계 일별 스냅숏 한 번 만드는 데 걸린 시간")
            .publishPercentiles(0.5, 0.95)
            .register(registry);
    Gauge.builder("loakraken.background.last_success", lastSuccess, AtomicLong::doubleValue)
        .tag("job", "daily_snapshot")
        .baseUnit("seconds")
        .description("마지막으로 성공한 시각(epoch 초). 0이면 아직 없음")
        .register(registry);
  }

  @Scheduled(cron = "${stats.daily-snapshot.cron:0 10 3 * * *}", zone = "Asia/Seoul")
  void tick() {
    run("schedule");
  }

  /** 처리정지 목록 반영(늘), 그다음 오늘이 없고 창 안이면 다시 만든다. */
  @Scheduled(
      initialDelayString = "${stats.daily-snapshot.check:10m}",
      fixedDelayString = "${stats.daily-snapshot.check:10m}")
  synchronized void check() {
    // 임대를 잡은 인스턴스만 반영한다(여러 인스턴스가 만들기와 겹쳐 직렬화 오류로 시도를 쓰지 않게, 코드 리뷰 #1281 P3-1). 임대를 못 잡으면 잡은 쪽이
    // 반영한다.
    if (!hold(Duration.ofMinutes(10))) return;
    try {
      var purged = snapshots.applyExclusion();
      if (purged.any()) {
        // 캐릭터 이름·목록 값은 남기지 않는다(지운 수만).
        log.info(
            "event=daily_snapshot_exclusion rank_rows={} share_days={}",
            purged.rankRows(),
            purged.shareDays());
        registry.counter("loakraken.stats.daily_snapshot_exclusion").increment();
      }
    } catch (DataAccessException exception) {
      log.warn(
          "event=daily_snapshot_exclusion_failed 처리정지 목록을 반영하지 못했습니다. 다음 주기에 다시 합니다. exceptionType={}",
          exception.getClass().getSimpleName());
      registry
          .counter("loakraken.stats.daily_snapshot_run", "outcome", "exclusion_failed")
          .increment();
    }
    run("retry");
  }

  /** 만들었으면 true. trigger = 이 실행을 연 곳(schedule·retry). */
  synchronized boolean run(String trigger) {
    if (!snapshots.inWindow()) return false;
    var today = snapshots.today();
    if (!today.equals(attemptsOn)) {
      attemptsOn = today;
      attempts = 0;
    }
    try {
      if (snapshots.builtToday()) return false;
    } catch (DataAccessException exception) {
      log.warn(
          "event=daily_snapshot_check_failed exceptionType={}",
          exception.getClass().getSimpleName());
      return false;
    }
    if (attempts >= MAX_ATTEMPTS_PER_DAY) return false;
    if (!hold(Duration.ofMinutes(10))) return false;
    attempts++;
    long started = System.nanoTime();
    try {
      var built = snapshots.build();
      if (built == null) return false;
      lastSuccess.set(clock.instant().getEpochSecond());
      registry.counter("loakraken.stats.daily_snapshot_run", "outcome", "built").increment();
      log.info(
          "event=daily_snapshot_built trigger={} attempt={} rank_rows={} share_rows={}",
          trigger,
          attempts,
          built.rankRows(),
          built.shareRows());
      return true;
    } catch (DataAccessException exception) {
      registry.counter("loakraken.stats.daily_snapshot_run", "outcome", "failed").increment();
      log.warn(
          "event=daily_snapshot_failed trigger={} attempt={} maxAttempts={} exceptionType={} 오늘 스냅숏을 만들지 못했습니다. 05:00 전까지 확인 주기마다 다시 합니다.",
          trigger,
          attempts,
          MAX_ATTEMPTS_PER_DAY,
          exception.getClass().getSimpleName());
      return false;
    } finally {
      timer.record(Duration.ofNanos(System.nanoTime() - started));
    }
  }

  /** 임대를 잡거나(없으면) 이미 내 것이면 연장한다. Valkey 장애면 이번 주기를 건너뛴다. */
  private boolean hold(Duration ttl) {
    try {
      var ops = redis.opsForValue();
      if (Boolean.TRUE.equals(ops.setIfAbsent(LEASE, holder, ttl))) return true;
      if (!holder.equals(ops.get(LEASE))) return false;
      redis.expire(LEASE, ttl);
      return true;
    } catch (DataAccessException exception) {
      log.warn(
          "event=daily_snapshot_lease_failed exceptionType={}",
          exception.getClass().getSimpleName());
      return false;
    }
  }
}
