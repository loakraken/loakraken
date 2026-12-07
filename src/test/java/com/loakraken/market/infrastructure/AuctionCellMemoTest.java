package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.loakraken.market.application.AuctionPort.AuctionCell;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** 경매장 칸 글 푼 값 기억(PM 총괄 12-07 (4)): 글이 똑같을 때만 들고 있는 칸, 읽지 못하는 글은 그대로 예외, 키 수 상한. */
class AuctionCellMemoTest {
  private static final Instant OBSERVED = Instant.parse("2026-12-07T02:58:00Z");
  private final JsonMapper mapper = JsonMapper.builder().build();
  private final AuctionCellMemo memo = new AuctionCellMemo(mapper);

  private String raw(long price) {
    return mapper.writeValueAsString(new AuctionCell(price, 5, OBSERVED));
  }

  @Test
  void 글이_똑같으면_들고_있는_칸이고_다르면_새로_푼다() {
    var first = memo.parse("a", raw(1_000L));
    assertThat(memo.parse("a", raw(1_000L))).isSameAs(first);
    var changed = memo.parse("a", raw(2_000L));
    assertThat(changed).isEqualTo(new AuctionCell(2_000L, 5, OBSERVED));
    assertThat(memo.parse("a", raw(2_000L))).isSameAs(changed);
    assertThat(memo.parse("b", raw(1_000L))).isEqualTo(first).isNotSameAs(first);
  }

  @Test
  void 읽지_못하는_글은_예외이고_들고_있던_칸을_주지_않는다() {
    var held = memo.parse("a", raw(1_000L));
    assertThatThrownBy(() -> memo.parse("a", "{not json")).isInstanceOf(JacksonException.class);
    assertThatThrownBy(() -> memo.parse("c", "{not json")).isInstanceOf(JacksonException.class);
    assertThat(memo.size()).isEqualTo(1);
    assertThat(memo.parse("a", raw(1_000L))).isSameAs(held);
  }

  @Test
  void 키가_상한에_닿으면_새_키를_넣기_전에_모두_버린다() {
    for (int i = 0; i < AuctionCellMemo.MAX_ENTRIES; i++) memo.parse("k" + i, raw(i));
    assertThat(memo.size()).isEqualTo(AuctionCellMemo.MAX_ENTRIES);
    var held = memo.parse("k0", raw(0));
    assertThat(memo.parse("k0", raw(0))).isSameAs(held);
    assertThat(memo.size()).isEqualTo(AuctionCellMemo.MAX_ENTRIES);

    assertThat(memo.parse("new", raw(9L))).isEqualTo(new AuctionCell(9L, 5, OBSERVED));
    assertThat(memo.size()).isEqualTo(1);
    assertThat(memo.parse("k0", raw(0))).isEqualTo(held).isNotSameAs(held);
  }
}
