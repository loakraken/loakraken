package com.loakraken.home.infrastructure;

import com.loakraken.common.lostark.LeaderLease;
import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.home.application.HomeQueryService;
import com.loakraken.home.application.OfficialWatchPolicy;
import com.loakraken.home.application.OfficialWatchPort;
import java.time.Clock;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 공식 소식 감시 안전 확인(일일 배치 ③). 켰을 때만 30분마다(기동 2분 뒤부터), 리더 임대를 얻은 한 인스턴스가 홈 소식을 한 번 읽는다. 소식 캐시(10분)가 살아
 * 있으면 공식 호출이 없고(그때 받은 목록은 이미 감시가 봄), 지났으면 공지·이벤트 2회를 사용자 몫(reserve)을 남기고 부른다. 받은 목록은 소식 관찰자가 감시에
 * 넘긴다. 보관 기간이 지난 줄도 지운다.
 */
@Component
@ConditionalOnProperty(prefix = "official-watch", name = "enabled", havingValue = "true")
class OfficialWatchJob {
  private static final Logger log = LoggerFactory.getLogger(OfficialWatchJob.class);
  static final String LEASE = "official-watch";
  private final HomeQueryService home;
  private final LostArkRequestGate gate;
  private final LeaderLease lease;
  private final OfficialWatchPort store;
  private final OfficialWatchPolicy policy;
  private final Clock clock;

  OfficialWatchJob(
      HomeQueryService home,
      LostArkRequestGate gate,
      LeaderLease lease,
      OfficialWatchPort store,
      OfficialWatchPolicy policy,
      Clock clock) {
    this.home = home;
    this.gate = gate;
    this.lease = lease;
    this.store = store;
    this.policy = policy;
    this.clock = clock;
  }

  @Scheduled(
      initialDelayString = "${official-watch.startup-delay:2m}",
      fixedDelayString = "${official-watch.interval:30m}")
  void run() {
    if (!lease.hold(LEASE, Duration.ofMinutes(10))) return;
    MDC.put("entryPoint", "official-watch");
    try {
      // 캐시가 지났을 때만 공식 호출(공지·이벤트 2회). 거절(예산·429)이면 다음 주기에 다시.
      gate.withReserve(policy.reserve(), home::news);
      int purged = store.purge(clock.instant().minus(Duration.ofDays(policy.keepDays())));
      if (purged > 0) log.info("event=official_watch_purged rows={}", purged);
    } catch (DataAccessException exception) {
      log.warn(
          "event=official_watch_poll_failed reason=storage exceptionType={}",
          exception.getClass().getSimpleName());
    } catch (RuntimeException exception) {
      log.warn(
          "event=official_watch_poll_failed reason=official exceptionType={}",
          exception.getClass().getSimpleName());
    } finally {
      MDC.remove("entryPoint");
      lease.release(LEASE);
    }
  }
}
