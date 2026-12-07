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
import com.loakraken.market.application.MarketCache;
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

  /** 줄 상세에 쓸 줄: 보석 레벨(보석 시세)과 재련(재료 시세) 하나씩. */
  private List<String> detailIds(SpecUpService.Guide guide) {
    var ids = new ArrayList<String>();
    for (var kind : List.of("GEM_LEVEL", "EQUIPMENT_REFINE"))
      guide.candidates().stream()
          .filter(candidate -> candidate.kind().equals(kind))
          .findFirst()
          .ifPresent(candidate -> ids.add(candidate.id()));
    assertThat(ids).hasSize(2);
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

    // 저장소 읽기 한 번 = 왕복 하나(아크 그리드 젬은 젬 순위 스냅숏이 없으면 보드 캐시까지 둘). 목록 새로 만듦은 만들기 전 지문(만들기가 같이 씀)과
    // 만든 뒤 지문(새로 읽음)으로 저장소마다 두 번, 각인서 아이콘은 만들기 안에서 한 번.
    org.assertj.core.api.SoftAssertions.assertSoftly(
        soft -> {
          soft.assertThat(fresh)
              .as("목록 새로 만듦")
              .isEqualTo(
                  Map.of(
                      "GET market:v1:ark-grid-gem-snapshot", 2,
                      "GET market:v1:board-scan", 2,
                      "GET market:v1:refining-materials", 2,
                      "GET market:v1:relic-books", 2,
                      "HGETALL market:v1:relic-book-icons", 1,
                      "MGET market:v1:auction-cell", 2));
          // 캐시에서 꺼낸 목록은 만들기 전 지문 한 번(각인서는 관측 시각만 봐 아이콘은 읽지 않음).
          soft.assertThat(hit)
              .as("목록 캐시")
              .isEqualTo(
                  Map.of(
                      "GET market:v1:ark-grid-gem-snapshot", 1,
                      "GET market:v1:board-scan", 1,
                      "GET market:v1:refining-materials", 1,
                      "GET market:v1:relic-books", 1,
                      "MGET market:v1:auction-cell", 1));
          // 줄 상세는 지문이 없고, 목록과 내역이 같은 읽기를 쓴다. 이 캐릭터의 코어는 젬 교체 비용까지 가지 않아 젬 시세를 읽지 않는다(코어마다
          // 한 번이 아니라 요청에 한 번인 것은 SpecUpMarketReadsTest가 본다).
          var row =
              Map.of(
                  "GET market:v1:refining-materials", 1,
                  "GET market:v1:relic-books", 1,
                  "HGETALL market:v1:relic-book-icons", 1,
                  "MGET market:v1:auction-cell", 1);
          soft.assertThat(gemDetail).as("줄 상세(보석)").isEqualTo(row);
          soft.assertThat(refineDetail).as("줄 상세(재련)").isEqualTo(row);
        });
  }

  @Test
  void 끄기를_켜면_목록과_줄_상세는_시세를_한_번도_읽지_않는다() {
    seedMarket();
    var ids = detailIds(rows());
    environment
        .getPropertySources()
        .addFirst(new MapPropertySource(SWITCHES, Map.of("combat-power.kill.spec-up", "true")));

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

    // 시세 저장소 읽기가 모두 실패한다(저장소 오류). 아이콘은 지금도 실패에서 빈 값.
    var down = new QueryTimeoutException("시험: 저장소 시간 초과");
    doThrow(down).when(marketCache).findArkGridGemSnapshot();
    doThrow(down).when(marketCache).findBoardScan(any(), any());
    doThrow(down).when(marketCache).findRefiningMaterials();
    doThrow(down).when(marketCache).findRelicBooks();
    doReturn(Map.of()).when(marketCache).findRelicBookIcons();
    doReturn(Optional.empty()).when(auctionStore).findCellsUnlessError(anyList());
    doReturn(Optional.empty()).when(auctionStore).findLastCellUnlessError(anyString());

    assertThat(list()).isEqualTo(emptyList);
    assertThat(rows()).isEqualTo(emptyRows);
    assertThat(ids.stream().map(id -> details.detail(NAME, id)).toList()).isEqualTo(emptyDetails);
  }

  /** 보석 20칸, 재련 재료, 각인서 시세를 채운다(그래야 목록이 PENDING 없이 캐시된다). 아크 그리드 젬 시세는 비워 둔다. */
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
    var books = new ArrayList<MarketPrice>();
    long id = 100;
    for (var candidate : rows().candidates()) {
      if (!candidate.id().startsWith("ENGRAVING_LEVEL:")) continue;
      var name = "유물 " + candidate.id().split(":")[1] + " 각인서";
      if (books.stream().anyMatch(book -> book.name().equals(name))) continue;
      books.add(
          new MarketPrice(id++, name, "유물", null, 1, null, null, null, new BigDecimal("12000")));
    }
    marketCache.saveRelicBooks(new RelicBookScan(AT, 1, books), Duration.ofMinutes(5));
  }

  private static MarketPrice material(long id, String name, int bundle, String currentMin) {
    return new MarketPrice(
        id, name, "영웅", null, bundle, null, null, null, new BigDecimal(currentMin));
  }
}
