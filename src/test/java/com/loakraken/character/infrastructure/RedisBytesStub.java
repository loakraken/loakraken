package com.loakraken.character.infrastructure;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.function.Function;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisStringCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/** 캐릭터 캐시의 바이트 GET(같은 템플릿, 연결의 GET 한 번)을 시험에서 흉내 낸다. */
final class RedisBytesStub {
  private RedisBytesStub() {}

  /** 글 GET 스텁(values.get)이 돌려주는 글을 UTF-8 바이트로 바꿔 바이트 GET으로도 낸다. 연속 값·예외도 그대로 따른다. */
  static RedisStringCommands mirror(
      StringRedisTemplate redis, ValueOperations<String, String> values) {
    return serve(
        redis,
        key -> {
          var text = values.get(key);
          return text == null ? null : text.getBytes(StandardCharsets.UTF_8);
        });
  }

  /** 키(UTF-8로 읽은 키 바이트)마다 바이트를 낸다. 돌려준 명령 모의로 GET 횟수를 센다. */
  @SuppressWarnings("unchecked")
  static RedisStringCommands serve(StringRedisTemplate redis, Function<String, byte[]> get) {
    var connection = mock(RedisConnection.class);
    var strings = mock(RedisStringCommands.class);
    when(connection.stringCommands()).thenReturn(strings);
    when(strings.get(any(byte[].class)))
        .thenAnswer(
            call -> get.apply(new String((byte[]) call.getArgument(0), StandardCharsets.UTF_8)));
    when(redis.execute(any(RedisCallback.class)))
        .thenAnswer(call -> ((RedisCallback<?>) call.getArgument(0)).doInRedis(connection));
    return strings;
  }
}
