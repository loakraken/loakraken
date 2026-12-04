package com.loakraken.character.application;

import java.text.Normalizer;

/**
 * @param era 읽을 데이터 시기(컨트롤러가 GameEra로 검사한 값)
 */
public record CharacterHistoryQuery(String characterName, String serverName, int limit, int era) {
  public CharacterHistoryQuery {
    characterName = new SearchCharacterCommand(characterName).characterName();
    if (serverName == null || serverName.isBlank() || limit < 1 || limit > 500) {
      throw new IllegalArgumentException("서버명과 1~500 범위의 조회 개수가 필요합니다.");
    }
    serverName = Normalizer.normalize(serverName.strip(), Normalizer.Form.NFC);
    if (era < 1) throw new IllegalArgumentException("데이터 시기는 1 이상입니다.");
  }
}
