package com.loakraken.market.infrastructure;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.loakraken.MarketTestFixture;
import com.loakraken.common.api.BusinessException;
import com.loakraken.market.application.*;
import com.loakraken.market.domain.MarketTab;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

class ValkeyMarketCacheTest {
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final JsonMapper mapper = new JsonMapper();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final Instant now = Instant.parse("2026-10-04T00:00:00Z");
  private final ValkeyMarketCache cache =
      new ValkeyMarketCache(
          redis,
          mapper,
          new MarketCacheProperties(
              Duration.ofSeconds(30),
              Duration.ofMinutes(10),
              Duration.ofMinutes(10),
              Duration.ofMinutes(3),
              Duration.ofMinutes(5)),
          new MarketMetrics(registry),
          Clock.fixed(now, ZoneOffset.UTC));

  @BeforeEach
  void setUp() {
    when(redis.opsForValue()).thenReturn(values);
  }

  @AfterEach
  void tags() {
    for (var meter : registry.getMeters()) {
      assertThat(meter.getId().toString()).doesNotContain("검증재료", "market:v1:", "http");
      assertThat(meter.getId().getTags())
          .allMatch(tag -> List.of("kind", "outcome").contains(tag.getKey()));
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "null",
        "{}",
        "broken",
        "{\"observedAt\":\"2026-10-04T00:00:00Z\",\"options\":{\"categories\":[],\"itemGrades\":[],\"itemTiers\":null,\"classes\":[]}}"
      })
  void 손상된_옵션은_삭제한_뒤_미적중으로_처리한다(String json) {
    when(values.get(anyString())).thenReturn(json);
    assertThat(cache.findOptions()).isEmpty();
    verify(redis).delete("market:v1:options");
    assertThat(count("options", "invalid")).isEqualTo(1);
    assertThat(count("options", "miss")).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(longs = {-600, 1})
  void 만료되거나_미래인_수집시각은_적중으로_쓰지_않는다(long seconds) {
    when(values.get(anyString()))
        .thenReturn(
            mapper.writeValueAsString(
                new MarketOptionsResult(now.plusSeconds(seconds), MarketTestFixture.options())));
    assertThat(cache.findOptions()).isEmpty();
    verify(redis).delete("market:v1:options");
  }

  @Test
  void 가격_문맥이_다른_캐시는_사용하지_않는다() {
    var result =
        new MarketResult(
            MarketSource.RECENT_TRADE,
            now,
            MarketTestFixture.search(),
            new MarketPage(1, 10, 0, List.of()));
    when(values.get(anyString())).thenReturn(mapper.writeValueAsString(result));
    assertThat(cache.findPrices(MarketSource.ACTIVE_LISTING, MarketTestFixture.search())).isEmpty();
    verify(redis).delete(anyString());
    assertThat(count("prices", "invalid")).isEqualTo(1);
  }

  @Test
  void 읽기_장애와_손상_삭제_장애는_미적중이_아니다() {
    when(values.get(anyString()))
        .thenThrow(new DataAccessResourceFailureException("cache unavailable"));
    assertUnavailable(
        () -> cache.findPrices(MarketSource.ACTIVE_LISTING, MarketTestFixture.search()));
    doReturn("broken").when(values).get(anyString());
    when(redis.delete(anyString()))
        .thenThrow(new DataAccessResourceFailureException("cache unavailable"));
    assertUnavailable(cache::findOptions);
    assertThat(count("prices", "read_error")).isEqualTo(1);
    assertThat(count("options", "invalid")).isEqualTo(1);
    assertThat(count("options", "read_error")).isEqualTo(1);
    assertThat(registry.find("loakraken.market.cache.operations").tag("outcome", "miss").counter())
        .isNull();
  }

  /** 각인서 아이콘 해시를 읽다 실패하면 빈 값이 아니라 시세 스캔 읽기처럼 예외를 내고, 각인서 묶음의 read_error로 센다(#1450). 없으면 빈 값. */
  @Test
  @SuppressWarnings("unchecked")
  void 각인서_아이콘_읽기_장애는_빈_값이_아니라_장애다() {
    var hashes = mock(org.springframework.data.redis.core.HashOperations.class);
    when(redis.opsForHash()).thenReturn(hashes);
    when(hashes.entries("market:v1:relic-book-icons")).thenReturn(java.util.Map.of());
    assertThat(cache.findRelicBookIcons()).isEmpty();
    when(hashes.entries("market:v1:relic-book-icons"))
        .thenThrow(new DataAccessResourceFailureException("cache unavailable"));
    assertUnavailable(cache::findRelicBookIcons);
    assertThat(count("relic_books", "read_error")).isEqualTo(1);
  }

  @Test
  void TTL로_저장하고_쓰기_장애를_변환한다() {
    var result = new MarketOptionsResult(now, MarketTestFixture.options());
    cache.saveOptions(result);
    verify(values).set(eq("market:v1:options"), anyString(), eq(Duration.ofMinutes(10)));
    assertThat(count("options", "write_success")).isEqualTo(1);
    doThrow(new DataAccessResourceFailureException("cache unavailable"))
        .when(values)
        .set(anyString(), anyString(), any(Duration.class));
    assertUnavailable(() -> cache.saveOptions(result));
    assertThat(count("options", "write_error")).isEqualTo(1);
  }

  /**
   * 아크 그리드 탭 스캔을 저장하면 보드 캐시(3분, 화면은 그대로 새로움)와 따로 젬 교체 순위용 '마지막 아크 그리드 스캔'도 15분 둔다 — 예열(10분마다)과 보드
   * 방문 어느 쪽이 받아도 갱신되어 순위에 빈 때가 없다(PM 총괄 2026-11-22). 다른 탭은 젬 스냅숏을 쓰지 않는다.
   */
  @Test
  void 아크_그리드_탭_스캔은_보드_3분과_따로_젬_스냅숏을_15분_둔다() {
    cache.saveBoardScan(new MarketBoardScan(MarketTab.ARK_GRID, null, now, 0, List.of()));
    verify(values).set(anyString(), anyString(), eq(Duration.ofMinutes(3)));
    verify(values)
        .set(
            org.mockito.ArgumentMatchers.startsWith("market:v1:ark-grid-gem-snapshot"),
            anyString(),
            eq(Duration.ofMinutes(15)));
    org.mockito.Mockito.clearInvocations(values);
    cache.saveBoardScan(new MarketBoardScan(MarketTab.LIFE, null, now, 0, List.of()));
    verify(values).set(anyString(), anyString(), eq(Duration.ofMinutes(3)));
    verify(values, org.mockito.Mockito.never())
        .set(
            org.mockito.ArgumentMatchers.startsWith("market:v1:ark-grid-gem-snapshot"),
            anyString(),
            any(Duration.class));
  }

  /** 아바타·장비 상자(천천히 바뀌는 분류)는 가격·스캔 캐시를 5분 두고, 다른 분류는 그대로 30초·3분(#11 공식 호출 예산). */
  @Test
  void 천천히_바뀌는_분류는_가격과_스캔을_길게_캐시한다() {
    var avatar = search(20000);
    cache.savePrices(
        new MarketResult(
            MarketSource.ACTIVE_LISTING, now, avatar, new MarketPage(1, 10, 0, List.of())));
    verify(values).set(anyString(), anyString(), eq(Duration.ofMinutes(5)));
    var refining = search(50010);
    cache.savePrices(
        new MarketResult(
            MarketSource.ACTIVE_LISTING, now, refining, new MarketPage(1, 10, 0, List.of())));
    verify(values).set(anyString(), anyString(), eq(Duration.ofSeconds(30)));
    cache.saveBoardScan(new MarketBoardScan(MarketTab.EQUIPMENT_BOX, null, now, 0, List.of()));
    verify(values, org.mockito.Mockito.times(2))
        .set(anyString(), anyString(), eq(Duration.ofMinutes(5)));
    cache.saveBoardScan(new MarketBoardScan(MarketTab.LIFE, null, now, 0, List.of()));
    verify(values).set(anyString(), anyString(), eq(Duration.ofMinutes(3)));
  }

  @Test
  void 천천히_바뀌는_분류의_2분_된_가격은_적중이고_다른_분류는_만료다() {
    var old = now.minusSeconds(120);
    when(values.get(anyString()))
        .thenReturn(
            mapper.writeValueAsString(
                new MarketResult(
                    MarketSource.ACTIVE_LISTING,
                    old,
                    search(20000),
                    new MarketPage(1, 10, 0, List.of()))));
    assertThat(cache.findPrices(MarketSource.ACTIVE_LISTING, search(20000))).isPresent();
    when(values.get(anyString()))
        .thenReturn(
            mapper.writeValueAsString(
                new MarketResult(
                    MarketSource.ACTIVE_LISTING,
                    old,
                    search(50010),
                    new MarketPage(1, 10, 0, List.of()))));
    assertThat(cache.findPrices(MarketSource.ACTIVE_LISTING, search(50010))).isEmpty();
  }

  private static MarketSearch search(int categoryCode) {
    return new MarketSearch(
        categoryCode,
        null,
        null,
        null,
        null,
        1,
        MarketSearch.Sort.GRADE,
        MarketSearch.SortCondition.ASC);
  }

  @Test
  void 설정한_TTL은_양수여야_한다() {
    assertThatThrownBy(
            () ->
                new MarketCacheProperties(
                    Duration.ZERO,
                    Duration.ofMinutes(10),
                    Duration.ofMinutes(10),
                    Duration.ofMinutes(3),
                    Duration.ofMinutes(5)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                new MarketCacheProperties(
                    Duration.ofSeconds(30),
                    Duration.ofSeconds(-1),
                    Duration.ofMinutes(10),
                    Duration.ofMinutes(3),
                    Duration.ofMinutes(5)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private double count(String kind, String outcome) {
    return registry
        .get("loakraken.market.cache.operations")
        .tags("kind", kind, "outcome", outcome)
        .counter()
        .count();
  }

  private void assertUnavailable(org.assertj.core.api.ThrowableAssert.ThrowingCallable operation) {
    assertThatThrownBy(operation)
        .isInstanceOfSatisfying(
            BusinessException.class,
            error ->
                assertThat(error.errorCode()).isEqualTo(MarketErrorCode.MARKET_CACHE_UNAVAILABLE));
  }
}
