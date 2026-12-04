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

  // ---- 읽기(v0.3.20, PM 총괄 12-02). 날짜는 그 종류가 지금 처리정지 목록 값으로 만들어졌을 때만 쓴다(built 규칙, 코드 리뷰 #1281).
  // ----

  /** date의 RANK가 지금 처리정지 목록 값으로 있으면 true. */
  boolean rankBuilt(LocalDate date);

  /**
   * date·metric의 순위. column은 rank_all·rank_server·rank_class 가운데 하나(호출하는 쪽이 고정 값으로 준다). ids에 없는
   * 캐릭터는 빠진다.
   */
  java.util.Map<java.util.UUID, Long> ranks(
      LocalDate date, String metric, String column, java.util.Collection<java.util.UUID> ids);

  /** from 이후(포함) CLASS_SHARE 날짜를 날짜순으로(지금 처리정지 목록 값으로 만든 날짜만). */
  java.util.List<ShareDay> shares(LocalDate from, int era);

  /** 두 종류가 모두 지금 처리정지 목록 값으로 있는 날짜(최신순, limit개까지). */
  java.util.List<BuiltDay> builtDays(int limit);

  /**
   * 캐릭터 한 명의 날짜별 순위(from 이후 포함, 날짜순). 이름·서버가 같은 캐릭터 행이고, 지금 처리정지 목록(public_exclusion, 서버를 비운 항목은 모든
   * 서버)에 없을 때만 준다 — 목록은 이 질의에서 바로 본다(지우기 작업을 기다리지 않음, 보안 12-03 조건 1). 날짜는 RANK가 지금 처리정지 목록 값으로 만든
   * 날만이다. 모르는 캐릭터·처리정지 캐릭터·줄이 없는 캐릭터는 모두 빈 목록이다.
   */
  java.util.List<RankPoint> rankHistory(
      String characterName, String serverName, String metric, LocalDate from, int era);

  /** 하루의 전체·서버 안·직업 안 순위(/rankings 기본 보기와 같은 RANK). */
  record RankPoint(LocalDate date, long rankAll, long rankServer, long rankClass) {}

  /** 직업 칸 하나. 1~4명 칸은 null(저장 그대로). */
  record ShareRow(String className, Long characters, Long dealers, Long supports) {}

  /** population = 그날 저장한 칸의 합(보안 F1). */
  record ShareDay(LocalDate date, long population, java.util.List<ShareRow> rows) {}

  record BuiltDay(LocalDate date, Instant builtAt, long population) {}

  /** rankRows = 넣은 순위 줄 수(두 지표 합), shareRows = 넣은 직업 비율 줄 수, purged = 처리정지 목록 반영으로 지운 것. */
  record Built(long rankRows, long shareRows, Purged purged) {}

  /** rankRows = 지운 순위 줄 수, shareDays = 지운 직업 비율 날짜 수. */
  record Purged(long rankRows, int shareDays) {
    public boolean any() {
      return rankRows > 0 || shareDays > 0;
    }
  }
}
