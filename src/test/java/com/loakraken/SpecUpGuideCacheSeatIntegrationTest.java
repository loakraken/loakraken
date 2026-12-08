package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import com.loakraken.market.application.AuctionPort.AuctionCell;
import com.loakraken.market.application.MarketAuctionService;
import com.loakraken.market.application.RefiningMaterialPriceService;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 스펙업 목록 계산 자리·캐시(보안 v0.3.16 리드: 목록을 요청 스레드에서 자리·캐시 없이 만들었다). 같은 입력의 목록은 60초 캐시이고 limit만 바꿔도 다시 만들지
 * 않는다(전체를 두고 자름). 같은 주소에서 다른 목록을 만드는 중이면 429 SPEC_UP_LIST_BUSY(Retry-After)다.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spec-up.enabled=true",
      "kraken-score.enabled=true",
      // 운영(처리기 2개)과 같은 인스턴스 자리 1개.
      "spec-up.list.max-concurrent=1",
      // 연마 시세 채우기 켬: 비어 있는 칸은 PENDING(채우는 중) 비용이 된다.
      "spec-up.polish-price-fill.enabled=true"
    })
@DirtiesContext
class SpecUpGuideCacheSeatIntegrationTest {
  private static final String SERVER = "목록자리서버";
  private static final String NAME = "목록자리";
  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @Autowired MeterRegistry meters;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;

  /** 만들기 안의 고리: 재료 읽기 순서는 1 = 만들기 전 지문, 2 = 만들기 안, 3 = 만든 뒤 지문(보석 칸은 만들기가 키의 읽기를 같이 씀). */
  @MockitoSpyBean RefiningMaterialPriceService materials;

  /** 각인서 시세 읽기를 센다(값은 진짜 저장소). */
  @MockitoSpyBean com.loakraken.market.application.MarketCache marketCache;

  private final JsonMapper mapper = new JsonMapper();

  /** 시험 재련 재료 시세의 관측 시각(지우고 다시 넣어도 같은 지문이 되게 고정). */
  private static final Instant MATERIALS_AT = Instant.parse("2026-11-28T12:00:00Z");

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    var keys = redis.keys("*목록자리*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
    redis.delete("market:v1:refining-materials");
    redis.delete("market:v1:relic-books");
  }

  private double outcome(String outcome) {
    return meters.counter("loakraken.spec_up.guide", "outcome", outcome).count();
  }

  @Test
  void 같은_입력의_목록은_캐시하고_limit만_바꾸면_다시_만들지_않는다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells());
    search();
    seedMarket();
    double computed = outcome("computed");
    double hits = outcome("cache_hit");

    var five = guide("EFFICIENCY", 5);
    var fiveAgain = guide("EFFICIENCY", 5);
    var two = guide("EFFICIENCY", 2);

    assertNoPending(five);
    assertThat(outcome("computed") - computed).isEqualTo(1);
    assertThat(outcome("cache_hit") - hits).isEqualTo(2);
    // 만든 시간은 분포(히스토그램)로 남긴다 — 운영에서 p95·p99로 자리 수를 조절한다.
    var build = meters.find("loakraken.spec_up.guide_build").timer();
    assertThat(build).isNotNull();
    assertThat(build.count()).isPositive();
    assertThat(fiveAgain).isEqualTo(five);
    // limit만 다른 목록: 순위에 든 후보는 앞에서 limit개, 순위 밖 후보는 그대로(limit으로 새로 만든 목록과 같은 모양).
    int total = five.path("total").asInt();
    assertThat(two.path("total").asInt()).isEqualTo(total);
    assertThat(two.path("limit").asInt()).isEqualTo(2);
    var fiveRows = ids(five);
    var twoRows = ids(two);
    int rankedFive = Math.min(5, total);
    int rankedTwo = Math.min(2, total);
    assertThat(twoRows.subList(0, rankedTwo)).isEqualTo(fiveRows.subList(0, rankedTwo));
    assertThat(twoRows.subList(rankedTwo, twoRows.size()))
        .isEqualTo(fiveRows.subList(rankedFive, fiveRows.size()));
  }

  /**
   * 만든 시간은 목록(view=list)과 줄 상세(view=row)를 따로 센다(보안 v0.3.17 리드 10, PM 총괄 11-30): 목록 하나·줄 상세 하나면 두
   * 계열이 하나씩 늘고, 태그 값은 고정 둘뿐(캐릭터·경로 없음).
   */
  @Test
  void 만든_시간은_목록과_줄_상세를_view_태그로_나눈다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells());
    search();
    seedMarket();
    long list = buildCount("list");
    long row = buildCount("row");

    var guide = guide("EFFICIENCY", 5);
    assertThat(buildCount("list") - list).isEqualTo(1);
    assertThat(buildCount("row") - row).isZero();

    var id = ids(guide).getFirst();
    var detail =
        get(
            "/api/v1/characters/spec-up/candidates/"
                + URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20")
                + "?characterName="
                + URLEncoder.encode(NAME, StandardCharsets.UTF_8));
    assertThat(detail.statusCode()).as(detail.body()).isEqualTo(200);
    assertThat(buildCount("row") - row).isEqualTo(1);
    assertThat(buildCount("list") - list).isEqualTo(1);
    // 태그 값은 list·row 둘뿐.
    var views = new java.util.TreeSet<String>();
    for (var timer : meters.find("loakraken.spec_up.guide_build").timers())
      views.add(timer.getId().getTag("view"));
    assertThat(views).containsExactly("list", "row");
    // role 태그(PM 총괄 12-05): 서포터 줄의 p95를 따로 본다. 값은 dealer·support 둘뿐이고 모든 계열에 있다.
    var roles = new java.util.ArrayList<String>();
    for (var timer : meters.find("loakraken.spec_up.guide_build").timers())
      roles.add(timer.getId().getTag("role"));
    // 이 시험의 캐릭터는 딜러 직업이라 dealer 하나만 나온다(서포터 판정은 GemSwapSupportOracleTest).
    assertThat(roles).isNotEmpty().containsOnly("dealer");
  }

  /** view 하나의 만든 횟수(role 계열 합). */
  private long buildCount(String view) {
    return meters.find("loakraken.spec_up.guide_build").tag("view", view).timers().stream()
        .mapToLong(io.micrometer.core.instrument.Timer::count)
        .sum();
  }

  @Test
  void 같은_주소에서_목록을_만드는_중이면_다른_목록은_잠깐_기다린_뒤_429다() throws Exception {
    var calls = new AtomicInteger();
    var building = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(auctions.cachedGems()).thenReturn(List.of());
    search();
    pauseInBuild(calls, building, release);
    double busy = outcome("client_busy");
    var pool = Executors.newSingleThreadExecutor();
    var first = pool.submit(() -> get(path("EFFICIENCY", 5)));
    assertThat(building.await(10, TimeUnit.SECONDS)).isTrue();

    // 공유 주소(PC방·통신사)라 바로 거절하지 않고 0.8초까지 기다린다(PM 총괄 조건 1).
    long started = System.nanoTime();
    var second = get(path("DELTA", 5));
    long waitedMs = (System.nanoTime() - started) / 1_000_000;

    release.countDown();
    assertThat(waitedMs).isGreaterThanOrEqualTo(700);
    assertThat(second.statusCode()).as(second.body()).isEqualTo(429);
    assertThat(mapper.readTree(second.body()).path("code").asText()).isEqualTo("SPEC_UP_LIST_BUSY");
    assertThat(second.headers().firstValue("Retry-After")).hasValue("1");
    assertThat(outcome("client_busy") - busy).isEqualTo(1);
    assertThat(first.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
    // 자리를 돌려준 뒤에는 다시 만든다.
    assertThat(get(path("DELTA", 5)).statusCode()).isEqualTo(200);
    pool.shutdown();
  }

  @Test
  void 목록이_읽은_연마_칸이_바뀌면_캐시를_쓰지_않고_다시_만든다() throws Exception {
    // 합성 연마 시세: 줄 수치 합에 비례 × 배수. 배수를 바꾸면 목표 − 지금 시세(비용)가 바뀐다.
    var scale = new AtomicLong(1);
    var observed = Instant.parse("2026-11-28T12:00:00Z");
    org.mockito.stubbing.Answer<MarketAuctionService.PolishPrice> cell =
        invocation -> {
          List<MarketAuctionService.PolishLine> lines = invocation.getArgument(1);
          long price = 10_000;
          for (var line : lines)
            if (!line.value().isBlank())
              price += (long) (Double.parseDouble(line.value().replaceAll("[+,%]", "")) * 1_000);
          return new MarketAuctionService.PolishPrice(
              MarketAuctionService.PolishStatus.OK, price * scale.get(), observed);
        };
    when(auctions.polishPrice(anyString(), anyList(), any())).thenAnswer(cell);
    when(auctions.cachedPolishPrice(anyString(), anyList())).thenAnswer(cell);
    when(auctions.cachedGems()).thenReturn(gemCells());
    search(true);
    seedMarket();
    double computed = outcome("computed");
    double hits = outcome("cache_hit");

    var before = guide("EFFICIENCY", 5);
    assertNoPending(before);
    guide("EFFICIENCY", 5);
    // 연마 칸 값만 바뀜(보석·재료·각인서·캐릭터 그대로) — 옛 값으로 만든 목록을 주면 안 된다(코드 리뷰 #1146 P1-1).
    scale.set(2);
    var after = guide("EFFICIENCY", 5);

    verify(auctions, atLeastOnce()).polishPrice(anyString(), anyList(), any());
    assertThat(outcome("cache_hit") - hits).isEqualTo(1);
    assertThat(outcome("computed") - computed).isEqualTo(2);
    assertThat(after).isNotEqualTo(before);
  }

  @Test
  void 연마_시세를_채우는_중인_목록은_캐시하지_않아_다음_요청이_다시_채운다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells());
    var filled = new java.util.concurrent.atomic.AtomicBoolean(false);
    var observed = Instant.parse("2026-11-28T12:00:00Z");
    org.mockito.stubbing.Answer<MarketAuctionService.PolishPrice> cell =
        invocation ->
            filled.get()
                ? new MarketAuctionService.PolishPrice(
                    MarketAuctionService.PolishStatus.OK, 50_000L, observed)
                : new MarketAuctionService.PolishPrice(
                    MarketAuctionService.PolishStatus.MISSING, null, null);
    when(auctions.polishPrice(anyString(), anyList(), any())).thenAnswer(cell);
    when(auctions.cachedPolishPrice(anyString(), anyList())).thenAnswer(cell);
    search(true);
    seedMarket();
    double computed = outcome("computed");
    double hits = outcome("cache_hit");
    double skipped = outcome("not_cached");

    // 비어 있는 칸(PENDING) — 캐시에 두면 다음 요청이 채우기를 다시 돌리지 않는다(계산 검증 #1146).
    guide("EFFICIENCY", 5);
    guide("EFFICIENCY", 5);
    filled.set(true);
    guide("EFFICIENCY", 5);
    guide("EFFICIENCY", 5);

    assertThat(outcome("not_cached") - skipped).isEqualTo(2);
    assertThat(outcome("computed") - computed).isEqualTo(3);
    assertThat(outcome("cache_hit") - hits).isEqualTo(1);
  }

  @Test
  void 만드는_동안_입력이_바뀌면_그_목록은_캐시하지_않는다() throws Exception {
    var calls = new AtomicInteger();
    // 첫 읽기(만들기 전 지문, 만들기도 이 칸을 씀)만 처음 보석 칸, 그 뒤(만든 뒤 지문)는 10레벨 겁화 칸이 새 관측 — 만드는 동안 시세 칸이 바뀐
    // 것. 만든 뒤 지문이 보석 칸을 새로 읽어야 이 바뀜을 본다(PM 총괄 12-07).
    var later = new ArrayList<MarketAuctionService.GemCell>();
    for (var cell : gemCells())
      later.add(
          cell.level() == 10 && cell.kind().equals("겁화")
              ? new MarketAuctionService.GemCell(
                  cell.kind(),
                  cell.level(),
                  cell.itemName(),
                  new AuctionCell(3_100_000L, 5, Instant.parse("2026-11-28T12:03:00Z")),
                  null,
                  MarketAuctionService.Status.READY,
                  false)
              : cell);
    when(auctions.cachedGems())
        .thenAnswer(invocation -> calls.incrementAndGet() == 1 ? gemCells() : later);
    search();
    seedMarket();
    calls.set(0);
    double computed = outcome("computed");
    double hits = outcome("cache_hit");
    double skipped = outcome("not_cached");

    guide("EFFICIENCY", 5);
    // 바뀐 입력의 키로 옛 입력의 숫자를 두지 않았으므로 다음 요청도 새로 만든다(코드 리뷰 #1146 P1-2). 그 뒤로는 입력이 그대로라 캐시한다.
    guide("EFFICIENCY", 5);
    guide("EFFICIENCY", 5);

    assertThat(outcome("not_cached") - skipped).isEqualTo(1);
    assertThat(outcome("computed") - computed).isEqualTo(2);
    assertThat(outcome("cache_hit") - hits).isEqualTo(1);
  }

  @Test
  void 만드는_동안_재련_재료_칸이_잠깐_비면_그_목록은_캐시하지_않는다() throws Exception {
    var calls = new AtomicInteger();
    // 지문은 앞뒤 모두 재료 관측 시각이 같은데(멀쩡한 키), 만들기 안에서만 재료 칸 읽기가 비는 경우(코드 리뷰 #1146 delta P2). 첫 재료 읽기가
    // 실패해 그 요청이 재료를 따로 읽을 때다(S9a): 1 = 만들기 전 지문, 2 = 만들기 안. PENDING이 있으면 만든 뒤 지문은 읽지 않는다. 보석 칸은
    // 만들기가 키의 읽기를 같이 써서 만들기 안의 고리가 되지 않는다.
    when(auctions.cachedGems()).thenReturn(gemCells());
    search();
    seedMarket();
    materialsPerCall();
    doAnswer(
            invocation -> {
              if (calls.incrementAndGet() == 2) redis.delete("market:v1:refining-materials");
              return invocation.callRealMethod();
            })
        .when(materials)
        .cached();
    double computed = outcome("computed");
    double hits = outcome("cache_hit");
    double skipped = outcome("not_cached");

    // 재련 줄이 REFINE_PRICE_PENDING인 목록 — 두면 같은 키로 60초 동안 PENDING을 준다.
    var first = guide("EFFICIENCY", 5);
    // 잠깐 빈 칸은 다음 요청 전에 돌아온다(같은 관측 시각).
    saveMaterials();
    var second = guide("EFFICIENCY", 5);
    guide("EFFICIENCY", 5);

    assertThat(pendingIds(first)).isNotEmpty();
    assertNoPending(second);
    assertThat(outcome("not_cached") - skipped).isEqualTo(1);
    assertThat(outcome("computed") - computed).isEqualTo(2);
    assertThat(outcome("cache_hit") - hits).isEqualTo(1);
  }

  @Test
  void 같은_목록을_만드는_중이면_따라온_요청도_같은_기한까지만_기다리고_429다() throws Exception {
    var calls = new AtomicInteger();
    var building = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    when(auctions.cachedGems()).thenReturn(List.of());
    search();
    pauseInBuild(calls, building, release);
    double busy = outcome("busy");
    var pool = Executors.newSingleThreadExecutor();
    var first = pool.submit(() -> get(path("EFFICIENCY", 5), "203.0.113.41"));
    assertThat(building.await(10, TimeUnit.SECONDS)).isTrue();

    // 다른 주소, 같은 입력: 만드는 요청을 따라가되 0.8초 기한을 넘기면 기다리지 않는다(코드 리뷰 #1146 P2).
    long started = System.nanoTime();
    var follower = get(path("EFFICIENCY", 5), "203.0.113.42");
    long waitedMs = (System.nanoTime() - started) / 1_000_000;

    release.countDown();
    assertThat(follower.statusCode()).as(follower.body()).isEqualTo(429);
    assertThat(mapper.readTree(follower.body()).path("code").asText())
        .isEqualTo("SPEC_UP_LIST_BUSY");
    assertThat(follower.headers().firstValue("Retry-After")).hasValue("1");
    assertThat(waitedMs).isBetween(700L, 3_000L);
    assertThat(outcome("busy") - busy).isEqualTo(1);
    assertThat(first.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
    pool.shutdown();
  }

  /**
   * 보석 칸 읽기(PM 총괄 12-07): 캐시 없는 목록은 두 번(만들기 전 지문 — 만들기도 이것을 씀, 만든 뒤 지문), 캐시에서 꺼낸 목록은 한 번(만들기 전 지문).
   * 만든 뒤 지문은 새 읽기다.
   */
  @Test
  void 캐시_없는_목록은_보석_칸을_두_번_읽고_캐시에서_꺼낸_목록은_한_번_읽는다() throws Exception {
    var reads = new AtomicInteger();
    when(auctions.cachedGems())
        .thenAnswer(
            invocation -> {
              reads.incrementAndGet();
              return gemCells();
            });
    search();
    seedMarket();
    double computed = outcome("computed");
    double hits = outcome("cache_hit");

    reads.set(0);
    assertNoPending(guide("EFFICIENCY", 5));
    assertThat(outcome("computed") - computed).isEqualTo(1);
    assertThat(reads.get()).isEqualTo(2);

    reads.set(0);
    guide("EFFICIENCY", 5);
    assertThat(outcome("cache_hit") - hits).isEqualTo(1);
    assertThat(reads.get()).isEqualTo(1);
  }

  /**
   * 시세가 만드는 동안 A → B → A로 바뀌면 앞뒤 지문은 같아 목록을 캐시한다. 그 목록은 키의 시세(A)로 만든 것이어야 한다 — 만들기가 보석 칸을 따로 읽던 때는
   * B로 만든 목록이 A 키에 남았다(PM 총괄 12-07). 기준은 시세가 A 그대로일 때 만든 목록(쿨 보석 포함을 주어 다른 키)이다.
   */
  @Test
  void 만드는_동안_시세가_바뀌었다_돌아와도_캐시한_목록은_키의_시세로_만든다() throws Exception {
    var current = new java.util.concurrent.atomic.AtomicReference<>(gemCells());
    when(auctions.cachedGems()).thenAnswer(invocation -> current.get());
    search();
    seedMarket();
    var expected = gemCosts(guideAt(path("EFFICIENCY", 50) + "&includeCooldownGems=true"));
    assertThat(expected).isNotEmpty();
    double hits = outcome("cache_hit");

    // 재료를 따로 읽는 요청(S9a: 첫 재료 읽기가 실패): 재료 읽기 1 = 만들기 전 지문(보석 칸 다음) → B, 2 = 만들기 안 → A. 만든 뒤 지문은 A를
    // 본다.
    var tripled = new ArrayList<MarketAuctionService.GemCell>();
    for (var cell : gemCells())
      tripled.add(
          new MarketAuctionService.GemCell(
              cell.kind(),
              cell.level(),
              cell.itemName(),
              new AuctionCell(cell.cell().minBuyPrice() * 3, 5, cell.cell().observedAt()),
              null,
              MarketAuctionService.Status.READY,
              false));
    var calls = new AtomicInteger();
    materialsPerCall();
    doAnswer(
            invocation -> {
              int n = calls.incrementAndGet();
              if (n == 1) current.set(tripled);
              if (n == 2) current.set(gemCells());
              return invocation.callRealMethod();
            })
        .when(materials)
        .cached();
    var built = guide("EFFICIENCY", 50);
    var fromCache = guide("EFFICIENCY", 50);

    assertThat(outcome("cache_hit") - hits).isEqualTo(1);
    assertThat(gemCosts(built)).isEqualTo(expected);
    assertThat(gemCosts(fromCache)).isEqualTo(expected);
  }

  /**
   * 각인서 시세(PM 총괄 12-07): 목록 만들기는 스캔을 한 번 읽어 모든 각인 줄이 같이 쓴다(#1369 요청 스냅숏). 캐시 없는 목록 하나의 스캔 읽기는 만들기 전
   * 지문과 만들기가 같이 쓰는 한 번, 만든 뒤 지문의 한 번으로 2번이다(#1379 P3-1). 줄마다 서비스의 price·icon을 부르면 줄 수만큼 다시 읽었다.
   */
  @Test
  void 캐시_없는_목록은_각인서_시세를_만들기_안에서_한_번만_읽는다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells());
    search();
    seedMarket();
    double computed = outcome("computed");

    relicBooksThroughCache();
    clearInvocations(marketCache);
    var guide = guide("EFFICIENCY", 50);

    assertThat(outcome("computed") - computed).isEqualTo(1);
    assertNoPending(guide);
    assertThat(ids(guide).stream().filter(id -> id.startsWith("ENGRAVING_LEVEL:")).count())
        .isGreaterThan(1);
    verify(marketCache, times(2)).findRelicBooks();
    // 두 번 모두 요청의 묶음에서 읽었다(만들기 전 지문 한 벌, 만든 뒤 지문 한 벌).
    verify(marketCache, times(2)).snapshotBatch();
    verify(marketCache, atMost(1)).findRelicBookIcons();
  }

  /**
   * 각인서 시세가 키와 만들기 사이에 바뀌었다 돌아와도(A → B → A, 관측 시각도 바뀜) 캐시에 남는 목록은 키의 시세(A)로 만든 것이어야 한다. 만들기가 스캔을 따로
   * 읽던 때는 B로 만든 목록이 A 키에 남았다(코드 리뷰 #1379 P3-1). 지금은 키와 만들기가 같은 스냅숏을 쓰고, 만든 뒤 지문이 B를 보면 캐시하지 않는다.
   * 기준은 시세가 A 그대로일 때 만든 목록(쿨 보석 포함을 주어 다른 키)이다.
   */
  @Test
  void 각인서_시세가_키와_만들기_사이에_바뀌었다_돌아와도_캐시한_목록은_키의_시세로_만든다() throws Exception {
    when(auctions.cachedGems()).thenReturn(gemCells());
    search();
    seedMarket();
    var expected = engravingCosts(guideAt(path("EFFICIENCY", 50) + "&includeCooldownGems=true"));
    assertThat(expected).isNotEmpty();

    // 스캔 읽기 2번째만 B(값 3배, 관측 시각 1분 뒤). 읽는 순서: 첫 요청 1 키와 만들기(A), 2 만든 뒤 지문(B, 캐시 안 함). 둘째 요청 3 키와
    // 만들기(A), 4 만든 뒤 지문(A, 캐시함). 셋째 요청은 캐시에서 꺼낸다.
    var a = marketCache.findRelicBooks().orElseThrow();
    var tripled = new ArrayList<com.loakraken.market.domain.MarketPrice>();
    for (var item : a.items())
      tripled.add(
          new com.loakraken.market.domain.MarketPrice(
              item.id(),
              item.name(),
              item.grade(),
              item.icon(),
              item.bundleCount(),
              item.tradeRemainCount(),
              item.yDayAvgPrice(),
              item.recentPrice(),
              item.currentMinPrice().multiply(BigDecimal.valueOf(3))));
    var b =
        new com.loakraken.market.application.RelicBookScan(
            a.observedAt().plusSeconds(60), a.totalItems(), tripled);
    var calls = new AtomicInteger();
    doAnswer(
            invocation ->
                calls.incrementAndGet() == 2
                    ? java.util.Optional.of(b)
                    : invocation.callRealMethod())
        .when(marketCache)
        .findRelicBooks();
    relicBooksThroughCache();
    double computed = outcome("computed");
    double hits = outcome("cache_hit");
    var built = guide("EFFICIENCY", 50);
    var next = guide("EFFICIENCY", 50);
    double hitsAfterTwo = outcome("cache_hit");
    var third = guide("EFFICIENCY", 50);

    assertThat(calls.get()).as("B를 준 읽기까지 감").isGreaterThanOrEqualTo(2);
    // 첫 요청의 만든 뒤 지문이 B를 보아 캐시하지 않으므로, 둘째 요청도 키의 시세로 다시 만든다(꺼냄 0번).
    assertThat(outcome("computed") - computed).isEqualTo(2);
    assertThat(hitsAfterTwo - hits).isEqualTo(0);
    // 둘째 요청이 캐시에 넣었으므로 셋째는 꺼낸다(코드 리뷰 #1384 P3-3).
    assertThat(outcome("cache_hit") - hitsAfterTwo).isEqualTo(1);
    assertThat(engravingCosts(built)).isEqualTo(expected);
    assertThat(engravingCosts(next)).isEqualTo(expected);
    assertThat(engravingCosts(third)).isEqualTo(expected);
  }

  /** 각인 레벨 줄의 id → 비용. */
  private static java.util.Map<String, Long> engravingCosts(JsonNode guide) {
    var costs = new java.util.TreeMap<String, Long>();
    for (var candidate : guide.path("candidates")) {
      var id = candidate.path("id").asText();
      if (id.startsWith("ENGRAVING_LEVEL:")) costs.put(id, candidate.at("/cost/amount").asLong());
    }
    return costs;
  }

  /** 보석 레벨 줄의 id → 비용. */
  private static java.util.Map<String, Long> gemCosts(JsonNode guide) {
    var costs = new java.util.TreeMap<String, Long>();
    for (var candidate : guide.path("candidates")) {
      var id = candidate.path("id").asText();
      if (id.startsWith("GEM_LEVEL:")) costs.put(id, candidate.at("/cost/amount").asLong());
    }
    return costs;
  }

  /**
   * 요청의 시세 읽기가 재련 재료를 두지 않게, 설치 뒤 첫 확인 읽기(cachedUnlessError)를 실패로 돌린다(PM 총괄 12-07 S9a: 실패한 저장소는
   * 지금처럼 부를 때마다 따로 읽음). 그 요청의 재료 읽기 cached()는 1 = 만들기 전 지문, 2 = 만들기 안이다. 만든 뒤 지문은 새 시세 읽기다. 실패가 없으면
   * 만들기는 키의 읽기를 같이 써서 재료를 다시 읽지 않는다. cached()도 안에서 확인 읽기를 부르므로(가짜 객체가 그 부름도 봄) 실패는 첫 번째 하나뿐이다.
   */
  private void materialsPerCall() {
    var checked = new AtomicInteger();
    org.mockito.stubbing.Answer<Object> firstFails =
        invocation ->
            checked.incrementAndGet() == 1
                ? java.util.Optional.empty()
                : invocation.callRealMethod();
    doAnswer(firstFails).when(materials).cachedUnlessError();
    // 요청의 시세 읽기는 묶음(#1418)에서 확인 읽기를 한다. 같은 수를 센다.
    doAnswer(firstFails)
        .when(materials)
        .cachedUnlessError(
            org.mockito.ArgumentMatchers.any(
                com.loakraken.market.application.MarketSnapshotSource.class));
  }

  /**
   * 요청 하나의 시세 스냅숏 묶음(#1418)의 각인서 스캔 찾기를 marketCache.findRelicBooks로 보낸다: 이 시험이 세거나 바꾸는 각인서 읽기가 묶음
   * 길에서도 그 찾기다. 나머지 찾기는 실제 묶음에서 읽는다.
   */
  private void relicBooksThroughCache() {
    doAnswer(
            invocation -> {
              var real =
                  (com.loakraken.market.application.MarketSnapshotSource)
                      invocation.callRealMethod();
              return new com.loakraken.market.application.MarketSnapshotSource() {
                @Override
                public java.util.Optional<com.loakraken.market.application.RefiningMaterialScan>
                    findRefiningMaterials() {
                  return real.findRefiningMaterials();
                }

                @Override
                public java.util.Optional<com.loakraken.market.application.RelicBookScan>
                    findRelicBooks() {
                  return marketCache.findRelicBooks();
                }

                @Override
                public java.util.Optional<com.loakraken.market.application.MarketBoardScan>
                    findArkGridGemSnapshot() {
                  return real.findArkGridGemSnapshot();
                }
              };
            })
        .when(marketCache)
        .snapshotBatch();
  }

  /** 목록을 만드는 안(재료 읽기 2번째 = 만들기 안)에서 자리를 쥔 채 멈춘다. 1번째는 만들기 전 지문이다. */
  private void pauseInBuild(AtomicInteger calls, CountDownLatch building, CountDownLatch release) {
    materialsPerCall();
    doAnswer(
            invocation -> {
              if (calls.incrementAndGet() == 2) {
                building.countDown();
                release.await(10, TimeUnit.SECONDS);
              }
              return invocation.callRealMethod();
            })
        .when(materials)
        .cached();
  }

  /** 보석 표 20칸(겁화·작열 1~10레벨) 모두 시세 있음. */
  private static List<MarketAuctionService.GemCell> gemCells() {
    var at = Instant.parse("2026-11-28T12:00:00Z");
    var cells = new ArrayList<MarketAuctionService.GemCell>();
    for (var kind : List.of("겁화", "작열"))
      for (int level = 10; level >= 1; level--) {
        long price =
            level == 10
                ? 3_000_000
                : level == 9 ? 1_000_000 : level == 8 ? 400_000 : 10_000L * level;
        cells.add(
            new MarketAuctionService.GemCell(
                kind,
                level,
                level + "레벨 " + kind + "의 보석",
                new AuctionCell(price, 5, at),
                null,
                MarketAuctionService.Status.READY,
                false));
      }
    return cells;
  }

  private void saveMaterials() {
    marketCache.saveRefiningMaterials(
        new com.loakraken.market.application.RefiningMaterialScan(
            MATERIALS_AT,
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
                // 높은 단계(전율 등) 재료.
                material(10, "운명의 파괴석 결정", 100, "450"),
                material(11, "운명의 수호석 결정", 100, "180"),
                material(12, "위대한 운명의 돌파석", 1, "40"),
                material(13, "상급 아비도스 융화 재료", 1, "520"))),
        java.time.Duration.ofMinutes(5));
  }

  private static com.loakraken.market.domain.MarketPrice material(
      long id, String name, int bundle, String currentMin) {
    return new com.loakraken.market.domain.MarketPrice(
        id, name, "영웅", null, bundle, null, null, null, new BigDecimal(currentMin));
  }

  /**
   * 재련 재료·각인서 시세 캐시를 채운다(보석은 각 시험이 cachedGems로). 각인서 이름은 목록을 한 번 받아 각인 줄에서 읽는다 — 그 한 번은 PENDING이라
   * 캐시되지 않는다. 시험은 이 뒤에 지표 기준값을 잡는다.
   */
  private void seedMarket() throws Exception {
    saveMaterials();
    var probe = guide("EFFICIENCY", 5);
    var books = new ArrayList<com.loakraken.market.domain.MarketPrice>();
    long id = 100;
    for (var candidate : probe.path("candidates")) {
      var candidateId = candidate.path("id").asText();
      if (!candidateId.startsWith("ENGRAVING_LEVEL:")) continue;
      var name = "유물 " + candidateId.split(":")[1] + " 각인서";
      if (books.stream().anyMatch(book -> book.name().equals(name))) continue;
      books.add(
          new com.loakraken.market.domain.MarketPrice(
              id++, name, "유물", null, 1, null, null, null, new BigDecimal("12000")));
    }
    marketCache.saveRelicBooks(
        new com.loakraken.market.application.RelicBookScan(Instant.now(), 1, books),
        java.time.Duration.ofMinutes(5));
  }

  /** 비용이 PENDING인 줄의 id(비용 코드). */
  private static List<String> pendingIds(JsonNode guide) {
    var ids = new ArrayList<String>();
    for (var candidate : guide.path("candidates"))
      if ("PENDING".equals(candidate.at("/cost/status").asText()))
        ids.add(candidate.path("id").asText() + "(" + candidate.at("/cost/basis").asText() + ")");
    return ids;
  }

  /** 시세를 다 채운 목록이어야 캐시 시험이 뜻이 있다(PENDING 줄이 있으면 두지 않으므로). */
  private static void assertNoPending(JsonNode guide) {
    assertThat(pendingIds(guide)).as("PENDING 줄").isEmpty();
  }

  private static List<String> ids(JsonNode guide) {
    var ids = new ArrayList<String>();
    for (var candidate : guide.path("candidates")) ids.add(candidate.path("id").asText());
    return ids;
  }

  private String path(String sort, int limit) {
    return "/api/v1/characters/spec-up?characterName="
        + URLEncoder.encode(NAME, StandardCharsets.UTF_8)
        + "&sort="
        + sort
        + "&limit="
        + limit;
  }

  private JsonNode guide(String sort, int limit) throws Exception {
    return guideAt(path(sort, limit));
  }

  private JsonNode guideAt(String pathAndQuery) throws Exception {
    var response = get(pathAndQuery);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return mapper.readTree(response.body()).path("data");
  }

  private void search() throws Exception {
    search(false);
  }

  /** tradeLines: 장신구 툴팁에 거래 줄을 합성으로 넣는다 — 이 원문은 거래 줄이 잘려 있어 그대로면 연마 비용을 정하지 못해 연마 시세를 읽지 않는다. */
  private void search(boolean tradeLines) throws Exception {
    var raw =
        mapper
            .readTree(
                new ClassPathResource("kraken-score/l01.json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    if (tradeLines)
      for (var equipment : raw.path("ArmoryEquipment")) {
        if (!List.of("목걸이", "귀걸이", "반지").contains(equipment.path("Type").asText())) continue;
        ((tools.jackson.databind.node.ObjectNode) equipment)
            .put("Tooltip", withTradeLine(equipment.path("Tooltip").asText()));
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
    assertThat(
            get("/api/v1/characters/search?characterName="
                    + URLEncoder.encode(NAME, StandardCharsets.UTF_8))
                .statusCode())
        .isEqualTo(200);
  }

  /** 툴팁 JSON의 ItemTitle 바로 뒤에 거래 제한 줄(SingleTextBox)을 넣고 Element 번호를 다시 매긴다. */
  private String withTradeLine(String tooltip) {
    var root = (tools.jackson.databind.node.ObjectNode) mapper.readTree(tooltip);
    var elements = new ArrayList<JsonNode>();
    root.forEach(elements::add);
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
    return mapper.writeValueAsString(out);
  }

  private HttpResponse<String> get(String pathAndQuery) throws Exception {
    return get(pathAndQuery, "203.0.113.41");
  }

  private HttpResponse<String> get(String pathAndQuery, String address) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            // 루프백(신뢰 프록시)에서 공개 주소를 넘긴다 — 운영의 웹 → 백엔드 경로처럼 주소 자리를 센다.
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .header("X-Forwarded-For", address)
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }
}
