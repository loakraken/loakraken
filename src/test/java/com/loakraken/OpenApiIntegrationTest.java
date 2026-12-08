package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

@Import(TestcontainersConfiguration.class)
// 영수증·젬 가공·치명 계산은 운영에서 꺼질 수 있지만 계약 산출물(openapi-contract)에는 경로·스키마가 있어야 웹이 화면을 만든다(프론트 10-10 02:31).
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "receipt.enabled=true",
      "gem.enabled=true",
      "crit-speed.enabled=true",
      "combat-power-sim.enabled=true",
      "combat-power-sim.gem-ranking.enabled=true",
      "ranking.collectibles.enabled=true",
      "ranking.rosters.enabled=true",
      "ranking.guilds.enabled=true",
      "ranking.guilds.list.enabled=true",
      "ranking.titles.enabled=true",
      "loakraken.features.auction-search=true"
    })
class OpenApiIntegrationTest {
  @LocalServerPort private int port;

  @Test
  void OpenAPI_명세에_서비스_정보와_공통_오류_스키마가_포함된다() throws Exception {
    var response = request("/v3/api-docs");
    assertThat(response.statusCode()).isEqualTo(200);
    var document = JsonMapper.builder().build().readTree(response.body());
    assertThat(document.path("openapi").asText()).startsWith("3.1.");
    assertThat(document.at("/info/title").asText()).isEqualTo("LOAKraken API");
    assertThat(document.at("/components/schemas/ErrorResponse/properties/code").isMissingNode())
        .isFalse();
    assertThat(document.at("/components/schemas/ErrorResponse/properties/data/type").asText())
        .isEqualTo("null");
    assertThat(document.path("paths").has("/test/success")).isFalse();
    assertThat(document.path("paths").has("/actuator/health")).isFalse();
    // 유입 제한(#108): 모든 작업에 429 CLIENT_RATE_LIMITED가 있고, 기존 429 설명은 유지한다.
    for (var path : document.path("paths").properties())
      for (var operation : path.getValue().properties())
        assertThat(operation.getValue().at("/responses/429/description").asText())
            .as(path.getKey() + " " + operation.getKey())
            .contains("CLIENT_RATE_LIMITED");
    assertThat(
            document
                .at("/paths/~1api~1v1~1characters~1search/get/responses/429/description")
                .asText())
        .startsWith("LOST_ARK_RATE_LIMITED");
    // 젬 교체 순위(M49 2단계)는 스위치가 꺼져 있어도 계약 산출물에 경로·응답·스키마가 있어야 웹이 계약을 맞춘다(프론트2 11-22).
    var gemRanking = document.at("/paths/~1api~1v1~1characters~1combat-power~1gem-ranking/post");
    assertThat(gemRanking.isMissingNode()).as("gem-ranking 경로").isFalse();
    assertThat(gemRanking.at("/responses/404/description").asText())
        .contains("CHARACTER_NOT_CACHED");
    assertThat(gemRanking.at("/responses/429/description").asText()).contains("GEM_RANKING_BUSY");
    assertThat(document.at("/components/schemas/GemRankingResponse").isMissingNode()).isFalse();
    ApiContractFixture.write("openapi.json", response.body());
    // 다른 사이트 이름 금지(#261): OpenAPI 설명·예시는 계약 산출물로 웹에 넘어간다.
    SiteNames.assertAbsent(response.body());
    // 공개 계약에는 사이트 언급 자체를 두지 않는다(공개 저장소 규칙, 웹 계약 재수집 대상).
    assertThat(response.body()).as("OpenAPI 전체 사이트 언급").doesNotContain("사이트");
    // 이슈 번호·체크리스트 ID·팀 표기 같은 내부 기록도 공개 설명에 두지 않는다(공개 저장소 규칙).
    var internal =
        java.util.regex.Pattern.compile(
                "(#d+)|#d{2,4}(?![0-9A-Fa-f])|(?<![0-9A-Za-z])[LKNE]d{1,2}(?![0-9A-Za-z])|PM 총괄|PM-백엔드|PM-프론트|계산 검증")
            .matcher(response.body());
    assertThat(internal.find() ? internal.group() : null).as("OpenAPI 내부 기록").isNull();
    assertThat(
            document
                .at("/components/schemas/CharacterLoadoutResponse/properties/gems/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/GemsResponse/type").asText()).isEqualTo("object");
    // 단순 이름이 같은 두 레코드는 스키마를 따로 둔다: 캐릭터 보석 레벨별 개수(level, count)와 통계 아이템 레벨 구간(from, to, count).
    assertThat(
            document.at("/components/schemas/CharacterLevelCountResponse/properties").has("level"))
        .isTrue();
    assertThat(document.at("/components/schemas/LevelCountResponse/properties").has("from"))
        .isTrue();
    // 필수 규칙도 각자 스키마에(이름이 같은 다른 레코드의 규칙이 덮지 않게). 생성 문서는 required를 이름순으로 낸다.
    assertThat(
            document
                .at("/components/schemas/CharacterLevelCountResponse/required")
                .valueStream()
                .map(n -> n.asText())
                .toList())
        .containsExactlyInAnyOrder("level", "count");
    assertThat(
            document
                .at("/components/schemas/LevelCountResponse/required")
                .valueStream()
                .map(n -> n.asText())
                .toList())
        .containsExactlyInAnyOrder("from", "to", "count");
    // 경매장 칸 기간: 저장이 없으면 recordedSince는 null(계약에 null 허용), 나머지는 필수.
    assertThat(
            document
                .at(
                    "/components/schemas/AuctionCellHistoryResponse/properties/recordedSince/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/AuctionCellHistoryResponse/required").toString())
        .contains("ruleVersion", "range", "recordedSince", "storedDays", "days");
    // 보석별 기본 공격력 %(#543): 두 필드 모두 required이고 null을 허용하며, 근거 값은 enum이 아닌 문자열이다(값이 늘 수 있음).
    assertThat(document.at("/components/schemas/GemResponse/required").toString())
        .contains("baseAttackPct", "baseAttackPctSource");
    for (var field : List.of("baseAttackPct", "baseAttackPctSource"))
      assertThat(
              document
                  .at("/components/schemas/GemResponse/properties/" + field + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    assertThat(
            document
                .at("/components/schemas/GemResponse/properties/baseAttackPctSource/anyOf/0/enum")
                .isMissingNode())
        .isTrue();
    assertThat(
            document
                .at("/components/schemas/EquipmentResponse/properties/detail/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/EquipmentDetailResponse/required").toString())
        .contains(
            "parserVersion",
            "refineLevel",
            "quality",
            "itemLevel",
            "tier",
            "arkPassivePoint",
            "effects",
            "stoneEngravings");
    assertThat(
            document
                .at("/components/schemas/EquipmentDetailResponse/properties/quality/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/CharacterResponse/required").toString())
        .contains("characterName", "combatPower", "analysis", "coverage", "siblings");
    assertThat(
            document
                .at("/components/schemas/CharacterResponse/properties/siblings/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(
            document
                .at(
                    "/components/schemas/CharacterObservationCoverageResponse/properties/siblings/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/CharacterLoadoutResponse/required").toString())
        .contains("skills");
    assertThat(document.at("/components/schemas/SkillResponse/required").toString())
        .contains("name", "partBreakLevel", "counter", "tripods", "rune", "gemEffects");
    assertThat(
            document
                .at("/components/schemas/CharacterResponse/properties/skillPoints/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(
            document
                .at("/components/schemas/CharacterObservationCoverageResponse/required")
                .toString())
        .contains("skills", "avatars", "collectibles");
    assertThat(document.at("/components/schemas/CharacterResponse/required").toString())
        .contains("tendencies", "decorations", "honorPoint", "townName", "avatars", "collectibles");
    // 아바타별 성향(#833, v0.3.7부터 운영): 배포된 뒤의 릴리스라 필수 필드로 돌린다(#835). 덧입기 표시(overlay)는 아직 선택 필드.
    assertThat(document.at("/components/schemas/AvatarResponse/required").toString())
        .contains("effects", "tendencies")
        .doesNotContain("overlay");
    // 덧입기 표시(다음 릴리스): true/false/null(모름). api 배포 전까지 선택 필드, enum 아님.
    var overlay = document.at("/components/schemas/AvatarResponse/properties/overlay");
    assertThat(overlay.at("/anyOf").valueStream().map(n -> n.at("/type").asText()).toList())
        .containsExactlyInAnyOrder("boolean", "null");
    assertThat(overlay.toString()).doesNotContain("\"enum\"");
    assertThat(
            document.at("/components/schemas/AvatarResponse/properties/tendencies/type").asText())
        .isEqualTo("array");
    assertThat(document.at("/components/schemas/AvatarTendencyResponse/required").toString())
        .contains("type", "point");
    // 아바타 등급 편집(AVATAR_GRADE, 계약 초안 2026-11-29): 요청 kind에만 새 값, 응답의 kind·grade는 문자열(enum 아님). 새 응답
    // 필드는
    // 배포 순서 때문에 선택 필드.
    assertThat(document.at("/components/schemas/ChangeRequest/properties/kind/enum").toString())
        .contains("AVATAR_GRADE");
    assertThat(document.at("/components/schemas/ChangeRequest/properties/part/type").asText())
        .isEqualTo("string");
    assertThat(document.at("/components/schemas/ChangeRequest/properties/grade/maxLength").asInt())
        .isEqualTo(10);
    assertThat(document.at("/components/schemas/ContributionResponse/properties/kind").toString())
        .doesNotContain("\"enum\"");
    assertThat(document.at("/components/schemas/CharacterResponse/required").toString())
        .doesNotContain("avatarGrades");
    assertThat(document.at("/components/schemas/AvatarGradeResponse/required").toString())
        .contains("part", "grade", "overlay", "onePiece");
    assertThat(document.at("/components/schemas/AvatarGradeResponse/properties/grade").toString())
        .doesNotContain("\"enum\"");
    assertThat(document.at("/components/schemas/CombatPowerOptionsResponse/required").toString())
        .contains("braceletOptions")
        .doesNotContain("avatarParts")
        .doesNotContain("avatarTargetGrades");
    // 자동완성(#372): 필수 필드와 nullable 초상(프론트 10-12 05:32 계약 검증).
    assertThat(document.at("/components/schemas/CharacterSuggestResponse/required").toString())
        .contains("items");
    assertThat(document.at("/components/schemas/CharacterSuggestItemResponse/required").toString())
        .contains("characterName", "serverName", "className", "itemLevel", "characterImage");
    assertThat(
            document
                .at(
                    "/components/schemas/CharacterSuggestItemResponse/properties/characterImage/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    // 원정대 캐릭터별 전투력(L19): 필수와 nullable(기록 없음·쿨다운 없음).
    assertThat(document.at("/components/schemas/RosterCombatPowerResponse/required").toString())
        .contains("items", "missingCount", "refreshAvailableAt");
    assertThat(
            document.at("/components/schemas/RosterCombatPowerRefreshResponse/required").toString())
        .contains("items", "fetched", "remaining", "refreshAvailableAt");
    assertThat(document.at("/components/schemas/RosterCombatPowerItemResponse/required").toString())
        .contains(
            "characterName",
            "serverName",
            "combatPower",
            "combatPowerObservedAt",
            "bestCombatPower");
    for (var field :
        List.of(
            "combatPower", "combatPowerObservedAt", "className", "itemLevel", "bestCombatPower"))
      assertThat(
              document
                  .at(
                      "/components/schemas/RosterCombatPowerItemResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    assertThat(
            document
                .at(
                    "/components/schemas/RosterCombatPowerResponse/properties/refreshAvailableAt/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    // 길드 찾기(M21): guild가 없으면 null인 excludedMatches·matchCount.
    assertThat(document.at("/components/schemas/GuildRankingResponse/required").toString())
        .contains("excludedGuilds", "excludedMatches", "matchCount");
    for (var field : List.of("excludedMatches", "matchCount"))
      assertThat(
              document
                  .at(
                      "/components/schemas/GuildRankingResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    // 쓰지 않던 각인 그림 목록은 없앴다(#836).
    assertThat(document.at("/paths/~1api~1v1~1markets~1engraving-icons").isMissingNode()).isTrue();
    assertThat(document.at("/components/schemas/EngravingIconsResponse").isMissingNode()).isTrue();
    // 인기 길드(M21): 새 경로, 숫자 없이 순위·서버·길드 이름만(모두 필수).
    assertThat(document.at("/paths/~1api~1v1~1guilds~1popular/get").isMissingNode()).isFalse();
    assertThat(document.at("/components/schemas/GuildPopularResponse/required").toString())
        .contains("period", "aggregatedAt", "sampleStatus", "ruleVersion", "items");
    assertThat(document.at("/components/schemas/GuildPopularItemResponse/required").toString())
        .contains("rank", "serverName", "guildName");
    assertThat(document.at("/components/schemas/GuildPopularItemResponse/properties").toString())
        .doesNotContain("views");
    // 랭킹 행 최고 전투력·아크 패시브(L37·K32): 기존 응답에 nullable 필드 추가.
    assertThat(document.at("/components/schemas/StatsRankedCharacterResponse/required").toString())
        .contains("bestCombatPower", "arkPassivePoints", "classEngraving", "estherWeapon");
    for (var field :
        List.of("bestCombatPower", "arkPassivePoints", "classEngraving", "estherWeapon"))
      assertThat(
              document
                  .at(
                      "/components/schemas/StatsRankedCharacterResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    // 딜러 KRAKEN 전투력 멈춤(PM 총괄 11-21 (e)): 경로에 nullable 필드 둘(웹은 배포 전까지 optional).
    for (var field : List.of("combatPowerStopOrder", "combatPowerStopReasonCode"))
      assertThat(
              document
                  .at(
                      "/components/schemas/SpecUpPathResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    // 답이 연마·카르마 단계를 봤는지(프론트 11-21, v0.3.15): 경로·목표 답에 boolean 선택 필드 둘(null 아님, 배포 전까지 required 아님).
    for (var schema : List.of("SpecUpPathResponse", "SpecUpGoalResponse"))
      for (var field : List.of("polishStepsConsidered", "karmaStepsConsidered")) {
        assertThat(document.at("/components/schemas/" + schema + "/required").toString())
            .as(schema + "." + field)
            .doesNotContain(field);
        assertThat(
                document
                    .at("/components/schemas/" + schema + "/properties/" + field + "/type")
                    .asText())
            .as(schema + "." + field)
            .isEqualTo("boolean");
      }
    // 아크 패시브 포인트 카르마 레벨(프론트 #1815 후속): 기존 응답에 nullable 선택 필드 추가(계약에서 required가 아니어서 웹 계약 동기화가
    // 배포 순서와 상관없이 안전, 코드 리뷰 #1023 P3).
    assertThat(document.at("/components/schemas/PassivePointResponse/required").toString())
        .doesNotContain("karmaLevel");
    assertThat(
            document
                .at("/components/schemas/PassivePointResponse/properties/karmaLevel")
                .isMissingNode())
        .isFalse();
    assertThat(
            document
                .at("/components/schemas/PassivePointResponse/properties/karmaLevel/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    // 에스더 무기 안쪽 필드(K32, #449 P3): 둘 다 required이고 못 읽으면 null.
    assertThat(document.at("/components/schemas/StatsEstherWeaponResponse/required").toString())
        .contains("refineLevel", "ellaStage");
    for (var field : List.of("refineLevel", "ellaStage"))
      assertThat(
              document
                  .at(
                      "/components/schemas/StatsEstherWeaponResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    // 스펙업 Δ크라켄 점수(KRAKEN 정렬): 새 필드는 required이고 값이 없을 수 있는 것은 nullable(웹은 배포 전까지 optional).
    for (var field : List.of("krakenScore", "krakenRuleVersion", "krakenSortUnavailableReason"))
      assertThat(
              document
                  .at("/components/schemas/SpecUpResponse/properties/" + field + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    for (var field : List.of("deltaKrakenScore", "krakenScorePer100kGold", "gemType"))
      assertThat(
              document
                  .at("/components/schemas/CandidateResponse/properties/" + field + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    // 줄마다 점수를 매기지 않은 이유(PM 총괄 11-21 (a)): nullable 선택 필드 둘(배포 전까지 required 아님).
    for (var field : List.of("krakenScoreReasonCode", "krakenScoreReason")) {
      assertThat(document.at("/components/schemas/CandidateResponse/required").toString())
          .as(field)
          .doesNotContain(field);
      assertThat(
              document
                  .at("/components/schemas/CandidateResponse/properties/" + field + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    }
    assertThat(document.at("/components/schemas/SpecUpResponse/required").toString())
        .contains("cooldownGemsIncluded");
    // 스펙업 목표 경로(L31): 새 경로, 모든 필드 required, 값이 없을 수 있는 필드만 nullable.
    assertThat(document.at("/paths/~1api~1v1~1characters~1spec-up~1goal/get").isMissingNode())
        .isFalse();
    assertThat(document.at("/components/schemas/SpecUpGoalResponse/required").toString())
        .contains("finalCombatPower", "stopReasonCode", "totalCost", "unpricedSteps", "steps");
    for (var field : List.of("combatPower", "finalCombatPower", "totalCost", "pricesAt"))
      assertThat(
              document
                  .at(
                      "/components/schemas/SpecUpGoalResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    assertThat(document.at("/components/schemas/SpecUpGoalStepResponse/required").toString())
        .contains("change", "deltaCombatPower", "combatPowerAfter", "cost", "cumulativeCost");
    for (var field : List.of("cumulativeCost", "combatPowerPer10kGold", "icon"))
      assertThat(
              document
                  .at(
                      "/components/schemas/SpecUpGoalStepResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    // 스펙업 줄 상세(#544): 새 경로, 모든 필드 required, 해당 없는 칸만 nullable.
    assertThat(
            document
                .at("/paths/~1api~1v1~1characters~1spec-up~1candidates~1{candidateId}/get")
                .isMissingNode())
        .isFalse();
    assertThat(document.at("/components/schemas/SpecUpDetailResponse/required").toString())
        .contains("candidate", "stats", "materials", "goldFee", "market", "refine");
    for (var field :
        List.of(
            "pricesAt",
            "combatPowerBefore",
            "combatPowerAfter",
            "materials",
            "goldFee",
            "market",
            "refine"))
      assertThat(
              document
                  .at(
                      "/components/schemas/SpecUpDetailResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    assertThat(document.at("/components/schemas/SpecUpMaterialResponse/required").toString())
        .contains("itemName", "quantity", "unitPrice", "gold", "priceStatus");
    assertThat(document.at("/components/schemas/SpecUpMarketResponse/required").toString())
        .contains("role", "itemName", "price", "quantity", "observedAt");
    // 팔찌·젬 효율 랭킹(L38·L39): 두 경로가 같은 스키마, 필수와 nullable.
    for (var path : List.of("bracelets", "ark-grid-gems"))
      assertThat(
              document
                  .at("/paths/~1api~1v1~1rankings~1" + path + "/get/responses/200/content")
                  .toString())
          .as(path)
          .contains("ApiResponseStatsEfficiencyRankingResponse");
    assertThat(
            document.at("/components/schemas/StatsEfficiencyRankingResponse/required").toString())
        .contains("meta", "kind", "ruleVersion", "populationNote", "page", "size", "rows");
    assertThat(
            document
                .at("/components/schemas/StatsEfficiencyRankedCharacterResponse/required")
                .toString())
        .contains("rank", "characterName", "valuePercent", "observedAt", "topPercent", "tier");
    for (var field : List.of("position", "topPercent", "tier"))
      assertThat(
              document
                  .at(
                      "/components/schemas/StatsEfficiencyRankedCharacterResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    // 아크 그리드 효율(L29·L39): 캐릭터 응답의 nullable 필드, 필수와 nullable.
    assertThat(
            document
                .at(
                    "/components/schemas/CharacterResponse/properties/arkGridEfficiency/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/CharacterResponse/required").toString())
        .contains("braceletEfficiency", "arkGridEfficiency", "krakenScore");
    // 크라켄 점수(#522): 늘 들어 있는 필드, 닫힌 값은 확정, 요소 코드는 열린 문자열.
    assertThat(
            document
                .at("/components/schemas/CharacterResponse/properties/krakenScore/anyOf")
                .isMissingNode())
        .isTrue();
    assertThat(document.at("/components/schemas/KrakenScoreResponse/required").toString())
        .contains(
            "status", "reasonCode", "reason", "role", "score", "tier", "factors", "ruleVersion");
    assertThat(
            document
                .at("/components/schemas/KrakenScoreResponse/properties/status/enum")
                .toString())
        .contains("OK", "UNSUPPORTED", "DISABLED");
    for (var field : List.of("reasonCode", "reason", "role", "score", "tier", "ruleVersion"))
      assertThat(
              document
                  .at(
                      "/components/schemas/KrakenScoreResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    assertThat(document.at("/components/schemas/KrakenScoreTierResponse/required").toString())
        .contains(
            "code",
            "min",
            "nextCode",
            "nextMin",
            "remaining",
            "remainingRounded",
            "progressPercent");
    for (var field : List.of("nextCode", "nextMin", "remaining", "remainingRounded"))
      assertThat(
              document
                  .at(
                      "/components/schemas/KrakenScoreTierResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    assertThat(
            document
                .at("/components/schemas/KrakenScoreFactorResponse/properties/code/enum")
                .isMissingNode())
        .isTrue();
    assertThat(document.at("/components/schemas/ArkGridEfficiencyResponse/required").toString())
        .contains(
            "percent", "coresPercent", "status", "reasonCode", "reason", "lines", "ruleVersion");
    for (var field : List.of("percent", "coresPercent", "reasonCode"))
      assertThat(
              document
                  .at(
                      "/components/schemas/ArkGridEfficiencyResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    assertThat(document.at("/components/schemas/ArkGridLineEfficiencyResponse/required").toString())
        .contains("slotIndex", "text", "percent", "status", "reasonCode", "reason");
    for (var field : List.of("slotIndex", "percent", "reasonCode", "reason"))
      assertThat(
              document
                  .at(
                      "/components/schemas/ArkGridLineEfficiencyResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    // 악세 경매 검색기(N13): 필수와 nullable.
    assertThat(document.at("/components/schemas/AccessorySearchResponse/required").toString())
        .contains(
            "ruleVersion",
            "totalCount",
            "page",
            "observedAt",
            "cached",
            "complete",
            "scannedPages",
            "nextPage",
            "items");
    assertThat(
            document
                .at("/components/schemas/AccessorySearchResponse/properties/nextPage/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    // 매물 이미지·기본 효과(#524): api는 둘 다 늘 준다(icon은 nullable, baseEffects는 빈 배열).
    assertThat(document.at("/components/schemas/AccessorySearchItemResponse/required").toString())
        .contains("icon", "baseEffects");
    assertThat(
            document
                .at("/components/schemas/AccessorySearchBaseEffectResponse/required")
                .toString())
        .contains("name", "value");
    for (var field :
        List.of(
            "grade",
            "quality",
            "enlightenment",
            "mainStat",
            "mainStatRangePct",
            "tradeAllowCount",
            "buyPrice",
            "bidStartPrice",
            "endDate",
            "icon"))
      assertThat(
              document
                  .at(
                      "/components/schemas/AccessorySearchItemResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    for (var field : List.of("option", "shortName", "value", "level"))
      assertThat(
              document
                  .at(
                      "/components/schemas/AccessorySearchPolishResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    assertThat(
            document
                .at(
                    "/paths/~1api~1v1~1markets~1auctions~1accessories~1search/post/responses/503/description")
                .asText())
        .contains("MARKET_SEARCH_BUSY");
    // 즐겨찾기 묶음 시세 설명의 새 스캔 수는 코드 상한과 같아야 한다.
    assertThat(document.at("/paths/~1api~1v1~1markets~1items~1prices/post/description").asText())
        .contains(
            "요청당 "
                + com.loakraken.market.application.MarketBoardService.MAX_COLD_GROUPS
                + "개까지만 새로 스캔");
    var search = document.at("/paths/~1api~1v1~1characters~1search/get/parameters");
    assertThat(search.toString()).contains("includeSiblings");
    assertThat(document.at("/paths/~1api~1v1~1characters~1history/get/responses").has("503"))
        .isTrue();
    assertThat(document.at("/components/schemas/PointResponse/required").toString())
        .contains("observedAt", "lastConfirmedAt", "itemLevel", "combatPower");
    assertThat(document.at("/components/schemas/CharacterHistoryResponse/required").toString())
        .contains("points", "titles");
    // 칭호 통계 날짜 비교: snapshotDate는 api 배포 전까지 선택 필드, 날짜 목록 경로와 date 쿼리가 있다.
    assertThat(document.at("/components/schemas/TitleEquipResponse/required").toString())
        .contains("titles")
        .doesNotContain("snapshotDate");
    assertThat(
            document
                .at("/components/schemas/TitleEquipResponse/properties/snapshotDate")
                .isMissingNode())
        .isFalse();
    assertThat(document.at("/paths/~1api~1v1~1titles~1equipped~1dates/get").isMissingNode())
        .isFalse();
    assertThat(document.at("/paths/~1api~1v1~1titles~1equipped/get/parameters").toString())
        .contains("\"date\"");
    // 칭호 등급·상위 칭호·획득 조건: api 배포 전까지 선택 필드, 등급은 닫힌 enum이 아닌 문자열(새 등급이 깨지는 변경이 되지 않게).
    var equippedTitle = document.at("/components/schemas/EquippedTitleResponse");
    assertThat(equippedTitle.path("required").toString())
        .contains("sampleReady")
        .doesNotContain("grade", "parentTitle", "condition");
    for (var field : List.of("grade", "parentTitle", "condition"))
      assertThat(equippedTitle.at("/properties/" + field).isMissingNode()).as(field).isFalse();
    assertThat(equippedTitle.at("/properties/grade").toString()).doesNotContain("\"enum\"");
    var siblings = document.at("/paths/~1api~1v1~1characters~1siblings/get");
    assertThat(siblings.path("responses").has("404")).isTrue();
    assertThat(document.at("/components/schemas/CharacterSiblingsResponse/required").toString())
        .contains("characterName", "siblings", "fetchedAt", "refreshAvailableAt");
    for (var schema : java.util.List.of("CharacterResponse", "CharacterSiblingsResponse"))
      assertThat(
              document
                  .at(
                      "/components/schemas/"
                          + schema
                          + "/properties/refreshAvailableAt/anyOf/1/type")
                  .asText())
          .isEqualTo("null");
    assertThat(
            document
                .at("/components/schemas/CharacterObservationCoverageResponse/required")
                .toString())
        .contains("equipment", "engravings", "gems", "cards", "arkPassive", "arkGrid", "siblings");
    assertThat(document.at("/components/schemas/ObservationSectionResponse/required").toString())
        .contains("state", "collections");
    assertThat(document.at("/components/schemas/CharacterAnalysisResponse/required").toString())
        .contains(
            "diagnostics", "equipment", "position", "positionEvidence", "positionRuleVersion");
    assertThat(
            document
                .at(
                    "/components/schemas/CharacterAnalysisResponse/properties/position/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/EquipmentSummaryResponse/required").toString())
        .contains(
            "detailCount",
            "detailUnavailableCount",
            "refineDistribution",
            "averageQuality",
            "arkPassivePoints");
    assertThat(
            document
                .at(
                    "/components/schemas/EquipmentSummaryResponse/properties/averageQuality/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/DiagnosticFindingResponse/required").toString())
        .contains("code", "category", "evidencePath", "observedCount", "message");
    assertThat(
            document.at("/components/schemas/CharacterSnapshotHistoryResponse/required").toString())
        .contains("items", "nextCursor");
    assertThat(
            document
                .at(
                    "/components/schemas/CharacterSnapshotHistoryResponse/properties/nextCursor/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/SnapshotSummaryResponse/required").toString())
        .contains("snapshotId", "fetchedAt", "className", "itemLevel", "combatPower");
    assertThat(
            document
                .at(
                    "/components/schemas/SnapshotSummaryResponse/properties/combatPower/anyOf/1/type")
                .asText())
        .isEqualTo("null");
  }

  @Test
  void Swagger_UI_정적_페이지에_접근한다() throws Exception {
    var response = request("/swagger-ui/index.html");
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(response.body()).contains("Swagger UI");
  }

  @Test
  void 거래소_가격의_출처와_null_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    for (var path : java.util.List.of("/api/v1/markets/items", "/api/v1/markets/trades")) {
      var operation = document.path("paths").path(path).path("get");
      assertThat(operation.isMissingNode()).isFalse();
      assertThat(operation.path("responses").toString())
          .contains("200", "400", "429", "502", "503", "504");
    }
    assertThat(document.at("/components/schemas/MarketPriceResponse/required").toString())
        .contains("source", "observedAt", "windowFrom", "windowTo", "search", "items");
    assertThat(
            document
                .at("/components/schemas/MarketPriceResponse/properties/windowFrom/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(
            document
                .at("/components/schemas/MarketPriceItem/properties/currentMinPrice/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/MarketPriceItem/required").toString())
        .contains("bundleCount", "recentPrice", "yDayAvgPrice", "currentMinPrice");
  }

  @Test
  void 거래소_검색옵션의_필수필드와_하위목록_null을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    var operation = document.path("paths").path("/api/v1/markets/options").path("get");
    assertThat(operation.path("responses").toString()).contains("200", "429", "502", "503", "504");
    assertThat(document.at("/components/schemas/MarketOptionsResponse/required").toString())
        .contains("observedAt", "categories", "itemGrades", "itemTiers", "classes");
    assertThat(
            document
                .at("/components/schemas/MarketCategoryResponse/properties/subs/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/MarketSubcategoryResponse/required").toString())
        .contains("code", "codeName");
  }

  @Test
  void 운영_지표_엔드포인트는_기본으로_공개하지_않는다() throws Exception {
    assertThat(request("/actuator/metrics").statusCode()).isEqualTo(404);
    assertThat(request("/actuator/prometheus").statusCode()).isEqualTo(404);
  }

  @Test
  void 보석_계획의_공식_규칙과_필수_수량_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    var operation = document.path("paths").path("/api/v1/gems/synthesis-plans").path("post");
    assertThat(operation.path("requestBody").path("required").asBoolean()).isTrue();
    assertThat(operation.path("responses").toString()).contains("200", "400", "406", "415", "500");
    assertThat(document.at("/components/schemas/GemSynthesisRequest/required").toString())
        .contains("tier", "baseLevel", "targetLevel", "targetQuantity", "inventory");
    assertThat(document.at("/components/schemas/GemSynthesisResponse/required").toString())
        .contains(
            "ruleVersion",
            "rulesVerifiedOn",
            "sources",
            "status",
            "additionalBaseQuantity",
            "inventory",
            "steps",
            "outcomesPerSynthesis");
    assertThat(document.at("/components/schemas/GemSynthesisStepResponse/required").toString())
        .contains("inputLevel", "outputLevel", "inputQuantity", "outputQuantity");
    assertThat(
            document
                .at("/components/schemas/GemSynthesisRequest/properties/validLevels")
                .isMissingNode())
        .isTrue();
  }

  @Test
  void 치명타_공이속_계산은_관측과_가정_분리와_null_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    var operation = document.path("paths").path("/api/v1/characters/crit-speed").path("post");
    assertThat(operation.path("requestBody").path("required").asBoolean()).isTrue();
    assertThat(operation.path("responses").toString()).contains("200", "400", "404", "415", "429");
    assertThat(document.at("/components/schemas/CritSpeedRequest/required").toString())
        .contains("characterName");
    assertThat(
            document
                .at("/components/schemas/CritSpeedAssumptions/properties/critSynergyCount/maximum")
                .asInt())
        .isEqualTo(3);
    assertThat(document.at("/components/schemas/CritSpeedResponse/required").toString())
        .contains("ruleVersion", "sources", "crit", "speed", "limitations");
    assertThat(document.at("/components/schemas/CritSpeedSourceResponse/required").toString())
        .contains("kind", "category", "axis", "value", "text");
    assertThat(
            document
                .at(
                    "/components/schemas/CritSpeedTargetResponse/properties/requiredCritStat/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/CritSpeedSupersonicResponse/required").toString())
        .contains("optimalSpeed", "requiredSwiftness", "requiredAdditionalSwiftness");
    assertThat(document.at("/components/schemas/CritSpeedSpeedResponse/required").toString())
        .contains("swiftnessPerPercent", "swiftnessTable");
    assertThat(document.at("/components/schemas/CritSpeedSwiftnessRowResponse/required").toString())
        .contains("swiftness", "attack", "move", "supersonicEvolutionDamage", "current", "optimal");
    assertThat(
            document
                .at("/components/schemas/CritSpeedAssumptions/properties/extraAttackSpeed/minimum")
                .asInt())
        .isEqualTo(-100);
    assertThat(document.at("/components/schemas/StatResponse/required").toString())
        .contains("tooltip");
    assertThat(document.at("/components/schemas/PassiveEffectResponse/required").toString())
        .contains("effect");
  }

  @Test
  void 조회수는_일수_검증과_합계_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    var operation = document.path("paths").path("/api/v1/characters/views").path("get");
    assertThat(operation.path("parameters").toString()).contains("characterName", "days");
    assertThat(operation.path("responses").toString()).contains("200", "400", "503");
    assertThat(document.at("/components/schemas/CharacterViewsResponse/required").toString())
        .contains("days", "rangeTotal", "total", "from", "to");
  }

  /** 2부 대비 재련 막기: 웹 계약 사본에 얼려 둔 422 항목과 생성된 명세가 글자까지 같아야 한다. */
  @Test
  void 재련_네_작업의_422는_얼려_둔_계약_항목과_같다() throws Exception {
    var mapper = JsonMapper.builder().build();
    var document = mapper.readTree(request("/v3/api-docs").body());
    var frozen =
        mapper.readTree(
            "{\"description\":\"GAME_UPDATE_UNSUPPORTED: 게임 업데이트로 재련 규칙이 바뀌어 계산하지 않음(2부 대비 스위치가 켜졌을 때만, 기본"
                + " 꺼짐). 숫자를 내지 않는다\",\"content\":{\"application/json\":{\"schema\":{\"$ref\":"
                + "\"#/components/schemas/ErrorResponse\"}}}}");
    for (var path :
        List.of(
            "/api/v1/refining/plans",
            "/api/v1/refining/plans/total",
            "/api/v1/refining/advanced-plans",
            "/api/v1/refining/special-stone-values"))
      assertThat(document.path("paths").path(path).path("post").path("responses").path("422"))
          .as(path)
          .isEqualTo(frozen);
  }

  @Test
  void 아크_그리드_상세는_코어_옵션과_의지력_null_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    assertThat(document.at("/components/schemas/ArkGridResponse/required").toString())
        .contains("willpower");
    assertThat(document.at("/components/schemas/GridSlotResponse/required").toString())
        .contains(
            "coreType",
            "supplyWillpower",
            "usedWillpower",
            "options",
            "activeOptionCount",
            "optionCount");
    assertThat(document.at("/components/schemas/GridEffectResponse/required").toString())
        .contains("value", "percent");
    assertThat(document.at("/components/schemas/GridGemResponse/required").toString())
        .contains("gemPoint", "corePoint", "requiredWillpower", "options");
    assertThat(
            document
                .at("/components/schemas/GridSlotResponse/properties/supplyWillpower/anyOf/1/type")
                .asText())
        .isEqualTo("null");
  }

  @Test
  void 홈_일정과_소식은_nullable_시각과_분류_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    // 일정 보상 상세(F-9, PM-백엔드 #118 P2): rewardGroups 필수, minItemLevel nullable, timed 필수
    for (var schema : List.of("HomeIslandResponse", "HomeTimedResponse", "HomeOtherResponse"))
      assertThat(document.at("/components/schemas/" + schema + "/required").toString())
          .as(schema)
          .contains("rewardGroups");
    assertThat(document.at("/components/schemas/HomeRewardGroupResponse/required").toString())
        .contains("minItemLevel", "rewards");
    assertThat(
            document
                .at(
                    "/components/schemas/HomeRewardGroupResponse/properties/minItemLevel/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/HomeRewardResponse/required").toString())
        .contains("name", "timed");
    assertThat(document.path("paths").path("/api/v1/home/schedule").path("get").isMissingNode())
        .isFalse();
    assertThat(
            document
                .path("paths")
                .path("/api/v1/home/news")
                .path("get")
                .path("parameters")
                .toString())
        .contains("limit", "category");
    assertThat(document.at("/components/schemas/HomeScheduleResponse/required").toString())
        .contains(
            "adventureIslands",
            "fieldBosses",
            "chaosGates",
            "others",
            "goldIslandDays",
            "weekly",
            "coveredFrom");
    assertThat(document.at("/components/schemas/HomeIslandResponse/required").toString())
        .contains("rewardKinds", "nextAt", "startTimes");
    assertThat(
            document
                .at("/components/schemas/HomeIslandResponse/properties/nextAt/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/HomeNoticeResponse/required").toString())
        .contains("maintenanceDate", "maintenanceDateText", "category");
    assertThat(document.at("/components/schemas/HomeEventResponse/required").toString())
        .contains("startAt", "endAt", "rewardAt", "thumbnail");
  }

  /** 장신구 기본 스탯 범위(흡수 #6): api 배포 전까지 칸 자체는 optional·nullable, 안의 값은 항상 있고 %만 null을 허용한다. */
  @Test
  void 장비_상세의_장신구_기본_스탯_범위는_optional_nullable이고_안은_백분율만_null이다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    assertThat(document.at("/components/schemas/EquipmentDetailResponse/required").toString())
        .doesNotContain("accessoryStats");
    assertThat(
            document
                .at(
                    "/components/schemas/EquipmentDetailResponse/properties/accessoryStats/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    var stats = document.at("/components/schemas/AccessoryStatsResponse");
    for (var field :
        List.of("polishStage", "mainStat", "mainStatMin", "mainStatMax", "mainStatRangePct"))
      assertThat(stats.path("required").toString()).as(field).contains(field);
    assertThat(stats.at("/properties/mainStatRangePct/anyOf/1/type").asText()).isEqualTo("null");
    assertThat(stats.at("/properties/mainStat/type").asText()).isEqualTo("integer");
  }

  @Test
  void 시세_보드는_탭_정렬_검증과_null_등락률_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    var board = document.path("paths").path("/api/v1/markets/board").path("get");
    assertThat(board.path("parameters").toString())
        .contains("tab", "sort", "default|high|low|rise|fall|volume");
    // 거래량 칸은 api가 먼저 배포되기 전까지 optional(required 아님)이고 null을 허용한다.
    for (var field : List.of("tradesYesterday", "trades7d", "volumeDate")) {
      assertThat(document.at("/components/schemas/MarketBoardItemResponse/required").toString())
          .doesNotContain(field);
      assertThat(
              document
                  .at(
                      "/components/schemas/MarketBoardItemResponse/properties/"
                          + field
                          + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    }
    assertThat(document.path("paths").path("/api/v1/markets/tabs").path("get").isMissingNode())
        .isFalse();
    assertThat(document.at("/components/schemas/MarketBoardResponse/required").toString())
        .contains("ruleVersion", "changeBasis", "scannedItems", "complete", "items");
    assertThat(document.at("/components/schemas/MarketBoardItemResponse/required").toString())
        .contains("itemId", "changeDay", "changeWeek", "spark7", "historyAvailable");
    assertThat(
            document
                .at("/components/schemas/MarketBoardItemResponse/properties/changeDay/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/MarketTabResponse/required").toString())
        .contains("tab", "label", "categoryCode", "defaultTier");
  }

  @Test
  void 상품_시세_이력은_부분_집계와_null_요약_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    var operation =
        document.path("paths").path("/api/v1/markets/items/{itemId}/history").path("get");
    assertThat(operation.path("responses").toString()).contains("200", "400", "404", "429", "503");
    assertThat(operation.path("parameters").get(0).path("schema").path("maximum").asLong())
        .isEqualTo(999_999_999L);
    assertThat(document.at("/components/schemas/MarketItemHistoryResponse/required").toString())
        .contains("itemId", "observedAt", "baseDate", "variants");
    assertThat(document.at("/components/schemas/MarketDailyStatResponse/required").toString())
        .contains("date", "averagePrice", "tradeCount", "partial");
    assertThat(
            document
                .at(
                    "/components/schemas/MarketItemSummaryResponse/properties/dayChangeRate/anyOf/1/type")
                .asText())
        .isEqualTo("null");
  }

  @Test
  void 재료_단가는_요청_필수값과_미계산_null_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    var operation = document.path("paths").path("/api/v1/markets/material-prices").path("post");
    assertThat(operation.path("requestBody").path("required").asBoolean()).isTrue();
    assertThat(operation.path("responses").toString()).contains("200", "400", "415", "429", "503");
    assertThat(document.at("/components/schemas/MaterialPriceRequest/required").toString())
        .contains("priceBasis", "names");
    assertThat(document.at("/components/schemas/MaterialPriceResponse/required").toString())
        .contains("priceBasis", "items");
    assertThat(document.at("/components/schemas/MaterialPriceItemResponse/required").toString())
        .contains("name", "status", "unitPriceGold", "contentsPerItem", "observedAt");
    assertThat(
            document
                .at(
                    "/components/schemas/MaterialPriceItemResponse/properties/unitPriceGold/anyOf/1/type")
                .asText())
        .isEqualTo("null");
  }

  @Test
  void 재료_견적은_필수_수량과_미계산_null_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    var operation = document.path("paths").path("/api/v1/markets/material-quotes").path("post");
    assertThat(operation.path("requestBody").path("required").asBoolean()).isTrue();
    assertThat(operation.path("responses").toString()).contains("200", "400", "415", "429", "503");
    assertThat(document.at("/components/schemas/MaterialQuoteRequest/required").toString())
        .contains("priceBasis", "items");
    assertThat(document.at("/components/schemas/MaterialQuoteItemRequest/required").toString())
        .contains("itemId", "requiredQuantity", "ownedQuantity", "search");
    assertThat(document.at("/components/schemas/MaterialQuoteResponse/required").toString())
        .contains("ruleVersion", "priceBasis", "complete", "knownCostGold", "totalCostGold");
    assertThat(
            document
                .at(
                    "/components/schemas/MaterialQuoteResponse/properties/totalCostGold/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(
            document
                .at(
                    "/components/schemas/MaterialQuoteLineResponse/properties/purchase/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/MaterialQuoteLineResponse/required").toString())
        .contains("status", "observedAt", "bundleCount", "pricePerBundle", "purchase");
    assertThat(
            document
                .at("/components/schemas/MaterialQuoteRequest/properties/uniqueItemIds")
                .isMissingNode())
        .isTrue();
  }

  @Test
  void 통계_랭킹은_필수필드_null_허용값_계약을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    for (var path :
        new String[] {
          "/api/v1/stats/summary",
          "/api/v1/stats/classes",
          "/api/v1/stats/class-engravings",
          "/api/v1/stats/servers",
          "/api/v1/stats/distribution",
          "/api/v1/stats/snapshots",
          "/api/v1/stats/class-share-trend",
          "/api/v1/rankings",
          "/api/v1/rankings/class-engravings",
          "/api/v1/characters/rank",
          "/api/v1/characters/rank-history"
        })
      assertThat(document.at("/paths/" + path.replace("/", "~1") + "/get").isMissingNode())
          .as(path)
          .isFalse();
    // 캐릭터 순위 기록(v0.3.20): 모르는·처리정지·기록 없음이 같은 빈 답이라 이름·서버를 되돌려 주지 않는다.
    assertThat(document.at("/components/schemas/StatsRankHistoryResponse/required").toString())
        .contains("metric", "days", "points")
        .doesNotContain("characterName", "serverName");
    assertThat(document.at("/components/schemas/StatsRankHistoryPointResponse/required").toString())
        .contains("date", "rankAll", "rankServer", "rankClass");
    assertThat(document.at("/components/schemas/StatsMetaResponse/required").toString())
        .contains("population", "conditions", "sampleStatus", "coverage", "minSample");
    // 일별 스냅숏 읽기(v0.3.20): 어제 비교 필드는 비교하는 보기에서만 있다(필수 아님, null 가능).
    assertThat(document.at("/components/schemas/StatsMetaResponse/required").toString())
        .doesNotContain("previousSnapshotDate");
    assertThat(
            document
                .at(
                    "/components/schemas/StatsMetaResponse/properties/previousSnapshotDate/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(document.at("/components/schemas/StatsRankedCharacterResponse/required").toString())
        .doesNotContain("previousRank");
    assertThat(document.at("/components/schemas/StatsClassShareResponse/required").toString())
        .contains("className", "characters", "dealers", "supports", "share");
    assertThat(
            document
                .at(
                    "/components/schemas/StatsClassShareResponse/properties/characters/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(
            document
                .at("/components/schemas/StatsMetaResponse/properties/sampleStatus/enum")
                .toString())
        .contains("COLLECTING", "READY");
    assertThat(document.at("/components/schemas/StatsSummaryResponse/required").toString())
        .contains("itemLevelMedian", "combatPowerP90", "supportShare", "gemMeanLevel");
    assertThat(
            document
                .at(
                    "/components/schemas/StatsSummaryResponse/properties/combatPowerP90/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(
            document
                .at("/components/schemas/StatsRankedCharacterResponse/properties/tier/anyOf/0/enum")
                .toString())
        .contains("TOP1", "REST");
    assertThat(document.at("/components/schemas/StatsRankEntryResponse/required").toString())
        .contains("metric", "scope", "scopeValue", "rank", "total", "topPercent", "tier");
    assertThat(document.at("/components/schemas/StatsCharacterRankResponse/required").toString())
        .contains("rankVisibility", "included", "entries");
    assertThat(
            document
                .at("/components/schemas/StatsCharacterRankResponse/properties/rankVisibility/enum")
                .toString())
        .contains("VISIBLE", "HIDDEN");
    assertThat(document.at("/components/schemas/StatsClassRowResponse/required").toString())
        .contains("combatPower", "supportShare", "sampleStatus");
  }

  @Test
  void 원정대_카드_기록은_고유_스키마와_필수필드_허용값을_명시한다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    var schemas = document.at("/components/schemas");
    assertThat(schemas.at("/CardCollectionResponse/required").toString())
        .contains("position", "rosterCharacters", "observedCharacters", "elementRecords", "cards");
    assertThat(schemas.at("/CardCollectionResponse/properties/position/anyOf/0/enum").toString())
        .contains("DEALER", "SUPPORT");
    assertThat(schemas.at("/CardCollectionResponse/properties/position/anyOf/1/type").asText())
        .isEqualTo("null");
    assertThat(schemas.at("/CardCollectionElementSlotResponse/properties/element/enum").toString())
        .contains("LIGHT", "FIRE");
    assertThat(schemas.at("/CardCollectionElementSlotResponse/required").toString())
        .contains("element", "setName", "record");
    assertThat(schemas.at("/CardCollectionCardResponse/required").toString())
        .contains("observedAt", "recordedBy", "awakeCount");
    assertThat(schemas.at("/CardCollectionSetEffectResponse/required").toString())
        .contains("pieces", "awakening", "description", "active");
    assertThat(schemas.at("/CardCollectionSetRecordResponse/required").toString())
        .contains("activeAwakening", "recordedBy");
    // 기존 armory 스키마는 그대로다.
    assertThat(schemas.at("/CardResponse/properties/slot").isMissingNode()).isFalse();
    assertThat(schemas.at("/CardResponse/properties/recordedBy").isMissingNode()).isTrue();
  }

  @Test
  void 치명타_피해와_스킬_공격_타입_계약을_명시한다() throws Exception {
    var schemas =
        JsonMapper.builder()
            .build()
            .readTree(request("/v3/api-docs").body())
            .at("/components/schemas");
    assertThat(schemas.at("/CritSpeedCritResponse/required").toString()).contains("damage");
    // 스탯을 읽지 못하면 이유(코드 리뷰 10-25): 추가 필드, 계산했으면 null
    assertThat(
            schemas.at("/CritSpeedCritResponse/properties/unavailableReason/anyOf/1/type").asText())
        .isEqualTo("null");
    assertThat(
            schemas
                .at("/CritSpeedSpeedResponse/properties/unavailableReason/anyOf/1/type")
                .asText())
        .isEqualTo("null");
    assertThat(schemas.at("/CritSpeedCritDamageResponse/required").toString())
        .contains("base", "observed", "total");
    // 스킬별 치명타 적중률(#168): 추가 필드, 모르는 값은 null
    assertThat(schemas.at("/CritSpeedResponse/required").toString()).contains("skills");
    assertThat(schemas.at("/CritSpeedSkillResponse/required").toString())
        .contains("name", "base", "total", "effective", "tripods", "conditional");
    assertThat(schemas.at("/CritSpeedSkillResponse/properties/total/anyOf/1/type").asText())
        .isEqualTo("null");
    assertThat(schemas.at("/CritSpeedSkillTripodResponse/required").toString())
        .contains("name", "value", "text");
    assertThat(schemas.at("/SkillResponse/required").toString()).contains("attackType");
    assertThat(schemas.at("/SkillResponse/properties/attackType/anyOf/0/enum").toString())
        .contains("BACK_ATTACK", "HEAD_ATTACK", "NONE");
  }

  @Test
  void 직업_상세_빌드_통계는_안쪽_항목까지_required이고_없을_수_있는_값만_nullable이다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    assertThat(
            document
                .at("/paths/~1api~1v1~1stats~1classes~1{className}~1builds/get")
                .isMissingNode())
        .isFalse();
    var schemas = document.at("/components/schemas");
    assertThat(schemas.at("/ClassBuildsResponse/required").toString())
        .contains(
            "meta",
            "className",
            "classEngraving",
            "classPopulation",
            "minCell",
            "braceletItemLevelMin",
            "classEngravingStatus",
            "definitions",
            "classEngravings",
            "engravingCombos",
            "engravings",
            "arkPassivePoints",
            "gems",
            "cardSets",
            "topStats",
            "braceletStats");
    assertThat(schemas.at("/ClassBuildsResponse/properties/classEngraving/anyOf/1/type").asText())
        .isEqualTo("null");
    // 2부 대비(PM 총괄 12-08): 새 필드라 배포 순서 동안 선택(required 아님), 문자열 목록.
    assertThat(schemas.at("/ClassBuildsResponse/required").toString())
        .doesNotContain("combatStats");
    assertThat(schemas.at("/ClassBuildsResponse/properties/combatStats/type").asText())
        .isEqualTo("array");
    assertThat(schemas.at("/ClassBuildsResponse/properties/combatStats/items/type").asText())
        .isEqualTo("string");
    assertThat(schemas.at("/ClassBuildNameSection/required").toString()).contains("known", "cells");
    assertThat(schemas.at("/ClassBuildNameCell/required").toString())
        .contains("name", "count", "share");
    assertThat(schemas.at("/ClassBuildComboCell/required").toString())
        .contains("engravings", "count", "share");
    assertThat(schemas.at("/ClassBuildValueCell/required").toString())
        .contains("value", "count", "share");
    assertThat(schemas.at("/ClassBuildArkPassivePoints/required").toString())
        .contains("evolution", "enlightenment", "leap");
    assertThat(schemas.at("/ClassBuildGems/required").toString()).contains("damage", "cooldown");
    assertThat(schemas.at("/ClassBuildCardCell/required").toString())
        .contains("set", "pieces", "awakening", "count", "share");
    assertThat(schemas.at("/ClassBuildCardCell/properties/awakening/anyOf/1/type").asText())
        .isEqualTo("null");
    assertThat(schemas.at("/ClassBuildTopStatSection/required").toString())
        .contains("known", "ties", "cells");
    assertThat(schemas.at("/ClassBuildBraceletSection/required").toString())
        .contains("known", "unread", "hidden", "cells");
    for (var section :
        List.of(
            "ClassBuildNameSection",
            "ClassBuildComboSection",
            "ClassBuildValueSection",
            "ClassBuildCardSection",
            "ClassBuildTopStatSection"))
      assertThat(schemas.at("/" + section + "/required").toString()).as(section).contains("hidden");
    assertThat(schemas.at("/ClassBuildHidden/required").toString()).contains("count", "share");
    // 공통 meta를 여러 응답이 공유해도 조건의 nullable은 한 번만 감싼다.
    assertThat(
            schemas.at("/StatsConditionsResponse/properties/server/anyOf/0/anyOf").isMissingNode())
        .isTrue();
    assertThat(schemas.at("/StatsConditionsResponse/properties/server/anyOf/1/type").asText())
        .isEqualTo("null");
    assertThat(schemas.at("/ClassBuildHidden/properties/share/anyOf/1/type").asText())
        .isEqualTo("null");
    // M26 2단계 4번: 코어·스킬 항목(필드 추가만).
    assertThat(schemas.at("/ClassBuildsResponse/required").toString()).contains("details");
    assertThat(schemas.at("/ClassBuildDetails/required").toString())
        .contains(
            "detailedSamples",
            "coverage",
            "status",
            "arkGridCores",
            "arkGridCoreCombos",
            "skills",
            "skillDetails");
    // 코어 조합(PM 총괄 12-02): 칸의 cores는 6칸 이름 목록(빈 칸 null).
    assertThat(schemas.at("/ClassBuildCoreComboSection/required").toString())
        .contains("known", "hidden", "cells");
    assertThat(schemas.at("/ClassBuildCoreComboCell/required").toString())
        .contains("cores", "count", "share");
    // 빈 칸은 null이라 항목은 문자열 또는 null이다(코드 리뷰 #1283 P2: 웹이 계약으로 응답을 검사함).
    var coreItems = schemas.at("/ClassBuildCoreComboCell/properties/cores/items/anyOf");
    assertThat(coreItems.size()).isEqualTo(2);
    assertThat(coreItems.at("/0/type").asText()).isEqualTo("string");
    assertThat(coreItems.at("/1/type").asText()).isEqualTo("null");
    assertThat(schemas.at("/ClassBuildDetails/properties/coverage/anyOf/1/type").asText())
        .isEqualTo("null");
    assertThat(schemas.at("/ClassBuildCoreSection/required").toString())
        .contains("kind", "position", "known", "hidden", "cells");
    assertThat(schemas.at("/ClassBuildSkillDetail/required").toString())
        .contains("skill", "users", "tripods", "runes");
    assertThat(schemas.at("/ClassBuildTripodCell/required").toString())
        .contains("tier", "name", "count", "share");
  }

  @Test
  void 길드_탭_집계는_안쪽까지_required이고_전투력과_직위만_nullable이다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    assertThat(
            document.at("/paths/~1api~1v1~1guilds~1{serverName}~1{guildName}/get").isMissingNode())
        .isFalse();
    var schemas = document.at("/components/schemas");
    assertThat(schemas.at("/GuildDetailResponse/required").toString())
        .contains(
            "meta",
            "serverName",
            "guildName",
            "summary",
            "classes",
            "itemLevelBins",
            "combatPowerBins",
            "members");
    assertThat(schemas.at("/GuildDetailMeta/required").toString())
        .contains(
            "memberCount",
            "sampleStatus",
            "minMembers",
            "activeDays",
            "aggregatedAt",
            "ruleVersion");
    assertThat(schemas.at("/GuildDetailSummary/required").toString())
        .contains(
            "itemLevelAvg",
            "combatPowerAvg",
            "combatPowerMedian",
            "combatPowerCount",
            "combatPowerAvgTop",
            "combatPowerTopItemLevelMin",
            "combatPowerTopCount",
            "combatPowerTotal");
    for (var field :
        List.of("combatPowerAvg", "combatPowerMedian", "combatPowerAvgTop", "combatPowerTotal"))
      assertThat(schemas.at("/GuildDetailSummary/properties/" + field + "/anyOf/1/type").asText())
          .as(field)
          .isEqualTo("null");
    assertThat(schemas.at("/GuildMemberResponse/required").toString())
        .contains(
            "characterName",
            "className",
            "itemLevel",
            "combatPower",
            "guildMemberGrade",
            "observedAt");
    for (var field : List.of("combatPower", "guildMemberGrade"))
      assertThat(schemas.at("/GuildMemberResponse/properties/" + field + "/anyOf/1/type").asText())
          .as(field)
          .isEqualTo("null");
    // 직위는 enum이 아닌 문자열이다(값이 늘어도 깨지지 않게).
    assertThat(
            schemas
                .at("/GuildMemberResponse/properties/guildMemberGrade/anyOf/0/enum")
                .isMissingNode())
        .isTrue();
    assertThat(schemas.at("/GuildMemberResponse/properties/guildMemberGrade/anyOf/0/type").asText())
        .isEqualTo("string");
    assertThat(schemas.at("/GuildClassCount/required").toString())
        .contains("className", "count", "share");
    assertThat(schemas.at("/GuildBin/required").toString()).contains("from", "count");
  }

  @Test
  void 최고_전투력_통계는_required이고_작은_칸에서_숨기는_값만_nullable이다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    assertThat(document.at("/paths/~1api~1v1~1stats~1best-combat-power/get").isMissingNode())
        .isFalse();
    var schemas = document.at("/components/schemas");
    assertThat(schemas.at("/StatsBestCombatPowerResponse/required").toString())
        .contains("meta", "overall", "classes");
    assertThat(schemas.at("/StatsBestCombatPowerClassResponse/required").toString())
        .contains("className", "value");
    assertThat(schemas.at("/StatsBestCombatPowerRowResponse/required").toString())
        .contains("count", "mean", "max", "percentiles", "sampleStatus");
    for (var field : List.of("mean", "max", "percentiles"))
      assertThat(
              schemas
                  .at("/StatsBestCombatPowerRowResponse/properties/" + field + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
  }

  @Test
  void 전투정보실_페이지_정보는_required이고_읽지_못한_값만_nullable이며_트라이포드와_스킬_코드는_없다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    assertThat(document.at("/paths/~1api~1v1~1characters~1armory-page/get").isMissingNode())
        .isFalse();
    var schemas = document.at("/components/schemas");
    assertThat(schemas.at("/CharacterArmoryPageResponse/required").toString())
        .contains("characterName", "enabled", "source", "fetchedAt", "lifeSkills");
    for (var field : List.of("source", "fetchedAt", "lifeSkills"))
      assertThat(
              schemas
                  .at("/CharacterArmoryPageResponse/properties/" + field + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    assertThat(schemas.at("/CharacterArmoryPageResponse/properties/skills").isMissingNode())
        .isTrue();
    assertThat(schemas.at("/CharacterArmoryPageResponse/properties/skillCode").isMissingNode())
        .isTrue();
    assertThat(schemas.at("/LifeSkillResponse/required").toString()).contains("name", "level");
    assertThat(schemas.at("/LifeSkillResponse/properties/level/anyOf/1/type").asText())
        .isEqualTo("null");
    // 스킬 코드(#532)는 따로 부르는 경로다.
    assertThat(
            document
                .at("/paths/~1api~1v1~1characters~1armory-page~1skill-code/get")
                .isMissingNode())
        .isFalse();
    assertThat(schemas.at("/CharacterSkillCodeResponse/required").toString())
        .contains("characterName", "enabled", "fetchedAt", "skillCode");
    for (var field : List.of("fetchedAt", "skillCode"))
      assertThat(
              schemas
                  .at("/CharacterSkillCodeResponse/properties/" + field + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
  }

  @Test
  void 캐릭터_순위의_다음_티어_필드는_required이고_nullable이며_새_티어_값은_없다() throws Exception {
    var schemas =
        JsonMapper.builder()
            .build()
            .readTree(request("/v3/api-docs").body())
            .at("/components/schemas");
    assertThat(schemas.at("/StatsRankEntryResponse/required").toString())
        .contains("tier", "nextTier", "nextTierValue", "nextTierGap");
    for (var field : List.of("nextTier", "nextTierValue", "nextTierGap"))
      assertThat(
              schemas.at("/StatsRankEntryResponse/properties/" + field + "/anyOf/1/type").asText())
          .as(field)
          .isEqualTo("null");
    // 다음 티어는 기존 티어 값 중 하나(REST 제외)라 새 값이 없다.
    assertThat(schemas.at("/StatsRankEntryResponse/properties/nextTier/anyOf/0/enum").toString())
        .isEqualTo("[\"TOP1\",\"TOP5\",\"TOP10\",\"TOP25\",\"TOP50\"]");
  }

  @Test
  void 분_단위_시세는_안쪽까지_required이고_없을_수_있는_값만_nullable이다() throws Exception {
    var document = JsonMapper.builder().build().readTree(request("/v3/api-docs").body());
    assertThat(
            document.at("/paths/~1api~1v1~1markets~1items~1{itemId}~1minutes/get").isMissingNode())
        .isFalse();
    var schemas = document.at("/components/schemas");
    assertThat(schemas.at("/MarketMinuteChartResponse/required").toString())
        .contains(
            "itemId", "itemName", "intervalSeconds", "sampleEverySeconds", "from", "to", "points");
    for (var field : List.of("itemName", "sampleEverySeconds"))
      assertThat(
              schemas
                  .at("/MarketMinuteChartResponse/properties/" + field + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
    assertThat(schemas.at("/MarketMinutePointResponse/required").toString())
        .contains("minute", "currentMinPrice", "recentPrice");
    for (var field : List.of("currentMinPrice", "recentPrice"))
      assertThat(
              schemas
                  .at("/MarketMinutePointResponse/properties/" + field + "/anyOf/1/type")
                  .asText())
          .as(field)
          .isEqualTo("null");
  }

  private HttpResponse<String> request(String path) throws Exception {
    try (var client = HttpClient.newHttpClient()) {
      return client.send(
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
    }
  }
}
