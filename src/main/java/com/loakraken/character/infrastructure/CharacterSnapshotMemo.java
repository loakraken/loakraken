package com.loakraken.character.infrastructure;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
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
 * <p>Valkey에서 읽는 것은 예전과 같다(읽을 때마다 GET 한 번). 읽은 글이 들고 있는 글과 똑같을 때만 들고 있는 값을 돌려주고, 다르면 새로 풀어 바꿔 넣는다.
 * 그래서 어느 인스턴스가 다시 가져와 캐시 글을 바꾸면 다음 읽기가 새 글을 푼다. 완전성 검사는 읽을 때마다 예전처럼 한다.
 *
 * <p>한도: 최근에 쓴 {@link #CAP}개(접근 순서 LRU). 글이 {@link #MAX_CHARS}자보다 길면 들지 않는다. 넣은 지 캐시 수명({@code
 * summaryTtl})이 지난 것은 Valkey에서도 이미 사라졌으므로 넣을 때 함께 버린다. 큰 장비 한 벌(글 약 10만 자)이 글 약 0.2MB + 푼 값 약
 * 0.27MB라 그런 캐릭터 32벌이면 약 14MB(잰 값 13.9MB)다. 한도 끝 글(15만 자) 32벌이면 약 22MB가 가장 나쁜 경우다(코드 리뷰 #1397
 * P3-3).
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

  /** 이보다 긴 글은 들지 않는다(가장 큰 실제 고정 자료 약 10만 자의 1.5배). */
  static final int MAX_CHARS = 150_000;

  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(CharacterSnapshotMemo.class);

  private record Entry(String raw, Object value, Instant storedAt) {}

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
        "event=character_snapshot_memo enabled={} cap={} max_chars={}",
        this.enabled,
        CAP,
        MAX_CHARS);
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
   * 글이 들고 있는 것과 똑같으면 들고 있는 값, 아니면 새로 푼 값(푼 값으로 바꿔 넣음). 꺼져 있으면 늘 새로 풀고 아무것도 들지 않는다. 풀다 실패하면 아무것도 넣지
   * 않고 예외를 그대로 던진다.
   */
  <T> Parsed<T> parse(String key, String raw, Class<T> type, Function<String, T> parser) {
    if (!enabled) return new Parsed<>(parser.apply(raw), false);
    var now = clock.instant();
    Entry entry;
    synchronized (entries) {
      entry = entries.get(key);
    }
    if (entry != null
        && entry.raw().equals(raw)
        && type.isInstance(entry.value())
        && !expired(entry, now)) return new Parsed<>(type.cast(entry.value()), true);
    T value = parser.apply(raw);
    synchronized (entries) {
      entries.values().removeIf(e -> expired(e, now));
      if (value != null && raw.length() <= MAX_CHARS) entries.put(key, new Entry(raw, value, now));
      else entries.remove(key);
    }
    return new Parsed<>(value, false);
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
