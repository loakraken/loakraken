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
 * 없어지는 시스템의 스펙업 단계 종류(spec-up.removed-kinds)를 운영 배포가 넘길 수 있고, 값이 없으면 빈 값(지금과 같음)이다. 그날은 환경 값 한 줄로
 * 끈다(PM 총괄 12-01).
 */
class SpecUpRemovedKindsConfigTest {
  static final String KEY = "SPEC_UP_REMOVED_KINDS";

  @Test
  void 앱_설정은_환경_값을_읽고_없으면_빈_값이다() {
    var yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new FileSystemResource("src/main/resources/application.yaml"));
    var properties = yaml.getObject();
    assertThat(properties).isNotNull();
    assertThat(properties.getProperty("spec-up.removed-kinds")).isEqualTo("${" + KEY + ":}");
  }

  @Test
  void 운영_compose가_api에_넘기고_기본은_빈_값이다() throws IOException {
    var lines =
        Files.readAllLines(Path.of("deploy/compose.prod.yaml"), StandardCharsets.UTF_8).stream()
            .map(String::strip)
            .filter(line -> !line.startsWith("#"))
            .filter(line -> line.startsWith(KEY + ":"))
            .toList();
    assertThat(lines).containsExactly(KEY + ": ${" + KEY + ":-}");
  }

  @Test
  void 운영_env_예시도_빈_값이다() throws IOException {
    var lines =
        Files.readAllLines(Path.of("deploy/stack.production.env.example"), StandardCharsets.UTF_8)
            .stream()
            .map(String::strip)
            .filter(line -> line.startsWith(KEY + "="))
            .toList();
    assertThat(lines).containsExactly(KEY + "=");
  }
}
