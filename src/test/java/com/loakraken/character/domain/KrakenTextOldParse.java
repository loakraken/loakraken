package com.loakraken.character.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.regex.Pattern;

/**
 * 글 메모 시험의 기준: 메모를 넣기 전 엔진이 팔찌 줄과 각인 이름을 정규식으로 바로 풀던 식을 그대로 옮겼다(PM 총괄 12-07 S2). 메모가 돌려주는 값이 이 식과
 * 비트까지 같은지 본다.
 */
public final class KrakenTextOldParse {
  private static final Pattern MAIN_STAT = Pattern.compile("(?:힘|민첩|지능)\\s*\\+[\\d,]+");
  private static final Pattern SUB_STAT = Pattern.compile("(?:치명|특화|신속)\\s*\\+[\\d,]+");
  private static final Pattern ZERO_EFFECT_STAT = Pattern.compile("(?:체력|제압|인내|숙련)\\s*\\+[\\d,]+");
  private static final Pattern ZERO_EFFECT_LINE =
      Pattern.compile("^\\s*(?:효과\\s*부여\\s*가능\\s*$|\\[긴급수혈\\])");
  private static final Pattern OPTION_STAT =
      Pattern.compile("(치명|특화|신속|제압|인내|숙련)\\s*\\+(\\d[\\d,]*(?:\\.\\d+)?)");
  private static final Pattern BRACELET_STAT = Pattern.compile("(?:힘|민첩|지능)\\s*\\+(\\d[\\d,]*)");
  private static final Pattern STAT_ANY = Pattern.compile("(?:힘|민첩|지능)\\s*\\+[\\d,]+");
  private static final Pattern PLUS_NUMBER = Pattern.compile("\\+(\\d[\\d,]*)");
  private static final Pattern STR = Pattern.compile("힘\\s*\\+(\\d+)");
  private static final Pattern DEX = Pattern.compile("민첩\\s*\\+(\\d+)");
  private static final Pattern INT = Pattern.compile("지능\\s*\\+(\\d+)");

  private KrakenTextOldParse() {}

  /** 메모의 팔찌 줄 값이 바꾸기 전 식과 같은지(double은 비트까지). */
  public static void assertLine(KrakenTextMemo memo, String raw) {
    var line = memo.line(raw);
    assertThat(line.compact()).as(raw).isEqualTo(raw.replaceAll("\\s", ""));
    assertThat(line.mainStat()).as(raw).isEqualTo(MAIN_STAT.matcher(raw).find());
    assertThat(line.subStat()).as(raw).isEqualTo(SUB_STAT.matcher(raw).find());
    assertThat(line.zeroEffectStat()).as(raw).isEqualTo(ZERO_EFFECT_STAT.matcher(raw).find());
    assertThat(line.zeroEffectLine()).as(raw).isEqualTo(ZERO_EFFECT_LINE.matcher(raw).find());
    var m = OPTION_STAT.matcher(raw);
    if (m.find()) {
      assertThat(line.optionStat()).as(raw).isEqualTo(m.group(1));
      assertThat(Double.doubleToRawLongBits(line.optionStatValue()))
          .as(raw)
          .isEqualTo(Double.doubleToRawLongBits(Double.parseDouble(m.group(2).replace(",", ""))));
    } else assertThat(line.optionStat()).as(raw).isNull();
    assertBits(raw, line.mainStatSum(), braceletStat(raw));
    assertBits(raw, line.attackStatSum(), statAny(raw));
    assertBits(raw, line.str(), first(STR, raw));
    assertBits(raw, line.dex(), first(DEX, raw));
    assertBits(raw, line.intl(), first(INT, raw));
  }

  /** 메모의 각인 이름이 바꾸기 전 식({@code replaceAll("\\s", "")})과 같은지. */
  public static void assertName(KrakenTextMemo memo, String raw) {
    assertThat(memo.compactName(raw)).as(raw).isEqualTo(raw.replaceAll("\\s", ""));
  }

  private static void assertBits(String raw, double actual, double expected) {
    assertThat(Double.doubleToRawLongBits(actual))
        .as(raw)
        .isEqualTo(Double.doubleToRawLongBits(expected));
  }

  private static double braceletStat(String raw) {
    double sum = 0;
    var match = BRACELET_STAT.matcher(raw);
    while (match.find()) sum += Double.parseDouble(match.group(1).replace(",", ""));
    return sum;
  }

  private static double statAny(String raw) {
    double f = 0;
    var matcher = STAT_ANY.matcher(raw);
    while (matcher.find()) {
      var number = PLUS_NUMBER.matcher(matcher.group());
      if (number.find()) f += Double.parseDouble(number.group(1).replace(",", ""));
    }
    return f;
  }

  private static double first(Pattern pattern, String raw) {
    var m = pattern.matcher(raw);
    return m.find() ? Double.parseDouble(m.group(1)) : 0;
  }
}
