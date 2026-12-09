package com.loakraken.character.presentation;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.AbstractJacksonHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.SerializableString;
import tools.jackson.databind.JacksonSerializable;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.jsontype.TypeSerializer;

/**
 * 검색 응답 다시 쓰기({@link SearchResponseReuse})의 쓰기 쪽: 이 요청에 걸린 바이트가 있고 본문이 그 바이트를 만든 객체와 같으면, 같은 JSON
 * 변환기가 본문 대신 그 바이트를 그대로 쓴다. 변환기·Content-Type·압축·길이 처리(나눠 보내기)는 예전과 같고 JSON 직렬화만 건너뛴다. 검색 말고 다른
 * 응답·오류 응답은 건드리지 않는다.
 */
@ControllerAdvice(assignableTypes = CharacterController.class)
class SearchResponseRawAdvice implements ResponseBodyAdvice<Object> {
  @Override
  public boolean supports(
      MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
    return returnType.getMethod() != null
        && returnType.getMethod().getName().equals("search")
        && AbstractJacksonHttpMessageConverter.class.isAssignableFrom(converterType);
  }

  @Override
  public Object beforeBodyWrite(
      Object body,
      MethodParameter returnType,
      MediaType selectedContentType,
      Class<? extends HttpMessageConverter<?>> selectedConverterType,
      ServerHttpRequest request,
      ServerHttpResponse response) {
    if (body == null || !(request instanceof ServletServerHttpRequest servlet)) return body;
    if (servlet.getServletRequest().getAttribute(SearchResponseReuse.PREPARED)
            instanceof SearchResponseReuse.Prepared prepared
        && prepared.body() == body) return new RawJson(prepared.json());
    return body;
  }

  /** 미리 만든 UTF-8 JSON을 값 하나로 그대로 쓴다(변환기의 직렬화는 형이 아니라 실제 객체를 보고 이 쓰기를 부른다). */
  static final class RawJson extends JacksonSerializable.Base {
    private final Utf8 json;

    RawJson(byte[] json) {
      this.json = new Utf8(json);
    }

    @Override
    public void serialize(JsonGenerator generator, SerializationContext context)
        throws JacksonException {
      generator.writeRawValue(json);
    }

    @Override
    public void serializeWithType(
        JsonGenerator generator, SerializationContext context, TypeSerializer typeSerializer)
        throws JacksonException {
      serialize(generator, context);
    }
  }

  /** 바이트만 드는 날 값(따옴표 없는 쓰기만 쓴다). 글이 필요한 곳은 그때 바꾼다. */
  static final class Utf8 implements SerializableString {
    private final byte[] bytes;

    Utf8(byte[] bytes) {
      this.bytes = bytes;
    }

    @Override
    public String getValue() {
      return new String(bytes, StandardCharsets.UTF_8);
    }

    @Override
    public int charLength() {
      return getValue().length();
    }

    @Override
    public byte[] asUnquotedUTF8() {
      return bytes;
    }

    @Override
    public int appendUnquotedUTF8(byte[] buffer, int offset) {
      if (bytes.length > buffer.length - offset) return -1;
      System.arraycopy(bytes, 0, buffer, offset, bytes.length);
      return bytes.length;
    }

    @Override
    public int appendUnquoted(char[] buffer, int offset) {
      var chars = getValue().toCharArray();
      if (chars.length > buffer.length - offset) return -1;
      System.arraycopy(chars, 0, buffer, offset, chars.length);
      return chars.length;
    }

    @Override
    public int writeUnquotedUTF8(OutputStream out) throws IOException {
      out.write(bytes);
      return bytes.length;
    }

    @Override
    public int putUnquotedUTF8(ByteBuffer buffer) {
      if (bytes.length > buffer.remaining()) return -1;
      buffer.put(bytes);
      return bytes.length;
    }

    @Override
    public char[] asQuotedChars() {
      throw new UnsupportedOperationException("raw JSON value is never quoted");
    }

    @Override
    public byte[] asQuotedUTF8() {
      throw new UnsupportedOperationException("raw JSON value is never quoted");
    }

    @Override
    public int appendQuotedUTF8(byte[] buffer, int offset) {
      throw new UnsupportedOperationException("raw JSON value is never quoted");
    }

    @Override
    public int appendQuoted(char[] buffer, int offset) {
      throw new UnsupportedOperationException("raw JSON value is never quoted");
    }

    @Override
    public int writeQuotedUTF8(OutputStream out) {
      throw new UnsupportedOperationException("raw JSON value is never quoted");
    }

    @Override
    public int putQuotedUTF8(ByteBuffer buffer) {
      throw new UnsupportedOperationException("raw JSON value is never quoted");
    }
  }
}
