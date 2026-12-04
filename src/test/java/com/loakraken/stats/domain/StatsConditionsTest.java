package com.loakraken.stats.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class StatsConditionsTest {
  @Test
  void 범위_값은_소수_둘째_자리로_반올림해_같은_캐시_키가_된다() {
    var first = conditions("1680.834999", "1700.00", "2345.6", null);
    var second = conditions("1680.83", "1700", "2345.60000001", null);
    assertThat(first.cacheKey()).isEqualTo(second.cacheKey());
    assertThat(first.itemLevelMin()).isEqualByComparingTo("1680.83");
    assertThat(first.itemLevelMin().toPlainString()).isEqualTo("1680.83");
    assertThat(first.itemLevelMax().toPlainString()).isEqualTo("1700");
    assertThat(first.combatPowerMin().toPlainString()).isEqualTo("2345.6");
    assertThat(conditions("1680.835", null, null, null).itemLevelMin().toPlainString())
        .isEqualTo("1680.84");
  }

  @Test
  void 값이_없으면_null이고_기본_최소_레벨을_쓴다() {
    var defaults = conditions(null, null, null, null);
    assertThat(defaults.itemLevelMin().toPlainString()).isEqualTo("1640");
    assertThat(defaults.itemLevelMax()).isNull();
    assertThat(StatsConditions.strip(null)).isNull();
  }

  /** 랭킹 직업군 필터(PM 총괄 12-01): 직업 하나는 지금 조건과 똑같고(캐시 키 포함), 둘 이상은 정렬·중복 없는 목록과 키 꼬리다. */
  @Test
  void 직업이_하나면_지금_조건과_같고_여럿이면_정렬해_키에_붙인다() {
    var legacy = new StatsConditions("서버", null, "바드", 30, null, null, null, null, false);
    var one =
        conditions(null, null, null, null).withServer("서버").withClassNames(java.util.List.of("바드"));
    assertThat(one).isEqualTo(legacy);
    assertThat(one.cacheKey()).isEqualTo(legacy.cacheKey());
    assertThat(one.classNames()).isNull();
    // 빈 값·공백은 빼고, 같은 직업 두 번도 하나다.
    assertThat(
            conditions(null, null, null, null)
                .withServer("서버")
                .withClassNames(java.util.List.of(" 바드 ", "바드", " ")))
        .isEqualTo(legacy);

    var many =
        conditions(null, null, null, null).withClassNames(java.util.List.of("바드", "도화가", "바드"));
    var reversed =
        conditions(null, null, null, null).withClassNames(java.util.List.of("도화가", "바드"));
    assertThat(many.classNames()).containsExactly("도화가", "바드");
    assertThat(many.className()).isNull();
    assertThat(many.cacheKey()).isEqualTo(reversed.cacheKey()).endsWith("|cn=도화가,바드");
    assertThat(many.cacheKey()).isNotEqualTo(legacy.cacheKey());
    // 하나로 바꾸면 목록은 지워진다.
    assertThat(many.withClassName("바드").classNames()).isNull();
  }

  /** 랭킹 길드 필터: 없으면 지금 키 그대로, 있으면 앞뒤 공백을 지우고 키 꼬리가 붙는다. 직업을 바꿔도 길드는 남는다. */
  @Test
  void 길드는_있을_때만_키에_붙는다() {
    var legacy = new StatsConditions("서버", null, null, 30, null, null, null, null, false);
    assertThat(legacy.guild()).isNull();
    assertThat(legacy.withGuild(" ").cacheKey()).isEqualTo(legacy.cacheKey());
    var guild = legacy.withGuild(" Kraken ");
    assertThat(guild.guild()).isEqualTo("Kraken");
    assertThat(guild.cacheKey()).isEqualTo(legacy.cacheKey() + "|g=Kraken");
    assertThat(guild.withClassName("바드").guild()).isEqualTo("Kraken");
    assertThat(guild.withClassNames(java.util.List.of("바드", "도화가")).guild()).isEqualTo("Kraken");
  }

  private static StatsConditions conditions(
      String itemMin, String itemMax, String cpMin, String cpMax) {
    return new StatsConditions(
        null,
        null,
        null,
        30,
        decimal(itemMin),
        decimal(itemMax),
        decimal(cpMin),
        decimal(cpMax),
        false);
  }

  private static BigDecimal decimal(String value) {
    return value == null ? null : new BigDecimal(value);
  }
}
