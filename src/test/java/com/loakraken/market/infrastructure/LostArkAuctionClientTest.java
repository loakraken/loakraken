package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.AuctionPort.AuctionQuery;
import com.loakraken.market.application.AuctionSwitch;
import com.loakraken.market.application.MarketErrorCode;
import com.loakraken.market.application.MarketMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 경매장 스위치의 마지막 둑: 꺼져 있으면 공식 경매장 HTTP 클라이언트에 닿지 않는다(서비스 쪽 확인을 빠뜨린 경로가 있어도 호출 0). */
class LostArkAuctionClientTest {
  @Test
  void 경매장_스위치가_꺼지면_HTTP_클라이언트를_부르지_않고_거절한다() {
    var registry = new SimpleMeterRegistry();
    // HTTP 클라이언트가 없다: 부르면 NullPointerException이다.
    var client =
        new LostArkAuctionClient(
            null, Clock.systemUTC(), new MarketMetrics(registry), AuctionSwitch.OFF);
    var query = new AuctionQuery(210000, 4, null, "10레벨 겁화의 보석", null, List.of(), 1);
    assertThatThrownBy(() -> client.search(query))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.errorCode()).isEqualTo(MarketErrorCode.MARKET_SEARCH_BUSY));
    assertThat(registry.counter("loakraken.market.auction_search", "event", "auction_off").count())
        .isEqualTo(1.0);
  }
}
