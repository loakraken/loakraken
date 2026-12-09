package com.loakraken.character.presentation;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/** 검색 응답 다시 쓰기의 쓰기 쪽: 이 요청에 걸린 바이트가 같은 본문의 것일 때만 그 바이트를 그대로 쓴다. */
class SearchResponseRawAdviceTest {
  private final SearchResponseRawAdvice advice = new SearchResponseRawAdvice();
  private final JsonMapper mapper = new JsonMapper();

  @Test
  void 검색_메서드와_JSON_변환기에만_붙는다() throws Exception {
    assertThat(advice.supports(search(), JacksonJsonHttpMessageConverter.class)).isTrue();
    assertThat(advice.supports(search(), StringHttpMessageConverter.class)).isFalse();
    var other =
        new MethodParameter(
            CharacterController.class.getMethod("siblings", CharacterSiblingsRequest.class), -1);
    assertThat(advice.supports(other, JacksonJsonHttpMessageConverter.class)).isFalse();
  }

  @Test
  void 걸린_바이트가_같은_본문의_것이면_그_바이트를_그대로_쓴다() throws Exception {
    // 짧은 값(생성기 버퍼에 들어감)과 긴 값(버퍼보다 큼, 한글 포함) 모두.
    for (var json : new String[] {"{\"a\":1}", "{\"t\":\"" + "가나다".repeat(10_000) + "\"}"}) {
      var bytes = json.getBytes(StandardCharsets.UTF_8);
      var body = new Object();
      var request = new MockHttpServletRequest();
      request.setAttribute(
          SearchResponseReuse.PREPARED, new SearchResponseReuse.Prepared(body, bytes));
      var written = write(body, request);
      assertThat(written).isInstanceOf(SearchResponseRawAdvice.RawJson.class);
      assertThat(mapper.writeValueAsBytes(written)).isEqualTo(bytes);
    }
  }

  @Test
  void 걸린_바이트가_없거나_다른_본문이면_본문을_그대로_둔다() throws Exception {
    var body = new Object();
    assertThat(write(body, new MockHttpServletRequest())).isSameAs(body);
    var request = new MockHttpServletRequest();
    request.setAttribute(
        SearchResponseReuse.PREPARED,
        new SearchResponseReuse.Prepared(new Object(), new byte[] {'1'}));
    assertThat(write(body, request)).isSameAs(body);
  }

  private Object write(Object body, MockHttpServletRequest request) throws Exception {
    return advice.beforeBodyWrite(
        body,
        search(),
        MediaType.APPLICATION_JSON,
        JacksonJsonHttpMessageConverter.class,
        new ServletServerHttpRequest(request),
        new ServletServerHttpResponse(new MockHttpServletResponse()));
  }

  private static MethodParameter search() throws Exception {
    return new MethodParameter(
        CharacterController.class.getMethod(
            "search", CharacterSearchRequest.class, HttpServletRequest.class),
        -1);
  }
}
