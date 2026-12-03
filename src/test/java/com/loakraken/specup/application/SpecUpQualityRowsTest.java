package com.loakraken.specup.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 2부 영 모양 W4(계산 검증 12-01): 방어구·장신구 품질이 0으로 와도 스펙업은 그 칸의 품질 줄(0 → 100 같은 가짜 큰 이득)을 내지 않는다. 품질 줄은 무기만
 * 낸다.
 */
class SpecUpQualityRowsTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private static ObjectNode raw() throws Exception {
    try (InputStream in =
        SpecUpQualityRowsTest.class.getResourceAsStream("/fixtures/armory-guard-full.json")) {
      return (ObjectNode) MAPPER.readTree(in);
    }
  }

  private static void quality(ObjectNode raw, String type, int value) {
    for (var item : raw.path("ArmoryEquipment"))
      if (type.equals(item.path("Type").asString(""))) {
        var tooltip = (ObjectNode) MAPPER.readTree(item.path("Tooltip").asString());
        ((ObjectNode) tooltip.path("Element_001").path("value")).put("qualityValue", value);
        ((ObjectNode) item).put("Tooltip", tooltip.toString());
      }
  }

  @Test
  void 방어구와_장신구_품질이_0이어도_품질_줄은_무기만_낸다() throws Exception {
    var raw = raw();
    for (var type : List.of("투구", "상의", "하의", "장갑", "어깨", "목걸이", "귀걸이", "반지"))
      quality(raw, type, 0);
    quality(raw, "무기", 90);
    var loadout = ArmoryRawFixtures.loadout(raw);
    int weapon = -1;
    for (int i = 0; i < loadout.equipment().size(); i++)
      if ("무기".equals(loadout.equipment().get(i).type())) weapon = i;

    var planned = new ArrayList<SpecUpService.Planned>();
    SpecUpService.quality(loadout, planned);

    assertThat(planned)
        .extracting(SpecUpService.Planned::id)
        .containsExactly("EQUIPMENT_QUALITY:" + weapon + ":100");
  }

  @Test
  void 무기_품질이_100이면_품질_줄이_없다() throws Exception {
    var raw = raw();
    quality(raw, "상의", 0);
    var planned = new ArrayList<SpecUpService.Planned>();

    SpecUpService.quality(ArmoryRawFixtures.loadout(raw), planned);

    assertThat(planned).isEmpty();
  }
}
