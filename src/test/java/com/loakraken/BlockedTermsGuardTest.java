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
 * 공개 저장소 규칙(2026-10-12, #535): git이 추적하는 모든 파일(코드·리소스·표본·문서·설정, JSON의 출처 값 포함)에 금지 이름과 간접 표현이 없다.
 * 이름 목록은 {@link SiteNames}가 저장소 밖에서 읽고, 없으면(포크 PR 등) 이름 검사만 건너뛰고 간접 표현은 늘 검사한다. 실패해도 일치한 파일·줄 번호와
 * 목록 번호만 보이고 이름은 출력하지 않는다(CI 로그가 공개라서).
 *
 * <p>예외: 이미 적용된 Flyway 마이그레이션(바꾸면 체크섬이 달라진다), 목록을 다루는 {@link SiteNames}와 이 검사 자체, 오픈소스 라이선스가 저작자
 * 표시를 요구하는 NOTICE와 MIT 라이선스 사본.
 */
class BlockedTermsGuardTest {
  private static final List<String> EXCLUDED =
      List.of(
          "NOTICE",
          "src/main/resources/refining/THIRD-PARTY-LICENSE-",
          "src/main/resources/db/migration/",
          "src/test/java/com/loakraken/SiteNames.java",
          "src/test/java/com/loakraken/BlockedTermsGuardTest.java");

  /**
   * 이름 목록에 있어야 하는 이름 수(숫자만 공개). 로컬 목록에 이름을 더하면 이 수와 CI 비밀값 {@code BLOCKED_TERMS}도 같이 고친다. CI 비밀값이
   * 로컬보다 오래돼 테스트 주석의 이름을 놓친 일(#576) 뒤로, 목록이 이보다 적으면 실패한다.
   */
  static final int EXPECTED_NAMES = 38;

  @Test
  void 이름_목록은_비거나_모자라지_않다() {
    // 이름은 출력하지 않고 개수만 보인다(CI 로그가 공개라서).
    System.out.println(
        "금지 이름 " + SiteNames.BLOCKED.size() + "개를 읽었습니다(기대 " + EXPECTED_NAMES + "개)");
    if (SiteNames.BLOCKED.isEmpty()) {
      // 저장소 안 PR·push에서는 CI가 BLOCKED_TERMS_REQUIRED=true를 준다. 포크 PR(비밀값 없음)과 목록 파일이 없는 로컬만 건너뛴다.
      assertThat(System.getenv("BLOCKED_TERMS_REQUIRED"))
          .as("이 실행에는 금지 이름 목록(BLOCKED_TERMS)이 있어야 합니다")
          .isNotEqualTo("true");
      return;
    }
    // Windows PowerShell 5.1로 파이프해 넣으면 한글이 '?'로 바뀌고 줄이 합쳐진다 — 그런 이름은 아무것도 못 잡는다(#576).
    var broken = new ArrayList<Integer>();
    for (int i = 0; i < SiteNames.BLOCKED.size(); i++)
      if (SiteNames.BLOCKED.get(i).matches(".*[?\\uFFFD].*")) broken.add(i);
    assertThat(broken).as("인코딩이 깨진 금지 이름(목록 번호) — 목록을 UTF-8 그대로 다시 넣어야 합니다").isEmpty();
    assertThat(SiteNames.BLOCKED.size())
        .as("금지 이름 목록이 기대보다 적습니다 — CI 비밀값이나 로컬 목록이 오래됐거나 줄이 합쳐졌는지 확인")
        .isGreaterThanOrEqualTo(EXPECTED_NAMES);
  }

  @Test
  void 목록은_CRLF와_BOM과_분류_표시를_떼고_읽는다() {
    var text = "\uFEFFsite: alpha\r\ncharacter: 가나다\r\n# 주석\r\n\r\n  beta  \n";
    assertThat(SiteNames.parse(text)).containsExactly("alpha", "가나다", "beta");
  }

  @Test
  void 추적하는_모든_파일에_금지_이름과_간접_표현이_없다() throws Exception {
    var hits = scan(patterns());
    assertThat(hits).as("금지 표현이 있는 위치(이름은 출력하지 않음)").isEmpty();
  }

  @Test
  void 내부_문서_이름을_가리키는_표현을_잡고_스킬_이름은_잡지_않는다() {
    assertThat(INTERNAL_DOC.matcher(" * 랭킹(#301, 볼트 「설계 초안」 v1)").find()).isTrue();
    assertThat(INTERNAL_DOC.matcher("측정 방법은 볼트 검증 기록").find()).isTrue();
    assertThat(INTERNAL_DOC.matcher(j("(볼트 4", "0 레퍼", "런스/값.md)")).find()).isTrue();
    // 앞말 없이 문서 이름만 남은 경우도 잡는다. 공식 가이드 이름은 잡지 않는다.
    assertThat(INTERNAL_DOC.matcher(" * <p>「치명 규칙 재대조」).").find()).isTrue();
    assertThat(INTERNAL_DOC.matcher("공식 아이템 사전 「재련 정보」").find()).isFalse();
    assertThat(INTERNAL_DOC.matcher("\"name\": \"라이트닝 볼트\"").find()).isFalse();
    // 볼트 위키 링크·폴더 이름·경로(PM 총괄 11-29: 웹에서 10건). 표본은 조각을 이어 만든다 — 이 파일은 검사에서 빠지므로 실제 이름이 그대로 남지
    // 않게(코드 리뷰 #1152). 셸 [[ … ]]·[[:space:]]·JSON 숫자 배열·시각(10 PM)은 잡지 않는다.
    // 표본 제목은 지어낸 것(실제 내부 문서 제목을 남기지 않게, 보안 #1152).
    assertThat(INTERNAL_DOC.matcher(j("요구(", "[", "[예시 문서 제목]", "])")).find()).isTrue();
    // 주석이 줄을 넘겨 닫는 링크(여는 쪽만 이 줄에 있음)도 잡는다.
    assertThat(INTERNAL_DOC.matcher(j(" * 판정은 ", "[", "[예시 문서")).find()).isTrue();
    assertThat(INTERNAL_DOC.matcher(j("기록은 3", "0 P", "M/점검에")).find()).isTrue();
    assertThat(INTERNAL_DOC.matcher(j("(7", "0 계산 ", "검증 참고)")).find()).isTrue();
    assertThat(INTERNAL_DOC.matcher(j("8", "0 배포", "·운영 문서")).find()).isTrue();
    assertThat(INTERNAL_DOC.matcher(j("4", "0 레퍼", "런스")).find()).isTrue();
    assertThat(INTERNAL_DOC.matcher(j("Docu", "ments/LOAK", "raken/x.md")).find()).isTrue();
    assertThat(INTERNAL_DOC.matcher(j("Docu", "ments\\LOAK", "raken")).find()).isTrue();
    assertThat(INTERNAL_DOC.matcher("[[ -f stack.env ]] || fail").find()).isFalse();
    assertThat(INTERNAL_DOC.matcher("sed '/^[[:space:]]*$/d'").find()).isFalse();
    assertThat(INTERNAL_DOC.matcher("\"rates\": [[0.1, 0.2]]").find()).isFalse();
    assertThat(INTERNAL_DOC.matcher("표본 30 미만이면").find()).isFalse();
    assertThat(INTERNAL_DOC.matcher("배포는 10 PM KST").find()).isFalse();
  }

  /** 조각을 이어 표본을 만든다(이 파일에 실제 폴더 이름·경로가 그대로 남지 않게). */
  private static String j(String... parts) {
    return String.join("", parts);
  }

  @Test
  void 검사는_JSON_출처_값도_본다() {
    // 예전에는 source·…Source 값을 건너뛰어 출처 문구에 남은 표현을 놓쳤다(#535).
    var json = "{\"source\": \"" + SiteNames.INDIRECT.get(0) + " 대조\"}";
    assertThat(matches(json, patterns())).isNotEmpty();
    assertThat(matches("{\"source\": \"비교 기준 A 대조\"}", patterns())).isEmpty();
  }

  /**
   * 내부 문서(볼트) 이름·경로를 가리키는 표현(#587): 문서 이름, 위키 링크(여는 [[ 다음이 글자 — 주석이 줄을 넘겨 닫아도 잡는다), 볼트 폴더 이름(번호 +
   * 팀·분류, PM은 폴더 모양 '/'까지), 볼트 경로. 이름은 대괄호로 끊어 적는다(이 파일에 폴더 이름이 그대로 남지 않게). 스킬 이름 '라이트닝 볼트'나 공식 가이드
   * 이름 같은 말은 잡지 않는다.
   */
  static final Pattern INTERNAL_DOC =
      Pattern.compile(
          "볼트 [「0-9]|볼트 검증|「[^」]*(재대조|설계|초안|검증 기록|검증 준비|교차 확인)[^」]*」"
              + "|\\[\\[[가-힣A-Za-z]"
              + "|\\b[1-9]0 P[M]/|\\b[1-9]0 (계[산] 검증|배[포]·운영|레[퍼]런스|점[검]|전[달]함)"
              + "|Docu[m]ents[/\\\\]LOA[K]raken|전[달]함/");

  /** 간접 표현·내부 문서 표현은 늘, 이름은 목록이 있을 때만. 번호는 실패 메시지용. */
  private static List<Pattern> patterns() {
    var patterns = new ArrayList<Pattern>();
    for (var phrase : SiteNames.INDIRECT) patterns.add(Pattern.compile(Pattern.quote(phrase)));
    patterns.add(INTERNAL_DOC);
    for (var name : SiteNames.BLOCKED) patterns.add(SiteNames.pattern(name));
    return patterns;
  }

  private static List<String> scan(List<Pattern> patterns) throws Exception {
    var hits = new ArrayList<String>();
    for (var file : trackedFiles()) {
      if (EXCLUDED.stream().anyMatch(file::startsWith)
          || !Files.isRegularFile(Path.of(file))
          || binary(file)) continue;
      var lines = Files.readString(Path.of(file), StandardCharsets.UTF_8).split("\\R", -1);
      for (int i = 0; i < lines.length; i++)
        for (var index : matches(lines[i], patterns)) hits.add(file + ":" + (i + 1) + " #" + index);
    }
    return hits;
  }

  private static List<Integer> matches(String line, List<Pattern> patterns) {
    var found = new ArrayList<Integer>();
    for (int i = 0; i < patterns.size(); i++)
      if (patterns.get(i).matcher(line).find()) found.add(i);
    return found;
  }

  private static boolean binary(String file) {
    return file.matches("(?i).*\\.(png|jpe?g|gif|ico|jar|woff2?|ttf|pdf|zip)$");
  }

  private static List<String> trackedFiles() throws IOException, InterruptedException {
    // 한글 경로가 \354… 같은 따옴표 꼴로 나오지 않게 한다.
    var process =
        new ProcessBuilder("git", "-c", "core.quotepath=off", "ls-files")
            .redirectErrorStream(true)
            .start();
    var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(process.waitFor()).as("git ls-files").isZero();
    return output.lines().filter(line -> !line.isBlank()).toList();
  }
}
