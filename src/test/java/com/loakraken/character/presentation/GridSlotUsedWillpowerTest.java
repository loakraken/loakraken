package com.loakraken.character.presentation;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.domain.CharacterLoadout;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 코어의 활성 젬 필요 의지력 합(usedWillpower): 활성 젬 하나라도 필요 의지력을 읽지 못하면(정보 없음·숫자 넘침) 일부만 더한 합 대신 null(코드 리뷰
 * #1181 P2). 꺼진 젬은 더하지 않는다.
 */
class GridSlotUsedWillpowerTest {
  private static final CharacterLoadout.CoreDetail CORE =
      new CharacterLoadout.CoreDetail("질서 - 해", 15, List.of(), List.of());

  private static CharacterLoadout.GridGem gem(int index, Boolean active, Integer required) {
    return new CharacterLoadout.GridGem(
        index,
        null,
        active,
        null,
        new CharacterLoadout.GemDetail("젬", "질서", 10, required, 8, 5, 5, List.of()));
  }

  private static Integer used(List<CharacterLoadout.GridGem> gems) {
    return CharacterLoadoutResponse.GridSlotResponse.from(
            new CharacterLoadout.GridSlot(0, null, "코어", 20, null, gems, CORE))
        .usedWillpower();
  }

  @Test
  void 활성_젬의_필요_의지력을_모두_읽으면_합이다() {
    assertThat(used(List.of(gem(0, true, 3), gem(1, true, 4), gem(2, false, null)))).isEqualTo(7);
  }

  @Test
  void 활성_젬_하나라도_필요_의지력을_읽지_못하면_null이다() {
    assertThat(used(List.of(gem(0, true, 3), gem(1, true, null)))).isNull();
    assertThat(
            used(List.of(gem(0, true, 3), new CharacterLoadout.GridGem(1, null, true, null, null))))
        .isNull();
  }
}
