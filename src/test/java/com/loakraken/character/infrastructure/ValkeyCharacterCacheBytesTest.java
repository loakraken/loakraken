package com.loakraken.character.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.loakraken.CharacterTestFixture;
import com.loakraken.character.application.CharacterMetrics;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.common.lostark.LostArkProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 캐릭터 캐시를 바이트로 읽기(PM 총괄 12-07): 메모가 켜져 있으면 같은 키에 GET 한 번으로 바이트를 받고, 들고 있는 바이트와 같으면 글로 바꾸지 않고 들고 있는
 * 값을 쓴다. 답·지표·지우기는 글로 읽던 예전 길(메모 꺼짐 길과 같음)과 같아야 한다: 고정 자료 전부와 손상된 값으로 두 길을 맞춰 본다.
 */
class ValkeyCharacterCacheBytesTest {
  private static final String KEY = "character:v11:모험가:armory";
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

  /** 점수 고정 자료 전부(딜러·서포터, 표본 A·B). */
  private static final List<String> IDS =
      List.of(
          "g01", "g02", "g03", "g04", "g05", "g06", "g07", "l01", "l02", "l03", "l04", "l05", "l06",
          "l07", "m01", "m02", "m03", "m04", "m05");

  /** 장비 원문 고정 자료(공식 응답 모양): 가장 큰 아바타 원문들(캐시 글 약 10만 자)을 포함한다. */
  private static final List<String> RAWS =
      List.of(
          "fixtures/armory-guard-full.json",
          "combat-power/avatar-grade-high-20261129.json",
          "combat-power/avatar-grade-real-20261129.json",
          "combat-power/avatar-grade-mid-20261129.json",
          "combat-power/avatar-grade-no-armguard-20261129.json");

  @Test
  void 메모가_켜지면_같은_키에_바이트_GET_한_번으로_읽고_글로_받지_않는다() {
    var bytes = MAPPER.writeValueAsString(armory(Instant.EPOCH)).getBytes(StandardCharsets.UTF_8);
    var path = new Path(true, bytes);
    var first = path.cache.findArmory("모험가").orElseThrow();
    var second = path.cache.findArmory("모험가").orElseThrow();
    assertThat(first).isEqualTo(armory(Instant.EPOCH));
    assertThat(second).as("같은 바이트를 다시 읽으면 푼 값을 다시 쓴다").isSameAs(first);
    // 읽기마다 같은 키 바이트로 GET 한 번. 글 GET(값 글 바꾸기)은 하지 않는다.
    verify(path.redis, times(2)).execute(any(RedisCallback.class));
    verify(path.strings, times(2)).get(KEY.getBytes(StandardCharsets.UTF_8));
    verify(path.values, never()).get(anyString());
    assertThat(path.counts()).isEqualTo(Map.of("armory/hit", 2.0));
  }

  @Test
  void 저장한_글을_메모에_넣어_다음_읽기와_같은_객체를_돌려준다() {
    // 채운 요청과 다음 요청이 같은 객체를 보게 한다(#1478: 검색 응답 다시 쓰기가 두 번째 검색부터 맞음).
    var value = armory(Instant.EPOCH);
    var text = MAPPER.writeValueAsString(value);
    var path = new Path(true, text.getBytes(StandardCharsets.UTF_8));
    var stored = path.cache.saveArmoryAndRead("모험가", value);
    assertThat(stored).as("저장한 글을 푼 값").isNotSameAs(value).isEqualTo(value);
    verify(path.values).set(KEY, text, PROPERTIES.summaryTtl());
    assertThat(path.cache.findArmory("모험가").orElseThrow()).as("다음 읽기는 메모에서 같은 객체").isSameAs(stored);
    assertThat(path.counts()).containsEntry("armory/hit", 1.0);

    // 메모가 꺼지면 예전처럼 넣은 값을 그대로 쓴다.
    var off = new Path(false, text.getBytes(StandardCharsets.UTF_8));
    assertThat(off.cache.saveArmoryAndRead("모험가", value)).isSameAs(value);
  }

  @Test
  void 메모가_들지_않을_글은_저장할_때_풀지_않고_넣은_값을_쓴다() {
    // 바이트 한도(30만)를 넘는 글과 글 한도(15만 자)를 넘는 글. 메모가 들지 않으니 미리 풀어도 다음 읽기와 같은 객체가 되지 않는다.
    var overBytes = armory(Instant.EPOCH, "가".repeat(100_001));
    var overChars = armory(Instant.EPOCH, "a".repeat(CharacterSnapshotMemo.MAX_CHARS + 1));
    for (var value : List.of(overBytes, overChars)) {
      var text = MAPPER.writeValueAsString(value);
      var path = new Path(true, text.getBytes(StandardCharsets.UTF_8));
      assertThat(path.cache.saveArmoryAndRead("모험가", value)).as("풀지 않고 넣은 값").isSameAs(value);
      verify(path.values).set(KEY, text, PROPERTIES.summaryTtl());
      // 다음 읽기는 예전처럼 새로 풀어 같은 값을 돌려준다.
      assertThat(path.cache.findArmory("모험가").orElseThrow()).isEqualTo(value).isNotSameAs(value);
    }
  }

  @Test
  void 원정대_목록과_메모_꺼짐은_예전처럼_글로_읽는다() {
    var bytes = MAPPER.writeValueAsString(armory(Instant.EPOCH)).getBytes(StandardCharsets.UTF_8);
    var off = new Path(false, bytes);
    assertThat(off.cache.findArmory("모험가")).isPresent();
    var on = new Path(true, bytes);
    on.cache.findSiblings("모험가");
    for (var path : List.of(off, on)) {
      verify(path.values, times(1)).get(anyString());
      verify(path.redis, never()).execute(any(RedisCallback.class));
    }
  }

  @Test
  void 바이트가_한도를_넘으면_들지_않는다() {
    // 한글 이름 10만 자: 글은 15만 자 한도 안이지만 UTF-8 바이트는 30만을 넘는다.
    var big = armory(Instant.EPOCH, "가".repeat(100_001));
    var text = MAPPER.writeValueAsString(big);
    var bytes = text.getBytes(StandardCharsets.UTF_8);
    assertThat(text.length()).isLessThanOrEqualTo(CharacterSnapshotMemo.MAX_CHARS);
    // 바이트 한도 30만(CharacterSnapshotMemoTest가 상수 값을 고정한다). develop에서도 컴파일되게 숫자로 쓴다(red 단언).
    assertThat(bytes.length).isGreaterThan(300_000);
    var path = new Path(true, bytes);
    var first = path.cache.findArmory("모험가").orElseThrow();
    var second = path.cache.findArmory("모험가").orElseThrow();
    assertThat(second).isEqualTo(big).isEqualTo(first);
    assertThat(second).as("바이트 한도를 넘은 값은 들지 않아 다시 푼다").isNotSameAs(first);
  }

  /**
   * 손상된 값: 잘못된 UTF-8(문자열 안·밖, 너무 긴 꼴, 서로게이트, 잘린 글자), 잘린 JSON, 빈 값, BOM. 예전 길은 잘못된 바이트를 대체 문자로 바꾼 글을
   * 풀었다. 바이트 길도 같은 답(값 또는 빈 결과), 같은 지표(hit·invalid·miss), 같은 지우기를 낸다.
   */
  @Test
  void 손상된_값은_글로_읽던_길과_같은_답_지표_지우기로_끝난다() {
    var json = MAPPER.writeValueAsString(armory(Instant.EPOCH, "모험가@@"));
    var utf8 = json.getBytes(StandardCharsets.UTF_8);
    var cases = new LinkedHashMap<String, byte[]>();
    cases.put("valid", utf8);
    cases.put("bad byte in string", splice(utf8, "@@", 0xFF, 0xFE));
    cases.put("overlong", splice(utf8, "@@", 0xC0, 0xAF));
    cases.put("surrogate", splice(utf8, "@@", 0xED, 0xA0, 0x80));
    cases.put("cut letter in string", splice(utf8, "@@", 0xEA, 0xB0));
    cases.put("bad byte outside string", concat(new byte[] {(byte) 0xFF}, utf8));
    cases.put("bom", concat(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, utf8));
    cases.put("truncated json", Arrays.copyOf(utf8, utf8.length / 2));
    int korean = json.indexOf("모험가@@");
    int cut = json.substring(0, korean).getBytes(StandardCharsets.UTF_8).length + 1;
    cases.put("truncated in letter", Arrays.copyOf(utf8, cut));
    cases.put("empty", new byte[0]);
    var hits = new TreeMap<String, Boolean>();
    for (var entry : cases.entrySet()) {
      var name = entry.getKey();
      var string = new Path(false, entry.getValue());
      var bytes = new Path(true, entry.getValue());
      for (int read = 0; read < 2; read++) {
        Optional<CharacterResult> expected = string.cache.findArmory("모험가");
        Optional<CharacterResult> actual = bytes.cache.findArmory("모험가");
        assertThat(actual).as(name + " 답").isEqualTo(expected);
        assertThat(actual.map(MAPPER::writeValueAsString))
            .as(name + " 답의 글")
            .isEqualTo(expected.map(MAPPER::writeValueAsString));
        hits.put(name, expected.isPresent());
      }
      assertThat(bytes.counts()).as(name + " 지표").isEqualTo(string.counts());
      assertThat(bytes.deletes()).as(name + " 지우기").isEqualTo(string.deletes());
    }
    // 시험이 두 끝을 다 본다: 대체 문자로 풀리는 값과 지우는 값.
    assertThat(hits)
        .containsEntry("valid", true)
        .containsEntry("bad byte in string", true)
        .containsEntry("surrogate", true)
        .containsEntry("truncated json", false)
        .containsEntry("empty", false)
        .containsEntry("bad byte outside string", false);
  }

  /**
   * 고정 자료 전부(점수 고정 자료 19벌과 장비 원문 5벌, 장비 결과와 원정대 포함 결과): 바이트 길의 값이 글 길의 값과 글자까지 같고, 두 번째 읽기는 들고 있는
   * 값을 쓴다.
   */
  @Test
  void 고정_자료_전부에서_바이트_길과_글_길이_같다() throws Exception {
    var sizes = new ArrayList<String>();
    int checked = 0;
    var docs = new LinkedHashMap<String, JsonNode>();
    for (var id : IDS)
      docs.put(
          id,
          MAPPER.readTree(
              new ClassPathResource("kraken-score/" + id + ".json")
                  .getContentAsString(StandardCharsets.UTF_8)));
    for (var file : RAWS)
      docs.put(
          file.substring(file.lastIndexOf('/') + 1, file.length() - ".json".length()),
          MAPPER
              .createObjectNode()
              .set(
                  "raw",
                  MAPPER.readTree(
                      new ClassPathResource(file).getContentAsString(StandardCharsets.UTF_8))));
    for (var doc : docs.entrySet()) {
      var raw = doc.getValue().path("raw");
      JsonNode input;
      CharacterLoadout loadout;
      if (raw.isMissingNode()) {
        input = doc.getValue().path("input");
        loadout = new CharacterLoadout(List.of(), null, null, null, null, null);
      } else {
        input = KrakenScoreInputMapper.from(raw);
        loadout = ArmoryRawFixtures.loadout(raw);
      }
      for (boolean summary : new boolean[] {false, true}) {
        var result =
            new CharacterResult(
                CharacterTestFixture.details(profile("모험가"), loadout, summary ? List.of() : null),
                Instant.EPOCH,
                Instant.EPOCH,
                input);
        var text = MAPPER.writeValueAsString(result);
        var bytes = text.getBytes(StandardCharsets.UTF_8);
        sizes.add(
            doc.getKey()
                + (summary ? "/s" : "/a")
                + " "
                + text.length()
                + "c "
                + bytes.length
                + "b");
        var string = new Path(false, bytes);
        var memo = new Path(true, bytes);
        CharacterResult held = null;
        for (int read = 0; read < 2; read++) {
          var expected = summary ? string.cache.find("모험가") : string.cache.findArmory("모험가");
          var actual = summary ? memo.cache.find("모험가") : memo.cache.findArmory("모험가");
          // 실제 장비는 모두 바이트 한도 안이라 두 번째 읽기는 들고 있는 값을 그대로 쓴다.
          if (read == 0) held = actual.orElseThrow();
          else assertThat(actual.orElseThrow()).as(doc.getKey() + " 다시 씀").isSameAs(held);
          assertThat(expected).as(doc.getKey()).isPresent();
          assertThat(actual).as(doc.getKey()).isEqualTo(expected);
          assertThat(MAPPER.writeValueAsString(actual.orElseThrow()))
              .as(doc.getKey() + " 다시 쓴 글")
              .isEqualTo(MAPPER.writeValueAsString(expected.orElseThrow()))
              .isEqualTo(text);
        }
        assertThat(memo.counts()).as(doc.getKey()).isEqualTo(string.counts());
        checked++;
      }
    }
    System.out.println("character cache sizes: " + sizes);
    assertThat(checked).isEqualTo(2 * (IDS.size() + RAWS.size()));
  }

  /** 한 길(메모 켬 = 바이트, 꺼짐 = 글)의 모의 Valkey와 캐시. 같은 값을 계속 낸다. */
  private static final class Path {
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    final StringRedisTemplate redis = mock(StringRedisTemplate.class);

    @SuppressWarnings("unchecked")
    final ValueOperations<String, String> values = mock(ValueOperations.class);

    final org.springframework.data.redis.connection.RedisStringCommands strings;
    final ValkeyCharacterCache cache;

    Path(boolean memo, byte[] stored) {
      when(redis.opsForValue()).thenReturn(values);
      // 예전 글 읽기(StringRedisSerializer)는 UTF-8로 바꾸고 잘못된 바이트는 대체 문자로 둔다.
      when(values.get(anyString())).thenReturn(new String(stored, StandardCharsets.UTF_8));
      strings = RedisBytesStub.serve(redis, key -> stored);
      cache =
          new ValkeyCharacterCache(
              redis,
              MAPPER,
              PROPERTIES,
              new CharacterMetrics(registry),
              new CharacterSnapshotMemo(memo, PROPERTIES.summaryTtl(), Clock.systemUTC()));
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

    long deletes() {
      return mockingDetails(redis).getInvocations().stream()
          .filter(call -> call.getMethod().getName().equals("delete"))
          .count();
    }
  }

  private static byte[] splice(byte[] utf8, String marker, int... replacement) {
    var mark = marker.getBytes(StandardCharsets.UTF_8);
    int at = -1;
    for (int i = 0; i + mark.length <= utf8.length && at < 0; i++)
      if (Arrays.equals(utf8, i, i + mark.length, mark, 0, mark.length)) at = i;
    assertThat(at).as(marker).isNotNegative();
    var out = new ByteArrayOutputStream();
    out.write(utf8, 0, at);
    for (int b : replacement) out.write(b);
    out.write(utf8, at + mark.length, utf8.length - at - mark.length);
    return out.toByteArray();
  }

  private static byte[] concat(byte[] a, byte[] b) {
    var out = Arrays.copyOf(a, a.length + b.length);
    System.arraycopy(b, 0, out, a.length, b.length);
    return out;
  }

  private static CharacterProfile profile(String name) {
    return new CharacterProfile(
        name, "루페온", "바드", 70, new BigDecimal("1700"), null, 300, null, null, null, List.of());
  }

  private static CharacterResult armory(Instant fetchedAt) {
    return armory(fetchedAt, "모험가");
  }

  private static CharacterResult armory(Instant fetchedAt, String name) {
    return new CharacterResult(
        CharacterTestFixture.details(
            profile(name), new CharacterLoadout(List.of(), null, null, null, null, null), null),
        fetchedAt);
  }
}
