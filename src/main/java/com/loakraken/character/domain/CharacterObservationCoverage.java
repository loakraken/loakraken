package com.loakraken.character.domain;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

public record CharacterObservationCoverage(
    ObservationState equipment,
    Section engravings,
    Section gems,
    Section cards,
    Section arkPassive,
    Section arkGrid,
    ObservationState siblings,
    ObservationState skills,
    ObservationState avatars,
    ObservationState collectibles) {
  public CharacterObservationCoverage(
      ObservationState equipment,
      Section engravings,
      Section gems,
      Section cards,
      Section arkPassive,
      Section arkGrid,
      ObservationState siblings,
      ObservationState skills) {
    this(
        equipment,
        engravings,
        gems,
        cards,
        arkPassive,
        arkGrid,
        siblings,
        skills,
        ObservationState.NOT_PROVIDED,
        ObservationState.NOT_PROVIDED);
  }

  public CharacterObservationCoverage(
      ObservationState equipment,
      Section engravings,
      Section gems,
      Section cards,
      Section arkPassive,
      Section arkGrid,
      ObservationState siblings) {
    this(
        equipment,
        engravings,
        gems,
        cards,
        arkPassive,
        arkGrid,
        siblings,
        ObservationState.NOT_PROVIDED);
  }

  public CharacterObservationCoverage {
    Objects.requireNonNull(equipment);
    Objects.requireNonNull(engravings);
    Objects.requireNonNull(gems);
    Objects.requireNonNull(cards);
    Objects.requireNonNull(arkPassive);
    Objects.requireNonNull(arkGrid);
    Objects.requireNonNull(skills);
    Objects.requireNonNull(avatars);
    Objects.requireNonNull(collectibles);
  }

  /**
   * collections는 해당 섹션의 명시적으로 매핑한 최상위 목록 상태다. 키 이름 순서로 고정해 든다(#1479). Map.copyOf는 순회 순서가 JVM을 띄울
   * 때마다 달라 같은 결과라도 인스턴스마다 응답·캐시 글의 키 순서가 달랐다. 캐시 글을 다시 풀 때도 이 생성자를 거치므로 예전에 쓴 글도 같은 순서가 된다. 값은 예전처럼
   * null을 받지 않고, 바꿀 수 없다.
   */
  public record Section(ObservationState state, Map<String, ObservationState> collections) {
    public Section {
      Objects.requireNonNull(state);
      if (state == ObservationState.PROVIDED_EMPTY) {
        throw new IllegalArgumentException("객체 섹션에는 빈 목록 상태를 사용할 수 없습니다.");
      }
      var sorted = new TreeMap<String, ObservationState>();
      collections.forEach(
          (key, value) -> sorted.put(Objects.requireNonNull(key), Objects.requireNonNull(value)));
      collections = Collections.unmodifiableSortedMap(sorted);
    }
  }
}
