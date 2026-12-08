package com.loakraken.character.application;

import com.loakraken.character.domain.CardCollection;
import com.loakraken.character.domain.CharacterDetails;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.character.domain.CharacterPosition;
import com.loakraken.character.domain.CharacterSibling;
import com.loakraken.character.domain.EquipmentSummary;
import jakarta.annotation.PreDestroy;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.JsonNode;

/**
 * 원정대 카드 기록(F-6), 포지션·4티어 보석 평균 레벨, 장비 요약 테이블(#146) 기록. 관측 이력 기능(character.history.enabled)을 따른다.
 *
 * <p>쓰기는 조회수(F-8)처럼 응답 경로 밖에서 단일 작업자가 비동기로 한다. 대기열이 차면 그 관측은 버리고 지표만 남긴다. 같은 캐릭터는 다음 관측에서 다시 기록된다.
 */
@Service
public class CharacterCardService {
  private static final Logger log = LoggerFactory.getLogger(CharacterCardService.class);
  private static final Pattern TIER4_GEM = Pattern.compile("(겁화|작열|광휘)의 보석");

  /** 작업자 대기열 기본 크기(character.writes-queue-capacity가 없을 때). */
  static final int QUEUE_CAPACITY = 1000;

  /** 대기열 크기 위쪽 한도. 대기열은 크기만큼 배열을 바로 잡고 작업마다 카드 한 벌을 들고 있어, 설정 실수로 메모리를 다 쓰지 않게 막는다. */
  static final int MAX_QUEUE_CAPACITY = 100_000;

  /** 종료 때 남은 쓰기를 마칠 때까지 기다리는 시간. 넘으면 대기열에 남은 작업은 버리고 그 수를 센다. */
  Duration shutdownWait = Duration.ofSeconds(5);

  private final CharacterCardPort cards;
  private final EquipmentSummaryPort summaries;
  private final CharacterHistoryPolicy policy;
  private final CharacterMetrics metrics;
  private final CombatPowerSimulationService simulator;
  private final ArkGridEfficiencyService arkGrids;
  private final BraceletRealService braceletReals;
  private final ArkGridRealService arkGridReals;
  private final ThreadPoolExecutor writer;

  public CharacterCardService(
      CharacterCardPort cards,
      EquipmentSummaryPort summaries,
      CharacterHistoryPolicy policy,
      CharacterMetrics metrics,
      CombatPowerSimulationService simulator,
      ArkGridEfficiencyService arkGrids,
      BraceletRealService braceletReals,
      ArkGridRealService arkGridReals) {
    this(
        cards,
        summaries,
        policy,
        metrics,
        simulator,
        arkGrids,
        braceletReals,
        arkGridReals,
        QUEUE_CAPACITY);
  }

  /**
   * queueCapacity: 작업자 대기열 크기(character.writes-queue-capacity, 기본 1000). 1보다 작거나 100000보다 크면 기동하지
   * 않는다. 대기열에 든 수는 loakraken.character.writes.queue로 본다.
   */
  @org.springframework.beans.factory.annotation.Autowired
  public CharacterCardService(
      CharacterCardPort cards,
      EquipmentSummaryPort summaries,
      CharacterHistoryPolicy policy,
      CharacterMetrics metrics,
      CombatPowerSimulationService simulator,
      ArkGridEfficiencyService arkGrids,
      BraceletRealService braceletReals,
      ArkGridRealService arkGridReals,
      @org.springframework.beans.factory.annotation.Value(
              "${character.writes-queue-capacity:" + QUEUE_CAPACITY + "}")
          int queueCapacity) {
    if (queueCapacity < 1 || queueCapacity > MAX_QUEUE_CAPACITY)
      throw new IllegalArgumentException(
          "character.writes-queue-capacity는 1 이상 " + MAX_QUEUE_CAPACITY + " 이하여야 합니다.");
    this.writer =
        new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(queueCapacity),
            Thread.ofVirtual().name("character-cards-", 0).factory(),
            new ThreadPoolExecutor.AbortPolicy());
    metrics.writesQueue(writer.getQueue());
    this.cards = cards;
    this.summaries = summaries;
    this.policy = policy;
    this.metrics = metrics;
    this.simulator = simulator;
    this.arkGrids = arkGrids;
    this.braceletReals = braceletReals;
    this.arkGridReals = arkGridReals;
  }

  /**
   * 관측 이력을 남긴 뒤 호출한다. 실패는 검색·수집을 막지 않는다. krakenScoreInput은 같은 공식 조회로 만든 크라켄 점수 엔진 입력이다(없으면 null — 실
   * 효율만 비운다).
   */
  public void record(CharacterDetails details, JsonNode krakenScoreInput, Instant observedAt) {
    record(details, krakenScoreInput, null, observedAt);
  }

  /** shapeVerdict: 같은 조회의 2부 대비 원본 형태 판정. 효율 값과 함께 저장하고 랭킹이 읽을 때 거른다(값은 막지 않고 계산). */
  public void record(
      CharacterDetails details,
      JsonNode krakenScoreInput,
      List<String> shapeVerdict,
      Instant observedAt) {
    if (!policy.enabled()) return;
    var task = cardTask(details, krakenScoreInput, shapeVerdict, observedAt);
    try {
      writer.execute(task);
    } catch (RejectedExecutionException exception) {
      metrics.cards(false);
      metrics.writesDropped(rejectReason(), 1);
    }
  }

  /**
   * 검색 한 번의 쓰기를 작업자의 작업 하나로 한다(character.search-writes-async가 정확히 on일 때). 작업 안에서 처리정지 확인 → 관측 이력 →
   * 카드 순서로 하므로, 카드 쓰기가 찾는 캐릭터 행은 늘 먼저 있다. 작업자는 하나라 같은 캐릭터의 관측은 들어온 순서대로 쓰이고 마지막 상태도 요청 스레드에서 쓸 때와
   * 같다. 대기열이 차면 그 관측의 이력과 카드를 버리고 둘 다 실패로 센다. 지연 타이머는 대기열에 넣은 때부터 이력 쓰기가 끝난 때까지다.
   */
  public void recordSearch(
      BooleanSupplier recordable,
      Runnable history,
      CharacterDetails details,
      JsonNode krakenScoreInput,
      List<String> shapeVerdict,
      Instant observedAt) {
    // 관측 이력과 카드는 같은 기능 스위치를 따른다(character.history.enabled). 꺼져 있으면 쓸 것이 없다.
    if (!policy.enabled()) return;
    var cardTask = cardTask(details, krakenScoreInput, shapeVerdict, observedAt);
    long queuedAt = System.nanoTime();
    try {
      writer.execute(
          () -> {
            try {
              if (!recordable.getAsBoolean()) return;
              history.run();
              metrics.searchWriteDelay(Duration.ofNanos(System.nanoTime() - queuedAt));
            } catch (RuntimeException exception) {
              // 요청 스레드에서는 이 예외가 카드 쓰기를 건너뛰었다. 같은 결과를 두고 수를 센다.
              metrics.writesDropped("error", 1);
              log.warn("event=search_write_failed type={}", exception.getClass().getSimpleName());
              return;
            }
            cardTask.run();
          });
    } catch (RejectedExecutionException exception) {
      metrics.history(false);
      metrics.cards(false);
      metrics.writesDropped(rejectReason(), 1);
    }
  }

  /** 작업자가 넣기를 거절한 이유: 종료가 시작됐으면 shutdown, 아니면 대기열이 찬 것(queue_full). */
  private String rejectReason() {
    return writer.isShutdown() ? "shutdown" : "queue_full";
  }

  /** 카드 쓰기 한 벌. 해석은 이미 한 도메인에서 뽑으므로 넣는 스레드에서 해도 가볍다. 쓰기만 작업자에서 한다. */
  private Runnable cardTask(
      CharacterDetails details,
      JsonNode krakenScoreInput,
      List<String> shapeVerdict,
      Instant observedAt) {
    var base = observe(details, observedAt);
    var summary = EquipmentSummary.from(details.profile(), details.loadout());
    var collectibles = details.loadout().collectibles();
    var polishLines = polishLines(details.loadout());
    return () -> {
      // 팔찌·젬 효율 재계산은 검색 응답 시간을 늘리지 않도록 작업자에서 한다(#443 성능 조건).
      // 관대하게 읽은 조회는 계산하지 않고 효율을 비운다(옛 값이 랭킹에 남지 않음, PM 총괄 12-01).
      boolean degraded = CombatPowerGuard.degraded(shapeVerdict);
      var efficiency =
          degraded
              ? new CharacterCardPort.Efficiency(null, null, null, null, null, null, null, null)
              : efficiency(details, krakenScoreInput, observedAt);
      var observation = base.withEfficiency(withVerdict(efficiency, shapeVerdict));
      write(observation);
      // 비운 칸이 통계에서 '없음'으로 읽히지 않게 요약·수집품·연마 줄은 쓰지 않고 예전 행을 둔다(리뷰 P3, PM 총괄 12-01).
      // 통계가 잠시 낡는 것은 괜찮고 오염되는 것은 안 된다. 관대한 읽기 지표가 이 일을 알린다.
      if (degraded) return;
      writeSummary(observation, summary);
      writeCollectibles(observation, collectibles);
      if (polishLines != null) writePolishLines(observation, polishLines);
    };
  }

  /**
   * 팔찌 효율·젬 효율(L38·L39): 검색 응답과 같은 모델로 메모리에서 계산한다(공식 호출 없음). 장비가 빈 관측이면 모든 값이 null(저장값을 비움), 계산이
   * 실패하거나 OK가 아니면 그 값만 null이다(B8: 관측 저장은 그대로). 실 효율(팔찌·젬)은 캐릭터 응답의
   * braceletEfficiency.real·arkGridEfficiency.real과 같은 서비스·같은 입력으로 내서 랭킹 값이 캐릭터 화면 값과 같다.
   */
  CharacterCardPort.Efficiency efficiency(
      CharacterDetails details, JsonNode krakenScoreInput, Instant observedAt) {
    // 장비가 비어 있는 관측도 그 시점의 전투정보다. 옛 효율이 랭킹에 남지 않게 값을 비운다(저장은 더 늦은 관측이 없을 때만).
    if (details.loadout().equipment().isEmpty())
      return new CharacterCardPort.Efficiency(null, null, null, null, null, null, null, null);
    var result = new CharacterResult(details, observedAt, null, krakenScoreInput);
    java.math.BigDecimal bracelet = null;
    String braceletVersion = null;
    try {
      var value = simulator.braceletEfficiency(result);
      if (value != null
          && value.status() == CombatPowerSimulationService.Status.OK
          && value.percent() != null) {
        bracelet = value.percent();
        braceletVersion = value.ruleVersion();
      }
    } catch (RuntimeException exception) {
      log.warn("팔찌 효율을 저장용으로 계산하지 못했습니다. 예외 유형={}", exception.getClass().getSimpleName());
    }
    java.math.BigDecimal gem = null;
    String gemVersion = null;
    try {
      var value = arkGrids.efficiency(result);
      // 젬 효율 = 젬 옵션 합계 줄(코어 제외, L39). 마지막 줄이고 slotIndex가 없다.
      var line = value == null || value.lines().isEmpty() ? null : value.lines().getLast();
      if (line != null
          && line.slotIndex() == null
          && line.status() == CombatPowerSimulationService.Status.OK
          && line.percent() != null) {
        gem = line.percent();
        gemVersion = value.ruleVersion();
      }
    } catch (RuntimeException exception) {
      log.warn("젬 효율을 저장용으로 계산하지 못했습니다. 예외 유형={}", exception.getClass().getSimpleName());
    }
    BigDecimal braceletReal = null;
    try {
      var value = braceletReals.compute(result);
      if (value.status() == BraceletRealEfficiency.Status.OK) braceletReal = value.percent();
    } catch (RuntimeException exception) {
      log.warn("팔찌 실 효율을 저장용으로 계산하지 못했습니다. 예외 유형={}", exception.getClass().getSimpleName());
    }
    BigDecimal gemReal = null;
    try {
      var value = arkGridReals.compute(details, krakenScoreInput);
      if (value.status() == ArkGridRealEfficiency.Status.OK) gemReal = value.percent();
    } catch (RuntimeException exception) {
      log.warn("젬 실 효율을 저장용으로 계산하지 못했습니다. 예외 유형={}", exception.getClass().getSimpleName());
    }
    return new CharacterCardPort.Efficiency(
        bracelet,
        braceletVersion,
        gem,
        gemVersion,
        braceletReal,
        braceletReal == null ? null : BraceletRealEfficiency.RULE_VERSION,
        gemReal,
        gemReal == null ? null : ArkGridRealEfficiency.RULE_VERSION);
  }

  static CharacterCardPort.Efficiency withVerdict(
      CharacterCardPort.Efficiency efficiency, List<String> shapeVerdict) {
    if (efficiency == null) return null;
    return new CharacterCardPort.Efficiency(
        efficiency.braceletPct(),
        efficiency.braceletRuleVersion(),
        efficiency.arkGridGemPct(),
        efficiency.arkGridRuleVersion(),
        efficiency.braceletRealPct(),
        efficiency.braceletRealRuleVersion(),
        efficiency.arkGridRealPct(),
        efficiency.arkGridRealRuleVersion(),
        shapeVerdict);
  }

  static CharacterCardPort.Observation observe(CharacterDetails details, Instant observedAt) {
    return observe(details, observedAt, null);
  }

  static CharacterCardPort.Observation observe(
      CharacterDetails details, Instant observedAt, CharacterCardPort.Efficiency efficiency) {
    var loadoutCards = details.loadout().cards();
    var profile = details.profile();
    // 속성 칸(딜러·서포터)과 통계 역할 필터를 위해 사용자 검색에서도 포지션을 남긴다. 판정하지 못하면 기존 값을 유지한다.
    var position = CharacterPosition.judge(profile.className(), details.loadout().arkPassive());
    return new CharacterCardPort.Observation(
        profile.serverName(),
        profile.characterName(),
        loadoutCards == null ? List.of() : loadoutCards.items(),
        CardCollection.learn(loadoutCards),
        position.role() == null ? null : position.role().name(),
        tier4GemMeanLevel(details.loadout().gems()),
        details.loadout().gems() != null,
        observedAt,
        efficiency);
  }

  /** 4티어 보석(겁화·작열·광휘)의 평균 레벨. 없으면 null이고 통계에서 빠진다. */
  static BigDecimal tier4GemMeanLevel(CharacterLoadout.Gems gems) {
    if (gems == null) return null;
    int sum = 0;
    int count = 0;
    for (var gem : gems.items()) {
      if (gem == null || gem.level() == null || gem.level() <= 0 || gem.name() == null) continue;
      if (!TIER4_GEM.matcher(gem.name()).find()) continue;
      sum += gem.level();
      count++;
    }
    return count == 0
        ? null
        : BigDecimal.valueOf(sum).divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
  }

  private void write(CharacterCardPort.Observation observation) {
    try {
      cards.record(observation);
      metrics.cards(true);
    } catch (DataAccessException | TransactionException exception) {
      metrics.cards(false);
      log.warn("카드 기록 저장에 실패했습니다. 예외 유형={}", exception.getClass().getSimpleName());
    }
  }

  private static final List<String> ACCESSORY_SLOTS = List.of("목걸이", "귀걸이", "반지");

  private static final java.util.regex.Pattern TRADE_ITEM_LEVEL =
      java.util.regex.Pattern.compile("거래 제한 아이템 레벨\\s*([0-9][0-9,]{0,5})");

  /**
   * 장신구(목걸이·귀걸이·반지)의 연마 효과 줄. 장비를 관측하지 않았으면 null(저장된 줄을 바꾸지 않음). 공식 장신구 툴팁에는 '아이템 레벨 N' 줄이 없어 아이템
   * 레벨은 거래 가능한 장신구의 '거래 제한 아이템 레벨 N' 줄에서 읽는다. 그 줄이 없는 장신구(거래 불가)는 null.
   */
  public static List<CharacterCardPort.PolishLine> polishLines(CharacterLoadout loadout) {
    if (loadout.equipment().isEmpty()) return null;
    var lines = new java.util.ArrayList<CharacterCardPort.PolishLine>();
    for (var item : loadout.equipment()) {
      if (item == null
          || item.type() == null
          || !ACCESSORY_SLOTS.contains(item.type())
          || item.detail() == null) continue;
      var detail = item.detail();
      if (detail.polishEffects() == null) continue;
      var itemLevel = detail.itemLevel() != null ? detail.itemLevel() : tradeItemLevel(detail);
      for (var effect : detail.polishEffects()) {
        if (effect == null || effect.name() == null || effect.value() == null) continue;
        lines.add(
            new CharacterCardPort.PolishLine(
                item.type(),
                itemLevel,
                item.grade(),
                effect.name().strip(),
                effect.value().strip(),
                effect.grade() == null ? null : effect.grade().name()));
      }
    }
    return List.copyOf(lines);
  }

  private static Integer tradeItemLevel(CharacterLoadout.EquipmentDetail detail) {
    if (detail.tradeLines() == null) return null;
    for (var line : detail.tradeLines()) {
      if (line == null) continue;
      var matcher = TRADE_ITEM_LEVEL.matcher(line);
      if (matcher.find()) return Integer.valueOf(matcher.group(1).replace(",", ""));
    }
    return null;
  }

  private void writePolishLines(
      CharacterCardPort.Observation observation, List<CharacterCardPort.PolishLine> lines) {
    try {
      cards.recordPolishLines(
          observation.serverName(), observation.characterName(), lines, observation.observedAt());
    } catch (DataAccessException | TransactionException exception) {
      log.warn("event=polish_lines_save_failed type={}", exception.getClass().getSimpleName());
    }
  }

  private void writeCollectibles(
      CharacterCardPort.Observation observation, List<CharacterLoadout.Collectible> collectibles) {
    if (collectibles.isEmpty()) return;
    try {
      cards.recordCollectibles(
          observation.serverName(),
          observation.characterName(),
          collectibles,
          observation.observedAt());
    } catch (DataAccessException | TransactionException exception) {
      log.warn("수집품 기록 저장에 실패했습니다. 예외 유형={}", exception.getClass().getSimpleName());
    }
  }

  private void writeSummary(CharacterCardPort.Observation observation, EquipmentSummary summary) {
    try {
      var outcome =
          summaries.record(
              observation.serverName(),
              observation.characterName(),
              summary,
              observation.observedAt());
      metrics.equipmentSummary(outcome.name());
    } catch (DataAccessException | TransactionException exception) {
      metrics.equipmentSummary("FAILED");
      log.warn("장비 요약 저장에 실패했습니다. 예외 유형={}", exception.getClass().getSimpleName());
    } catch (RuntimeException exception) {
      metrics.equipmentSummary("FAILED");
      log.warn("장비 요약을 만들지 못했습니다. 예외 유형={}", exception.getClass().getSimpleName());
    }
  }

  /**
   * 종료: 대기열의 쓰기를 shutdownWait 안에 마친다. 넘으면 대기열에 남은 작업은 버리고 수를 센다(로그와
   * writes.dropped{reason=shutdown}). 이미 쓰고 있는 작업은 끊지 않는다(쓰다 만 트랜잭션을 만들지 않음).
   */
  @PreDestroy
  void shutdown() throws InterruptedException {
    writer.shutdown();
    if (writer.awaitTermination(shutdownWait.toMillis(), TimeUnit.MILLISECONDS)) return;
    var left = new ArrayList<Runnable>();
    writer.getQueue().drainTo(left);
    if (left.isEmpty()) return;
    metrics.writesDropped("shutdown", left.size());
    log.warn("event=character_writes_dropped_on_shutdown count={}", left.size());
  }

  /** 시험용: 지금까지 넣은 쓰기가 모두 끝날 때까지 기다린다(작업자가 하나라 뒤에 넣은 빈 작업이 끝나면 앞의 작업도 끝났다). */
  void awaitWrites(Duration timeout) throws Exception {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (true) {
      try {
        writer.submit(() -> {}).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        return;
      } catch (RejectedExecutionException full) {
        // 대기열이 아직 가득: 자리가 날 때까지 다시 넣는다.
        if (System.nanoTime() - deadline >= 0) throw full;
        Thread.sleep(5);
      }
    }
  }

  /** siblings는 공식 원정대 목록이다. 같은 서버 캐릭터만 원정대로 본다. */
  public Collection collection(String characterName, List<CharacterSibling> siblings) {
    if (!policy.enabled())
      throw new CharacterException(CharacterErrorCode.CARD_COLLECTION_DISABLED);
    var self =
        siblings.stream()
            .filter(sibling -> characterName.equalsIgnoreCase(sibling.characterName()))
            .findFirst()
            .orElseThrow(() -> new CharacterException(CharacterErrorCode.CHARACTER_NOT_FOUND));
    String server = self.serverName();
    String name = self.characterName();
    var roster = new LinkedHashSet<String>();
    for (var sibling : siblings)
      if (server.equals(sibling.serverName()) && sibling.characterName() != null)
        roster.add(sibling.characterName());
    try {
      var owned = cards.rosterCards(server, roster);
      var cardNames = owned.cards().stream().map(CardCollection.OwnedCard::name).toList();
      var members = cards.members(cardNames);
      var setNames = new LinkedHashSet<String>();
      members.forEach(member -> setNames.add(member.setName()));
      var result = CardCollection.compute(owned.cards(), members, cards.effects(setNames));
      return new Collection(
          name,
          server,
          cards.position(server, name),
          roster.size(),
          owned.observedCharacters(),
          result);
    } catch (DataAccessException | TransactionException exception) {
      throw new CharacterException(CharacterErrorCode.CARD_COLLECTION_UNAVAILABLE);
    }
  }

  public record Collection(
      String characterName,
      String serverName,
      String position,
      int rosterCharacters,
      int observedCharacters,
      CardCollection.Result result) {}

  /**
   * 원정대 캐릭터마다 저장된 역할(DEALER·SUPPORT)을 붙인 목록. 역할은 관측 때 전투력 계산과 같은 CharacterPosition 판정으로 저장한 값이라 두
   * 화면이 어긋나지 않는다. 서버마다 한 번 질의하고(공식 호출 없음), DB를 읽지 못하면 역할 없이 그대로(역할은 선택 정보라 응답을 막지 않는다). null이면
   * null.
   */
  public List<com.loakraken.character.domain.CharacterSibling> withPositions(
      List<com.loakraken.character.domain.CharacterSibling> siblings) {
    if (siblings == null || siblings.isEmpty()) return siblings;
    var byServer = new java.util.LinkedHashMap<String, LinkedHashSet<String>>();
    for (var sibling : siblings)
      if (sibling != null && sibling.serverName() != null && sibling.characterName() != null)
        byServer
            .computeIfAbsent(sibling.serverName(), key -> new LinkedHashSet<>())
            .add(sibling.characterName());
    var roles = new java.util.HashMap<String, java.util.Map<String, String>>();
    try {
      for (var entry : byServer.entrySet())
        roles.put(entry.getKey(), cards.positions(entry.getKey(), entry.getValue()));
    } catch (DataAccessException | TransactionException exception) {
      log.warn("원정대 역할을 읽지 못했습니다. 예외 유형={}", exception.getClass().getSimpleName());
      return siblings;
    }
    var result = new java.util.ArrayList<com.loakraken.character.domain.CharacterSibling>();
    for (var sibling : siblings) {
      if (sibling == null) {
        result.add(null);
        continue;
      }
      var byName = roles.get(sibling.serverName());
      result.add(sibling.withPosition(byName == null ? null : byName.get(sibling.characterName())));
    }
    return result;
  }
}
