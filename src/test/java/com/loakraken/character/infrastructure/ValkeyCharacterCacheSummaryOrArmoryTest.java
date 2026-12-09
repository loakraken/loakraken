package com.loakraken.character.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.loakraken.CharacterTestFixture;
import com.loakraken.character.application.CharacterException;
import com.loakraken.character.application.CharacterMetrics;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.common.lostark.LostArkProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;

/**
 * 요약 또는 전투정보 읽기(warm reads 3a): 두 키를 MGET 한 번으로 받아도 find 다음 findArmory와 같은 답, 같은 지표, 같은 지우기를 내야 한다.
 * 키마다 없음·맞음· 손상·다른 모양을 모두 맞춰 보고(메모 켬·꺼짐), 저장소 명령은 MGET 하나(지우기 빼고)인지 센다.
 */
class ValkeyCharacterCacheSummaryOrArmoryTest {
  private static final String SUMMARY = "character:v11:모험가:summary";
  private static final String ARMORY = "character:v11:모험가:armory";
  private static final JsonMapper MAPPER = new JsonMapper();
  private static final LostArkProperties PROPERTIES =
      new LostArkProperties(
          URI.create("https://example.com"),
          "test-key",
          Duration.ofSeconds(3),
          Duration.ofSeconds(5),
          90,
          4,
          Duration.ofMinutes(5));

  /** 키 하나에 둘 값: 없음, 그 키에 맞는 값, 손상된 글, 다른 키 모양(요약 자리에 전투정보 값, 전투정보 자리에 요약 값). */
  private static final List<String> STATES = List.of("absent", "valid", "corrupt", "other shape");

  @Test
  void 두_키의_모든_조합에서_따로_읽기와_같은_답_지표_지우기를_내고_명령은_MGET_하나다() {
    int checked = 0;
    for (boolean memo : new boolean[] {false, true})
      for (var summaryState : STATES)
        for (var armoryState : STATES) {
          String label = "memo=" + memo + " summary=" + summaryState + " armory=" + armoryState;
          var seed = new HashMap<String, String>();
          put(seed, SUMMARY, summaryState, true);
          put(seed, ARMORY, armoryState, false);

          var apart = new Store(memo, seed);
          var expected = apart.cache.find("모험가").or(() -> apart.cache.findArmory("모험가"));
          var together = new Store(memo, seed);
          var actual = together.cache.findSummaryOrArmory("모험가");

          assertThat(actual).as(label).isEqualTo(expected);
          assertThat(together.counts()).as(label + " 지표").isEqualTo(apart.counts());
          assertThat(together.data).as(label + " 남은 키").isEqualTo(apart.data);
          assertThat(together.reads())
              .as(label + " 읽기 명령")
              .containsExactly(memo ? "mGet" : "multiGet");
          checked++;
        }
    assertThat(checked).isEqualTo(2 * STATES.size() * STATES.size());
  }

  @Test
  void 요약이_맞으면_전투정보_값은_세지도_지우지도_않는다() {
    for (boolean memo : new boolean[] {false, true}) {
      var seed = new HashMap<String, String>();
      put(seed, SUMMARY, "valid", true);
      put(seed, ARMORY, "corrupt", false);
      var store = new Store(memo, seed);
      assertThat(store.cache.findSummaryOrArmory("모험가")).isPresent();
      assertThat(store.counts()).as("memo=" + memo).isEqualTo(Map.of("summary/hit", 1.0));
      assertThat(store.data).as("손상된 전투정보도 그대로 둔다(따로 읽을 때 읽지 않던 키)").containsKey(ARMORY);
    }
  }

  @Test
  void MGET이_실패하면_요약_GET이_실패한_것과_같다() {
    for (boolean memo : new boolean[] {false, true}) {
      var apart = new Store(memo, Map.of());
      apart.failing = true;
      assertThatThrownBy(() -> apart.cache.find("모험가").or(() -> apart.cache.findArmory("모험가")))
          .isInstanceOf(CharacterException.class);
      var together = new Store(memo, Map.of());
      together.failing = true;
      var probe = new Store(memo, Map.of());
      probe.failing = true;
      assertThatThrownBy(() -> together.cache.findSummaryOrArmory("모험가"))
          .isInstanceOf(CharacterException.class)
          .hasMessage(catchMessage(probe));
      assertThat(together.counts())
          .as("memo=" + memo)
          .isEqualTo(apart.counts())
          .isEqualTo(Map.of("summary/read_error", 1.0));
      assertThat(together.reads()).hasSize(1);
    }
  }

  private static String catchMessage(Store apart) {
    try {
      apart.cache.find("모험가");
    } catch (CharacterException exception) {
      return exception.getMessage();
    }
    throw new AssertionError("실패하지 않았다");
  }

  private static void put(Map<String, String> data, String key, String state, boolean summaryKey) {
    switch (state) {
      case "absent" -> {}
      case "valid" -> data.put(key, MAPPER.writeValueAsString(result(summaryKey)));
      case "corrupt" -> data.put(key, "{\"details\":");
      case "other shape" -> data.put(key, MAPPER.writeValueAsString(result(!summaryKey)));
      default -> throw new IllegalArgumentException(state);
    }
  }

  /** 요약 값은 원정대 목록이 있고, 전투정보 값은 없다(ValkeyCharacterCache의 맞는 모양). */
  private static CharacterResult result(boolean summary) {
    var profile =
        new CharacterProfile(
            "모험가", "루페온", "바드", 70, new BigDecimal("1700"), null, 300, null, null, null, List.of());
    return new CharacterResult(
        CharacterTestFixture.details(
            profile,
            new CharacterLoadout(List.of(), null, null, null, null, null, List.of()),
            summary ? List.of() : null),
        Instant.EPOCH,
        Instant.EPOCH,
        null);
  }

  /** 메모리 위의 모의 Valkey: 글 GET·MGET, 바이트 GET·MGET, 지우기. 읽기 명령 이름을 차례로 남긴다. */
  private static final class Store {
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    final Map<String, String> data;
    final List<String> reads = new ArrayList<>();
    boolean failing;
    final ValkeyCharacterCache cache;

    @SuppressWarnings("unchecked")
    Store(boolean memo, Map<String, String> seed) {
      data = new HashMap<>(seed);
      ValueOperations<String, String> values = mock(ValueOperations.class);
      when(redis.opsForValue()).thenReturn(values);
      when(values.get(anyString()))
          .thenAnswer(
              call -> {
                read("get");
                return data.get((String) call.getArgument(0));
              });
      when(values.multiGet(anyList()))
          .thenAnswer(
              call -> {
                read("multiGet");
                var out = new ArrayList<String>();
                for (var key : (List<String>) call.getArgument(0)) out.add(data.get(key));
                return out;
              });
      when(redis.delete(anyString()))
          .thenAnswer(call -> data.remove((String) call.getArgument(0)) != null);
      var connection = mock(RedisConnection.class);
      var strings = mock(RedisStringCommands.class);
      when(connection.stringCommands()).thenReturn(strings);
      when(strings.get(any(byte[].class)))
          .thenAnswer(
              call -> {
                read("get");
                return bytes(data.get(text(call.getArgument(0))));
              });
      when(strings.mGet(any(byte[][].class)))
          .thenAnswer(
              call -> {
                read("mGet");
                var out = new ArrayList<byte[]>();
                for (var raw : keys(call.getRawArguments())) out.add(bytes(data.get(text(raw))));
                return out;
              });
      when(redis.execute(any(RedisCallback.class)))
          .thenAnswer(call -> ((RedisCallback<?>) call.getArgument(0)).doInRedis(connection));
      cache =
          new ValkeyCharacterCache(
              redis,
              MAPPER,
              PROPERTIES,
              new CharacterMetrics(registry),
              new CharacterSnapshotMemo(memo, PROPERTIES.summaryTtl(), Clock.systemUTC()));
    }

    private void read(String command) {
      reads.add(command);
      if (failing) throw new QueryTimeoutException("down");
    }

    List<String> reads() {
      return reads;
    }

    Map<String, Double> counts() {
      var out = new TreeMap<String, Double>();
      for (Counter counter : registry.find("loakraken.cache.operations").counters())
        if (counter.count() > 0)
          out.put(
              counter.getId().getTag("kind") + "/" + counter.getId().getTag("outcome"),
              counter.count());
      return out;
    }

    /** 가변 인자 MGET의 키: 모의 객체는 배열 하나(byte[][])나 키 여럿으로 넘긴다. */
    private static List<byte[]> keys(Object[] raw) {
      var out = new ArrayList<byte[]>();
      for (var arg : raw)
        if (arg instanceof byte[][] many) out.addAll(List.of(many));
        else out.add((byte[]) arg);
      return out;
    }

    private static String text(byte[] raw) {
      return new String(raw, StandardCharsets.UTF_8);
    }

    private static byte[] bytes(String value) {
      return value == null ? null : value.getBytes(StandardCharsets.UTF_8);
    }
  }
}
