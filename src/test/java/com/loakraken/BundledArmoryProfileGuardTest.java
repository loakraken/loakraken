package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 앱에 넣는 자료(src/main/resources)의 공식 armories 모양 프로필(ArmoryProfile)은 전투력이 둥근 값(100 단위, 예:
 * 4,000.00)이어야 한다(PM 총괄 12-01, 보안 시험 자료 점검). 정확한 전투력은 직업·아이템 레벨과 함께 캐릭터를 찾아내는 열쇠라, 시험 자료가 아닌 앱 자료에
 * 들어가지 않게 막는다. 시험 자료의 계산 대조 값(공식 전투력)은 이 검사 밖이다.
 */
class BundledArmoryProfileGuardTest {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  /** 100 단위 정수 + '.00'(천 단위 쉼표 허용). */
  static final Pattern ROUND = Pattern.compile("^[0-9][0-9,]*00\\.00$|^0\\.00$");

  @Test
  void 앱_자료의_armory_프로필_전투력은_둥근_값이다() throws IOException {
    assertThat(violations(Path.of("src/main/resources"))).isEmpty();
  }

  @Test
  void 정확한_전투력이_든_앱_자료는_잡는다(@TempDir Path root) throws IOException {
    Files.writeString(
        root.resolve("ok.json"),
        "{\"ArmoryProfile\":{\"CombatPower\":\"4,000.00\"}}",
        StandardCharsets.UTF_8);
    Files.createDirectories(root.resolve("nested"));
    Files.writeString(
        root.resolve("nested/exact.json"),
        "{\"raw\":{\"ArmoryProfile\":{\"CombatPower\":\"4,052.77\"}}}",
        StandardCharsets.UTF_8);
    Files.writeString(
        root.resolve("nested/near.json"),
        "{\"ArmoryProfile\":{\"CombatPower\":\"4,050.00\"}}",
        StandardCharsets.UTF_8);
    assertThat(violations(root))
        .containsExactlyInAnyOrder("nested/exact.json: 4,052.77", "nested/near.json: 4,050.00");
  }

  /** root 아래 JSON 가운데 ArmoryProfile.CombatPower가 둥근 값이 아닌 곳('상대 경로: 값'). */
  static List<String> violations(Path root) throws IOException {
    var found = new ArrayList<String>();
    if (!Files.isDirectory(root)) return found;
    try (var files = Files.walk(root)) {
      for (var file : files.filter(p -> p.toString().endsWith(".json")).sorted().toList()) {
        JsonNode doc;
        try {
          doc = MAPPER.readTree(Files.readString(file, StandardCharsets.UTF_8));
        } catch (RuntimeException exception) {
          continue;
        }
        var relative = root.relativize(file).toString().replace('\\', '/');
        collect(doc, relative, found);
      }
    }
    return found;
  }

  private static void collect(JsonNode node, String file, List<String> found) {
    if (node == null) return;
    if (node.isObject()) {
      var profile = node.get("ArmoryProfile");
      if (profile != null && profile.isObject()) {
        var power = profile.path("CombatPower");
        if (power.isString() && !ROUND.matcher(power.asString()).matches())
          found.add(file + ": " + power.asString());
      }
      for (var entry : node.properties()) collect(entry.getValue(), file, found);
    } else if (node.isArray()) for (var item : node) collect(item, file, found);
  }
}
