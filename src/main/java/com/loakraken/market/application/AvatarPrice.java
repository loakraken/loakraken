package com.loakraken.market.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 스펙업 아바타 등급 줄의 비용(PM 총괄 12-04, 설계 메모 '아바타 비용'). 한 칸 = (직업, 부위, 목표 등급)의 거래소 즉시 구매 최저가. 칸 값은 정해진
 * 목록에서만 나온다(직업 30·부위 4·등급 2 = 칸 240개 이하, 보안 12-04).
 */
public final class AvatarPrice {
  private AvatarPrice() {}

  /** 아바타 부위와 공식 거래소 하위 분류(공식 /markets/options, 2026-10-18 캡처). 상하의 세트(20070)는 아직 줄이 없다. */
  public enum Part {
    WEAPON(20005),
    HEAD(20010),
    TOP(20050),
    BOTTOM(20060);

    private final int categoryCode;

    Part(int categoryCode) {
      this.categoryCode = categoryCode;
    }

    public int categoryCode() {
      return categoryCode;
    }

    /** 시뮬레이터 part 값(WEAPON·HEAD·TOP·BOTTOM) → 부위. 그 밖은 빈 값. */
    public static Optional<Part> of(String value) {
      for (var part : values()) if (part.name().equals(value)) return Optional.of(part);
      return Optional.empty();
    }
  }

  /** 목표 등급과 공식 거래소 등급 이름. */
  public enum Grade {
    HERO("영웅"),
    LEGENDARY("전설");

    private final String official;

    Grade(String official) {
      this.official = official;
    }

    public String official() {
      return official;
    }

    public static Optional<Grade> of(String value) {
      for (var grade : values()) if (grade.name().equals(value)) return Optional.of(grade);
      return Optional.empty();
    }
  }

  /**
   * 공식 거래소 직업 목록(공식 /markets/options Classes, 2026-10-18 캡처). 이 밖의 직업은 칸을 만들지 않는다(비용 미확정, 공식 호출
   * 없음).
   */
  public static final List<String> CLASSES =
      List.of(
          "버서커", "디스트로이어", "워로드", "홀리나이트", "슬레이어", "발키리", "아르카나", "서머너", "바드", "소서리스", "배틀마스터",
          "인파이터", "기공사", "창술사", "스트라이커", "브레이커", "블레이드", "데모닉", "리퍼", "소울이터", "호크아이", "데빌헌터",
          "블래스터", "스카우터", "건슬링어", "도화가", "기상술사", "환수사", "차원술사", "가디언나이트");

  /** 한 칸. className은 CLASSES 안의 값만 쓴다({@link #key}). */
  public record Key(String className, Part part, Grade grade) {
    public String id() {
      return className + ":" + part.name() + ":" + grade.name();
    }

    /** id → 칸. 정해진 목록 밖이면 빈 값. */
    public static Optional<Key> parse(String id) {
      if (id == null) return Optional.empty();
      var parts = id.split(":", -1);
      if (parts.length != 3) return Optional.empty();
      return key(parts[0], parts[1], parts[2]);
    }
  }

  /** 정해진 목록 안의 직업·부위·등급이면 칸, 아니면 빈 값. */
  public static Optional<Key> key(String className, String part, String grade) {
    if (className == null || !CLASSES.contains(className)) return Optional.empty();
    var p = Part.of(part);
    var g = Grade.of(grade);
    if (p.isEmpty() || g.isEmpty()) return Optional.empty();
    return Optional.of(new Key(className, p.get(), g.get()));
  }

  /** 칸 값: price가 null이면 그 검색에 가격 있는 매물이 없었다(매물 없음). observedAt은 공식 검색을 받은 시각. */
  public record Entry(Long price, Instant observedAt) {}

  /** 원하는 칸과 마지막으로 원한 시각. */
  public record Want(Key key, Instant at) {}
}
