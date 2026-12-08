package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.loakraken.common.gamedata.GameEra;
import com.loakraken.stats.application.StatsPort;
import com.loakraken.stats.application.StatsQueryService;
import com.loakraken.stats.application.StatsQueryService.RankEntry;
import com.loakraken.stats.application.StatsQueryService.Scope;
import com.loakraken.stats.domain.StatsConditions;
import com.loakraken.stats.domain.StatsRules;
import com.loakraken.stats.domain.StatsRules.Metric;
import com.loakraken.stats.domain.StatsRules.SampleStatus;
import com.loakraken.stats.domain.StatsRules.Tier;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 캐릭터 순위 첫 요청의 문장 묶기(PM 총괄 12-07). 지표마다 전체·서버·직업·서버 내 직업 칸의 standing과 다음 티어 경계를 칸마다 따로 읽지 않고 각각 한
 * 문장으로 읽는다. 값은 칸마다 따로 읽을 때(칸 조건의 standing·nthHighest)와 자릿수까지 같다: 동률, 처리정지 목록(모든 서버·한 서버), 다른 시기
 * 캐릭터, 전투력 없는 캐릭터, 원정대 대표, 여러 필터를 넣은 표본에서 본다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class CharacterRankBatchIntegrationTest {
  private static final String P = "묶음순위";
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired StatsQueryService service;
  @Autowired Clock clock;
  @Autowired GameEra era;
  @MockitoSpyBean StatsPort stats;

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM public_exclusion WHERE character_name LIKE :p")
        .param("p", P + "%")
        .update();
    jdbc.sql("DELETE FROM characters WHERE character_name LIKE :p").param("p", P + "%").update();
    flush("stats:v1:*");
  }

  @Test
  void 첫_요청은_칸마다_standing과_티어_경계를_따로_읽지_않는다() {
    표본();
    var name = targets().get(3);
    clearInvocations(stats);
    var result = service.characterRank(name, StatsConditions.defaults());
    assertThat(result.included()).isTrue();
    assertThat(result.entries()).hasSize(8);
    verify(stats, never()).standing(any(), any(), any(), any());
    verify(stats, never()).nthHighest(any(), any(), any(), anyLong());
    // 순위 캐시 열쇠·저장(2)과 경계 캐시 열쇠·저장(2). 칸마다 읽으면 경계마다 2번씩 더 읽었다.
    verify(stats, atMost(4)).exclusionRevision();
  }

  @Test
  void 묶어_읽은_순위는_칸마다_따로_읽은_값과_자릿수까지_같다() {
    표본();
    int compared = 0;
    for (var name : targets()) {
      var target = stats.target(name).orElseThrow();
      var otherServer = target.serverName().equals(P + "서버0") ? P + "서버1" : P + "서버0";
      var otherClass = target.className().equals(P + "직업0") ? P + "직업1" : P + "직업0";
      for (var conditions :
          List.of(
              // 직업 여러 개(랭킹 직업군 필터): 전체·서버 칸은 직업군을 지키고 직업 칸은 그 직업 하나로 센다(코드 리뷰 #1371 P3).
              StatsConditions.defaults()
                  .withClassNames(List.of(target.className(), otherClass, P + "직업2")),
              conditions(target.serverName(), null, null, 30, null, null, null, false)
                  .withClassNames(List.of(target.className(), otherClass)),
              StatsConditions.defaults(),
              conditions(null, null, null, 30, null, null, null, true),
              conditions(null, StatsRules.Role.SUPPORT, null, 30, null, null, null, false),
              conditions(null, null, null, 7, null, null, null, false),
              conditions(null, null, null, 90, "1650", "1660", null, false),
              conditions(null, null, null, 30, null, null, "2000", false),
              conditions(target.serverName(), null, null, 30, null, null, null, false),
              conditions(null, null, target.className(), 30, null, null, null, true),
              conditions(
                  target.serverName(), null, target.className(), 30, null, null, null, false),
              conditions(otherServer, null, null, 30, null, null, null, false))) {
        flush("stats:v1:*");
        var since = conditions.since(clock.instant());
        var cold = service.characterRank(name, conditions).entries();
        var expected = expected(target, conditions, since);
        assertThat(cold).as("%s %s", name, conditions).isEqualTo(expected);
        // 경계만 캐시에 있는 두 번째 요청(순위 캐시만 지움)도 같다.
        flush("stats:v1:rank:*");
        assertThat(service.characterRank(name, conditions).entries())
            .as("%s %s cached boundaries", name, conditions)
            .isEqualTo(expected);
        if (!expected.isEmpty()) compared++;
      }
    }
    // 대부분의 (캐릭터·조건)이 순위 칸을 낸다(빈 결과만 견주지 않음).
    assertThat(compared).isGreaterThan(40);
  }

  /** 칸마다 따로 읽던 방법(칸 조건의 standing·nthHighest)으로 낸 순위 칸. */
  private List<RankEntry> expected(
      StatsPort.Target target, StatsConditions conditions, Instant since) {
    var entries = new ArrayList<RankEntry>();
    if (!stats.contains(conditions, since, target)) return entries;
    var server = target.serverName();
    var className = target.className();
    for (var metric : Metric.values()) {
      var value = metric == Metric.COMBAT_POWER ? target.combatPower() : target.itemLevel();
      if (value == null) continue;
      entries.add(entry(metric, Scope.ALL, null, conditions, since, value));
      entries.add(entry(metric, Scope.SERVER, server, conditions.withServer(server), since, value));
      entries.add(
          entry(metric, Scope.CLASS, className, conditions.withClassName(className), since, value));
      entries.add(
          entry(
              metric,
              Scope.SERVER_CLASS,
              server + "/" + className,
              conditions.withServer(server).withClassName(className),
              since,
              value));
    }
    return entries;
  }

  private RankEntry entry(
      Metric metric,
      Scope scope,
      String scopeValue,
      StatsConditions conditions,
      Instant since,
      BigDecimal value) {
    var standing = stats.standing(conditions, since, metric, value);
    long rank = standing.greater() + 1;
    var status = SampleStatus.of(standing.total());
    var top =
        status == SampleStatus.READY && standing.total() > 0
            ? StatsRules.topPercent(Math.min(rank, standing.total()), standing.total())
            : null;
    var tier = top == null ? null : Tier.of(top);
    var next = tier == null ? null : tier.next();
    BigDecimal nextValue = null;
    if (next != null) {
      long k = StatsRules.tierRank(next, standing.total());
      if (k > 0) {
        var boundary = stats.nthHighest(conditions, since, metric, k);
        if (boundary != null && boundary.compareTo(value) > 0) nextValue = boundary;
      }
    }
    return new RankEntry(
        metric,
        scope,
        scopeValue,
        rank,
        standing.total(),
        top,
        tier,
        status,
        nextValue == null ? null : next,
        nextValue,
        nextValue == null ? null : nextValue.subtract(value));
  }

  /**
   * 600명: 서버 5개(원정대마다 같은 서버), 직업 9개, 전투력은 50 단위(동률 많음), 아이템 레벨은 0.5 단위, 넷에 하나는 서포터, 확인 시각 0~39일
   * 전(경계에서 3시간 떨어짐), 50명에 하나는 다른 시기, 97명에 하나는 전투력 없음. 처리정지: 모든 서버 6명, 한 서버만 1명.
   */
  private void 표본() {
    jdbc.sql(
            """
        INSERT INTO characters (character_id, character_name, server_name, class_name, item_level,
          combat_power, last_synced_at, profile_refreshed_at, position, roster_key, last_observed_era)
        SELECT gen_random_uuid(), CAST(:p AS text) || g,
          CAST(:p AS text) || '서버' || ((g / 5) * 7 % 5),
          CAST(:p AS text) || '직업' || (g * 7 % 9),
          1600 + (g * 37 % 160) / 2.0,
          CASE WHEN g % 97 = 0 THEN NULL ELSE 1000 + (g * 7919 % 60) * 50 END,
          now(), now() - (g % 40) * interval '1 day' - interval '3 hours',
          CASE WHEN g % 4 = 0 THEN 'SUPPORT' ELSE 'DEALER' END,
          md5(CAST(:p AS text) || (g / 5))::uuid,
          CASE WHEN g % 50 = 0 THEN :era + 1 ELSE :era END
        FROM generate_series(1, 600) g
        """)
        .param("p", P)
        .param("era", era.current())
        .update();
    jdbc.sql(
            "INSERT INTO public_exclusion (character_name, server_name, reason_code)"
                + " SELECT CAST(:p AS text) || (g * 41), NULL, 'PRIVACY_STOP' FROM generate_series(1, 6) g")
        .param("p", P)
        .update();
    jdbc.sql(
            "INSERT INTO public_exclusion (character_name, server_name, reason_code)"
                + " SELECT character_name, server_name, 'PRIVACY_STOP' FROM characters"
                + " WHERE character_name = :n")
        .param("n", P + "7")
        .update();
  }

  /** 기본 조건 모집단의 위·중간·아래와 서포터 하나. */
  private List<String> targets() {
    var all =
        jdbc.sql(
                """
            SELECT character_name FROM characters c WHERE character_name LIKE :p
              AND combat_power IS NOT NULL AND last_observed_era = :era
              AND profile_refreshed_at >= now() - interval '29 days' AND item_level >= 1640
              AND NOT EXISTS (SELECT 1 FROM public_exclusion e WHERE e.character_name = c.character_name)
            ORDER BY combat_power DESC, character_name
            """)
            .param("p", P + "%")
            .param("era", era.current())
            .query(String.class)
            .list();
    var out = new ArrayList<String>();
    for (double q : new double[] {0, 0.02, 0.1, 0.3, 0.5, 0.8, 1})
      out.add(all.get((int) Math.round(q * (all.size() - 1))));
    out.add(
        jdbc.sql(
                "SELECT character_name FROM characters WHERE character_name LIKE :p"
                    + " AND position = 'SUPPORT' AND combat_power IS NOT NULL AND last_observed_era = :era"
                    + " AND profile_refreshed_at >= now() - interval '6 days'"
                    + " ORDER BY character_name LIMIT 1")
            .param("p", P + "%")
            .param("era", era.current())
            .query(String.class)
            .single());
    return out;
  }

  private static StatsConditions conditions(
      String server,
      StatsRules.Role role,
      String className,
      int activeDays,
      String itemLevelMin,
      String itemLevelMax,
      String combatPowerMin,
      boolean representativeOnly) {
    return new StatsConditions(
        server,
        role,
        className,
        activeDays,
        itemLevelMin == null ? null : new BigDecimal(itemLevelMin),
        itemLevelMax == null ? null : new BigDecimal(itemLevelMax),
        combatPowerMin == null ? null : new BigDecimal(combatPowerMin),
        null,
        representativeOnly);
  }

  private void flush(String pattern) {
    var keys = redis.keys(pattern);
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }
}
