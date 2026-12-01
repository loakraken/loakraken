package com.loakraken.stats.application;

import com.loakraken.stats.domain.StatsConditions;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import org.springframework.stereotype.Service;

/**
 * 랭킹·통계 일별 스냅숏(일일 배치 ②, PM 총괄 12-02): 순위 변화(▲▼)와 직업 비율 추이용으로 하루 한 번 랭킹 기본 조건의 순위와 직업별 인원을 저장한다. 우리
 * 표만 읽는다(공식 호출 없음). 날짜는 KST. 순위 35일·직업 비율 365일 보관.
 *
 * <p>만들기는 03:00~05:00(KST) 안에서만 한다. 놓친 날은 비워 둔다(지난 날 순위는 지금 표로 다시 만들 수 없음 — 채우지 않음).
 */
@Service
public class DailySnapshotService {
  public static final ZoneId KST = ZoneId.of("Asia/Seoul");
  public static final int KEEP_RANK_DAYS = 35;
  public static final int KEEP_SHARE_DAYS = 365;
  static final LocalTime WINDOW_START = LocalTime.of(3, 0);
  static final LocalTime WINDOW_END = LocalTime.of(5, 0);

  private final DailySnapshotPort snapshots;
  private final Clock clock;

  public DailySnapshotService(DailySnapshotPort snapshots, Clock clock) {
    this.snapshots = snapshots;
    this.clock = clock;
  }

  public LocalDate today() {
    return LocalDate.now(clock.withZone(KST));
  }

  /** 오늘(KST) 두 종류가 지금 처리정지 목록 값으로 있으면 true. */
  public boolean builtToday() {
    return snapshots.built(today());
  }

  /** 지금이 만들기 창(03:00 이상 05:00 미만, KST) 안이면 true. */
  public boolean inWindow() {
    var now = LocalTime.now(clock.withZone(KST));
    return !now.isBefore(WINDOW_START) && now.isBefore(WINDOW_END);
  }

  /** 오늘 스냅숏을 만든다(같은 날짜면 바꿔 씀). 창 밖이면 만들지 않고 null. */
  public DailySnapshotPort.Built build() {
    if (!inWindow()) return null;
    var now = clock.instant();
    var today = today();
    var conditions = StatsConditions.defaults();
    var built =
        snapshots.build(
            today,
            now,
            conditions,
            conditions.since(now),
            // 오늘을 넣어 순위 35개·직업 비율 365개 날짜를 남긴다.
            today.minusDays(KEEP_RANK_DAYS - 1),
            today.minusDays(KEEP_SHARE_DAYS - 1));
    // 만들기는 시작 때 스냅숏을 본다. 그 사이 처리정지 목록에 든 캐릭터의 줄은 커밋 바로 뒤 여기서 지운다(보안 12-02).
    var after = snapshots.applyExclusion();
    return new DailySnapshotPort.Built(
        built.rankRows(),
        built.shareRows(),
        new DailySnapshotPort.Purged(
            built.purged().rankRows() + after.rankRows(),
            built.purged().shareDays() + after.shareDays()));
  }

  /** 처리정지 목록 반영(주기마다, 창과 상관없이). */
  public DailySnapshotPort.Purged applyExclusion() {
    return snapshots.applyExclusion();
  }
}
