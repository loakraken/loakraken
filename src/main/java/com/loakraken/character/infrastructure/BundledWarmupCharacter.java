package com.loakraken.character.infrastructure;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.application.WarmupCharacterPort;
import com.loakraken.character.domain.CharacterDetails;
import com.loakraken.character.domain.KrakenScoreInputMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * 예열용 묶음 캐릭터: warmup/spec-up-armory.json(공식 armories 응답 모양, 스텁 원문으로 만들고 찾아낼 수 있는 값은 바꿈: 이름·서버 '예열',
 * 전투력 둥근 값, 특성 반올림)을 공식 응답과 같은 길로 읽는다(장비·보석·코어 해석, 크라켄 점수 입력). 공식 호출 없음. 2부 대비 원본 형태 검사는 하지 않는다(그
 * 지표를 예열로 남기지 않음).
 */
@Component
class BundledWarmupCharacter implements WarmupCharacterPort {
  static final String RESOURCE = "warmup/spec-up-armory.json";

  /** 수집 시각은 고정값(예열 결과는 어디에도 저장하지 않는다). */
  static final Instant FETCHED_AT = Instant.parse("2026-12-01T00:00:00Z");

  private final JsonMapper mapper;

  BundledWarmupCharacter(JsonMapper mapper) {
    this.mapper = mapper;
  }

  @Override
  public CharacterResult sample() {
    String json;
    try (var in = new ClassPathResource(RESOURCE).getInputStream()) {
      json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException exception) {
      throw new UncheckedIOException(exception);
    }
    var armory = mapper.readValue(json, LostArkArmoryResponse.class);
    var profile = LostArkProfileMapper.from(armory.profile());
    var details = new CharacterDetails(profile, armory.toLoadout(), null, armory.coverage(null));
    var input = KrakenScoreInputMapper.from(mapper.readTree(json));
    return new CharacterResult(details, FETCHED_AT, null, input, null);
  }
}
