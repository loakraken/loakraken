package com.loakraken.character.infrastructure;

import com.loakraken.character.application.CharacterCache;
import com.loakraken.character.application.CharacterErrorCode;
import com.loakraken.character.application.CharacterException;
import com.loakraken.character.application.CharacterMetrics;
import com.loakraken.character.application.CharacterMetrics.CacheOutcome;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CharacterSiblingsResult;
import com.loakraken.common.lostark.LostArkProperties;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Predicate;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class ValkeyCharacterCache implements CharacterCache {
  /** 없는 캐릭터 기억 시간(#108). 새로 만든 캐릭터는 최대 이만큼 늦게 보인다. */
  static final Duration MISSING_TTL = Duration.ofMinutes(5);

  private final StringRedisTemplate redis;
  private final JsonMapper mapper;
  private final LostArkProperties properties;
  private final CharacterMetrics metrics;
  private final CharacterSnapshotMemo snapshots;

  @org.springframework.beans.factory.annotation.Autowired
  ValkeyCharacterCache(
      StringRedisTemplate redis,
      JsonMapper mapper,
      LostArkProperties properties,
      CharacterMetrics metrics,
      CharacterSnapshotMemo snapshots) {
    this.redis = redis;
    this.mapper = mapper;
    this.properties = properties;
    this.metrics = metrics;
    this.snapshots = snapshots;
  }

  /** 시험용: 기본(켬) 메모. */
  ValkeyCharacterCache(
      StringRedisTemplate redis,
      JsonMapper mapper,
      LostArkProperties properties,
      CharacterMetrics metrics) {
    this(
        redis,
        mapper,
        properties,
        metrics,
        new CharacterSnapshotMemo(true, properties.summaryTtl(), java.time.Clock.systemUTC()));
  }

  @Override
  public Duration ttl() {
    return properties.summaryTtl();
  }

  @Override
  public Optional<CharacterResult> find(String name) {
    return read(
        summaryKey(name),
        CharacterResult.class,
        result ->
            result.details() != null
                && result.fetchedAt() != null
                && result.details().siblings() != null
                && result.details().coverage().siblings() != null);
  }

  @Override
  public void save(String name, CharacterResult result) {
    write(summaryKey(name), result);
  }

  @Override
  public Optional<CharacterResult> findArmory(String name) {
    return read(
        armoryKey(name),
        CharacterResult.class,
        result ->
            result.details() != null
                && result.fetchedAt() != null
                && result.details().siblings() == null);
  }

  @Override
  public void saveArmory(String name, CharacterResult result) {
    write(armoryKey(name), result);
  }

  @Override
  public Optional<CharacterSiblingsResult> findSiblings(String name) {
    return read(siblingsKey(name), CharacterSiblingsResult.class, result -> true);
  }

  @Override
  public void saveSiblings(String name, CharacterSiblingsResult result) {
    write(siblingsKey(name), result);
  }

  @Override
  public boolean isMissing(String name) {
    try {
      boolean missing = Boolean.TRUE.equals(redis.hasKey(missingKey(name)));
      if (missing) metrics.cache(kind(missingKey(name)), CacheOutcome.NOT_FOUND_HIT);
      return missing;
    } catch (DataAccessException exception) {
      metrics.cache(kind(missingKey(name)), CacheOutcome.READ_ERROR);
      return false;
    }
  }

  @Override
  public void markMissing(String name) {
    try {
      redis.opsForValue().set(missingKey(name), "1", MISSING_TTL);
    } catch (DataAccessException exception) {
      metrics.cache(kind(missingKey(name)), CacheOutcome.WRITE_ERROR);
    }
  }

  private <T> Optional<T> read(String key, Class<T> type, Predicate<T> complete) {
    var kind = kind(key);
    // 캐릭터 결과(summary·armory)만 푼 값을 다시 쓴다(S6). 원정대 목록은 작아 예전처럼 매번 푼다.
    boolean memo = type == CharacterResult.class;
    try {
      String json = redis.opsForValue().get(key);
      if (json == null) {
        if (memo) snapshots.drop(key);
        metrics.cache(kind, CacheOutcome.MISS);
        return Optional.empty();
      }
      try {
        T result;
        if (memo && snapshots.enabled()) {
          var parsed = snapshots.parse(key, json, type, raw -> mapper.readValue(raw, type));
          metrics.snapshotMemo(kind, parsed.reused());
          result = parsed.value();
        } else result = mapper.readValue(json, type);
        if (result != null && complete.test(result)) {
          metrics.cache(kind, CacheOutcome.HIT);
          return Optional.of(result);
        }
      } catch (JacksonException ignored) {
        // 손상되거나 이전 버전인 캐시는 제거한 뒤 정상 경로로 다시 조회한다.
      }
      if (memo) snapshots.drop(key);
      metrics.cache(kind, CacheOutcome.INVALID);
      redis.delete(key);
      metrics.cache(kind, CacheOutcome.MISS);
      return Optional.empty();
    } catch (DataAccessException exception) {
      metrics.cache(kind, CacheOutcome.READ_ERROR);
      throw new CharacterException(CharacterErrorCode.CHARACTER_CACHE_UNAVAILABLE);
    }
  }

  private void write(String key, Object result) {
    var kind = kind(key);
    try {
      redis.opsForValue().set(key, mapper.writeValueAsString(result), properties.summaryTtl());
      metrics.cache(kind, CacheOutcome.WRITE_SUCCESS);
    } catch (DataAccessException | JacksonException exception) {
      metrics.cache(kind, CacheOutcome.WRITE_ERROR);
      throw new CharacterException(CharacterErrorCode.CHARACTER_CACHE_UNAVAILABLE);
    }
  }

  /** 캐시 키 종류(키 끝 ':summary' 등). 지표 태그는 닫힌 집합이라 모르는 끝은 other가 된다(CharacterMetrics). */
  static String kind(String key) {
    int colon = key == null ? -1 : key.lastIndexOf(':');
    return colon < 0 ? "other" : key.substring(colon + 1);
  }

  private String summaryKey(String name) {
    return "character:v11:" + name + ":summary";
  }

  private String armoryKey(String name) {
    return "character:v11:" + name + ":armory";
  }

  private String missingKey(String name) {
    return "character:v1:" + name + ":missing";
  }

  private String siblingsKey(String name) {
    return "character:v1:" + name + ":siblings";
  }
}
