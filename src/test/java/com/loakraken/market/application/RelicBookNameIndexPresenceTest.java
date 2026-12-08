package com.loakraken.market.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * 각인서 시세 서비스가 스캔 이름 색인을 가진다(PM 총괄 12-07 (c)). develop에서도 컴파일되도록 중첩 형식을 리플렉션으로 본다(develop에는 없어 단언으로
 * 실패한다). 색인 답이 예전 답과 같은지는 RelicBookNameIndexTest가 본다.
 */
class RelicBookNameIndexPresenceTest {

  @Test
  void 서비스에_이름_색인이_있다() {
    assertThat(
            Arrays.stream(RelicBookPriceService.class.getDeclaredClasses())
                .map(Class::getSimpleName)
                .toList())
        .as("각인서 시세 서비스의 중첩 형식")
        .contains("Index");
  }
}
