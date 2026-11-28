package com.loakraken.alerts;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.alerts.application.AlertService;
import com.loakraken.alerts.application.AlertStore;
import com.loakraken.alerts.domain.AlertComparator;
import com.loakraken.alerts.infrastructure.PushTransport;
import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.MarketPricesObserved;
import com.loakraken.market.domain.MarketPrice;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 시세 알림 발송의 동시성(코드 리뷰 #1056 P3 — 알림 스위치를 켜기 전에 있어야 하는 시험). 가져가기(claimPending)는 동시에 불러도 대기 조건 하나를 한
 * 번만 내주고, 되돌리기(requeue)는 그 사이 새로 생긴 대기를 덮지 않으며, 구독 확인 알림과 발송이 동시에 돌아도 분당 상한(확인 알림은 그 절반)을 넘지 않는다. 한
 * 인스턴스(JVM) 안의 시험이다 — 여러 인스턴스의 상한은 스케일 아웃 전 항목(#1056 P3 1)으로 따로 둔다. 실제 푸시 서비스는 부르지 않는다.
 */
@Import({com.loakraken.TestcontainersConfiguration.class, AlertRaceIntegrationTest.Fakes.class})
@SpringBootTest(
    properties = {
      "alerts.push.enabled=true",
      "alerts.push.vapid-subject=mailto:ops@example.com",
      "alerts.push.max-subscriptions=100",
      "alerts.push.sends-per-minute=10",
      "alerts.push.dispatch-interval=1h",
      "alerts.push.cleanup-interval=1h"
    })
class AlertRaceIntegrationTest {
  private static final Base64.Encoder URL = Base64.getUrlEncoder().withoutPadding();
  private static final String VAPID_PUBLIC;
  private static final String VAPID_PRIVATE;
  private static final String UA_PUBLIC;
  private static final String UA_AUTH = URL.encodeToString(new byte[16]);
  private static final long ITEM = 66102006L;
  private static final String CONFIRM_PREFIX = "https://fcm.googleapis.com/fcm/send/race-confirm-";

  static {
    try {
      var generator = KeyPairGenerator.getInstance("EC");
      generator.initialize(new ECGenParameterSpec("secp256r1"));
      var vapid = generator.generateKeyPair();
      VAPID_PUBLIC = URL.encodeToString(point((ECPublicKey) vapid.getPublic()));
      VAPID_PRIVATE = URL.encodeToString(scalar((ECPrivateKey) vapid.getPrivate()));
      UA_PUBLIC = URL.encodeToString(point((ECPublicKey) generator.generateKeyPair().getPublic()));
    } catch (Exception exception) {
      throw new IllegalStateException(exception);
    }
  }

  @DynamicPropertySource
  static void keys(DynamicPropertyRegistry registry) {
    registry.add("alerts.push.vapid-public-key", () -> VAPID_PUBLIC);
    registry.add("alerts.push.vapid-private-key", () -> VAPID_PRIVATE);
  }

  /** 시험마다 다른 분에서 시작한다(분당 발송 창은 서비스 하나가 시험 사이에도 이어서 센다). */
  private static final java.util.concurrent.atomic.AtomicLong RUNS =
      new java.util.concurrent.atomic.AtomicLong();

  @Autowired JdbcClient jdbc;
  @Autowired AlertService alerts;
  @Autowired AlertStore store;
  @Autowired ApplicationEventPublisher events;
  @Autowired CountingTransport transport;
  @Autowired MutableClock clock;

  @TestConfiguration(proxyBeanMethods = false)
  static class Fakes {
    @Bean
    @Primary
    CountingTransport countingTransport() {
      return new CountingTransport();
    }

    @Bean
    @Primary
    MutableClock raceClock() {
      return new MutableClock();
    }
  }

  /** 여러 스레드에서 불려도 안전한 가짜 전송(받은 주소만 남김). */
  static final class CountingTransport implements PushTransport {
    final List<URI> endpoints = new CopyOnWriteArrayList<>();

    @Override
    public int post(URI endpoint, Map<String, String> headers, byte[] body) throws IOException {
      endpoints.add(endpoint);
      return 201;
    }
  }

  static final class MutableClock extends Clock {
    volatile Instant now = Instant.parse("2026-11-29T00:00:10Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @BeforeEach
  void 정리() {
    jdbc.sql("DELETE FROM push_subscription").update();
    jdbc.sql("DELETE FROM alert_item_price").update();
    transport.endpoints.clear();
    clock.now =
        Instant.parse("2026-11-29T00:00:10Z").plus(Duration.ofDays(1000 * RUNS.incrementAndGet()));
  }

  @Test
  void 동시에_가져가도_대기_조건은_한_번씩만_나간다() throws Exception {
    var ids = pendingConditions(2, 10);
    var claimed = new CopyOnWriteArrayList<UUID>();
    var tasks = new ArrayList<Callable<Void>>();
    for (int i = 0; i < 8; i++)
      tasks.add(
          () -> {
            for (var pending : store.claimPending(5, clock.instant()))
              claimed.add(pending.conditionId());
            return null;
          });
    runTogether(tasks);
    // 8개 × 5 = 40칸이라 20개가 모두 나가고, 같은 조건이 두 번 나가지 않는다(SKIP LOCKED + 같은 트랜잭션에서 대기 지움).
    assertThat(new HashSet<>(claimed)).hasSize(claimed.size());
    assertThat(new HashSet<>(claimed)).isEqualTo(new HashSet<>(ids));
    assertThat(pendingCount()).isZero();
  }

  @Test
  void 되돌리기는_그_사이_새로_생긴_대기를_덮지_않는다() throws Exception {
    pendingConditions(1, 1);
    var claimed = store.claimPending(1, clock.instant());
    assertThat(claimed).hasSize(1);
    var id = claimed.getFirst().conditionId();
    // 가져간 뒤 보내기 전에 새 전환(다른 가격)이 대기를 다시 채웠다.
    jdbc.sql("UPDATE price_alert SET pending_price = 900 WHERE alert_id = :id")
        .param("id", id)
        .update();
    store.requeue(id, new BigDecimal("1100"));
    assertThat(pendingPrice(id)).isEqualByComparingTo("900");
    // 대기가 비어 있을 때만 되돌린다.
    assertThat(store.claimPending(1, clock.instant())).hasSize(1);
    store.requeue(id, new BigDecimal("1100"));
    assertThat(pendingPrice(id)).isEqualByComparingTo("1100");
  }

  @Test
  void 확인_알림과_발송이_동시에_돌아도_분당_상한을_넘지_않는다() throws Exception {
    pendingConditions(2, 10);
    // 새 분: 앞 구독의 확인 알림 2건은 지난 분의 몫이다.
    clock.now = clock.now.plus(Duration.ofMinutes(1));
    transport.endpoints.clear();
    var tasks = new ArrayList<Callable<Void>>();
    tasks.add(
        () -> {
          alerts.dispatch();
          return null;
        });
    for (int i = 0; i < 8; i++) {
      int n = i;
      tasks.add(
          () -> {
            try {
              alerts.subscribe(CONFIRM_PREFIX + n, UA_PUBLIC, UA_AUTH);
            } catch (BusinessException busy) {
              // 몫이 찼으면 503(ALERT_PUSH_UNAVAILABLE) — 상한이 지켜진 것.
            }
            return null;
          });
    }
    runTogether(tasks);
    long confirms =
        transport.endpoints.stream()
            .filter(uri -> uri.toString().startsWith(CONFIRM_PREFIX))
            .count();
    long priceSends = transport.endpoints.size() - confirms;
    // 한 분 안: 전체 10건 이하, 확인 알림은 그 절반(5건) 이하.
    // 요구(가격 20 + 확인 8)가 상한보다 커서 한 분은 정확히 상한만큼 찬다 — 동시 경쟁이 실제로 상한까지 갔음을 보인다(헛통과 아님).
    assertThat(transport.endpoints).hasSize(10);
    assertThat(confirms).isLessThanOrEqualTo(5);
    // 보내지 못한 가격 알림은 대기로 남는다(잃지 않음).
    assertThat(pendingCount()).isEqualTo(20 - priceSends);
  }

  /** subscriptions개 구독에 구독마다 perSubscription개 조건을 걸고 거짓 → 참으로 바꿔 모두 발송 대기로 만든다. */
  private List<UUID> pendingConditions(int subscriptions, int perSubscription) {
    observe("1300");
    var ids = new ArrayList<UUID>();
    for (int s = 0; s < subscriptions; s++) {
      var sub =
          alerts.subscribe(
              "https://updates.push.services.mozilla.com/wpush/v2/race-" + s, UA_PUBLIC, UA_AUTH);
      for (int c = 0; c < perSubscription; c++)
        ids.add(
            alerts
                .addCondition(
                    sub.subscriptionId(),
                    sub.manageToken(),
                    ITEM,
                    AlertComparator.AT_OR_BELOW,
                    BigDecimal.valueOf(1200 + c))
                .condition()
                .conditionId());
    }
    observe("1100");
    assertThat(pendingCount()).isEqualTo(subscriptions * perSubscription);
    transport.endpoints.clear();
    return ids;
  }

  private void observe(String price) {
    events.publishEvent(
        new MarketPricesObserved(
            clock.instant(),
            Duration.ofSeconds(30),
            List.of(
                new MarketPrice(
                    ITEM, "운명의 파괴석", "일반", null, 1, null, null, null, new BigDecimal(price)))));
  }

  private long pendingCount() {
    return jdbc.sql("SELECT COUNT(*) FROM price_alert WHERE pending_price IS NOT NULL")
        .query(Long.class)
        .single();
  }

  private BigDecimal pendingPrice(UUID id) {
    return jdbc.sql("SELECT pending_price FROM price_alert WHERE alert_id = :id")
        .param("id", id)
        .query(BigDecimal.class)
        .single();
  }

  /** 모두 준비된 뒤 한꺼번에 시작한다. 하나라도 예외면 실패. */
  private static void runTogether(List<Callable<Void>> tasks) throws Exception {
    var pool = Executors.newFixedThreadPool(tasks.size());
    try {
      var ready = new CountDownLatch(tasks.size());
      var go = new CountDownLatch(1);
      var futures = new ArrayList<java.util.concurrent.Future<Void>>();
      for (var task : tasks)
        futures.add(
            pool.submit(
                () -> {
                  ready.countDown();
                  go.await(10, TimeUnit.SECONDS);
                  return task.call();
                }));
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      go.countDown();
      for (var future : futures) future.get(30, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
  }

  private static byte[] point(ECPublicKey key) {
    var result = new byte[65];
    result[0] = 0x04;
    copy32(key.getW().getAffineX().toByteArray(), result, 1);
    copy32(key.getW().getAffineY().toByteArray(), result, 33);
    return result;
  }

  private static byte[] scalar(ECPrivateKey key) {
    var result = new byte[32];
    copy32(key.getS().toByteArray(), result, 0);
    return result;
  }

  private static void copy32(byte[] raw, byte[] target, int offset) {
    int from = Math.max(0, raw.length - 32);
    int length = raw.length - from;
    System.arraycopy(raw, from, target, offset + 32 - length, length);
  }
}
