package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

import com.loakraken.TestcontainersConfiguration;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.AuctionPort;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.MarketCache;
import com.loakraken.market.application.RefiningMaterialScan;
import com.loakraken.market.application.RelicBookScan;
import com.loakraken.market.domain.AuctionCatalog;
import com.loakraken.market.domain.MarketPrice;
import com.loakraken.specup.domain.FreeCurrency;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 줄 상세는 찾는 줄 하나만 계산한다(PM 총괄 12-07 S11). 그래도 상세의 값(그 줄, 공식 전투력 전후, 캐릭터 이름·수집 시각, 목록 전체에서 가장 이른 시세 관측
 * pricesAt)은 목록 전체를 만들 때의 그 줄과 글자까지 같아야 한다.
 *
 * <ul>
 *   <li>원문 열두 개(딜러·서포터, 아크 그리드 있음) × 작열 보석 포함/빼기 × 0골드 재료 없음/하나 × 연마 칸 채움/비움. 경우마다 전체 목록의 모든 줄 id로
 *       상세를 불러, 전체 목록의 그 줄과 바이트로 비교한다. 연마 칸을 채운 경우 연마 시세가 다른 시세보다 일러 pricesAt이 연마 줄에서 온다(거른 길이 연마
 *       줄을 빼면 이 시험이 실패한다).
 *   <li>목록에서 빠진 줄(작열 보석을 뺄 때의 작열 보석 줄)은 상세도 404다.
 *   <li>상세 하나는 전투력 계산을 그 줄 한 번만 한다(다른 줄을 계산하지 않음).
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
      "spec-up.polish-path.enabled=true",
      "spec-up.advanced-refine-cost.enabled=true"
    })
class SpecUpDetailOneRowTest {
  private static final String NAME = "한줄상세";
  private static final Instant AT = Instant.parse("2026-12-07T06:00:00Z");
  private static final List<String> FIXTURES =
      List.of("l01", "l02", "l03", "l04", "l05", "l06", "l07", "m01", "m02", "m03", "m04", "m05");
  private static final JsonMapper MAPPER = new JsonMapper();

  @Autowired SpecUpService specUp;
  @Autowired SpecUpDetailService details;
  @Autowired StringRedisTemplate redis;
  @MockitoSpyBean CombatPowerSimulationService simulator;
  @MockitoSpyBean MarketCache marketCache;
  @MockitoSpyBean AuctionPort auctionStore;
  @MockitoSpyBean MarketAuctionService auctions;

  private volatile boolean polishFilled;

  @BeforeEach
  void 준비() {
    clearMarket();
    polishFilled = false;
    // 연마 칸을 채운 경우: 칸마다 정해진 값, 관측 시각은 다른 시세(AT)보다 이르다.
    doAnswer(
            invocation -> {
              if (!polishFilled) return invocation.callRealMethod();
              List<?> lines = invocation.getArgument(1);
              int hash = Math.abs((invocation.getArgument(0) + "|" + lines).hashCode());
              return new MarketAuctionService.PolishPrice(
                  MarketAuctionService.PolishStatus.OK,
                  100_000L + hash % 900_000,
                  AT.minusSeconds(60 + hash % 3_600));
            })
        .when(auctions)
        .polishPrice(anyString(), anyList(), any());
  }

  @AfterEach
  void 정리() {
    clearMarket();
  }

  private void clearMarket() {
    var keys = redis.keys("market:*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  @Test
  void 상세는_모든_원문_모든_줄에서_전체_목록의_그_줄과_같다() throws Exception {
    int compared = 0;
    boolean polishPricesAt = false;
    var kinds = new java.util.TreeSet<String>();
    for (var fixture : FIXTURES) {
      var snapshot = snapshot(fixture);
      doReturn(snapshot).when(simulator).snapshot(NAME);
      seedMarket(snapshot);
      for (boolean filled : new boolean[] {false, true}) {
        polishFilled = filled;
        for (var free : List.of(Set.<FreeCurrency>of(), Set.of(FreeCurrency.LEAPSTONE)))
          for (boolean cooldown : new boolean[] {true, false}) {
            var label = fixture + " filled=" + filled + " free=" + free + " cooldown=" + cooldown;
            var full =
                specUp.guide(
                    snapshot, SpecUpService.Sort.DELTA, Integer.MAX_VALUE, cooldown, true, free);
            var ids = full.candidates().stream().map(SpecUpService.Candidate::id).toList();
            // 같은 id 줄이 둘이면 상세는 정렬로 첫 줄을 고른다. 지금 원문에서는 겹치지 않는다(겹치면 이 시험이 먼저 알린다).
            assertThat(ids).as(label).doesNotHaveDuplicates();
            for (var candidate : full.candidates()) {
              var detail = details.detail(NAME, candidate.id(), cooldown, free);
              assertThat(json(detail))
                  .as("%s id=%s", label, candidate.id())
                  .isEqualTo(json(expected(full, candidate)));
              kinds.add(candidate.kind());
              compared++;
            }
            if (filled && full.pricesAt() != null && full.pricesAt().isBefore(AT.minusSeconds(59)))
              polishPricesAt = true;
          }
      }
    }
    // 시험이 가르는 값인지: 연마 칸을 채우면 pricesAt이 연마 줄에서 오고, 거르는 종류(스톤·코어·카르마)와 남기는 종류가 모두 나온다.
    assertThat(polishPricesAt).isTrue();
    assertThat(kinds)
        .contains(
            "GEM_LEVEL",
            "EQUIPMENT_REFINE",
            "ENGRAVING_LEVEL",
            "POLISH",
            "ABILITY_STONE",
            "ARK_GRID_CORE",
            "KARMA_LEVEL");
    assertThat(compared).isGreaterThan(FIXTURES.size() * 8 * 20);
  }

  @Test
  void 목록에서_빠진_작열_보석_줄은_상세도_404다() throws Exception {
    var snapshot = snapshot("l01");
    doReturn(snapshot).when(simulator).snapshot(NAME);
    seedMarket(snapshot);
    var all =
        specUp.guide(snapshot, SpecUpService.Sort.DELTA, Integer.MAX_VALUE, true, true, Set.of());
    var cooldown =
        all.candidates().stream()
            .filter(candidate -> "COOLDOWN".equals(candidate.gemType()))
            .map(SpecUpService.Candidate::id)
            .findFirst();
    assertThat(cooldown).as("작열 보석 줄이 있는 원문").isPresent();
    assertThat(details.detail(NAME, cooldown.get(), true, Set.of()).candidate().id())
        .isEqualTo(cooldown.get());
    assertThatThrownBy(() -> details.detail(NAME, cooldown.get(), false, Set.of()))
        .isInstanceOf(BusinessException.class)
        .extracting(exception -> ((BusinessException) exception).errorCode())
        .isEqualTo(SpecUpErrorCode.SPEC_UP_CANDIDATE_NOT_FOUND);
    assertThatThrownBy(() -> details.detail(NAME, "GEM_LEVEL:99:99", true, Set.of()))
        .isInstanceOf(BusinessException.class);
  }

  @Test
  void 상세_하나는_전투력_계산을_그_줄_한_번만_한다() throws Exception {
    var snapshot = snapshot("l01");
    doReturn(snapshot).when(simulator).snapshot(NAME);
    seedMarket(snapshot);
    var all =
        specUp.guide(snapshot, SpecUpService.Sort.DELTA, Integer.MAX_VALUE, true, true, Set.of());
    var gem =
        all.candidates().stream()
            .filter(candidate -> "GEM_LEVEL".equals(candidate.kind()))
            .filter(candidate -> "OK".equals(candidate.status()))
            .findFirst()
            .orElseThrow();
    // 목록은 전투력 계산을 줄마다 한다(시험이 가르는 값인지).
    Mockito.clearInvocations(simulator);
    specUp.guide(snapshot, SpecUpService.Sort.DELTA, Integer.MAX_VALUE, true, true, Set.of());
    assertThat(simulations()).isGreaterThan(10);

    Mockito.clearInvocations(simulator);
    var detail = details.detail(NAME, gem.id(), true, Set.of());
    assertThat(detail.candidate()).isEqualTo(gem);
    assertThat(simulations()).as("상세 하나의 전투력 계산 수").isEqualTo(1);
  }

  /** 전투력 계산(시뮬레이터 simulate·연마 교체) 부른 수. */
  private long simulations() {
    return Mockito.mockingDetails(simulator).getInvocations().stream()
        .filter(invocation -> invocation.getMethod().getName().startsWith("simulate"))
        .count();
  }

  /** 전체 목록에서 그 줄을 찾았을 때의 상세 값(목록에서 오는 부분). */
  private static List<Object> expected(SpecUpService.Guide full, SpecUpService.Candidate row) {
    var before = full.combatPower();
    var after =
        before == null || row.deltaCombatPower() == null
            ? null
            : before.add(row.deltaCombatPower());
    return Arrays.asList(
        full.characterName(), full.fetchedAt(), full.pricesAt(), row, before, after);
  }

  private static String json(SpecUpDetailService.Detail detail) {
    return json(
        Arrays.asList(
            detail.characterName(),
            detail.fetchedAt(),
            detail.pricesAt(),
            detail.candidate(),
            detail.combatPowerBefore(),
            detail.combatPowerAfter()));
  }

  private static String json(List<Object> values) {
    return MAPPER.writeValueAsString(values);
  }

  /** 원문 하나의 캐릭터. 장신구에 거래 줄을 넣어 연마 시세를 읽게 한다(원문은 거래 줄이 잘려 있다). */
  private static CharacterResult snapshot(String fixture) throws Exception {
    var raw =
        MAPPER
            .readTree(
                new ClassPathResource("kraken-score/" + fixture + ".json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    for (var equipment : raw.path("ArmoryEquipment")) {
      if (!List.of("목걸이", "귀걸이", "반지").contains(equipment.path("Type").asText())) continue;
      var elements = new ArrayList<JsonNode>();
      MAPPER.readTree(equipment.path("Tooltip").asText()).forEach(elements::add);
      var out = MAPPER.createObjectNode();
      int n = 0;
      for (var element : elements) {
        out.set(String.format("Element_%03d", n++), element);
        if ("ItemTitle".equals(element.path("type").asText())) {
          var trade = MAPPER.createObjectNode();
          trade.put("type", "SingleTextBox");
          trade.put("value", "<FONT SIZE='12'>거래 제한 아이템 레벨 1680</FONT>");
          out.set(String.format("Element_%03d", n++), trade);
        }
      }
      ((ObjectNode) equipment).put("Tooltip", MAPPER.writeValueAsString(out));
    }
    var profile =
        new com.loakraken.character.domain.CharacterProfile(
            NAME,
            "한줄상세서버",
            raw.path("ArmoryProfile").path("CharacterClassName").asText(),
            70,
            new BigDecimal("1770.00"),
            new BigDecimal("4070.75"),
            null,
            null,
            null,
            null,
            List.of());
    var details =
        com.loakraken.CharacterTestFixture.details(
            profile,
            com.loakraken.character.infrastructure.ArmoryRawFixtures.loadout(raw),
            List.of());
    return new CharacterResult(
        details, AT, null, com.loakraken.character.domain.KrakenScoreInputMapper.from(raw));
  }

  private final LinkedHashMap<String, MarketPrice> books = new LinkedHashMap<>();

  /** 보석 칸·재련 재료·이 캐릭터의 유물 각인서 시세(관측 AT). */
  private void seedMarket(CharacterResult snapshot) {
    for (var kind : AuctionCatalog.GEM_KINDS)
      for (int level = AuctionCatalog.MAX_GEM_LEVEL; level >= 1; level--) {
        var key =
            new AuctionPort.AuctionQuery(
                    AuctionCatalog.GEM_CATEGORY,
                    AuctionCatalog.TIER,
                    null,
                    AuctionCatalog.gemName(kind, level),
                    null,
                    List.of(),
                    1)
                .key();
        auctionStore.saveCell(key, new AuctionPort.AuctionCell(10_000L * level * level, 5, AT));
      }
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
    var rows =
        specUp.guide(snapshot, SpecUpService.Sort.DELTA, Integer.MAX_VALUE, true, true, Set.of());
    for (var candidate : rows.candidates()) {
      if (!candidate.id().startsWith("ENGRAVING_LEVEL:")) continue;
      var name = "유물 " + candidate.id().split(":")[1] + " 각인서";
      books.computeIfAbsent(
          name,
          key ->
              new MarketPrice(
                  100L + books.size(),
                  key,
                  "유물",
                  null,
                  1,
                  null,
                  null,
                  null,
                  new BigDecimal(12_000 + 100 * books.size())));
    }
    marketCache.saveRelicBooks(
        new RelicBookScan(AT, 1, List.copyOf(books.values())), Duration.ofMinutes(5));
  }

  private static MarketPrice material(long id, String name, int bundle, String currentMin) {
    return new MarketPrice(
        id, name, "영웅", null, bundle, null, null, null, new BigDecimal(currentMin));
  }
}
