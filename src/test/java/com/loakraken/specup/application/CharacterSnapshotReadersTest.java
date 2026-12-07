package com.loakraken.specup.application;

import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.IDS;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.MAPPER;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.candidates;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.outcome;
import static com.loakraken.specup.application.SpecUpKrakenCopyFixtures.sample;
import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.CharacterTestFixture;
import com.loakraken.character.application.BraceletRealService;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.DealerCombatPower;
import com.loakraken.character.domain.KrakenScoreBracelet;
import com.loakraken.character.domain.KrakenScoreEngine;
import com.loakraken.character.domain.KrakenScoreSupport;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.JsonNode;

/**
 * 캐릭터 결과 메모(PM 총괄 12-07 S6)는 푼 값 한 벌을 여러 요청이 함께 쓴다. 그 값을 읽는 계산(크라켄 딜러·서포터 점수, 팔찌 합계와 팔찌 효율, 딜러 전투력,
 * 분석, 스펙업 후보 Δ와 코어 교체)을 모두 돌린 뒤에도 값은 글자까지 그대로여야 한다. 누가 점수 입력에 직접 쓰면 이 시험이 깨진다.
 */
class CharacterSnapshotReadersTest {

  @Test
  void 모든_읽는_계산을_돌려도_함께_쓰는_결과는_글자까지_그대로다() throws Exception {
    var tables = SpecUpKrakenCopyFixtures.tables();
    var cpTables =
        new DealerCombatPower.Tables(
            MAPPER
                .readTree(
                    new ClassPathResource("kraken-score/combat-power-tables.json").getInputStream())
                .path("tables"));
    var scorer = SpecUpKrakenCopyFixtures.scorer();
    var bracelet = new BraceletRealService(tables);
    int scored = 0;
    for (var id : IDS) {
      var sample = sample(id);
      var loadout =
          sample.loadout() != null
              ? sample.loadout()
              : new CharacterLoadout(List.of(), null, null, null, null, null);
      var written =
          MAPPER.writeValueAsString(
              new CharacterResult(
                  CharacterTestFixture.details(profile(), loadout, null),
                  Instant.EPOCH,
                  Instant.EPOCH,
                  sample.input()));
      // 메모가 들고 있는 것과 같은 한 벌: 캐시 글을 푼 값.
      var shared = MAPPER.readValue(written, CharacterResult.class);
      assertThat(MAPPER.writeValueAsString(shared)).as(id + " 다시 쓴 글").isEqualTo(written);
      JsonNode input = shared.krakenScoreInput();
      assertThat(input).as(id).isNotNull();

      quietly(shared::analysis);
      quietly(() -> bracelet.compute(shared));
      quietly(() -> KrakenScoreBracelet.total(input, tables, false));
      quietly(() -> KrakenScoreBracelet.total(input, tables, true));
      quietly(() -> DealerCombatPower.of(input, tables, cpTables));
      for (boolean support : new boolean[] {false, true}) {
        Double base =
            quietly(
                () ->
                    support
                        ? KrakenScoreSupport.score(input, tables)
                        : KrakenScoreEngine.dealerScore(input, tables));
        if (base == null || !Double.isFinite(base) || base <= 0) continue;
        var context = new SpecUpKrakenScore.Context(input, base, null, support);
        for (var candidate : candidates(scorer, sample)) {
          quietly(
              () ->
                  candidate.edit() != null
                      ? scorer.delta(context, candidate.edit())
                      : scorer.delta(context, sample.loadout(), candidate.change()));
          scored++;
        }
        if (sample.loadout() != null && sample.loadout().arkGrid() != null)
          for (var slot : sample.loadout().arkGrid().slots()) {
            if (slot == null || slot.index() == null) continue;
            var rates = Map.of(outcome(support), 1.0);
            quietly(
                () ->
                    scorer.coreSwapDelta(
                        context, sample.loadout(), slot.index(), "고대", rates, new HashMap<>()));
          }
      }
      assertThat(MAPPER.writeValueAsString(shared)).as(id + " 읽은 뒤").isEqualTo(written);
    }
    assertThat(scored).as("후보 Δ를 잰 수").isGreaterThan(300);
  }

  private static <T> T quietly(Callable<T> call) {
    try {
      return call.call();
    } catch (Exception exception) {
      // 값이 아니라 입력을 바꾸지 않는지 본다: 계산이 실패해도 다음 읽기로 간다.
      return null;
    }
  }

  private static CharacterProfile profile() {
    return new CharacterProfile(
        "모험가", "루페온", "바드", 70, new BigDecimal("1700"), null, 300, null, null, null, List.of());
  }
}
