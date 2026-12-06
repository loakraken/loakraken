package com.loakraken.home.application;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/** 공식 소식 감시 저장소(official_notice_watch·official_event_watch). 번호·제목·날짜만 둔다. */
public interface OfficialWatchPort {
  /** 감시할 공지 한 줄. kinds는 맞은 감시 종류 이름(쉼표로 저장). */
  record NoticeRow(
      long noticeId,
      String title,
      String officialType,
      LocalDateTime publishedAt,
      List<String> kinds) {}

  record EventRow(
      String eventKey,
      String title,
      LocalDateTime startAt,
      LocalDateTime endAt,
      LocalDateTime rewardAt) {}

  /** 공지 표가 비어 있으면 true(처음 실행: 기준만 쌓고 알리지 않음). */
  boolean noticesEmpty();

  boolean eventsEmpty();

  /** 새로 넣은 줄만 준다(이미 있으면 넣지 않음, 여러 인스턴스가 같은 공지를 봐도 한 줄·한 번). */
  List<NoticeRow> insertNotices(List<NoticeRow> rows, Instant seenAt);

  List<EventRow> insertEvents(List<EventRow> rows, Instant seenAt);

  /** 끝 시각이 (from, until] 안이고 아직 끝 알림을 내지 않은 이벤트에 알림 시각을 적고 그 줄을 준다(한 번만). 시각은 KST 지역 시각. */
  List<EventRow> markEnding(LocalDateTime from, LocalDateTime until, Instant alertedAt);

  /** before보다 먼저 처음 본 줄을 두 표에서 지운다. 지운 줄 수. */
  int purge(Instant before);
}
