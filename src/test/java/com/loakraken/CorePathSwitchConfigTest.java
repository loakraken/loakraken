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
 * 추천 순서·목표 경로의 코어 젬 교체 단계(spec-up.core-path.enabled, PM 총괄 12-08 (1)) 스위치를 운영 배포가 넘길 수 있고, 값이 없으면
 * 꺼진다 (웹이 먼저 배포된 뒤에 켠다).
 */
class CorePathSwitchConfigTest {
  static final String KEY = "SPEC_UP_CORE_PATH_ENABLED";

  @Test
  void 앱_설정은_환경_값을_읽고_없으면_끈다() {
    var yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new FileSystemResource("src/main/resources/application.yaml"));
    var properties = yaml.getObject();
    assertThat(properties).isNotNull();
    assertThat(properties.getProperty("spec-up.core-path.enabled"))
        .isEqualTo("${" + KEY + ":false}");
  }

  @Test
  void 운영_compose가_api에_넘기고_기본은_끔이다() throws IOException {
    var lines =
        Files.readAllLines(Path.of("deploy/compose.prod.yaml"), StandardCharsets.UTF_8).stream()
            .map(String::strip)
            .filter(line -> !line.startsWith("#"))
            .filter(line -> line.startsWith(KEY + ":"))
            .toList();
    assertThat(lines).containsExactly(KEY + ": ${" + KEY + ":-false}");
  }

  @Test
  void 운영_env_예시도_끈_값이다() throws IOException {
    var lines =
        Files.readAllLines(Path.of("deploy/stack.production.env.example"), StandardCharsets.UTF_8)
            .stream()
            .map(String::strip)
            .filter(line -> line.startsWith(KEY + "="))
            .toList();
    assertThat(lines).containsExactly(KEY + "=false");
  }
}
