package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.WarmupCharacterPort;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.specup.application.SpecUpGoalService;
import java.time.Duration;
import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 스펙업 예열(PM 총괄 12-01): 묶음 캐릭터(스텁 원문, 찾아낼 수 있는 값은 바꿈)를 공식 응답과 같은 길로 읽고, 추천 순서를
 * KRAKEN·EFFICIENCY·KRAKEN으로 계산한다. 공식 호출 0, 결과 캐시·캐릭터 DB를 쓰지 않는다. 마감이 지났으면 시작하지 않는다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spec-up.enabled=true",
      "kraken-score.enabled=true",
      "combat-power-sim.enabled=true",
      "spec-up.support-order.enabled=true"
    })
class SpecUpWarmupIntegrationTest {
  @Autowired SpecUpGoalService goal;
  @Autowired WarmupCharacterPort sample;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;

  @Test
  void 묶음_캐릭터로_추천_순서를_계산하고_공식_호출_캐시_DB를_쓰지_않는다() {
    when(auctions.cachedGems()).thenReturn(List.of());
    var keysBefore = specUpKeys();
    long rowsBefore = jdbc.sql("SELECT count(*) FROM characters").query(Long.class).single();

    var snapshot = sample.sample();
    assertThat(snapshot.details().profile().characterName()).isEqualTo("예열");
    assertThat(snapshot.details().loadout().equipment()).isNotEmpty();
    assertThat(snapshot.krakenScoreInput()).isNotNull();

    var warmed = goal.warmUp(snapshot, System.nanoTime() + Duration.ofSeconds(60).toNanos());
    assertThat(warmed.runs()).isEqualTo(3);
    assertThat(warmed.steps()).isPositive();
    assertThat(warmed.deadlineReached()).isFalse();
    // 보석 시세 캐시가 비어 있으면 그렇게 알린다(다시 돌지 정하는 값, #1234 P3).
    assertThat(warmed.gemCells()).isZero();
    assertThat(warmed.pricesMissing()).isTrue();

    verifyNoInteractions(detailsPort);
    assertThat(specUpKeys()).isEqualTo(keysBefore);
    assertThat(jdbc.sql("SELECT count(*) FROM characters").query(Long.class).single())
        .isEqualTo(rowsBefore);

    // 마감이 지났으면 계산을 시작하지 않는다.
    var late = goal.warmUp(snapshot, System.nanoTime() - 1);
    assertThat(late.runs()).isZero();
    assertThat(late.deadlineReached()).isTrue();
  }

  private TreeSet<String> specUpKeys() {
    var keys = redis.keys("spec-up*");
    return keys == null ? new TreeSet<>() : new TreeSet<>(keys);
  }
}
