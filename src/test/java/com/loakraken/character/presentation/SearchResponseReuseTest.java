package com.loakraken.character.presentation;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.CharacterTestFixture;
import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.common.api.ApiResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

/**
 * 검색 응답 다시 쓰기의 판단·한도·지표(PM 총괄 12-09 (B)). 바이트가 실제 응답과 같은지는 SearchResponseReuseIntegrationTest가 본다.
 */
class SearchResponseReuseTest {
  private final JsonMapper mapper = new JsonMapper();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final SearchResponseReuse reuse = new SearchResponseReuse(mapper, registry, null);

  @Test
  void 같은_결과_같은_판정이면_들고_있는_본문과_바이트를_다시_쓴다() {
    var result = result("모험가", 0);
    var first = new MockHttpServletRequest();
    assertThat(reuse.reuse("모험가", result, false, false, first)).isNull();
    var body = body(result);
    assertThat(reuse.keep("모험가", result, false, false, body, first)).isSameAs(body);
    // 놓친 요청은 바이트를 만들지 않는다(예전처럼 변환기가 쓴다).
    assertThat(first.getAttribute(SearchResponseReuse.PREPARED)).isNull();
    assertThat(reuse.bytes()).isZero();

    // 처음 맞은 요청이 바이트로 바꿔 쓰고 든다.
    var second = new MockHttpServletRequest();
    assertThat(reuse.reuse("모험가", result, false, false, second)).isSameAs(body);
    var stored = prepared(second);
    assertThat(stored.body()).isSameAs(body);
    assertThat(stored.json()).isEqualTo(mapper.writeValueAsBytes(body));
    assertThat(reuse.bytes()).isEqualTo(stored.json().length);

    // 그다음부터는 든 바이트를 그대로 쓴다.
    var third = new MockHttpServletRequest();
    assertThat(reuse.reuse("모험가", result, false, false, third)).isSameAs(body);
    assertThat(prepared(third).json()).isSameAs(stored.json());
    assertThat(counts()).isEqualTo(Map.of("hit/none", 2.0, "miss/absent", 1.0));
    assertThat(reuse.size()).isEqualTo(1);
    assertThat(reuse.bytes()).isEqualTo(stored.json().length);
  }

  @Test
  void 다른_객체나_다른_판정이면_새로_만들고_바꿔_든다() {
    var old = result("모험가", 0);
    keep("모험가", old, false);
    // 바이트가 같아도 다른 객체(새로 가져옴·다른 인스턴스가 씀·메모 꺼짐)면 다시 쓰지 않는다.
    var fresh = result("모험가", 0);
    var request = new MockHttpServletRequest();
    assertThat(reuse.reuse("모험가", fresh, false, false, request)).isNull();
    reuse.keep("모험가", fresh, false, false, body(fresh), request);
    // 같은 객체라도 막기 판정이 다르면 다시 쓰지 않는다.
    var blocked = new MockHttpServletRequest();
    assertThat(reuse.reuse("모험가", fresh, true, false, blocked)).isNull();
    reuse.keep("모험가", fresh, true, false, body(fresh), blocked);
    assertThat(reuse.reuse("모험가", fresh, true, false, new MockHttpServletRequest())).isNotNull();
    assertThat(counts())
        .isEqualTo(
            Map.of(
                "miss/absent", 1.0, "miss/new_object", 1.0, "miss/switch", 1.0, "hit/none", 1.0));
    assertThat(reuse.size()).isEqualTo(1);
  }

  @Test
  void 사용자_키_요청은_읽지도_쓰지도_않는다() {
    var result = result("모험가", 0);
    keep("모험가", result, false);
    var request = new MockHttpServletRequest();
    assertThat(reuse.reuse("모험가", result, false, true, request)).isNull();
    var body = body(result);
    assertThat(reuse.keep("모험가", result, false, true, body, request)).isSameAs(body);
    assertThat(request.getAttribute(SearchResponseReuse.PREPARED)).isNull();
    assertThat(counts()).isEqualTo(Map.of("miss/absent", 1.0, "miss/byok", 1.0));
    assertThat(reuse.size()).isEqualTo(1);
  }

  @Test
  void 꺼지면_들지도_세지도_않는다() {
    for (var value : List.of("false", " OFF ")) {
      var off = new SearchResponseReuse(mapper, new SimpleMeterRegistry(), value);
      assertThat(off.enabled()).isFalse();
      var result = result("모험가", 0);
      var request = new MockHttpServletRequest();
      assertThat(off.reuse("모험가", result, false, false, request)).isNull();
      var body = body(result);
      assertThat(off.keep("모험가", result, false, false, body, request)).isSameAs(body);
      assertThat(request.getAttribute(SearchResponseReuse.PREPARED)).isNull();
      assertThat(off.size()).isZero();
    }
    for (var value : java.util.Arrays.asList(null, "true", "on", "0", "no"))
      assertThat(SearchResponseReuse.on(value)).as(String.valueOf(value)).isTrue();
  }

  @Test
  void 한_벌이_너무_크면_처음_맞은_응답만_바이트로_쓰고_버린다() {
    var big = result("모험가", SearchResponseReuse.MAX_ENTRY_BYTES / 3 + 1);
    var body = body(big);
    var request = new MockHttpServletRequest();
    reuse.reuse("모험가", big, false, false, request);
    reuse.keep("모험가", big, false, false, body, request);
    assertThat(reuse.size()).isEqualTo(1);
    var hit = new MockHttpServletRequest();
    assertThat(reuse.reuse("모험가", big, false, false, hit)).isSameAs(body);
    assertThat(prepared(hit).json()).isEqualTo(mapper.writeValueAsBytes(body));
    assertThat(prepared(hit).json().length).isGreaterThan(SearchResponseReuse.MAX_ENTRY_BYTES);
    assertThat(reuse.size()).isZero();
    assertThat(reuse.bytes()).isZero();
    assertThat(reuse.reuse("모험가", big, false, false, new MockHttpServletRequest())).isNull();
    assertThat(counts())
        .isEqualTo(Map.of("miss/absent", 1.0, "hit/none", 1.0, "evict/too_large", 1.0));
  }

  @Test
  void 벌_수와_바이트_합_한도를_넘으면_가장_오래_안_쓴_것부터_버린다() {
    for (int i = 0; i <= SearchResponseReuse.MAX_ENTRIES; i++)
      keep("이름" + i, result("이름" + i, 0), false);
    assertThat(reuse.size()).isEqualTo(SearchResponseReuse.MAX_ENTRIES);
    assertThat(counts()).containsEntry("evict/entries", 1.0);
    // 가장 먼저 넣은 것이 빠졌다.
    assertThat(reuse.reuse("이름0", result("이름0", 0), false, false, new MockHttpServletRequest()))
        .isNull();

    var bytes = new SearchResponseReuse(mapper, registry, null);
    // 한 벌 약 300KB(한글 10만 자): 14벌째에 4MB를 넘는다.
    int n = 0;
    // 바이트 합이 늘지 않는 고장에서도 끝나게 벌 수를 묶는다(14벌이면 4MB에 닿는다).
    while (bytes.bytes() + 300_000 <= SearchResponseReuse.MAX_BYTES && n < 20) {
      keepAndHit(bytes, "큰" + n, result("큰" + n, 100_000));
      n++;
    }
    int before = bytes.size();
    keepAndHit(bytes, "큰" + n, result("큰" + n, 100_000));
    assertThat(bytes.size()).isEqualTo(before);
    assertThat(bytes.bytes()).isLessThanOrEqualTo(SearchResponseReuse.MAX_BYTES);
    assertThat(counts()).containsEntry("evict/bytes", 1.0);
  }

  @Test
  void 캐시_결과는_약하게만_들어_메모가_버린_결과를_붙잡지_않는다() throws Exception {
    // 메모가 이름을 버리면 그 결과로는 다시 맞을 수 없다. 여기서 강하게 들면 결과가 묶여 남는다(코드 리뷰 #1478 P3).
    var probe = keepAndForget("모험가");
    for (int i = 0; i < 50 && probe.get() != null; i++) {
      System.gc();
      Thread.sleep(10);
    }
    assertThat(probe.get()).as("들고 있는 벌이 결과를 붙잡으면 지워지지 않는다").isNull();
    assertThat(reuse.size()).isEqualTo(1);
    // 그 이름의 새 결과는 새 객체로 놓치고 바꿔 든다.
    var fresh = result("모험가", 0);
    var request = new MockHttpServletRequest();
    assertThat(reuse.reuse("모험가", fresh, false, false, request)).isNull();
    reuse.keep("모험가", fresh, false, false, body(fresh), request);
    assertThat(reuse.reuse("모험가", fresh, false, false, new MockHttpServletRequest())).isNotNull();
    assertThat(counts()).containsEntry("miss/new_object", 1.0);
  }

  /** 결과를 넣고 강한 참조를 모두 버린 뒤, 그 결과를 가리키는 약한 참조만 돌려준다. */
  private java.lang.ref.WeakReference<CharacterResult> keepAndForget(String name) {
    var result = result(name, 0);
    keep(name, result, false);
    return new java.lang.ref.WeakReference<>(result);
  }

  @Test
  void 지표_태그에는_이름이_없다() {
    keep("모험가", result("모험가", 0), false);
    for (var meter : registry.getMeters())
      if (meter.getId().getName().startsWith("loakraken.character.search_response_reuse"))
        for (var tag : meter.getId().getTags()) assertThat(tag.getKey()).isIn("outcome", "reason");
  }

  /** 놓쳐서 들고, 한 번 맞혀 바이트를 만든다(바이트 합은 맞은 뒤에만 는다). */
  private static void keepAndHit(SearchResponseReuse into, String name, CharacterResult result) {
    var request = new MockHttpServletRequest();
    into.reuse(name, result, false, false, request);
    into.keep(name, result, false, false, body(result), request);
    var hit = new MockHttpServletRequest();
    assertThat(into.reuse(name, result, false, false, hit)).isNotNull();
    assertThat(prepared(hit)).isNotNull();
  }

  private void keep(String name, CharacterResult result, boolean blocked) {
    var request = new MockHttpServletRequest();
    reuse.reuse(name, result, blocked, false, request);
    reuse.keep(name, result, blocked, false, body(result), request);
  }

  private static SearchResponseReuse.Prepared prepared(MockHttpServletRequest request) {
    return (SearchResponseReuse.Prepared) request.getAttribute(SearchResponseReuse.PREPARED);
  }

  private Map<String, Double> counts() {
    var out = new TreeMap<String, Double>();
    for (var counter : registry.find("loakraken.character.search_response_reuse").counters())
      out.put(
          counter.getId().getTag("outcome") + "/" + counter.getId().getTag("reason"),
          counter.count());
    return out;
  }

  private static ApiResponse<CharacterResponse> body(CharacterResult result) {
    return ApiResponse.of(
        CharacterSuccessCode.CHARACTER_SEARCH_SUCCESS, CharacterResponse.from(result));
  }

  /** padding만큼 칭호를 늘려 응답 크기를 맞춘다(한글 한 자 = UTF-8 3바이트). */
  private static CharacterResult result(String name, int padding) {
    var profile =
        new CharacterProfile(
            name,
            "루페온",
            "바드",
            70,
            new BigDecimal("1700"),
            null,
            300,
            null,
            padding == 0 ? null : "가".repeat(padding),
            null,
            List.of());
    var loadout = new CharacterLoadout(List.of(), null, null, null, null, null);
    return new CharacterResult(
        CharacterTestFixture.details(profile, loadout, null), Instant.EPOCH, Instant.EPOCH, null);
  }
}
