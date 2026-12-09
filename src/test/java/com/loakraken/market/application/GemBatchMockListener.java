package com.loakraken.market.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mockingDetails;

import org.springframework.core.Ordered;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.support.AbstractTestExecutionListener;

/**
 * 시험 문맥의 MarketAuctionService 가짜(@MockitoBean)가 보석 표의 묶음 읽기({@code cachedGems(batch)}, {@code
 * cachedGemsUnlessError(batch)})를 받으면, 같은 가짜의 묶음 없는 읽기({@code cachedGems()}, {@code
 * cachedGemsUnlessError()})가 주는 답을 그대로 준다. 시험들은 묶음 없는 읽기만 정해 두는데, 스펙업이 묶음 읽기로 옮겨 간 뒤(요청 하나의 저장소 왕복
 * 줄이기 (3a)) 정해 두지 않은 묶음 읽기가 빈 표를 받아 보석 단계가 조용히 사라졌다.
 *
 * <p>건드리는 것은 MarketAuctionService 가짜(엿보기 spy는 빼고)의 두 묶음 읽기뿐이다. 시험 메서드 앞(가짜를 만들고 되돌린 뒤,
 * 시험의 @BeforeEach와 본문보다 먼저)에 정하므로, 시험이 묶음 읽기를 따로 정하면 그것이 이긴다. META-INF/spring.factories로 모든 스프링 시험에
 * 걸리고, {@link GemBatchMockListenerTest}가 걸려 있는지 본다.
 */
public class GemBatchMockListener extends AbstractTestExecutionListener {
  @Override
  public int getOrder() {
    // 스프링의 가짜 만들기·되돌리기 다음.
    return Ordered.LOWEST_PRECEDENCE;
  }

  @Override
  public void beforeTestMethod(TestContext testContext) {
    if (!testContext.hasApplicationContext()) return;
    testContext
        .getApplicationContext()
        .getBeanProvider(MarketAuctionService.class)
        .forEach(
            service -> {
              var details = mockingDetails(service);
              if (!details.isMock() || details.isSpy()) return;
              doAnswer(invocation -> service.cachedGems()).when(service).cachedGems(any());
              doAnswer(invocation -> service.cachedGemsUnlessError())
                  .when(service)
                  .cachedGemsUnlessError(any());
            });
  }
}
