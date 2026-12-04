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
 * 데이터 시기(game.era)를 운영 배포가 넘길 수 있고, 값이 없으면 1(개편 전, 지금과 같음)이다. 2부 날 점검 중 환경 값 한 줄로 2로 바꾼다(배포·운영
 * 12-04).
 */
class GameEraConfigTest {
  static final String KEY = "GAME_ERA";

  @Test
  void 앱_설정은_환경_값을_읽고_없으면_1이다() {
    var yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new FileSystemResource("src/main/resources/application.yaml"));
    var properties = yaml.getObject();
    assertThat(properties).isNotNull();
    assertThat(properties.getProperty("game.era")).isEqualTo("${" + KEY + ":1}");
  }

  @Test
  void 운영_compose가_api에_넘기고_기본은_1이다() throws IOException {
    var lines =
        Files.readAllLines(Path.of("deploy/compose.prod.yaml"), StandardCharsets.UTF_8).stream()
            .map(String::strip)
            .filter(line -> !line.startsWith("#"))
            .filter(line -> line.startsWith(KEY + ":"))
            .toList();
    assertThat(lines).containsExactly(KEY + ": ${" + KEY + ":-1}");
  }

  @Test
  void 운영_env_예시도_1이다() throws IOException {
    var lines =
        Files.readAllLines(Path.of("deploy/stack.production.env.example"), StandardCharsets.UTF_8)
            .stream()
            .map(String::strip)
            .filter(line -> line.startsWith(KEY + "="))
            .toList();
    assertThat(lines).containsExactly(KEY + "=1");
  }

  @Test
  void 마이그레이션은_잠금을_오래_기다리지_않는다() throws IOException {
    var sql =
        Files.readString(
            Path.of("src/main/resources/db/migration/V37__add_game_era.sql"),
            StandardCharsets.UTF_8);
    var statements =
        sql.lines().map(String::strip).filter(l -> !l.isEmpty() && !l.startsWith("--")).toList();
    // 첫 문장이 잠금 대기 상한(트랜잭션 안에서만): 잠금을 못 얻으면 migrate가 실패하고 쿼리를 막지 않는다.
    assertThat(statements.getFirst()).isEqualTo("SET LOCAL lock_timeout = '5s';");
    assertThat(sql).doesNotContain("CONCURRENTLY");
  }
}
