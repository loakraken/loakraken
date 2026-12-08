package com.loakraken.stats.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 2부 대비(PM 총괄 12-08): 데이터 시기 2부터 전투 특성은 치명·특화·신속 셋이다(공지 13608, 제압·인내·숙련 없어짐). 주력 특성·팔찌 전투 특성·고정
 * 조건·캐릭터 칸·정의 문장이 그 셋만 본다. 시기 1은 오늘과 같다.
 */
class ClassBuildsEraTest {
  private static final BigDecimal BRACELET = ClassBuilds.DEFAULT_BRACELET_ITEM_LEVEL_MIN;

  /** 제압이 가장 크고, 남는 셋 중에서는 특화가 가장 크다. 팔찌에 특화·제압 줄. */
  private static ClassBuilds.Sample sample(Integer domination) {
    return new ClassBuilds.Sample(
        new BigDecimal("1700"),
        "광기",
        List.of("원한"),
        null,
        null,
        null,
        new ClassBuilds.CombatStats(500, 1800, 600, domination, 100, 100),
        List.of("특화 +81", "제압 +90", "치명타 피해 +8.40%"));
  }

  @Test
  void 시기_2의_특성은_치명_특화_신속이고_시기_1은_6종이다() {
    assertThat(ClassBuilds.combatStats(1)).isEqualTo(ClassBuilds.COMBAT_STATS);
    assertThat(ClassBuilds.combatStats(2)).containsExactly("치명", "특화", "신속");
  }

  @Test
  void 주력_특성은_시기_2면_남은_셋_중에서_고르고_없어진_특성은_읽지_못해도_된다() {
    assertThat(ClassBuilds.topStat(sample(2000), 1))
        .isEqualTo(new ClassBuilds.TopStat("제압", false));
    assertThat(ClassBuilds.topStat(sample(2000))).isEqualTo(ClassBuilds.topStat(sample(2000), 1));
    assertThat(ClassBuilds.topStat(sample(2000), 2))
        .isEqualTo(new ClassBuilds.TopStat("특화", false));
    // 2부 원문에 제압 값이 없으면 시기 1은 분모에서 빼지만 시기 2는 센다.
    assertThat(ClassBuilds.topStat(sample(null), 1)).isNull();
    assertThat(ClassBuilds.topStat(sample(null), 2))
        .isEqualTo(new ClassBuilds.TopStat("특화", false));
  }

  @Test
  void 팔찌_전투_특성은_시기_2면_없어진_특성_줄을_세지_않는다() {
    assertThat(ClassBuilds.braceletStats(sample(2000), 1)).containsExactly("특화", "제압");
    assertThat(ClassBuilds.braceletStats(sample(2000), 2)).containsExactly("특화");
  }

  @Test
  void 집계는_시기_2면_주력_특성과_팔찌_칸에_남은_셋만_있고_시기_1은_오늘과_같다() {
    var samples = List.copyOf(Collections.nCopies(10, sample(2000)));
    var first = ClassBuilds.aggregate(samples, samples, ClassBuilds.DEFAULT_LIMIT, BRACELET, 1);
    assertThat(first)
        .isEqualTo(ClassBuilds.aggregate(samples, samples, ClassBuilds.DEFAULT_LIMIT, BRACELET));
    assertThat(first.topStats().cells()).extracting(ClassBuilds.Cell::key).containsExactly("제압");
    assertThat(first.braceletStats().cells())
        .extracting(ClassBuilds.Cell::key)
        .containsExactly("특화", "제압");

    var second = ClassBuilds.aggregate(samples, samples, ClassBuilds.DEFAULT_LIMIT, BRACELET, 2);
    assertThat(second.topStats().known()).isEqualTo(10);
    assertThat(second.topStats().cells()).extracting(ClassBuilds.Cell::key).containsExactly("특화");
    assertThat(second.braceletStats().cells())
        .extracting(ClassBuilds.Cell::key)
        .containsExactly("특화");
    // 주력 특성 외 항목은 시기와 상관없다.
    assertThat(second.engravings()).isEqualTo(first.engravings());
  }

  @Test
  void 없어진_특성으로_고정하면_시기_2에는_맞는_캐릭터가_없다() {
    var top = new ClassBuilds.Fix(List.of(), null, "제압", null, null, null, List.of());
    var bracelet = new ClassBuilds.Fix(List.of(), null, null, null, null, null, List.of("제압"));
    assertThat(top.matches(sample(2000), BRACELET)).isTrue();
    assertThat(top.matches(sample(2000), BRACELET, 1)).isTrue();
    assertThat(top.matches(sample(2000), BRACELET, 2)).isFalse();
    assertThat(bracelet.matches(sample(2000), BRACELET, 1)).isTrue();
    assertThat(bracelet.matches(sample(2000), BRACELET, 2)).isFalse();
    var spec = new ClassBuilds.Fix(List.of(), null, "특화", null, null, null, List.of("특화"));
    assertThat(spec.matches(sample(2000), BRACELET, 2)).isTrue();
  }

  @Test
  void 캐릭터_칸도_집계와_같은_시기의_특성만_본다() {
    var first = ClassBuilds.cellsOf(sample(2000), BRACELET, 1);
    assertThat(first).isEqualTo(ClassBuilds.cellsOf(sample(2000), BRACELET));
    assertThat(first.topStat().stat()).isEqualTo("제압");
    assertThat(first.braceletStats()).containsExactly("특화", "제압");
    var second = ClassBuilds.cellsOf(sample(2000), BRACELET, 2);
    assertThat(second.topStat().stat()).isEqualTo("특화");
    assertThat(second.braceletStats()).containsExactly("특화");
  }

  @Test
  void 정의_문장은_시기_2면_주력_특성만_세_특성으로_바뀐다() {
    assertThat(ClassBuilds.definitions(1)).isEqualTo(ClassBuilds.definitions());
    var second = ClassBuilds.definitions(2);
    assertThat(second.get("topStats"))
        .isEqualTo("치명·특화·신속 중 값이 가장 큰 특성 하나. 같으면 이 순서의 앞 특성으로 세고 그런 캐릭터 수를 따로 셈. 3종을 다 읽은 캐릭터만");
    assertThat(second.keySet()).containsExactlyElementsOf(ClassBuilds.definitions(1).keySet());
    for (var key : second.keySet())
      if (!key.equals("topStats"))
        assertThat(second.get(key)).as(key).isEqualTo(ClassBuilds.definitions(1).get(key));
  }
}
