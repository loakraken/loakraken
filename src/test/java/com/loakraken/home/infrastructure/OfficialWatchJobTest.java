package com.loakraken.home.infrastructure;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.common.lostark.LeaderLease;
import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.home.application.HomeQueryService;
import com.loakraken.home.application.OfficialWatchPolicy;
import com.loakraken.home.application.OfficialWatchPort;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** 공식 소식 감시 안전 확인: 임대를 얻은 인스턴스만, 사용자 몫을 남기고 홈 소식을 한 번 읽고, 실패해도 임대를 놓는다. */
class OfficialWatchJobTest {
  private final HomeQueryService home = mock(HomeQueryService.class);
  private final LostArkRequestGate gate = mock(LostArkRequestGate.class);
  private final LeaderLease lease = mock(LeaderLease.class);
  private final OfficialWatchPort store = mock(OfficialWatchPort.class);
  private final OfficialWatchPolicy policy =
      new OfficialWatchPolicy(true, List.of("2부"), List.of(), List.of("상점"), 40, 48, 400, 7);
  private final OfficialWatchJob job =
      new OfficialWatchJob(home, gate, lease, store, policy, Clock.systemUTC());

  @Test
  void 임대를_못_얻으면_공식_호출을_하지_않는다() {
    when(lease.hold(eq(OfficialWatchJob.LEASE), any(Duration.class))).thenReturn(false);
    job.run();
    verify(gate, never()).withReserve(anyInt(), any());
    verify(store, never()).purge(any());
  }

  @Test
  @SuppressWarnings("unchecked")
  void 사용자_몫을_남기고_소식을_읽고_보관_기간을_지운다() {
    when(lease.hold(eq(OfficialWatchJob.LEASE), any(Duration.class))).thenReturn(true);
    when(gate.withReserve(anyInt(), any(Supplier.class)))
        .thenAnswer(invocation -> ((Supplier<Object>) invocation.getArgument(1)).get());
    job.run();
    verify(gate).withReserve(eq(40), any(Supplier.class));
    verify(home).news();
    verify(store).purge(any());
    verify(lease).release(OfficialWatchJob.LEASE);
  }

  @Test
  @SuppressWarnings("unchecked")
  void 공식_호출이_거절돼도_임대를_놓는다() {
    when(lease.hold(eq(OfficialWatchJob.LEASE), any(Duration.class))).thenReturn(true);
    when(gate.withReserve(anyInt(), any(Supplier.class))).thenThrow(new IllegalStateException());
    job.run();
    verify(lease).release(OfficialWatchJob.LEASE);
  }
}
