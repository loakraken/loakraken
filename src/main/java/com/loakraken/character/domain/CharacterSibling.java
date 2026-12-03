package com.loakraken.character.domain;

import java.math.BigDecimal;

/**
 * 원정대 캐릭터. position은 관측한 역할(DEALER·SUPPORT, 전투력 계산과 같은 CharacterPosition 판정을 관측 때 저장한 값)로, 응답 때만
 * 붙이고 캐시에는 넣지 않는다(공식 원정대 응답에는 없음). 모르면 null.
 */
public record CharacterSibling(
    String characterName,
    String serverName,
    String className,
    Integer characterLevel,
    BigDecimal itemLevel,
    String position) {
  public CharacterSibling(
      String characterName,
      String serverName,
      String className,
      Integer characterLevel,
      BigDecimal itemLevel) {
    this(characterName, serverName, className, characterLevel, itemLevel, null);
  }

  public CharacterSibling withPosition(String position) {
    return new CharacterSibling(
        characterName, serverName, className, characterLevel, itemLevel, position);
  }
}
