package com.loakraken.character.application;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** 태그는 고정된 열거형만 사용하며 이름, URL, 키, 예외 메시지를 받지 않는다. */
@Component
public class CharacterMetrics {
  private final MeterRegistry registry;

  public CharacterMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  /**
   * 캐릭터 캐시 동작 수(loakraken.cache.operations{outcome, kind}). kind는 캐시 키
   * 종류(summary·armory·siblings·missing, 모르면 other)라 값이 다섯뿐이다(#1185 view 태그처럼). /character 화면의
   * summary 적중률을 따로 보려고 붙였다(PM 총괄 12-01).
   */
  public void cache(String kind, CacheOutcome outcome) {
    registry
        .counter("loakraken.cache.operations", "outcome", tag(outcome), "kind", cacheKind(kind))
        .increment();
  }

  /**
   * 캐릭터 결과를 푼 값을 다시 썼는지(loakraken.character.snapshot_memo{kind, outcome}, PM 총괄 12-07 S6). kind는
   * summary·armory(그 밖은 other), outcome은 reused(들고 있던 값)·parsed(새로 품). 메모 스위치가 꺼져 있으면 남기지 않는다.
   */
  public void snapshotMemo(String kind, boolean reused) {
    registry
        .counter(
            "loakraken.character.snapshot_memo",
            "kind",
            "summary".equals(kind) || "armory".equals(kind) ? kind : "other",
            "outcome",
            reused ? "reused" : "parsed")
        .increment();
  }

  /** 캐시 키 종류 태그의 닫힌 집합. 그 밖의 값은 other. */
  static final java.util.Set<String> CACHE_KINDS =
      java.util.Set.of("summary", "armory", "siblings", "missing");

  static String cacheKind(String kind) {
    return kind != null && CACHE_KINDS.contains(kind) ? kind : "other";
  }

  public void search(boolean success) {
    registry
        .counter("loakraken.character.searches", "outcome", success ? "success" : "failure")
        .increment();
  }

  public void history(boolean success) {
    registry
        .counter("loakraken.character.history.writes", "outcome", success ? "success" : "failure")
        .increment();
  }

  /** 장비 요약 기록 결과: created·confirmed·skipped·failed(#146). */
  public void equipmentSummary(String outcome) {
    registry
        .counter(
            "loakraken.character.equipment_summary.writes",
            "outcome",
            outcome.toLowerCase(java.util.Locale.ROOT))
        .increment();
  }

  /** 원정대 전투력 불러오기 결과: ok·partial·limited·cooldown. */
  public void rosterRefresh(String outcome) {
    registry.counter("loakraken.character.roster_refresh", "outcome", outcome).increment();
  }

  public void cards(boolean success) {
    registry
        .counter("loakraken.character.cards.writes", "outcome", success ? "success" : "failure")
        .increment();
  }

  /**
   * 버린 캐릭터 쓰기 수(loakraken.character.writes.dropped{reason}). reason은 queue_full(대기열 가득)·shutdown(종료
   * 때 대기열에 남음, 종료가 시작된 뒤 들어와 거절됨)·error(검색 쓰기 작업의 예상 못 한 예외)뿐이다.
   */
  public void writesDropped(String reason, int count) {
    registry
        .counter("loakraken.character.writes.dropped", "reason", droppedReason(reason))
        .increment(count);
  }

  /** 카드 작업자 대기열에 든 쓰기 수(loakraken.character.writes.queue, 게이지). 태그 없음. */
  public void writesQueue(java.util.Collection<?> queue) {
    io.micrometer.core.instrument.Gauge.builder(
            "loakraken.character.writes.queue", queue, java.util.Collection::size)
        .strongReference(true)
        .register(registry);
  }

  static final java.util.Set<String> DROPPED_REASONS =
      java.util.Set.of("queue_full", "shutdown", "error");

  static String droppedReason(String reason) {
    return reason != null && DROPPED_REASONS.contains(reason) ? reason : "other";
  }

  /**
   * 검색 쓰기 지연(loakraken.character.search_writes.delay): 작업자 대기열에 넣은 때부터 관측 이력 쓰기가 끝난 때까지. 웹 기록 탭이
   * 이력을 묻는 때와 견준다. 분포는 히스토그램 버킷으로 낸다(다른 타이머와 같음).
   */
  public void searchWriteDelay(java.time.Duration delay) {
    io.micrometer.core.instrument.Timer.builder("loakraken.character.search_writes.delay")
        .publishPercentileHistogram()
        .register(registry)
        .record(delay);
  }

  public void popular(boolean success) {
    registry
        .counter("loakraken.character.popular.writes", "outcome", success ? "success" : "failure")
        .increment();
  }

  public void views(boolean success) {
    registry
        .counter("loakraken.character.views.writes", "outcome", success ? "success" : "failure")
        .increment();
  }

  private String tag(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }

  public enum CacheOutcome {
    HIT,
    MISS,
    INVALID,
    READ_ERROR,
    WRITE_SUCCESS,
    WRITE_ERROR,
    NOT_FOUND_HIT
  }
}
