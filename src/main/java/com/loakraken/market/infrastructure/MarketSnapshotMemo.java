package com.loakraken.market.infrastructure;

import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.springframework.stereotype.Component;

/**
 * 공유 시세 스냅숏을 푼 값을 키마다 한 벌 들고 있는다(PM 총괄 12-07 S4). 대상은 젬 교체 순위용 아크 그리드 스캔, 유물 각인서, 재련 재료다. 이 값들은 예열
 * 때만 바뀌는데, 스펙업 요청마다 같은 JSON을 다시 풀었다.
 *
 * <p>Valkey에서 읽는 것은 예전과 같다(읽을 때마다 GET 한 번). 읽은 글이 들고 있는 글과 똑같을 때만 들고 있는 값을 돌려주고, 다르면 새로 풀어 바꿔 넣는다.
 * 그래서 예열이 값을 바꾸면 다음 읽기가 새 값을 푼다. 키마다 한 벌만 두고 예전 값은 버린다. 신선도 검사는 읽을 때마다 예전처럼 한다.
 *
 * <p>푸는 동안 잠그지 않는다. 두 요청이 같은 글을 함께 풀면 두 번 풀 뿐이고, 값은 같다. 들고 있는 값은 함께 쓰므로 바뀌지 않아야 한다: 스냅숏 레코드는 만들 때
 * 목록을 {@code List.copyOf}로 바꿀 수 없게 하고, 원소 {@code MarketPrice}는 바뀌지 않는 레코드다. 나중에 누가 목록에 쓰면 조용히 섞이지
 * 않고 예외로 바로 드러난다.
 */
@Component
class MarketSnapshotMemo {
  private record Entry(String raw, Object value) {}

  private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();

  /** 글이 들고 있는 것과 똑같으면 들고 있는 값, 아니면 새로 푼 값(푼 값으로 바꿔 넣음). 풀다 실패하면 아무것도 넣지 않고 예외를 그대로 던진다. */
  <T> T parse(String key, String raw, Class<T> type, Function<String, T> parser) {
    var entry = entries.get(key);
    if (entry != null && entry.raw().equals(raw) && type.isInstance(entry.value()))
      return type.cast(entry.value());
    T value = parser.apply(raw);
    if (value != null) entries.put(key, new Entry(raw, value));
    return value;
  }

  /** 키의 값을 버린다(손상·만료로 Valkey에서 지울 때). */
  void drop(String key) {
    entries.remove(key);
  }

  /** 시험용: 모두 버린다. */
  void clear() {
    entries.clear();
  }

  /** 시험용: 들고 있는 키 수. */
  int size() {
    return entries.size();
  }
}
