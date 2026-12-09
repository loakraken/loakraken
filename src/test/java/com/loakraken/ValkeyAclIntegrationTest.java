package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.loakraken.character.application.CharacterCache;
import com.loakraken.common.lostark.LeaderLease;
import com.loakraken.common.lostark.LostArkRequestGate;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 운영 Valkey 접근 제어(기본 사용자 끔, 앱 사용자는 위험 명령 없이)로도 api가 쓰는 명령이 모두 되는지 본다. 공식 호출 게이트·클라이언트 한도·통계 캐시· 대표
 * 실행 임대(Lua 포함), 집합 명령, 준비 상태(health)를 앱 사용자로 돌리고, 그동안 서버의 거부 기록(ACL LOG)이 비어 있는지 본다(연결 때 클라이언트
 * 라이브러리가 조용히 넘기는 거부까지 잡음). 앱이 쓰는 명령 하나하나는 ACL DRYRUN으로도 확인한다. 운영 Valkey 설정과 같은 규칙이라, api에 새 명령이 들어가
 * 규칙에 막히면 여기서 실패한다.
 */
@Import({TestcontainersConfiguration.class, ValkeyAclIntegrationTest.AclRedis.class})
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "lostark.gate.store=valkey",
      "spring.data.redis.username=" + ValkeyAclIntegrationTest.USER,
      "spring.data.redis.password=" + ValkeyAclIntegrationTest.PASSWORD,
      "management.server.port=0",
      "management.endpoints.web.exposure.include=health",
      "management.endpoint.health.probes.enabled=true"
    })
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ValkeyAclIntegrationTest {
  static final String USER = "app";
  static final String PASSWORD = "acl-test-password";
  // 테스트 확인 전용 관리 사용자(ACL LOG·DRYRUN 읽기). 앱 사용자 규칙과는 무관하다.
  static final String INSPECTOR = "acl-inspector";
  static final String INSPECTOR_PASSWORD = "acl-inspector-password";

  static final Path COMPOSE = Path.of("deploy/compose.prod.yaml");

  /**
   * 운영 배포 설정(deploy/compose.prod.yaml)이 Valkey 설정 파일에 쓰는 'user …' 줄 그대로(비밀번호 자리만 테스트 값). 배포 설정의 규칙이
   * 바뀌면 이 테스트도 그 규칙으로 돈다.
   */
  static List<String> productionAclRules() {
    try {
      var matcher =
          Pattern.compile("printf '(user [^']*)'")
              .matcher(Files.readString(COMPOSE, StandardCharsets.UTF_8));
      if (!matcher.find())
        throw new IllegalStateException(COMPOSE + "에 Valkey 'user …' 규칙 줄이 없습니다.");
      return Arrays.stream(matcher.group(1).split("\\\\n"))
          .map(String::strip)
          .filter(line -> !line.isEmpty())
          .map(line -> line.replace("%s", PASSWORD))
          .toList();
    } catch (IOException exception) {
      throw new UncheckedIOException(exception);
    }
  }

  /** 운영 규칙 + 테스트 확인 전용 사용자. 규칙 한 줄('user 이름 …')은 서버 시작 인자 '--user 이름 …'과 같다. */
  static String[] serverCommand() {
    var command = new ArrayList<String>(List.of("valkey-server"));
    for (var rule : productionAclRules()) {
      var tokens = rule.split("\\s+");
      command.add("--" + tokens[0]);
      command.addAll(Arrays.asList(tokens).subList(1, tokens.length));
    }
    command.addAll(
        List.of("--user", INSPECTOR, "on", ">" + INSPECTOR_PASSWORD, "~*", "&*", "+@all"));
    return command.toArray(String[]::new);
  }

  static final GenericContainer<?> VALKEY =
      new GenericContainer<>(DockerImageName.parse("valkey/valkey:9.1.4"))
          .withExposedPorts(6379)
          .withCommand(serverCommand());

  @TestConfiguration(proxyBeanMethods = false)
  static class AclRedis {
    @Bean
    @Primary
    DataRedisConnectionDetails aclRedisConnectionDetails(Environment environment) {
      if (!VALKEY.isRunning()) VALKEY.start();
      // 운영처럼 사용자·비밀번호는 spring.data.redis.username·password 설정 값에서(공통 테스트 설정의 연결 정보 빈이 설정 값 경로를 덮으므로
      // 같은 값을 읽어 넘김).
      var username = environment.getRequiredProperty("spring.data.redis.username");
      var password = environment.getRequiredProperty("spring.data.redis.password");
      return new DataRedisConnectionDetails() {
        @Override
        public String getUsername() {
          return username;
        }

        @Override
        public String getPassword() {
          return password;
        }

        @Override
        public Standalone getStandalone() {
          return Standalone.of(VALKEY.getHost(), VALKEY.getMappedPort(6379), 0);
        }
      };
    }
  }

  @LocalServerPort int port;
  @LocalManagementPort int managementPort;
  @Autowired LostArkRequestGate gate;
  @Autowired LeaderLease lease;
  @Autowired StringRedisTemplate redis;
  @Autowired CharacterCache characters;
  private final HttpClient http = HttpClient.newHttpClient();

  private HttpResponse<String> get(int target, String path, String forwardedFor) throws Exception {
    var request = HttpRequest.newBuilder(URI.create("http://localhost:" + target + path)).GET();
    if (forwardedFor != null) request.header("X-Forwarded-For", forwardedFor);
    return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
  }

  /** 확인 전용 사용자로 valkey-cli 실행(앱 연결과 따로). */
  private static String inspect(String... command) throws Exception {
    var args = new ArrayList<String>();
    args.addAll(
        List.of(
            "valkey-cli", "--user", INSPECTOR, "--pass", INSPECTOR_PASSWORD, "--no-auth-warning"));
    args.addAll(List.of(command));
    var result = VALKEY.execInContainer(args.toArray(String[]::new));
    return (result.getStdout() + result.getStderr()).strip();
  }

  /** 앱 사용자가 이 명령을 쓸 수 있는지(ACL DRYRUN, 실행하지 않음). */
  private static String dryRun(String... command) throws Exception {
    var args = new ArrayList<String>(List.of("ACL", "DRYRUN", USER));
    args.addAll(List.of(command));
    return inspect(args.toArray(String[]::new));
  }

  @Test
  @Order(1)
  void 앱_사용자로_연결_게이트_한도_캐시_임대_집합_준비상태가_거부_없이_된다() throws Exception {
    // 앱 컨텍스트가 뜨는 동안(연결 인사 HELLO·AUTH·CLIENT SETINFO, 시작 작업) 거부가 없었다. 위험 명령 확인(KEYS)은 이 테스트 뒤에 돈다.
    assertThat(inspect("ACL", "LOG")).isEmpty();
    var connection = redis.getConnectionFactory().getConnection();
    try {
      assertThat(connection.ping()).isEqualTo("PONG");
    } finally {
      connection.close();
    }
    // 공식 호출 게이트(Lua EVALSHA → 처음은 EVAL: TIME·ZADD·ZCARD·ZREMRANGEBYSCORE·PERSIST·SET·GET).
    gate.acquire();
    gate.release();
    gate.acquire();
    gate.release();
    // 클라이언트 한도(Lua: INCR·PEXPIRE·GET·DECR)와 통계 캐시(SET·GET, TTL): 같은 요청 두 번(두 번째는 EVALSHA·캐시 적중).
    assertThat(get(port, "/api/v1/stats/summary", "203.0.113.70").statusCode()).isEqualTo(200);
    assertThat(get(port, "/api/v1/stats/summary", "203.0.113.70").statusCode()).isEqualTo(200);
    // 대표 실행 임대(Lua: GET·SET·PEXPIRE·DEL).
    assertThat(lease.hold("acl-test", Duration.ofSeconds(30))).isTrue();
    lease.release("acl-test");
    // 집합(인기 검색·상점 공지가 쓰는 SADD·SMEMBERS)과 그 밖의 값 명령(SET NX PX·PTTL·EXISTS·MGET·EXPIRE·DEL).
    redis.opsForSet().add("acl:test:set", "a");
    assertThat(redis.opsForSet().members("acl:test:set")).containsExactly("a");
    assertThat(redis.opsForValue().setIfAbsent("acl:test:nx", "1", Duration.ofSeconds(30)))
        .isTrue();
    assertThat(redis.getExpire("acl:test:nx")).isPositive();
    assertThat(redis.hasKey("acl:test:nx")).isTrue();
    assertThat(redis.opsForValue().multiGet(List.of("acl:test:nx", "acl:test:none")))
        .containsExactly("1", null);
    assertThat(redis.opsForValue().increment("acl:test:count")).isEqualTo(1L);
    assertThat(redis.expire("acl:test:count", Duration.ofSeconds(30))).isTrue();
    redis.delete(List.of("acl:test:set", "acl:test:nx", "acl:test:count"));
    // 준비 상태: Valkey 상태 확인(INFO)까지 UP.
    var readiness = get(managementPort, "/actuator/health/readiness", null);
    assertThat(readiness.statusCode()).as(readiness.body()).isEqualTo(200);
    var health = get(managementPort, "/actuator/health", null);
    assertThat(health.statusCode()).as(health.body()).isEqualTo(200);
    assertThat(health.body()).contains("\"status\":\"UP\"");
    // 그동안 앱 사용자 명령이 하나도 거부되지 않았다(빈 ACL LOG).
    assertThat(inspect("ACL", "LOG")).isEmpty();
  }

  @Test
  @Order(2)
  void 앱이_쓰는_명령은_모두_허용되고_KEYS_SCAN_같은_위험_명령만_막힌다() throws Exception {
    // 배포 설정에서 읽은 규칙이 예상한 모양인지(읽기가 조용히 틀리지 않게).
    assertThat(productionAclRules())
        .containsExactly(
            "user default off",
            "user " + USER + " on >" + PASSWORD + " ~* &* +@all -@dangerous +info");
    // 연결 인사와 Lua 실행 경로.
    for (var command :
        List.of(
            List.of("HELLO", "3"),
            List.of("AUTH", USER, PASSWORD),
            List.of("CLIENT", "SETNAME", "loakraken"),
            List.of("CLIENT", "SETINFO", "LIB-NAME", "Lettuce"),
            List.of("CLIENT", "SETINFO", "LIB-VER", "6"),
            List.of("PING"),
            List.of("INFO"),
            List.of("EVAL", "return 1", "0"),
            List.of("EVALSHA", "e0e1f9fabfc9d4800c877a703b823ac0578ff8db", "0"),
            List.of("SCRIPT", "LOAD", "return 1"),
            // 값·집합·정렬 집합(앱 코드와 Lua 안에서 부르는 것).
            List.of("GET", "k"),
            List.of("SET", "k", "v", "NX", "PX", "1000"),
            List.of("MGET", "k", "j"),
            List.of("DEL", "k"),
            List.of("EXISTS", "k"),
            List.of("INCR", "k"),
            List.of("INCRBY", "k", "10"),
            List.of("DECR", "k"),
            // 해시(시세 거래량 지도: 품목 ID → 거래량).
            List.of("HMGET", "h", "a", "b"),
            List.of("HMSET", "h", "a", "1"),
            List.of("HSET", "h", "a", "1"),
            List.of("EXPIRE", "k", "10"),
            List.of("PEXPIRE", "k", "10"),
            List.of("PERSIST", "k"),
            List.of("TTL", "k"),
            List.of("PTTL", "k"),
            List.of("TIME"),
            List.of("ZADD", "z", "1", "a"),
            List.of("ZCARD", "z"),
            List.of("ZREMRANGEBYSCORE", "z", "0", "1"),
            List.of("SADD", "s", "a"),
            List.of("SMEMBERS", "s"))) {
      assertThat(dryRun(command.toArray(String[]::new)))
          // 실패 메시지에 비밀번호를 남기지 않는다(명령 이름만).
          .as(command.getFirst())
          .isEqualTo("OK");
    }
    // 앱은 KEYS를 쓰지 않는다(위험 분류라 막힘). SCAN은 위험 분류가 아니라 허용되지만 앱 코드에 쓰는 곳이 없다.
    assertThat(dryRun("KEYS", "*")).contains("no permissions");
    assertThat(dryRun("SCAN", "0")).isEqualTo("OK");
    // 관리·위험 명령(데이터 전체 삭제, 설정·접근 규칙 변경, 엿보기, 서버 끄기)은 앱 사용자에게 막혀 있다.
    for (var command :
        List.of(
            List.of("FLUSHALL"),
            List.of("FLUSHDB"),
            List.of("CONFIG", "GET", "*"),
            List.of("CONFIG", "SET", "maxmemory", "1"),
            List.of("ACL", "SETUSER", "x", "on"),
            List.of("ACL", "LIST"),
            List.of("MONITOR"),
            List.of("DEBUG", "SLEEP", "0"),
            List.of("SHUTDOWN"),
            List.of("MIGRATE", "h", "1", "k", "0", "1"),
            List.of("REPLICAOF", "NO", "ONE")))
      assertThat(dryRun(command.toArray(String[]::new)))
          .as(String.join(" ", command))
          .contains("no permissions");
  }

  @Test
  @Order(5)
  void 캐릭터_캐시의_요약_또는_전투정보_스크립트가_앱_사용자로_처음_싣기와_EVALSHA_모두_된다() throws Exception {
    // 스프링 스크립트 실행기가 실제로 보내는 길: 저장소에 스크립트가 없으면 EVALSHA가 NOSCRIPT로 실패하고 EVAL로 실어 보낸다. 다음부터는 EVALSHA만
    // 보낸다.
    var script =
        (RedisScript<?>)
            ReflectionTestUtils.getField(
                org.springframework.aop.support.AopUtils.getTargetClass(characters),
                "SUMMARY_OR_ARMORY");
    assertThat(script).isNotNull();
    String sha = script.getSha1();
    // 앞 테스트(위험 명령 확인)의 거부 기록을 비우고, 스크립트 저장소를 비운다(새 서버와 같음).
    assertThat(inspect("ACL", "LOG", "RESET")).isEqualTo("OK");
    assertThat(inspect("SCRIPT", "FLUSH")).isEqualTo("OK");
    assertThat(inspect("SCRIPT", "EXISTS", sha)).isEqualTo("0");
    assertThat(inspect("CONFIG", "RESETSTAT")).isEqualTo("OK");

    // 두 키가 다 없는 이름: 스크립트가 두 키를 모두 GET한다. 거부되면 저장소 장애 예외(503)가 난다.
    assertThat(characters.findSummaryOrArmory("acl-test-character")).isEmpty();
    // 첫 호출이 EVAL로 실었다(스크립트 저장소에 생김).
    assertThat(inspect("SCRIPT", "EXISTS", sha)).isEqualTo("1");
    assertThat(characters.findSummaryOrArmory("acl-test-character")).isEmpty();

    var stats = inspect("INFO", "commandstats");
    assertThat(calls(stats, "eval")).as(stats).isPositive();
    assertThat(calls(stats, "evalsha")).as(stats).isGreaterThanOrEqualTo(2);
    // 그동안 앱 사용자 명령이 하나도 거부되지 않았다.
    assertThat(inspect("ACL", "LOG")).isEmpty();
  }

  /** INFO commandstats 글에서 명령 하나의 부른 수(없으면 0). */
  private static long calls(String stats, String command) {
    var matcher = Pattern.compile("(?m)^cmdstat_" + command + ":calls=(\\d+)").matcher(stats);
    return matcher.find() ? Long.parseLong(matcher.group(1)) : 0;
  }

  @Test
  @Order(4)
  void 기본_사용자는_꺼져_있어_비밀번호_없이는_아무_명령도_못_쓴다() throws Exception {
    // 운영 규칙의 'user default off': 사용자 없이 붙으면 인증 전 명령이 거부된다.
    var result = VALKEY.execInContainer("valkey-cli", "--no-auth-warning", "PING");
    assertThat(result.getStdout() + result.getStderr()).contains("NOAUTH").doesNotContain("PONG");
    var defaultUser =
        VALKEY.execInContainer(
            "valkey-cli", "--user", "default", "--pass", "", "--no-auth-warning", "PING");
    assertThat(defaultUser.getStdout() + defaultUser.getStderr()).doesNotContain("PONG");
  }

  @Test
  @Order(3)
  void 위험_명령은_앱_사용자에게_막혀_있다() throws Exception {
    // 규칙이 실제로 걸려 있는지(테스트가 아무 규칙 없이 통과하지 않게).
    assertThatThrownBy(() -> redis.keys("*")).rootCause().hasMessageContaining("NOPERM");
    // 거부 기록(ACL LOG)이 실제로 남는지 — 첫 테스트의 '빈 기록' 확인이 그냥 통과하지 않게.
    assertThat(inspect("ACL", "LOG")).contains("keys").contains(USER);
  }
}
