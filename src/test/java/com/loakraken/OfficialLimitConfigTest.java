package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.FileSystemResource;

/**
 * 공식 API 한도가 300회/분으로 오른 뒤(PM 총괄 12-05), 공유 게이트와 기능 몫을 배포 없이 운영 환경 값으로 바꿀 수 있게 한다. 값이 없으면 지금과
 * 같다(90회/분, 동시 4 등). 새 숫자는 PM 총괄 승인 뒤 운영 환경 값으로만 넣는다.
 */
class OfficialLimitConfigTest {
  /** 환경 이름 → 지금 기본값. */
  static final Map<String, String> KEYS =
      Map.of(
          "LOSTARK_REQUESTS_PER_MINUTE", "90",
          "LOSTARK_MAX_CONCURRENT_REQUESTS", "4",
          "CLIENT_LIMIT_MATERIAL_SEARCH_ALL", "36",
          "MARKET_AUCTION_SEARCH_QUOTA", "20",
          "MARKET_WARMUP_MAX_CALLS_PER_MINUTE", "15",
          "MARKET_VOLUME_WARMUP_MAX_CALLS_PER_MINUTE", "15",
          "MARKET_VOLUME_WARMUP_MAX_CALLS_PER_DAY", "2000",
          "CLIENT_LIMIT_BOARD_FILL", "10",
          "CLIENT_LIMIT_BOARD_FILL_ALL", "40",
          "MARKET_WARMUP_BOOT_PASS_MAX_CALLS_PER_DAY", "200");

  @Test
  void 앱_설정은_게이트_숫자를_환경_값으로_읽고_없으면_지금과_같다() {
    var yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new FileSystemResource("src/main/resources/application.yaml"));
    var properties = yaml.getObject();
    assertThat(properties).isNotNull();
    assertThat(properties.getProperty("lostark.requests-per-minute"))
        .isEqualTo("${LOSTARK_REQUESTS_PER_MINUTE:90}");
    assertThat(properties.getProperty("lostark.max-concurrent-requests"))
        .isEqualTo("${LOSTARK_MAX_CONCURRENT_REQUESTS:4}");
  }

  @Test
  void 운영_compose가_api에_넘기고_기본은_지금과_같다() throws IOException {
    var lines =
        Files.readAllLines(Path.of("deploy/compose.prod.yaml"), StandardCharsets.UTF_8).stream()
            .map(String::strip)
            .filter(line -> !line.startsWith("#"))
            .toList();
    KEYS.forEach(
        (key, value) ->
            assertThat(lines.stream().filter(line -> line.startsWith(key + ":")))
                .as(key)
                .containsExactly(key + ": ${" + key + ":-" + value + "}"));
  }

  @Test
  void 운영_env_예시도_지금_값이다() throws IOException {
    var lines =
        Files.readAllLines(Path.of("deploy/stack.production.env.example"), StandardCharsets.UTF_8)
            .stream()
            .map(String::strip)
            .toList();
    KEYS.forEach(
        (key, value) ->
            assertThat(lines.stream().filter(line -> line.startsWith(key + "=")))
                .as(key)
                .containsExactly(key + "=" + value));
  }
}
