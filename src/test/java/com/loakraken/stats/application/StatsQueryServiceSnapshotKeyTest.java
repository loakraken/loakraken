package com.loakraken.stats.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.loakraken.common.gamedata.GameEra;
import com.loakraken.stats.domain.StatsConditions;
import com.loakraken.stats.domain.StatsRules;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * 실시간 통계 캐시(코드 리뷰 보안 #864 P3 후속): 저장 열쇠의 처리정지 목록 값과 집계를 한 스냅숏에서 읽는다. 캐시를 확인한 뒤 집계 전에 목록이 바뀌면, 새
 * 목록으로 센 값은 새 목록 값 열쇠에 둔다(옛 열쇠에 남지 않는다).
 */
class StatsQueryServiceSnapshotKeyTest {
  private final StatsPort port = mock(StatsPort.class);
  private final List<String> savedKeys = new ArrayList<>();
  private final StatsCache cache =
      new StatsCache() {
        @Override
        public <T> Optional<T> find(String key, Class<T> type) {
          return Optional.empty();
        }

        @Override
        public void save(String key, Object value) {
          savedKeys.add(key);
        }
      };
  private final StatsConditions conditions =
      new StatsConditions(
          null, null, null, StatsRules.DEFAULT_ACTIVE_DAYS, null, null, null, null, false);

  @Test
  void 저장_열쇠의_목록_값은_집계와_같은_스냅숏에서_읽는다() {
    when(port.coverage()).thenReturn(new StatsPort.Coverage(10, 10, 1));
    when(port.efficiencyRanking(any(), any(), any(), anyInt(), anyInt()))
        .thenReturn(new StatsPort.EfficiencyPage(0, "combat-power-sim-v8", List.of()));
    var inside = new boolean[1];
    var revisionInside = new ArrayList<Boolean>();
    // 캐시 확인 때(첫 읽기)는 a, 그 뒤(집계 전) 목록이 바뀌어 b.
    when(port.exclusionRevision())
        .thenAnswer(
            invocation -> {
              revisionInside.add(inside[0]);
              return revisionInside.size() == 1 ? "a" : "b";
            });
    var service = new StatsQueryService(port, cache, Clock.systemUTC(), StatsRules.MIN_SAMPLE);
    service.snapshot(
        new StatsSnapshot() {
          @Override
          public <T> T read(Supplier<T> work) {
            inside[0] = true;
            try {
              return work.get();
            } finally {
              inside[0] = false;
            }
          }
        });

    service.efficiencyRanking(conditions, StatsPort.EfficiencyKind.BRACELET, 1, 50);

    var rankingKeys = savedKeys.stream().filter(key -> !key.startsWith("coverage")).toList();
    assertThat(rankingKeys).isNotEmpty().allMatch(key -> key.endsWith(":xb"));
    // 저장 열쇠의 목록 값은 스냅숏 안에서 읽었다.
    assertThat(revisionInside).contains(true);
  }

  /** 휘장 분포를 공통 모집단으로 바꿨다(QA P2-1): 배포 전 캐시(옛 모집단)를 다시 쓰지 않게 열쇠 이름이 emblems2:다. */
  @Test
  void 휘장_분포_열쇠는_모집단을_바꾼_뒤의_새_이름이다() {
    when(port.coverage()).thenReturn(new StatsPort.Coverage(10, 10, 1));
    when(port.exclusionRevision()).thenReturn("r");
    when(port.emblemEquip(any(), any())).thenReturn(new StatsPort.EmblemEquip(0, 0, List.of()));
    var service = new StatsQueryService(port, cache, Clock.systemUTC(), StatsRules.MIN_SAMPLE);
    service.emblemEquip(conditions);

    var emblemKeys = savedKeys.stream().filter(key -> key.startsWith("emblems")).toList();
    assertThat(emblemKeys).isNotEmpty().allMatch(key -> key.startsWith("emblems2:"));
  }

  @Test
  void 열쇠에_데이터_시기가_들어가_시기가_바뀌면_전에_센_값을_쓰지_않는다() {
    when(port.coverage()).thenReturn(new StatsPort.Coverage(10, 10, 1));
    when(port.exclusionRevision()).thenReturn("r");
    when(port.efficiencyRanking(any(), any(), any(), anyInt(), anyInt()))
        .thenReturn(new StatsPort.EfficiencyPage(0, "combat-power-sim-v8", List.of()));
    var before = new StatsQueryService(port, cache, Clock.systemUTC(), StatsRules.MIN_SAMPLE);
    before.efficiencyRanking(conditions, StatsPort.EfficiencyKind.BRACELET, 1, 50);
    var after = new StatsQueryService(port, cache, Clock.systemUTC(), StatsRules.MIN_SAMPLE);
    after.gameEra(GameEra.of(2));
    after.efficiencyRanking(conditions, StatsPort.EfficiencyKind.BRACELET, 1, 50);

    assertThat(savedKeys).isNotEmpty().allMatch(key -> key.endsWith(":xr"));
    var first = savedKeys.stream().filter(key -> key.contains(":e1:")).toList();
    var second = savedKeys.stream().filter(key -> key.contains(":e2:")).toList();
    assertThat(first).isNotEmpty();
    assertThat(second).hasSameSizeAs(first);
    // 시기만 다르고 나머지는 같은 열쇠다(coverage 포함).
    assertThat(second)
        .containsExactlyElementsOf(first.stream().map(k -> k.replace(":e1:", ":e2:")).toList());
  }
}
