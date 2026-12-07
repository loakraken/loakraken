package com.loakraken.character.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.loakraken.CharacterTestFixture;
import com.loakraken.character.application.CharacterMetrics;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.common.lostark.LostArkProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

/** 같은 캐릭터를 잇달아 읽으면 캐시 글이 그대로인 동안 푼 값을 다시 쓴다(PM 총괄 12-07 S6). 글이 바뀌거나 캐시가 비면 새로 푼다. */
class ValkeyCharacterCacheReuseTest {
  private final StringRedisTemplate redis = mock(StringRedisTemplate.class);

  @SuppressWarnings("unchecked")
  private final ValueOperations<String, String> values = mock(ValueOperations.class);

  private final JsonMapper mapper = new JsonMapper();
  private final LostArkProperties properties =
      new LostArkProperties(
          URI.create("https://example.com"),
          "test-key",
          Duration.ofSeconds(3),
          Duration.ofSeconds(5),
          90,
          4,
          Duration.ofMinutes(5));
  private final ValkeyCharacterCache cache =
      new ValkeyCharacterCache(
          redis, mapper, properties, new CharacterMetrics(new SimpleMeterRegistry()));

  ValkeyCharacterCacheReuseTest() {
    when(redis.opsForValue()).thenReturn(values);
    RedisBytesStub.mirror(redis, values);
  }

  @Test
  void 같은_글을_다시_읽으면_푼_값을_다시_쓴다() {
    var json = mapper.writeValueAsString(armory(Instant.EPOCH));
    when(values.get(anyString())).thenReturn(json);
    var first = cache.findArmory("모험가").orElseThrow();
    var second = cache.findArmory("모험가").orElseThrow();
    assertThat(second).isEqualTo(armory(Instant.EPOCH));
    assertThat(second).as("두 번째 읽기는 새로 풀지 않는다").isSameAs(first);
  }

  @Test
  void 글이_바뀌면_새로_푼다() {
    var later = Instant.EPOCH.plusSeconds(60);
    when(values.get(anyString()))
        .thenReturn(
            mapper.writeValueAsString(armory(Instant.EPOCH)),
            mapper.writeValueAsString(armory(later)));
    cache.findArmory("모험가").orElseThrow();
    assertThat(cache.findArmory("모험가").orElseThrow().fetchedAt()).isEqualTo(later);
  }

  @Test
  void 캐시가_비면_들고_있던_값을_버린다() {
    var json = mapper.writeValueAsString(armory(Instant.EPOCH));
    when(values.get(anyString())).thenReturn(json, null, json);
    var first = cache.findArmory("모험가").orElseThrow();
    assertThat(cache.findArmory("모험가")).isEmpty();
    var third = cache.findArmory("모험가").orElseThrow();
    assertThat(third).isEqualTo(first).isNotSameAs(first);
  }

  private CharacterResult armory(Instant fetchedAt) {
    var profile =
        new CharacterProfile(
            "모험가", "루페온", "바드", 70, new BigDecimal("1700"), null, 300, null, null, null, List.of());
    return new CharacterResult(
        CharacterTestFixture.details(
            profile, new CharacterLoadout(List.of(), null, null, null, null, null), null),
        fetchedAt);
  }
}
