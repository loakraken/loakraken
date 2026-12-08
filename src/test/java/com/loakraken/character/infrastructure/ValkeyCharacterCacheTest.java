package com.loakraken.character.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.loakraken.CharacterTestFixture;
import com.loakraken.character.application.CharacterException;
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
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

class ValkeyCharacterCacheTest {
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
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
      new ValkeyCharacterCache(redis, mapper, properties, new CharacterMetrics(registry));

  ValkeyCharacterCacheTest() {
    when(redis.opsForValue()).thenReturn(values);
    RedisBytesStub.mirror(redis, values);
  }

  @Test
  void 적중과_미적중은_캐시_읽기마다_한번_기록한다() {
    when(values.get(anyString())).thenReturn(null, mapper.writeValueAsString(result()));
    assertThat(cache.find("비공개테스트명")).isEmpty();
    assertThat(cache.find("다른테스트명")).contains(result());
    assertThat(count("hit")).isEqualTo(1);
    assertThat(count("miss")).isEqualTo(1);
    assertThat(registry.getMeters())
        .allSatisfy(
            meter -> {
              // 태그는 결과(outcome)와 키 종류(kind)뿐이다. 캐릭터 이름·키 값은 넣지 않는다.
              assertThat(meter.getId().getTags())
                  .extracting(io.micrometer.core.instrument.Tag::getKey)
                  .containsExactlyInAnyOrder("outcome", "kind");
              assertThat(meter.getId().getTag("kind")).isEqualTo("summary");
              assertThat(meter.getId().toString()).doesNotContain("비공개테스트명", "다른테스트명", "test-key");
            });
  }

  /**
   * 읽기 길마다 키 종류를 kind 태그로 남긴다(PM 총괄 12-01, 다음 날 /character 화면 summary 적중률 읽기). 값은
   * summary·armory·siblings·missing의 닫힌 집합이고 모르는 키 끝은 other다. 동작(적중·미적중 판정)은 그대로다.
   */
  @Test
  void 읽기_길마다_키_종류를_남긴다() {
    when(values.get(anyString())).thenReturn(null);
    when(redis.hasKey(anyString())).thenReturn(true);
    assertThat(cache.find("모험가")).isEmpty();
    assertThat(cache.findArmory("모험가")).isEmpty();
    assertThat(cache.findSiblings("모험가")).isEmpty();
    assertThat(cache.isMissing("모험가")).isTrue();
    assertThat(count("miss", "summary")).isEqualTo(1);
    assertThat(count("miss", "armory")).isEqualTo(1);
    assertThat(count("miss", "siblings")).isEqualTo(1);
    assertThat(count("not_found_hit", "missing")).isEqualTo(1);

    cache.save("모험가", result());
    cache.saveArmory("모험가", result());
    assertThat(count("write_success", "summary")).isEqualTo(1);
    assertThat(count("write_success", "armory")).isEqualTo(1);

    assertThat(ValkeyCharacterCache.kind("character:v11:모험가:summary")).isEqualTo("summary");
    assertThat(ValkeyCharacterCache.kind("키끝없음")).isEqualTo("other");
    // 태그 값은 닫힌 집합: 모르는 종류는 other로 남는다(캐릭터 이름 같은 값이 태그가 되지 않게).
    new CharacterMetrics(registry).cache("모험가", CharacterMetrics.CacheOutcome.HIT);
    assertThat(count("hit", "other")).isEqualTo(1);
    assertThat(registry.find("loakraken.cache.operations").tag("kind", "모험가").counter()).isNull();
  }

  @Test
  void 손상된_캐시는_삭제한_후_미적중으로_기록한다() {
    when(values.get(anyString())).thenReturn("broken-secret-json");
    assertThat(cache.find("모험가")).isEmpty();
    verify(redis).delete("character:v11:모험가:summary");
    assertThat(count("invalid")).isEqualTo(1);
    assertThat(count("miss")).isEqualTo(1);
  }

  @Test
  void 읽기_장애는_미적중으로_위장하지_않는다() {
    when(values.get(anyString()))
        .thenThrow(new DataAccessResourceFailureException("connection-secret"));
    assertThatThrownBy(() -> cache.find("모험가")).isInstanceOf(CharacterException.class);
    assertThat(count("read_error")).isEqualTo(1);
    assertThat(registry.find("loakraken.cache.operations").tag("outcome", "miss").counter())
        .isNull();
  }

  @Test
  void 손상_캐시_삭제_실패도_읽기_오류로_기록한다() {
    when(values.get(anyString())).thenReturn("broken");
    when(redis.delete(anyString()))
        .thenThrow(new DataAccessResourceFailureException("delete-secret"));
    assertThatThrownBy(() -> cache.find("모험가")).isInstanceOf(CharacterException.class);
    assertThat(count("invalid")).isEqualTo(1);
    assertThat(count("read_error")).isEqualTo(1);
    assertThat(registry.find("loakraken.cache.operations").tag("outcome", "miss").counter())
        .isNull();
  }

  @Test
  void 쓰기_성공과_실패를_별도로_기록한다() {
    cache.save("모험가", result());
    doThrow(new DataAccessResourceFailureException("write-secret"))
        .when(values)
        .set(anyString(), anyString(), any(Duration.class));
    assertThatThrownBy(() -> cache.save("모험가", result())).isInstanceOf(CharacterException.class);
    assertThat(count("write_success")).isEqualTo(1);
    assertThat(count("write_error")).isEqualTo(1);
  }

  private double count(String outcome) {
    return registry.find("loakraken.cache.operations").tag("outcome", outcome).counters().stream()
        .mapToDouble(io.micrometer.core.instrument.Counter::count)
        .sum();
  }

  private double count(String outcome, String kind) {
    var counter =
        registry
            .find("loakraken.cache.operations")
            .tag("outcome", outcome)
            .tag("kind", kind)
            .counter();
    return counter == null ? 0 : counter.count();
  }

  private CharacterResult result() {
    var profile =
        new CharacterProfile(
            "모험가", "루페온", "바드", 70, new BigDecimal("1700"), null, 300, null, null, null, List.of());
    return new CharacterResult(
        CharacterTestFixture.details(
            profile, new CharacterLoadout(List.of(), null, null, null, null, null), List.of()),
        Instant.EPOCH);
  }
}
