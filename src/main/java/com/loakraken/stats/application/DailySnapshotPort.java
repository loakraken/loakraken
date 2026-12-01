package com.loakraken.stats.application;

import com.loakraken.stats.domain.StatsConditions;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 랭킹·통계 일별 스냅숏 저장소(일일 배치 ②): ranking_daily·class_share_daily·stats_daily_run. 날짜는 KST 날짜다. 만든 날짜는
 * stats_daily_run에 종류마다 한 줄이 지금 처리정지 목록 값으로 있어야 읽는다.
 */
public interface DailySnapshotPort {
  /** date의 두 종류(RANK·CLASS_SHARE)가 지금 처리정지 목록 값으로 모두 있으면 true. */
  boolean built(LocalDate date);

  /**
   * date 스냅숏을 한 트랜잭션에서 만든다(같은 날짜면 바꿔 씀). 먼저 처리정지 목록 변경을 반영하고({@link #applyExclusion}과 같음), 보관 기간이
   * 지난 날짜를 지운다. 순위는 /rankings와 같은 모집단·순위 식으로 센다.
   */
  Built build(
      LocalDate date,
      Instant builtAt,
      StatsConditions conditions,
      Instant since,
      LocalDate keepRanksFrom,
      LocalDate keepSharesFrom);

  /**
   * 처리정지 목록이 바뀌었으면 반영한다. 순위는 목록 캐릭터의 줄만 지우고 나머지 날짜는 그대로 둔다. 직업 비율(집계)은 지난 목록으로 만든 날짜를 지운다(한 캐릭터 몫만
   * 뺄 수 없음). 바뀐 것이 없으면 둘 다 0.
   */
  Purged applyExclusion();

  /** rankRows = 넣은 순위 줄 수(두 지표 합), shareRows = 넣은 직업 비율 줄 수, purged = 처리정지 목록 반영으로 지운 것. */
  record Built(long rankRows, long shareRows, Purged purged) {}

  /** rankRows = 지운 순위 줄 수, shareDays = 지운 직업 비율 날짜 수. */
  record Purged(long rankRows, int shareDays) {
    public boolean any() {
      return rankRows > 0 || shareDays > 0;
    }
  }
}
