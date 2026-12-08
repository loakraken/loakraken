package com.loakraken.character.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.loakraken.CharacterTestFixture;
import com.loakraken.character.application.CharacterMetrics;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CharacterSiblingsResult;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.common.lostark.LostArkProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

/** 캐릭터 결과 메모(PM 총괄 12-07 S6): 스위치, 한도, 수명, 지표, 여러 스레드. */
class CharacterSnapshotMemoTest {
  private static final Duration TTL = Duration.ofMinutes(5);
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final JsonMapper mapper = new JsonMapper();
  private final LostArkProperties properties =
      new LostArkProperties(
          URI.create("https://example.com"),
          "test-key",
          Duration.ofSeconds(3),
          Duration.ofSeconds(5),
          90,
          4,
          TTL);
  private ExecutorService pool;

  CharacterSnapshotMemoTest() {
    when(redis.opsForValue()).thenReturn(values);
    RedisBytesStub.mirror(redis, values);
  }

  private static byte[] b(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  @AfterEach
  void stop() {
    if (pool != null) pool.shutdownNow();
  }

  /** 끄는 스위치의 이름과 기본값(켬)을 고정한다: 배포 env CHARACTER_SNAPSHOT_MEMO_ENABLED. */
  @Test
  void 스위치_이름과_기본값() throws Exception {
    var constructor =
        CharacterSnapshotMemo.class.getDeclaredConstructor(
            String.class,
            LostArkProperties.class,
            Clock.class,
            io.micrometer.core.instrument.MeterRegistry.class);
    var value = constructor.getParameters()[0].getAnnotation(Value.class);
    assertThat(value.value()).isEqualTo("${character.snapshot-memo.enabled:true}");
    for (var on : new String[] {null, "", "true", "on", "TRUE", "yes", "1"})
      assertThat(CharacterSnapshotMemo.on(on)).as(on).isTrue();
    for (var off : new String[] {"false", "off", "FALSE", " Off "})
      assertThat(CharacterSnapshotMemo.on(off)).as(off).isFalse();
  }

  /** 스위치 상태와 든 벌 수를 게이지로 낸다: 꺼지면 메모 카운터가 없으니 꺼짐과 요청 없음을 이것으로 가른다. */
  @Test
  void 스위치_상태와_든_벌_수를_게이지로_낸다() {
    var on = new CharacterSnapshotMemo("true", properties, Clock.systemUTC(), registry);
    on.parse("a", b("raw-a"), String.class, raw -> raw);
    on.parse("b", b("raw-b"), String.class, raw -> raw);
    assertThat(registry.get("loakraken.character.snapshot_memo.enabled").gauge().value())
        .isEqualTo(1);
    assertThat(registry.get("loakraken.character.snapshot_memo.entries").gauge().value())
        .isEqualTo(2);
    var offRegistry = new SimpleMeterRegistry();
    new CharacterSnapshotMemo("false", properties, Clock.systemUTC(), offRegistry);
    assertThat(offRegistry.get("loakraken.character.snapshot_memo.enabled").gauge().value())
        .isZero();
    assertThat(offRegistry.get("loakraken.character.snapshot_memo.entries").gauge().value())
        .isZero();
  }

  /** 꺼지면 오늘과 똑같다: 매번 새로 풀고, 아무것도 들지 않고, 메모 지표도 남기지 않는다. 캐시 지표는 그대로다. */
  @Test
  void 꺼지면_매번_새로_풀고_메모_지표가_없다() {
    var memo = new CharacterSnapshotMemo(false, TTL, Clock.systemUTC());
    var cache = cache(memo);
    var json = mapper.writeValueAsString(armory(Instant.EPOCH));
    when(values.get(anyString())).thenReturn(json, json, null, json);
    var first = cache.findArmory("모험가").orElseThrow();
    var second = cache.findArmory("모험가").orElseThrow();
    assertThat(second).isEqualTo(first).isNotSameAs(first);
    assertThat(cache.findArmory("모험가")).isEmpty();
    assertThat(cache.findArmory("모험가")).isPresent();
    assertThat(memo.size()).isZero();
    assertThat(registry.find("loakraken.character.snapshot_memo").counters()).isEmpty();
    assertThat(
            registry
                .find("loakraken.cache.operations")
                .tag("outcome", "hit")
                .tag("kind", "armory")
                .counter()
                .count())
        .isEqualTo(3);
  }

  @Test
  void 지표는_종류와_다시_씀_여부만_남긴다() {
    var memo = new CharacterSnapshotMemo(true, TTL, Clock.systemUTC());
    var cache = cache(memo);
    var armory = mapper.writeValueAsString(armory(Instant.EPOCH));
    var summary = mapper.writeValueAsString(summary(Instant.EPOCH));
    var siblings =
        mapper.writeValueAsString(
            new CharacterSiblingsResult("모험가", List.of(), Instant.EPOCH, Instant.EPOCH));
    when(values.get("character:v11:모험가:armory")).thenReturn(armory);
    when(values.get("character:v11:모험가:summary")).thenReturn(summary);
    when(values.get("character:v1:모험가:siblings")).thenReturn(siblings);
    for (int i = 0; i < 3; i++) {
      assertThat(cache.findArmory("모험가")).isPresent();
      assertThat(cache.find("모험가")).isPresent();
      assertThat(cache.findSiblings("모험가")).isPresent();
    }
    assertThat(memo.size()).isEqualTo(2);
    assertThat(memoCount("armory", "parsed")).isEqualTo(1);
    assertThat(memoCount("armory", "reused")).isEqualTo(2);
    assertThat(memoCount("summary", "parsed")).isEqualTo(1);
    assertThat(memoCount("summary", "reused")).isEqualTo(2);
    // 원정대 목록은 메모하지 않는다. 태그는 kind·outcome뿐이고 이름은 들어가지 않는다.
    assertThat(registry.find("loakraken.character.snapshot_memo").counters()).hasSize(4);
    assertThat(registry.find("loakraken.character.snapshot_memo").counters())
        .allSatisfy(
            counter -> {
              assertThat(counter.getId().getTags())
                  .extracting(io.micrometer.core.instrument.Tag::getKey)
                  .containsExactlyInAnyOrder("kind", "outcome");
              assertThat(counter.getId().toString()).doesNotContain("모험가");
            });
  }

  @Test
  void 손상된_글은_들고_있던_값도_버린다() {
    var memo = new CharacterSnapshotMemo(true, TTL, Clock.systemUTC());
    var cache = cache(memo);
    var json = mapper.writeValueAsString(armory(Instant.EPOCH));
    when(values.get(anyString())).thenReturn(json, "broken", json);
    var first = cache.findArmory("모험가").orElseThrow();
    assertThat(cache.findArmory("모험가")).isEmpty();
    assertThat(memo.size()).isZero();
    assertThat(cache.findArmory("모험가").orElseThrow()).isNotSameAs(first);
  }

  @Test
  void 불완전한_값은_돌려주지_않고_버린다() {
    var memo = new CharacterSnapshotMemo(true, TTL, Clock.systemUTC());
    var cache = cache(memo);
    // summary 키에 원정대 없는 결과: 완전성 검사에서 떨어진다(다시 읽어도 마찬가지).
    when(values.get(anyString())).thenReturn(mapper.writeValueAsString(armory(Instant.EPOCH)));
    assertThat(cache.find("모험가")).isEmpty();
    assertThat(cache.find("모험가")).isEmpty();
    assertThat(memo.size()).isZero();
  }

  @Test
  void 한도를_넘으면_가장_오래_안_쓴_것부터_버린다() {
    var memo = new CharacterSnapshotMemo(true, TTL, Clock.systemUTC());
    var parses = new AtomicInteger();
    for (int i = 0; i < CharacterSnapshotMemo.CAP; i++) read(memo, "k" + i, "raw" + i, parses);
    read(memo, "k0", "raw0", parses); // k0을 최근으로
    read(memo, "k-new", "raw-new", parses); // 한도 초과: k1이 나간다
    assertThat(memo.size()).isEqualTo(CharacterSnapshotMemo.CAP);
    assertThat(memo.parse("k0", b("raw0"), String.class, raw -> raw).reused()).isTrue();
    assertThat(memo.parse("k1", b("raw1"), String.class, raw -> raw).reused()).isFalse();
  }

  @Test
  void 너무_긴_글은_들지_않는다() {
    var memo = new CharacterSnapshotMemo(true, TTL, Clock.systemUTC());
    var raw = "x".repeat(CharacterSnapshotMemo.MAX_CHARS + 1);
    assertThat(memo.parse("k", b(raw), String.class, r -> "v").reused()).isFalse();
    assertThat(memo.parse("k", b(raw), String.class, r -> "v").reused()).isFalse();
    assertThat(memo.size()).isZero();
    var edge = "x".repeat(CharacterSnapshotMemo.MAX_CHARS);
    memo.parse("k", b(edge), String.class, r -> "v");
    assertThat(memo.parse("k", b(edge), String.class, r -> "v").reused()).isTrue();
  }

  /** 바이트 한도 30만: 한글 한 자는 UTF-8 3바이트라 10만 자(30만 바이트)까지 들고, 한 자 더하면 글은 15만 자 안이어도 들지 않는다. */
  @Test
  void 바이트가_한도를_넘으면_들지_않는다() {
    assertThat(CharacterSnapshotMemo.MAX_BYTES).isEqualTo(300_000);
    var memo = new CharacterSnapshotMemo(true, TTL, Clock.systemUTC());
    var over = "가".repeat(100_001);
    assertThat(b(over).length).isGreaterThan(CharacterSnapshotMemo.MAX_BYTES);
    assertThat(over.length()).isLessThanOrEqualTo(CharacterSnapshotMemo.MAX_CHARS);
    memo.parse("k", b(over), String.class, r -> "v");
    assertThat(memo.parse("k", b(over), String.class, r -> "v").reused()).isFalse();
    assertThat(memo.size()).isZero();
    var edge = "가".repeat(100_000);
    assertThat(b(edge).length).isEqualTo(CharacterSnapshotMemo.MAX_BYTES);
    memo.parse("k", b(edge), String.class, r -> "v");
    assertThat(memo.parse("k", b(edge), String.class, r -> "v").reused()).isTrue();
  }

  @Test
  void 캐시_수명이_지난_값은_다시_쓰지_않고_넣을_때_함께_버린다() {
    var clock = new MutableClock(Instant.parse("2026-12-07T00:00:00Z"));
    var memo = new CharacterSnapshotMemo(true, TTL, clock);
    memo.parse("a", b("raw-a"), String.class, raw -> raw);
    memo.parse("b", b("raw-b"), String.class, raw -> raw);
    clock.now = clock.now.plus(TTL);
    assertThat(memo.parse("a", b("raw-a"), String.class, raw -> raw).reused()).isTrue();
    clock.now = clock.now.plusSeconds(1);
    // a를 새로 넣는 김에 수명이 지난 b도 버린다.
    assertThat(memo.parse("a", b("raw-a"), String.class, raw -> raw).reused()).isFalse();
    assertThat(memo.size()).isEqualTo(1);
  }

  /** 8 스레드가 같은 캐릭터를 함께 읽는다: 값은 늘 같고, 푸는 것은 스레드마다 많아야 한 번이다. */
  @Test
  void 여덟_스레드가_같은_캐릭터를_읽는다() throws Exception {
    var memo = new CharacterSnapshotMemo(true, TTL, Clock.systemUTC());
    var cache = cache(memo);
    var expected = armory(Instant.EPOCH);
    when(values.get(anyString())).thenReturn(mapper.writeValueAsString(expected));
    pool = Executors.newFixedThreadPool(8);
    var start = new CountDownLatch(1);
    var seen = new ConcurrentLinkedQueue<CharacterResult>();
    var futures = new ArrayList<Future<?>>();
    for (int t = 0; t < 8; t++)
      futures.add(
          pool.submit(
              () -> {
                start.await();
                for (int i = 0; i < 200; i++) seen.add(cache.findArmory("모험가").orElseThrow());
                return null;
              }));
    start.countDown();
    for (var future : futures) future.get(60, TimeUnit.SECONDS);
    assertThat(seen).hasSize(1600).allSatisfy(r -> assertThat(r).isEqualTo(expected));
    double parsed = memoCount("armory", "parsed");
    assertThat(parsed).isBetween(1.0, 8.0);
    assertThat(memoCount("armory", "reused")).isEqualTo(1600 - parsed);
    assertThat(memo.size()).isEqualTo(1);
  }

  /** 한도보다 많은 캐릭터를 8 스레드가 섞어 읽고 글도 바꾼다: 돌려준 값은 늘 읽은 글의 값이고, 든 수는 한도를 넘지 않는다. */
  @Test
  void 부하_중에_버려도_값이_섞이지_않는다() throws Exception {
    var memo = new CharacterSnapshotMemo(true, TTL, Clock.systemUTC());
    pool = Executors.newFixedThreadPool(8);
    var start = new CountDownLatch(1);
    var wrong = new AtomicInteger();
    var over = new AtomicInteger();
    var futures = new ArrayList<Future<?>>();
    for (int t = 0; t < 8; t++)
      futures.add(
          pool.submit(
              () -> {
                start.await();
                var random = ThreadLocalRandom.current();
                for (int i = 0; i < 5000; i++) {
                  int key = random.nextInt(CharacterSnapshotMemo.CAP * 2);
                  int version = random.nextInt(3);
                  var raw = "key" + key + "-v" + version;
                  var value =
                      memo.parse("k" + key, b(raw), String.class, r -> new String("value:" + r));
                  if (!value.value().equals("value:" + raw)) wrong.incrementAndGet();
                  if (memo.size() > CharacterSnapshotMemo.CAP) over.incrementAndGet();
                }
                return null;
              }));
    start.countDown();
    for (var future : futures) future.get(60, TimeUnit.SECONDS);
    assertThat(wrong).hasValue(0);
    assertThat(over).hasValue(0);
    assertThat(memo.size()).isLessThanOrEqualTo(CharacterSnapshotMemo.CAP);
  }

  private static void read(CharacterSnapshotMemo memo, String key, String raw, AtomicInteger n) {
    memo.parse(
        key,
        b(raw),
        String.class,
        r -> {
          n.incrementAndGet();
          return r;
        });
  }

  private ValkeyCharacterCache cache(CharacterSnapshotMemo memo) {
    return new ValkeyCharacterCache(
        redis, mapper, properties, new CharacterMetrics(registry), memo);
  }

  private double memoCount(String kind, String outcome) {
    var counter =
        registry
            .find("loakraken.character.snapshot_memo")
            .tag("kind", kind)
            .tag("outcome", outcome)
            .counter();
    return counter == null ? 0 : counter.count();
  }

  private static CharacterProfile profile() {
    return new CharacterProfile(
        "모험가", "루페온", "바드", 70, new BigDecimal("1700"), null, 300, null, null, null, List.of());
  }

  private static CharacterResult armory(Instant fetchedAt) {
    return new CharacterResult(
        CharacterTestFixture.details(
            profile(), new CharacterLoadout(List.of(), null, null, null, null, null), null),
        fetchedAt);
  }

  private static CharacterResult summary(Instant fetchedAt) {
    return new CharacterResult(
        CharacterTestFixture.details(
            profile(), new CharacterLoadout(List.of(), null, null, null, null, null), List.of()),
        fetchedAt);
  }

  private static final class MutableClock extends Clock {
    Instant now;

    MutableClock(Instant now) {
      this.now = now;
    }

    @Override
    public java.time.ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(java.time.ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
