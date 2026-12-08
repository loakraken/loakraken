package com.loakraken.stats.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterBuildSourceService;
import com.loakraken.common.gamedata.GameEra;
import com.loakraken.stats.domain.ClassBuilds;
import com.loakraken.stats.domain.StatsConditions;
import com.loakraken.stats.domain.StatsRules;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 2부 대비(PM 총괄 12-08): 빌드 통계 집계·상위 목록·캐릭터 칸이 지금 데이터 시기를 넘긴다. 시기 2면 주력 특성·팔찌 칸이 치명·특화·신속만이고, 시기를 주입하지
 * 않으면(시기 1) 오늘과 같다.
 */
class ClassBuildsEraWiringTest {
  private final StatsPort port = mock(StatsPort.class);
  private final StatsCache cache =
      new StatsCache() {
        @Override
        public <T> Optional<T> find(String key, Class<T> type) {
          return Optional.empty();
        }

        @Override
        public void save(String key, Object value) {}
      };

  private final StatsConditions conditions =
      new StatsConditions(
          null,
          null,
          "버서커",
          StatsRules.DEFAULT_ACTIVE_DAYS,
          new BigDecimal("1680"),
          null,
          null,
          null,
          false);

  /** 제압이 가장 크고, 남는 셋 중에서는 특화가 가장 크다. 팔찌에 특화·제압 줄. */
  private static final ClassBuilds.Sample SAMPLE =
      new ClassBuilds.Sample(
          new BigDecimal("1700"),
          "광기",
          List.of("원한"),
          null,
          null,
          null,
          new ClassBuilds.CombatStats(500, 1800, 600, 2000, 100, 100),
          List.of("특화 +81", "제압 +90"));

  private StatsQueryService service(GameEra era) {
    when(port.classBuildSamples(any(), any()))
        .thenReturn(
            new StatsPort.ClassBuildSamples(
                StatsRules.MIN_SAMPLE,
                List.copyOf(Collections.nCopies(StatsRules.MIN_SAMPLE, SAMPLE))));
    when(port.coverage()).thenReturn(new StatsPort.Coverage(30, 30, 1));
    var service = new StatsQueryService(port, cache, Clock.systemUTC(), StatsRules.MIN_SAMPLE);
    if (era != null) service.gameEra(era);
    return service;
  }

  @Test
  void 빌드_통계는_시기_2면_주력_특성과_팔찌_칸이_남은_셋만이고_정의도_바뀐다() {
    var result =
        service(GameEra.of(2)).classBuilds(conditions, null, ClassBuilds.DEFAULT_LIMIT, null);
    assertThat(result.builds().topStats().cells())
        .extracting(ClassBuilds.Cell::key)
        .containsExactly("특화");
    assertThat(result.builds().braceletStats().cells())
        .extracting(ClassBuilds.Cell::key)
        .containsExactly("특화");
    assertThat(result.definitions()).isEqualTo(ClassBuilds.definitions(2));
    assertThat(service(GameEra.of(2)).combatStats()).containsExactly("치명", "특화", "신속");
  }

  @Test
  void 시기를_주입하지_않으면_오늘과_같다() {
    var result = service(null).classBuilds(conditions, null, ClassBuilds.DEFAULT_LIMIT, null);
    assertThat(result.builds().topStats().cells())
        .extracting(ClassBuilds.Cell::key)
        .containsExactly("제압");
    assertThat(result.builds().braceletStats().cells())
        .extracting(ClassBuilds.Cell::key)
        .containsExactly("특화", "제압");
    assertThat(result.definitions()).isEqualTo(ClassBuilds.definitions());
    assertThat(service(null).combatStats()).isEqualTo(ClassBuilds.COMBAT_STATS);
  }

  @Test
  void 시기_2에_없어진_특성으로_고정하면_집계와_상위_목록_표본이_0이다() {
    var fix = new ClassBuilds.Fix(List.of(), null, "제압", null, null, null, List.of());
    var service = service(GameEra.of(2));
    assertThat(service.classBuilds(conditions, null, ClassBuilds.DEFAULT_LIMIT, null, fix).meta())
        .extracting(StatsQueryService.Meta::population)
        .isEqualTo(0L);
    assertThat(service.classBuildTop(conditions, null, null, fix).sampleSize()).isZero();
    var bracelet = new ClassBuilds.Fix(List.of(), null, null, null, null, null, List.of("제압"));
    assertThat(service.classBuildTop(conditions, null, null, bracelet).sampleSize()).isZero();
  }

  @Test
  void 캐릭터_칸은_시기_2면_남은_셋만_본다() {
    var sources = mock(CharacterBuildSourceService.class);
    when(sources.find(anyString()))
        .thenReturn(
            new CharacterBuildSourceService.BuildSource(
                "칸시험",
                "서버",
                "버서커",
                new BigDecimal("1700"),
                new BigDecimal("5000"),
                "광기",
                java.time.Instant.now(),
                CharacterBuildSourceService.Origin.LIVE_CACHE,
                "{\"stats\":{\"crit\":500,\"spec\":1800,\"swift\":600,\"domination\":2000,"
                    + "\"endurance\":100,\"expertise\":100},\"braceletLines\":[\"특화 +81\",\"제압 +90\"]}"));
    var today = new ClassBuildCellsService(sources, Clock.systemUTC());
    var first = today.cells("버서커", "칸시험", null, null, null, null).cells();
    assertThat(first.topStat().stat()).isEqualTo("제압");
    assertThat(first.braceletStats()).containsExactly("특화", "제압");

    var second = new ClassBuildCellsService(sources, Clock.systemUTC());
    second.gameEra(GameEra.of(2));
    var cells = second.cells("버서커", "칸시험", null, null, null, null).cells();
    assertThat(cells.topStat().stat()).isEqualTo("특화");
    assertThat(cells.braceletStats()).containsExactly("특화");
  }
}
