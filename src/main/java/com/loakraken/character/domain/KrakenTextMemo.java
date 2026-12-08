package com.loakraken.character.domain;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 크라켄 점수 엔진이 같은 글을 정규식으로 거듭 읽던 것을 한 번만 읽게 하는 메모(S2, PM 총괄 12-07). 스펙업 목록은 후보마다 점수를 다시 재는데, 팔찌 옵션 몇
 * 줄과 각인 이름을 점수 한 번에 여러 곳에서 매번 다시 풀었다(큰 장비 목록 만들기의 약 9%와 2%).
 *
 * <p>키는 원래 글 그대로다(공백을 뺀 글로 키를 만들지 않는다). 값은 그 글만으로 정해지는 바뀌지 않는 값이라 오래되는 일이 없다. 그래서 요청이나 캐릭터와 상관없이 함께
 * 써도 된다. 숫자 합은 모두 정수(쉼표를 뺀 자릿수)다. 줄마다 먼저 더한 뒤 줄끼리 더해도 바꾸기 전(모든 숫자를 차례로 더함)과 double 값이 같은 것은, 모든
 * 부분합이 2^53보다 작은 정수라 어느 덧셈도 반올림하지 않기 때문이다(팔찌 스탯은 수천 단위). 2^53을 넘는 숫자가 들어오면 이 같음은 보장되지 않는다.
 *
 * <p>{@link KrakenScoreEngine.Tables}가 하나씩 가진다(표 빈이 하나라 운영에서는 하나). 글 수가 {@link #LIMIT}를 넘으면 통째로
 * 비운다. 비워도 다음 읽기가 다시 풀 뿐 값은 같다.
 */
public final class KrakenTextMemo {
  private static final Logger log = LoggerFactory.getLogger(KrakenTextMemo.class);

  /** 이 수를 넘으면 통째로 비운다(줄과 이름 따로). */
  static final int LIMIT = 4096;

  private static final Pattern WHITESPACE = Pattern.compile("\\s");
  private static final Pattern MAIN_STAT = Pattern.compile("(?:힘|민첩|지능)\\s*\\+[\\d,]+");
  private static final Pattern SUB_STAT = Pattern.compile("(?:치명|특화|신속)\\s*\\+[\\d,]+");

  /** 피해에 영향이 없는 스탯 줄(체력·제압·인내·숙련). 원본도 배율 1로 지나가며, 실제 원문 33명에서 알아보지 못한 줄은 체력 +N뿐이었다(10-25). */
  private static final Pattern ZERO_EFFECT_STAT = Pattern.compile("(?:체력|제압|인내|숙련)\\s*\\+[\\d,]+");

  /**
   * 피해에 영향이 없는 팔찌 줄: 아직 효과를 부여하지 않은 빈 칸("효과 부여 가능")과 회복만 하는 T3 옵션([긴급수혈]). 원본도 배율 1로 지나간다. 저장된 요약
   * 746명 가운데 빈 칸 7명, 긴급수혈 1명(계산 검증 10-25).
   */
  private static final Pattern ZERO_EFFECT_LINE =
      Pattern.compile("^\\s*(?:효과\\s*부여\\s*가능\\s*$|\\[긴급수혈\\])");

  private static final Pattern OPTION_STAT =
      Pattern.compile("(치명|특화|신속|제압|인내|숙련)\\s*\\+(\\d[\\d,]*(?:\\.\\d+)?)");
  private static final Pattern BRACELET_STAT = Pattern.compile("(?:힘|민첩|지능)\\s*\\+(\\d[\\d,]*)");
  private static final Pattern PLUS_NUMBER = Pattern.compile("\\+(\\d[\\d,]*)");
  private static final Pattern STR = Pattern.compile("힘\\s*\\+(\\d+)");
  private static final Pattern DEX = Pattern.compile("민첩\\s*\\+(\\d+)");
  private static final Pattern INT = Pattern.compile("지능\\s*\\+(\\d+)");

  /**
   * 팔찌 옵션 한 줄을 푼 값. 모두 바뀌지 않는 값이다.
   *
   * @param compact 공백을 모두 뺀 글(표 we의 키)
   * @param mainStat 힘·민첩·지능 + 숫자가 있음
   * @param subStat 치명·특화·신속 + 숫자가 있음
   * @param zeroEffectStat 체력·제압·인내·숙련 + 숫자가 있음
   * @param zeroEffectLine 빈 효과 줄(효과 부여 가능, 긴급수혈)
   * @param optionStat 첫 특성(치명·특화·신속·제압·인내·숙련) 이름, 없으면 null
   * @param optionStatValue 그 값(없으면 0)
   * @param mainStatSum 힘·민첩·지능 + 숫자를 모두 더한 값(엔진의 팔찌 힘민지)
   * @param attackStatSum 공격력 비의 f: 힘·민첩·지능 줄마다 + 뒤 첫 숫자를 더한 값(원래 두 정규식 그대로)
   * @param str 첫 힘 + 숫자(없으면 0)
   * @param dex 첫 민첩 + 숫자(없으면 0)
   * @param intl 첫 지능 + 숫자(없으면 0)
   */
  public record Line(
      String compact,
      boolean mainStat,
      boolean subStat,
      boolean zeroEffectStat,
      boolean zeroEffectLine,
      String optionStat,
      double optionStatValue,
      double mainStatSum,
      double attackStatSum,
      double str,
      double dex,
      double intl) {

    /** 정규식으로 바로 푼다(메모 없이). 시험의 기준이기도 하다. */
    static Line parse(String raw) {
      String stat = null;
      double statValue = 0;
      var option = OPTION_STAT.matcher(raw);
      if (option.find()) {
        stat = option.group(1);
        statValue = Double.parseDouble(option.group(2).replace(",", ""));
      }
      double sum = 0;
      var main = BRACELET_STAT.matcher(raw);
      while (main.find()) sum += Double.parseDouble(main.group(1).replace(",", ""));
      double attack = 0;
      var any = MAIN_STAT.matcher(raw);
      while (any.find()) {
        var number = PLUS_NUMBER.matcher(any.group());
        if (number.find()) attack += Double.parseDouble(number.group(1).replace(",", ""));
      }
      return new Line(
          KrakenTextMemo.compact(raw),
          MAIN_STAT.matcher(raw).find(),
          SUB_STAT.matcher(raw).find(),
          ZERO_EFFECT_STAT.matcher(raw).find(),
          ZERO_EFFECT_LINE.matcher(raw).find(),
          stat,
          statValue,
          sum,
          attack,
          first(STR, raw),
          first(DEX, raw),
          first(INT, raw));
    }

    private static double first(Pattern pattern, String raw) {
      var m = pattern.matcher(raw);
      return m.find() ? Double.parseDouble(m.group(1)) : 0;
    }
  }

  private final ConcurrentHashMap<String, Line> lines = new ConcurrentHashMap<>();
  private final ConcurrentHashMap<String, String> names = new ConcurrentHashMap<>();
  private final AtomicLong parsed = new AtomicLong();

  /** 팔찌 옵션 한 줄. */
  public Line line(String raw) {
    var hit = lines.get(raw);
    if (hit != null) return hit;
    var value = Line.parse(raw);
    parsed.incrementAndGet();
    if (lines.size() >= LIMIT) {
      lines.clear();
      log.debug("kraken text memo cleared: lines over {}", LIMIT);
    }
    var prior = lines.putIfAbsent(raw, value);
    return prior != null ? prior : value;
  }

  /** 공백을 모두 뺀 글(각인 이름 등). */
  public String compactName(String raw) {
    var hit = names.get(raw);
    if (hit != null) return hit;
    var value = compact(raw);
    parsed.incrementAndGet();
    if (names.size() >= LIMIT) {
      names.clear();
      log.debug("kraken text memo cleared: names over {}", LIMIT);
    }
    var prior = names.putIfAbsent(raw, value);
    return prior != null ? prior : value;
  }

  /** {@code raw.replaceAll("\\s", "")}와 같다. */
  static String compact(String raw) {
    return WHITESPACE.matcher(raw).replaceAll("");
  }

  /** 정규식으로 푼 횟수(메모에 없던 글). 시험용. */
  long parsed() {
    return parsed.get();
  }

  /** 시험용: 통째로 비운다. */
  void clear() {
    lines.clear();
    names.clear();
  }
}
