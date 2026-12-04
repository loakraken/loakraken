package com.loakraken.common.gamedata;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.validation.ConstraintViolationException;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 데이터 시기(2부 대비, PM 총괄 12-04). 2부 업데이트(공지 13608)로 아이템 레벨·전투력이 한꺼번에 바뀌므로, 저장하는 기록마다 어느 시기의 값인지 적고 읽을
 * 때 시기를 섞지 않는다. 1 = 개편 전, 2 = 2부부터. 배포·운영이 2부 점검 중(공식 API가 닫힌 동안) 다른 2부 스위치와 같은 재시작에서 2로 바꾼다.
 *
 * <p>값은 정확히 1..{@link #HIGHEST}의 숫자여야 한다. 빈 값·오타·범위 밖이면 시작하지 않는다(잘못된 시기로 기록이 섞이지 않게, 보안·배포·운영
 * 12-04). 새 시기가 생기면 {@link #HIGHEST}를 코드에서 올린다.
 */
@Component
public class GameEra {
  /** 알려진 가장 늦은 시기. */
  public static final int HIGHEST = 2;

  /** 테스트와 기본값: 개편 전. */
  public static final GameEra FIRST = new GameEra(1);

  private static final Logger log = LoggerFactory.getLogger(GameEra.class);
  private final int current;

  @Autowired
  public GameEra(@Value("${game.era:1}") String value, MeterRegistry registry) {
    this(parse(value));
    Gauge.builder("loakraken.game.era", this, GameEra::current)
        .description("지금 데이터 시기(1 개편 전, 2 2부부터)")
        .register(registry);
    log.info("event=game_era era={} 지금 데이터 시기입니다.", current);
  }

  private GameEra(int current) {
    this.current = current;
  }

  /** 테스트: 정해진 시기. */
  public static GameEra of(int era) {
    if (era < 1 || era > HIGHEST) throw new IllegalArgumentException("era out of range");
    return new GameEra(era);
  }

  /** 설정 값: 숫자만, 1..HIGHEST. 아니면 시작을 막는다. */
  static int parse(String value) {
    var era = digits(value == null ? null : value.strip());
    if (era < 1 || era > HIGHEST)
      throw new IllegalStateException("game.era must be an integer in 1.." + HIGHEST);
    return era;
  }

  public int current() {
    return current;
  }

  /**
   * 요청의 era 값. 없으면 지금 시기. 숫자만(부호·공백·소수 없음), 1..지금 시기가 아니면 고정된 400(INVALID_REQUEST)이다. 큰 숫자도 500이
   * 아니라 400이다.
   */
  public int requested(String value) {
    if (value == null) return current;
    var era = digits(value);
    if (era < 1 || era > current) throw new ConstraintViolationException("era", Set.of());
    return era;
  }

  /** 숫자만 두 자리까지. 아니면 -1. */
  private static int digits(String value) {
    if (value == null || value.isEmpty() || value.length() > 2) return -1;
    for (var i = 0; i < value.length(); i++)
      if (value.charAt(i) < '0' || value.charAt(i) > '9') return -1;
    return Integer.parseInt(value);
  }
}
