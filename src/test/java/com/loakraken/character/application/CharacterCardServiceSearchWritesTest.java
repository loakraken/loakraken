package com.loakraken.character.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 검색 쓰기 한 작업(character.search-writes-async=on): 처리정지 확인 → 관측 이력 → 카드 순서, 대기열 한도, 버린 수, 지연 타이머. */
class CharacterCardServiceSearchWritesTest {
  private static final Instant FIRST = Instant.parse("2026-12-09T00:00:00Z");
  private static final Instant SECOND = Instant.parse("2026-12-09T00:00:01Z");
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final CharacterCardPort port = mock(CharacterCardPort.class);
  private final CharacterHistoryPolicy policy = mock(CharacterHistoryPolicy.class);
  private final CharacterCardService service =
      new CharacterCardService(
          port,
          mock(EquipmentSummaryPort.class),
          policy,
          new CharacterMetrics(registry),
          mock(CombatPowerSimulationService.class),
          mock(ArkGridEfficiencyService.class),
          mock(BraceletRealService.class),
          mock(ArkGridRealService.class));
  private final CharacterProfile profile =
      new CharacterProfile(
          "모험가", "루페온", "바드", 70, new BigDecimal("1700"), null, 300, null, null, null, List.of());
  private final com.loakraken.character.domain.CharacterDetails details =
      com.loakraken.CharacterTestFixture.details(
          profile, new CharacterLoadout(List.of(), null, null, null, null, null), List.of());
  private final CountDownLatch release = new CountDownLatch(1);

  @BeforeEach
  void enable() {
    when(policy.enabled()).thenReturn(true);
  }

  @AfterEach
  void stop() throws InterruptedException {
    release.countDown();
    service.shutdown();
  }

  @Test
  void 한_작업_안에서_처리정지_확인_관측_이력_카드_순서로_쓰고_같은_캐릭터는_들어온_순서대로_쓴다() throws Exception {
    var events = new CopyOnWriteArrayList<String>();
    doAnswer(
            invocation -> {
              events.add(
                  "cards:"
                      + ((CharacterCardPort.Observation) invocation.getArgument(0)).observedAt());
              return null;
            })
        .when(port)
        .record(any());
    service.recordSearch(
        () -> events.add("stop:" + FIRST),
        () -> events.add("history:" + FIRST),
        details,
        null,
        null,
        FIRST);
    service.recordSearch(
        () -> events.add("stop:" + SECOND),
        () -> events.add("history:" + SECOND),
        details,
        null,
        null,
        SECOND);
    service.awaitWrites(Duration.ofSeconds(5));
    assertThat(events)
        .containsExactly(
            "stop:" + FIRST,
            "history:" + FIRST,
            "cards:" + FIRST,
            "stop:" + SECOND,
            "history:" + SECOND,
            "cards:" + SECOND);
    assertThat(registry.get("loakraken.character.search_writes.delay").timer().count())
        .isEqualTo(2);
    assertThat(registry.find("loakraken.character.writes.dropped").counter()).isNull();
  }

  @Test
  void 처리정지_목록의_캐릭터는_이력도_카드도_쓰지_않고_지연도_재지_않는다() throws Exception {
    var history = new AtomicInteger();
    service.recordSearch(() -> false, history::incrementAndGet, details, null, null, FIRST);
    service.awaitWrites(Duration.ofSeconds(5));
    assertThat(history).hasValue(0);
    verify(port, never()).record(any());
    assertThat(registry.find("loakraken.character.search_writes.delay").timer()).isNull();
  }

  @Test
  void 관측_이력_기능이_꺼졌으면_처리정지도_확인하지_않고_아무것도_넣지_않는다() throws Exception {
    when(policy.enabled()).thenReturn(false);
    var checked = new AtomicInteger();
    service.recordSearch(
        () -> checked.incrementAndGet() > 0,
        () -> checked.incrementAndGet(),
        details,
        null,
        null,
        FIRST);
    service.awaitWrites(Duration.ofSeconds(5));
    assertThat(checked).hasValue(0);
    verify(port, never()).record(any());
  }

  @Test
  void 관측_이력_쓰기가_예상_못_한_예외를_던지면_카드도_쓰지_않고_버린_수로_센다() throws Exception {
    service.recordSearch(
        () -> true,
        () -> {
          throw new IllegalStateException("시험");
        },
        details,
        null,
        null,
        FIRST);
    service.awaitWrites(Duration.ofSeconds(5));
    verify(port, never()).record(any());
    assertThat(dropped("error")).isEqualTo(1);
  }

  @Test
  void 대기열이_차면_그_관측의_이력과_카드를_버리고_둘_다_실패로_센다() throws Exception {
    var entered = new CountDownLatch(1);
    service.recordSearch(() -> block(entered), () -> {}, details, null, null, FIRST);
    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
    for (int i = 0; i < CharacterCardService.QUEUE_CAPACITY; i++)
      service.recordSearch(() -> false, () -> {}, details, null, null, FIRST);
    var history = new AtomicInteger();
    service.recordSearch(() -> true, history::incrementAndGet, details, null, null, SECOND);
    release.countDown();
    service.awaitWrites(Duration.ofSeconds(10));
    assertThat(history).hasValue(0);
    assertThat(writes("history", "failure")).isEqualTo(1);
    assertThat(writes("cards", "failure")).isEqualTo(1);
    assertThat(dropped("queue_full")).isEqualTo(1);
  }

  @Test
  void 종료_때_기다리는_시간을_넘으면_대기열에_남은_쓰기는_버리고_그_수를_센다() throws Exception {
    var entered = new CountDownLatch(1);
    service.recordSearch(() -> block(entered), () -> {}, details, null, null, FIRST);
    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
    var ran = new AtomicInteger();
    for (int i = 0; i < 3; i++)
      service.recordSearch(() -> ran.incrementAndGet() < 0, () -> {}, details, null, null, SECOND);
    service.shutdownWait = Duration.ofMillis(50);
    service.shutdown();
    assertThat(dropped("shutdown")).isEqualTo(3);
    release.countDown();
    assertThat(ran).hasValue(0);
  }

  @Test
  void 종료가_시작된_뒤_들어온_쓰기는_대기열_가득이_아니라_종료로_센다() throws Exception {
    service.shutdown();
    var history = new AtomicInteger();
    service.recordSearch(() -> true, history::incrementAndGet, details, null, null, FIRST);
    service.record(details, null, SECOND);
    assertThat(history).hasValue(0);
    verify(port, never()).record(any());
    assertThat(dropped("shutdown")).isEqualTo(2);
    assertThat(dropped("queue_full")).isZero();
    assertThat(writes("history", "failure")).isEqualTo(1);
    assertThat(writes("cards", "failure")).isEqualTo(2);
  }

  @Test
  void 대기열에_든_쓰기_수를_게이지로_보인다() throws Exception {
    var entered = new CountDownLatch(1);
    service.recordSearch(() -> block(entered), () -> {}, details, null, null, FIRST);
    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
    for (int i = 0; i < 3; i++)
      service.recordSearch(() -> false, () -> {}, details, null, null, SECOND);
    assertThat(queued()).isEqualTo(3);
    release.countDown();
    service.awaitWrites(Duration.ofSeconds(5));
    assertThat(queued()).isZero();
  }

  @Test
  void 대기열_크기는_설정을_따르고_범위를_벗어나면_만들지_않는다() throws Exception {
    var small = service(2);
    try {
      var entered = new CountDownLatch(1);
      small.recordSearch(() -> block(entered), () -> {}, details, null, null, FIRST);
      assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
      for (int i = 0; i < 3; i++)
        small.recordSearch(() -> false, () -> {}, details, null, null, SECOND);
      assertThat(dropped("queue_full")).isEqualTo(1);
    } finally {
      release.countDown();
      small.shutdown();
    }
    assertThatThrownBy(() -> service(0))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("character.writes-queue-capacity");
    assertThatThrownBy(() -> service(CharacterCardService.MAX_QUEUE_CAPACITY + 1))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("character.writes-queue-capacity");
    service(CharacterCardService.MAX_QUEUE_CAPACITY).shutdown();
  }

  private CharacterCardService service(int queueCapacity) {
    return new CharacterCardService(
        port,
        mock(EquipmentSummaryPort.class),
        policy,
        new CharacterMetrics(registry),
        mock(CombatPowerSimulationService.class),
        mock(ArkGridEfficiencyService.class),
        mock(BraceletRealService.class),
        mock(ArkGridRealService.class),
        queueCapacity);
  }

  private double queued() {
    return registry.get("loakraken.character.writes.queue").gauge().value();
  }

  private boolean block(CountDownLatch entered) {
    entered.countDown();
    try {
      if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("시험 대기 초과");
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
    }
    return false;
  }

  private double writes(String kind, String outcome) {
    var counter =
        registry.find("loakraken.character." + kind + ".writes").tag("outcome", outcome).counter();
    return counter == null ? 0 : counter.count();
  }

  private double dropped(String reason) {
    var counter =
        registry.find("loakraken.character.writes.dropped").tag("reason", reason).counter();
    return counter == null ? 0 : counter.count();
  }
}
