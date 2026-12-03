package com.loakraken.character.application;

/**
 * 시작 때 계산 코드를 데우는 데 쓰는 묶음 캐릭터(스펙업 추천 순서 예열, PM 총괄 12-01). 스텁 원문으로 만들고 찾아낼 수 있는 값(이름·서버·전투력·특성)은 바꾼
 * 것을 앱에 넣어 둔다. 공식 호출·캐릭터 캐시·DB를 쓰지 않는다. 만들지 못하면 예외를 던진다(예열 쪽이 로그만 남김).
 */
public interface WarmupCharacterPort {
  CharacterResult sample();
}
