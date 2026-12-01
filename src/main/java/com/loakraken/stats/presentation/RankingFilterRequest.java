package com.loakraken.stats.presentation;

import com.loakraken.stats.domain.StatsConditions;
import com.loakraken.stats.domain.StatsRules;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * 랭킹 필터. {@link StatsFilterRequest}와 같고 직업만 여러 개를 받는다(className=A&className=B, 직업군 필터, PM 총괄
 * 12-01). 직업이 하나면 지금과 똑같다(모르는 직업이어도 지금처럼 빈 순위). 둘 이상이면 모두 알려진 직업이어야 하고 아니면 400이다. 개수는 알려진 직업 수까지.
 */
public record RankingFilterRequest(
    @Size(max = 32) @Pattern(regexp = "[\\p{L}\\p{N}]+") @Schema(description = "서버명. 생략하면 전체")
        String server,
    @Schema(
            description =
                "DEALER 또는 SUPPORT. 생략하면 전체. 캐릭터의 관측 역할(행의 position, 원정대 목록 역할과 같은 값)로 거른다. 역할 기록이 없는 캐릭터는 role을 주면 빠진다. 직업(className 여러 개)·길드와 함께 쓸 수 있다. 다른 값은 400 INVALID_REQUEST")
        StatsRules.Role role,
    @Size(max = 64)
        @Schema(
            description =
                "직업명. 생략하면 전체. 여러 번 주면(className=A&className=B) 그 직업들 가운데에서 순위(직업군). 하나면 예전과 같고, 둘 이상이면 모두 알려진 직업이어야 한다(아니면 400 INVALID_REQUEST). 직업 각인(classEngraving)은 직업 하나일 때만")
        List<@Size(max = 32) @Pattern(regexp = "[\\p{L}\\p{N}]+") String> className,
    @Schema(description = "최근 확인 기간(일): 7, 30, 90", defaultValue = "30") Integer activeDays,
    @DecimalMin("0") @DecimalMax("2000") @Schema(description = "최소 아이템 레벨", defaultValue = "1640")
        BigDecimal itemLevelMin,
    @DecimalMin("0") @DecimalMax("2000") BigDecimal itemLevelMax,
    @DecimalMin("0") @DecimalMax("100000") BigDecimal combatPowerMin,
    @DecimalMin("0") @DecimalMax("100000") BigDecimal combatPowerMax,
    @Schema(description = "원정대(같은 서버) 대표 캐릭터(아이템 레벨 최고)만", defaultValue = "false")
        Boolean representativeOnly,
    @Size(max = 64)
        @Pattern(regexp = "\\s*[\\p{L}\\p{N}]+\\s*")
        @Schema(
            description =
                "길드 이름(대소문자 구분 없음). 길드 이름은 서버마다 하나라 server와 함께만 받는다(아니면 400 INVALID_REQUEST). 캐릭터의 길드는 그 캐릭터를 마지막으로 조회·수집한 때의 공식 프로필 값이다. 주면 행에 guildName이 붙는다")
        String guild) {

  @AssertTrue(message = "activeDays는 7, 30, 90 중 하나입니다.")
  @Schema(hidden = true)
  public boolean isActiveDaysAllowed() {
    return activeDays == null || StatsRules.ACTIVE_DAYS.contains(activeDays);
  }

  /**
   * 조건으로 바꾼다. 직업이 둘 이상이면 모두 known 안이어야 하고(아니면 400), 개수는 known 크기까지다. 하나면 {@link
   * StatsFilterRequest}와 같은 조건(검사 없음)이다.
   */
  public StatsConditions toConditions(Set<String> known) {
    var names =
        className == null
            ? List.<String>of()
            : className.stream()
                .filter(name -> name != null && !name.isBlank())
                .distinct()
                .toList();
    var single = names.size() == 1 ? names.getFirst() : null;
    var conditions =
        new StatsFilterRequest(
                server,
                role,
                single,
                activeDays,
                itemLevelMin,
                itemLevelMax,
                combatPowerMin,
                combatPowerMax,
                representativeOnly)
            .toConditions();
    // 길드는 서버와 함께만(길드 이름은 서버마다 하나, PM 총괄 12-01).
    if (guild != null && !guild.isBlank()) {
      if (conditions.server() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
      conditions = conditions.withGuild(guild);
    }
    if (names.size() <= 1) return conditions;
    if (names.size() > known.size() || !known.containsAll(names))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    return conditions.withClassNames(names);
  }
}
