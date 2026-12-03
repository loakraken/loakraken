package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.character.domain.CharacterDetails;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.ArkGridGemPriceService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * 젬 순위 계산 자리(보안 v0.3.18 리드: 젬 순위 자리에 주소별 몫이 없어 한 주소가 자리를 모두 쥘 수 있음). 주소당 하나 + 인스턴스 자리(기본 2), 거절은
 * 기다리지 않고 429 GEM_RANKING_BUSY, 자리는 어떤 길로 끝나도 돌려준다, 검색봇 표시는 같은 주소, 캐시 적중은 자리를 쓰지 않는다.
 */
class GemRankingSeatTest {
  private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
  private final ThreadLocal<String> current = new ThreadLocal<>();
  private final CombatPowerSimulationService simulator = mock(CombatPowerSimulationService.class);
  private final GemRankingService service =
      new GemRankingService(simulator, mock(ArkGridGemPriceService.class), 2, meters, current::get);

  @AfterEach
  void 정리() {
    current.remove();
  }

  @Test
  void 한_주소가_자리를_쥔_동안_그_주소의_다른_계산은_429이고_다른_주소는_계산한다() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var snapshot = snapshot();
    when(simulator.snapshot(any())).thenReturn(snapshot);
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), any()))
        .thenAnswer(
            invocation -> {
              if ("holder".equals(Thread.currentThread().getName())) {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("놓아주기 시간 초과");
              }
              return null;
            });
    var error = new AtomicReference<Throwable>();
    var holder =
        new Thread(
            () -> {
              current.set("a1b2c3d4");
              try {
                service.rank(query("1000"));
              } catch (Throwable thrown) {
                error.set(thrown);
              }
            },
            "holder");
    holder.start();
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      // 같은 주소의 두 번째 계산(다른 페온 가격 = 캐시 밖): 인스턴스 자리 하나가 남아도 429.
      current.set("a1b2c3d4");
      assertThatThrownBy(() -> service.rank(query("2000")))
          .isInstanceOf(BusinessException.class)
          .satisfies(
              e ->
                  assertThat(((BusinessException) e).errorCode())
                      .isEqualTo(SpecUpErrorCode.GEM_RANKING_BUSY));
      assertThat(meters.counter("loakraken.gem_ranking.busy", "outcome", "client_busy").count())
          .isEqualTo(1);
      // 다른 주소는 남은 인스턴스 자리로 계산한다.
      current.set("e5f6a7b8");
      assertThat(service.rank(query("3000")).status()).isEqualTo("OK");
    } finally {
      release.countDown();
      holder.join(10_000);
    }
    assertThat(error.get()).isNull();
    // 끝나면 같은 주소도 다시 계산한다.
    current.set("a1b2c3d4");
    assertThat(service.rank(query("4000")).status()).isEqualTo("OK");
  }

  @Test
  void 계산이_예외로_끝나도_주소_자리와_인스턴스_자리를_돌려준다() {
    var snap = snapshot();
    when(simulator.snapshot(any())).thenReturn(snap);
    var failure = new IllegalStateException("계산 실패");
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), any()))
        .thenThrow(failure, failure, failure)
        .thenReturn(null);
    current.set("a1b2c3d4");
    // 인스턴스 자리(2)보다 많이 실패해도 매번 같은 실패다(자리가 새면 두 번째부터 429).
    for (int i = 0; i < 3; i++)
      assertThatThrownBy(() -> service.rank(query("1000")))
          .isInstanceOf(IllegalStateException.class);
    assertThat(meters.find("loakraken.gem_ranking.busy").counters()).isEmpty();
    // 그 주소의 다음 계산도 자리를 받아 끝난다.
    assertThat(service.rank(query("2000")).status()).isEqualTo("OK");
  }

  @Test
  void 검색봇_표시와_같은_주소는_자리_하나다() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var snap = snapshot();
    when(simulator.snapshot(any())).thenReturn(snap);
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), any()))
        .thenAnswer(
            invocation -> {
              if ("holder".equals(Thread.currentThread().getName())) {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("놓아주기 시간 초과");
              }
              return null;
            });
    var holder =
        new Thread(
            () -> {
              current.set("a1b2c3d4");
              service.rank(query("1000"));
            },
            "holder");
    holder.start();
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      current.set("bot:a1b2c3d4");
      assertThatThrownBy(() -> service.rank(query("2000"))).isInstanceOf(BusinessException.class);
      assertThat(meters.counter("loakraken.gem_ranking.busy", "outcome", "client_busy").count())
          .isEqualTo(1);
    } finally {
      release.countDown();
      holder.join(10_000);
    }
  }

  @Test
  void 캐시_적중은_자리를_쓰지_않는다() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var snap = snapshot();
    when(simulator.snapshot(any())).thenReturn(snap);
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), any()))
        .thenAnswer(
            invocation -> {
              if ("holder".equals(Thread.currentThread().getName())) {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("놓아주기 시간 초과");
              }
              return null;
            });
    // 먼저 계산해 캐시에 둔다.
    current.set("a1b2c3d4");
    service.rank(query("1000"));
    var holder =
        new Thread(
            () -> {
              current.set("a1b2c3d4");
              service.rank(query("5000"));
            },
            "holder");
    holder.start();
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      // 같은 주소가 자리를 쥔 동안에도 캐시에 있는 요청은 바로 준다.
      assertThat(service.rank(query("1000")).status()).isEqualTo("OK");
      assertThat(meters.find("loakraken.gem_ranking.busy").counters()).isEmpty();
    } finally {
      release.countDown();
      holder.join(10_000);
    }
  }

  /**
   * 인스턴스 자리가 차서(busy) 거절되면 잡았던 주소 자리를 바로 돌려준다: 자리 하나짜리 서비스에서 A가 계산 중일 때 B는 두 번 모두 busy(주소 자리가 새면 두
   * 번째가 client_busy), A가 끝나면 B가 계산한다. 거절 예외는 Retry-After 2초를 싣는다(코드 리뷰 #1195 선택 시험).
   */
  @Test
  void 인스턴스_자리가_차서_거절되면_주소_자리를_돌려준다() throws Exception {
    var single =
        new GemRankingService(
            simulator, mock(ArkGridGemPriceService.class), 1, meters, current::get);
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var snap = snapshot();
    when(simulator.snapshot(any())).thenReturn(snap);
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), any()))
        .thenAnswer(
            invocation -> {
              if ("holder".equals(Thread.currentThread().getName())) {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("놓아주기 시간 초과");
              }
              return null;
            });
    var holder =
        new Thread(
            () -> {
              current.set("a1b2c3d4");
              single.rank(query("1000"));
            },
            "holder");
    holder.start();
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      current.set("e5f6a7b8");
      for (int i = 0; i < 2; i++)
        assertThatThrownBy(() -> single.rank(query("2000")))
            .isInstanceOf(BusinessException.class)
            .satisfies(
                e -> {
                  var busy = (BusinessException) e;
                  assertThat(busy.errorCode()).isEqualTo(SpecUpErrorCode.GEM_RANKING_BUSY);
                  assertThat(busy.retryAfter()).contains(java.time.Duration.ofSeconds(2));
                });
      assertThat(meters.counter("loakraken.gem_ranking.busy", "outcome", "busy").count())
          .isEqualTo(2);
      assertThat(meters.counter("loakraken.gem_ranking.busy", "outcome", "client_busy").count())
          .isZero();
    } finally {
      release.countDown();
      holder.join(10_000);
    }
    assertThat(single.rank(query("2000")).status()).isEqualTo("OK");
  }

  /** 클라이언트 키가 없는 요청(내부 호출)은 주소 자리를 세지 않고 인스턴스 자리만 쓴다(스펙업 자리와 같다, 보안 닫는 조건). */
  @Test
  void 클라이언트_키가_없으면_인스턴스_자리만_센다() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var snap = snapshot();
    when(simulator.snapshot(any())).thenReturn(snap);
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), any()))
        .thenAnswer(
            invocation -> {
              if ("holder".equals(Thread.currentThread().getName())) {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("놓아주기 시간 초과");
              }
              return null;
            });
    // 키 없는 계산이 자리 하나를 쥔 동안에도 키 없는 다른 계산은 남은 인스턴스 자리로 끝난다(주소 자리로 막지 않음).
    var holder = new Thread(() -> service.rank(query("1000")), "holder");
    holder.start();
    try {
      assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
      current.remove();
      assertThat(service.rank(query("2000")).status()).isEqualTo("OK");
      assertThat(meters.find("loakraken.gem_ranking.busy").counters()).isEmpty();
    } finally {
      release.countDown();
      holder.join(10_000);
    }
  }

  private static GemRankingService.Query query(String pheonGold) {
    return new GemRankingService.Query(
        "자리시험",
        GemRankingService.Grade.HERO,
        Set.of(GemRankingService.Policy.ALL),
        Set.of(false),
        null,
        new BigDecimal(pheonGold),
        10);
  }

  private static CharacterResult snapshot() {
    var result = mock(CharacterResult.class);
    var details = mock(CharacterDetails.class);
    var profile = mock(CharacterProfile.class);
    when(result.details()).thenReturn(details);
    when(details.profile()).thenReturn(profile);
    when(profile.className()).thenReturn("블레이드");
    when(profile.characterName()).thenReturn("자리시험");
    var slot =
        new CharacterLoadout.GridSlot(
            0,
            null,
            "질서의 해 코어 : 시험",
            10,
            "유물",
            List.of(new CharacterLoadout.GridGem(0, null, true, "영웅")));
    when(details.loadout())
        .thenReturn(
            new CharacterLoadout(
                List.of(),
                null,
                null,
                null,
                null,
                new CharacterLoadout.ArkGrid(List.of(slot), List.of()),
                List.of()));
    return result;
  }
}
