package com.loakraken.character.application;

import com.loakraken.character.domain.CharacterSibling;
import com.loakraken.common.api.BusinessException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/**
 * 원정대 캐릭터별 전투력(L19).
 *
 * <p>조회는 원정대 목록 캐시(/siblings와 같은 캐시, 없으면 공식 1회)와 우리 DB 기록만 쓴다. 불러오기는 사용자가 누를 때만, 기록이 없거나 오래된(기본
 * 24시간) 캐릭터를 아이템 레벨 높은 순으로 최대 12명 공식 프로필 API(전투력 포함, 2026-10-12 확인)로 부르고 검색과 같은 기록 경로로 저장한다. 같은
 * 원정대는 한 번으로 묶고(single-flight) 끝나면 10분 쿨다운을 둔다. 공식 호출은 사용자 몫 30을 남기는 쪽으로만 하고, 모자라면 받은 만큼만 저장해 부분
 * 결과를 준다.
 *
 * <p>처리정지 목록 캐릭터도 불러오기 때는 다른 캐릭터와 똑같이 공식 값을 받는다. 다만 기록하지 않고, 받은 값은 5분 임시 값으로만 응답에 쓰며(처리방침 6항), 값 없는
 * '불러옴' 표시를 24시간 둔다. 그래서 응답·fetched·remaining과 다음 불러오기 대상이 다른 캐릭터와 구별되지 않는다(B5, 보안 3회차 판정 b).
 * 조회(view)에서는 임시 값이 끝나면(5분) 기록 없는 캐릭터와 같다.
 */
@Service
public class RosterCombatPowerService {
  private static final Set<CharacterErrorCode> STOP_ON =
      Set.of(
          CharacterErrorCode.LOST_ARK_RATE_LIMITED,
          CharacterErrorCode.LOST_ARK_API_TIMEOUT,
          CharacterErrorCode.LOST_ARK_API_ERROR,
          CharacterErrorCode.LOST_ARK_NOT_CONFIGURED);
  private final CharacterQueryService queries;
  private final CharacterDetailsPort details;
  private final RosterCombatPowerPort records;
  private final RosterRefreshCooldownPort cooldown;
  private final CharacterHistoryService history;
  private final CharacterStopList stopList;
  private final CharacterMetrics metrics;
  private final RosterCombatPowerPolicy policy;
  private final RosterTransientPort transients;
  private final Clock clock;
  private final com.loakraken.common.lostark.LostArkRequestGate gate;
  private final SingleFlight<Refresh> flights = new SingleFlight<>();

  public RosterCombatPowerService(
      CharacterQueryService queries,
      CharacterDetailsPort details,
      RosterCombatPowerPort records,
      RosterRefreshCooldownPort cooldown,
      CharacterHistoryService history,
      CharacterStopList stopList,
      CharacterMetrics metrics,
      RosterCombatPowerPolicy policy,
      RosterTransientPort transients,
      Clock clock,
      com.loakraken.common.lostark.LostArkRequestGate gate) {
    this.gate = gate;
    this.transients = transients;
    this.queries = queries;
    this.details = details;
    this.records = records;
    this.cooldown = cooldown;
    this.history = history;
    this.stopList = stopList;
    this.metrics = metrics;
    this.policy = policy;
    this.clock = clock;
  }

  /**
   * 원정대 한 캐릭터의 공식 원정대 값과 우리 DB 전투력 기록. 기록이 없으면 combatPower·observedAt·bestCombatPower가 null(처리정지도
   * 같다, B5).
   */
  public record Item(
      String characterName,
      String serverName,
      String className,
      BigDecimal itemLevel,
      BigDecimal combatPower,
      Instant combatPowerObservedAt,
      BigDecimal bestCombatPower,
      boolean previousEra) {}

  public record View(List<Item> items, int missingCount, Instant refreshAvailableAt) {}

  public record Refresh(List<Item> items, int fetched, int remaining, Instant refreshAvailableAt) {}

  public View view(String characterName) {
    var roster = roster(characterName);
    var items = items(roster);
    var left = cooldown.remaining(roster.key()).orElse(null);
    // missingCount는 null 줄 수 그대로다. 처리정지를 빼면 그 자체로 처리정지가 드러난다(PM-백엔드 #410 정정).
    return new View(
        items,
        (int) items.stream().filter(item -> item.combatPower() == null).count(),
        left == null ? null : clock.instant().plus(left));
  }

  public Refresh refresh(String characterName) {
    // 표시 비밀값이 없으면 처리정지 대원만 매번 다시 대상이 되어 숫자로 드러나므로 열지 않는다.
    if (!policy.markerConfigured())
      throw new CharacterException(CharacterErrorCode.ROSTER_REFRESH_UNAVAILABLE);
    var roster = roster(characterName);
    return flights.run(roster.key(), () -> fetch(roster));
  }

  private Refresh fetch(Roster roster) {
    // 기록하지 않은 캐릭터를 staleAfter 안에 이미 불렀으면 기록 있는 캐릭터처럼 대상에서 뺀다. 표시를 못 읽으면 처리정지 대원만 다시 대상이
    // 되므로 공식 호출·쿨다운 전에 503으로 멈춘다(fail closed).
    Set<String> marked;
    try {
      marked = transients.marked(roster.serverName(), roster.members().keySet());
    } catch (DataAccessException exception) {
      throw new CharacterException(CharacterErrorCode.CHARACTER_CACHE_UNAVAILABLE);
    }
    var wait = cooldown.acquire(roster.key(), policy.cooldown());
    if (wait.isPresent()) {
      metrics.rosterRefresh("cooldown");
      throw new CharacterException(CharacterErrorCode.ROSTER_REFRESH_COOLDOWN, wait.get());
    }
    var now = clock.instant();
    var known = known(roster);
    var staleBefore = now.minus(policy.staleAfter());
    var targets =
        roster.members().values().stream()
            .filter(
                member -> {
                  var record = known.get(member.characterName());
                  if (record == null) return !marked.contains(member.characterName());
                  return record.observedAt() == null || record.observedAt().isBefore(staleBefore);
                })
            .sorted(
                Comparator.comparing(
                        (CharacterSibling member) ->
                            member.itemLevel() == null ? BigDecimal.ZERO : member.itemLevel())
                    .reversed()
                    .thenComparing(CharacterSibling::characterName))
            .toList();
    int fetched = 0;
    int attempted = 0;
    boolean stopped = false;
    boolean unavailable = false;
    for (var target : targets) {
      if (attempted == policy.maxTargets()) break;
      // 방문자 한 명의 분당 공식 칸을 다 쓰지 않게, 남은 칸이 적으면 멈추고 나머지는 다음 분으로(remaining, #614).
      if (!gate.bulkMayContinue()) {
        stopped = true;
        break;
      }
      attempted++;
      try {
        // 처리정지 목록도 다른 캐릭터와 똑같이 부른다(호출 수·fetched가 같아야 숫자로 드러나지 않음, B5).
        var profile = details.fetchProfile(target.characterName(), policy.reserve());
        if (profile != null) {
          var at = clock.instant();
          if (stopList.recordable(profile.characterName(), profile.serverName()))
            history.record(profile, at);
          else {
            // 기록하지 않는다. 받은 값은 5분 임시 값으로만 응답에 쓰고, 값 없는 표시로 다음 대상 선정을 같게 한다.
            // 못 쓰면 이 응답과 다음 대상 선정에서 처리정지 대원만 달라지므로 성공으로 내지 않는다(아래에서 503).
            try {
              transients.put(
                  roster.serverName(),
                  target.characterName(),
                  new RosterTransientPort.Value(profile.combatPower(), at),
                  policy.transientTtl());
              transients.mark(roster.serverName(), target.characterName(), policy.staleAfter());
            } catch (DataAccessException exception) {
              unavailable = true;
              break;
            }
          }
        }
        fetched++;
      } catch (BusinessException exception) {
        // 사용자 몫이 모자라거나 공식 장애면 받은 만큼만 두고 멈춘다. 없는 캐릭터 등은 건너뛴다.
        if (exception.errorCode() instanceof CharacterErrorCode code && !STOP_ON.contains(code))
          continue;
        stopped = true;
        attempted--;
        break;
      }
    }
    if (unavailable) {
      // 이미 쓴 공식 호출 몫이 있으므로 쿨다운은 그대로 둔다.
      metrics.rosterRefresh("unavailable");
      throw new CharacterException(CharacterErrorCode.CHARACTER_CACHE_UNAVAILABLE);
    }
    int remaining = targets.size() - attempted;
    var availableAt = now.plus(policy.cooldown());
    if (stopped && fetched == 0) {
      // 한 명도 못 불렀으면 쿨다운을 풀어 바로 다시 누를 수 있게 한다.
      cooldown.release(roster.key());
      availableAt = null;
    }
    metrics.rosterRefresh(stopped || remaining > 0 ? (fetched == 0 ? "limited" : "partial") : "ok");
    List<Item> items;
    try {
      items = items(roster, true);
    } catch (DataAccessException exception) {
      // 방금 쓴 임시 값을 못 읽으면 처리정지 대원만 비므로 성공으로 내지 않는다.
      throw new CharacterException(CharacterErrorCode.CHARACTER_CACHE_UNAVAILABLE);
    }
    return new Refresh(items, fetched, remaining, availableAt);
  }

  private List<Item> items(Roster roster) {
    return items(roster, false);
  }

  /**
   * @param strict true면 임시 값 읽기 실패를 그대로 던진다(불러오기). false면 없는 값으로 둔다(조회: 5분 뒤와 같은 모양, 판정 ① 수용 범위).
   */
  private List<Item> items(Roster roster, boolean strict) {
    var all = records(roster);
    var known = current(all);
    var previous = new java.util.HashSet<>(all.keySet());
    previous.removeAll(known.keySet());
    // 기록이 없는 캐릭터만 임시 값을 본다(처리정지 목록을 불러온 지 5분 안). 모양은 기록을 처음 남긴 캐릭터와 같다(최고 = 지금 값).
    var missing = new java.util.HashSet<>(roster.members().keySet());
    missing.removeAll(known.keySet());
    Map<String, RosterTransientPort.Value> temporary = Map.of();
    if (policy.markerConfigured() && !missing.isEmpty()) {
      try {
        temporary = transients.find(roster.serverName(), missing);
      } catch (DataAccessException exception) {
        if (strict) throw exception;
      }
    }
    var items = new ArrayList<Item>();
    for (var member : roster.members().values()) {
      var record = known.get(member.characterName());
      var value = record == null ? temporary.get(member.characterName()) : null;
      if (value != null) {
        items.add(
            new Item(
                member.characterName(),
                member.serverName(),
                member.className(),
                member.itemLevel(),
                power(value.combatPower()),
                value.combatPower() == null ? null : observedAt(value.observedAt()),
                power(value.combatPower()),
                false));
        continue;
      }
      items.add(
          new Item(
              member.characterName(),
              member.serverName(),
              member.className(),
              member.itemLevel(),
              record == null ? null : power(record.combatPower()),
              record == null ? null : observedAt(record.observedAt()),
              record == null ? null : power(record.bestCombatPower()),
              record == null && previous.contains(member.characterName())));
    }
    return List.copyOf(items);
  }

  /**
   * 응답의 관측 시각은 모든 대원을 밀리초로 자른다. 임시 값(밀리초로 저장)과 DB 기록(마이크로초)의 자릿수가 달라 대원의 종류가 응답 모양으로 드러나지 않게
   * 한다(B5).
   */
  static java.time.Instant observedAt(java.time.Instant value) {
    return value == null ? null : value.truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
  }

  /**
   * 전투력도 같은 이유로 소수 둘째 자리로 맞춘다. 임시 값은 받은 문자열의 자릿수 그대로이고 DB 최고 전투력은 NUMERIC(12,2)로 늘 둘째 자리다. 공식 전투력은
   * 소수 둘째 자리라 값은 바뀌지 않는다.
   */
  static BigDecimal power(BigDecimal value) {
    return value == null ? null : value.setScale(2, java.math.RoundingMode.HALF_UP);
  }

  private Map<String, RosterCombatPowerPort.Observed> known(Roster roster) {
    return current(records(roster));
  }

  /**
   * 지금 데이터 시기의 기록만(2부 대비, 계산 검증 12-04). 지난 시기의 기록은 기록 없는 것과 같다: 값을 주지 않아 화면의 총합에 섞이지 않고, 불러오기 대상이
   * 된다. 응답에는 previousEra로 표시한다.
   */
  private Map<String, RosterCombatPowerPort.Observed> current(
      Map<String, RosterCombatPowerPort.Observed> all) {
    var result = new LinkedHashMap<String, RosterCombatPowerPort.Observed>();
    all.forEach(
        (name, record) -> {
          if (record.era() == gameEra.current()) result.put(name, record);
        });
    return result;
  }

  private Map<String, RosterCombatPowerPort.Observed> records(Roster roster) {
    try {
      return records.find(roster.serverName(), roster.members().keySet());
    } catch (DataAccessException | TransactionException exception) {
      throw new CharacterException(CharacterErrorCode.CHARACTER_STORAGE_UNAVAILABLE);
    }
  }

  private com.loakraken.common.gamedata.GameEra gameEra =
      com.loakraken.common.gamedata.GameEra.FIRST;

  @org.springframework.beans.factory.annotation.Autowired(required = false)
  void gameEra(com.loakraken.common.gamedata.GameEra gameEra) {
    this.gameEra = gameEra;
  }

  private record Roster(String serverName, Map<String, CharacterSibling> members, String key) {}

  /** 원정대 목록(캐시, 없으면 공식 1회) 가운데 조회한 캐릭터와 같은 서버. */
  private Roster roster(String characterName) {
    var command = new SearchCharacterCommand(characterName);
    var siblings = queries.siblings(command).siblings();
    var self =
        siblings.stream()
            .filter(sibling -> command.characterName().equalsIgnoreCase(sibling.characterName()))
            .findFirst()
            .orElseThrow(() -> new CharacterException(CharacterErrorCode.CHARACTER_NOT_FOUND));
    var members = new LinkedHashMap<String, CharacterSibling>();
    for (var sibling : siblings)
      if (self.serverName().equals(sibling.serverName()) && sibling.characterName() != null)
        members.put(sibling.characterName(), sibling);
    return new Roster(
        self.serverName(),
        members,
        CharacterCardRefreshService.rosterKey(self.serverName(), members.keySet()));
  }
}
