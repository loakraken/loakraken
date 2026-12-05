package com.loakraken;

import static org.assertj.core.api.Assertions.*;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.common.api.BusinessException;
import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.market.application.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class SharedLostArkBudgetIntegrationTest {
  private static final AtomicInteger calls = new AtomicInteger();
  private static final HttpServer server = server();
  @Autowired CharacterDetailsPort characters;
  @Autowired MarketPricesPort markets;
  @Autowired MarketOptionsPort options;
  @Autowired MaterialQuoteService quotes;
  @Autowired ApplicationContext context;

  // 예산을 일부러 아주 작게 둔다(예약 40 등보다 작음): 시작 예산 검사 빈을 바꿔 끼운다(이 시험만, 끄는 설정은 없다).
  @org.springframework.test.context.bean.override.mockito.MockitoBean
  com.loakraken.common.lostark.OfficialBudgetGuard budgetGuard;

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry properties) {
    properties.add("lostark.base-url", () -> "http://127.0.0.1:" + server.getAddress().getPort());
    properties.add("lostark.api-key", () -> "local-test-token");
    properties.add("lostark.requests-per-minute", () -> "4");
  }

  @AfterAll
  static void stop() {
    server.stop(0);
  }

  @Test
  void 캐릭터와_거래소는_단일_호출_예산을_공유한다() {
    assertThat(context.getBeansOfType(LostArkRequestGate.class)).hasSize(1);
    characters.fetch("모험가");
    var search =
        new MarketSearch(
            50000,
            "",
            null,
            "",
            "",
            1,
            MarketSearch.Sort.RECENT_PRICE,
            MarketSearch.SortCondition.ASC);
    var quoteCommand =
        new MaterialQuoteCommand(
            com.loakraken.market.domain.MaterialPriceBasis.CURRENT_MIN_PRICE,
            java.util.List.of(new MaterialQuoteCommand.Item(123, 1, 0, search)));
    assertThat(quotes.quote(quoteCommand).complete()).isFalse();
    assertThat(quotes.quote(quoteCommand).complete()).isFalse();
    options.fetchOptions();
    assertThat(calls).hasValue(4);
    var uncached =
        new MarketSearch(
            50010,
            "",
            null,
            "",
            "",
            1,
            MarketSearch.Sort.RECENT_PRICE,
            MarketSearch.SortCondition.ASC);
    assertThatThrownBy(
            () ->
                quotes.quote(
                    new MaterialQuoteCommand(
                        com.loakraken.market.domain.MaterialPriceBasis.CURRENT_MIN_PRICE,
                        java.util.List.of(new MaterialQuoteCommand.Item(124, 1, 0, uncached)))))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.errorCode().code()).isEqualTo("LOST_ARK_RATE_LIMITED"));
    assertThatThrownBy(() -> markets.fetch(MarketSource.RECENT_TRADE, search))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.errorCode().code()).isEqualTo("LOST_ARK_RATE_LIMITED"));
    assertThatThrownBy(() -> characters.fetch("다른모험가"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            exception ->
                assertThat(exception.errorCode().code()).isEqualTo("LOST_ARK_RATE_LIMITED"));
    assertThat(calls).hasValue(4);
  }

  private static HttpServer server() {
    try {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext(
          "/",
          exchange -> {
            calls.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            String json =
                path.equals("/markets/options")
                    ? "{\"Categories\":[],\"ItemGrades\":[],\"ItemTiers\":[],\"Classes\":[]}"
                    : path.startsWith("/armories/")
                        ? """
            {"ArmoryProfile":{"CharacterName":"모험가","ServerName":"루페온",
            "CharacterClassName":"바드","CharacterLevel":70,"ItemAvgLevel":"1700.5"}}
            """
                        : path.endsWith("/siblings")
                            ? "[]"
                            : "{\"PageNo\":1,\"PageSize\":10,\"TotalCount\":0,\"Items\":[]}";
            exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
          });
      server.start();
      return server;
    } catch (java.io.IOException exception) {
      throw new java.io.UncheckedIOException(exception);
    }
  }
}
