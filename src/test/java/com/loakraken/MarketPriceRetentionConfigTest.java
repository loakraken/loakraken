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
 * 거래소 일별 시세 표 보관 기간(#1337): 운영 배포가 넘길 수 있고 기본은 꺼짐(off)·400일이다. 날짜 색인은 쓰기를 막지 않게 따로, 트랜잭션 밖에서 만든다(보안
 * 12-05).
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

  @Test
  void 날짜_색인은_따로_트랜잭션_밖에서_CONCURRENTLY로_만든다() throws IOException {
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
        .containsExactly(
            "CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_market_price_daily_kst_date ON market_price_daily (kst_date);");
    assertThat(
            Files.readString(
                    dir.resolve("V38__add_market_price_daily_kst_date_index.sql.conf"),
                    StandardCharsets.UTF_8)
                .strip())
        .isEqualTo("executeInTransaction=false");
  }
}
