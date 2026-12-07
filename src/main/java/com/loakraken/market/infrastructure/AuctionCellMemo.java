package com.loakraken.market.infrastructure;

import com.loakraken.market.application.AuctionPort.AuctionCell;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.json.JsonMapper;

/**
 * 경매장 칸 캐시 글을 푼 칸을 키마다 한 벌 들고 있는다(PM 총괄 12-07 (4)). 스펙업 목록·상세는 요청마다 보석 표 20칸과 연마 칸을 MGET으로 읽고, 3분
 * 동안 같은 글을 매번 다시 풀었다.
 *
 * <p>Valkey에서 읽는 것은 예전과 같다(요청마다 MGET 한 번). 읽은 글이 들고 있는 글과 똑같을 때만 들고 있는 칸을 돌려주고, 다르면 새로 풀어 바꿔 넣는다.
 * 그래서 칸이 새로 저장되면 다음 읽기가 새 값을 푼다. 칸이 없거나(만료) 읽지 못하는 글이면 예전과 같이 그 칸만 빠진다.
 *
 * <p>푸는 동안 잠그지 않는다. 두 요청이 같은 글을 함께 풀면 두 번 풀 뿐이고, 값은 같다. 칸({@link AuctionCell})은 바뀌지 않는 레코드라 함께 써도
 * 된다. 연마 칸 키는 옵션 조합마다 달라 수가 정해져 있지 않으므로, 들고 있는 키가 {@link #MAX_ENTRIES}개가 되면 새 키를 넣기 전에 모두 버린다(동시에
 * 넣는 요청 수만큼 넘을 수 있다). 한 칸은 1KB가 안 된다.
 */
final class AuctionCellMemo {
  static final int MAX_ENTRIES = 1024;

  private record Entry(String raw, AuctionCell cell) {}

  private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
  private final JsonMapper mapper;

  AuctionCellMemo(JsonMapper mapper) {
    this.mapper = mapper;
  }

  /**
   * 글을 푼 칸. 들고 있는 글과 똑같으면 들고 있는 칸이다. 풀지 못하면 예외를 그대로 던지고 아무것도 바꾸지 않는다({@code mapper.readValue}와 같은
   * 예외).
   */
  AuctionCell parse(String key, String raw) {
    var entry = entries.get(key);
    if (entry != null && entry.raw().equals(raw)) return entry.cell();
    var cell = mapper.readValue(raw, AuctionCell.class);
    if (cell != null) {
      if (entry == null && entries.size() >= MAX_ENTRIES) entries.clear();
      entries.put(key, new Entry(raw, cell));
    }
    return cell;
  }

  /** 시험용: 들고 있는 키 수. */
  int size() {
    return entries.size();
  }
}
