package com.loakraken.character.infrastructure;

import com.loakraken.character.application.CharacterDetailsPort;
import com.loakraken.character.application.CharacterErrorCode;
import com.loakraken.character.application.CharacterException;
import com.loakraken.character.application.FetchedCharacter;
import com.loakraken.character.domain.CharacterDetails;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.character.domain.CharacterSibling;
import com.loakraken.common.api.BusinessException;
import com.loakraken.common.lostark.LostArkErrorCode;
import com.loakraken.common.lostark.LostArkMetrics;
import com.loakraken.common.lostark.LostArkMetrics.ApiOutcome;
import com.loakraken.common.lostark.LostArkMetrics.Endpoint;
import com.loakraken.common.lostark.LostArkProperties;
import com.loakraken.common.lostark.LostArkRequestGate;
import com.loakraken.common.lostark.UserKeyContext;
import com.loakraken.common.lostark.UserKeyGate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
class LostArkCharacterClient implements CharacterDetailsPort {
  private static final org.slf4j.Logger log =
      org.slf4j.LoggerFactory.getLogger(LostArkCharacterClient.class);
  private static final String FILTERS =
      "profiles+equipment+engravings+gems+cards+arkpassive+arkgrid+combat-skills+avatars+collectibles";
  private final RestClient client;
  private final LostArkProperties properties;
  private final LostArkRequestGate gate;
  private final JsonMapper mapper;
  private final LostArkMetrics metrics;
  private final org.springframework.beans.factory.ObjectProvider<ArmoryRawDump> rawDump;
  private final org.springframework.beans.factory.ObjectProvider<UserKeyGate> userKeys;
  private final org.springframework.beans.factory.ObjectProvider<RawShapeGuardRecorder> shapeGuard;

  LostArkCharacterClient(
      RestClient lostArkRestClient,
      LostArkProperties properties,
      LostArkRequestGate gate,
      JsonMapper mapper,
      LostArkMetrics metrics,
      org.springframework.beans.factory.ObjectProvider<ArmoryRawDump> rawDump,
      org.springframework.beans.factory.ObjectProvider<UserKeyGate> userKeys,
      org.springframework.beans.factory.ObjectProvider<RawShapeGuardRecorder> shapeGuard) {
    this.client = lostArkRestClient;
    this.properties = properties;
    this.gate = gate;
    this.mapper = mapper;
    this.metrics = metrics;
    this.rawDump = rawDump;
    this.userKeys = userKeys;
    this.shapeGuard = shapeGuard;
  }

  @Override
  public FetchedCharacter fetch(String characterName) {
    var armoryPayload = armory(characterName);
    var armory = armoryPayload.value();
    var profile = LostArkProfileMapper.from(armory.profile());
    // 로컬 대조 전용(#540): local 프로필 + ARMORY_RAW_DUMP_DIR일 때만, 처리정지 목록 밖 캐릭터의 본문을 파일로 남긴다.
    // 사용자 키로 받은 본문은 파일로도 남기지 않는다.
    if (!UserKeyContext.applied())
      rawDump.ifAvailable(dump -> dump.write(profile, armoryPayload.json()));
    var siblingsPayload = siblings(characterName, CharacterErrorCode.LOST_ARK_API_ERROR);
    var siblings = siblingsPayload.value();
    var details =
        new CharacterDetails(
            profile,
            armory.toLoadout(),
            toDomain(siblings),
            armory.coverage(Arrays.asList(siblings)));
    var inputs = armoryInputs(armoryPayload);
    return new FetchedCharacter(
        details,
        armoryPayload.json(),
        siblingsPayload.json(),
        inputs.krakenScoreInput(),
        inputs.shapeVerdict());
  }

  @Override
  public FetchedCharacter fetchArmory(String characterName) {
    var armoryPayload = armory(characterName);
    var armory = armoryPayload.value();
    var profile = LostArkProfileMapper.from(armory.profile());
    // 사용자 키로 받은 본문은 파일로도 남기지 않는다.
    if (!UserKeyContext.applied())
      rawDump.ifAvailable(dump -> dump.write(profile, armoryPayload.json()));
    var details = new CharacterDetails(profile, armory.toLoadout(), null, armory.coverage(null));
    var inputs = armoryInputs(armoryPayload);
    return new FetchedCharacter(
        details, armoryPayload.json(), null, inputs.krakenScoreInput(), inputs.shapeVerdict());
  }

  private record ArmoryInputs(
      tools.jackson.databind.JsonNode krakenScoreInput, List<String> shapeVerdict) {}

  /**
   * 원문을 한 번 읽어 2부 대비 원본 형태 판정과 크라켄 점수 엔진 입력(#559, 엔진이 읽는 값만 — 원문은 남기지 않음)을 만든다. 둘 다 만들지 못해도 조회는 그대로
   * 성공하고, 그 값만 null이다(로그에 캐릭터 이름 없음). 점수 입력을 만들지 못해도 판정은 남긴다.
   */
  private ArmoryInputs armoryInputs(Payload<LostArkArmoryResponse> payload) {
    var inputs = armoryInputs(payload.json());
    if (payload.degraded().isEmpty()) return inputs;
    // 관대하게 읽은 조회: 전투력 모델이 쓰는 칸을 잃었을 수 있어 판정에 고정 id를 붙인다. 막기 스위치와 상관없이 모든 계산 화면이 막는다.
    var verdict = new java.util.ArrayList<String>();
    if (inputs.shapeVerdict() != null) verdict.addAll(inputs.shapeVerdict());
    verdict.add(com.loakraken.character.application.CombatPowerGuard.DEGRADED);
    shapeGuard.ifAvailable(guard -> guard.recordDegraded());
    return new ArmoryInputs(inputs.krakenScoreInput(), verdict);
  }

  private ArmoryInputs armoryInputs(String armoryJson) {
    tools.jackson.databind.JsonNode armory;
    try {
      armory = mapper.readTree(armoryJson);
    } catch (RuntimeException exception) {
      log.warn("event=kraken_score_input_failed type={}", exception.getClass().getSimpleName());
      return new ArmoryInputs(null, null);
    }
    var verdict = recordShape(armory);
    try {
      return new ArmoryInputs(
          com.loakraken.character.domain.KrakenScoreInputMapper.from(armory), verdict);
    } catch (RuntimeException exception) {
      log.warn("event=kraken_score_input_failed type={}", exception.getClass().getSimpleName());
      return new ArmoryInputs(null, verdict);
    }
  }

  /** 2부 대비 원본 형태 검사: HARD 규칙 id(빈 목록 = 오늘의 모양). 검사가 어떤 이유로 실패하면 null(막지 않음)이고 조회는 그대로 간다. */
  private List<String> recordShape(tools.jackson.databind.JsonNode armory) {
    try {
      var guard = shapeGuard.getIfAvailable();
      var verdict = guard == null ? null : guard.record(armory);
      return verdict == null ? null : verdict.hard();
    } catch (RuntimeException exception) {
      log.warn("event=raw_shape_guard_error type={}", exception.getClass().getSimpleName());
      return null;
    }
  }

  @Override
  public List<CharacterSibling> fetchSiblings(String characterName) {
    var siblings = siblings(characterName, CharacterErrorCode.CHARACTER_NOT_FOUND).value();
    var result = toDomain(siblings);
    // 공식 원정대 API는 없는 캐릭터에 200과 빈 배열을 반환한다. 원정대에는 조회한 캐릭터 자신이 포함된다.
    if (result.isEmpty()) throw new CharacterException(CharacterErrorCode.CHARACTER_NOT_FOUND);
    return result;
  }

  @Override
  public CharacterProfile fetchProfile(String characterName, int reserve) {
    // 공식 /armories/characters/{name}/profiles(약 7KB)에 CombatPower가 있다(2026-10-12 확인). 전체 armory보다
    // 가볍다.
    var payload =
        // 사용자가 누른 불러오기라 사용자 몫을 남기면서 그 클라이언트의 공식 호출 한도에도 매긴다.
        gate.withUserReserve(
            reserve,
            () ->
                request(
                    Endpoint.PROFILE,
                    "/armories/characters/{name}/profiles",
                    characterName,
                    LostArkProfileResponse.class,
                    CharacterErrorCode.CHARACTER_NOT_FOUND));
    if (payload.value() == null)
      throw new CharacterException(CharacterErrorCode.CHARACTER_NOT_FOUND);
    return LostArkProfileMapper.from(payload.value());
  }

  private Payload<LostArkArmoryResponse> armory(String characterName) {
    var payload =
        request(
            Endpoint.ARMORY,
            "/armories/characters/{name}?filters={filters}",
            characterName,
            LostArkArmoryResponse.class,
            CharacterErrorCode.CHARACTER_NOT_FOUND);
    if (payload.value() == null)
      throw new CharacterException(CharacterErrorCode.CHARACTER_NOT_FOUND);
    if (payload.value().profile() == null)
      throw new CharacterException(CharacterErrorCode.LOST_ARK_API_ERROR);
    return payload;
  }

  private Payload<LostArkSiblingResponse[]> siblings(
      String characterName, CharacterErrorCode notFoundCode) {
    var payload =
        request(
            Endpoint.SIBLINGS,
            "/characters/{name}/siblings",
            characterName,
            LostArkSiblingResponse[].class,
            notFoundCode);
    if (payload.value() == null)
      throw new CharacterException(CharacterErrorCode.LOST_ARK_API_ERROR);
    return payload;
  }

  private static List<CharacterSibling> toDomain(LostArkSiblingResponse[] siblings) {
    return Arrays.stream(siblings)
        .filter(Objects::nonNull)
        .map(LostArkSiblingResponse::toDomain)
        .toList();
  }

  /** degraded: 관대한 읽기로 비운 칸(엄격하게 읽었으면 빈 목록). */
  private record Payload<T>(T value, String json, List<ArmoryRawLeniency.Degraded> degraded) {
    Payload {
      degraded = degraded == null ? List.of() : List.copyOf(degraded);
    }
  }

  /**
   * 엄격하게 읽는다(오늘의 원문은 이 길만 지난다). armory를 읽지 못했을 때만 허용 목록 칸을 비워 다시 읽는다(2부 대비, PM 총괄 12-01). 조회마다 경고
   * 로그 한 줄에 비운 칸을 모은다(고정 경로 이름·모양·횟수만, 캐릭터 이름·원문 없음). 비울 칸이 없거나 다시 읽어도 실패하면 처음 오류를 그대로 던진다.
   */
  private <T> Payload<T> read(String json, Class<T> responseType, Endpoint endpoint) {
    try {
      return new Payload<>(mapper.readValue(json, responseType), json, null);
    } catch (JacksonException strict) {
      if (endpoint != Endpoint.ARMORY) throw strict;
      tools.jackson.databind.JsonNode tree;
      try {
        tree = mapper.readTree(json);
      } catch (JacksonException unreadable) {
        throw strict;
      }
      var degraded = ArmoryRawLeniency.normalize(tree);
      if (degraded.isEmpty()) throw strict;
      // 조회마다 한 줄(보안 12-01): 고정 경로·모양 쌍을 겹치지 않게 모으고 몇 번인지 센다. 목록 항목마다 줄을 늘리지 않는다.
      var counts = new java.util.TreeMap<String, Integer>();
      for (var field : degraded)
        counts.merge(field.field() + ":" + field.shape().key(), 1, Integer::sum);
      log.warn(
          "event=armory_field_degraded fields={}",
          counts.entrySet().stream()
              .map(entry -> entry.getKey() + "*" + entry.getValue())
              .collect(java.util.stream.Collectors.joining(",", "[", "]")));
      try {
        return new Payload<>(mapper.treeToValue(tree, responseType), json, degraded);
      } catch (JacksonException stillUnreadable) {
        log.warn("event=armory_lenient_read_failed fields={}", degraded.size());
        throw strict;
      }
    }
  }

  /**
   * 공식 캐릭터 응답 본문 상한(#995 리뷰 뒤속, 거래소 응답과 같은 방식): 전체 필터 armory 원본은 실측 100 KB 안팎이라 넉넉히 4 MiB. 넘으면 끝까지
   * 읽지 않고 LOST_ARK_API_ERROR(본문 전체를 문자열로 버퍼링하지 않음).
   */
  static final int MAX_BODY_BYTES = 4 * 1024 * 1024;

  static String readCapped(java.io.InputStream body, Endpoint endpoint) throws java.io.IOException {
    if (body == null) return null;
    var bytes = body.readNBytes(MAX_BODY_BYTES + 1);
    if (bytes.length > MAX_BODY_BYTES) {
      log.warn(
          "event=character_body_too_large endpoint={} limitBytes={}", endpoint, MAX_BODY_BYTES);
      throw new CharacterException(CharacterErrorCode.LOST_ARK_API_ERROR);
    }
    return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
  }

  private <T> Payload<T> request(
      Endpoint endpoint,
      String path,
      String characterName,
      Class<T> responseType,
      CharacterErrorCode notFoundCode) {
    // 사용자 키(BYOK)면 그 키의 게이트만 쓰고 서버 예산·공식 한도 대기에는 닿지 않는다. 어떤 실패에도 서버 키로 다시 부르지 않는다.
    var userKey = UserKeyContext.bearer();
    var userGate = userKey == null ? null : userKeys.getIfAvailable();
    if (userKey != null) {
      // 사용자 키 게이트의 거절(키 한도·방문자 한도·저장소 장애)은 그대로 돌려준다.
      if (userGate == null)
        throw new CharacterException(CharacterErrorCode.LOST_ARK_NOT_CONFIGURED);
      userGate.acquire();
    } else {
      if (properties.apiKey().isBlank())
        throw new CharacterException(CharacterErrorCode.LOST_ARK_NOT_CONFIGURED);
      try {
        gate.acquire(endpoint);
      } catch (BusinessException exception) {
        // 게이트 저장소 장애는 호출 한도가 아니라 503이다(#107).
        // 클라이언트 한도(#108)도 공유 한도와 구분해 그대로 돌려준다.
        if (exception.errorCode() == LostArkErrorCode.LOST_ARK_GATE_UNAVAILABLE
            || exception.errorCode() == LostArkErrorCode.CLIENT_RATE_LIMITED) throw exception;
        throw new CharacterException(CharacterErrorCode.LOST_ARK_RATE_LIMITED);
      }
    }
    var sample = metrics.startApi();
    var outcome = new AtomicReference<>(ApiOutcome.ERROR);
    try {
      return client
          .get()
          .uri(path, Map.of("name", characterName, "filters", FILTERS))
          .headers(
              headers -> {
                if (userKey != null) headers.setBearerAuth(userKey);
              })
          .exchange(
              (request, response) -> {
                int status = response.getStatusCode().value();
                if (userGate != null) {
                  // 공식이 사용자 키를 받지 않거나(401·403) 그 키의 한도(429)면 우리 오류로 바꾸고 다시 부르지 않는다.
                  var rejected = userGate.upstream(status, response.getHeaders());
                  if (rejected != null) {
                    if (status == 429) outcome.set(ApiOutcome.RATE_LIMITED);
                    throw rejected;
                  }
                } else gate.observe(response.getHeaders(), status == 429);
                if (status == 404) {
                  outcome.set(ApiOutcome.NOT_FOUND);
                  throw new CharacterException(notFoundCode);
                }
                if (status == 429) {
                  outcome.set(ApiOutcome.RATE_LIMITED);
                  throw new CharacterException(CharacterErrorCode.LOST_ARK_RATE_LIMITED);
                }
                if (status != 200)
                  throw new CharacterException(CharacterErrorCode.LOST_ARK_API_ERROR);
                String json = readCapped(response.getBody(), endpoint);
                if (json == null || json.isBlank())
                  throw new CharacterException(CharacterErrorCode.LOST_ARK_API_ERROR);
                var payload = read(json, responseType, endpoint);
                outcome.set(ApiOutcome.SUCCESS);
                return payload;
              });
    } catch (ResourceAccessException exception) {
      Throwable cause = exception;
      while (cause != null) {
        if (cause instanceof java.net.http.HttpTimeoutException
            || cause instanceof java.net.SocketTimeoutException) {
          outcome.set(ApiOutcome.TIMEOUT);
          throw new CharacterException(CharacterErrorCode.LOST_ARK_API_TIMEOUT);
        }
        cause = cause.getCause();
      }
      throw new CharacterException(CharacterErrorCode.LOST_ARK_API_ERROR);
    } catch (RestClientException | JacksonException exception) {
      throw new CharacterException(CharacterErrorCode.LOST_ARK_API_ERROR);
    } finally {
      if (userGate != null) userGate.release();
      else gate.release();
      metrics.finishApi(sample, endpoint, outcome.get());
    }
  }
}
