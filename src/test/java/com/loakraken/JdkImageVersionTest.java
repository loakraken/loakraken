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

/**
 * CVE-2026-114938(Base64 디코드 내장 최적화)은 Temurin 25.0.5.1+2에서 고쳐졌다(#1011). 끄는 플래그를 뺐으므로 이미지의 두 FROM 줄은
 * 이 빌드보다 낮아지면 안 된다. 버전이 없는 태그(latest, 25 같은 주 버전만)도 무엇이 들어올지 몰라 거절한다.
 */
class JdkImageVersionTest {
  /** 고친 빌드: 25.0.5.1+2. */
  static final int[] FIXED = {25, 0, 5, 1};

  static final int FIXED_BUILD = 2;

  /**
   * Docker는 지시어(FROM·AS)의 대소문자를 가리지 않는다. 다이제스트(@sha256)를 붙이면 Docker는 태그가 아니라 다이제스트의 이미지를 쓰므로, 그
   * 다이제스트가 고친 빌드인지 확인할 목록을 두기 전까지는 다이제스트가 붙은 줄을 거절한다.
   */
  private static final Pattern FROM =
      Pattern.compile(
          "(?i:FROM)\\s+eclipse-temurin:(\\d+(?:\\.\\d+)*)_(\\d+)-(jdk|jre)[-\\w.]*"
              + "(?:\\s+(?i:AS)\\s+\\S+)?");

  /** 줄 머리의 FROM 지시어(대소문자 무관). */
  private static final Pattern FROM_LINE = Pattern.compile("(?i)^FROM\\s");

  /** FROM 줄이 고친 빌드 이상의 Temurin jdk/jre 이미지인지. 버전·빌드 번호가 없거나 낮거나 다이제스트가 붙으면 false. */
  static boolean fixed(String fromLine) {
    var matcher = FROM.matcher(fromLine.strip());
    if (!matcher.matches()) return false;
    var parts = matcher.group(1).split("\\.");
    for (int i = 0; i < Math.max(parts.length, FIXED.length); i++) {
      int have = i < parts.length ? Integer.parseInt(parts[i]) : 0;
      int need = i < FIXED.length ? FIXED[i] : 0;
      if (have != need) return have > need;
    }
    return Integer.parseInt(matcher.group(2)) >= FIXED_BUILD;
  }

  /** 대소문자와 상관없이 FROM으로 시작하는 줄(소문자 from으로 더한 단계도 실행 이미지가 될 수 있다). */
  static List<String> fromLines(List<String> lines) {
    return lines.stream().map(String::strip).filter(FROM_LINE.asPredicate()).toList();
  }

  private static List<String> fromLines() throws IOException {
    return fromLines(Files.readAllLines(Path.of("Dockerfile"), StandardCharsets.UTF_8));
  }

  @Test
  void 이미지의_두_FROM_줄은_고친_Temurin_빌드_이상이다() throws IOException {
    var lines = fromLines();
    // 빌드(jdk)와 실행(jre) 두 단계.
    assertThat(lines).hasSize(2).allMatch(JdkImageVersionTest::fixed);
    assertThat(lines.get(0)).contains("-jdk");
    assertThat(lines.get(1)).contains("-jre");
  }

  @Test
  void 낮은_빌드와_버전_없는_태그는_거절한다() {
    assertThat(fixed("FROM eclipse-temurin:25.0.5.1_2-jre-noble")).isTrue();
    assertThat(fixed("FROM eclipse-temurin:25.0.5.1_2-jdk-noble AS build")).isTrue();
    assertThat(fixed("FROM eclipse-temurin:25.0.5.1_3-jre-noble")).isTrue();
    assertThat(fixed("FROM eclipse-temurin:25.0.6_4-jre-noble")).isTrue();
    assertThat(fixed("FROM eclipse-temurin:26_10-jre-noble")).isTrue();
    assertThat(fixed("from eclipse-temurin:25.0.5.1_2-jdk-noble as build")).isTrue();
    assertThat(fixed("from eclipse-temurin:25.0.4_7-jre-noble")).isFalse();
    // 고치기 전 빌드: 25.0.5.1+1, 25.0.5+8.
    assertThat(fixed("FROM eclipse-temurin:25.0.5.1_1-jre-noble")).isFalse();
    assertThat(fixed("FROM eclipse-temurin:25.0.5_8-jre-noble")).isFalse();
    assertThat(fixed("FROM eclipse-temurin:25.0.4_7-jdk-noble AS build")).isFalse();
    // 버전이 없거나 빌드 번호가 없는 태그, 다른 이미지.
    assertThat(fixed("FROM eclipse-temurin:latest")).isFalse();
    assertThat(fixed("FROM eclipse-temurin:25-jre-noble")).isFalse();
    assertThat(fixed("FROM eclipse-temurin:25.0.5.1-jre-noble")).isFalse();
    assertThat(fixed("FROM eclipse-temurin@sha256:" + "a".repeat(64))).isFalse();
    assertThat(fixed("FROM openjdk:26-jre")).isFalse();
    // 실행 이미지를 줄 밖에서 정하는 꼴(빌드 인자, 플랫폼 옵션, 다음 줄로 이어 쓰기)은 버전을 읽을 수 없어 거절한다.
    assertThat(fixed("FROM eclipse-temurin:${JDK_TAG}")).isFalse();
    assertThat(fixed("FROM --platform=linux/amd64 eclipse-temurin:25.0.5.1_2-jre-noble")).isFalse();
    assertThat(fixed("FROM \\")).isFalse();
  }

  @Test
  void 다이제스트가_붙은_줄은_고친_태그라도_거절한다() {
    // 다이제스트가 붙으면 Docker는 태그가 아니라 다이제스트의 이미지를 쓴다. 그 다이제스트가 고친 빌드인지 확인할 목록이 생기기 전까지 거절한다.
    assertThat(fixed("FROM eclipse-temurin:25.0.5.1_2-jre-noble@sha256:" + "a".repeat(64)))
        .isFalse();
    assertThat(
            fixed(
                "FROM eclipse-temurin:25.0.5.1_2-jdk-noble@sha256:" + "a".repeat(64) + " AS build"))
        .isFalse();
  }

  @Test
  void 소문자_from으로_더한_단계도_FROM_줄로_센다() {
    var lines =
        fromLines(
            List.of(
                "# syntax=docker/dockerfile:1",
                "FROM eclipse-temurin:25.0.5.1_2-jdk-noble AS build",
                "RUN ./gradlew bootJar",
                "FROM eclipse-temurin:25.0.5.1_2-jre-noble",
                "  from eclipse-temurin:25.0.4_7-jre-noble",
                "COPY --from=build /app.jar /app.jar",
                "Froma not-a-stage"));
    // 셋째 단계(옛 이미지)가 실행 이미지가 되므로 두 줄 검사와 버전 검사 모두에 걸려야 한다.
    assertThat(lines).hasSize(3);
    assertThat(lines.get(2)).isEqualTo("from eclipse-temurin:25.0.4_7-jre-noble");
    assertThat(lines).noneMatch(line -> line.startsWith("COPY"));
    assertThat(fixed(lines.get(2))).isFalse();
  }

  @Test
  void 끄는_플래그는_이미지와_배포_설정_어디에도_없고_AVX도_낮추지_않는다() throws IOException {
    var files =
        new ArrayList<>(List.of(Path.of("Dockerfile"), Path.of("deploy/compose.prod.yaml")));
    try (var listed = Files.list(Path.of("deploy"))) {
      listed
          .filter(f -> f.getFileName().toString().matches("stack\\..+\\.env\\.example"))
          .forEach(files::add);
    }
    for (var file : files)
      // 반쯤 뺀 상태(한 줄에만 남음)를 막고, AVX 전체를 낮추는 -XX:UseAVX=2는 쓰지 않는다(성능 비용, 결정 11-20).
      assertThat(Files.readString(file, StandardCharsets.UTF_8))
          .as(file.toString())
          .doesNotContain("UseBASE64Intrinsics")
          .doesNotContain("UseAVX");
  }
}
