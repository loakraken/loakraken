package com.loakraken.character.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.net.ServerSocket;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

/**
 * 요약 또는 전투정보 읽기(요청 하나의 저장소 왕복 줄이기 (3a)): 실제 Valkey에서 스크립트 한 번(EVALSHA)으로 읽어도 find 다음 findArmory와 같은
 * 답, 같은 지표, 같은 남은 키, 같은 예외를 낸다. 요약 키는 없음·맞음·손상·다른 모양·다른 종류 값·만료, 전투정보 키는 없음·맞음·손상·다른 모양·다른 종류 값을 모두
 * 맞춰 본다(푼 값 기억 켬·꺼짐). 클라이언트가 보낸 명령은 EVALSHA 하나(요약이 맞지 않을 때만 지우기와 전투정보 GET이 더 붙음, 지금과 같음)이고 요약이 맞으면
 * 저장소 안에서도 전투정보를 GET하지 않는다. 보낸 명령은 Lettuce의 명령 기록으로 센다(저장소의 INFO commandstats는 스크립트 안의 GET도 세므로 왕복
 * 수를 가르지 못한다).
 */
class ValkeyCharacterCacheSummaryOrArmoryIntegrationTest {
  private static final String NAME = "모험가";
  private static final String SUMMARY = "character:v11:" + NAME + ":summary";
  private static final String ARMORY = "character:v11:" + NAME + ":armory";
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

  private static final List<String> SUMMARY_STATES =
      List.of("absent", "valid", "corrupt", "other shape", "wrong type", "expired");
  private static final List<String> ARMORY_STATES =
      List.of("absent", "valid", "corrupt", "other shape", "wrong type");

  private static final GenericContainer<?> VALKEY =
      new GenericContainer<>(DockerImageName.parse("valkey/valkey:9.1.4")).withExposedPorts(6379);

  private static LettuceConnectionFactory factory;
  private static StringRedisTemplate redis;

  /** 클라이언트가 보낸 명령 이름 → 수(Lettuce가 답을 받을 때마다 기록). */
  private static final Map<String, Long> SENT = new java.util.concurrent.ConcurrentHashMap<>();

  private static final class Sent implements io.lettuce.core.metrics.CommandLatencyRecorder {
    @Override
    public void recordCommandLatency(
        java.net.SocketAddress local,
        java.net.SocketAddress remote,
        io.lettuce.core.protocol.ProtocolKeyword commandType,
        long firstResponseLatency,
        long completionLatency) {
      SENT.merge(
          new String(commandType.getBytes(), java.nio.charset.StandardCharsets.US_ASCII)
              .toLowerCase(java.util.Locale.ROOT),
          1L,
          Long::sum);
    }

    @Override
    public boolean isEnabled() {
      return true;
    }
  }

  private static final io.lettuce.core.resource.ClientResources RESOURCES =
      io.lettuce.core.resource.DefaultClientResources.builder()
          .commandLatencyRecorder(new Sent())
          .build();

  @BeforeAll
  static void 저장소() {
    VALKEY.start();
    factory = connect(VALKEY.getHost(), VALKEY.getMappedPort(6379));
    redis = new StringRedisTemplate(factory);
  }

  @AfterAll
  static void 정리() {
    if (factory != null) factory.destroy();
    RESOURCES.shutdown();
    VALKEY.stop();
  }

  private static LettuceConnectionFactory connect(String host, int port) {
    var created =
        new LettuceConnectionFactory(
            new RedisStandaloneConfiguration(host, port),
            LettuceClientConfiguration.builder()
                .clientResources(RESOURCES)
                .commandTimeout(Duration.ofSeconds(2))
                .build());
    created.afterPropertiesSet();
    created.start();
    return created;
  }

  /** 읽기 한 번의 결과: 답(또는 예외 글), 캐시 지표, 남은 키, 보낸 명령 수, 저장소 안에서 돈 GET 수(스크립트 안 포함). */
  private record Outcome(
      Object answer,
      Map<String, Double> counts,
      Map<String, String> keys,
      Map<String, Long> calls,
      long serverGets) {}

  @Test
  void 두_키의_모든_조합에서_따로_읽기와_같은_답_지표_남은_키를_내고_명령은_EVALSHA_하나다() throws Exception {
    int checked = 0;
    for (boolean memo : new boolean[] {false, true})
      for (var summaryState : SUMMARY_STATES)
        for (var armoryState : ARMORY_STATES) {
          String label = "memo=" + memo + " summary=" + summaryState + " armory=" + armoryState;
          var apart =
              run(
                  memo,
                  summaryState,
                  armoryState,
                  cache -> cache.find(NAME).or(() -> cache.findArmory(NAME)));
          var together =
              run(memo, summaryState, armoryState, cache -> cache.findSummaryOrArmory(NAME));

          assertThat(together.answer()).as(label).isEqualTo(apart.answer());
          assertThat(together.counts()).as(label + " 지표").isEqualTo(apart.counts());
          assertThat(together.keys()).as(label + " 남은 키").isEqualTo(apart.keys());
          // 명령: EVALSHA 하나. 요약 값이 있지만 맞지 않으면 지금처럼 지우고 전투정보를 GET한다. MGET·EVAL은 없다.
          boolean summaryBad = summaryState.equals("corrupt") || summaryState.equals("other shape");
          assertThat(together.calls().getOrDefault("evalsha", 0L))
              .as(label + " evalsha")
              .isEqualTo(1L);
          assertThat(together.calls().getOrDefault("eval", 0L)).as(label + " eval").isZero();
          assertThat(together.calls().getOrDefault("mget", 0L)).as(label + " mget").isZero();
          assertThat(together.calls().getOrDefault("get", 0L))
              .as(label + " get")
              .isEqualTo(summaryBad ? 1L : 0L);
          checked++;
        }
    assertThat(checked).isEqualTo(2 * SUMMARY_STATES.size() * ARMORY_STATES.size());
  }

  @Test
  void 요약이_맞으면_전투정보_값을_읽지도_세지도_지우지도_않는다() throws Exception {
    for (boolean memo : new boolean[] {false, true}) {
      var outcome = run(memo, "valid", "corrupt", cache -> cache.findSummaryOrArmory(NAME));
      assertThat(outcome.answer()).as("memo=" + memo).isInstanceOf(Optional.class);
      assertThat((Optional<?>) outcome.answer()).isPresent();
      assertThat(outcome.counts()).as("memo=" + memo).isEqualTo(Map.of("summary/hit", 1.0));
      assertThat(outcome.keys()).as("손상된 전투정보도 그대로 둔다").containsKey(ARMORY);
      assertThat(outcome.calls()).as("memo=" + memo).isEqualTo(Map.of("evalsha", 1L));
      assertThat(outcome.serverGets()).as("저장소 안에서도 요약 GET 하나뿐").isEqualTo(1L);
    }
  }

  @Test
  void 저장소에_스크립트가_없으면_한_번_싣고_다음부터는_EVALSHA만_보낸다() throws Exception {
    flush();
    seed("valid", "absent");
    redis.execute(
        (RedisCallback<Object>)
            connection -> {
              connection.scriptingCommands().scriptFlush();
              return null;
            });
    var cache = cache(false, new SimpleMeterRegistry());
    SENT.clear();
    assertThat(cache.findSummaryOrArmory(NAME)).isPresent();
    assertThat(cache.findSummaryOrArmory(NAME)).isPresent();
    var calls = sent();
    assertThat(calls.get("evalsha")).as("두 번 모두 EVALSHA").isEqualTo(2L);
    assertThat(calls.get("eval")).as("첫 번만 NOSCRIPT 뒤 EVAL로 싣는다").isEqualTo(1L);
  }

  @Test
  void 저장소에_닿지_못하면_요약_GET이_실패한_것과_같다() throws Exception {
    int port;
    try (var socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    var down = connect("127.0.0.1", port);
    try {
      var downRedis = new StringRedisTemplate(down);
      for (boolean memo : new boolean[] {false, true}) {
        var apart = new SimpleMeterRegistry();
        var together = new SimpleMeterRegistry();
        var expected = answer(() -> cache(downRedis, memo, apart).find(NAME));
        var actual = answer(() -> cache(downRedis, memo, together).findSummaryOrArmory(NAME));
        assertThat(actual).as("memo=" + memo).isEqualTo(expected).isInstanceOf(String.class);
        assertThat(counts(together))
            .as("memo=" + memo)
            .isEqualTo(counts(apart))
            .isEqualTo(Map.of("summary/read_error", 1.0));
      }
    } finally {
      down.destroy();
    }
  }

  /** 빈 저장소에 두 키를 두고 read를 한 번 부른 결과. */
  private static Outcome run(
      boolean memo,
      String summaryState,
      String armoryState,
      Function<ValkeyCharacterCache, Optional<CharacterResult>> read)
      throws Exception {
    flush();
    seed(summaryState, armoryState);
    // 스크립트를 미리 싣는다(첫 EVALSHA의 NOSCRIPT 뒤 EVAL은 따로 본다). 없는 이름이라 키도 지표도 남지 않는다.
    cache(memo, new SimpleMeterRegistry()).findSummaryOrArmory("미리싣기");
    var registry = new SimpleMeterRegistry();
    var cache = cache(memo, registry);
    resetStats();
    SENT.clear();
    Object answer = answer(() -> read.apply(cache));
    var calls = sent();
    long serverGets = serverCalls().getOrDefault("get", 0L);
    return new Outcome(answer, counts(registry), keys(), calls, serverGets);
  }

  private static Object answer(java.util.function.Supplier<Optional<CharacterResult>> read) {
    try {
      return read.get();
    } catch (CharacterException exception) {
      return exception.getMessage();
    }
  }

  private static ValkeyCharacterCache cache(boolean memo, SimpleMeterRegistry registry) {
    return cache(redis, memo, registry);
  }

  private static ValkeyCharacterCache cache(
      StringRedisTemplate template, boolean memo, SimpleMeterRegistry registry) {
    return new ValkeyCharacterCache(
        template,
        MAPPER,
        PROPERTIES,
        new CharacterMetrics(registry),
        new CharacterSnapshotMemo(memo, PROPERTIES.summaryTtl(), Clock.systemUTC()));
  }

  private static void seed(String summaryState, String armoryState) throws Exception {
    put(SUMMARY, summaryState, true);
    put(ARMORY, armoryState, false);
    if (summaryState.equals("expired")) Thread.sleep(20);
  }

  private static void put(String key, String state, boolean summaryKey) {
    switch (state) {
      case "absent" -> {}
      case "valid" -> redis.opsForValue().set(key, MAPPER.writeValueAsString(result(summaryKey)));
      case "corrupt" -> redis.opsForValue().set(key, "{\"details\":");
      case "other shape" ->
          redis.opsForValue().set(key, MAPPER.writeValueAsString(result(!summaryKey)));
      case "wrong type" -> redis.opsForHash().put(key, "v", "1");
      case "expired" ->
          redis
              .opsForValue()
              .set(key, MAPPER.writeValueAsString(result(summaryKey)), Duration.ofMillis(5));
      default -> throw new IllegalArgumentException(state);
    }
  }

  /** 요약 값은 원정대 목록이 있고, 전투정보 값은 없다(ValkeyCharacterCache의 맞는 모양). */
  private static CharacterResult result(boolean summary) {
    var profile =
        new CharacterProfile(
            NAME, "루페온", "바드", 70, new BigDecimal("1700"), null, 300, null, null, null, List.of());
    return new CharacterResult(
        CharacterTestFixture.details(
            profile,
            new CharacterLoadout(List.of(), null, null, null, null, null, List.of()),
            summary ? List.of() : null),
        Instant.EPOCH,
        Instant.EPOCH,
        null);
  }

  private static void flush() {
    redis.execute(
        (RedisCallback<Object>)
            connection -> {
              connection.serverCommands().flushDb();
              return null;
            });
  }

  private static void resetStats() {
    redis.execute(
        (RedisCallback<Object>)
            connection -> {
              connection.serverCommands().resetConfigStats();
              return null;
            });
  }

  /** 지금까지 보낸 명령(PING 하나를 보내 앞 명령의 기록이 끝난 뒤 읽는다, 같은 연결이라 차례대로 기록됨). 시험의 PING은 뺀다. */
  private static Map<String, Long> sent() {
    redis.execute((RedisCallback<String>) connection -> connection.ping());
    var out = new TreeMap<>(SENT);
    out.computeIfPresent("ping", (key, value) -> value == 1 ? null : value - 1);
    return out;
  }

  /** 저장소 안에서 돈 명령 이름 → 수(INFO commandstats, 스크립트 안의 명령 포함, 시험이 보내는 info·config는 뺀다). */
  private static Map<String, Long> serverCalls() {
    Properties info =
        redis.execute(
            (RedisCallback<Properties>)
                connection -> connection.serverCommands().info("commandstats"));
    var out = new TreeMap<String, Long>();
    for (var name : info.stringPropertyNames()) {
      if (!name.startsWith("cmdstat_")) continue;
      String command = name.substring("cmdstat_".length());
      if (command.equals("info") || command.startsWith("config")) continue;
      for (var part : info.getProperty(name).split(","))
        if (part.startsWith("calls=")) out.put(command, Long.parseLong(part.substring(6)));
    }
    return out;
  }

  /** 남은 키 → 종류. */
  private static Map<String, String> keys() {
    var out = new TreeMap<String, String>();
    for (var key : new TreeSet<>(redis.keys("*"))) out.put(key, redis.type(key).code());
    return out;
  }

  private static Map<String, Double> counts(SimpleMeterRegistry registry) {
    var out = new TreeMap<String, Double>();
    for (Counter counter : registry.find("loakraken.cache.operations").counters())
      if (counter.count() > 0)
        out.put(
            counter.getId().getTag("kind") + "/" + counter.getId().getTag("outcome"),
            counter.count());
    return out;
  }
}
