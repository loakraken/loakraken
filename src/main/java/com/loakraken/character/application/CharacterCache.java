package com.loakraken.character.application;

import java.time.Duration;
import java.util.Optional;

public interface CharacterCache {
  /** 새로 저장하는 값의 만료까지 남은 시간. */
  Duration ttl();

  Optional<CharacterResult> find(String characterName);

  void save(String characterName, CharacterResult result);

  Optional<CharacterResult> findArmory(String characterName);

  /**
   * 요약이 있으면 요약, 없으면 전투정보 결과({@code find(name).or(() -> findArmory(name))}와 같은 값·지표·지우기·예외). Valkey
   * 캐시는 두 키를 저장소 왕복 한 번에 읽는다.
   */
  default Optional<CharacterResult> findSummaryOrArmory(String characterName) {
    return find(characterName).or(() -> findArmory(characterName));
  }

  void saveArmory(String characterName, CharacterResult result);

  /**
   * 전투정보 결과를 저장하고, 이 요청이 쓸 값을 돌려준다. 기본은 {@link #saveArmory} 뒤 넣은 값 그대로다. Valkey 구현은 메모가 켜져 있으면 저장한
   * 글을 바로 푼 값(다음 읽기가 메모에서 돌려줄 바로 그 객체)을 돌려준다(#1478).
   *
   * <p>시험 주의: Mockito {@code mock(CharacterCache.class)}는 기본 메서드도 null을 돌려준다. 채우는 길을 목으로 시험하면 이
   * 메서드를 따로 정하거나 {@code CALLS_REAL_METHODS}를 써야 한다. 아니면 조회 서비스가 null을 받는다.
   */
  default CharacterResult saveArmoryAndRead(String characterName, CharacterResult result) {
    saveArmory(characterName, result);
    return result;
  }

  Optional<CharacterSiblingsResult> findSiblings(String characterName);

  void saveSiblings(String characterName, CharacterSiblingsResult result);

  /** 공식 API가 최근(5분) 없다고 답한 이름인지(#108). 저장소 장애면 false라 정상 경로로 조회한다. */
  default boolean isMissing(String characterName) {
    return false;
  }

  /** 공식 API의 "없는 캐릭터" 응답을 짧게 기억한다. 타임아웃·429 등은 기록하지 않는다. 실패해도 예외를 던지지 않는다. */
  default void markMissing(String characterName) {}
}
