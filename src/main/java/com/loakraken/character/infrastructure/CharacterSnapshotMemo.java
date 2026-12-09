package com.loakraken.character.infrastructure;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 캐릭터 캐시 글을 푼 결과를 최근 것 몇 벌만 들고 있는다(PM 총괄 12-07 S6). 스펙업 목록·상세처럼 같은 캐릭터를 잇달아 읽으면 Valkey의 같은 JSON을 매번
 * 다시 풀었다(요청 실행 표본의 약 9~11%).
 *
 * <p>Valkey에서 읽는 것은 예전과 같다(읽을 때마다 같은 키에 GET 한 번). 받은 바이트가 들고 있는 바이트와 똑같을 때만 들고 있는 값을 돌려주고, 다르면 새로
 * 풀어 바꿔 넣는다. 그래서 어느 인스턴스가 다시 가져와 캐시 글을 바꾸면 다음 읽기가 새 글을 푼다. 완전성 검사는 읽을 때마다 예전처럼 한다. 같은 바이트를 다시 읽을 때
 * UTF-8을 글로 바꾸는 일(요청 실행 표본의 약 5%)을 건너뛰려고 글 대신 바이트를 든다(PM 총괄 12-07).
 *
 * <p>한도: 최근에 쓴 {@link #CAP}개(접근 순서 LRU). 바이트가 {@link #MAX_BYTES}보다 많거나 글이 {@link #MAX_CHARS}자보다 길면
 * 들지 않는다. 넣은 지 캐시 수명({@code summaryTtl})이 지난 것은 Valkey에서도 이미 사라졌으므로 넣을 때 함께 버린다. 예전에는 한도 끝 글(15만 자,
 * 한글이 섞여 30만 바이트) 32벌이면 약 22MB가 가장 나쁜 경우였다(코드 리뷰 #1397 P3-3). 이제 원문은 많아야 30만 바이트, 푼 값은 많아야 15만 자 글의
 * 값이라 가장 나쁜 경우가 그보다 크지 않다. 실제 장비는 바이트가 글(2바이트/자)보다 작아 든 메모리가 줄어든다.
 *
 * <p>푸는 동안 잠그지 않는다. 두 요청이 같은 글을 함께 풀면 두 번 풀 뿐이고 값은 같다. 표 읽기·쓰기만 잠근다(새 라이브러리 없이). 들고 있는 값은 여러 요청이 함께
 * 쓴다: 타입이 있는 부분은 {@code List.copyOf}로 만든 레코드라 쓰면 예외가 나고, 점수 입력(JsonNode)은 쓰는 곳마다 먼저 복사한다
 * (CharacterSnapshotReadersTest가 지킨다).
 *
 * <p>스위치 {@code character.snapshot-memo.enabled}(기본 켬, 시작 때 읽음): false·off면 들지 않고 매번 풀어 오늘과 똑같다.
 */
@Component
class CharacterSnapshotMemo {
  /** 들고 있는 최대 벌 수. */
  static final int CAP = 32;

  /** 이보다 긴 글은 들지 않는다(가장 큰 실제 고정 자료 약 10만 자의 1.5배). 푼 값의 크기는 글 길이를 따르므로 이 한도가 푼 값을 묶는다. */
  static final int MAX_CHARS = 150_000;

  /**
   * 들고 있는 캐시 바이트의 한도. 예전에는 글(String)을 들었고 한글이 섞인 글은 한 자에 2바이트라 15만 자 한 벌이 30만 바이트였다. 이제 Valkey에서 받은
   * UTF-8 바이트를 들므로 같은 30만 바이트로 묶는다: 한 벌이 드는 원문 메모리는 예전 가장 나쁜 경우를 넘지 않고, 푼 값은 {@link #MAX_CHARS}가
   * 그대로 묶는다.
   */
  static final int MAX_BYTES = 300_000;

  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(CharacterSnapshotMemo.class);

  private record Entry(byte[] raw, Object value, Instant storedAt) {}

  private final boolean enabled;
  private final Duration ttl;
  private final Clock clock;

  private final Map<String, Entry> entries =
      new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
          return size() > CAP;
        }
      };

  @Autowired
  CharacterSnapshotMemo(
      @Value("${character.snapshot-memo.enabled:true}") String enabled,
      com.loakraken.common.lostark.LostArkProperties properties,
      Clock clock,
      io.micrometer.core.instrument.MeterRegistry registry) {
    this(on(enabled), properties.summaryTtl(), clock);
    // 시작 때 스위치 값을 한 번 남긴다: 0·no 같은 값은 끄지 않으므로(false·off만 끔) 켜졌는지 로그로 바로 본다(코드 리뷰 #1397 P3-1).
    log.info(
        "event=character_snapshot_memo enabled={} cap={} max_chars={} max_bytes={}",
        this.enabled,
        CAP,
        MAX_CHARS,
        MAX_BYTES);
    // 스위치 상태와 든 벌 수(메모리). 꺼지면 snapshot_memo 카운터가 없으므로 꺼짐과 요청 없음을 enabled로 가른다.
    io.micrometer.core.instrument.Gauge.builder(
            "loakraken.character.snapshot_memo.enabled", this, memo -> memo.enabled ? 1 : 0)
        .register(registry);
    io.micrometer.core.instrument.Gauge.builder(
            "loakraken.character.snapshot_memo.entries", this, CharacterSnapshotMemo::size)
        .register(registry);
  }

  CharacterSnapshotMemo(boolean enabled, Duration ttl, Clock clock) {
    this.enabled = enabled;
    this.ttl = ttl;
    this.clock = clock;
  }

  /** 켬이 기본이다. 정확히 false 또는 off(대소문자·앞뒤 빈칸 무시)일 때만 끈다. */
  static boolean on(String value) {
    if (value == null) return true;
    var v = value.trim().toLowerCase(Locale.ROOT);
    return !v.equals("false") && !v.equals("off");
  }

  boolean enabled() {
    return enabled;
  }

  /** 풀어 낸 값과 그 값이 들고 있던 것인지. */
  record Parsed<T>(T value, boolean reused) {}

  /**
   * 캐시 바이트가 들고 있는 것과 똑같으면 들고 있는 값, 아니면 새로 푼 값(푼 값으로 바꿔 넣음). 새로 풀 때는 예전과 똑같이 바이트를 UTF-8 글로 바꾼 뒤(잘못된
   * 바이트는 대체 문자, Valkey 글 읽기와 같음) 그 글을 푼다. 그래서 답·손상 판정은 예전과 같고, 같은 바이트를 다시 읽을 때만 글로 바꾸는 일을 건너뛴다. 꺼져
   * 있으면 늘 새로 풀고 아무것도 들지 않는다. 풀다 실패하면 아무것도 넣지 않고 예외를 그대로 던진다.
   */
  <T> Parsed<T> parse(String key, byte[] raw, Class<T> type, Function<String, T> parser) {
    if (!enabled) return new Parsed<>(parser.apply(text(raw)), false);
    var now = clock.instant();
    Entry entry;
    synchronized (entries) {
      entry = entries.get(key);
    }
    if (entry != null
        && Arrays.equals(entry.raw(), raw)
        && type.isInstance(entry.value())
        && !expired(entry, now)) return new Parsed<>(type.cast(entry.value()), true);
    var text = text(raw);
    T value = parser.apply(text);
    synchronized (entries) {
      entries.values().removeIf(e -> expired(e, now));
      if (value != null && fits(raw, text)) entries.put(key, new Entry(raw, value, now));
      else entries.remove(key);
    }
    return new Parsed<>(value, false);
  }

  /** 이 글을 들 수 있는지(켜져 있고 한도 안). 들 수 없는 글은 미리 풀어도 다음 읽기가 같은 객체를 받지 못한다. */
  boolean keeps(byte[] raw, String text) {
    return enabled && fits(raw, text);
  }

  private static boolean fits(byte[] raw, String text) {
    return raw.length <= MAX_BYTES && text.length() <= MAX_CHARS;
  }

  /** Valkey 글 읽기(StringRedisSerializer)와 같은 바꾸기: UTF-8, 잘못된 바이트는 대체 문자. */
  static String text(byte[] raw) {
    return new String(raw, StandardCharsets.UTF_8);
  }

  private boolean expired(Entry entry, Instant now) {
    return entry.storedAt().plus(ttl).isBefore(now);
  }

  /** 키의 값을 버린다(미적중, 손상·불완전으로 Valkey에서 지울 때). */
  void drop(String key) {
    if (!enabled) return;
    synchronized (entries) {
      entries.remove(key);
    }
  }

  /** 시험용: 들고 있는 벌 수. */
  int size() {
    synchronized (entries) {
      return entries.size();
    }
  }
}
