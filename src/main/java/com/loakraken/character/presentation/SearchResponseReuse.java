package com.loakraken.character.presentation;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.common.api.ApiResponse;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 캐릭터 검색 응답 다시 쓰기(PM 총괄 12-09 (B)). 원정대 없는 검색(웹이 부르는 모양) 응답은 캐시한 캐릭터 결과와 시작 때 정해지는 설정만으로 정해진다. 그래서
 * 같은 결과면 응답 값(효율·점수 계산)과 JSON 바이트를 다시 쓴다.
 *
 * <ul>
 *   <li>같은 결과의 기준: 캐릭터 캐시가 돌려준 결과가 들고 있는 것과 같은 객체일 때만 다시 쓴다. 캐릭터 캐시 메모는 저장소 바이트가 똑같을 때만 같은 객체를
 *       돌려주므로, 새로 가져온 글·다른 인스턴스가 쓴 글·메모 꺼짐·메모에서 밀려남은 모두 새 객체가 되어 새로 만든다.
 *   <li>키: 캐릭터 캐시와 같은 이름(검색 명령이 다듬은 이름).
 *   <li>스위치 지문: 이 요청의 카드 막기 판정(2부 대비 막기). 끄기·막기 스위치는 시작 때 정해지지만, 판정이 다르면 다시 쓰지 않는다.
 *   <li>요청마다 그대로인 일: 캐시 읽기·처리정지 확인·조회수·인기 기록·막기 지표(컨트롤러가 이 앞에서 한다). 사용자 키 요청은 읽지도 쓰지도 않는다.
 *   <li>한도: {@link #MAX_ENTRIES}벌(캐릭터 캐시 메모와 같은 수. 그보다 많으면 메모가 같은 객체를 돌려주지 못한다), 바이트 합 {@link
 *       #MAX_BYTES}, 한 벌 {@link #MAX_ENTRY_BYTES}. 넘으면 가장 오래 안 쓴 것부터 버린다.
 *   <li>메모리: JSON 바이트 합은 위 한도 안이고, 그 밖에 응답 값 객체를 벌마다 하나 든다(최대 {@link #MAX_ENTRIES}벌, 따로 세지 않음). 캐시
 *       결과는 약하게만 든다(WeakReference): 메모가 그 이름을 버리면 다시 맞을 수 없으므로 결과가 여기에 묶여 남지 않는다(코드 리뷰 #1478 P3).
 *   <li>스위치 {@code character.search-response-reuse.enabled}(기본 켬, 시작 때 읽음): false·off면 들지 않고 매번 만들어
 *       예전과 똑같다.
 *   <li>바이트는 처음 맞을 때 만든다: 놓친 요청은 예전처럼 변환기가 바로 쓰고 본문 값만 든다(놓친 요청에 바이트 만들기를 얹으면 A/B에서 약 1ms 늘었다). 처음
 *       맞은 요청이 한 번 바이트로 바꿔 쓰고 들며, 그다음부터는 든 바이트를 그대로 쓴다. 한 벌이 {@link #MAX_ENTRY_BYTES}를 넘으면 그 요청은 만든
 *       바이트로 쓰고 그 벌은 버린다.
 *   <li>지표 {@code loakraken.character.search_response_reuse{outcome, reason}}: hit(none),
 *       miss(absent·new_object·switch·byok), evict(entries·bytes·too_large). 이름 태그는 없다.
 * </ul>
 *
 * <p>응답 바이트는 {@link SearchResponseRawAdvice}가 쓴다. 선언한 반환 형(OpenAPI)과 메시지 변환기·헤더는 예전과 같다.
 */
@Component
public class SearchResponseReuse {
  static final int MAX_ENTRIES = 32;
  static final long MAX_BYTES = 4L * 1024 * 1024;
  static final int MAX_ENTRY_BYTES = 512 * 1024;

  /** 이 요청에서 바이트로 쓸 응답(본문 객체와 그 바이트). {@link SearchResponseRawAdvice}가 읽는다. */
  static final String PREPARED = SearchResponseReuse.class.getName() + ".prepared";

  /** 놓친 이유를 다시 쓰기 확인에서 저장까지 넘긴다(놓침은 저장할 때 한 번 센다). */
  private static final String MISS_REASON = SearchResponseReuse.class.getName() + ".miss";

  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(SearchResponseReuse.class);

  record Prepared(Object body, byte[] json) {}

  /** json은 처음 맞기 전까지 null이다. */
  private record Entry(
      WeakReference<CharacterResult> source,
      boolean blocked,
      ApiResponse<CharacterResponse> body,
      byte[] json) {
    long size() {
      return json == null ? 0 : json.length;
    }
  }

  private final JsonMapper mapper;
  private final MeterRegistry registry;
  private final boolean enabled;
  private final Map<String, Entry> entries = new LinkedHashMap<>(64, 0.75f, true);
  private long bytes;

  SearchResponseReuse(
      JsonMapper mapper,
      MeterRegistry registry,
      @Value("${character.search-response-reuse.enabled:true}") String enabled) {
    this.mapper = mapper;
    this.registry = registry;
    this.enabled = on(enabled);
    log.info(
        "event=character_search_response_reuse enabled={} max_entries={} max_bytes={} max_entry_bytes={}",
        this.enabled,
        MAX_ENTRIES,
        MAX_BYTES,
        MAX_ENTRY_BYTES);
    Gauge.builder("loakraken.character.search_response_reuse.enabled", this, r -> r.enabled ? 1 : 0)
        .register(registry);
    Gauge.builder("loakraken.character.search_response_reuse.entries", this, r -> r.size())
        .register(registry);
    Gauge.builder("loakraken.character.search_response_reuse.bytes", this, r -> r.bytes())
        .register(registry);
  }

  /** 켬이 기본이다. 정확히 false 또는 off(대소문자·앞뒤 빈칸 무시)일 때만 끈다(캐릭터 캐시 메모와 같은 규칙). */
  static boolean on(String value) {
    if (value == null) return true;
    var v = value.trim().toLowerCase(Locale.ROOT);
    return !v.equals("false") && !v.equals("off");
  }

  boolean enabled() {
    return enabled;
  }

  /**
   * 들고 있는 응답을 다시 쓸 수 있으면 그 본문(바이트도 이 요청에 걸어 둔다), 아니면 null. 꺼져 있으면 세지 않고 null. 사용자 키 요청은 놓침(byok)으로
   * 세고 null.
   */
  ApiResponse<CharacterResponse> reuse(
      String name, CharacterResult source, boolean blocked, boolean byok, HttpServletRequest http) {
    if (!enabled) return null;
    if (byok) {
      count("miss", "byok");
      return null;
    }
    Entry entry;
    synchronized (this) {
      entry = entries.get(name);
    }
    String reason;
    if (entry == null) reason = "absent";
    else if (entry.source().get() != source) reason = "new_object";
    else if (entry.blocked() != blocked) reason = "switch";
    else {
      count("hit", "none");
      var json = entry.json() != null ? entry.json() : serialize(name, entry);
      if (json != null) http.setAttribute(PREPARED, new Prepared(entry.body(), json));
      return entry.body();
    }
    http.setAttribute(MISS_REASON, reason);
    return null;
  }

  /** 새로 만든 본문을 든다(바이트는 아직 만들지 않는다). 이 요청은 예전처럼 변환기가 쓴다. 꺼짐·사용자 키면 들지 않고 그대로 돌려준다. */
  ApiResponse<CharacterResponse> keep(
      String name,
      CharacterResult source,
      boolean blocked,
      boolean byok,
      ApiResponse<CharacterResponse> body,
      HttpServletRequest http) {
    if (!enabled || byok) return body;
    var reason = http.getAttribute(MISS_REASON) instanceof String value ? value : "absent";
    count("miss", reason);
    synchronized (this) {
      var old = entries.put(name, new Entry(new WeakReference<>(source), blocked, body, null));
      if (old != null) bytes -= old.size();
      trim();
    }
    return body;
  }

  /**
   * 처음 맞은 벌을 바이트로 바꿔 든다. 이 요청은 만든 바이트로 쓴다(한도를 넘어 버린 벌도). 바꾸지 못하면 그 벌을 버리고 null(이 요청은 변환기가 쓴다. 같은
   * 예외면 예전과 같은 오류 응답). 같이 처음 맞은 요청이 둘이면 둘 다 만들고, 먼저 든 쪽만 남는다.
   */
  private byte[] serialize(String name, Entry entry) {
    byte[] json;
    try {
      json = mapper.writeValueAsBytes(entry.body());
    } catch (JacksonException exception) {
      synchronized (this) {
        if (entries.get(name) == entry) entries.remove(name);
      }
      return null;
    }
    synchronized (this) {
      if (entries.get(name) != entry) return json;
      if (json.length > MAX_ENTRY_BYTES) {
        entries.remove(name);
        count("evict", "too_large");
        return json;
      }
      entries.put(name, new Entry(entry.source(), entry.blocked(), entry.body(), json));
      bytes += json.length;
      trim();
    }
    return json;
  }

  /** 벌 수·바이트 합 한도를 넘으면 가장 오래 안 쓴 것부터 버린다. this를 잡은 채 부른다. */
  private void trim() {
    Iterator<Map.Entry<String, Entry>> eldest = entries.entrySet().iterator();
    while (entries.size() > MAX_ENTRIES || bytes > MAX_BYTES) {
      var drop = eldest.next();
      String why = entries.size() > MAX_ENTRIES ? "entries" : "bytes";
      bytes -= drop.getValue().size();
      eldest.remove();
      count("evict", why);
    }
  }

  synchronized int size() {
    return entries.size();
  }

  synchronized long bytes() {
    return bytes;
  }

  private void count(String outcome, String reason) {
    Counter.builder("loakraken.character.search_response_reuse")
        .tag("outcome", outcome)
        .tag("reason", reason)
        .register(registry)
        .increment();
  }
}
