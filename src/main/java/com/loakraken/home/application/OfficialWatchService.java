package com.loakraken.home.application;

import com.loakraken.home.domain.NewsFeed;
import com.loakraken.home.domain.PatchNotice;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 공식 소식 감시(일일 배치 ③, PM 총괄 12-02). 홈 소식이 공식 공지·이벤트를 새로 받을 때(10분 캐시 미스) 처음 보는 공지·이벤트를 쌓고, 종류마다 로그 한
 * 줄(event=official_watch_new)과 지표(loakraken.official_watch.new{kind})로 알린다. 공식 호출을 늘리지 않는다(받은 목록만
 * 본다). 공지 본문은 읽지 않는다. 표가 비어 있는 첫 관측은 기준만 쌓고 알리지 않는다. 스위치가 꺼져 있으면 아무것도 하지 않는다.
 *
 * <p>종류(고정 목록, 지표 라벨): 새 공지는 모두 NOTICE, 제목에 PART2 말이 있으면 PART2(경보 대상), 정기 업데이트 말이면 UPDATE(경보 없음),
 * 상점 분류나 상점 말이면 SHOP, 점검 분류면 MAINTENANCE. 새 이벤트는 EVENT_NEW, 끝 시각이 정해진 시간 안에 들면 EVENT_ENDING(한 번).
 * 게시·시작이 freshDays보다 오래된 것은 처음 봐도 알리지 않는다(기록만, 코드 리뷰 #1285 P3).
 */
@Service
public class OfficialWatchService implements NewsObserver {
  public static final ZoneId KST = ZoneId.of("Asia/Seoul");
  static final int QUEUE_CAPACITY = 10;
  static final int TITLE_MAX = 256;

  public enum Kind {
    NOTICE,
    PART2,
    UPDATE,
    SHOP,
    MAINTENANCE,
    EVENT_NEW,
    EVENT_ENDING
  }

  private static final Logger log = LoggerFactory.getLogger(OfficialWatchService.class);
  private final OfficialWatchPort store;
  private final OfficialWatchPolicy policy;
  private final Clock clock;
  private final MeterRegistry registry;
  private final AtomicLong lastSuccess = new AtomicLong();
  private final ThreadPoolExecutor writer =
      new ThreadPoolExecutor(
          1,
          1,
          0,
          TimeUnit.MILLISECONDS,
          new ArrayBlockingQueue<>(QUEUE_CAPACITY),
          Thread.ofVirtual().name("official-watch-", 0).factory(),
          new ThreadPoolExecutor.DiscardPolicy());

  public OfficialWatchService(
      OfficialWatchPort store, OfficialWatchPolicy policy, Clock clock, MeterRegistry registry) {
    this.store = store;
    this.policy = policy;
    this.clock = clock;
    this.registry = registry;
    io.micrometer.core.instrument.Gauge.builder(
            "loakraken.background.last_success", lastSuccess, AtomicLong::doubleValue)
        .tag("job", "official_watch")
        .baseUnit("seconds")
        .description("마지막으로 성공한 시각(epoch 초). 0이면 아직 없음")
        .register(registry);
  }

  @jakarta.annotation.PreDestroy
  void shutdown() throws InterruptedException {
    writer.shutdown();
    writer.awaitTermination(5, TimeUnit.SECONDS);
  }

  /** 응답 경로 밖에서 단일 작업자가 본다(패치 공지와 같음). 스위치가 꺼져 있으면 아무것도 하지 않는다. */
  @Override
  public void observed(HomeCache.NewsSnapshot snapshot) {
    if (!policy.enabled()) return;
    writer.execute(
        () -> {
          // 감시 로그 줄이 어디서 왔는지(홈 소식 관찰자) 남긴다. 안전 확인 작업은 official-watch로 따로 남긴다.
          org.slf4j.MDC.put("entryPoint", "official-watch-observer");
          try {
            observe(snapshot.news(), snapshot.fetchedAt());
          } finally {
            org.slf4j.MDC.remove("entryPoint");
          }
        });
  }

  /** 받은 목록에서 처음 보는 공지·이벤트를 쌓고 알린다. 저장 실패는 다음 관측에 다시 한다(기록하지 않았으므로 그때 알린다). */
  public Result observe(NewsFeed feed, Instant seenAt) {
    if (!policy.enabled()) return Result.NONE;
    try {
      var result = notices(feed.notices(), seenAt).plus(events(feed.events(), seenAt));
      lastSuccess.set(clock.instant().getEpochSecond());
      return result;
    } catch (DataAccessException | TransactionException exception) {
      registry.counter("loakraken.official_watch.run", "outcome", "failed").increment();
      log.warn(
          "event=official_watch_failed 공식 소식 감시를 저장하지 못했습니다. 다음 소식 갱신 때 다시 합니다. exceptionType={}",
          exception.getClass().getSimpleName());
      return Result.NONE;
    }
  }

  /** baseline: 첫 관측이라 기준만 쌓았는지. alerts: 이번에 낸 알림 수(종류마다 하나씩 셈). */
  public record Result(int newItems, int alerts, boolean baseline, int skipped) {
    static final Result NONE = new Result(0, 0, false, 0);

    Result plus(Result other) {
      return new Result(
          newItems + other.newItems,
          alerts + other.alerts,
          baseline || other.baseline,
          skipped + other.skipped);
    }
  }

  private Result notices(List<NewsFeed.Notice> notices, Instant seenAt) {
    // 빈 목록은 공식 응답 이상으로 보고 아무것도 하지 않는다(받은 것 없이 기준을 만들지 않음).
    if (notices.isEmpty()) return Result.NONE;
    var rows = new ArrayList<OfficialWatchPort.NoticeRow>();
    int skipped = 0;
    for (var notice : notices) {
      var id = notice == null ? null : PatchNotice.noticeId(notice.url());
      if (id == null || notice.title() == null || notice.title().isBlank()) {
        skipped++;
        continue;
      }
      rows.add(
          new OfficialWatchPort.NoticeRow(
              id,
              title(notice.title()),
              notice.category() == null ? null : notice.category().name(),
              notice.publishedAt(),
              kinds(notice).stream().map(Kind::name).toList()));
    }
    if (skipped > 0) registry.counter("loakraken.official_watch.skipped").increment(skipped);
    boolean baseline = store.noticesEmpty();
    var inserted = store.insertNotices(rows, seenAt);
    if (baseline) {
      log.info("event=official_watch_baseline target=notices count={}", inserted.size());
      return new Result(inserted.size(), 0, true, skipped);
    }
    int alerts = 0;
    var fresh = LocalDateTime.now(clock.withZone(KST)).minusDays(policy.freshDays());
    for (var row : inserted) {
      // 오래전 게시된 공지(스위치를 다시 켰을 때 등)는 기록만 하고 알리지 않는다.
      if (row.publishedAt() != null && row.publishedAt().isBefore(fresh)) continue;
      for (var kind : row.kinds()) {
        alert(Kind.valueOf(kind), "noticeId=" + row.noticeId(), row.title(), row.publishedAt());
        alerts++;
      }
    }
    return new Result(inserted.size(), alerts, false, skipped);
  }

  private Result events(List<NewsFeed.Event> events, Instant seenAt) {
    if (events.isEmpty()) return Result.NONE;
    var rows = new ArrayList<OfficialWatchPort.EventRow>();
    int skipped = 0;
    for (var event : events) {
      if (event == null || event.title() == null || event.title().isBlank()) {
        skipped++;
        continue;
      }
      var url = NewsFeed.officialUrl(event.url());
      var key = url != null ? url : title(event.title()) + "|" + event.startAt();
      rows.add(
          new OfficialWatchPort.EventRow(
              eventKey(key),
              title(event.title()),
              event.startAt(),
              event.endAt(),
              event.rewardAt()));
    }
    if (skipped > 0) registry.counter("loakraken.official_watch.skipped").increment(skipped);
    boolean baseline = store.eventsEmpty();
    var inserted = store.insertEvents(rows, seenAt);
    int alerts = 0;
    if (baseline) log.info("event=official_watch_baseline target=events count={}", inserted.size());
    else
      for (var row : inserted) {
        if (row.startAt() != null
            && row.startAt()
                .isBefore(LocalDateTime.now(clock.withZone(KST)).minusDays(policy.freshDays())))
          continue;
        alert(Kind.EVENT_NEW, "endAt=" + row.endAt(), row.title(), row.startAt());
        alerts++;
      }
    // 끝나기 직전 알림(첫 관측에도: 지금 목록 기준이라 새로 만든 알림이 아님).
    var now = LocalDateTime.now(clock.withZone(KST));
    for (var row :
        store.markEnding(now, now.plus(Duration.ofHours(policy.endingWithinHours())), seenAt)) {
      alert(Kind.EVENT_ENDING, "endAt=" + row.endAt(), row.title(), row.startAt());
      alerts++;
    }
    return new Result(inserted.size(), alerts, baseline, skipped);
  }

  /** 공지 하나에 맞는 종류(늘 NOTICE를 포함한다). */
  List<Kind> kinds(NewsFeed.Notice notice) {
    var kinds = new LinkedHashSet<Kind>();
    kinds.add(Kind.NOTICE);
    var title = notice.title();
    if (policy.part2Keywords().stream().anyMatch(title::contains)) kinds.add(Kind.PART2);
    if (policy.updateKeywords().stream().anyMatch(title::contains)) kinds.add(Kind.UPDATE);
    if (notice.category() == NewsFeed.Category.SHOP
        || policy.shopKeywords().stream().anyMatch(title::contains)) kinds.add(Kind.SHOP);
    if (notice.category() == NewsFeed.Category.MAINTENANCE) kinds.add(Kind.MAINTENANCE);
    return List.copyOf(kinds);
  }

  private void alert(Kind kind, String ref, String title, LocalDateTime at) {
    registry.counter("loakraken.official_watch.new", "kind", kind.name()).increment();
    // 공식 공개 제목이라 개인정보가 없다. 줄바꿈 등 제어 문자는 지워 로그 한 줄을 지킨다.
    log.info(
        "event=official_watch_new kind={} {} at={} title=\"{}\"", kind, ref, at, oneLine(title));
  }

  static String title(String value) {
    var stripped = oneLine(value).strip();
    // 코드 포인트로 자른다(UTF-16 단위로 자르면 짝 잃은 서로게이트가 남을 수 있음, 코드 리뷰 #1285).
    if (stripped.codePointCount(0, stripped.length()) <= TITLE_MAX) return stripped;
    return stripped.substring(0, stripped.offsetByCodePoints(0, TITLE_MAX));
  }

  /** 이벤트 키 열 길이(VARCHAR(512)). Postgres 글자 수 = 코드 포인트 수. */
  static final int EVENT_KEY_MAX = 512;

  /**
   * 이벤트 키를 열 길이에 맞춰 코드 포인트로 자른다(보안 #1285 지적). UTF-16 단위로 자르면 이모지 제목의 '|시작 시각'이 잘려 다른 이벤트가 같은 키가
   * 되거나, 서로게이트 쌍 가운데가 잘린다.
   */
  static String eventKey(String key) {
    if (key.codePointCount(0, key.length()) <= EVENT_KEY_MAX) return key;
    return key.substring(0, key.offsetByCodePoints(0, EVENT_KEY_MAX));
  }

  static String oneLine(String value) {
    return value == null ? "" : value.replaceAll("\\p{Cntrl}", " ").replace("\"", "'");
  }
}
