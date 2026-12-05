package com.loakraken.market.infrastructure;

import com.loakraken.market.application.AvatarPrice;
import com.loakraken.market.application.AvatarPriceStorePort;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 아바타 칸 시세(Valkey). 칸 값은 문자열 "가격|관측 epoch ms"(매물 없음은 가격 자리 "-"), 원함은 정렬 집합(점수 = 마지막으로 원한 epoch ms),
 * 그날 페이지 수는 정수(이틀 보관). 키는 정해진 목록의 칸 id만 쓴다.
 */
@Component
class ValkeyAvatarPriceStore implements AvatarPriceStorePort {
  static final String PREFIX = "market:avatar-price:";
  static final String WANTS = PREFIX + "wants";
  private final StringRedisTemplate redis;

  ValkeyAvatarPriceStore(StringRedisTemplate redis) {
    this.redis = redis;
  }

  @Override
  public Optional<AvatarPrice.Entry> find(AvatarPrice.Key key) {
    var value = redis.opsForValue().get(PREFIX + "cell:" + key.id());
    if (value == null) return Optional.empty();
    var parts = value.split("\\|", -1);
    if (parts.length != 2) return Optional.empty();
    try {
      Long price = "-".equals(parts[0]) ? null : Long.parseLong(parts[0]);
      return Optional.of(
          new AvatarPrice.Entry(price, Instant.ofEpochMilli(Long.parseLong(parts[1]))));
    } catch (NumberFormatException exception) {
      return Optional.empty();
    }
  }

  @Override
  public void save(AvatarPrice.Key key, AvatarPrice.Entry entry, Duration ttl) {
    var value =
        (entry.price() == null ? "-" : String.valueOf(entry.price()))
            + "|"
            + entry.observedAt().toEpochMilli();
    redis.opsForValue().set(PREFIX + "cell:" + key.id(), value, ttl);
  }

  @Override
  public void want(AvatarPrice.Key key, Instant at) {
    redis.opsForZSet().add(WANTS, key.id(), at.toEpochMilli());
  }

  @Override
  public List<AvatarPrice.Want> wantedSince(Instant since) {
    var rows =
        redis
            .opsForZSet()
            .rangeByScoreWithScores(WANTS, since.toEpochMilli(), Double.POSITIVE_INFINITY);
    var wants = new ArrayList<AvatarPrice.Want>();
    if (rows == null) return wants;
    for (var row : rows) {
      if (row.getValue() == null || row.getScore() == null) continue;
      AvatarPrice.Key.parse(row.getValue())
          .ifPresent(
              key ->
                  wants.add(
                      new AvatarPrice.Want(key, Instant.ofEpochMilli(row.getScore().longValue()))));
    }
    return wants;
  }

  @Override
  public void dropWantsBefore(Instant since) {
    redis
        .opsForZSet()
        .removeRangeByScore(WANTS, Double.NEGATIVE_INFINITY, since.toEpochMilli() - 1);
  }

  @Override
  public long addPages(LocalDate day, int pages) {
    var key = PREFIX + "pages:" + day;
    var total = redis.opsForValue().increment(key, pages);
    redis.expire(key, Duration.ofDays(2));
    return total == null ? pages : total;
  }

  @Override
  public long pages(LocalDate day) {
    var value = redis.opsForValue().get(PREFIX + "pages:" + day);
    if (value == null) return 0;
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException exception) {
      return 0;
    }
  }
}
