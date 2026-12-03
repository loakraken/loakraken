package com.loakraken.character.presentation;

import com.loakraken.character.application.CritSpeedService;
import com.loakraken.character.domain.CritSpeedCalculation;
import com.loakraken.common.api.NullableResponse;
import com.loakraken.common.api.OptionalResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Schema(description = "치명타·공이속 계산. 관측(OBSERVED)과 가정(ASSUMED) 출처를 분리합니다. 값은 % 단위입니다.")
public record CritSpeedResponse(
    @Schema(description = "계산 규칙 버전") String ruleVersion,
    String characterName,
    @NullableResponse String className,
    @Schema(description = "캐릭터 원천 수집 시각(캐시 적중 시 원래 시각)") Instant fetchedAt,
    @Schema(description = "합산한 출처. text는 공식 원문 또는 가정 설명") List<CritSpeedSourceResponse> sources,
    CritSpeedCritResponse crit,
    CritSpeedSpeedResponse speed,
    @Schema(description = "계산에서 제외했거나 근사한 항목") List<String> limitations,
    @Schema(
            description =
                "스킬별 치명타 적중률(레벨 2 이상 스킬, 이름순). base(crit.observedRate) + 백 어택 +10 + 선택 트라이포드 치명타 적중률 합. 가정 입력은 더하지 않는다")
        List<CritSpeedSkillResponse> skills,
    @Schema(
            description =
                "켜고 끌 수 있는 효과(이 캐릭터에 해당하는 것만). 요청 assumptions.toggles에 key로 넣어 바꾼다. coreState=true는 기본 켬")
        List<CritSpeedToggleResponse> toggles) {

  static CritSpeedResponse from(CritSpeedService.CritSpeedResult value) {
    var result = value.result();
    var crit = result.crit();
    var thorn = crit.bluntThorn();
    var speed = result.speed();
    var supersonic = speed.supersonic();
    return new CritSpeedResponse(
        result.ruleVersion(),
        value.characterName(),
        value.className(),
        value.fetchedAt(),
        result.sources().stream().map(CritSpeedSourceResponse::from).toList(),
        new CritSpeedCritResponse(
            crit.critStat(),
            crit.observedRate(),
            crit.assumedRate(),
            crit.totalRate(),
            crit.effectiveRate(),
            new CritSpeedBluntThornResponse(
                thorn.source(),
                thorn.rule().level(),
                thorn.rule().baseEvolutionDamage(),
                thorn.rule().critCap(),
                thorn.rule().conversionPercent(),
                thorn.rule().maxEvolutionDamage(),
                thorn.optimalCritRate(),
                thorn.evolutionDamage(),
                thorn.effectiveCritRate()),
            crit.targets().stream()
                .map(
                    target ->
                        new CritSpeedTargetResponse(
                            target.key(),
                            target.targetRate(),
                            target.requiredCritStat(),
                            target.requiredAdditionalCritStat(),
                            target.reached()))
                .toList(),
            crit.critStatPerPercent(),
            new CritSpeedCritDamageResponse(
                crit.damage().base(),
                crit.damage().observed(),
                crit.damage().total(),
                crit.damage().assumed(),
                crit.damage().skillLimited(),
                crit.damage().skillUnconfirmed().stream()
                    .map(CritSpeedSkillTripodResponse::from)
                    .toList(),
                crit.damage().skillExcludedNote()),
            crit.unavailableReason(),
            crit.mainSkillRate(),
            crit.mainSkillCount(),
            crit.skillLimitedRate()),
        new CritSpeedSpeedResponse(
            speed.swiftnessStat(),
            speed.cap(),
            CritSpeedAxisResponse.from(speed.attack()),
            CritSpeedAxisResponse.from(speed.move()),
            new CritSpeedSupersonicResponse(
                supersonic.source(),
                supersonic.rule().level(),
                supersonic.rule().conversionPercent(),
                supersonic.rule().overCapBonus(),
                supersonic.rule().overCapConversionPercent(),
                supersonic.rule().maxEvolutionDamage(),
                supersonic.optimalSpeed(),
                supersonic.requiredSwiftness(),
                supersonic.requiredAdditionalSwiftness(),
                supersonic.evolutionDamage()),
            speed.swiftnessPerPercent(),
            speed.swiftnessTable().stream()
                .map(
                    row ->
                        new CritSpeedSwiftnessRowResponse(
                            row.swiftness(),
                            row.attack(),
                            row.move(),
                            row.attackEffective(),
                            row.moveEffective(),
                            row.supersonicEvolutionDamage(),
                            row.current(),
                            row.optimal()))
                .toList(),
            speed.unavailableReason()),
        result.limitations(),
        result.skills().stream().map(CritSpeedSkillResponse::from).toList(),
        result.toggles().stream().map(CritSpeedToggleResponse::from).toList());
  }

  public record CritSpeedToggleResponse(
      @Schema(
              description =
                  "요청 assumptions.toggles 키(노드·버프·트라이포드 이름). 한 key가 축마다 여러 행(예: 광기 ATTACK_SPEED·MOVE_SPEED, 폭주 CRIT·공이속)을 가질 수 있고, 요청 key 하나로 함께 켜고 끈다")
          String key,
      @Schema(description = "화면 표시 이름(예: 악마화 상태 가정)") String label,
      @Schema(description = "켜면 더하는 축: CRIT(치명타 적중률) 또는 CRIT_DAMAGE(치명타 피해)")
          CritSpeedCalculation.Axis axis,
      @Schema(description = "직업 핵심 상태·자기 버프면 true(기본 켬), 상황 조건이면 false(기본 끔)") boolean coreState,
      @Schema(description = "이번 계산에서 켰는지. 동시에 적용되지 않는 효과와 함께 켜면 한쪽만 true") boolean on,
      @Schema(description = "켜면 axis에 더하는 값(%)") BigDecimal value,
      @Schema(description = "공식 원문 또는 근거") String text,
      @Schema(
              description =
                  "일부 스킬에만 붙는 효과면 true(예: 진격 태세 중 랜스 스킬). 켜면 합계에 넣고, 축별 합은 crit.skillLimitedRate·crit.damage.skillLimited·speed.*.skillLimited")
          @OptionalResponse
          boolean skillLimited) {
    static CritSpeedToggleResponse from(CritSpeedCalculation.ToggleState toggle) {
      return new CritSpeedToggleResponse(
          toggle.key(),
          toggle.label(),
          toggle.axis(),
          toggle.coreState(),
          toggle.on(),
          toggle.value(),
          toggle.text(),
          toggle.skillLimited());
    }
  }

  public record CritSpeedSkillResponse(
      String name,
      @Schema(description = "BACK_ATTACK·HEAD_ATTACK·NONE. 모르면 null") @NullableResponse
          com.loakraken.character.domain.CharacterLoadout.AttackType attackType,
      @Schema(description = "crit.observedRate") BigDecimal base,
      @Schema(description = "백 어택이면 10, 아니면 0. 공격 타입을 모르면 null") @NullableResponse
          BigDecimal backAttack,
      @Schema(description = "선택 트라이포드 치명타 적중률 합. 갱신 전 캐시라 문구가 없으면 null") @NullableResponse
          BigDecimal tripod,
      @Schema(description = "base + backAttack + tripod. 하나라도 null이면 null") @NullableResponse
          BigDecimal total,
      @Schema(description = "total에 상한(100, 뭉툭한 가시 장착 시 그 상한) 적용") @NullableResponse
          BigDecimal effective,
      @Schema(description = "합산한 트라이포드") List<CritSpeedSkillTripodResponse> tripods,
      @Schema(
              description =
                  "조건부 문구라 합산하지 않은 트라이포드: 다른 대상의 치명타 적중률('…의 치명타 적중률', '스킬 및 스택트 효과의'는 제외), '…상태에서'·'…일 때', 스킬 밖 조건(생명력·파티). 스킬을 쓰는 방법으로 맞추는 '…시' 조건은 tripods에 condition과 함께 더한다")
          List<CritSpeedSkillTripodResponse> conditional,
      @Schema(description = "이 스킬에만 붙는 아크 패시브 노드 치명타 적중률 합(예: 관통 필살 → 적룡필살)") BigDecimal node,
      @Schema(description = "합산한 스킬 한정 노드(공식 문구 포함)") List<CritSpeedSkillTripodResponse> nodes,
      @Schema(
              description =
                  "이 스킬의 치명타 피해(%): 기본 치명타 피해 + 이 스킬에만 붙는 노드·코어(예: 분노의 망치 → 해방 스킬, 일격 → 방향성 공격 스킬) + damageTripod(트라이포드 문구를 못 읽었으면 트라이포드 몫 없이)")
          BigDecimal damage,
      @Schema(description = "합산한 스킬 한정 치명타 피해 노드·코어(공식 문구 포함)")
          List<CritSpeedSkillTripodResponse> damageNodes,
      @Schema(description = "합산한 선택 트라이포드 치명타 피해 합. 갱신 전 캐시라 트라이포드 문구가 없으면 null")
          @NullableResponse
          @OptionalResponse
          BigDecimal damageTripod,
      @Schema(
              description =
                  "합산한 트라이포드 치명타 피해(스킬을 쓰는 방법으로 맞추는 조건이면 condition, 보스 대상 가정은 그 가정). 없으면 빈 목록")
          @OptionalResponse
          List<CritSpeedSkillTripodResponse> damageTripods,
      @Schema(
              description =
                  "조건부라 합산하지 않은 트라이포드 치명타 피해(확률로 걸리는 효과, 다른 대상, '…상태에서'·'…일 때' 등). condition에 조건이 늘 있다")
          @OptionalResponse
          List<CritSpeedSkillTripodResponse> damageConditional,
      @Schema(
              description =
                  "이 스킬의 기본 치명타 피해(%): 200 + 관측 + 켠 자기 상태 가정(직업 상태·직업 버프·자기 상황 토글, 예: 단련·팔찌 8초). damage = damageBase + damageTripod(null이면 0) + damageNodes 값 합. 바깥 가정(crit.damage.skillExcludedNote)은 들지 않는다")
          @OptionalResponse
          BigDecimal damageBase,
      @Schema(
              description =
                  "보석 반영 쿨타임(초, 소수 둘째 자리). 캐릭터 응답 skills[].cooldown.cooldownWithGemsSec와 같은 값(같은 계산, 같은 원문): 공식 재사용 대기시간 × (1 − 이 스킬 보석의 재사용 대기시간 감소 합/100). 제목 줄에 재사용 대기시간이 없으면(갱신 전 캐시 등) null",
              example = "6.72")
          @NullableResponse
          @OptionalResponse
          BigDecimal cooldownWithGemsSec) {
    static CritSpeedSkillResponse from(CritSpeedCalculation.SkillCrit skill) {
      return new CritSpeedSkillResponse(
          skill.name(),
          skill.attackType(),
          skill.base(),
          skill.backAttack(),
          skill.tripod(),
          skill.total(),
          skill.effective(),
          skill.tripods().stream().map(CritSpeedSkillTripodResponse::from).toList(),
          skill.conditional().stream().map(CritSpeedSkillTripodResponse::from).toList(),
          skill.node(),
          skill.nodes().stream().map(CritSpeedSkillTripodResponse::from).toList(),
          skill.damage(),
          skill.damageNodes().stream().map(CritSpeedSkillTripodResponse::from).toList(),
          skill.damageTripod(),
          skill.damageTripods().stream().map(CritSpeedSkillTripodResponse::from).toList(),
          skill.damageConditional().stream().map(CritSpeedSkillTripodResponse::from).toList(),
          skill.damageBase(),
          skill.cooldownWithGemsSec());
    }
  }

  public record CritSpeedSkillTripodResponse(
      String name,
      @Schema(description = "증가 값(%): 치명타 적중률 행이면 적중률, 치명타 피해 행(damage*·skillUnconfirmed)이면 치명타 피해")
          BigDecimal value,
      @Schema(description = "공식 트라이포드 효과 문구") String text,
      @Schema(
              description =
                  "더했지만 스킬을 쓰는 방법으로 맞추는 조건이 있으면 그 조건(예: '퍼펙트 존 성공 시', '차지 완료 가정', \"'운명: 연파' 효과 중\"). 조건이 없으면 null",
              example = "퍼펙트 존 성공 시")
          @NullableResponse
          String condition) {
    static CritSpeedSkillTripodResponse from(CritSpeedCalculation.SkillTripod tripod) {
      return new CritSpeedSkillTripodResponse(
          tripod.name(), tripod.value(), tripod.text(), tripod.condition());
    }
  }

  public record CritSpeedSourceResponse(
      CritSpeedCalculation.Kind kind,
      CritSpeedCalculation.Category category,
      CritSpeedCalculation.Axis axis,
      @NullableResponse String name,
      BigDecimal value,
      @NullableResponse String text) {
    static CritSpeedSourceResponse from(CritSpeedCalculation.Source source) {
      return new CritSpeedSourceResponse(
          source.kind(),
          source.category(),
          source.axis(),
          source.name(),
          source.value(),
          source.text());
    }
  }

  public record CritSpeedCritResponse(
      @Schema(description = "프로필 치명 스탯. 알 수 없으면 null") @NullableResponse Integer critStat,
      BigDecimal observedRate,
      BigDecimal assumedRate,
      @Schema(description = "관측+가정 치명타 적중률(상한 적용 전)") BigDecimal totalRate,
      @Schema(description = "실제 적용 치명타 적중률. 뭉툭한 가시 장착 시 그 상한, 아니면 100%") BigDecimal effectiveRate,
      CritSpeedBluntThornResponse bluntThorn,
      @Schema(description = "CRIT_100: 치적 100%, BLUNT_THORN_OPTIMAL: 뭉툭한 가시 최대 진화형 피해 도달")
          List<CritSpeedTargetResponse> targets,
      @Schema(description = "치명타 적중률 1%당 치명 스탯(27.944)") BigDecimal critStatPerPercent,
      @Schema(description = "치명타 피해(%). 기본 200 + 관측 출처(axis=CRIT_DAMAGE) 합. 스킬 한정 문구 제외")
          CritSpeedCritDamageResponse damage,
      @Schema(
              description =
                  "치명 스탯(수치·Tooltip)을 읽지 못해 치명타 적중률을 계산하지 않았을 때 이유. 있으면 적중률·목표·스킬별 치명타 적중률은 스탯이 빠진 값이라 표시하지 않는다. 계산했으면 null")
          @NullableResponse
          String unavailableReason,
      @Schema(
              description =
                  "주력 스킬 치명타 적중률: 가장 많은 스킬이 같은 skills[].total(같은 수면 낮은 값) + skills[].total에 없는 켠 가정(시너지·펫·서포터·자기 시너지 등, 백어택·트라이포드 가정 제외). 주력 스킬이 전투 스킬 목록 밖인 빌드(예: 포격 스킬)는 시트 쪽 값(관측 + 켠 가정, 백어택·트라이포드 가정 제외). targets는 이 값으로 잰다. 스킬을 모르면 null이고 targets는 totalRate로 잰다")
          @NullableResponse
          @OptionalResponse
          BigDecimal mainSkillRate,
      @Schema(description = "mainSkillRate를 같이 쓰는 스킬 수. 스킬을 모르거나 주력 스킬이 목록 밖이면 null")
          @NullableResponse
          @OptionalResponse
          Integer mainSkillCount,
      @Schema(description = "켠 스킬 한정 치명타 적중률 토글 합(totalRate에 포함). 없으면 null")
          @NullableResponse
          @OptionalResponse
          BigDecimal skillLimitedRate) {}

  public record CritSpeedCritDamageResponse(
      @Schema(description = "기본 치명타 피해(200)") BigDecimal base,
      @Schema(description = "관측 출처 합") BigDecimal observed,
      @Schema(description = "base + observed + assumed(켠 토글 등 가정 출처, 스킬 한정 토글 포함)")
          BigDecimal total,
      @Schema(description = "가정 출처 합(켠 치명타 피해 토글 등, 없으면 0)") BigDecimal assumed,
      @Schema(description = "켠 스킬 한정 치명타 피해 토글 합(total에 포함). 없으면 null")
          @NullableResponse
          @OptionalResponse
          BigDecimal skillLimited,
      @Schema(
              description =
                  "소속 스킬을 공식 자료로 가릴 수 없는 분류(포격 스킬, 핸드건 및 라이플 스킬)의 치명타 피해: 어느 스킬에도 넣지 않았고 condition에 이유를 담는다. 없으면 빈 목록")
          @OptionalResponse
          List<CritSpeedSkillTripodResponse> skillUnconfirmed,
      @Schema(
              description =
                  "켠 치명타 피해 가정 가운데 skills[].damage에 넣지 않은 바깥 가정을 알리는 문장. 사용자 자신의 상태 가정(직업 상태·직업 버프·자기 상황 토글, 예: 단련·팔찌 8초)은 스킬별 기본에, 분류 한정 토글(예: 해방 스킬·랜스 스킬)은 그 스킬 노드 몫에 들어 있어 빠진다. 없으면 null",
              example = "켠 가정(바깥 가정 이름) 치명타 피해 +10%는 스킬별 값에 넣지 않았어요.")
          @NullableResponse
          @OptionalResponse
          String skillExcludedNote) {}

  public record CritSpeedBluntThornResponse(
      @Schema(description = "EQUIPPED_NODE: 장착 노드 공식 문구, REFERENCE_LEVEL_2: 미장착이라 공식 Lv.2 문구 기준")
          CritSpeedCalculation.NodeSource source,
      @NullableResponse Integer level,
      BigDecimal baseEvolutionDamage,
      BigDecimal critCap,
      @Schema(description = "상한 초과 치적의 진화형 피해 전환 비율 %") BigDecimal conversionPercent,
      BigDecimal maxEvolutionDamage,
      BigDecimal optimalCritRate,
      @Schema(description = "현재 totalRate에서의 노드 진화형 피해") BigDecimal evolutionDamage,
      @Schema(description = "노드 장착 시 적용 치적") BigDecimal effectiveCritRate) {}

  @Schema(description = "치명타 목표. crit.mainSkillRate가 있으면 그 값으로, 없으면 totalRate로 잰다(필요 스탯 올림)")
  public record CritSpeedTargetResponse(
      String key,
      BigDecimal targetRate,
      @Schema(description = "목표에 필요한 치명 스탯 총량. 치명 스탯을 모르면 null") @NullableResponse
          Integer requiredCritStat,
      @Schema(description = "추가로 필요한 치명(올림)") int requiredAdditionalCritStat,
      boolean reached) {}

  public record CritSpeedSpeedResponse(
      @NullableResponse Integer swiftnessStat,
      @Schema(description = "공격·이동 속도 증가 상한(%)") BigDecimal cap,
      CritSpeedAxisResponse attack,
      CritSpeedAxisResponse move,
      CritSpeedSupersonicResponse supersonic,
      @Schema(description = "공격·이동 속도 1%당 신속 스탯(58.22)") BigDecimal swiftnessPerPercent,
      @Schema(description = "신속 스탯별 공이속 표. 0부터 200 간격, 현재값·최적값 행 포함(최대 4000)")
          List<CritSpeedSwiftnessRowResponse> swiftnessTable,
      @Schema(
              description =
                  "신속 스탯(수치·Tooltip)을 읽지 못해 공격·이동 속도를 계산하지 않았을 때 이유. 있으면 속도·음속 돌파 값은 스탯이 빠진 값이라 표시하지 않는다. 계산했으면 null")
          @NullableResponse
          String unavailableReason) {}

  public record CritSpeedSwiftnessRowResponse(
      int swiftness,
      @Schema(description = "신속 외 출처(관측+가정)를 더한 공격 속도 증가 %") BigDecimal attack,
      BigDecimal move,
      @Schema(description = "상한 적용") BigDecimal attackEffective,
      BigDecimal moveEffective,
      @Schema(description = "음속 돌파 진화형 피해(장착 노드 또는 Lv.2 기준값)") BigDecimal supersonicEvolutionDamage,
      @Schema(description = "현재 신속 행") boolean current,
      @Schema(description = "음속 돌파 최적 신속 행") boolean optimal) {}

  public record CritSpeedAxisResponse(
      BigDecimal observed,
      BigDecimal assumed,
      BigDecimal total,
      @Schema(description = "상한 적용") BigDecimal effective,
      @Schema(description = "켠 스킬 한정 토글 합(total에 포함). 없으면 null") @NullableResponse @OptionalResponse
          BigDecimal skillLimited) {
    static CritSpeedAxisResponse from(CritSpeedCalculation.SpeedAxis axis) {
      return new CritSpeedAxisResponse(
          axis.observed(), axis.assumed(), axis.total(), axis.effective(), axis.skillLimited());
    }
  }

  public record CritSpeedSupersonicResponse(
      CritSpeedCalculation.NodeSource source,
      @NullableResponse Integer level,
      @Schema(description = "상한 이내 공격·이동 속도 증가량의 진화형 피해 전환 %") BigDecimal conversionPercent,
      @Schema(description = "둘 다 상한 초과 시 추가 진화형 피해") BigDecimal overCapBonus,
      @Schema(description = "상한 초과분의 진화형 피해 전환 %") BigDecimal overCapConversionPercent,
      BigDecimal maxEvolutionDamage,
      @Schema(description = "공격·이동 속도를 같게 올릴 때 최대 진화형 피해에 닿는 속도 증가량") BigDecimal optimalSpeed,
      @Schema(description = "optimalSpeed에 필요한 신속 총량. 신속 스탯을 모르면 null") @NullableResponse
          Integer requiredSwiftness,
      int requiredAdditionalSwiftness,
      @Schema(description = "현재 속도에서의 노드 진화형 피해") BigDecimal evolutionDamage) {}
}
