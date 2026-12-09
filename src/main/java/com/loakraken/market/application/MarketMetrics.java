package com.loakraken.market.application;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReferenceArray;
import org.springframework.stereotype.Component;

@Component
public class MarketMetrics {
  private final MeterRegistry registry;

  public MarketMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  /**
   * 시세 캐시 읽기·쓰기 결과. 계열 이름·태그는 예전과 같다. 카운터는 처음 쓸 때 한 번 찾아 두고 다시 쓴다(요청마다 이름·태그로 찾지 않음, 정리 PR 12-07).
   * 쓰지 않은 조합은 예전처럼 만들지 않는다.
   */
  public void cache(Kind kind, Outcome outcome) {
    int index = kind.ordinal() * OUTCOMES + outcome.ordinal();
    var counter = cacheCounters.get(index);
    if (counter == null) {
      counter =
          registry.counter(
              "loakraken.market.cache.operations",
              "kind",
              kind.name().toLowerCase(Locale.ROOT),
              "outcome",
              outcome.name().toLowerCase(Locale.ROOT));
      cacheCounters.set(index, counter);
    }
    counter.increment();
  }

  private static final int OUTCOMES = Outcome.values().length;
  private final AtomicReferenceArray<Counter> cacheCounters =
      new AtomicReferenceArray<>(Kind.values().length * OUTCOMES);
  private final AtomicReferenceArray<Counter> memoCounters =
      new AtomicReferenceArray<>(Kind.values().length * 2);

  /**
   * 공유 시세 스냅숏 메모(S4): reused(같은 글이라 푼 값을 다시 씀)·parsed(새로 풂). kind는 board_scan(젬 교체 순위용 아크 그리드
   * 스캔)·relic_books·refining_materials 셋뿐이다. parsed가 예열 주기보다 자주 늘면 Valkey 글이 읽을 때마다 바뀌는 것이다.
   */
  public void snapshotMemo(Kind kind, boolean parsed) {
    int index = kind.ordinal() * 2 + (parsed ? 1 : 0);
    var counter = memoCounters.get(index);
    if (counter == null) {
      counter =
          registry.counter(
              "loakraken.market.snapshot_memo",
              "kind",
              kind.name().toLowerCase(Locale.ROOT),
              "outcome",
              parsed ? "parsed" : "reused");
      memoCounters.set(index, counter);
    }
    counter.increment();
  }

  /**
   * 악세 경매 검색기(N13) 사건: quota_reject(기능 몫), gate_reject(공유 게이트), incomplete(뒤 필터 complete=false).
   */
  public void auctionSearch(String event) {
    registry.counter("loakraken.market.auction_search", "event", event).increment();
  }

  /**
   * 보석 매물 직업·스킬 필터(#542) 사건: cache_hit(1분 캐시), joined(같은 조건 동시 요청에 합류), official_call(공식 검색 1회),
   * quota_reject(기능 전용 분당 몫), gate_reject(공유 게이트), wait_timeout(합류 대기 15초 초과). 값은 이 여섯 개뿐이다.
   */
  public void gemFilter(String event) {
    registry.counter("loakraken.market.gem_filter", "event", event).increment();
  }

  /**
   * 스펙업 연마 시세(#741) 사건: cache_hit(캐시된 칸), filled(공식 검색 1회로 채움), fill_off(채우기 스위치 꺼짐), lock_busy(다른
   * 채우기가 잠금을 잡음), no_budget(이 요청의 채우기 몫을 다 씀), official_failed(공식 호출 한도·장애), unsupported(경매장 옵션으로
   * 나타낼 수 없는 줄). 값은 이 일곱 개뿐이다.
   */
  public void polishFill(String event) {
    registry.counter("loakraken.market.polish_fill", "event", event).increment();
  }

  public enum Kind {
    PRICES,
    OPTIONS,
    ITEM_HISTORY,
    BOARD_SCAN,
    RELIC_BOOKS,
    REFINING_MATERIALS,
    LIFE_MATERIALS,
    AUCTION_SEARCH,
    VOLUME
  }

  /**
   * 거래소 일별 시세 저장(market_price_daily) 사건: saved(품목 저장 끝남, 바뀐 행이 0이어도), dropped(넘기기 큐 가득), failed(품목
   * 저장 실패), skipped_variant_key(같은 변형 칸), skipped_name_length(이름 128자 초과), skipped_value(가격·거래량이 칸에
   * 맞지 않음). 값은 이 여섯 개뿐이다.
   */
  public void dailyRecord(String event) {
    registry.counter("loakraken.market.daily_record", "event", event).increment();
  }

  /**
   * 공식 거래소 품목 상세에서 상한 밖이라 버린 값 수(보안 11-16 (b)): reason = variants(변형 수 초과)·rows(줄 수
   * 초과)·price(음수·scale·정수 자리)·date(지난 30일 밖)·trade_count(음수). 고정 집합. 0이 아니면 상위 응답이 고장 났거나 바뀐 것이다.
   */
  public void upstreamValue(String reason, int count) {
    if (count > 0)
      registry
          .counter("loakraken.market.upstream_value_dropped", "reason", reason)
          .increment(count);
  }

  /** 거래소 일별 시세 저장에서 실제로 넣거나 바꾼 행 수(같은 값 다시 받기는 0). '쌓이고 있나'에 답한다. */
  public void dailyRows(int rows) {
    if (rows > 0) registry.counter("loakraken.market.daily_record.rows").increment(rows);
  }

  /**
   * 거래량 채우기 작업(시세 거래량 정렬) 사건: filled(공식 상세 1번으로 한 품목 채움), not_found(상세에 맞는 묶음 없음),
   * official_failed(공식 호출 실패·한도), minute_cap(분당 상한), daily_cap(하루 상한), gate_reject(공유 예산 여유 없음),
   * rotation_retry(돌림 페이지에 실패한 품목이 있어 다음 주기에 다시 받음), rotation_gave_up(세 번 받아도 실패가 남아 넘김). 값은 이 여덟
   * 개로 고정이다.
   */
  /**
   * 시세 기간 읽기 장애. target = item(거래소, outcome=fallback: 공식 14일로 답함) 또는 auction(경매장 칸, outcome=failed:
   * 503). 값은 이 두 쌍뿐이다.
   */
  public void rangeRead(String target, String outcome) {
    registry
        .counter("loakraken.market.range_read", "target", target, "outcome", outcome)
        .increment();
  }

  /**
   * 보석 표(20칸) 읽기 한 번의 3분 칸 상태(PM 총괄 12-09, 빈 칸 마지막 값 읽기를 묶을지 정할 자료). outcome = full(빈 칸 없음, 저장소 왕복
   * 한 번)·empty(빈 칸이 있어 마지막 값을 한 번 더 읽음)·read_error(칸 읽기 실패). 값은 이 셋뿐이다. empty일 때는 빈 칸 수(1~20)를
   * {@code loakraken.market.gem_cells.empty}에 남긴다. 요청 하나가 표를 여러 번 읽으면 읽을 때마다 센다. empty 비율에 운영 저장소
   * 왕복 시간을 곱하면 두 읽기를 묶을 때 아끼는 시간이 나온다.
   */
  public void gemCellsRead(int empty) {
    gemCells(empty > 0 ? 1 : 0).increment();
    if (empty > 0) {
      var summary = gemEmpty;
      if (summary == null)
        gemEmpty =
            summary =
                DistributionSummary.builder("loakraken.market.gem_cells.empty")
                    .baseUnit("cells")
                    .serviceLevelObjectives(1, 2, 3, 5, 10, 15, 20)
                    .register(registry);
      summary.record(empty);
    }
  }

  /** 보석 표 칸 읽기가 저장소 실패로 끝났다({@link #gemCellsRead}의 read_error). */
  public void gemCellsReadError() {
    gemCells(2).increment();
  }

  private static final String[] GEM_OUTCOMES = {"full", "empty", "read_error"};
  private final AtomicReferenceArray<Counter> gemCounters = new AtomicReferenceArray<>(3);
  private volatile DistributionSummary gemEmpty;

  private Counter gemCells(int index) {
    var counter = gemCounters.get(index);
    if (counter == null) {
      counter = registry.counter("loakraken.market.gem_cells.read", "outcome", GEM_OUTCOMES[index]);
      gemCounters.set(index, counter);
    }
    return counter;
  }

  public void volumeWarmup(String event) {
    registry.counter("loakraken.market.volume_warmup", "event", event).increment();
  }

  public enum Outcome {
    HIT,
    MISS,
    INVALID,
    READ_ERROR,
    WRITE_SUCCESS,
    WRITE_ERROR
  }
}
