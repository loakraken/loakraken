package com.loakraken.specup.application;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * 최근 쓴 단계(PM 총괄 12-09 컷 3 [A]). 목록·줄 상세가 공유 캐시로 단계를 풀 때마다 적고, 다시 채우기가 실행마다 모두 꺼내 비운다(지난 실행 뒤에 쓴 단계만
 * 다시 푼다). 단계 종류는 등급·부위·단계로 정해져 있어 백여 개를 넘지 않지만, 혹시를 위해 MAX를 넘는 새 종류는 적지 않는다. 요청 길에서 잠그지 않는다: 꺼내는
 * 순간에 적던 한 번은 빠질 수 있다(그 단계는 다음 요청이 지금처럼 직접 푼다).
 */
final class RecentStages {
  static final int MAX = 1024;

  /** 같은 횟수면 등급·부위·단계 순(실행마다 같은 순서). */
  private static final Comparator<SpecUpService.StageRecipe> ORDER =
      Comparator.comparing((SpecUpService.StageRecipe recipe) -> String.valueOf(recipe.grade()))
          .thenComparing(recipe -> String.valueOf(recipe.type()))
          .thenComparingInt(SpecUpService.StageRecipe::stage);

  private final AtomicReference<ConcurrentHashMap<SpecUpService.StageRecipe, LongAdder>> uses =
      new AtomicReference<>(new ConcurrentHashMap<>());

  void record(SpecUpService.StageRecipe recipe) {
    var map = uses.get();
    var count = map.get(recipe);
    if (count == null) {
      if (map.size() >= MAX) return;
      count = map.computeIfAbsent(recipe, key -> new LongAdder());
    }
    count.increment();
  }

  /** 지난번 뒤에 쓴 단계를 많이 쓴 순서로 꺼내고 비운다. 횟수는 먼저 한 번 읽어 두고 정렬한다(정렬 중에 바뀌지 않게). */
  List<SpecUpService.StageRecipe> drain() {
    var map = uses.getAndSet(new ConcurrentHashMap<>());
    record Use(SpecUpService.StageRecipe recipe, long count) {}
    var list = new ArrayList<Use>(map.size());
    map.forEach((recipe, count) -> list.add(new Use(recipe, count.sum())));
    list.sort(Comparator.comparingLong(Use::count).reversed().thenComparing(Use::recipe, ORDER));
    return list.stream().map(Use::recipe).toList();
  }
}
