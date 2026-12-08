package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.FileSystemResource;

/**
 * 캐릭터 결과 메모의 되돌리기 스위치(character.snapshot-memo.enabled)를 운영 배포가 넘길 수 있고, 값이 없으면 켜짐이다. 환경 값 한
 * 줄(false)과 api 재시작으로 예전 경로로 돌아간다(PM 총괄 12-07 S6).
 */
class SnapshotMemoSwitchConfigTest {
  static final String KEY = "CHARACTER_SNAPSHOT_MEMO_ENABLED";

  @Test
  void 앱_설정은_환경_값을_읽고_없으면_켜짐이다() {
    var yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new FileSystemResource("src/main/resources/application.yaml"));
    var properties = yaml.getObject();
    assertThat(properties).isNotNull();
    assertThat(properties.getProperty("character.snapshot-memo.enabled"))
        .isEqualTo("${" + KEY + ":true}");
  }

  @Test
  void 운영_compose가_api에_넘기고_기본은_켜짐이다() throws IOException {
    var lines =
        Files.readAllLines(Path.of("deploy/compose.prod.yaml"), StandardCharsets.UTF_8).stream()
            .map(String::strip)
            .filter(line -> !line.startsWith("#"))
            .filter(line -> line.startsWith(KEY + ":"))
            .toList();
    assertThat(lines).containsExactly(KEY + ": ${" + KEY + ":-true}");
  }

  @Test
  void 운영_env_예시도_켜짐이다() throws IOException {
    var lines =
        Files.readAllLines(Path.of("deploy/stack.production.env.example"), StandardCharsets.UTF_8)
            .stream()
            .map(String::strip)
            .filter(line -> line.startsWith(KEY + "="))
            .toList();
    assertThat(lines).containsExactly(KEY + "=true");
  }
}
