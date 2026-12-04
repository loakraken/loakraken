package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 없어지는 시스템의 스펙업 단계 종류 스위치(spec-up.removed-kinds, PM 총괄 12-01): 빈 값은 지금과 같고, 뺄 수 있는 다섯 종류만 빠지며, 깨달음
 * 포인트와 모르는 값은 무시한다(시작을 막지 않음).
 */
class SpecUpRemovedKindsTest {
  @Test
  void 빈_값은_아무것도_빼지_않고_캐시_키_꼬리도_없다() {
    for (var raw : new String[] {null, "", "  ", " , ,"}) {
      var parsed = SpecUpRemovedKinds.parse(raw);
      assertThat(parsed).isSameAs(SpecUpRemovedKinds.NONE);
      assertThat(parsed.isEmpty()).isTrue();
      assertThat(parsed.signature()).isEmpty();
      assertThat(parsed.removes("POLISH")).isFalse();
    }
  }

  @Test
  void 뺄_수_있는_다섯_종류만_빠지고_순서와_공백은_상관없다() {
    var parsed =
        SpecUpRemovedKinds.parse(
            " KARMA_LEVEL,POLISH , ABILITY_STONE,EQUIPMENT_QUALITY,EQUIPMENT_ADVANCED_REFINE,POLISH");
    assertThat(parsed.kinds())
        .containsExactlyInAnyOrder(
            "EQUIPMENT_ADVANCED_REFINE",
            "EQUIPMENT_QUALITY",
            "POLISH",
            "ABILITY_STONE",
            "KARMA_LEVEL");
    assertThat(parsed.ignored()).isEmpty();
    assertThat(parsed.signature())
        .isEqualTo(
            ":rkABILITY_STONE+EQUIPMENT_ADVANCED_REFINE+EQUIPMENT_QUALITY+KARMA_LEVEL+POLISH");
    assertThat(SpecUpRemovedKinds.parse("POLISH,KARMA_LEVEL").signature())
        .isEqualTo(SpecUpRemovedKinds.parse("KARMA_LEVEL, POLISH").signature());
  }

  @Test
  void 깨달음_포인트와_다른_종류와_모르는_값은_무시한다() {
    var parsed =
        SpecUpRemovedKinds.parse(
            "ARK_PASSIVE_POINT,GEM_LEVEL,ARK_GRID_CORE,AVATAR_GRADE,equipment_refine,polish,뭔가,POLISH");
    assertThat(parsed.kinds()).containsExactly("POLISH");
    assertThat(parsed.removes("ARK_PASSIVE_POINT")).isFalse();
    assertThat(parsed.removes("GEM_LEVEL")).isFalse();
    assertThat(parsed.ignored())
        .containsExactly(
            "ARK_PASSIVE_POINT",
            "GEM_LEVEL",
            "ARK_GRID_CORE",
            "AVATAR_GRADE",
            "equipment_refine",
            "polish",
            "뭔가");

    // 무시한 값만 있으면 아무것도 빼지 않고 캐시 키도 그대로다.
    var ignoredOnly = SpecUpRemovedKinds.parse("ARK_PASSIVE_POINT, 뭔가");
    assertThat(ignoredOnly.isEmpty()).isTrue();
    assertThat(ignoredOnly.signature()).isEmpty();
    assertThat(ignoredOnly.ignored()).containsExactly("ARK_PASSIVE_POINT", "뭔가");
  }

  @Test
  void 깨달음_포인트는_뺄_수_있는_종류가_아니다() {
    assertThat(SpecUpRemovedKinds.REMOVABLE)
        .doesNotContain("ARK_PASSIVE_POINT")
        .containsExactlyInAnyOrder(
            "EQUIPMENT_ADVANCED_REFINE",
            "EQUIPMENT_QUALITY",
            "POLISH",
            "ABILITY_STONE",
            "KARMA_LEVEL",
            "EQUIPMENT_REFINE",
            "ARM_GUARD",
            "ENGRAVING_LEVEL");
  }

  @Test
  void 개편되는_세_종류도_넣으면_빠지고_넣지_않으면_그대로다() {
    // 공지 13608이 개편만 알리고 규칙은 아직 없는 종류(재련·팔 보호구·각인, PM 총괄 12-04): 2부 날 숨길지는 업데이트 노트를 보고 설정으로 정한다.
    for (var kind : new String[] {"EQUIPMENT_REFINE", "ARM_GUARD", "ENGRAVING_LEVEL"}) {
      var parsed = SpecUpRemovedKinds.parse(kind);
      assertThat(parsed.kinds()).as(kind).containsExactly(kind);
      assertThat(parsed.ignored()).as(kind).isEmpty();
      assertThat(parsed.signature()).as(kind).isEqualTo(":rk" + kind);
      assertThat(SpecUpRemovedKinds.parse("POLISH").removes(kind)).as(kind).isFalse();
    }
  }
}
