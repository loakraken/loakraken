package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.CombatPowerSimulationService;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import com.loakraken.character.infrastructure.ArmoryRawFixtures;
import com.loakraken.market.application.MarketAuctionService;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 시뮬레이터 아바타 등급 편집(AVATAR_GRADE, 계약 초안 2026-11-29, 계산 검증 명세 §2·§4a PASS).
 * 부위(WEAPON·HEAD·TOP·BOTTOM·ALL)를 LEGENDARY 2%·HERO 1%·NONE 0%로 바꾸면 mS(1 + 펫 1% + 적용 중인 아바타 %)가
 * 바뀌고, 재련 모델의 S 항이 S·mS'/mS가 된다: 비 = (R·√(mS'/mS) + F)/(R + F). 기준 원문 l01 딜러(네 부위 안쪽 2%·겉 1%, 부위마다
 * 큰 값 → mS 1.09). 공식 호출 0.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"combat-power-sim.enabled=true", "combat-power-sim.avatar-grade.enabled=true"})
class SimulateAvatarGradeIntegrationTest {
  private static final String SERVER = "아바타등급서버";
  private static final String DEALER = "아바타등급딜러";
  private static final MathContext MATH = MathContext.DECIMAL64;
  private static final String TOP = "상의 아바타";
  private static final String BOTTOM = "하의 아바타";
  private static final String OVERLAY_MARKER = "아래 능력들이 적용되지 않는 상태입니다.(덧입기 슬롯에 착용 중)";

  @LocalServerPort int port;
  @Autowired JdbcClient jdbc;
  @Autowired StringRedisTemplate redis;
  @MockitoBean CharacterDetailsPort detailsPort;
  @MockitoBean MarketAuctionService auctions;
  @Autowired CombatPowerSimulationService simulator;

  private final JsonMapper mapper = new JsonMapper();

  @BeforeEach
  @AfterEach
  void 정리() {
    jdbc.sql("DELETE FROM characters WHERE server_name = :s").param("s", SERVER).update();
    var keys = redis.keys("*아바타등급*");
    if (keys != null && !keys.isEmpty()) redis.delete(keys);
  }

  @Test
  void 부위_등급을_바꾸면_주스탯_배수_비율의_제곱근으로_전투력이_바뀐다() throws Exception {
    search(raw(avatars -> {}));
    // 네 부위 2% → 1%: mS 1.09 → 1.05. 상의만 영웅: 1.08, 상의 없음: 1.07(사용자 표본과 같은 편집).
    assertAvatarEdit("[" + avatar("ALL", "HERO") + "]", "1.05", "아바타 전체", "합계 8%", "영웅 4%");
    assertAvatarEdit("[" + avatar("TOP", "HERO") + "]", "1.08", TOP, "2%", "영웅 1%");
    assertAvatarEdit("[" + avatar("TOP", "NONE") + "]", "1.07", TOP, "2%", "없음");
    // 지금과 같은 등급은 Δ 0.
    var same = data(simulate("[" + avatar("WEAPON", "LEGENDARY") + "]"));
    assertThat(same.path("delta").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);
    assertThat(same.at("/contributions/0/status").asString()).isEqualTo("OK");
    // 부위를 하나씩 바꾼 합 = 전체 바꾸기.
    var each =
        data(
            simulate(
                "["
                    + avatar("WEAPON", "HERO")
                    + ","
                    + avatar("HEAD", "HERO")
                    + ","
                    + avatar("TOP", "HERO")
                    + ","
                    + avatar("BOTTOM", "HERO")
                    + "]"));
    var all = data(simulate("[" + avatar("ALL", "HERO") + "]"));
    assertThat(each.path("after").decimalValue())
        .isEqualByComparingTo(all.path("after").decimalValue());
  }

  @Test
  void 무기_재련과_함께_바꾸면_순서와_상관없이_같다() throws Exception {
    search(raw(avatars -> {}));
    var weapon = weaponRefine();
    var forward = data(simulate("[" + avatar("ALL", "HERO") + "," + weapon + "]"));
    var backward = data(simulate("[" + weapon + "," + avatar("ALL", "HERO") + "]"));
    assertThat(forward.path("partial").asBoolean()).as(forward.toString()).isFalse();
    assertThat(forward.path("after").decimalValue())
        .isEqualByComparingTo(backward.path("after").decimalValue());
    assertThat(forward.at("/contributions/0/status").asString()).isEqualTo("OK");
    assertThat(forward.at("/contributions/1/status").asString()).isEqualTo("OK");
  }

  @Test
  void 한벌_아바타는_상의와_하의를_함께_바꾸고_전설_한벌은_계산하지_않는다() throws Exception {
    // 영웅 한벌(상의 칸 2%, 하의 칸 비움) + 무기·머리 전설: mS = 1 + 0.01 + 0.02 + 0.02 + 0.01 + 0.01 = 1.07.
    var body =
        search(
            raw(
                avatars -> {
                  removeType(avatars, BOTTOM);
                  removeLayer(avatars, TOP, false);
                  first(avatars, TOP).put("Grade", "영웅");
                }));
    var grades = mapper.readTree(body).at("/data/avatarGrades");
    assertThat(grades.size()).as(body).isEqualTo(4);
    assertThat(grades.get(2).path("part").asString()).isEqualTo("TOP");
    assertThat(grades.get(2).path("grade").asString()).isEqualTo("HERO");
    assertThat(grades.get(2).path("onePiece").asBoolean()).isTrue();
    assertThat(grades.get(3).path("part").asString()).isEqualTo("BOTTOM");
    assertThat(grades.get(3).path("grade").asString()).isEqualTo("HERO");
    assertThat(grades.get(3).path("onePiece").asBoolean()).isTrue();
    assertThat(grades.get(0).path("onePiece").asBoolean()).isFalse();
    // 상의든 하의든 한벌을 벗으면 2%가 빠진다: 1.07 → 1.05.
    assertAvatarEdit("[" + avatar("TOP", "NONE") + "]", "1.05", "1.07", null, null, null);
    assertAvatarEdit("[" + avatar("BOTTOM", "NONE") + "]", "1.05", "1.07", null, null, null);
    var row = row(simulate("[" + avatar("BOTTOM", "NONE") + "]"));
    assertThat(row.path("target").asString()).isEqualTo("한벌 아바타(상의·하의)");
    assertThat(row.path("from").asString()).isEqualTo("합계 2%");
    // 전설 한벌(4%)은 확인하지 않은 값이라 계산하지 않는다.
    for (var part : List.of("TOP", "BOTTOM", "ALL")) {
      var legendary = row(simulate("[" + avatar(part, "LEGENDARY") + "]"));
      assertThat(legendary.path("status").asString()).as(part).isEqualTo("UNSUPPORTED");
      assertThat(legendary.path("basis").asString()).contains("한벌");
      assertThat(legendary.path("reasonCode").asString()).isNotBlank();
    }
    // 한벌이면 TOP·BOTTOM이 같은 두 칸이라 함께 보내면 순서에 따라 값이 갈리므로 400(코드 리뷰 #1169 P2).
    for (var pair :
        List.of(
            "[" + avatar("TOP", "NONE") + "," + avatar("BOTTOM", "HERO") + "]",
            "[" + avatar("BOTTOM", "HERO") + "," + avatar("TOP", "NONE") + "]")) {
      var response = simulate(pair);
      assertThat(response.statusCode()).as(pair + " " + response.body()).isEqualTo(400);
      assertThat(mapper.readTree(response.body()).path("code").asString())
          .isEqualTo("INVALID_REQUEST");
    }
    // 한벌이 아닌 부위는 그대로 계산한다.
    assertThat(row(simulate("[" + avatar("HEAD", "LEGENDARY") + "]")).path("status").asString())
        .isEqualTo("OK");
  }

  @Test
  void 덧입기_아바타만_있는_부위는_0퍼센트에서_시작한다() throws Exception {
    // 하의: 안쪽 아바타를 빼고 겉(1%) 아바타 툴팁에 덧입기 표시 줄 → 효과 없음, mS = 1.07.
    var body =
        search(
            raw(
                avatars -> {
                  removeLayer(avatars, BOTTOM, true);
                  markOverlay(first(avatars, BOTTOM));
                }));
    var bottom = mapper.readTree(body).at("/data/avatarGrades/3");
    assertThat(bottom.path("part").asString()).as(body).isEqualTo("BOTTOM");
    assertThat(bottom.path("grade").asString()).isEqualTo("NONE");
    assertThat(bottom.path("overlay").asBoolean()).isTrue();
    assertThat(mapper.readTree(body).at("/data/avatarGrades/2/overlay").asBoolean()).isFalse();
    assertAvatarEdit("[" + avatar("BOTTOM", "HERO") + "]", "1.08", "1.07", BOTTOM, "0%", "영웅 1%");
  }

  /**
   * 공식 응답 모양의 원문(중립 이름)에서 적용 중인 전설 상의 툴팁의 '+2.00%'만 지우면, 아바타 등급 편집은 등급 이름(전설)으로 채우지 않고 어느 부위든 계산하지
   * 않는다(계산 검증 §4f, PM 총괄 20:56). 다른 종류가 쓰는 mS는 지금 규칙(등급 표로 채움)이라 그대로 1.09.
   */
  @Test
  void 적용_중인_아바타의_툴팁_퍼센트가_없으면_등급_이름으로_채우지_않는다() throws Exception {
    var raw = resource("combat-power/avatar-grade-mid-20261129.json");
    for (var item : raw.path("ArmoryAvatars"))
      if (TOP.equals(item.path("Type").asString()) && item.path("IsInner").asBoolean())
        ((ObjectNode) item).put("Tooltip", item.path("Tooltip").asString().replace("+2.00%", ""));
    var body = search(raw, combatPower(raw));
    assertThat(mapper.readTree(body).at("/data/avatarGrades/2/grade").asString())
        .as(body)
        .isEqualTo("UNKNOWN");
    assertThat(simulator.models(simulator.snapshot(DEALER)).refine().statMultiplier())
        .isEqualByComparingTo("1.09");
    for (var part : List.of("TOP", "WEAPON", "ALL")) {
      var row = row(simulate("[" + avatar(part, "HERO") + "]"));
      assertThat(row.path("status").asString()).as(part).isEqualTo("UNSUPPORTED");
      assertThat(row.path("basis").asString()).as(part).contains("툴팁");
      assertThat(row.path("delta").isNull()).isTrue();
    }
  }

  /**
   * 공식 응답 모양의 원문(중립 이름)에서 완갑의 '기본 공격력 +N' 숫자만 지우면 F를 0으로 보지 않고 계산하지 않는다(코드 리뷰 #1169 P2, PM 총괄
   * 21:21).
   */
  @Test
  void 팔_보호구_기본_공격력을_읽지_못하면_F를_0으로_보지_않는다() throws Exception {
    var raw = resource("combat-power/avatar-grade-mid-20261129.json");
    for (var item : raw.path("ArmoryEquipment"))
      if ("완갑".equals(item.path("Type").asString()))
        ((ObjectNode) item)
            .put("Tooltip", item.path("Tooltip").asString().replace("기본 공격력 +5980", "기본 공격력 +"));
    search(raw, combatPower(raw));
    var row = row(simulate("[" + avatar("ALL", "HERO") + "]"));
    assertThat(row.path("status").asString()).as(row.toString()).isEqualTo("UNSUPPORTED");
    assertThat(row.path("basis").asString()).contains("팔 보호구");
  }

  /**
   * 깨진 공식 툴팁 숫자(#1172, 보안 v0.3.17 조건 2): 적용 중인 상의 아바타 '+1.2.3%', 완갑 '기본 공격력 +,'는 검색이 500이 아니라
   * 200이고, 아바타 등급 편집은 그 값을 읽지 못한 것으로 계산하지 않는다(UNSUPPORTED, 이유 문장).
   */
  @Test
  void 깨진_아바타와_완갑_숫자는_500이_아니라_계산하지_않는다() throws Exception {
    var avatarBody =
        search(
            raw(
                avatars -> {
                  for (var avatar : avatars)
                    if (TOP.equals(avatar.path("Type").asString())
                        && avatar.path("IsInner").asBoolean())
                      ((ObjectNode) avatar)
                          .put(
                              "Tooltip",
                              avatar.path("Tooltip").asString().replace("+2.00%", "+1.2.3%"));
                }));
    assertThat(mapper.readTree(avatarBody).at("/data/avatarGrades/2/grade").asString())
        .as(avatarBody)
        .isEqualTo("UNKNOWN");
    var avatarRow = row(simulate("[" + avatar("ALL", "HERO") + "]"));
    assertThat(avatarRow.path("status").asString()).isEqualTo("UNSUPPORTED");
    assertThat(avatarRow.path("basis").asString()).isNotBlank();
    assertThat(avatarRow.path("reasonCode").asString()).isEqualTo("CHARACTER_DATA_UNREADABLE");
    var guardRaw = raw(avatars -> {});
    int replaced = 0;
    for (var item : guardRaw.path("ArmoryEquipment"))
      if ("완갑".equals(item.path("Type").asString())) {
        var tooltip = item.path("Tooltip").asString();
        var broken = tooltip.replaceAll("기본 공격력 \\+\\d+(?![\\d.%])", "기본 공격력 +,");
        if (!broken.equals(tooltip)) replaced++;
        ((ObjectNode) item).put("Tooltip", broken);
      }
    assertThat(replaced).isEqualTo(1);
    search(guardRaw);
    var guardRow = row(simulate("[" + avatar("ALL", "HERO") + "]"));
    assertThat(guardRow.path("status").asString()).isEqualTo("UNSUPPORTED");
    assertThat(guardRow.path("basis").asString()).contains("팔 보호구");
    assertThat(guardRow.path("reasonCode").asString()).isEqualTo("CHARACTER_DATA_UNREADABLE");
  }

  /**
   * 공식 원문 모양 그대로 Type이 빠진 아바타·장비와 int를 넘는 숫자(#1179, 보안 v0.3.17 감사): 검색은 500이 아니라 200이다. Type 없는
   * 아바타는 칸이 없는 것으로 건너뛰고(나머지 부위는 그대로 읽음), 아바타 등급 편집은 그대로 계산한다.
   */
  @Test
  void Type이_없는_아바타와_장비나_int를_넘는_숫자도_검색은_200이다() throws Exception {
    var avatarRaw =
        raw(
            avatars -> {
              for (var avatar : avatars)
                if ("얼굴1 아바타".equals(avatar.path("Type").asString())) {
                  ((ObjectNode) avatar).remove("Type");
                  break;
                }
            });
    var body = search(avatarRaw);
    assertThat(mapper.readTree(body).at("/data/avatarGrades").size()).as(body).isEqualTo(4);
    assertThat(mapper.readTree(body).at("/data/avatarGrades/0/grade").asString())
        .isEqualTo("LEGENDARY");
    assertThat(row(simulate("[" + avatar("ALL", "HERO") + "]")).path("status").asString())
        .isEqualTo("OK");
    var equipmentRaw = raw(avatars -> {});
    for (var item : equipmentRaw.path("ArmoryEquipment"))
      if ("반지".equals(item.path("Type").asString())) {
        ((ObjectNode) item).remove("Type");
        break;
      }
    search(equipmentRaw);
    // Type 없는 장비는 무엇인지 몰라 건너뛰면 주스탯·F가 낮게 계산되므로 전투력 모델은 계산하지 않는다(값을 지어내지 않음).
    var equipmentRow = row(simulate("[" + avatar("ALL", "HERO") + "]"));
    assertThat(equipmentRow.path("status").asString()).isEqualTo("UNSUPPORTED");
    assertThat(equipmentRow.path("basis").asString()).contains("장비 종류");
    // 힘·민첩·지능 %가 있는 아바타의 Type이 없으면 어느 부위인지 몰라 계산하지 않는다(얼굴 아바타처럼 %가 없으면 위처럼 건너뜀).
    var statAvatarRaw =
        raw(
            avatars -> {
              for (var avatar : avatars)
                if (TOP.equals(avatar.path("Type").asString())
                    && avatar.path("IsInner").asBoolean()) {
                  ((ObjectNode) avatar).remove("Type");
                  break;
                }
            });
    var statAvatarBody = mapper.readTree(search(statAvatarRaw));
    // 지금 상태도 어느 부위인지 모르므로 NONE이 아니라 UNKNOWN(코드 리뷰 #1181 P2).
    for (var row : statAvatarBody.at("/data/avatarGrades"))
      assertThat(row.path("grade").asString()).as(row.toString()).isEqualTo("UNKNOWN");
    // 반지 Grade가 없어도(장신구 기본 스탯 칸) 검색은 200(코드 리뷰 #1181 P2).
    var gradeRaw = raw(avatars -> {});
    for (var item : gradeRaw.path("ArmoryEquipment"))
      if ("반지".equals(item.path("Type").asString())) {
        ((ObjectNode) item).remove("Grade");
        break;
      }
    search(gradeRaw);
    search(statAvatarRaw);
    var statAvatarRow = row(simulate("[" + avatar("WEAPON", "HERO") + "]"));
    assertThat(statAvatarRow.path("status").asString()).isEqualTo("UNSUPPORTED");
    assertThat(statAvatarRow.path("basis").asString()).contains("아바타 종류");
    // 점수 입력(크라켄 매퍼)도 Type 없는 장비면 점수를 내지 않는다: 팔찌 실 효율 OK → UNSUPPORTED(코드 리뷰 #1181 P1, 기준 원문은 OK).
    var baseline = mapper.readTree(search(raw(avatars -> {})));
    assertThat(baseline.at("/data/braceletEfficiency/real/status").asString())
        .as(baseline.at("/data/braceletEfficiency/real").toString())
        .isEqualTo("OK");
    var equipmentBody = mapper.readTree(search(equipmentRaw));
    assertThat(equipmentBody.at("/data/braceletEfficiency/real/status").asString())
        .isEqualTo("UNSUPPORTED");
    var karmaRaw = raw(avatars -> {});
    for (var point : karmaRaw.path("ArkPassive").path("Points"))
      if ("깨달음".equals(point.path("Name").asString()))
        ((ObjectNode) point).put("Description", "6랭크 99999999999레벨");
    // 넘친 숫자는 0으로 들어가 낮은 점수가 되므로 점수를 내지 않는다(검색은 200).
    var karmaBody = mapper.readTree(search(karmaRaw));
    assertThat(karmaBody.at("/data/braceletEfficiency/real/status").asString())
        .isEqualTo("UNSUPPORTED");
  }

  /**
   * 점수 입력의 정수 칸이 넘치면 그 칸은 읽지 못한 것(0이 아님)이라 점수를 내지 않는다: 칸마다 공식 응답 모양의 원문(l01)의 숫자 한 개만 바꿔 실제 검색으로
   * 확인한다(코드 리뷰 #1181 P1, PM 총괄 11-30). 기준은 팔찌 실 효율 OK, 바꾸면 UNSUPPORTED이고 검색은 200.
   */
  @Test
  void 점수_입력의_정수가_넘치면_칸마다_점수를_내지_않는다() throws Exception {
    var baseline = mapper.readTree(search(raw(avatars -> {})));
    assertThat(baseline.at("/data/braceletEfficiency/real/status").asString()).isEqualTo("OK");
    var cases = new java.util.LinkedHashMap<String, Consumer<JsonNode>>();
    cases.put(
        "방어구 주스탯",
        raw ->
            replaceInTooltip(
                raw.path("ArmoryEquipment"), "투구", "민첩 +120150", "민첩 +99999999999999999999"));
    cases.put(
        "팔찌 티어",
        raw -> replaceInTooltip(raw.path("ArmoryEquipment"), "팔찌", "티어 4", "티어 99999999999"));
    cases.put(
        "보주 낙원력",
        raw ->
            replaceInTooltip(
                raw.path("ArmoryEquipment"), "보주", "낙원력 : 35647915", "낙원력 : 99999999999999999999"));
    cases.put(
        "아크 패시브 노드",
        raw -> {
          var effect = (ObjectNode) raw.path("ArkPassive").path("Effects").get(0);
          var before = effect.path("Description").asString();
          var after = before.replaceFirst("1티어", "99999999999티어");
          assertThat(after).isNotEqualTo(before);
          effect.put("Description", after);
        });
    cases.put(
        "젬 옵션 레벨",
        raw -> {
          for (var slot : raw.path("ArkGrid").path("Slots"))
            for (var gem : slot.path("Gems")) {
              var before = gem.path("Tooltip").asString();
              var after = before.replaceFirst("Lv\\.1</FONT>", "Lv.99999999999</FONT>");
              if (!after.equals(before)) {
                ((ObjectNode) gem).put("Tooltip", after);
                return;
              }
            }
          throw new AssertionError("젬 레벨 토큰 없음");
        });
    for (var entry : cases.entrySet()) {
      var raw = raw(avatars -> {});
      entry.getValue().accept(raw);
      var body = mapper.readTree(search(raw));
      assertThat(body.at("/data/braceletEfficiency/real/status").asString())
          .as(entry.getKey())
          .isEqualTo("UNSUPPORTED");
    }
  }

  /** type 장비 툴팁의 before를 after로(한 곳 이상 바뀌어야 함). */
  private static void replaceInTooltip(
      JsonNode equipment, String type, String before, String after) {
    for (var item : equipment)
      if (type.equals(item.path("Type").asString())) {
        var tooltip = item.path("Tooltip").asString();
        assertThat(tooltip).as(type + " " + before).contains(before);
        ((ObjectNode) item).put("Tooltip", tooltip.replace(before, after));
        return;
      }
    throw new AssertionError(type + " 없음");
  }

  @Test
  void 아바타_퍼센트를_읽지_못하면_계산하지_않는다() throws Exception {
    // 등급 글자도 없는 상의 아바타의 % 줄을 지우면 지금 %를 알 수 없다(추정 금지).
    var body =
        search(
            raw(
                avatars -> {
                  for (var avatar : avatars)
                    if (TOP.equals(avatar.path("Type").asString()))
                      ((ObjectNode) avatar)
                          .put(
                              "Tooltip",
                              avatar.path("Tooltip").asString().replace("+2.00%", "+2.00"));
                }));
    assertThat(mapper.readTree(body).at("/data/avatarGrades/2/grade").asString())
        .as(body)
        .isEqualTo("UNKNOWN");
    var row = row(simulate("[" + avatar("TOP", "HERO") + "]"));
    assertThat(row.path("status").asString()).isEqualTo("UNSUPPORTED");
    assertThat(row.path("delta").isNull()).isTrue();
    assertThat(row.path("reasonCode").asString()).isNotBlank();
  }

  @Test
  void 잘못된_입력은_400이다() throws Exception {
    search(raw(avatars -> {}));
    for (var bad :
        List.of(
            "[{\"kind\":\"AVATAR_GRADE\",\"grade\":\"HERO\"}]",
            "[{\"kind\":\"AVATAR_GRADE\",\"part\":\"TOP\"}]",
            "[{\"kind\":\"AVATAR_GRADE\",\"part\":\"FACE\",\"grade\":\"HERO\"}]",
            "[{\"kind\":\"AVATAR_GRADE\",\"part\":\"TOP\",\"grade\":\"RARE\"}]",
            "[{\"kind\":\"AVATAR_GRADE\",\"part\":\"TOP\",\"grade\":\"영웅\"}]",
            "[" + avatar("TOP", "HERO") + "," + avatar("TOP", "NONE") + "]",
            "[" + avatar("ALL", "HERO") + "," + avatar("TOP", "NONE") + "]",
            "[{\"kind\":\"GEM_LEVEL\",\"slot\":0,\"level\":9,\"part\":\"TOP\"}]")) {
      var response = simulate(bad);
      assertThat(response.statusCode()).as(bad + " " + response.body()).isEqualTo(400);
      assertThat(mapper.readTree(response.body()).path("code").asString())
          .isEqualTo("INVALID_REQUEST");
    }
  }

  /** 400 메시지는 보낸 값을 되돌리지 않는다(#1162와 같은 규칙, 보안 #1169). */
  @Test
  void 잘못된_입력의_400은_보낸_값을_되돌리지_않는다() throws Exception {
    search(raw(avatars -> {}));
    for (var bad :
        List.of(
            List.of(
                "[" + avatar("QXQXQX", "HERO") + "," + avatar("QXQXQX", "HERO") + "]", "QXQXQX"),
            List.of("[" + avatar("TOP", "HERO") + "," + avatar("TOP", "NONE") + "]", "TOP"),
            List.of("[" + avatar("ZQZQZQ", "HERO") + "]", "ZQZQZQ"),
            List.of("[" + avatar("TOP", "ZGRADEZ") + "]", "ZGRADEZ"))) {
      var response = simulate(bad.get(0));
      assertThat(response.statusCode()).as(bad.get(0)).isEqualTo(400);
      assertThat(mapper.readTree(response.body()).path("code").asString())
          .isEqualTo("INVALID_REQUEST");
      assertThat(response.body()).as(bad.get(0)).doesNotContain(bad.get(1));
    }
  }

  @Test
  void 스위치가_꺼져_있으면_계산하지_않고_옵션과_지금_상태는_빈_목록이다() throws Exception {
    var on = data(get("/api/v1/characters/combat-power/options"));
    assertThat(on.path("avatarParts").toString())
        .isEqualTo("[\"WEAPON\",\"HEAD\",\"TOP\",\"BOTTOM\",\"ALL\"]");
    assertThat(on.path("avatarTargetGrades").toString())
        .isEqualTo("[\"LEGENDARY\",\"HERO\",\"NONE\"]");
    ReflectionTestUtils.setField(simulator, "avatarGradeEnabled", false);
    try {
      var body = search(raw(avatars -> {}));
      assertThat(mapper.readTree(body).at("/data/avatarGrades").isArray()).as(body).isTrue();
      assertThat(mapper.readTree(body).at("/data/avatarGrades").size()).isZero();
      var off = data(simulate("[" + avatar("ALL", "HERO") + "]"));
      assertThat(off.at("/contributions/0/status").asString()).isEqualTo("UNSUPPORTED");
      assertThat(off.at("/contributions/0/kind").asString()).isEqualTo("AVATAR_GRADE");
      assertThat(off.path("delta").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);
      // 값 검사는 스위치와 상관없다.
      assertThat(simulate("[" + avatar("TOP", "RARE") + "]").statusCode()).isEqualTo(400);
      var options = data(get("/api/v1/characters/combat-power/options"));
      assertThat(options.path("avatarParts").size()).isZero();
      assertThat(options.path("avatarTargetGrades").size()).isZero();
    } finally {
      ReflectionTestUtils.setField(simulator, "avatarGradeEnabled", true);
    }
  }

  /** 비 = (R·√(mS'/mS) + F)/(R + F)를 아바타 모델의 R(= B/(1 + q) − F)·F로 계산한 값과 같다. */
  private void assertAvatarEdit(
      String changes, String nextMs, String target, String from, String to) throws Exception {
    assertAvatarEdit(changes, nextMs, "1.09", target, from, to);
  }

  private void assertAvatarEdit(
      String changes, String nextMs, String currentMs, String target, String from, String to)
      throws Exception {
    var result = data(simulate(changes));
    assertThat(result.path("partial").asBoolean()).as(result.toString()).isFalse();
    var refine = simulator.models(simulator.snapshot(DEALER)).refine().avatar();
    assertThat(refine.statMultiplier()).isEqualByComparingTo(currentMs);
    var scale = new BigDecimal(nextMs).divide(new BigDecimal(currentMs), MATH).sqrt(MATH);
    var ratio =
        refine
            .r()
            .multiply(scale, MATH)
            .add(refine.f(), MATH)
            .divide(refine.r().add(refine.f(), MATH), MATH);
    var before = result.path("before").decimalValue();
    assertThat(result.path("after").decimalValue())
        .as(changes)
        .isEqualByComparingTo(before.multiply(ratio, MATH).setScale(2, RoundingMode.HALF_UP));
    var row = result.at("/contributions/0");
    assertThat(row.path("kind").asString()).isEqualTo("AVATAR_GRADE");
    assertThat(row.path("basis").asString()).contains("주스탯 배수(1 + 펫 1% 가정").doesNotContain("mS");
    if (target != null) assertThat(row.path("target").asString()).isEqualTo(target);
    if (from != null) assertThat(row.path("from").asString()).isEqualTo(from);
    if (to != null) assertThat(row.path("to").asString()).isEqualTo(to);
  }

  private static String avatar(String part, String grade) {
    return "{\"kind\":\"AVATAR_GRADE\",\"part\":\"" + part + "\",\"grade\":\"" + grade + "\"}";
  }

  /** 무기 일반 재련 한 단계 내리기(장비 순번은 원문에서 찾음). */
  private String weaponRefine() throws Exception {
    var equipment = mapper.readTree(search(raw(avatars -> {}))).at("/data/loadout/equipment");
    for (int i = 0; i < equipment.size(); i++)
      if ("무기".equals(equipment.get(i).path("type").asString())) {
        int level = equipment.get(i).at("/detail/refineLevel").asInt();
        return "{\"kind\":\"EQUIPMENT_REFINE\",\"index\":" + i + ",\"refine\":" + (level - 1) + "}";
      }
    throw new AssertionError("무기 없음");
  }

  private static void removeType(ArrayNode avatars, String type) {
    for (int i = avatars.size() - 1; i >= 0; i--)
      if (type.equals(avatars.get(i).path("Type").asString())) avatars.remove(i);
  }

  /** type 칸에서 IsInner가 inner인 아바타를 뺀다. */
  private static void removeLayer(ArrayNode avatars, String type, boolean inner) {
    for (int i = avatars.size() - 1; i >= 0; i--) {
      var avatar = avatars.get(i);
      if (type.equals(avatar.path("Type").asString())
          && avatar.path("IsInner").asBoolean() == inner) avatars.remove(i);
    }
  }

  private static ObjectNode first(ArrayNode avatars, String type) {
    for (var avatar : avatars)
      if (type.equals(avatar.path("Type").asString())) return (ObjectNode) avatar;
    throw new AssertionError(type);
  }

  /** 공식 덧입기 표시 줄(SingleTextBox)을 툴팁에 붙인다. */
  private void markOverlay(ObjectNode avatar) {
    var tooltip = (ObjectNode) mapper.readTree(avatar.path("Tooltip").asString());
    var line = tooltip.putObject("Element_099");
    line.put("type", "SingleTextBox");
    line.put("value", OVERLAY_MARKER);
    avatar.put("Tooltip", mapper.writeValueAsString(tooltip));
  }

  private JsonNode data(HttpResponse<String> response) throws Exception {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return mapper.readTree(response.body()).path("data");
  }

  private JsonNode row(HttpResponse<String> response) throws Exception {
    return data(response).path("contributions").get(0);
  }

  /** l01 원문의 아바타를 바꾼다. */
  private JsonNode raw(Consumer<ArrayNode> avatars) throws Exception {
    var raw =
        mapper
            .readTree(
                new ClassPathResource("kraken-score/l01.json")
                    .getContentAsString(StandardCharsets.UTF_8))
            .path("raw");
    avatars.accept((ArrayNode) raw.path("ArmoryAvatars"));
    return raw;
  }

  /**
   * 공식 응답 모양의 원문 하나(이름·길드·서버·프로필 부가 값 중립화, 툴팁·검사 필드는 그대로): 전투력 3,657.80, B 196,413·F 3,690·q 8.45%,
   * 적용 중인 아바타 네 부위 전설 2%, 겉 영웅 1% 넷은 덧입기 표시 줄이 있어 0(세면 전체 바꾸기가 3,593.81로 틀림). 기대값은 계산 검증 명세 §2(게임 안
   * 결과와 같은 식, ±0.01).
   */
  @Test
  void 공식_모양_원문에서_덧입기는_세지_않고_세_편집이_기대값과_같다() throws Exception {
    var raw =
        mapper.readTree(
            new ClassPathResource("combat-power/avatar-grade-real-20261129.json")
                .getContentAsString(StandardCharsets.UTF_8));
    var body = search(raw, "3657.80");
    var grades = mapper.readTree(body).at("/data/avatarGrades");
    assertThat(grades.size()).as(body).isEqualTo(4);
    for (var row : grades) {
      assertThat(row.path("grade").asString()).as(row.toString()).isEqualTo("LEGENDARY");
      assertThat(row.path("overlay").asBoolean()).isFalse();
      assertThat(row.path("onePiece").asBoolean()).isFalse();
    }
    var refine = simulator.models(simulator.snapshot(DEALER)).refine();
    assertThat(refine.unsupportedReason()).isNull();
    assertThat(refine.statMultiplier()).isEqualByComparingTo("1.09");
    var tolerance = new BigDecimal("0.01");
    for (var edit :
        List.of(
            List.of(avatar("TOP", "HERO"), "3641.33"),
            List.of(avatar("ALL", "HERO"), "3591.44"),
            List.of(avatar("TOP", "NONE"), "3624.77"))) {
      var result = data(simulate("[" + edit.get(0) + "]"));
      assertThat(result.path("partial").asBoolean()).as(result.toString()).isFalse();
      assertThat(result.path("before").decimalValue()).isEqualByComparingTo("3657.80");
      assertThat(result.path("after").decimalValue().subtract(new BigDecimal(edit.get(1))).abs())
          .as(edit.get(0) + " " + result.path("after"))
          .isLessThanOrEqualTo(tolerance);
    }
  }

  /**
   * 공식 응답 모양의 원문(중립 이름)을 운영 경로로: 아바타만 바꾸면 R = B/(1 + q) − F(명세 §2). 기대값은 계산 검증 넓이 확인(비교 기준과 0.00,
   * ±0.01). 장비 주스탯 R(√(S·W/6))과 이 두 캐릭터에서는 0.01 안이라, R을 가려내는 시험은 도메인 시험(사용자 표본)에 있다.
   */
  @Test
  void 공식_모양_원문_두_캐릭터의_전체_영웅_편집이_넓이_확인과_같다() throws Exception {
    for (var row :
        List.of(
            List.of("combat-power/avatar-grade-high-20261129.json", "7299.96"),
            List.of("combat-power/avatar-grade-mid-20261129.json", "3378.28"))) {
      var raw = resource(row.get(0));
      search(raw, combatPower(raw));
      var result = data(simulate("[" + avatar("ALL", "HERO") + "]"));
      assertThat(result.path("partial").asBoolean()).as(row.get(0) + result).isFalse();
      assertThat(result.path("after").decimalValue().subtract(new BigDecimal(row.get(1))).abs())
          .as(row.get(0) + " " + result.path("after"))
          .isLessThanOrEqualTo(new BigDecimal("0.01"));
    }
  }

  /**
   * 팔 보호구가 없고(F = 0) 깨달음 포인트 설명이 빈 공식 응답 모양의 원문(중립 이름): 재련 모델은 카르마를 읽지 못해 계산하지 않지만, 아바타만 바꾸면 비 =
   * √(mS'/mS)라 계산한다(PM 총괄 20:48). 무기·상의 전설 → 영웅: 1,006.28 → 996.83. 같은 모양에 팔 보호구(F ≠ 0)를 끼우면 카르마가
   * 필요해 UNSUPPORTED.
   */
  @Test
  void 팔_보호구가_없으면_카르마를_읽지_못해도_아바타만_바꾸면_계산한다() throws Exception {
    var raw = resource("combat-power/avatar-grade-no-armguard-20261129.json");
    search(raw, combatPower(raw));
    var refine = simulator.models(simulator.snapshot(DEALER)).refine();
    assertThat(refine.unsupportedReason()).contains("깨달음");
    var result = data(simulate("[" + avatar("WEAPON", "HERO") + "," + avatar("TOP", "HERO") + "]"));
    assertThat(result.path("partial").asBoolean()).as(result.toString()).isFalse();
    assertThat(result.path("before").decimalValue()).isEqualByComparingTo("1006.28");
    assertThat(result.path("after").decimalValue().subtract(new BigDecimal("996.83")).abs())
        .as(result.path("after").toString())
        .isLessThanOrEqualTo(new BigDecimal("0.01"));
    // 같은 모양 + 팔 보호구(다른 공식 응답 모양 원문의 완갑, 기본 공격력 +N 있음): F ≠ 0이라 카르마를 읽지 못하면 계산하지 않는다.
    var guard = (ObjectNode) null;
    for (var item : resource("combat-power/avatar-grade-mid-20261129.json").path("ArmoryEquipment"))
      if ("완갑".equals(item.path("Type").asString())) guard = (ObjectNode) item;
    assertThat(guard).isNotNull();
    ((ArrayNode) raw.path("ArmoryEquipment")).add(guard);
    search(raw, combatPower(raw));
    var withGuard = row(simulate("[" + avatar("TOP", "HERO") + "]"));
    assertThat(withGuard.path("status").asString()).isEqualTo("UNSUPPORTED");
    assertThat(withGuard.path("basis").asString()).contains("깨달음");
  }

  /**
   * 아바타와 S·W 단계(무기 재련)를 한 요청에 넣으면 재련 모델이 새 mS로 S 항을 다시 쌓는다(명세 §2 섞인 규칙): 순서와 상관없이 같고, 아바타만 바꾼 값과
   * 무기만 바꾼 값과 다르다.
   */
  @Test
  void 공식_모양_원문에서_아바타와_무기_재련을_함께_바꾸면_순서와_상관없다() throws Exception {
    var raw = resource("combat-power/avatar-grade-mid-20261129.json");
    var body = search(raw, combatPower(raw));
    var equipment = mapper.readTree(body).at("/data/loadout/equipment");
    String weapon = null;
    for (int i = 0; i < equipment.size(); i++)
      if ("무기".equals(equipment.get(i).path("type").asString()))
        weapon =
            "{\"kind\":\"EQUIPMENT_REFINE\",\"index\":"
                + i
                + ",\"refine\":"
                + (equipment.get(i).at("/detail/refineLevel").asInt() - 1)
                + "}";
    assertThat(weapon).isNotNull();
    var forward = data(simulate("[" + avatar("ALL", "HERO") + "," + weapon + "]"));
    var backward = data(simulate("[" + weapon + "," + avatar("ALL", "HERO") + "]"));
    assertThat(forward.path("partial").asBoolean()).as(forward.toString()).isFalse();
    assertThat(forward.path("after").decimalValue())
        .isEqualByComparingTo(backward.path("after").decimalValue());
    // 계산 검증 비교 기준 확인(§4i): 무기 +25 → +24와 네 부위 영웅을 함께 = 3,342.32(두 순서 모두 0.00).
    assertThat(forward.path("after").decimalValue().subtract(new BigDecimal("3342.32")).abs())
        .as(forward.path("after").toString())
        .isLessThanOrEqualTo(new BigDecimal("0.01"));
  }

  private JsonNode resource(String path) throws Exception {
    return mapper.readTree(new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8));
  }

  /** 원문 프로필 전투력("3,440.16" → 3440.16). */
  private static String combatPower(JsonNode raw) {
    return raw.at("/ArmoryProfile/CombatPower").asString().replace(",", "");
  }

  private String search(JsonNode raw) throws Exception {
    return search(raw, "4052.77");
  }

  private String search(JsonNode raw, String combatPower) throws Exception {
    when(auctions.cachedGems()).thenReturn(List.of());
    var className = raw.at("/ArmoryProfile/CharacterClassName").asString("");
    var profile =
        new CharacterProfile(
            DEALER,
            SERVER,
            className.isBlank() ? "블레이드" : className,
            70,
            new BigDecimal("1770.00"),
            new BigDecimal(combatPower),
            null,
            null,
            null,
            null,
            stats(raw));
    var details = CharacterTestFixture.details(profile, ArmoryRawFixtures.loadout(raw), List.of());
    when(detailsPort.fetch(anyString()))
        .thenReturn(new FetchedCharacter(details, "{}", "[]", KrakenScoreInputMapper.from(raw)));
    정리();
    var response = get("/api/v1/characters/search?characterName=" + encode(DEALER));
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return response.body();
  }

  /** 원문 프로필 특성. 공격력 툴팁의 기본 공격력은 합성(SimulateKarmaInputsIntegrationTest와 같음). */
  private static List<CharacterProfile.Stat> stats(JsonNode raw) {
    var stats = new java.util.ArrayList<CharacterProfile.Stat>();
    for (var stat : raw.path("ArmoryProfile").path("Stats")) {
      var tooltip = new java.util.ArrayList<String>();
      // 공식 응답 모양의 원문 툴팁의 글꼴 태그는 수집 경로처럼 뗀다('기본 공격력은 <font ...>N</font> 입니다').
      for (var line : stat.path("Tooltip")) tooltip.add(line.asString().replaceAll("<[^>]*>", ""));
      if ("공격력".equals(stat.path("Type").asString()) && tooltip.isEmpty())
        tooltip.add("힘, 민첩, 지능과 무기 공격력을 기반으로 증가한 기본 공격력은 180000 입니다.");
      stats.add(
          new CharacterProfile.Stat(
              stat.path("Type").asString(), stat.path("Value").asString(), tooltip));
    }
    return stats;
  }

  private HttpResponse<String> get(String pathAndQuery) throws Exception {
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + pathAndQuery))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private HttpResponse<String> simulate(String changes) throws Exception {
    var body = "{\"characterName\": \"" + DEALER + "\", \"changes\": " + changes + "}";
    return HttpClient.newHttpClient()
        .send(
            HttpRequest.newBuilder(
                    URI.create(
                        "http://localhost:" + port + "/api/v1/characters/combat-power/simulate"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString());
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
