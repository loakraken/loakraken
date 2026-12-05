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
 * 거래소 일별 시세 표 보관 기간(#1337): 운영 배포가 넘길 수 있고 기본은 꺼짐(off)·400일이다. 날짜 색인은 트랜잭션 안의 일반 색인이다(PM 총괄 12-05).
 */
class MarketPriceRetentionConfigTest {
  static final Map<String, String> KEYS =
      Map.of("MARKET_PRICE_RETENTION_ENABLED", "off", "MARKET_PRICE_RETENTION_DAYS", "400");

  @Test
  void 앱_설정은_환경_값을_읽고_기본은_꺼짐_400일이다() {
    var yaml = new YamlPropertiesFactoryBean();
    yaml.setResources(new FileSystemResource("src/main/resources/application.yaml"));
    var properties = yaml.getObject();
    assertThat(properties).isNotNull();
    assertThat(properties.getProperty("market.price-retention.enabled"))
        .isEqualTo("${MARKET_PRICE_RETENTION_ENABLED:off}");
    assertThat(properties.getProperty("market.price-retention.days"))
        .isEqualTo("${MARKET_PRICE_RETENTION_DAYS:400}");
  }

  @Test
  void 운영_compose와_env_예시도_꺼짐_400일이다() throws IOException {
    var compose =
        Files.readAllLines(Path.of("deploy/compose.prod.yaml"), StandardCharsets.UTF_8).stream()
            .map(String::strip)
            .filter(line -> !line.startsWith("#"))
            .toList();
    var env =
        Files.readAllLines(Path.of("deploy/stack.production.env.example"), StandardCharsets.UTF_8)
            .stream()
            .map(String::strip)
            .toList();
    KEYS.forEach(
        (key, value) -> {
          assertThat(compose.stream().filter(line -> line.startsWith(key + ":")))
              .as(key)
              .containsExactly(key + ": ${" + key + ":-" + value + "}");
          assertThat(env.stream().filter(line -> line.startsWith(key + "=")))
              .as(key)
              .containsExactly(key + "=" + value);
        });
  }

  /**
   * 날짜 색인은 트랜잭션 안의 일반 CREATE INDEX로 만든다(PM 총괄 12-05). CONCURRENTLY는 Flyway 기본 잠금(마이그레이션 내내 열린
   * 트랜잭션)을 기다리며 멈춘다(CI 15분 초과). 표가 작아(약 66만 행) 몇 초면 되고, 실패하면 통째로 되돌아가 INVALID 색인이 남지 않는다.
   */
  @Test
  void 날짜_색인은_트랜잭션_안에서_일반_색인으로_만든다() throws IOException {
    var dir = Path.of("src/main/resources/db/migration");
    var sql = dir.resolve("V38__add_market_price_daily_kst_date_index.sql");
    assertThat(sql).exists();
    var statements =
        Files.readString(sql, StandardCharsets.UTF_8)
            .lines()
            .map(String::strip)
            .filter(line -> !line.isEmpty() && !line.startsWith("--"))
            .toList();
    assertThat(statements)
        .first()
        .isEqualTo(
            "CREATE INDEX IF NOT EXISTS idx_market_price_daily_kst_date ON market_price_daily (kst_date);");
    assertThat(statements).noneMatch(line -> line.toUpperCase().contains("CONCURRENTLY"));
    assertThat(statements.subList(1, statements.size()))
        .allMatch(line -> line.startsWith("COMMENT ON TABLE market_price_daily IS "));
    assertThat(dir.resolve("V38__add_market_price_daily_kst_date_index.sql.conf")).doesNotExist();
  }
}
