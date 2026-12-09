package com.loakraken.character.infrastructure;

import com.loakraken.character.application.CharacterCache;
import com.loakraken.character.application.CharacterErrorCode;
import com.loakraken.character.application.CharacterException;
import com.loakraken.character.application.CharacterMetrics;
import com.loakraken.character.application.CharacterMetrics.CacheOutcome;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.CharacterSiblingsResult;
import com.loakraken.common.lostark.LostArkProperties;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Predicate;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.serializer.RedisSerializer;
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
        summaryKey(name), CharacterResult.class, ValkeyCharacterCache::completeSummary, null);
  }

  private static boolean completeSummary(CharacterResult result) {
    return result.details() != null
        && result.fetchedAt() != null
        && result.details().siblings() != null
        && result.details().coverage().siblings() != null;
  }

  private static boolean completeArmory(CharacterResult result) {
    return result.details() != null
        && result.fetchedAt() != null
        && result.details().siblings() == null;
  }

  /**
   * 요약 키를 GET하고, 요약이 없을 때만 전투정보 키를 GET한다(저장소 안에서, 왕복 한 번). 키는 KEYS로 받고 스크립트 안에서 만들지 않는다. 답의 첫 글이
   * 무엇을 받았는지 말한다: s(요약 글), a(요약 없음, 전투정보 글), n(둘 다 없음). 키 하나의 GET이 오류(다른 종류 값 등)면 es·ea로 알려, 그 키의
   * GET이 실패한 것과 같게 다룬다. 저장소 쪽 스크립트 오류는 GET 하나가 실패한 것과 같다.
   */
  @SuppressWarnings({"unchecked", "rawtypes"})
  private static final DefaultRedisScript<java.util.List> SUMMARY_OR_ARMORY =
      new DefaultRedisScript<>(
          """
          local s = redis.pcall('GET', KEYS[1])
          if type(s) == 'table' and s.err then return {'es'} end
          if s then return {'s', s} end
          local a = redis.pcall('GET', KEYS[2])
          if type(a) == 'table' and a.err then return {'ea'} end
          if a then return {'a', a} end
          return {'n'}
          """,
          java.util.List.class);

  /** 스크립트 답을 바이트 그대로 받는다(메모가 켜져 있으면 GET처럼 바이트, 꺼져 있으면 GET처럼 UTF-8 글로 바꿈). */
  @SuppressWarnings({"unchecked", "rawtypes"})
  private static final RedisSerializer<java.util.List> REPLY_BYTES =
      (RedisSerializer) RedisSerializer.byteArray();

  /**
   * 요약이 있으면 요약, 없으면 전투정보({@code find(name).or(() -> findArmory(name))}와 같은 답·지표·지우기·예외)를 저장소 왕복 한
   * 번에 읽는다. 요약이 없을 때만 전투정보를 읽으므로 요약이 맞는 요청은 전투정보 값을 받지 않는다. 받은 값은 find·findArmory와 같은 길(푼 값 기억, 지표,
   * 손상 지우기)로 다룬다. 요약 값이 있지만 맞지 않으면(손상·다른 모양) 지우고 지금처럼 전투정보를 GET한다. 스크립트가 실패하면(연결·시간 초과·저장소 오류)
   * find의 GET이 실패한 것과 같다(요약 read_error, 저장소 장애 예외 503). 스크립트는 EVALSHA로 보내고, 저장소에 없으면(NOSCRIPT) 한 번
   * 보내 싣는다(스프링 스크립트 실행기). 답 모양이 다르면 지금처럼 키마다 GET한다.
   */
  @Override
  public Optional<CharacterResult> findSummaryOrArmory(String name) {
    String summary = summaryKey(name);
    String armory = armoryKey(name);
    java.util.List<byte[]> reply;
    try {
      reply =
          redis.execute(
              SUMMARY_OR_ARMORY,
              RedisSerializer.string(),
              REPLY_BYTES,
              java.util.List.of(summary, armory));
    } catch (DataAccessException exception) {
      metrics.cache(kind(summary), CacheOutcome.READ_ERROR);
      throw new CharacterException(CharacterErrorCode.CHARACTER_CACHE_UNAVAILABLE);
    }
    String tag =
        reply == null || reply.isEmpty() || reply.get(0) == null
            ? ""
            : new String(reply.get(0), java.nio.charset.StandardCharsets.UTF_8);
    switch (tag) {
      case "es" -> {
        metrics.cache(kind(summary), CacheOutcome.READ_ERROR);
        throw new CharacterException(CharacterErrorCode.CHARACTER_CACHE_UNAVAILABLE);
      }
      case "s" -> {
        if (reply.size() != 2) break;
        var hit =
            read(
                summary,
                CharacterResult.class,
                ValkeyCharacterCache::completeSummary,
                prefetched(reply.get(1)));
        return hit.isPresent() ? hit : findArmory(name);
      }
      case "a", "n", "ea" -> {
        if (tag.equals("a") && reply.size() != 2) break;
        // 요약 키가 없었다: 지금 find의 GET이 빈 값을 받은 것과 같게 센다.
        read(
            summary,
            CharacterResult.class,
            ValkeyCharacterCache::completeSummary,
            prefetched(null));
        if (tag.equals("ea")) {
          metrics.cache(kind(armory), CacheOutcome.READ_ERROR);
          throw new CharacterException(CharacterErrorCode.CHARACTER_CACHE_UNAVAILABLE);
        }
        return read(
            armory,
            CharacterResult.class,
            ValkeyCharacterCache::completeArmory,
            prefetched(tag.equals("a") ? reply.get(1) : null));
      }
      default -> {}
    }
    return CharacterCache.super.findSummaryOrArmory(name);
  }

  /** 스크립트로 받은 키 하나의 값을 GET으로 받은 것처럼(메모가 켜져 있으면 바이트, 꺼져 있으면 UTF-8 글, 키가 없으면 null). */
  private Prefetched prefetched(byte[] bytes) {
    if (snapshots.enabled() || bytes == null) return new Prefetched(bytes);
    return new Prefetched(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
  }

  /** 미리 받은 키 하나의 값(메모가 켜져 있으면 바이트, 꺼져 있으면 글, 키가 없으면 null). */
  private record Prefetched(Object value) {}

  @Override
  public void save(String name, CharacterResult result) {
    write(summaryKey(name), result);
  }

  @Override
  public Optional<CharacterResult> findArmory(String name) {
    return read(armoryKey(name), CharacterResult.class, ValkeyCharacterCache::completeArmory, null);
  }

  @Override
  public void saveArmory(String name, CharacterResult result) {
    write(armoryKey(name), result);
  }

  /**
   * 저장한 글을 같은 바이트로 메모에 넣고(그 글을 푼 값), 그 값을 돌려준다(#1478). 다음 읽기는 바이트가 같으면 메모에서 이 객체를 돌려주므로 채운 요청과 다음
   * 요청이 같은 객체를 본다(검색 응답 다시 쓰기가 두 번째 검색부터 맞는다). 이 요청이 쓰는 값은 예전에 다음 읽기가 돌려주던 값(저장한 글을 푼 값)과 같다. 메모가
   * 꺼져 있거나, 풀지 못하거나, 전투정보 결과로 모자라면 넣은 값을 그대로 돌려준다(예전과 같음). 지표는 저장 하나만 센다(예전과 같음).
   */
  @Override
  public CharacterResult saveArmoryAndRead(String name, CharacterResult result) {
    var key = armoryKey(name);
    var text = write(key, result);
    var bytes = text.getBytes(StandardCharsets.UTF_8);
    // 메모가 꺼졌거나 한도를 넘는 글은 들지 않는다. 미리 풀어도 다음 읽기가 같은 객체를 받지 못하므로 풀지 않고 넣은 값을 쓴다(코드 리뷰 #1478 참고).
    if (!snapshots.keeps(bytes, text)) {
      snapshots.drop(key);
      return result;
    }
    try {
      var stored =
          snapshots
              .parse(
                  key,
                  bytes,
                  CharacterResult.class,
                  json -> mapper.readValue(json, CharacterResult.class))
              .value();
      if (stored != null && completeArmory(stored)) return stored;
    } catch (JacksonException ignored) {
      // 풀지 못한 글은 다음 읽기가 예전처럼 지우고 다시 받는다. 이 요청은 넣은 값을 쓴다.
    }
    snapshots.drop(key);
    return result;
  }

  @Override
  public Optional<CharacterSiblingsResult> findSiblings(String name) {
    return read(siblingsKey(name), CharacterSiblingsResult.class, result -> true, null);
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

  /** prefetched가 있으면 GET 대신 그 값을 쓴다(findSummaryOrArmory의 스크립트 답). 나머지 길은 같다. */
  private <T> Optional<T> read(
      String key, Class<T> type, Predicate<T> complete, Prefetched prefetched) {
    var kind = kind(key);
    // 캐릭터 결과(summary·armory)만 푼 값을 다시 쓴다(S6). 원정대 목록은 작아 예전처럼 매번 푼다.
    // 메모가 켜져 있으면 같은 GET을 바이트로 받아 메모와 바이트로 맞춘다(글로 바꾸지 않음). 꺼져 있으면 예전과 똑같이 글로 받는다.
    boolean memo = type == CharacterResult.class && snapshots.enabled();
    try {
      byte[] bytes = !memo ? null : prefetched != null ? (byte[]) prefetched.value() : rawGet(key);
      String json =
          memo
              ? null
              : prefetched != null ? (String) prefetched.value() : redis.opsForValue().get(key);
      if (bytes == null && json == null) {
        if (memo) snapshots.drop(key);
        metrics.cache(kind, CacheOutcome.MISS);
        return Optional.empty();
      }
      try {
        T result;
        if (memo) {
          var parsed = snapshots.parse(key, bytes, type, text -> mapper.readValue(text, type));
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

  /**
   * 같은 키(템플릿과 같은 UTF-8 키 바이트)에 GET 한 번을 같은 연결 팩토리로 보내고 값을 바이트 그대로 받는다. 값 글
   * 바꾸기(StringRedisSerializer)만 빠진다. 연결 오류는 opsForValue().get처럼 DataAccessException으로 온다.
   */
  private byte[] rawGet(String key) {
    byte[] rawKey = RedisSerializer.string().serialize(key);
    return redis.execute(
        (RedisCallback<byte[]>) connection -> connection.stringCommands().get(rawKey));
  }

  /** 저장하고 저장한 글을 돌려준다. */
  private String write(String key, Object result) {
    var kind = kind(key);
    try {
      var text = mapper.writeValueAsString(result);
      redis.opsForValue().set(key, text, properties.summaryTtl());
      metrics.cache(kind, CacheOutcome.WRITE_SUCCESS);
      return text;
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
