package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import com.loakraken.market.application.AuctionPort.AuctionCell;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.MarketAuctionService.GemCell;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.json.JsonMapper;

/**
 * 추천 순서·목표 경로의 계산 시간(PM 총괄 12-06): 경로 하나에서 후보마다 시뮬레이터 계산 모델(보석·재련·팔찌)을 다시 만들지 않고 처음 쓸 때 한 번 만들어 나눠
 * 쓴다. 큰 장비(전체 원문 표본)로 추천 순서(효율·Δ·크라켄 점수)·목표 경로·단계 상세를 부르고, 그동안 나눠 쓴 모델로 잰 결과가 모두 모델을 새로 만들어 잰 결과와
 * 같은지(값·자릿수까지) 본다. 공식 호출 0.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spec-up.enabled=true",
      "kraken-score.enabled=true",
      "combat-power-sim.enabled=true",
      "spec-up.support-order.enabled=true"
    })
class SpecUpPathSharedModelsIntegrationTest {
  private static final String SERVER = "경로모델서버";
  private static final String NAME = "경로모델";
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;
  @MockitoSpyBean CombatPowerSimulationService simulator;
  @MockitoSpyBean com.loakraken.market.application.MarketCache marketCache;

  private final JsonMapper mapper = new JsonMapper();

  /** 나눠 쓴 모델로 잰 시뮬레이션 한 번. */
  private record Call(
      CharacterResult snapshot,
      List<CombatPowerSimulationService.Change> changes,
      CombatPowerSimulationService.Result result) {}

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    for (var pattern : List.of("*경로모델*", "spec-up:v3:goal:*", "spec-up:v2:path:*")) {
      var keys = redis.keys(pattern);
      if (keys != null && !keys.isEmpty()) redis.delete(keys);
    }
  }

  /**
   * 각인서 시세는 요청 하나에서 한 번 읽는다(PM 총괄 12-06 (a)): 결과 캐시 키와 후보 비용·아이콘이 같은 시세 스캔을 보고, 단계마다 캐시를 다시 읽지 않는다.
   * 시세 스캔은 요청의 스냅숏 묶음(재료·각인서와 함께 저장소 왕복 한 번) 하나로 읽고, 키마다 따로 읽지 않는다([B2]).
   */
  @Test
  void 추천_순서_한_번은_각인서_시세와_아이콘을_한_번만_읽는다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells());
    search();
    Mockito.clearInvocations(marketCache);

    var response = get("/api/v1/characters/spec-up/path?characterName=" + encode(NAME));

    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(mapper.readTree(response.body()).at("/data/steps").size()).isGreaterThan(1);
    Mockito.verify(marketCache, Mockito.times(1)).snapshotBatch();
    Mockito.verify(marketCache, Mockito.never()).findRelicBooks();
    Mockito.verify(marketCache, Mockito.atMost(1)).findRelicBookIcons();
  }

  @Test
  void 경로마다_계산_모델을_한_번_만들어_나눠_써도_후보마다_새로_만든_결과와_같다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells());
    search();

    var calls = Collections.synchronizedList(new ArrayList<Call>());
    var builds = new AtomicInteger();
    doAnswer(
            invocation -> {
              var result = (CombatPowerSimulationService.Result) invocation.callRealMethod();
              List<CombatPowerSimulationService.Change> changes = invocation.getArgument(2);
              calls.add(new Call(invocation.getArgument(0), List.copyOf(changes), result));
              return result;
            })
        .when(simulator)
        .simulate(
            any(CharacterResult.class), any(CombatPowerSimulationService.Models.class), anyList());
    doAnswer(
            invocation -> {
              builds.incrementAndGet();
              return invocation.callRealMethod();
            })
        .when(simulator)
        .models(any(CharacterResult.class));

    for (var query :
        List.of(
            "/api/v1/characters/spec-up/path?characterName=",
            "/api/v1/characters/spec-up/path?sort=DELTA&characterName=",
            "/api/v1/characters/spec-up/path?sort=KRAKEN&characterName=",
            "/api/v1/characters/spec-up/path/steps/1?characterName=",
            "/api/v1/characters/spec-up/goal?targetCombatPower=4300&characterName=")) {
      var response = get(query + encode(NAME));
      assertThat(response.statusCode()).as(query + " " + response.body()).isEqualTo(200);
      SiteNames.assertAbsent(response.body());
    }
    var recorded = List.copyOf(calls);
    int built = builds.get();
    Mockito.reset(simulator);

    // 큰 장비라 후보가 많다: 후보마다 모델을 다시 만들던 때는 잰 횟수만큼 만들었다.
    assertThat(recorded).hasSizeGreaterThan(100);
    assertThat(built).isLessThan(recorded.size() / 10);
    for (var call : recorded)
      assertThat(simulator.simulate(call.snapshot(), call.changes()))
          .as("%s", call.changes())
          .isEqualTo(call.result());

    // 보석 비 기억(PM 총괄 12-06 (b)): 기록한 호출을 모두 계산 모델 하나로 다시 재도 결과가 같고, 보석 모델의 비는 (칸, 레벨) 조합(도는
    // 순서까지)마다 한 번만 계산한다.
    var first = recorded.getFirst().snapshot();
    var fresh = simulator.models(first);
    var gem = Mockito.spy(fresh.gem());
    // 단계 기억은 확인 기억으로: 꺼낼 때마다 다시 계산해 기억한 결과와 다르면 실패한다(PM 총괄 12-08 컷 2).
    var shared =
        new CombatPowerSimulationService.Models(
            gem,
            fresh.refine(),
            fresh.bracelet(),
            null,
            CombatPowerSimulationService.Ratios.checked(gem, fresh.refine(), fresh.bracelet()));
    int replayed = 0;
    for (var call : recorded) {
      if (!call.snapshot().equals(first)) continue;
      assertThat(simulator.simulate(call.snapshot(), shared, call.changes()))
          .as("%s", call.changes())
          .isEqualTo(call.result());
      replayed++;
    }
    assertThat(replayed).isGreaterThan(100);
    var ratioKeys =
        Mockito.mockingDetails(gem).getInvocations().stream()
            .filter(invocation -> invocation.getMethod().getName().equals("ratio"))
            .map(
                invocation -> {
                  java.util.Map<Integer, Integer> levels = invocation.getArgument(0);
                  return List.copyOf(
                      levels.entrySet().stream()
                          .map(e -> java.util.Map.entry(e.getKey(), e.getValue()))
                          .toList());
                })
            .toList();
    assertThat(ratioKeys).isNotEmpty();
    assertThat(ratioKeys).doesNotHaveDuplicates();

    // 단계 기억(PM 총괄 12-08 컷 2): 위에서 모델 하나로 다시 잰 호출은 후보마다 앞 단계를 처음부터 다시 재므로 같은 단계가 거듭 나온다. 결과는 새로 만든
    // 모델로 잰 것과 같고(위), 꺼낸 단계마다 다시 계산한 결과와 같았으며(확인 기억), 단계는 한 번씩만 계산했고(한도 안), 계산한 것보다 꺼낸 것이 많다.
    var ratios = shared.ratios();
    assertThat(ratios.size()).isPositive().isLessThan(CombatPowerSimulationService.Ratios.CAP);
    assertThat(ratios.computed()).isEqualTo(ratios.size());
    assertThat(ratios.hits()).isGreaterThan(ratios.computed());
  }

  /**
   * 스펙업 목록(PM 총괄 12-07 컷 2): 후보마다 계산 모델을 다시 만들지 않고 목록 하나에서 한 번 만들어 나눠 쓴다. 목록에서 잰 모든 호출은 모델을 새로 만들어
   * 잰 결과와 같다.
   */
  @Test
  void 스펙업_목록_한_번은_계산_모델을_한_번_만들고_후보마다_새로_만든_결과와_같다() throws Exception {
    // 다른 시험이 남긴 목록 캐시와 겹치지 않게 시세 관측 시각을 바꾼다(목록 캐시 키에 든다).
    when(auctions.cachedGems()).thenReturn(gemCells(Instant.parse("2026-10-11T08:00:00Z")));
    search();

    var calls = Collections.synchronizedList(new ArrayList<Call>());
    var builds = new AtomicInteger();
    doAnswer(
            invocation -> {
              var result = (CombatPowerSimulationService.Result) invocation.callRealMethod();
              List<CombatPowerSimulationService.Change> changes = invocation.getArgument(2);
              calls.add(new Call(invocation.getArgument(0), List.copyOf(changes), result));
              return result;
            })
        .when(simulator)
        .simulate(
            any(CharacterResult.class), any(CombatPowerSimulationService.Models.class), anyList());
    doAnswer(
            invocation -> {
              builds.incrementAndGet();
              return invocation.callRealMethod();
            })
        .when(simulator)
        .models(any(CharacterResult.class));

    var response = get("/api/v1/characters/spec-up?characterName=" + encode(NAME));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    SiteNames.assertAbsent(response.body());
    var recorded = List.copyOf(calls);
    int built = builds.get();
    Mockito.reset(simulator);

    // 큰 장비라 전투력을 재는 후보가 많다: 후보마다 모델을 다시 만들던 때는 잰 횟수만큼 만들었다.
    assertThat(recorded).hasSizeGreaterThan(20);
    assertThat(built).isEqualTo(1);
    for (var call : recorded)
      assertThat(simulator.simulate(call.snapshot(), call.changes()))
          .as("%s", call.changes())
          .isEqualTo(call.result());
  }

  private static List<GemCell> gemCells() {
    return gemCells(Instant.parse("2026-10-11T07:00:00Z"));
  }

  private static List<GemCell> gemCells(Instant at) {
    var cells = new ArrayList<GemCell>();
    for (var kind : List.of("겁화", "작열"))
      for (int level = 10; level >= 1; level--) {
        long price =
            level == 10
                ? 3_000_000
                : level == 9 ? 1_000_000 : level == 8 ? 400_000 : 10_000L * level;
        cells.add(
            new GemCell(
                kind,
                level,
                level + "레벨 " + kind + "의 보석",
                new AuctionCell(price, 5, at),
                null,
                MarketAuctionService.Status.READY));
      }
    return cells;
  }

  private void search() throws Exception {
    var raw =
        mapper
            .readTree(
                new ClassPathResource("kraken-score/l01.json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    // 공식 응답처럼 아크 그리드 칸·젬에 Index·IsActive를 넣는다(코어 줄 시험과 같음).
    int index = 0;
    for (var slot : raw.path("ArkGrid").path("Slots")) {
      if (!slot.has("Index")) ((tools.jackson.databind.node.ObjectNode) slot).put("Index", index++);
      int gem = 0;
      for (var each : slot.path("Gems")) {
        var node = (tools.jackson.databind.node.ObjectNode) each;
        if (!node.has("Index")) node.put("Index", gem);
        if (!node.has("IsActive")) node.put("IsActive", true);
        gem++;
      }
    }
    var profile =
        new CharacterProfile(
            NAME,
            SERVER,
            "블레이드",
            70,
            new BigDecimal("1770.00"),
            new BigDecimal("4070.75"),
            null,
            null,
            null,
            null,
            List.of());
    var details = CharacterTestFixture.details(profile, ArmoryRawFixtures.loadout(raw), List.of());
    when(detailsPort.fetch(anyString()))
        .thenReturn(new FetchedCharacter(details, "{}", "[]", KrakenScoreInputMapper.from(raw)));
    assertThat(get("/api/v1/characters/search?characterName=" + encode(NAME)).statusCode())
        .isEqualTo(200);
  }

  private HttpResponse<String> get(String pathAndQuery) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
