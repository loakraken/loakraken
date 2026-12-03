package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.home.application.OfficialWatchPort;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 공식 소식 감시 저장소(V36): 같은 공지·이벤트를 두 번 넣어도 새로 든 줄은 한 번만 돌려준다(여러 인스턴스가 같은 목록을 봐도 알림 한 번). 끝 알림은 한 번만
 * 적히고, 보관 기간이 지난 줄은 지운다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class OfficialWatchIntegrationTest {
  @Autowired OfficialWatchPort store;
  @Autowired JdbcClient jdbc;

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM official_notice_watch").update();
    jdbc.sql("DELETE FROM official_event_watch").update();
  }

  @Test
  void 같은_공지와_이벤트는_한_번만_새로_든다() {
    var now = Instant.parse("2026-12-02T03:00:00Z");
    var kst = LocalDateTime.of(2026, 12, 2, 12, 0);
    assertThat(store.noticesEmpty()).isTrue();
    var notice =
        new OfficialWatchPort.NoticeRow(
            9001, "2부 업데이트 안내", "NOTICE", kst.minusHours(1), List.of("NOTICE", "PART2"));
    assertThat(store.insertNotices(List.of(notice), now)).hasSize(1);
    assertThat(store.insertNotices(List.of(notice), now)).isEmpty();
    assertThat(store.noticesEmpty()).isFalse();
    var saved =
        jdbc.sql("SELECT kinds FROM official_notice_watch WHERE notice_id = 9001")
            .query(String.class)
            .single();
    assertThat(saved).isEqualTo("NOTICE,PART2");

    var event =
        new OfficialWatchPort.EventRow(
            "https://lostark.game.onstove.com/News/Event/Views/1",
            "겨울 이벤트",
            kst.minusDays(3),
            kst.plusHours(20),
            null);
    assertThat(store.insertEvents(List.of(event), now)).hasSize(1);
    assertThat(store.insertEvents(List.of(event), now)).isEmpty();
    // 끝 알림은 한 번만(48시간 안).
    assertThat(store.markEnding(kst, kst.plusHours(48), now)).hasSize(1);
    assertThat(store.markEnding(kst, kst.plusHours(48), now)).isEmpty();
  }

  @Test
  void 보관_기간이_지난_줄은_지운다() {
    var now = Instant.parse("2026-12-02T03:00:00Z");
    var kst = LocalDateTime.of(2026, 12, 2, 12, 0);
    store.insertNotices(
        List.of(new OfficialWatchPort.NoticeRow(1, "오래된 공지", null, kst, List.of("NOTICE"))),
        now.minus(401, ChronoUnit.DAYS));
    store.insertNotices(
        List.of(new OfficialWatchPort.NoticeRow(2, "최근 공지", null, kst, List.of("NOTICE"))), now);
    // 오래전에 처음 봤지만 지금도 목록에 있는 공지(고정 공지 등)는 마지막으로 본 시각이 갱신돼 남는다(코드 리뷰 #1285 P3). 다시 넣어도 새로 든
    // 것이 아니다.
    var pinned = new OfficialWatchPort.NoticeRow(3, "고정 공지", null, kst, List.of("NOTICE"));
    assertThat(store.insertNotices(List.of(pinned), now.minus(450, ChronoUnit.DAYS))).hasSize(1);
    assertThat(store.insertNotices(List.of(pinned), now)).isEmpty();
    assertThat(store.purge(now.minus(400, ChronoUnit.DAYS))).isEqualTo(1);
    assertThat(
            jdbc.sql("SELECT notice_id FROM official_notice_watch ORDER BY notice_id")
                .query(Long.class)
                .list())
        .containsExactly(2L, 3L);
  }
}
