package com.loakraken.character.presentation;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.domain.CharacterSibling;
import com.loakraken.common.api.NullableResponse;
import com.loakraken.common.api.OptionalResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Schema(description = "캐릭터 프로필, 전투정보와 원정대 캐릭터 조회 결과")
public record CharacterResponse(
    String characterName,
    String serverName,
    String className,
    @NullableResponse Integer characterLevel,
    BigDecimal itemLevel,
    @NullableResponse BigDecimal combatPower,
    @NullableResponse Integer expeditionLevel,
    @NullableResponse String imageUrl,
    @NullableResponse String title,
    @NullableResponse String guildName,
    List<StatResponse> stats,
    @Schema(description = "스킬 포인트 사용/전체. 공식 프로필에 없으면 null") @NullableResponse
        SkillPointsResponse skillPoints,
    @Schema(description = "성향(지성·담력·매력·친절)") List<TendencyResponse> tendencies,
    @Schema(description = "장식(심볼·문장). 공식 프로필에 없으면 null") @NullableResponse
        DecorationsResponse decorations,
    @NullableResponse Integer honorPoint,
    @Schema(description = "영지 이름") @NullableResponse String townName,
    @NullableResponse Integer townLevel,
    @NullableResponse String guildMemberGrade,
    @Schema(
            description =
                "장착 아바타. isInner=true는 기본(안쪽) 아바타. 덧입기가 있는 칸에서 false는 덧입기 아바타이고, 얼굴·악기·이동 효과처럼 한 겹뿐인 칸은 늘 false(공식 IsInner 그대로). 염색 정보는 공식 응답에서 확인되지 않아 제공하지 않습니다.")
        List<AvatarResponse> avatars,
    @Schema(description = "수집품 종류별 진행도와 항목") List<CollectibleResponse> collectibles,
    CharacterLoadoutResponse loadout,
    @Schema(description = "원정대 캐릭터. includeSiblings=false 요청에서는 조회하지 않아 null입니다.") @NullableResponse
        List<SiblingResponse> siblings,
    CharacterObservationCoverageResponse coverage,
    CharacterAnalysisResponse analysis,
    @Schema(
            description =
                "팔찌 효율(전투력 기준): 지금 전투력이 팔찌(효과 줄 전부와 팔찌 도약 포인트)를 뺀 전투력보다 몇 % 높은지(지금 ÷ 뺀 전투력 − 1)와 줄별 값(그 줄만 뺐을 때, 팔찌 도약은 따로 한 줄). 줄별 값은 그 줄만 뺐을 때의 값이라 곱 구조상 줄별 합은 전체 값과 같지 않습니다. 원문에 팔찌가 없거나 그 팔찌를 읽지 못하면 숫자·줄 없이 UNSUPPORTED이고 reasonCode·reason·real은 팔찌 실 효율의 이유(팔찌가 없으면 UNAVAILABLE)입니다. 계산 결과가 아예 없으면(효율을 계산하지 못함) null")
        @NullableResponse
        BraceletEfficiencyResponse braceletEfficiency,
    @Schema(
            description =
                "아크 그리드 효율(전투력 기준): 지금 전투력이 아크 그리드 코어와 젬 옵션을 모두 뺀 전투력보다 몇 % 높은지(지금 ÷ 뺀 전투력 − 1), 코어만의 합(coresPercent), 줄별 값(코어마다 그 코어만 뺐을 때, 마지막 줄은 젬 옵션 합계). 줄별 값은 그 줄만 뺐을 때의 값이라 곱 구조상 줄별 합은 전체 값과 같지 않습니다. 아크 그리드가 없으면 null")
        @NullableResponse
        ArkGridEfficiencyResponse arkGridEfficiency,
    @Schema(
            description =
                "크라켄 점수와 크라켄 점수 티어(공식 전투력과 별개의 점수). 늘 들어 있고, 아직 공개 전이면 status DISABLED(값 null)")
        KrakenScoreResponse krakenScore,
    @Schema(description = "외부 API에서 실제 수집한 UTC 시각. 캐시 조회에서도 유지됩니다.") Instant fetchedAt,
    @Schema(
            description =
                "캐시 만료 예정 UTC 시각. 이 시각 이전 요청은 캐시를 반환해 fetchedAt이 바뀌지 않습니다. 캐시 적중에서도 유지되며 실제 만료는 1초 미만 늦을 수 있습니다. 알 수 없으면 null입니다.")
        @NullableResponse
        Instant refreshAvailableAt,
    @Schema(
            description =
                "전투력 시뮬레이터 아바타 등급 편집의 지금 상태: 무기·머리·상의·하의 네 줄. grade는 적용 중인 아바타 툴팁의 주스탯 %에서 읽은 값(LEGENDARY 2%·HERO 1%·RARE 0.5%·NONE 아바타 없음이나 덧입기만·UNKNOWN 읽지 못함, 열린 문자열이라 값이 늘 수 있음)이고 아바타 이름·등급 글자는 보지 않습니다. 한벌 아바타는 상의·하의 모두 그 등급에 onePiece=true. 아바타 등급 편집이 꺼져 있으면 빈 목록. 배포 순서 때문에 계약에서는 선택 필드")
        @OptionalResponse
        List<AvatarGradeResponse> avatarGrades) {
  /** 효율·점수 없이(직렬화 테스트용). 점수는 DISABLED 모양. */
  public static CharacterResponse from(CharacterResult result) {
    return from(result, null, null, null, KrakenScoreResponse.DISABLED_WITHOUT_VERSION, List.of());
  }

  public static CharacterResponse from(
      CharacterResult result,
      com.loakraken.character.application.CombatPowerSimulationService.BraceletEfficiency
          efficiency,
      com.loakraken.character.application.ArkGridEfficiencyService.ArkGridEfficiency arkGrid,
      com.loakraken.character.application.KrakenScoreService.KrakenScore krakenScore) {
    return from(
        result, efficiency, null, arkGrid, KrakenScoreResponse.from(krakenScore), List.of());
  }

  public static CharacterResponse from(
      CharacterResult result,
      com.loakraken.character.application.CombatPowerSimulationService.BraceletEfficiency
          efficiency,
      com.loakraken.character.application.BraceletRealEfficiency braceletReal,
      com.loakraken.character.application.ArkGridEfficiencyService.ArkGridEfficiency arkGrid,
      com.loakraken.character.application.KrakenScoreService.KrakenScore krakenScore) {
    return from(result, efficiency, braceletReal, arkGrid, krakenScore, List.of());
  }

  /** 검색 응답: 아바타 등급 편집의 지금 상태(avatarGrades)까지. */
  public static CharacterResponse from(
      CharacterResult result,
      com.loakraken.character.application.CombatPowerSimulationService.BraceletEfficiency
          efficiency,
      com.loakraken.character.application.BraceletRealEfficiency braceletReal,
      com.loakraken.character.application.ArkGridEfficiencyService.ArkGridEfficiency arkGrid,
      com.loakraken.character.application.KrakenScoreService.KrakenScore krakenScore,
      List<com.loakraken.character.application.CombatPowerSimulationService.AvatarGrade>
          avatarGrades) {
    return from(
        result,
        efficiency,
        braceletReal,
        arkGrid,
        KrakenScoreResponse.from(krakenScore),
        avatarGrades.stream()
            .map(
                row ->
                    new AvatarGradeResponse(row.part(), row.grade(), row.overlay(), row.onePiece()))
            .toList());
  }

  private static CharacterResponse from(
      CharacterResult result,
      com.loakraken.character.application.CombatPowerSimulationService.BraceletEfficiency
          efficiency,
      com.loakraken.character.application.BraceletRealEfficiency braceletReal,
      com.loakraken.character.application.ArkGridEfficiencyService.ArkGridEfficiency arkGrid,
      KrakenScoreResponse krakenScore,
      List<AvatarGradeResponse> avatarGrades) {
    var profile = result.details().profile();
    var inner = profile.inner();
    return new CharacterResponse(
        profile.characterName(),
        profile.serverName(),
        profile.className(),
        profile.characterLevel(),
        profile.itemLevel(),
        profile.combatPower(),
        profile.expeditionLevel(),
        profile.imageUrl(),
        profile.title(),
        profile.guildName(),
        profile.stats().stream()
            .map(stat -> new StatResponse(stat.type(), stat.value(), stat.tooltip()))
            .toList(),
        profile.skillPoints() == null
            ? null
            : new SkillPointsResponse(profile.skillPoints().used(), profile.skillPoints().total()),
        inner == null
            ? List.of()
            : inner.tendencies().stream()
                .map(t -> new TendencyResponse(t.type(), t.point(), t.maxPoint()))
                .toList(),
        inner == null || inner.decorations() == null
            ? null
            : new DecorationsResponse(inner.decorations().symbol(), inner.decorations().emblems()),
        inner == null ? null : inner.honorPoint(),
        inner == null ? null : inner.townName(),
        inner == null ? null : inner.townLevel(),
        inner == null ? null : inner.guildMemberGrade(),
        result.details().loadout().avatars().stream()
            .map(
                a ->
                    new AvatarResponse(
                        a.type(),
                        a.name(),
                        a.icon(),
                        a.grade(),
                        a.isSet(),
                        a.isInner(),
                        a.effects(),
                        a.tendencies().stream()
                            .map(t -> new AvatarTendencyResponse(t.type(), t.point()))
                            .toList(),
                        a.effectsDisabled()))
            .toList(),
        result.details().loadout().collectibles().stream()
            .map(
                c ->
                    new CollectibleResponse(
                        c.type(),
                        c.icon(),
                        c.point(),
                        c.maxPoint(),
                        c.items().stream()
                            .map(
                                i -> new CollectibleItemResponse(i.name(), i.point(), i.maxPoint()))
                            .toList()))
            .toList(),
        CharacterLoadoutResponse.from(result.details().loadout()),
        result.details().siblings() == null
            ? null
            : SiblingResponse.from(result.details().siblings()),
        CharacterObservationCoverageResponse.from(result.details().coverage()),
        CharacterAnalysisResponse.from(result.analysis(), result.details().coverage()),
        BraceletEfficiencyResponse.from(efficiency, braceletReal),
        ArkGridEfficiencyResponse.from(arkGrid, result.arkGridReal()),
        krakenScore,
        result.fetchedAt(),
        result.refreshAvailableAt(),
        avatarGrades);
  }

  @Schema(
      description =
          "크라켄 점수. status: OK(값 있음)·UNSUPPORTED(계산 못 함, reasonCode)·DISABLED(아직 공개 전, 값 null·factors 빈 배열)."
              + " 점수는 딜러 점수 또는 서포터 점수(서포터 각인 직업), 이번 단계에서 factors는 빈 배열")
  public record KrakenScoreResponse(
      @Schema(
              description = "OK·UNSUPPORTED·DISABLED",
              allowableValues = {"OK", "UNSUPPORTED", "DISABLED"},
              example = "OK")
          String status,
      @Schema(
              description =
                  "UNSUPPORTED 이유 코드(화면은 이 코드로 그림). 그 밖에는 null. 지금 값: INPUT_PENDING(점수 입력이 없는 이전 조회"
                      + " 결과 — 다시 조회하면 계산)·ROLE_UNKNOWN(딜러·서포터 판정 못 함)·CHARACTER_DATA_UNREADABLE(캐릭터 공식 정보 — 무기·아크 패시브·팔 보호구 칸 등 — 를 읽지 못함, reason에 읽지 못한 부분)·SCORE_UNAVAILABLE(점수가 음수·수 아님)·CALC_FAILED(켜진 상태에서 계산 중 예상 못 한 오류)·GAME_UPDATE_UNSUPPORTED(게임 업데이트로 바뀐 캐릭터 정보, 2부 대비 막기·끄기 스위치가 켜졌을 때나 공식 정보 칸이 바뀐 형태로 와 비우고 읽었을 때만). 열린"
                      + " 값이라 단계마다 늘 수 있음 — 모르는 코드는 '-'로 그림",
              example = "INPUT_PENDING")
          @NullableResponse
          String reasonCode,
      @Schema(description = "이유 문장(로그·디버그용, 화면 문구로 쓰지 않음). OK·DISABLED면 null") @NullableResponse
          String reason,
      @Schema(
              description = "DEALER·SUPPORT. 판정하지 못했거나 DISABLED면 null",
              allowableValues = {"DEALER", "SUPPORT"})
          @NullableResponse
          String role,
      @Schema(description = "크라켄 점수(소수 둘째 자리). OK가 아니면 null", example = "5658.62") @NullableResponse
          BigDecimal score,
      @Schema(description = "크라켄 점수 티어. OK가 아니면 null") @NullableResponse
          KrakenScoreTierResponse tier,
      @Schema(
              description =
                  "점수 요소(공격력·진화·깨달음·도약·적에게 주는 피해·추가 피해·보주·보석·특성·에스더·팔찌 등). DISABLED면 빈 배열")
          List<KrakenScoreFactorResponse> factors,
      @Schema(description = "계산 규칙 버전(표 갱신 때 올라감)", example = "kraken-score-v1") @NullableResponse
          String ruleVersion) {
    static final KrakenScoreResponse DISABLED_WITHOUT_VERSION =
        new KrakenScoreResponse("DISABLED", null, null, null, null, null, List.of(), null);

    static KrakenScoreResponse from(
        com.loakraken.character.application.KrakenScoreService.KrakenScore value) {
      if (value == null) return DISABLED_WITHOUT_VERSION;
      var tier = value.tier();
      return new KrakenScoreResponse(
          value.status().name(),
          value.reason() == null ? null : value.reason().name(),
          value.reasonSentence(),
          value.role() == null ? null : value.role().name(),
          value.score(),
          tier == null
              ? null
              : new KrakenScoreTierResponse(
                  tier.code(),
                  tier.min(),
                  tier.nextCode(),
                  tier.nextMin(),
                  tier.remaining(),
                  tier.remainingRounded(),
                  tier.progressPercent()),
          value.factors().stream()
              .map(
                  factor ->
                      new KrakenScoreFactorResponse(
                          factor.code(),
                          factor.value(),
                          factor.status().name(),
                          factor.reason() == null ? null : factor.reason().name()))
              .toList(),
          value.ruleVersion());
    }
  }

  public record KrakenScoreTierResponse(
      @Schema(
              description = "티어 코드",
              allowableValues = {
                "BRONZE",
                "SILVER",
                "GOLD",
                "DIAMOND",
                "MASTER",
                "GRANDMASTER",
                "ESTHER"
              },
              example = "DIAMOND")
          String code,
      @Schema(description = "이 티어의 최소 점수", example = "5000") BigDecimal min,
      @Schema(description = "다음 티어 코드. 최상위면 null", example = "MASTER") @NullableResponse
          String nextCode,
      @Schema(description = "다음 티어 최소 점수. 최상위면 null", example = "6700") @NullableResponse
          BigDecimal nextMin,
      @Schema(description = "다음 티어까지 남은 점수(소수 둘째 자리). 최상위면 null", example = "1041.38")
          @NullableResponse
          BigDecimal remaining,
      @Schema(
              description =
                  "다음 티어까지 남은 점수를 정수로(화면용). 원본 화면과 같이 위 remaining(소수 둘째 자리)을 다시 .5는 위로 정수 반올림한 값(예: 242.497 → 242.50 → 243). 화면은 이 값을 그대로 쓴다. 최상위면 null",
              example = "1041")
          @NullableResponse
          Integer remainingRounded,
      @Schema(description = "이 티어 안 진행률(정수, 내림). 최상위면 100", example = "38") int progressPercent) {}

  public record KrakenScoreFactorResponse(
      @Schema(description = "요소 코드(열린 값 — 단계마다 늘어남, 모르는 코드는 그 줄만 따로 표시)", example = "ATTACK")
          String code,
      @Schema(description = "요소 배수. 계산 못 했으면 null", example = "1.0523") @NullableResponse
          BigDecimal value,
      @Schema(description = "OK·UNSUPPORTED", example = "OK") String status,
      @Schema(description = "UNSUPPORTED 이유 코드", example = "FACTOR_PENDING") @NullableResponse
          String reasonCode) {}

  public record TendencyResponse(
      @NullableResponse String type,
      @NullableResponse Integer point,
      @NullableResponse Integer maxPoint) {}

  public record DecorationsResponse(@NullableResponse String symbol, List<String> emblems) {}

  public record AvatarResponse(
      @NullableResponse String type,
      @NullableResponse String name,
      @NullableResponse String icon,
      @NullableResponse String grade,
      @NullableResponse Boolean isSet,
      @NullableResponse Boolean isInner,
      @Schema(description = "아바타 기본 효과 줄(예: 민첩 +2.00%)") List<String> effects,
      @Schema(
              description =
                  "이 아바타가 주는 성향 점수(공식 툴팁 순서). 성향 줄이 없는 아바타(이동 효과 등)는 빈 목록. 캐릭터 성향 합계는 tendencies")
          List<AvatarTendencyResponse> tendencies,
      @Schema(
              description =
                  "덧입기 칸에 입어 효과가 적용되지 않는 아바타면 true(공식 툴팁의 '아래 능력들이 적용되지 않는 상태입니다.(덧입기 슬롯에 착용 중)' 줄). 줄이 없으면 false, 툴팁을 읽지 못했으면 null. 배포 순서 때문에 계약에서는 아직 선택 필드")
          @NullableResponse
          @OptionalResponse
          Boolean overlay) {}

  @Schema(description = "아바타 부위 한 칸의 지금 등급(시뮬레이터 아바타 등급 편집용, % 값은 주지 않음)")
  public record AvatarGradeResponse(
      @Schema(description = "WEAPON·HEAD·TOP·BOTTOM", example = "TOP") String part,
      @Schema(description = "LEGENDARY·HERO·RARE·NONE·UNKNOWN(열린 문자열)", example = "LEGENDARY")
          String grade,
      @Schema(description = "이 부위에 덧입기 아바타(효과 없음)만 있어 0%면 true(grade NONE)") boolean overlay,
      @Schema(description = "한벌 아바타가 상의·하의를 함께 채우면 true(두 줄 모두)") boolean onePiece) {}

  public record AvatarTendencyResponse(
      @Schema(example = "지성") String type, @Schema(example = "5") Integer point) {}

  public record CollectibleResponse(
      @NullableResponse String type,
      @NullableResponse String icon,
      @NullableResponse Integer point,
      @NullableResponse Integer maxPoint,
      List<CollectibleItemResponse> items) {}

  public record CollectibleItemResponse(
      @NullableResponse String name,
      @NullableResponse Integer point,
      @NullableResponse Integer maxPoint) {}

  public record SkillPointsResponse(
      @NullableResponse Integer used, @NullableResponse Integer total) {}

  public record StatResponse(
      @NullableResponse String type,
      @NullableResponse String value,
      @Schema(description = "공식 스탯 Tooltip 문장(정제). 예: 치명타 적중률이 20.61% 증가합니다.")
          List<String> tooltip) {}

  public record SiblingResponse(
      String characterName,
      String serverName,
      String className,
      @NullableResponse Integer characterLevel,
      BigDecimal itemLevel,
      @Schema(
              description =
                  "관측한 역할: DEALER·SUPPORT(전투력 계산·크라켄 점수와 같은 판정을 그 캐릭터를 관측할 때 저장한 값). 관측한 적 없거나 판정하지 못했으면 null. 원정대 조회와 캐릭터 검색 응답의 siblings 모두 응답 때 붙인다(공식 호출 없음, 캐시하지 않아 새 관측이 다음 조회에 보임)",
              allowableValues = {"DEALER", "SUPPORT"},
              example = "DEALER")
          @NullableResponse
          String position) {
    static List<SiblingResponse> from(List<CharacterSibling> siblings) {
      return siblings.stream()
          .map(
              sibling ->
                  new SiblingResponse(
                      sibling.characterName(),
                      sibling.serverName(),
                      sibling.className(),
                      sibling.characterLevel(),
                      sibling.itemLevel(),
                      sibling.position()))
          .toList();
    }
  }

  public record BraceletEfficiencyResponse(
      @Schema(description = "팔찌 전체 효율 %(소수 둘째 자리). UNSUPPORTED면 null", example = "14.42")
          @NullableResponse
          BigDecimal percent,
      @Schema(description = "OK 또는 UNSUPPORTED(문자열)", example = "OK") String status,
      @Schema(
              description =
                  "UNSUPPORTED 이유 코드(시뮬레이터·스펙업과 같은 코드). 원문에 팔찌가 없거나 읽지 못해 이 쪽을 계산할 수 없으면 real.reasonCode와 같은 값(팔찌가 없으면 UNAVAILABLE). 열린 값. OK면 null")
          @NullableResponse
          String reasonCode,
      @Schema(description = "근거 문장 또는 계산하지 않은 이유") String reason,
      @Schema(description = "팔찌 효과 줄마다 그 줄만 뺐을 때의 효율(공식 순서), 팔찌 도약 포인트가 있으면 마지막에 '팔찌 도약 +N' 한 줄")
          List<BraceletLineEfficiencyResponse> lines,
      @Schema(description = "계산 규칙 버전(전투력 시뮬레이터와 같음)") String ruleVersion,
      @Schema(
              description =
                  "팔찌 실 효율. 위 percent·lines는 '전투력 기여'(공식 전투력 계수)이고, 이것은 원본 점수식의 팔찌 %라 정의가 다르다. 늘 들어 있다.")
          BraceletRealResponse real) {
    static BraceletEfficiencyResponse from(
        com.loakraken.character.application.CombatPowerSimulationService.BraceletEfficiency value) {
      return from(value, null);
    }

    static BraceletEfficiencyResponse from(
        com.loakraken.character.application.CombatPowerSimulationService.BraceletEfficiency value,
        com.loakraken.character.application.BraceletRealEfficiency real) {
      // 전투력 기여 쪽이 없을 때(원문에 팔찌가 없거나 그 팔찌를 읽지 못함): 실 효율이 계산하지 않은 이유를 갖고 있으면 칸을 비우지 않고 그 이유로 낸다(PM
      // 총괄 12-02, 계산 검증 web #2251). 예전에는 칸이 null이라 실 효율의 '팔찌 없음'(UNAVAILABLE)이 응답에 닿지 않았다. 숫자·줄은
      // 없다.
      // 실 효율이 OK인데 전투력 기여 쪽만 없는 경우는 예전대로 null이다(둘 다 같은 팔찌 항목을 읽어 실제로는 나오지 않음).
      if (value == null) {
        if (real == null
            || real.status()
                == com.loakraken.character.application.BraceletRealEfficiency.Status.OK)
          return null;
        return new BraceletEfficiencyResponse(
            null,
            "UNSUPPORTED",
            real.reasonCode(),
            real.reason(),
            List.of(),
            com.loakraken.character.application.CombatPowerSimulationService.RULE_VERSION,
            BraceletRealResponse.from(real));
      }
      return new BraceletEfficiencyResponse(
          value.percent(),
          value.status().name(),
          value.reasonCode(),
          value.reason(),
          value.lines().stream()
              .map(
                  line ->
                      new BraceletLineEfficiencyResponse(
                          line.text(),
                          line.percent(),
                          line.status().name(),
                          line.reasonCode(),
                          line.reason()))
              .toList(),
          value.ruleVersion(),
          BraceletRealResponse.from(real));
    }
  }

  @Schema(
      description =
          "팔찌 실 효율. status: OK·UNSUPPORTED. OK면 percent가 있고, UNSUPPORTED면 percent는 null(reasonCode에 이유)."
              + " percent 자리수: 딜러는 원본이 이미 % 소수 둘째 자리 내림한 값, 서포터는 원본 값 그대로(반올림 안 함 — 예 13.47857142857143)."
              + " 화면은 둘 다 소수 둘째 자리 반올림(toFixed(2))으로 그린다(딜러는 값 그대로, 서포터 13.48)")
  public record BraceletRealResponse(
      @Schema(
              description = "OK·UNSUPPORTED",
              allowableValues = {"OK", "UNSUPPORTED"},
              example = "OK")
          String status,
      @Schema(
              description =
                  "UNSUPPORTED 이유 코드(열린 값, 모르는 코드는 '준비 중'으로 그림). 지금 값: INPUT_PENDING(점수 입력이 없는 이전 조회 결과 —"
                      + " 다시 조회하면 계산)·ROLE_UNKNOWN(딜러·서포터 판정 못 함)·CHARACTER_DATA_UNREADABLE(무기·아크 패시브·팔찌 등 정보를 읽지 못함 — 팔찌가 없는 것이 아님)·UNAVAILABLE(원문에 팔찌가 없거나 계산"
                      + " 못 함)·GAME_UPDATE_UNSUPPORTED(게임 업데이트로 바뀐 캐릭터 정보, 2부 대비 막기·끄기 스위치가 켜졌을 때나 공식 정보 칸이 바뀐 형태로 와 비우고 읽었을 때만). OK면 null",
              example = "INPUT_PENDING")
          @NullableResponse
          String reasonCode,
      @Schema(description = "이유 문장(로그·디버그용, 화면 문구로 쓰지 않음). OK면 null") @NullableResponse
          String reason,
      @Schema(
              description = "계산 기준 역할(응답의 다른 position과 같은 값). INPUT_PENDING·ROLE_UNKNOWN이면 null",
              allowableValues = {"DEALER", "SUPPORT"},
              example = "DEALER")
          @NullableResponse
          String role,
      @Schema(description = "팔찌 실 효율 %. UNSUPPORTED면 null", example = "11.3") @NullableResponse
          BigDecimal percent,
      @Schema(
              description =
                  "화면 설정 '악마 피해'(기본 꺼짐)를 켰을 때의 팔찌 실 효율 %(자리수는 딜러 percent와 같음). 딜러 OK일 때만 있고, 서포터·UNSUPPORTED면 null",
              example = "14.08")
          @NullableResponse
          BigDecimal devilDamagePercent,
      @Schema(description = "계산 규칙 버전", example = "bracelet-real-v1") String ruleVersion) {
    static BraceletRealResponse from(
        com.loakraken.character.application.BraceletRealEfficiency value) {
      var real =
          value != null
              ? value
              : com.loakraken.character.application.BraceletRealEfficiency.unsupported(
                  "INPUT_PENDING", "점수 입력이 없는 이전 조회 결과라 계산하지 않았어요(다시 조회하면 계산).", null);
      return new BraceletRealResponse(
          real.status().name(),
          real.reasonCode(),
          real.reason(),
          real.role(),
          real.percent(),
          real.devilDamagePercent(),
          real.ruleVersion());
    }
  }

  public record ArkGridEfficiencyResponse(
      @Schema(
              description = "아크 그리드 전체 효율 %(코어 × 젬 옵션, 소수 둘째 자리). UNSUPPORTED면 null",
              example = "38.64")
          @NullableResponse
          BigDecimal percent,
      @Schema(
              description = "코어만의 합 %(Π 코어 배수 − 1, 소수 둘째 자리). 계산하지 못한 코어가 있으면 null",
              example = "32.96")
          @NullableResponse
          BigDecimal coresPercent,
      @Schema(description = "OK 또는 UNSUPPORTED(문자열)", example = "OK") String status,
      @Schema(description = "UNSUPPORTED 이유 코드(시뮬레이터·스펙업과 같은 코드). OK면 null") @NullableResponse
          String reasonCode,
      @Schema(description = "근거 문장 또는 계산하지 않은 이유") String reason,
      @Schema(description = "코어마다 한 줄(공식 슬롯 순서), 마지막에 젬 옵션 합계 한 줄")
          List<ArkGridLineEfficiencyResponse> lines,
      @Schema(description = "계산 규칙 버전") String ruleVersion,
      @Schema(
              description =
                  "젬 실 효율(#520). 위 percent·coresPercent·lines는 '전투력 기여'(공식 전투력 계수)이고, 이것은 원본 점수식의 젬 실 효율"
                      + "(지금 점수가 그 젬 옵션·포인트를 뺀 점수보다 몇 % 높은지)이라 정의가 다르다. 늘 들어 있다.")
          ArkGridRealResponse real) {
    static ArkGridEfficiencyResponse from(
        com.loakraken.character.application.ArkGridEfficiencyService.ArkGridEfficiency value) {
      return from(value, null);
    }

    static ArkGridEfficiencyResponse from(
        com.loakraken.character.application.ArkGridEfficiencyService.ArkGridEfficiency value,
        com.loakraken.character.application.ArkGridRealEfficiency real) {
      if (value == null) return null;
      return new ArkGridEfficiencyResponse(
          value.percent(),
          value.coresPercent(),
          value.status().name(),
          value.reasonCode(),
          value.reason(),
          value.lines().stream()
              .map(
                  line ->
                      new ArkGridLineEfficiencyResponse(
                          line.slotIndex(),
                          line.text(),
                          line.percent(),
                          line.status().name(),
                          line.reasonCode(),
                          line.reason()))
              .toList(),
          value.ruleVersion(),
          ArkGridRealResponse.from(real));
    }
  }

  @Schema(
      description =
          "아크 그리드 젬 실 효율. status: OK·UNSUPPORTED. UNSUPPORTED면 percent·optionsPercent·pointsPercent는 null, options·series는 빈 배열."
              + " 값은 % 소수 둘째 자리 내림")
  public record ArkGridRealResponse(
      @Schema(
              description = "OK·UNSUPPORTED",
              allowableValues = {"OK", "UNSUPPORTED"},
              example = "OK")
          String status,
      @Schema(
              description =
                  "UNSUPPORTED 이유 코드(열린 값, 모르는 코드는 '준비 중'으로 그림). 지금 값: INPUT_PENDING(점수 입력이 없는 이전 조회 결과 —"
                      + " 다시 조회하면 계산)·ROLE_UNKNOWN(딜러·서포터 판정 못 함)·UNAVAILABLE(아크 그리드·무기·아크 패시브가 없거나 계산"
                      + " 못 함)·GAME_UPDATE_UNSUPPORTED(게임 업데이트로 바뀐 캐릭터 정보, 2부 대비 막기·끄기 스위치가 켜졌을 때나 공식 정보 칸이 바뀐 형태로 와 비우고 읽었을 때만). OK면 null",
              example = "INPUT_PENDING")
          @NullableResponse
          String reasonCode,
      @Schema(description = "이유 문장(로그·디버그용, 화면 문구로 쓰지 않음). OK면 null") @NullableResponse
          String reason,
      @Schema(description = "젬 옵션 + 코어 포인트 합 실 효율 %. UNSUPPORTED면 null", example = "4.67")
          @NullableResponse
          BigDecimal percent,
      @Schema(description = "젬 옵션만의 실 효율 %. UNSUPPORTED면 null", example = "3.21") @NullableResponse
          BigDecimal optionsPercent,
      @Schema(description = "젬이 준 코어 포인트(17P 초과분)만의 실 효율 %. UNSUPPORTED면 null", example = "1.41")
          @NullableResponse
          BigDecimal pointsPercent,
      @Schema(description = "젬 옵션 한 줄씩(공식 표기 순서). UNSUPPORTED면 빈 배열")
          List<ArkGridRealOptionResponse> options,
      @Schema(description = "질서·혼돈 계열별(그 계열 젬만 뺀 비). 그 계열 젬이 없거나 젬 구성을 확인할 수 없으면 그 계열은 없음")
          List<ArkGridRealSeriesResponse> series,
      @Schema(description = "계산 규칙 버전", example = "ark-grid-real-v1") String ruleVersion) {
    static ArkGridRealResponse from(
        com.loakraken.character.application.ArkGridRealEfficiency value) {
      var real =
          value != null
              ? value
              : com.loakraken.character.application.ArkGridRealEfficiency.unsupported(
                  "INPUT_PENDING", "점수 입력이 없는 이전 조회 결과라 계산하지 않았어요(다시 조회하면 계산).");
      return new ArkGridRealResponse(
          real.status().name(),
          real.reasonCode(),
          real.reason(),
          real.percent(),
          real.optionsPercent(),
          real.pointsPercent(),
          real.options().stream()
              .map(
                  o ->
                      new ArkGridRealOptionResponse(
                          o.name(), o.level(), o.inGamePercent(), o.percent()))
              .toList(),
          real.series().stream()
              .map(
                  s ->
                      new ArkGridRealSeriesResponse(
                          s.series(),
                          s.percent(),
                          s.optionsPercent(),
                          s.pointsPercent(),
                          s.options().stream()
                              .map(
                                  o ->
                                      new ArkGridRealSeriesOptionResponse(
                                          o.name(), o.level(), o.percent()))
                              .toList()))
              .toList(),
          real.ruleVersion());
    }
  }

  public record ArkGridRealOptionResponse(
      @Schema(description = "젬 옵션 이름(공식 표기)", example = "공격력") String name,
      @Schema(description = "옵션 레벨 합", example = "28") @NullableResponse Integer level,
      @Schema(description = "공식 표기 %(아크 그리드 효과 툴팁). 읽지 못하면 null", example = "1.02")
          @NullableResponse
          BigDecimal inGamePercent,
      @Schema(description = "그 옵션 줄만의 실 효율 %. 계산하지 못한 줄은 null", example = "0.99") @NullableResponse
          BigDecimal percent) {}

  public record ArkGridRealSeriesResponse(
      @Schema(description = "질서 또는 혼돈", example = "질서") String series,
      @Schema(description = "그 계열 젬의 옵션 + 포인트 실 효율 %. 계산하지 못하면 null", example = "2.66")
          @NullableResponse
          BigDecimal percent,
      @Schema(description = "그 계열 젬 옵션만 %. 계산하지 못하면 null") @NullableResponse
          BigDecimal optionsPercent,
      @Schema(description = "그 계열 젬 포인트만 %. 계산하지 못하면 null") @NullableResponse
          BigDecimal pointsPercent,
      @Schema(description = "그 계열 젬이 준 옵션 줄") List<ArkGridRealSeriesOptionResponse> options) {}

  public record ArkGridRealSeriesOptionResponse(
      @Schema(description = "젬 옵션 이름", example = "공격력") String name,
      @Schema(description = "그 계열 젬이 준 옵션 레벨 합", example = "12") @NullableResponse Integer level,
      @Schema(description = "그 계열 젬의 그 옵션만 뺀 실 효율 %. 계산하지 못한 줄은 null") @NullableResponse
          BigDecimal percent) {}

  public record ArkGridLineEfficiencyResponse(
      @Schema(
              description =
                  "코어 줄이면 아크 그리드 슬롯 index(loadout.arkGrid.slots[].index), 젬 옵션 합계 줄이면 null")
          @NullableResponse
          Integer slotIndex,
      @Schema(description = "코어 이름·등급·포인트 또는 '젬 옵션(공격력 Lv.N · …)'") String text,
      @Schema(description = "지금 전투력이 그 줄만 뺀 전투력보다 몇 % 높은지(소수 둘째 자리). UNSUPPORTED면 null")
          @NullableResponse
          BigDecimal percent,
      @Schema(description = "OK 또는 UNSUPPORTED(문자열)") String status,
      @Schema(description = "UNSUPPORTED 이유 코드(시뮬레이터·스펙업과 같은 코드). OK면 null") @NullableResponse
          String reasonCode,
      @Schema(description = "계산하지 않은 이유(OK면 null)") @NullableResponse String reason) {}

  public record BraceletLineEfficiencyResponse(
      @Schema(description = "공식 팔찌 효과 문구(팔찌 도약 줄은 '팔찌 도약 +N')") String text,
      @Schema(description = "지금 전투력이 그 줄만 뺀 전투력보다 몇 % 높은지(소수 둘째 자리). UNSUPPORTED면 null")
          @NullableResponse
          BigDecimal percent,
      @Schema(description = "OK 또는 UNSUPPORTED(문자열)") String status,
      @NullableResponse String reasonCode,
      @Schema(description = "계산하지 않은 이유(OK면 null)") @NullableResponse String reason) {}
}
