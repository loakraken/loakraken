package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 배포 env 예시의 고정 망 값(#632): 운영·스테이징이 같은 서버에 올라가도 망 대역이 겹치지 않고, 고정 주소가 자기 망 안에 있는지 본다. 값이 비면 compose가
 * 멈추고(필수 변수), 겹치면 도커가 망을 만들지 못하므로 예시부터 맞춰 둔다. 망을 나눈 뒤(#702)에도 서버에 남아 있는 옛 internal 망 대역과 겹치지 않아야
 * 하고, api가 믿는 프록시 정규식은 web 주소와 맞아야 한다(맞지 않으면 모든 접속이 web 주소 하나로 보인다).
 *
 * <p>새 compose는 새 키 APP_TRUSTED_PROXY_REGEX를 읽고, 옛 셋(INTERNAL_SUBNET · WEB_INTERNAL_IP ·
 * TRUSTED_PROXY_REGEX)은 env에 그대로 둔다. 같은 env 파일로 망을 나누기 전 compose로 되돌려도 옛 compose가 옛 web 주소를 믿게 하려는
 * 것이다(옛 키를 새 주소로 바꾸면 되돌린 api가 모든 접속을 web 주소 하나로 본다).
 */
class DeployNetworkExampleTest {
  private static final List<String> ENVS = List.of("production", "staging");

  @Test
  void 환경별_망_대역은_서로_겹치지_않고_고정_주소는_자기_망_안에_있다() throws Exception {
    var subnets = new ArrayList<String>();
    for (var env : ENVS) {
      var values = read(Path.of("deploy", "stack." + env + ".env.example"));
      var app = values.get("APP_SUBNET");
      var legacy = values.get("INTERNAL_SUBNET");
      var metrics = values.get("METRICS_SUBNET");
      assertThat(app).as(env + " APP_SUBNET").isNotBlank();
      assertThat(legacy).as(env + " INTERNAL_SUBNET (옛 compose)").isNotBlank();
      assertThat(metrics).as(env + " METRICS_SUBNET").isNotBlank();
      assertThat(contains(app, values.get("WEB_APP_IP"))).as(env + " WEB_APP_IP").isTrue();
      assertThat(contains(legacy, values.get("WEB_INTERNAL_IP")))
          .as(env + " WEB_INTERNAL_IP")
          .isTrue();
      assertThat(values.get("WEB_APP_IP").matches(values.get("APP_TRUSTED_PROXY_REGEX")))
          .as(env + " APP_TRUSTED_PROXY_REGEX matches WEB_APP_IP")
          .isTrue();
      assertThat(values.get("WEB_INTERNAL_IP").matches(values.get("APP_TRUSTED_PROXY_REGEX")))
          .as(env + " APP_TRUSTED_PROXY_REGEX must not match the old web address")
          .isFalse();
      assertThat(values.get("WEB_INTERNAL_IP").matches(values.get("TRUSTED_PROXY_REGEX")))
          .as(env + " TRUSTED_PROXY_REGEX (옛 compose) still matches WEB_INTERNAL_IP")
          .isTrue();
      assertThat(contains(metrics, values.get("API_METRICS_IP")))
          .as(env + " API_METRICS_IP")
          .isTrue();
      subnets.add(env + " app " + app);
      subnets.add(env + " legacy internal " + legacy);
      subnets.add(env + " metrics " + metrics);
    }
    for (int i = 0; i < subnets.size(); i++)
      for (int j = i + 1; j < subnets.size(); j++)
        assertThat(overlap(cidr(subnets.get(i)), cidr(subnets.get(j))))
            .as(subnets.get(i) + " vs " + subnets.get(j))
            .isFalse();
  }

  @Test
  void 운영_compose는_새_키로_믿는_프록시를_읽고_옛_키는_읽지_않는다() throws Exception {
    var compose = Files.readString(Path.of("deploy", "compose.prod.yaml"));
    var line =
        compose
            .lines()
            .filter(l -> l.strip().startsWith("SERVER_TOMCAT_REMOTEIP_INTERNALPROXIES:"))
            .toList();
    assertThat(line).hasSize(1);
    assertThat(line.get(0)).contains("${APP_TRUSTED_PROXY_REGEX:?");
    assertThat(compose).doesNotContainPattern("\\$\\{TRUSTED_PROXY_REGEX[:}]");
  }

  private static Map<String, String> read(Path file) throws Exception {
    var values = new HashMap<String, String>();
    for (var line : Files.readAllLines(file)) {
      var trimmed = line.strip();
      if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("=")) continue;
      int eq = trimmed.indexOf('=');
      values.put(trimmed.substring(0, eq).strip(), trimmed.substring(eq + 1).strip());
    }
    return values;
  }

  private static String cidr(String labeled) {
    return labeled.substring(labeled.lastIndexOf(' ') + 1);
  }

  private static long[] range(String cidr) {
    var parts = cidr.split("/");
    int bits = Integer.parseInt(parts[1]);
    long base = ipv4(parts[0]);
    long mask = bits == 0 ? 0 : (0xFFFFFFFFL << (32 - bits)) & 0xFFFFFFFFL;
    long start = base & mask;
    return new long[] {start, start | (~mask & 0xFFFFFFFFL)};
  }

  private static boolean overlap(String a, String b) {
    var x = range(a);
    var y = range(b);
    return x[0] <= y[1] && y[0] <= x[1];
  }

  private static boolean contains(String cidr, String ip) {
    if (ip == null || ip.isBlank()) return false;
    var r = range(cidr);
    long value = ipv4(ip);
    return value >= r[0] && value <= r[1];
  }

  private static long ipv4(String ip) {
    var octets = ip.strip().split("\\.");
    long value = 0;
    for (var octet : octets) value = (value << 8) | Integer.parseInt(octet);
    return value;
  }
}
