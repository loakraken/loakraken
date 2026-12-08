package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;

import com.loakraken.TestcontainersConfiguration;
import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.WarmupCharacterPort;
import com.loakraken.market.application.AuctionSearchPort;
import com.loakraken.market.application.MarketCache;
import com.loakraken.market.application.MarketPricesPort;
import com.loakraken.market.application.RefiningMaterialPricesStored;
import com.loakraken.market.application.RefiningMaterialScan;
import com.loakraken.market.domain.MarketPrice;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 단계 풀이 다시 채우기의 기동 뒤 첫 실행(PM 총괄 12-09 #1468 컨테이너 시험). 실제 컨텍스트와 저장소로 본다.
 *
 * <ul>
 *   <li>저장된 재련 재료 시세가 없으면 단계표 전체를 못 푼 수로 세고 넘어간다(풀지 않음).
 *   <li>시세가 저장된 뒤 알림이 오면 단계표 전체를 미리 풀어, 기동 뒤 첫 목록이 단계를 직접 풀지 않는다(요청 캐시 miss 0).
 *   <li>어느 경우에도 공식 호출이 없다.
 * </ul>
 *
 * <p>스위치가 꺼져 있으면 아무것도 돌지 않는 것은 StageOptimumRewarmWiringTest가 고정한다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spec-up.enabled=true",
      "market.warmup.enabled=false",
      "spec-up.stage-rewarm.enabled=on",
      // 한도에 닿지 않게(이 시험은 한도가 아니라 단계표 풀기를 본다; 한도는 단위 시험이 본다).
      "spec-up.stage-rewarm.max-solves=1000",
      "spec-up.stage-rewarm.max-time=120s"
    })
class StageOptimumRewarmBootIntegrationTest {
  private static final Instant AT = Instant.parse("2026-12-09T06:00:00Z");

  @Autowired SpecUpService specUp;
  @Autowired WarmupCharacterPort sample;
  @Autowired MarketCache marketCache;
  @Autowired StringRedisTemplate redis;
  @Autowired MeterRegistry meters;
  @Autowired ApplicationEventPublisher events;
  @MockitoBean MarketPricesPort officialMarket;
  @MockitoBean AuctionSearchPort officialAuction;
  @MockitoBean CharacterDetailsPort officialCharacters;

  @Test
  void 기동_뒤_첫_실행은_시세가_있으면_단계표를_미리_풀어_첫_목록이_단계를_직접_풀지_않는다() throws Exception {
    clearMarket();
    int table = specUp.allStages().size();
    assertThat(table).isPositive();

    // 1) 저장된 시세가 없다: 단계표 전체를 못 푼 수로 세고 풀지 않는다.
    double pending = keys("pending");
    double solved = keys("solved");
    runAfterStored();
    assertThat(keys("pending") - pending).as("시세 없음: 못 푼 수").isEqualTo(table);
    assertThat(keys("solved") - solved).as("시세 없음: 풀지 않음").isZero();

    // 2) 시세가 저장된 뒤 알림: 단계표를 다시 시도해 미리 푼다.
    saveMaterials();
    pending = keys("pending");
    solved = keys("solved");
    double cached = keys("cached");
    double capped = keys("capped");
    double failed = keys("failed");
    runAfterStored();
    double newlySolved = keys("solved") - solved;
    assertThat(newlySolved).as("시세 있음: 단계표를 풂").isPositive();
    assertThat(newlySolved + (keys("cached") - cached) + (keys("pending") - pending))
        .as("단계표의 모든 단계를 한 번씩 봤다")
        .isEqualTo(table);
    assertThat(keys("capped") - capped).isZero();
    assertThat(keys("failed") - failed).isZero();

    // 3) 기동 뒤 첫 목록: 단계를 캐시에서 꺼내고 직접 풀지 않는다.
    double misses = requestCache("miss");
    double hits = requestCache("hit");
    var snapshot = sample.sample();
    var guide =
        specUp.guide(snapshot, SpecUpService.Sort.DELTA, Integer.MAX_VALUE, true, true, Set.of());
    assertThat(guide.candidates())
        .as("재련 줄이 있다")
        .anyMatch(candidate -> candidate.kind().equals("EQUIPMENT_REFINE"));
    assertThat(requestCache("hit") - hits).as("단계를 캐시에서 꺼냄").isPositive();
    assertThat(requestCache("miss") - misses).as("요청이 직접 푼 단계").isZero();

    // 4) 단계표는 한 번만: 다음 알림은 목록이 적은 단계만 보고 새로 풀지 않는다.
    solved = keys("solved");
    runAfterStored();
    assertThat(keys("solved") - solved).as("다음 실행은 단계표를 다시 풀지 않음").isZero();

    verifyNoInteractions(officialMarket, officialAuction, officialCharacters);
  }

  /** 예열이 보내는 저장 알림을 보내고, 그 실행 하나가 끝날 때까지 기다린다. */
  private void runAfterStored() throws InterruptedException {
    var run = meters.get("loakraken.spec_up.stage_rewarm.run").timer();
    long before = run.count();
    events.publishEvent(new RefiningMaterialPricesStored(AT));
    long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
    while (run.count() <= before && System.nanoTime() < deadline) Thread.sleep(20);
    assertThat(run.count()).as("실행 하나가 끝남").isEqualTo(before + 1);
  }

  private double keys(String outcome) {
    return meters.counter("loakraken.spec_up.stage_rewarm.keys", "outcome", outcome).count();
  }

  private double requestCache(String result) {
    return meters.counter("loakraken.receipt.optimal.cache", "result", result).count();
  }

  private void clearMarket() {
    var keys = redis.keys("market:*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  private void saveMaterials() {
    marketCache.saveRefiningMaterials(
        new RefiningMaterialScan(
            AT,
            List.of(
                material(1, "운명의 파괴석", 100, "152"),
                material(2, "운명의 수호석", 100, "60"),
                material(3, "운명의 돌파석", 1, "4"),
                material(4, "아비도스 융화 재료", 1, "210"),
                material(5, "운명의 파편 주머니(소)", 1, "87"),
                material(6, "운명의 파편 주머니(중)", 1, "150"),
                material(7, "운명의 파편 주머니(대)", 1, "219"),
                material(8, "용암의 숨결", 1, "459"),
                material(9, "빙하의 숨결", 1, "180"),
                material(10, "운명의 파괴석 결정", 100, "450"),
                material(11, "운명의 수호석 결정", 100, "180"),
                material(12, "위대한 운명의 돌파석", 1, "40"),
                material(13, "상급 아비도스 융화 재료", 1, "520"))),
        Duration.ofMinutes(5));
  }

  private static MarketPrice material(long id, String name, int bundle, String currentMin) {
    return new MarketPrice(
        id, name, "영웅", null, bundle, null, null, null, new BigDecimal(currentMin));
  }
}
