package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

import com.loakraken.TestcontainersConfiguration;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.character.application.WarmupCharacterPort;
import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.AuctionPort;
import com.loakraken.market.application.MarketBoardScan;
import com.loakraken.market.application.MarketCache;
import com.loakraken.market.application.MarketSnapshotSource;
import com.loakraken.market.application.RefiningMaterialScan;
import com.loakraken.market.application.RelicBookScan;
import com.loakraken.market.domain.AuctionCatalog;
import com.loakraken.market.domain.MarketPrice;
import io.lettuce.core.RedisClient;
import io.lettuce.core.event.command.CommandFailedEvent;
import io.lettuce.core.event.command.CommandListener;
import io.lettuce.core.event.command.CommandStartedEvent;
import io.lettuce.core.event.command.CommandSucceededEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * 요청 하나의 시세 읽기(PM 총괄 12-07 S9a), 묶음 캐릭터(큰 장비)로 본다.
 *
 * <ul>
 *   <li>요청 하나의 시세 저장소 왕복 수(목록 새로 만듦·목록 캐시·줄 상세)를 고정한다. 같은 저장소를 다시 읽는 일이 돌아오면 이 시험이 실패한다.
 *   <li>막기(끄기)를 켜면 목록·줄 상세가 시세를 한 번도 읽지 않는다.
 *   <li>저장소가 계속 실패하면 답은 빈 저장소의 답과 같다(지금과 같음: 읽을 때마다 실패해 빈 값).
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
class SpecUpMarketReadsIntegrationTest {
  private static final String NAME = "시세읽기";
  private static final String SWITCHES = "market-reads-test";
  private static final Instant AT = Instant.parse("2026-12-07T06:00:00Z");

  /** 시험 스레드가 낸 시세 저장소(market:) 명령을 명령·키 묶음별로 센다. */
  static final class Census implements CommandListener {
    volatile Thread thread;
    final Map<String, Integer> counts = new ConcurrentHashMap<>();

    @Override
    public void commandStarted(CommandStartedEvent event) {
      if (Thread.currentThread() != thread) return;
      var command = event.getCommand();
      var args = command.getArgs() == null ? "" : command.getArgs().toCommandString();
      var first = args.split(" ")[0].replaceAll("^key<|>$", "");
      if (!first.startsWith("market:")) return;
      counts.merge(command.getType() + " " + family(first), 1, Integer::sum);
    }

    @Override
    public void commandSucceeded(CommandSucceededEvent event) {}

    @Override
    public void commandFailed(CommandFailedEvent event) {}

    /** market:v1:auction-cell:해시 → market:v1:auction-cell. */
    static String family(String key) {
      var parts = key.split(":");
      return String.join(":", java.util.Arrays.copyOf(parts, Math.min(3, parts.length)));
    }
  }

  static final Census CENSUS = new Census();
  private static volatile boolean listening;

  @Autowired SpecUpService specUp;
  @Autowired SpecUpDetailService details;
  @Autowired WarmupCharacterPort sample;
  @Autowired RedisConnectionFactory factory;
  @Autowired StringRedisTemplate redis;
  @Autowired ConfigurableEnvironment environment;
  @Autowired MeterRegistry meters;
  @MockitoSpyBean CombatPowerSimulationService simulator;
  @MockitoSpyBean MarketCache marketCache;
  @MockitoSpyBean AuctionPort auctionStore;

  private CharacterResult snapshot;

  @BeforeEach
  void 준비() {
    if (!listening) {
      var lettuce = (LettuceConnectionFactory) factory;
      ((RedisClient) lettuce.getNativeClient()).addListener(CENSUS);
      // 듣는 쪽은 연결할 때 붙는다: 지금 연결을 버려 다음 연결이 듣게 한다.
      lettuce.resetConnection();
      listening = true;
    }
    clearMarket();
    snapshot = sample.sample();
    doReturn(snapshot).when(simulator).snapshot(NAME);
  }

  @AfterEach
  void 정리() {
    environment.getPropertySources().remove(SWITCHES);
    specUp.rebindSwitchesForTest();
    clearMarket();
  }

  private void clearMarket() {
    var keys = redis.keys("market:*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  /** 시험 스레드가 work 동안 낸 시세 저장소 명령 수(명령·키 묶음별). */
  private Map<String, Integer> census(Runnable work) {
    CENSUS.counts.clear();
    CENSUS.thread = Thread.currentThread();
    try {
      work.run();
    } finally {
      CENSUS.thread = null;
    }
    return new TreeMap<>(CENSUS.counts);
  }

  private <T> T census(Supplier<T> work, Map<String, Integer> out) {
    var result = new Object[1];
    out.putAll(census(() -> result[0] = work.get()));
    @SuppressWarnings("unchecked")
    var typed = (T) result[0];
    return typed;
  }

  private double outcome(String outcome) {
    return meters.counter("loakraken.spec_up.guide", "outcome", outcome).count();
  }

  private SpecUpService.Guide list() {
    return specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 5, null, false, Set.of());
  }

  private SpecUpService.Guide rows() {
    return specUp.guide(
        snapshot, SpecUpService.Sort.DELTA, Integer.MAX_VALUE, true, true, Set.of());
  }

  /** 줄 상세에 쓸 줄: 보석 레벨(보석 시세), 재련(재료 시세), 유물 각인서 각인(각인서 시세) 하나씩. */
  private List<String> detailIds(SpecUpService.Guide guide) {
    var ids = new ArrayList<String>();
    for (var kind : List.of("GEM_LEVEL", "EQUIPMENT_REFINE", "ENGRAVING_LEVEL"))
      guide.candidates().stream()
          .filter(candidate -> candidate.kind().equals(kind))
          .filter(candidate -> !kind.equals("ENGRAVING_LEVEL") || "유물".equals(candidate.grade()))
          .findFirst()
          .ifPresent(candidate -> ids.add(candidate.id()));
    assertThat(ids).hasSize(3);
    return ids;
  }

  @Test
  void 요청_하나의_시세_저장소_왕복_수는_저장소마다_고정이다() {
    seedMarket();
    double computed = outcome("computed");
    double hits = outcome("cache_hit");

    var fresh = new TreeMap<String, Integer>();
    var built = census(this::list, fresh);
    assertThat(outcome("computed") - computed).as("새로 만듦").isEqualTo(1);
    var hit = new TreeMap<String, Integer>();
    assertThat(census(this::list, hit)).isEqualTo(built);
    assertThat(outcome("cache_hit") - hits).as("캐시에서 꺼냄").isEqualTo(1);

    var ids = detailIds(rows());
    var gemDetail = census(() -> details.detail(NAME, ids.get(0)));
    var refineDetail = census(() -> details.detail(NAME, ids.get(1)));
    var bookDetail = census(() -> details.detail(NAME, ids.get(2)));

    // 저장소 읽기 한 번 = 왕복 하나(아크 그리드 젬은 젬 순위 스냅숏이 없으면 보드 캐시까지 둘). 목록 새로 만듦은 만들기 전 지문(만들기가 같이 씀)과
    // 만든 뒤 지문(새로 읽음)으로 저장소마다 두 번, 각인서 아이콘은 만들기 안에서 한 번. 시세 스냅숏 세 키는 한 벌에 MGET 한 번이다(#1418, 첫 키가
    // 재련 재료라 그 이름으로 센다). 젬 순위 스냅숏은 비어 있어 MGET이 빈 값을 주고, 없는 키로 읽어 보드 캐시를 GET한다.
    org.assertj.core.api.SoftAssertions.assertSoftly(
        soft -> {
          soft.assertThat(fresh)
              .as("목록 새로 만듦")
              .isEqualTo(
                  Map.of(
                      "GET market:v1:board-scan", 2,
                      "MGET market:v1:refining-materials", 2,
                      "HGETALL market:v1:relic-book-icons", 1,
                      "MGET market:v1:auction-cell", 2));
          // 캐시에서 꺼낸 목록은 만들기 전 지문 한 번(각인서는 관측 시각만 봐 아이콘은 읽지 않음).
          soft.assertThat(hit)
              .as("목록 캐시")
              .isEqualTo(
                  Map.of(
                      "GET market:v1:board-scan", 1,
                      "MGET market:v1:refining-materials", 1,
                      "MGET market:v1:auction-cell", 1));
          // 줄 상세는 지문이 없고, 목록과 내역이 같은 읽기를 쓴다. 이 캐릭터의 코어는 젬 교체 비용까지 가지 않아 젬 시세를 읽지 않는다(코어마다
          // 한 번이 아니라 요청에 한 번인 것은 SpecUpMarketReadsTest가 본다).
          var row =
              Map.of(
                  "MGET market:v1:refining-materials", 1,
                  "HGETALL market:v1:relic-book-icons", 1,
                  "MGET market:v1:auction-cell", 1);
          soft.assertThat(gemDetail).as("줄 상세(보석)").isEqualTo(row);
          soft.assertThat(refineDetail).as("줄 상세(재련)").isEqualTo(row);
          // 각인서 내역도 목록과 같은 각인서 한 벌을 쓴다(코드 리뷰 #1403 P3-2).
          soft.assertThat(bookDetail).as("줄 상세(각인서)").isEqualTo(row);
        });
  }

  @Test
  void 연마_칸은_목록_새로_만듦과_목록_캐시에서_MGET_한_번씩이다() throws Exception {
    seedMarket();
    var polished = polishSnapshot();
    java.util.function.Supplier<SpecUpService.Guide> own =
        () -> specUp.guide(polished, SpecUpService.Sort.EFFICIENCY, 5, null, false, Set.of());
    double hits = outcome("cache_hit");
    var fresh = new TreeMap<String, Integer>();
    var built = census(own, fresh);
    var hit = new TreeMap<String, Integer>();
    assertThat(census(own, hit)).isEqualTo(built);
    assertThat(outcome("cache_hit") - hits).isEqualTo(1);
    // 연마 줄이 시세 칸을 읽었다(거래 줄이 있어 비용을 정하려 함).
    assertThat(
            specUp
                .guide(polished, SpecUpService.Sort.DELTA, Integer.MAX_VALUE, true, true, Set.of())
                .candidates()
                .stream()
                .filter(candidate -> candidate.kind().equals("POLISH")))
        .isNotEmpty();

    // 연마 칸은 줄마다 GET이 아니라 만들 때 MGET 한 번, 캐시에서 꺼낼 때 읽은 칸 확인 MGET 한 번(보석 칸 MGET은 지문마다 하나).
    org.assertj.core.api.SoftAssertions.assertSoftly(
        soft -> {
          soft.assertThat(fresh).as("새로 만듦").doesNotContainKey("GET market:v1:auction-cell");
          soft.assertThat(fresh).as("새로 만듦").containsEntry("MGET market:v1:auction-cell", 3);
          soft.assertThat(hit).as("캐시").doesNotContainKey("GET market:v1:auction-cell");
          soft.assertThat(hit).as("캐시").containsEntry("MGET market:v1:auction-cell", 2);
        });
  }

  /** l01 원문 캐릭터에 장신구마다 거래 줄을 합성으로 넣은 것(원문은 거래 줄이 잘려 연마 시세를 읽지 않는다). */
  private CharacterResult polishSnapshot() throws Exception {
    var mapper = new tools.jackson.databind.json.JsonMapper();
    var raw =
        mapper
            .readTree(
                new org.springframework.core.io.ClassPathResource("kraken-score/l01.json")
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
            .path("raw");
    for (var equipment : raw.path("ArmoryEquipment")) {
      if (!List.of("목걸이", "귀걸이", "반지").contains(equipment.path("Type").asText())) continue;
      var elements = new ArrayList<tools.jackson.databind.JsonNode>();
      mapper.readTree(equipment.path("Tooltip").asText()).forEach(elements::add);
      var out = mapper.createObjectNode();
      int n = 0;
      for (var element : elements) {
        out.set(String.format("Element_%03d", n++), element);
        if ("ItemTitle".equals(element.path("type").asText())) {
          var trade = mapper.createObjectNode();
          trade.put("type", "SingleTextBox");
          trade.put("value", "<FONT SIZE='12'>거래 제한 아이템 레벨 1680</FONT>");
          out.set(String.format("Element_%03d", n++), trade);
        }
      }
      ((tools.jackson.databind.node.ObjectNode) equipment)
          .put("Tooltip", mapper.writeValueAsString(out));
    }
    var profile =
        new com.loakraken.character.domain.CharacterProfile(
            NAME,
            "시세읽기서버",
            "블레이드",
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

  @Test
  void 만드는_동안_코어_시세_읽기가_한_번_실패하면_그_목록은_캐시하지_않는다() {
    seedMarket();
    double notCached = outcome("not_cached");
    double hits = outcome("cache_hit");
    // 이 요청의 첫 아크 그리드 젬 시세 읽기만 실패한다(그 뒤는 저장소 그대로, 저장소는 비어 있음).
    doThrow(new QueryTimeoutException("시험: 저장소 시간 초과"))
        .doCallRealMethod()
        .when(marketCache)
        .findArkGridGemSnapshot();
    routeBatch(Set.of("core"));
    // 목록 캐시는 프로세스 안에 있어 다른 시험과 겹치지 않는 정렬·쿨 보석 조합을 쓴다.
    java.util.function.Supplier<SpecUpService.Guide> own =
        () -> specUp.guide(snapshot, SpecUpService.Sort.DELTA, 5, false, false, Set.of());
    var first = own.get();
    assertThat(outcome("not_cached") - notCached).as("두지 않음").isEqualTo(1);
    // 다음 요청은 새로 만든다(캐시에서 꺼내지 않음). 답은 같다.
    assertThat(own.get()).isEqualTo(first);
    assertThat(outcome("cache_hit") - hits).isZero();
    assertThat(own.get()).isEqualTo(first);
    assertThat(outcome("cache_hit") - hits).isEqualTo(1);
  }

  @Test
  void 끄기를_켜면_목록과_줄_상세는_시세를_한_번도_읽지_않는다() {
    seedMarket();
    var ids = detailIds(rows());
    environment
        .getPropertySources()
        .addFirst(new MapPropertySource(SWITCHES, Map.of("combat-power.kill.spec-up", "true")));
    specUp.rebindSwitchesForTest();

    var guide = new TreeMap<String, Integer>();
    assertThat(census(this::list, guide).candidates()).isEmpty();
    var detail =
        census(
            () ->
                assertThatThrownBy(() -> details.detail(NAME, ids.get(0)))
                    .isInstanceOf(BusinessException.class));

    assertThat(guide).isEmpty();
    assertThat(detail).isEmpty();
  }

  @Test
  void 시세_저장소가_계속_실패하면_답은_빈_저장소의_답과_같다() {
    // 빈 저장소의 답(지금 코드는 저장소 오류에서 읽을 때마다 빈 값을 쓰므로 같은 답이어야 한다).
    var emptyList = list();
    var emptyRows = rows();
    var ids = detailIds(emptyRows);
    var emptyDetails = ids.stream().map(id -> details.detail(NAME, id)).toList();

    // 시세 저장소 읽기가 모두 실패한다(저장소 오류). 아이콘 읽기 실패도 이제 예외다: 각인서 스냅샷이 실패로 세고 아이콘은 빈 값이라 답은 같다(#1450).
    var down = new QueryTimeoutException("시험: 저장소 시간 초과");
    doThrow(down).when(marketCache).findArkGridGemSnapshot();
    doThrow(down).when(marketCache).findBoardScan(any(), any());
    doThrow(down).when(marketCache).findRefiningMaterials();
    doThrow(down).when(marketCache).findRelicBooks();
    doThrow(down).when(marketCache).findRelicBookIcons();
    routeBatch(Set.of("core", "materials", "books"));
    doReturn(Optional.empty()).when(auctionStore).findCellsUnlessError(anyList());
    doReturn(Optional.empty()).when(auctionStore).findLastCellUnlessError(anyString());
    doReturn(Optional.empty()).when(auctionStore).findLastCellsUnlessError(anyList());

    assertThat(list()).isEqualTo(emptyList);
    assertThat(rows()).isEqualTo(emptyRows);
    assertThat(ids.stream().map(id -> details.detail(NAME, id)).toList()).isEqualTo(emptyDetails);
  }

  /** 멈춘 저장소에 보낸(실패한) 명령 수, 저장소별(시험 스레드만). */
  private final Map<String, Integer> failedCalls = new ConcurrentHashMap<>();

  private org.mockito.stubbing.Answer<Object> stalled(String store, Object value) {
    return invocation -> {
      if (Thread.currentThread() == CENSUS.thread) failedCalls.merge(store, 1, Integer::sum);
      if (value != null) return value;
      throw new QueryTimeoutException("시험: 저장소 시간 초과");
    };
  }

  /** stores의 저장소를 멈춘다: 읽을 때마다 시간 초과(보석 칸은 저장소 오류 값). 시세 스냅숏 묶음의 찾기도 같다. */
  private void stall(Set<String> stores) {
    routeBatch(stores);
    if (stores.contains("core")) {
      org.mockito.Mockito.doAnswer(stalled("core", null))
          .when(marketCache)
          .findArkGridGemSnapshot();
      org.mockito.Mockito.doAnswer(stalled("core", null))
          .when(marketCache)
          .findBoardScan(any(), any());
    }
    if (stores.contains("materials"))
      org.mockito.Mockito.doAnswer(stalled("materials", null))
          .when(marketCache)
          .findRefiningMaterials();
    if (stores.contains("books")) {
      org.mockito.Mockito.doAnswer(stalled("books", null)).when(marketCache).findRelicBooks();
      org.mockito.Mockito.doAnswer(stalled("books", Map.of()))
          .when(marketCache)
          .findRelicBookIcons();
    }
    if (stores.contains("gems")) {
      org.mockito.Mockito.doAnswer(stalled("gems", Optional.empty()))
          .when(auctionStore)
          .findCellsUnlessError(anyList());
      org.mockito.Mockito.doAnswer(stalled("gems", Optional.empty()))
          .when(auctionStore)
          .findLastCellUnlessError(anyString());
      org.mockito.Mockito.doAnswer(stalled("gems", Optional.empty()))
          .when(auctionStore)
          .findLastCellsUnlessError(anyList());
      org.mockito.Mockito.doAnswer(stalled("gems", Optional.empty()))
          .when(auctionStore)
          .findCell(anyString());
    }
  }

  /**
   * 요청 하나의 시세 스냅숏 묶음(#1418)에서 stores(core·materials·books)의 찾기는 marketCache의 같은 찾기로 보낸다: 이 시험이 멈추거나
   * 실패시킨 찾기가 묶음 길에도 그대로 걸린다. 나머지 찾기는 실제 묶음(MGET)에서 읽는다. 묶음의 MGET 실패와 그 뒤 키마다의 GET은
   * ValkeyMarketCacheSnapshotBatchTest가 본다.
   */
  private void routeBatch(Set<String> stores) {
    org.mockito.Mockito.doAnswer(
            invocation -> {
              var real = (MarketSnapshotSource) invocation.callRealMethod();
              return new MarketSnapshotSource() {
                @Override
                public Optional<RefiningMaterialScan> findRefiningMaterials() {
                  return stores.contains("materials")
                      ? marketCache.findRefiningMaterials()
                      : real.findRefiningMaterials();
                }

                @Override
                public Optional<RelicBookScan> findRelicBooks() {
                  return stores.contains("books")
                      ? marketCache.findRelicBooks()
                      : real.findRelicBooks();
                }

                @Override
                public Optional<MarketBoardScan> findArkGridGemSnapshot() {
                  return stores.contains("core")
                      ? marketCache.findArkGridGemSnapshot()
                      : real.findArkGridGemSnapshot();
                }
              };
            })
        .when(marketCache)
        .snapshotBatch();
  }

  private Map<String, Integer> failed(Runnable work) {
    failedCalls.clear();
    census(work);
    return new TreeMap<>(failedCalls);
  }

  @Test
  void 저장소가_멈춰도_요청_하나의_실패_명령은_develop보다_저장소마다_하나까지다() {
    var ids = detailIds(rows());
    // 모든 저장소가 멈춤: 목록 새로 만듦과 줄 상세(보석, 재련).
    stall(Set.of("core", "materials", "books", "gems"));
    var listAll =
        failed(() -> specUp.guide(snapshot, SpecUpService.Sort.DELTA, 5, false, false, Set.of()));
    var gemRow = failed(() -> details.detail(NAME, ids.get(0)));
    var refineRow = failed(() -> details.detail(NAME, ids.get(1)));
    // 코어 시세만 멈춤: 줄이 PENDING이 아니지만 코어 시세 읽기가 실패한 요청은 캐시하지 않으므로 만든 뒤 지문을 읽지 않는다(코드 리뷰 #1403 P3-1).
    org.mockito.Mockito.reset(marketCache, auctionStore);
    doReturn(snapshot).when(simulator).snapshot(NAME);
    seedMarket();
    stall(Set.of("core"));
    var listCore =
        failed(
            () -> specUp.guide(snapshot, SpecUpService.Sort.EFFICIENCY, 5, false, false, Set.of()));

    // develop(3844ac3c)에서 같은 시험으로 잰 실패 명령 수. 이 PR은 요청 하나에서 저장소마다 이보다 많아야 하나 더다.
    var developListAll = Map.of("books", 1, "core", 1, "gems", 21, "materials", 2);
    var developGemRow = Map.of("books", 1, "gems", 21, "materials", 2);
    var developRefineRow = Map.of("books", 1, "gems", 21, "materials", 2);
    var developListCore = Map.of("core", 2);
    org.assertj.core.api.SoftAssertions.assertSoftly(
        soft -> {
          atMostOneMore(soft, "모두 멈춤: 목록", listAll, developListAll);
          atMostOneMore(soft, "모두 멈춤: 줄 상세(보석)", gemRow, developGemRow);
          atMostOneMore(soft, "모두 멈춤: 줄 상세(재련)", refineRow, developRefineRow);
          atMostOneMore(soft, "코어만 멈춤: 목록", listCore, developListCore);
          // 지금 값을 고정한다(늘면 여기서 먼저 보인다).
          soft.assertThat(listAll)
              .as("모두 멈춤: 목록")
              .isEqualTo(Map.of("books", 1, "core", 2, "gems", 22, "materials", 3));
          soft.assertThat(gemRow)
              .as("모두 멈춤: 줄 상세(보석)")
              .isEqualTo(Map.of("books", 1, "gems", 22, "materials", 2));
          soft.assertThat(refineRow)
              .as("모두 멈춤: 줄 상세(재련)")
              .isEqualTo(Map.of("books", 1, "gems", 22, "materials", 3));
          soft.assertThat(listCore).as("코어만 멈춤: 목록").isEqualTo(Map.of("core", 2));
        });
  }

  private static void atMostOneMore(
      org.assertj.core.api.SoftAssertions soft,
      String label,
      Map<String, Integer> actual,
      Map<String, Integer> develop) {
    soft.assertThat(actual.keySet()).as(label + ": 저장소").isEqualTo(develop.keySet());
    develop.forEach(
        (store, count) ->
            soft.assertThat(actual.getOrDefault(store, 0))
                .as(label + ": " + store)
                .isLessThanOrEqualTo(count + 1));
  }

  /** 보석 20칸, 재련 재료, 각인서 시세를 채운다(그래야 목록이 PENDING 없이 캐시된다). 아크 그리드 젬 시세는 비워 둔다. */
  /** 보석 칸 키(seedMarket이 채움). 이 밖의 경매장 칸 키는 연마 칸이다. */
  private final Set<String> gemKeys = ConcurrentHashMap.newKeySet();

  /** 연마 칸만 멈춘다: 연마 칸 키를 읽으면 시험 스레드에서 세고 저장소 오류 값(빈 값)을 준다. 보석 칸은 그대로 읽는다. */
  private void stallPolish() {
    org.mockito.Mockito.doAnswer(
            invocation -> {
              List<String> keys = invocation.getArgument(0);
              if (keys.stream().allMatch(gemKeys::contains)) return invocation.callRealMethod();
              if (Thread.currentThread() == CENSUS.thread)
                failedCalls.merge("polish", 1, Integer::sum);
              return Optional.empty();
            })
        .when(auctionStore)
        .findCellsUnlessError(anyList());
    org.mockito.Mockito.doAnswer(
            invocation -> {
              String key = invocation.getArgument(0);
              if (gemKeys.contains(key)) return invocation.callRealMethod();
              if (Thread.currentThread() == CENSUS.thread)
                failedCalls.merge("polish", 1, Integer::sum);
              return Optional.empty();
            })
        .when(auctionStore)
        .findCell(anyString());
  }

  @Test
  void 연마_칸이_멈춰도_요청_하나의_연마_칸_실패_명령은_develop보다_하나까지다() throws Exception {
    seedMarket();
    var polished = polishSnapshot();
    // 목록 캐시: 멈추기 전에 만들어 둔다(KRAKEN 3개, 이 시험만 쓰는 조합).
    specUp.guide(polished, SpecUpService.Sort.KRAKEN, 3, null, false, Set.of());
    stallPolish();
    double hits = outcome("cache_hit");
    var hit =
        failed(() -> specUp.guide(polished, SpecUpService.Sort.KRAKEN, 3, null, false, Set.of()));
    assertThat(outcome("cache_hit") - hits).isEqualTo(1);
    // 목록 새로 만듦.
    var list =
        failed(() -> specUp.guide(polished, SpecUpService.Sort.DELTA, 7, null, false, Set.of()));
    // 줄 상세가 내역이 어긋나 다시 만드는 요청: 같은 요청의 한 벌로 만들고, 새 한 벌로 다시 만든다.
    var retry =
        failed(
            () -> {
              var reads = specUp.marketReads();
              specUp.guide(
                  polished,
                  SpecUpService.Sort.DELTA,
                  Integer.MAX_VALUE,
                  false,
                  true,
                  Set.of(),
                  reads);
              specUp.guide(
                  polished,
                  SpecUpService.Sort.DELTA,
                  Integer.MAX_VALUE,
                  false,
                  true,
                  Set.of(),
                  reads.fresh());
            });

    // develop(3844ac3c)에서 같은 요청을 잰 연마 칸 실패 명령 수(줄 상세 다시 만들기는 만들기 두 번).
    var developHit = Map.of("polish", 19);
    var developList = Map.of("polish", 19);
    var developRetry = Map.of("polish", 38);
    org.assertj.core.api.SoftAssertions.assertSoftly(
        soft -> {
          atMostOneMore(soft, "연마만 멈춤: 목록 캐시", hit, developHit);
          atMostOneMore(soft, "연마만 멈춤: 목록 새로 만듦", list, developList);
          atMostOneMore(soft, "연마만 멈춤: 줄 상세 다시 만들기", retry, developRetry);
          soft.assertThat(hit).as("연마만 멈춤: 목록 캐시").isEqualTo(Map.of("polish", 20));
          soft.assertThat(list).as("연마만 멈춤: 목록 새로 만듦").isEqualTo(Map.of("polish", 20));
          soft.assertThat(retry).as("연마만 멈춤: 줄 상세 다시 만들기").isEqualTo(Map.of("polish", 39));
        });
  }

  private void seedMarket() {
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
        gemKeys.add(key);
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
    saveBooks(AT, bookNames(false));
  }

  /** 각인 줄(유물 줄만이면 relicOnly)의 유물 각인서 이름, 줄 순서대로 한 번씩. 목록을 한 번 만든다(rows). */
  private List<String> bookNames(boolean relicOnly) {
    var names = new ArrayList<String>();
    for (var candidate : rows().candidates()) {
      if (!candidate.id().startsWith("ENGRAVING_LEVEL:")) continue;
      if (relicOnly && !"유물".equals(candidate.grade())) continue;
      var name = "유물 " + candidate.id().split(":")[1] + " 각인서";
      if (!names.contains(name)) names.add(name);
    }
    return names;
  }

  /** 유물 각인서 시세 스캔(관측 시각 at): 이름마다 1권 12000골드. 목록을 만들지 않는다. */
  private void saveBooks(Instant at, List<String> names) {
    var books = new ArrayList<MarketPrice>();
    long id = 100;
    for (var name : names)
      books.add(
          new MarketPrice(id++, name, "유물", null, 1, null, null, null, new BigDecimal("12000")));
    marketCache.saveRelicBooks(new RelicBookScan(at, 1, books), Duration.ofMinutes(5));
  }

  private static boolean bookPending(SpecUpService.Candidate candidate) {
    return com.loakraken.specup.domain.SpecUpCost.BOOK_PRICE_PENDING.equals(candidate.cost());
  }

  @Test
  void 각인서_스캔에_매물이_없는_각인서_줄만_미확정인_목록은_캐시하고_다음_스캔에서_새로_만든다() {
    seedMarket();
    var all = bookNames(false);
    var relic = bookNames(true);
    assertThat(relic).as("유물 각인 줄").isNotEmpty();
    var withoutOne = new ArrayList<>(all);
    withoutOne.remove(relic.get(0));
    // 관측 시각이 다른 스캔 둘: 앞 스캔에는 유물 각인서 하나의 매물이 없고, 뒤 스캔에는 있다.
    saveBooks(AT.plusSeconds(30), withoutOne);
    double computed = outcome("computed");
    double notCached = outcome("not_cached");
    double hits = outcome("cache_hit");
    // 목록 캐시는 프로세스 안에 있어 다른 시험과 겹치지 않는 정렬·쿨 보석 조합을 쓴다.
    Supplier<SpecUpService.Guide> own =
        () ->
            specUp.guide(
                snapshot, SpecUpService.Sort.KRAKEN, Integer.MAX_VALUE, false, false, Set.of());
    var first = own.get();
    var pendingIds =
        first.candidates().stream()
            .filter(SpecUpMarketReadsIntegrationTest::bookPending)
            .map(SpecUpService.Candidate::id)
            .toList();
    assertThat(pendingIds).as("매물 없는 각인서 줄").isNotEmpty();
    assertThat(first.candidates())
        .as("다른 미확정 줄 없음")
        .allMatch(c -> c.cost() == null || !"PENDING".equals(c.cost().status()) || bookPending(c));
    assertThat(outcome("computed") - computed).as("새로 만듦").isEqualTo(1);
    assertThat(outcome("not_cached") - notCached).as("캐시에 둠").isZero();

    // 같은 스캔이면 다음 요청은 캐시에서 꺼낸다. 답은 같다.
    assertThat(own.get()).isEqualTo(first);
    assertThat(outcome("cache_hit") - hits).as("캐시에서 꺼냄").isEqualTo(1);
    assertThat(outcome("computed") - computed).isEqualTo(1);

    // 다음 스캔(관측 시각이 바뀜)에 매물이 생기면 새 키라 새로 만들고, 그 줄에 값이 붙는다.
    saveBooks(AT.plusSeconds(90), all);
    var next = own.get();
    assertThat(outcome("computed") - computed).as("다음 스캔에서 새로 만듦").isEqualTo(2);
    assertThat(outcome("cache_hit") - hits).isEqualTo(1);
    assertThat(next.candidates())
        .filteredOn(c -> pendingIds.contains(c.id()))
        .as("매물이 생긴 각인서 줄")
        .isNotEmpty()
        .allSatisfy(
            c -> {
              assertThat(c.cost().status()).isNotEqualTo("PENDING");
              // 1레벨 = 5권 × 12000골드. 여러 레벨이면 그 배수.
              assertThat(c.cost().amount()).isPositive();
              assertThat(c.cost().amount() % (5 * 12_000L)).isZero();
            });
  }

  @Test
  void 각인서_스캔이_아예_없으면_각인서_줄이_미확정인_목록은_지금처럼_캐시하지_않는다() {
    seedMarket();
    redis.delete("market:v1:relic-books");
    double notCached = outcome("not_cached");
    double hits = outcome("cache_hit");
    Supplier<SpecUpService.Guide> own =
        () ->
            specUp.guide(
                snapshot, SpecUpService.Sort.KRAKEN, Integer.MAX_VALUE, true, false, Set.of());
    var first = own.get();
    assertThat(first.candidates())
        .as("시세를 아직 받지 못한 각인서 줄")
        .anyMatch(SpecUpMarketReadsIntegrationTest::bookPending);
    assertThat(outcome("not_cached") - notCached).as("두지 않음").isEqualTo(1);
    assertThat(own.get()).isEqualTo(first);
    assertThat(outcome("not_cached") - notCached).isEqualTo(2);
    assertThat(outcome("cache_hit") - hits).isZero();
  }

  /** 유물 각인서 하나의 매물을 뺀 스캔(관측 시각 at)을 둔다. */
  private void saveBooksWithoutOneRelic(Instant at) {
    var all = bookNames(false);
    var relic = bookNames(true);
    assertThat(relic).as("유물 각인 줄").isNotEmpty();
    var withoutOne = new ArrayList<>(all);
    withoutOne.remove(relic.get(0));
    saveBooks(at, withoutOne);
  }

  /** 두 번 요청해 두 번 모두 새로 만들고 캐시에 두지 않음을 본다. shape는 첫 답의 모양(시험 준비가 맞는지)을 먼저 본다. */
  private void neverCached(
      Supplier<SpecUpService.Guide> own, java.util.function.Consumer<SpecUpService.Guide> shape) {
    double computed = outcome("computed");
    double notCached = outcome("not_cached");
    double hits = outcome("cache_hit");
    var first = own.get();
    shape.accept(first);
    assertThat(outcome("not_cached") - notCached).as("두지 않음").isEqualTo(1);
    assertThat(own.get()).isEqualTo(first);
    assertThat(outcome("computed") - computed).as("두 번 모두 새로 만듦").isEqualTo(2);
    assertThat(outcome("not_cached") - notCached).isEqualTo(2);
    assertThat(outcome("cache_hit") - hits).isZero();
  }

  @Test
  void 각인서_시세_스캔을_읽다_실패하면_각인서_줄이_미확정인_목록은_캐시하지_않는다() {
    seedMarket();
    // 스캔 자리에 다른 종류 값을 두어, 저장소 어댑터의 스캔 읽기(GET)가 실제 저장소 오류로 실패하게 한다.
    redis.delete("market:v1:relic-books");
    redis.opsForHash().put("market:v1:relic-books", "시험", "다른 종류 값");
    // 요청의 스냅숏 묶음(#1418)은 MGET이라 다른 종류 값을 없는 키로 읽는다. 이 시험은 스캔 읽기 오류를 보므로 각인서 찾기는 키마다의 GET으로 보낸다.
    routeBatch(Set.of("books"));
    neverCached(
        () ->
            specUp.guide(
                snapshot, SpecUpService.Sort.EFFICIENCY, Integer.MAX_VALUE, false, false, Set.of()),
        first ->
            assertThat(first.candidates())
                .as("시세를 받지 못한 각인서 줄")
                .anyMatch(SpecUpMarketReadsIntegrationTest::bookPending));
  }

  /**
   * 각인서 스캔 자리에 다른 종류 값이 있으면 요청의 스냅숏 묶음(#1418, 실제 MGET)은 그 키를 스냅숏 없음(MISS)으로 읽는다. 키마다의 GET이면
   * read_error다. 세 키는 저장소 어댑터가 SET으로만 써서 이 값은 손으로 넣어야 생긴다(코드 리뷰 #1462). 다른 키와 묶음 실패 표시는 그대로다.
   */
  @Test
  void 각인서_스캔_자리에_다른_종류_값이_있으면_요청의_묶음은_스냅숏_없음_MISS로_읽는다() {
    seedMarket();
    redis.delete("market:v1:relic-books");
    redis.opsForHash().put("market:v1:relic-books", "시험", "다른 종류 값");
    double miss = cacheCount("relic_books", "miss");
    double readError = cacheCount("relic_books", "read_error");

    var batch = marketCache.snapshotBatch();

    assertThat(batch.findRelicBooks()).isEmpty();
    assertThat(batch.findRefiningMaterials()).isPresent();
    assertThat(batch.failed()).isFalse();
    assertThat(cacheCount("relic_books", "miss") - miss).isEqualTo(1);
    assertThat(cacheCount("relic_books", "read_error") - readError).isZero();
  }

  private double cacheCount(String kind, String outcome) {
    return meters
        .counter("loakraken.market.cache.operations", "kind", kind, "outcome", outcome)
        .count();
  }

  /**
   * 저장소가 멀쩡하면(스캔·아이콘 읽기 모두 성공) 미확정 줄이 없는 목록은 지금처럼 캐시에 두고 두 번째 요청은 캐시에서 꺼낸다(#1450). 실패 조건이 멀쩡한 요청까지
   * 막지 않는지 본다.
   */
  @Test
  void 저장소가_멀쩡하면_목록은_두_번째_요청을_캐시에서_꺼낸다() {
    seedMarket();
    // 모든 각인서에 매물이 있는 스캔. 시험 스캔의 품목에는 아이콘이 없어 각인 줄은 아이콘 해시(멀쩡함)를 읽는다.
    saveBooks(AT.plusSeconds(330), bookNames(false));
    redis.opsForHash().put("market:v1:relic-book-icons", "시험", "https://example.invalid/icon.png");
    double computed = outcome("computed");
    double notCached = outcome("not_cached");
    double hits = outcome("cache_hit");
    Supplier<SpecUpService.Guide> own =
        () ->
            specUp.guide(
                snapshot, SpecUpService.Sort.DELTA, Integer.MAX_VALUE, true, false, Set.of());
    var first = own.get();
    assertThat(first.candidates())
        .as("아이콘을 읽는 각인 줄")
        .anyMatch(c -> c.id().startsWith("ENGRAVING_LEVEL:"));
    assertThat(first.candidates())
        .as("미확정 줄 없음")
        .noneMatch(c -> c.cost() != null && "PENDING".equals(c.cost().status()));
    assertThat(outcome("computed") - computed).as("새로 만듦").isEqualTo(1);
    assertThat(outcome("not_cached") - notCached).as("캐시에 둠").isZero();
    assertThat(own.get()).isEqualTo(first);
    assertThat(outcome("cache_hit") - hits).as("캐시에서 꺼냄").isEqualTo(1);
    assertThat(outcome("computed") - computed).isEqualTo(1);
  }

  /** 아이콘 해시 자리에 다른 종류 값을 두어, 저장소 어댑터의 아이콘 읽기(HGETALL)가 실제 저장소 오류로 실패하게 한다. */
  private void breakIcons() {
    redis.delete("market:v1:relic-book-icons");
    redis.opsForValue().set("market:v1:relic-book-icons", "시험: 다른 종류 값");
  }

  @Test
  void 각인서_아이콘을_읽다_실패하면_매물_없는_각인서_줄만_미확정인_목록도_캐시하지_않는다() {
    seedMarket();
    // 스캔은 읽힌다(관측 시각 있음). 아이콘 읽기만 실패한다. 이 실패가 없으면 #1385대로 캐시에 두는 목록이다.
    saveBooksWithoutOneRelic(AT.plusSeconds(150));
    breakIcons();
    neverCached(
        () ->
            specUp.guide(
                snapshot, SpecUpService.Sort.EFFICIENCY, Integer.MAX_VALUE, true, false, Set.of()),
        first -> {
          assertThat(first.candidates())
              .as("매물 없는 각인서 줄")
              .anyMatch(SpecUpMarketReadsIntegrationTest::bookPending);
          assertThat(first.candidates())
              .as("다른 미확정 줄 없음")
              .allMatch(
                  c -> c.cost() == null || !"PENDING".equals(c.cost().status()) || bookPending(c));
        });
  }

  @Test
  void 각인서_아이콘을_읽다_실패하면_미확정_줄이_없는_목록도_캐시하지_않는다() {
    seedMarket();
    // 모든 각인서에 매물이 있는 스캔. 시험 스캔의 품목에는 아이콘이 없어 각인 줄은 아이콘 해시를 읽는다.
    saveBooks(AT.plusSeconds(270), bookNames(false));
    breakIcons();
    neverCached(
        () ->
            specUp.guide(
                snapshot, SpecUpService.Sort.KRAKEN, Integer.MAX_VALUE, true, false, Set.of()),
        first -> {
          assertThat(first.candidates())
              .as("아이콘을 읽는 각인 줄")
              .anyMatch(c -> c.id().startsWith("ENGRAVING_LEVEL:"));
          assertThat(first.candidates())
              .as("미확정 줄 없음")
              .noneMatch(c -> c.cost() != null && "PENDING".equals(c.cost().status()));
        });
  }

  private static MarketPrice material(long id, String name, int bundle, String currentMin) {
    return new MarketPrice(
        id, name, "영웅", null, bundle, null, null, null, new BigDecimal(currentMin));
  }
}
