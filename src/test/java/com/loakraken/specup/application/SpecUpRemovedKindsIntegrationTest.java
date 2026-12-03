package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.loakraken.TestcontainersConfiguration;
import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.WarmupCharacterPort;
import com.loakraken.market.application.MarketAuctionService;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 없어지는 시스템의 스펙업 단계 종류(spec-up.removed-kinds, PM 총괄 12-01). 묶음 캐릭터(스텁 원문, 찾아낼 수 있는 값은 바꿈)로 본다.
 *
 * <ul>
 *   <li>빈 값과 무시되는 값(깨달음 포인트·모르는 값)만 있을 때 목록·추천 순서가 스위치 없을 때와 글자까지 같고 캐시 키도 같다.
 *   <li>다섯 종류를 넣으면 목록·추천 순서·비용 모름 목록에서 그 종류가 빠지고, 깨달음 포인트와 나머지 종류는 남는다.
 * </ul>
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    properties = {
      "spec-up.enabled=true",
      "kraken-score.enabled=true",
      "combat-power-sim.enabled=true",
      "spec-up.support-order.enabled=true",
      "spec-up.polish-cp.enabled=true",
      "spec-up.stone-cp.enabled=true",
      "spec-up.karma-cp.enabled=true",
      "spec-up.polish-path.enabled=true"
    })
class SpecUpRemovedKindsIntegrationTest {
  private static final String SWITCH = "removed-kinds-test";
  private static final Set<String> FIVE = SpecUpRemovedKinds.REMOVABLE;

  @Autowired SpecUpService specUp;
  @Autowired SpecUpGoalService goal;
  @Autowired WarmupCharacterPort sample;
  @Autowired ConfigurableEnvironment environment;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;

  @AfterEach
  void 정리() {
    environment.getPropertySources().remove(SWITCH);
  }

  private void removed(String value) {
    environment.getPropertySources().remove(SWITCH);
    if (value != null)
      environment
          .getPropertySources()
          .addFirst(new MapPropertySource(SWITCH, Map.of("spec-up.removed-kinds", value)));
  }

  /** 목록(캐시를 거치지 않는 줄 상세 길: 모든 재련 단계)과 추천 순서 두 기준을 글로 남긴다. */
  private String answers(CharacterResult snapshot) {
    var list = specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 200, null, true);
    var efficiency = goal.uncachedPath(snapshot, SpecUpGoalService.Pick.EFFICIENCY, 8);
    var delta = goal.uncachedPath(snapshot, SpecUpGoalService.Pick.DELTA, 8);
    // 시간 상한으로 잘린 순서는 두 번 계산이 다를 수 있어 비교에 쓰지 않는다.
    assertThat(efficiency.stopReasonCode()).isNotEqualTo("TIME_LIMIT");
    assertThat(delta.stopReasonCode()).isNotEqualTo("TIME_LIMIT");
    return list + "\n" + efficiency + "\n" + delta;
  }

  private static Set<String> listKinds(SpecUpService.Guide guide) {
    var kinds = new TreeSet<String>();
    for (var candidate : guide.candidates()) kinds.add(candidate.kind());
    return kinds;
  }

  private static Set<String> pathKinds(SpecUpGoalService.Path path) {
    var kinds = new TreeSet<String>();
    for (var step : path.steps()) kinds.add(step.kind());
    for (var excluded : path.unpriced()) kinds.add(excluded.kind());
    return kinds;
  }

  @Test
  void 빈_값이나_무시되는_값만_있으면_답과_캐시_키가_스위치_없을_때와_같다() {
    when(auctions.cachedGems()).thenReturn(List.of());
    var snapshot = sample.sample();

    removed(null);
    var baseline = answers(snapshot);
    var baselineKey =
        specUp.guideSignature(snapshot, SpecUpService.Sort.EFFICIENCY, null, Set.of());

    for (var value : new String[] {"", " , ", "ARK_PASSIVE_POINT", "ARK_PASSIVE_POINT,뭔가,polish"}) {
      removed(value);
      assertThat(answers(snapshot)).as("removed-kinds=[%s]", value).isEqualTo(baseline);
      assertThat(specUp.guideSignature(snapshot, SpecUpService.Sort.EFFICIENCY, null, Set.of()))
          .isEqualTo(baselineKey);
    }
  }

  @Test
  void 다섯_종류를_넣으면_목록과_추천_순서에서_빠지고_깨달음과_나머지는_남는다() {
    when(auctions.cachedGems()).thenReturn(List.of());
    var snapshot = sample.sample();

    removed(null);
    var fullList = specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 200, null, true);
    var fullKinds = listKinds(fullList);
    // 묶음 캐릭터는 다섯 가운데 여럿과 깨달음 포인트 줄을 갖는다(시험이 가르는 값인지 먼저 본다).
    assertThat(fullKinds).containsAnyElementsOf(FIVE).contains("ARK_PASSIVE_POINT");
    var keptBefore = new TreeSet<>(fullKinds);
    keptBefore.removeAll(FIVE);

    removed(String.join(",", FIVE) + ",ARK_PASSIVE_POINT");
    var list = specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 200, null, true);
    assertThat(listKinds(list)).doesNotContainAnyElementsOf(FIVE).isEqualTo(keptBefore);
    // 남은 줄은 뺀 종류가 없을 때와 같은 줄이다(값까지).
    var keptRows =
        fullList.candidates().stream().filter(row -> !FIVE.contains(row.kind())).toList();
    assertThat(list.candidates()).containsExactlyInAnyOrderElementsOf(keptRows);
    assertThat(specUp.polishSteps(snapshot)).isEmpty();

    for (var pick : List.of(SpecUpGoalService.Pick.EFFICIENCY, SpecUpGoalService.Pick.DELTA)) {
      var path = goal.uncachedPath(snapshot, pick, 30);
      assertThat(pathKinds(path)).as("%s", pick).doesNotContainAnyElementsOf(FIVE);
    }
    // 캐시 키가 갈린다(켜고 끌 때 옛 결과를 섞지 않음).
    var keyOn = specUp.guideSignature(snapshot, SpecUpService.Sort.EFFICIENCY, null, Set.of());
    removed(null);
    assertThat(specUp.guideSignature(snapshot, SpecUpService.Sort.EFFICIENCY, null, Set.of()))
        .isNotEqualTo(keyOn);
  }
}
