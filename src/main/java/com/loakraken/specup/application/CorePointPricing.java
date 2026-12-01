package com.loakraken.specup.application;

import com.loakraken.character.application.CharacterResult;
import com.loakraken.character.domain.CharacterLoadout;
import com.loakraken.specup.domain.SpecUpCost;
import java.util.List;
import java.util.Map;

/**
 * 아크 그리드 코어 포인트를 목표까지 올리는 비용(스펙업 코어 줄, PM 총괄 12-01). 목록은 이 인터페이스만 부른다: 지금 구현은 젬 교체 ({@link
 * GemSwapCorePointPricing})이고, 게임 업데이트로 방법이 바뀌면 구현만 바꾼다.
 */
public interface CorePointPricing {
  /** 코어 하나의 목표 포인트마다 비용. 값을 매길 수 있는 목표만 들어 있고(없으면 그 줄은 비용 미확정 그대로), 캐시만 읽고 공식 호출은 없다. */
  Map<Integer, SpecUpCost> costs(
      CharacterResult snapshot, CharacterLoadout.GridSlot core, List<Integer> targetPoints);

  /** 목록 캐시 지문 꼬리: 비용에 쓰는 시세가 바뀌면 달라진다. 쓸 시세가 없으면 빈 글(지문이 예전과 같음). */
  String signature();
}
