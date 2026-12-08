package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.loakraken.CharacterTestFixture;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import com.loakraken.market.application.ArkGridGemPriceService;
import com.loakraken.market.application.ArkGridGemPriceSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 서포터 코어 젬 교체 비용(#1321)의 결과 고정(보안 v0.3.20 LOW, PM 총괄 12-05). 성공한 끝 분포를 (젬, 종류)마다 한 번만 만들도록 바꿔도 결과는
 * 한 자리도 바뀌지 않아야 한다. 고치기 전 코드로 만든 결과(oracle)를 자료로 두고, 같은 입력의 지금 결과가 글자까지 같은지 본다. 실수는 16진 표기로 남겨 반올림
 * 차이도 잡는다.
 */
class GemSwapSupportOracleTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();
  private static final Instant AT = Instant.parse("2026-12-01T09:00:00Z");
  static final String ORACLE = "specup/support-swap-oracle.txt";

  private static final List<String> OPTIONS = List.of("아군 공격 강화", "아군 피해 강화", "낙인력", "공격력");

  private final CombatPowerSimulationService simulator = mock(CombatPowerSimulationService.class);

  /** 젬·종류마다 다른 평가표: 기본 포인트·의지력 하한·상태 옵션 레벨이 다르다. */
  private static CombatPowerSimulationService.GemSwapEvaluator evaluator(int gem, String type) {
    int seed = gem * 7 + type.length() * 3 + type.charAt(0) % 5;
    var core = new double[6];
    for (int p = 1; p <= 5; p++) core[p] = 1 + 0.002 * p;
    var gems = new java.util.HashMap<String, double[][]>();
    for (int i = 0; i < OPTIONS.size(); i++)
      for (int j = i + 1; j < OPTIONS.size(); j++) {
        var table = new double[6][6];
        for (int a = 1; a <= 5; a++) for (int b = 1; b <= 5; b++) table[a][b] = 1 + 0.001 * (a + b);
        gems.put(
            CombatPowerSimulationService.GemSwapEvaluator.pairKey(OPTIONS.get(i), OPTIONS.get(j)),
            table);
      }
    var levels =
        Map.of(
            "아군 공격 강화", 10 + seed % 4,
            "아군 피해 강화", 20 + seed % 3,
            "낙인력", 5 + seed % 5,
            "공격력", 7);
    return new CombatPowerSimulationService.GemSwapEvaluator(
        0,
        gem,
        type,
        OPTIONS,
        1 + seed % 3,
        new int[6],
        List.of(core),
        List.of(Map.copyOf(gems)),
        new int[] {9 + seed % 3},
        null,
        java.util.Collections.singletonList(levels));
  }

  private static final CharacterLoadout.GridSlot CORE =
      new CharacterLoadout.GridSlot(
          0,
          null,
          "질서의 해 코어 : 시험",
          10,
          "유물",
          List.of(
              new CharacterLoadout.GridGem(0, null, true, "영웅"),
              new CharacterLoadout.GridGem(1, null, true, "희귀"),
              new CharacterLoadout.GridGem(2, null, true, "영웅")),
          null,
          null);

  private static List<ArkGridGemPriceService.Price> prices() {
    var list = new ArrayList<ArkGridGemPriceService.Price>();
    long step = 0;
    for (var type : GemRankingService.ORDER_TYPES) {
      list.add(new ArkGridGemPriceService.Price(1, type, "영웅", 90_000 + 7_000 * step, AT));
      list.add(new ArkGridGemPriceService.Price(2, type, "희귀", 20_000 + 3_000 * step, AT));
      step++;
    }
    return list;
  }

  /** 둘째 경우: 혼돈 코어, 젬 등급이 다르고(희귀·영웅·희귀) 목표 점수도 다르다. 혼돈 젬 종류마다 값이 다르다. */
  static final String ORACLE_CHAOS = "specup/support-swap-oracle-chaos.txt";

  private static final CharacterLoadout.GridSlot CHAOS_CORE =
      new CharacterLoadout.GridSlot(
          1,
          null,
          "혼돈의 달 코어 : 시험",
          14,
          "유물",
          List.of(
              new CharacterLoadout.GridGem(0, null, true, "희귀"),
              new CharacterLoadout.GridGem(1, null, true, "영웅"),
              new CharacterLoadout.GridGem(2, null, true, "희귀")),
          null,
          null);

  private static List<ArkGridGemPriceService.Price> chaosPrices() {
    var list = new ArrayList<ArkGridGemPriceService.Price>();
    long step = 0;
    for (var type : GemRankingService.CHAOS_TYPES) {
      list.add(new ArkGridGemPriceService.Price(1, type, "영웅", 110_000 + 9_000 * step, AT));
      list.add(new ArkGridGemPriceService.Price(2, type, "희귀", 18_000 + 4_000 * step, AT));
      step++;
    }
    return list;
  }

  /** 정해진 순서로 더하는 Δ서포터 점수(끝마다 값이 다르게). 부른 수를 센다. */
  private static final class Valuer implements CorePointPricing.SupportValuer {
    final AtomicInteger calls = new AtomicInteger();

    @Override
    public Double expectedDelta(Map<CorePointPricing.Outcome, Double> outcomes) {
      calls.incrementAndGet();
      double sum = 0;
      for (var entry :
          outcomes.entrySet().stream()
              .sorted(Comparator.comparing(e -> e.getKey().toString()))
              .toList()) {
        var key = entry.getKey();
        double value =
            0.11 * key.point()
                + 0.031 * key.allyAttack()
                + 0.017 * key.allyDamage()
                + 0.023 * key.brand()
                - 1.7;
        sum += entry.getValue() * value;
      }
      return sum;
    }
  }

  static String render(Map<Integer, CorePointPricing.Swap> swaps) {
    var out = new StringBuilder();
    for (var entry : swaps.entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
      var swap = entry.getValue();
      out.append("target=")
          .append(entry.getKey())
          .append(" cost=")
          .append(swap.cost())
          .append(" gain=")
          .append(Double.toHexString(swap.expectedGainPct()))
          .append(" gem=")
          .append(swap.gemIndex())
          .append(" type=")
          .append(swap.type())
          .append(" grade=")
          .append(swap.grade())
          .append('\n');
      if (swap.outcomes() == null) out.append("  outcomes=null\n");
      else
        swap.outcomes().entrySet().stream()
            .sorted(Comparator.comparing(e -> e.getKey().toString()))
            .forEach(
                e ->
                    out.append("  ")
                        .append(e.getKey())
                        .append('=')
                        .append(Double.toHexString(e.getValue()))
                        .append('\n'));
    }
    return out.toString();
  }

  @Test
  void 서포터_교체_비용과_끝_분포는_고치기_전_결과와_글자까지_같다() throws Exception {
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString()))
        .thenAnswer(call -> evaluator(call.getArgument(2), call.getArgument(3)));
    ArkGridGemPriceSource source = GemSwapSupportOracleTest::prices;
    var pricing = new GemSwapCorePointPricing(simulator, source);
    var valuer = new Valuer();
    var swaps = pricing.swaps(supporter(), CORE, List.of(11, 12, 13, 14, 15, 16), valuer);
    var actual = render(swaps);
    // 고치기 전 코드로 이 파일을 만든다(build 아래에 남김): 바꾼 코드가 같은 글을 내는지 비교한다.
    var written = Path.of("build", "support-swap-actual.txt");
    Files.createDirectories(written.getParent());
    Files.writeString(written, actual, StandardCharsets.UTF_8);
    assertThat(swaps).isNotEmpty();
    var oracle = new ClassPathResource(ORACLE);
    assertThat(oracle.exists()).as("oracle " + ORACLE).isTrue();
    // 작업 사본의 줄 끝(CRLF)과 상관없이 비교한다.
    assertThat(actual)
        .isEqualTo(oracle.getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n"));
    // Δ서포터 점수를 매긴 수(젬 × 종류 × 등급 × 목표 가운데 성공할 수 있는 것) — 바꾼 뒤에도 같다.
    assertThat(valuer.calls.get()).isPositive();
    Files.writeString(
        Path.of("build", "support-swap-calls.txt"),
        String.valueOf(valuer.calls.get()),
        StandardCharsets.UTF_8);
  }

  /** 둘째 경우(PM 총괄 12-05 요청 범위 넓힘): 혼돈 코어·다른 젬 등급·다른 목표에서도 고치기 전 결과와 글자까지 같다. */
  @Test
  void 혼돈_코어와_다른_젬_등급에서도_고치기_전_결과와_글자까지_같다() throws Exception {
    when(simulator.gemSwapEvaluator(any(), anyInt(), anyInt(), anyString()))
        .thenAnswer(call -> evaluator(call.getArgument(2), call.getArgument(3)));
    ArkGridGemPriceSource source = GemSwapSupportOracleTest::chaosPrices;
    var pricing = new GemSwapCorePointPricing(simulator, source);
    var swaps =
        pricing.swaps(supporter(), CHAOS_CORE, List.of(15, 16, 17, 18, 19, 20), new Valuer());
    var actual = render(swaps);
    var written = Path.of("build", "support-swap-actual-chaos.txt");
    Files.createDirectories(written.getParent());
    Files.writeString(written, actual, StandardCharsets.UTF_8);
    assertThat(swaps).isNotEmpty();
    var oracle = new ClassPathResource(ORACLE_CHAOS);
    assertThat(oracle.exists()).as("oracle " + ORACLE_CHAOS).isTrue();
    assertThat(actual)
        .isEqualTo(oracle.getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n"));
  }

  /** 만든 시간 지표의 role 태그(PM 총괄 12-05): 이 서포터는 support로 나뉜다(딜러는 dealer, 통합 시험). */
  @Test
  void 만든_시간_role_태그는_서포터면_support다() throws Exception {
    assertThat(SpecUpService.guideRole(supporter())).isEqualTo(SpecUpService.GUIDE_ROLE_SUPPORT);
  }

  private static CharacterResult supporter() throws Exception {
    var raw =
        MAPPER
            .readTree(
                new ClassPathResource("kraken-score/l07.json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    var profile =
        new CharacterProfile(
            "코어비용",
            "서버",
            "바드",
            70,
            new BigDecimal("1770.00"),
            new BigDecimal("4070.75"),
            null,
            null,
            null,
            null,
            List.of());
    return new CharacterResult(
        CharacterTestFixture.details(profile, ArmoryRawFixtures.loadout(raw), List.of()), AT);
  }
}
