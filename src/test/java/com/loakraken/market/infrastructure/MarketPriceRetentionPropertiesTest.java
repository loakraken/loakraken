package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** 보관 기간 스위치(#1337, 보안 12-05): 정확히 true·on만 켜짐, 보관 일수는 366 이상이어야 시작한다. */
class MarketPriceRetentionPropertiesTest {
  @Test
  void 정확히_true나_on일_때만_켜진다() {
    assertThat(new MarketPriceRetentionProperties("on", 400).on()).isTrue();
    assertThat(new MarketPriceRetentionProperties("true", 400).on()).isTrue();
    for (var value : new String[] {null, "", "off", "false", "ON", "True", " on", "1", "yes"})
      assertThat(new MarketPriceRetentionProperties(value, 400).on()).as("[%s]", value).isFalse();
  }

  @Test
  void 보관_일수는_366일_이상이어야_한다() {
    assertThat(new MarketPriceRetentionProperties("off", 366).days()).isEqualTo(366);
    assertThatThrownBy(() -> new MarketPriceRetentionProperties("off", 365))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new MarketPriceRetentionProperties("on", 0))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
