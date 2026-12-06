package com.loakraken.market.application;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** 아바타 칸 시세 저장소(Valkey). 칸 키는 정해진 목록에서만 나온다(240개 이하). */
public interface AvatarPriceStorePort {
  Optional<AvatarPrice.Entry> find(AvatarPrice.Key key);

  void save(AvatarPrice.Key key, AvatarPrice.Entry entry, Duration ttl);

  /** 스펙업이 값을 못 찾은 칸을 원함으로 남긴다(같은 칸은 시각만 바뀐다). */
  void want(AvatarPrice.Key key, Instant at);

  /** since 뒤에 원한 칸(오래 원한 것부터). 목록 밖 값은 빼고 준다. */
  List<AvatarPrice.Want> wantedSince(Instant since);

  /** since 전에 원한 칸을 지운다. */
  void dropWantsBefore(Instant since);

  /** 그날(KST) 예열이 쓴 공식 검색 페이지 수에 pages를 더하고 합을 준다. */
  long addPages(LocalDate day, int pages);

  /** 그날(KST) 예열이 쓴 공식 검색 페이지 수. */
  long pages(LocalDate day);
}
