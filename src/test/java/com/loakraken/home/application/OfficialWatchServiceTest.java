package com.loakraken.home.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.home.domain.NewsFeed;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 공식 소식 감시(일일 배치 ③): 첫 관측은 기준만, 그 뒤 처음 보는 공지마다 NOTICE와 맞는 종류(PART2·SHOP·MAINTENANCE)를 한 번씩 알린다. 본
 * 것은 다시 알리지 않는다. 이벤트는 새로 들면 EVENT_NEW, 끝이 48시간 안이면 EVENT_ENDING 한 번. 스위치가 꺼져 있으면 아무것도 하지 않는다.
 */
class OfficialWatchServiceTest {
  // 2026-12-02 12:00 KST
  private static final Instant NOW = Instant.parse("2026-12-02T03:00:00Z");
  private static final LocalDateTime NOW_KST = LocalDateTime.of(2026, 12, 2, 12, 0);
  private final FakeStore store = new FakeStore();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

  private OfficialWatchService service(boolean enabled) {
    var policy =
        new OfficialWatchPolicy(
            enabled,
            List.of("2부", "개편", "쇼케이스", "LOA ON"),
            List.of("업데이트 내역", "업데이트 안내"),
            List.of("상점", "패키지", "로아샵", "상품"),
            40,
            48,
            400,
            7);
    return new OfficialWatchService(store, policy, Clock.fixed(NOW, ZoneOffset.UTC), registry);
  }

  private static NewsFeed.Notice notice(long id, String title, NewsFeed.Category category) {
    return new NewsFeed.Notice(
        title,
        category,
        NOW_KST.minusHours(1),
        "https://lostark.game.onstove.com/News/Notice/Views/" + id);
  }

  private static NewsFeed.Event event(String id, String title, LocalDateTime endAt) {
    return new NewsFeed.Event(
        title,
        null,
        NOW_KST.minusDays(6),
        endAt,
        endAt == null ? null : endAt.plusDays(7),
        "https://lostark.game.onstove.com/News/Event/Views/" + id);
  }

  private double count(String kind) {
    var counter = registry.find("loakraken.official_watch.new").tag("kind", kind).counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void 첫_관측은_기준만_쌓고_그_뒤_새_공지만_종류마다_한_번_알린다() {
    var service = service(true);
    var first = new NewsFeed(List.of(notice(1, "점검 안내", NewsFeed.Category.MAINTENANCE)), List.of());
    var baseline = service.observe(first, NOW);
    assertThat(baseline.baseline()).isTrue();
    assertThat(baseline.alerts()).isZero();
    assertThat(count("NOTICE")).isZero();

    var next =
        new NewsFeed(
            List.of(
                notice(1, "점검 안내", NewsFeed.Category.MAINTENANCE),
                notice(2, "2부 업데이트 내역 안내", NewsFeed.Category.NOTICE),
                notice(3, "로아샵 신규 상품 안내", NewsFeed.Category.NOTICE),
                notice(4, "12월 4일(목) 정기 점검 안내", NewsFeed.Category.MAINTENANCE),
                notice(5, "이벤트 당첨자 안내", NewsFeed.Category.EVENT),
                notice(6, "아바타 판매", NewsFeed.Category.SHOP)),
            List.of());
    var result = service.observe(next, NOW);
    assertThat(result.baseline()).isFalse();
    assertThat(result.newItems()).isEqualTo(5);
    // 새 공지 5건은 모두 NOTICE, 그 가운데 PART2 1·UPDATE 1·SHOP 2(제목 말 1, 상점 분류 1)·MAINTENANCE 1.
    assertThat(count("NOTICE")).isEqualTo(5);
    assertThat(count("PART2")).isEqualTo(1);
    assertThat(count("UPDATE")).isEqualTo(1);
    assertThat(count("SHOP")).isEqualTo(2);
    assertThat(count("MAINTENANCE")).isEqualTo(1);
    assertThat(store.notices.get(2L).kinds()).containsExactly("NOTICE", "PART2", "UPDATE");

    // 같은 목록을 다시 보면 알리지 않는다(다른 인스턴스·안전 확인이 같은 목록을 봐도 한 번).
    assertThat(service.observe(next, NOW).alerts()).isZero();
    assertThat(count("NOTICE")).isEqualTo(5);
  }

  @Test
  void PART2_말은_설정_목록_전부를_보고_정기_업데이트는_UPDATE다() {
    var service = service(true);
    for (var title : List.of("2부 안내", "개편 안내", "쇼케이스 일정", "LOA ON 2026 안내"))
      assertThat(service.kinds(notice(9, title, NewsFeed.Category.NOTICE)))
          .as(title)
          .contains(OfficialWatchService.Kind.PART2);
    // 정기 업데이트 내역은 UPDATE만(경보 대상 PART2가 아님, PM 총괄 12-02).
    for (var title : List.of("12월 3일 업데이트 내역 안내", "업데이트 안내"))
      assertThat(service.kinds(notice(9, title, NewsFeed.Category.NOTICE)))
          .as(title)
          .containsExactly(OfficialWatchService.Kind.NOTICE, OfficialWatchService.Kind.UPDATE);
    assertThat(service.kinds(notice(9, "서버 점검 완료", NewsFeed.Category.NOTICE)))
        .containsExactly(OfficialWatchService.Kind.NOTICE);
  }

  @Test
  void 번호가_없는_공지는_빼고_세며_빈_목록은_아무것도_하지_않는다() {
    var service = service(true);
    service.observe(
        new NewsFeed(List.of(notice(1, "공지", NewsFeed.Category.NOTICE)), List.of()), NOW);
    var outside =
        new NewsFeed.Notice("외부 글", NewsFeed.Category.NOTICE, NOW_KST, "https://example.invalid/1");
    var result =
        service.observe(
            new NewsFeed(List.of(outside, notice(2, "새 공지", NewsFeed.Category.NOTICE)), List.of()),
            NOW);
    assertThat(result.skipped()).isEqualTo(1);
    assertThat(result.newItems()).isEqualTo(1);
    assertThat(registry.counter("loakraken.official_watch.skipped").count()).isEqualTo(1);

    // 빈 목록(공식 응답 이상)은 기준도 알림도 만들지 않는다.
    var empty = new OfficialWatchService(store, policyEnabled(), Clock.systemUTC(), registry);
    store.notices.clear();
    assertThat(empty.observe(new NewsFeed(List.of(), List.of()), NOW).newItems()).isZero();
    assertThat(store.notices).isEmpty();
  }

  private static OfficialWatchPolicy policyEnabled() {
    return new OfficialWatchPolicy(true, List.of("2부"), List.of(), List.of("상점"), 40, 48, 400, 7);
  }

  @Test
  void 이벤트는_새로_들면_알리고_끝이_48시간_안이면_한_번_알린다() {
    var service = service(true);
    service.observe(
        new NewsFeed(List.of(), List.of(event("1", "겨울 이벤트", NOW_KST.plusDays(10)))), NOW);
    assertThat(count("EVENT_NEW")).isZero();

    var feed =
        new NewsFeed(
            List.of(),
            List.of(
                event("1", "겨울 이벤트", NOW_KST.plusDays(10)),
                event("2", "로아샵 특가 이벤트", NOW_KST.plusHours(30)),
                event("3", "지난 이벤트", NOW_KST.minusHours(1))));
    service.observe(feed, NOW);
    assertThat(count("EVENT_NEW")).isEqualTo(2);
    // 30시간 뒤 끝나는 이벤트만(이미 끝난 것·10일 뒤는 아님).
    assertThat(count("EVENT_ENDING")).isEqualTo(1);
    service.observe(feed, NOW);
    assertThat(count("EVENT_ENDING")).isEqualTo(1);
  }

  @Test
  void 스위치가_꺼져_있으면_아무것도_하지_않는다() {
    var service = service(false);
    var feed = new NewsFeed(List.of(notice(1, "2부 안내", NewsFeed.Category.NOTICE)), List.of());
    assertThat(service.observe(feed, NOW).newItems()).isZero();
    service.observed(new HomeCache.NewsSnapshot(NOW, feed));
    assertThat(store.notices).isEmpty();
  }

  @Test
  void 제목은_한_줄로_줄이고_256자에서_자른다() {
    assertThat(OfficialWatchService.title("가\n나\t다 \"인용\"")).isEqualTo("가 나 다 '인용'");
    assertThat(OfficialWatchService.title("가".repeat(300))).hasSize(256);
    // 서로게이트 쌍(이모지)은 코드 포인트로 잘라 짝을 잃지 않는다.
    var emoji = OfficialWatchService.title("\uD83D\uDE00".repeat(300));
    assertThat(emoji.codePointCount(0, emoji.length())).isEqualTo(256);
    assertThat(Character.isHighSurrogate(emoji.charAt(emoji.length() - 1))).isFalse();
  }

  /**
   * 보안 #1285 지적(12-03): 이벤트 키는 열 길이(VARCHAR(512), 글자 = 코드 포인트)에 맞춰 코드 포인트로 자른다. UTF-16 단위로 512에서
   * 자르면 이모지 제목(256글자 = 512단위)의 '|시작 시각'이 잘려 나가 시작이 다른 두 이벤트가 같은 키가 되고, 주소에 이모지가 있으면 짝 잃은 서로게이트가
   * 남는다.
   */
  @Test
  void 이벤트_키는_코드_포인트로_잘라_시작이_다른_같은_제목을_가르고_짝을_잃지_않는다() {
    var service = service(true);
    var title = "😀".repeat(300);
    var first =
        new NewsFeed.Event(title, null, NOW_KST.minusDays(1), NOW_KST.plusDays(10), null, null);
    var second =
        new NewsFeed.Event(title, null, NOW_KST.minusDays(2), NOW_KST.plusDays(10), null, null);
    var url =
        new NewsFeed.Event(
            "주소 이벤트",
            null,
            NOW_KST.minusDays(1),
            NOW_KST.plusDays(10),
            null,
            "https://lostark.game.onstove.com/News/Event/Views/a" + "😀".repeat(600));
    service.observe(new NewsFeed(List.of(), List.of(first, second, url)), NOW);
    assertThat(store.events).hasSize(3);
    for (var key : store.events.keySet()) {
      assertThat(key.codePointCount(0, key.length())).isLessThanOrEqualTo(512);
      assertThat(Character.isHighSurrogate(key.charAt(key.length() - 1))).as(key).isFalse();
    }
  }

  /**
   * 코드 리뷰 #1285 P3: 게시가 7일보다 오래된 공지·시작이 7일보다 오래된 이벤트는 처음 봐도 기록만 하고 알리지 않는다(스위치를 다시 켰을 때 쏟아지지 않게).
   */
  @Test
  void 오래된_공지와_이벤트는_처음_봐도_알리지_않는다() {
    var service = service(true);
    service.observe(
        new NewsFeed(
            List.of(notice(1, "기준", NewsFeed.Category.NOTICE)),
            List.of(event("1", "기준 이벤트", NOW_KST.plusDays(30)))),
        NOW);
    var old =
        new NewsFeed.Notice(
            "2부 오래된 안내",
            NewsFeed.Category.NOTICE,
            NOW_KST.minusDays(8),
            "https://lostark.game.onstove.com/News/Notice/Views/2");
    var oldEvent =
        new NewsFeed.Event(
            "오래된 이벤트",
            null,
            NOW_KST.minusDays(20),
            NOW_KST.plusDays(30),
            null,
            "https://lostark.game.onstove.com/News/Event/Views/2");
    var result =
        service.observe(
            new NewsFeed(
                List.of(notice(1, "기준", NewsFeed.Category.NOTICE), old),
                List.of(event("1", "기준 이벤트", NOW_KST.plusDays(30)), oldEvent)),
            NOW);
    assertThat(result.newItems()).isEqualTo(2);
    assertThat(result.alerts()).isZero();
    assertThat(count("PART2")).isZero();
    assertThat(count("EVENT_NEW")).isZero();
    assertThat(store.notices).containsKey(2L);
  }

  /** 넣은 것만 돌려주는 메모리 저장소(ON CONFLICT DO NOTHING과 같은 동작). */
  static final class FakeStore implements OfficialWatchPort {
    final Map<Long, NoticeRow> notices = new LinkedHashMap<>();
    final Map<String, EventRow> events = new LinkedHashMap<>();
    final Map<String, Boolean> endAlerted = new LinkedHashMap<>();

    @Override
    public boolean noticesEmpty() {
      return notices.isEmpty();
    }

    @Override
    public boolean eventsEmpty() {
      return events.isEmpty();
    }

    @Override
    public List<NoticeRow> insertNotices(List<NoticeRow> rows, Instant seenAt) {
      var inserted = new ArrayList<NoticeRow>();
      for (var row : rows) if (notices.putIfAbsent(row.noticeId(), row) == null) inserted.add(row);
      return inserted;
    }

    @Override
    public List<EventRow> insertEvents(List<EventRow> rows, Instant seenAt) {
      var inserted = new ArrayList<EventRow>();
      for (var row : rows) if (events.putIfAbsent(row.eventKey(), row) == null) inserted.add(row);
      return inserted;
    }

    @Override
    public List<EventRow> markEnding(LocalDateTime from, LocalDateTime until, Instant alertedAt) {
      var marked = new ArrayList<EventRow>();
      for (var row : events.values())
        if (row.endAt() != null
            && row.endAt().isAfter(from)
            && !row.endAt().isAfter(until)
            && endAlerted.putIfAbsent(row.eventKey(), true) == null) marked.add(row);
      return marked;
    }

    @Override
    public int purge(Instant before) {
      return 0;
    }
  }
}
