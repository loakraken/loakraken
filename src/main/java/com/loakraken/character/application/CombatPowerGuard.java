package com.loakraken.character.application;

import com.loakraken.character.domain.CombatPowerReasons;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 2부 대비 막기(계약 2026-11-28): 전투력·스펙업 모델이 숫자를 내는 화면마다 '이 캐릭터는 계산하지 않음'을 정한다.
 *
 * <ul>
 *   <li>막기 스위치({@code combat-power.raw-shape-guard.enforce})가 켜져 있고, 조회 때 남긴 형태 판정에 HARD 규칙이 하나라도
 *       있으면 막는다. 판정이 없는 옛 캐시(null)는 막지 않는다.
 *   <li>관대하게 읽은 조회({@link #DEGRADED})는 막기 스위치와 상관없이 막는다.
 *   <li>화면별 끄기 스위치({@code combat-power.kill.<화면>})가 켜져 있으면 원문과 상관없이 막는다.
 * </ul>
 *
 * 스위치는 조회·캐시 때가 아니라 화면을 낼 때 본다 — 설정을 켜고 api를 다시 띄우면 캐시 만료를 기다리지 않고 첫 요청부터 적용된다(실행 중에 설정 원천을 바꾸는 곳은
 * 없다). 스펙업 화면은 api가 시작할 때 한 번 읽은 값을 쓴다(PM 총괄 12-07 S12). 막으면 이유 코드는 늘 {@link
 * CombatPowerReasons#GAME_UPDATE_UNSUPPORTED}이다. 지표 {@code
 * loakraken.raw_shape_guard.blocked{surface, cause}}(값 고정, 이름 없음).
 */
@Component
public class CombatPowerGuard {
  public static final String ENFORCE = "combat-power.raw-shape-guard.enforce";

  /**
   * 공식 원문의 정해 둔 칸이 바뀐 형태(빈 문자열·다른 종류·정수인 실수)로 와서 그 칸을 비우고 읽은 조회의 판정 id. 모델이 쓰는 칸을 잃었을 수 있어 막기 스위치와
   * 상관없이 모든 계산 화면이 막는다(PM 총괄 12-01, 숫자를 추측으로 내지 않음).
   */
  public static final String DEGRADED = "D1_DEGRADED_FIELD";

  /** 끄기 스위치 단위. key는 설정 이름 끝(combat-power.kill.key)이자 지표 태그 값. */
  public enum Surface {
    SIMULATOR("simulator"),
    CARD("card"),
    SPEC_UP("spec-up"),
    GEM_RANKING("gem-ranking"),
    CRIT_SPEED("crit-speed"),
    RECEIPT("receipt");

    private final String key;

    Surface(String key) {
      this.key = key;
    }

    public String key() {
      return key;
    }

    public String property() {
      return "combat-power.kill." + key;
    }
  }

  private final Environment environment;
  private final MeterRegistry registry;

  public CombatPowerGuard(Environment environment, MeterRegistry registry) {
    this.environment = environment;
    this.registry = registry;
  }

  public boolean enforced() {
    return environment.getProperty(ENFORCE, Boolean.class, false);
  }

  public boolean killed(Surface surface) {
    return environment.getProperty(surface.property(), Boolean.class, false);
  }

  /**
   * 한 화면의 끄기·막기 스위치를 한 번 읽은 값. 넘겨 받은 곳은 줄마다 설정을 다시 읽지 않는다(PM 총괄 12-07 S8). 스펙업 화면은 api가 시작할 때 한 번
   * 읽어 둔다(S12).
   */
  public record Read(Surface surface, boolean killed, boolean enforced) {
    public Read {
      java.util.Objects.requireNonNull(surface);
    }

    /** 막기 객체가 없는 손으로 만든 시험 객체용: 끄기·막기 모두 꺼짐(지금 guard == null과 같음). */
    public static Read open(Surface surface) {
      return new Read(surface, false, false);
    }
  }

  /** 이 화면의 끄기·막기 스위치를 지금 읽는다(요청 처음에 한 번). */
  public Read read(Surface surface) {
    return new Read(surface, killed(surface), enforced());
  }

  /** isBlocked와 같고, 한 번 읽은 스위치 값으로 본다(세지 않음). */
  public static boolean isBlocked(CharacterResult result, Read read) {
    return cause(result == null ? null : result.shapeVerdict(), read) != null;
  }

  /** blocks와 같고, 한 번 읽은 스위치 값으로 본다. 막으면 지표를 하나 센다(요청마다 한 번 부른다). */
  public boolean blocks(CharacterResult result, Read read) {
    var cause = cause(result == null ? null : result.shapeVerdict(), read);
    if (cause == null) return false;
    registry
        .counter(
            "loakraken.raw_shape_guard.blocked", "surface", read.surface().key(), "cause", cause)
        .increment();
    return true;
  }

  private static String cause(List<String> shapeVerdict, Read read) {
    if (read.killed()) return "kill";
    if (degraded(shapeVerdict)) return "degraded";
    if (failed(shapeVerdict) && read.enforced()) return "shape";
    return null;
  }

  /** 막기만 켜져 있을 때 이 판정이 막히는가(끄기 스위치와 무관). DB 행처럼 화면 밖에서 판정만 볼 때 쓴다. */
  public static boolean failed(List<String> shapeVerdict) {
    return shapeVerdict != null && !shapeVerdict.isEmpty();
  }

  /** 이 화면에서 이 판정의 캐릭터를 막는가(세지 않음). 한 요청 안에서 같은 판단을 다시 볼 때 쓴다. */
  public boolean isBlocked(CharacterResult result, Surface surface) {
    return cause(result == null ? null : result.shapeVerdict(), surface) != null;
  }

  /** 관대하게 읽은 조회인가(막기 스위치와 상관없이 막힌다). */
  public static boolean degraded(List<String> shapeVerdict) {
    return shapeVerdict != null && shapeVerdict.contains(DEGRADED);
  }

  private String cause(List<String> shapeVerdict, Surface surface) {
    if (killed(surface)) return "kill";
    if (degraded(shapeVerdict)) return "degraded";
    if (failed(shapeVerdict) && enforced()) return "shape";
    return null;
  }

  /** 이 화면에서 이 판정의 캐릭터를 막는가. 막으면 지표를 하나 센다(요청마다 한 번 부른다). */
  public boolean blocks(List<String> shapeVerdict, Surface surface) {
    var cause = cause(shapeVerdict, surface);
    if (cause == null) return false;
    registry
        .counter("loakraken.raw_shape_guard.blocked", "surface", surface.key(), "cause", cause)
        .increment();
    return true;
  }

  public boolean blocks(CharacterResult result, Surface surface) {
    return blocks(result == null ? null : result.shapeVerdict(), surface);
  }

  /** 막을 때의 고정 문장(화면의 basis·reason·stopReason). */
  public static String sentence() {
    return CombatPowerReasons.GAME_UPDATE_UNSUPPORTED.text();
  }

  public static String code() {
    return CombatPowerReasons.GAME_UPDATE_UNSUPPORTED.code();
  }
}
