package com.loakraken.home.application;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 공식 소식 감시(일일 배치 ③, PM 총괄 12-02). 홈 소식이 공식 공지·이벤트를 새로 받을 때(10분 캐시 미스) 새로 든 것을 기록하고 로그·지표로 알린다. 안전
 * 확인이 30분마다 소식 캐시를 한 번 읽어 캐시가 지났으면 받게 한다(공식 호출 2회까지). 본문은 읽지 않는다.
 *
 * @param enabled 기본 꺼짐(운영은 api에만 켠다)
 * @param part2Keywords 제목에 이 말 가운데 하나가 있으면 PART2로도 본다(설정으로 바꾼다, Grafana 경보 대상)
 * @param updateKeywords 제목에 이 말이 있으면 UPDATE로도 본다(정기 업데이트 내역, 세고 로그만 남김 — 경보 없음, PM 총괄 12-02)
 * @param shopKeywords 상점 분류가 아니어도 제목에 이 말이 있으면 SHOP으로도 본다(#636과 같은 기본값)
 * @param reserve 안전 확인의 공식 호출 때 공유 예산에 남길 사용자 몫
 * @param endingWithinHours 이벤트 끝 시각이 이 시간 안에 들면 EVENT_ENDING을 한 번 낸다
 * @param keepDays 마지막으로 본 지 이보다 오래된 줄은 지운다
 * @param freshDays 게시(공지)·시작(이벤트)이 이보다 오래면 처음 봐도 알리지 않는다(스위치를 다시 켰을 때 쏟아지지 않게, 코드 리뷰 #1285 P3)
 */
@ConfigurationProperties("official-watch")
public record OfficialWatchPolicy(
    @DefaultValue("false") boolean enabled,
    @DefaultValue({"2부", "개편", "쇼케이스", "LOA ON"}) List<String> part2Keywords,
    @DefaultValue({"업데이트 내역", "업데이트 안내"}) List<String> updateKeywords,
    @DefaultValue({"상점", "패키지", "로아샵", "상품"}) List<String> shopKeywords,
    @DefaultValue("40") int reserve,
    @DefaultValue("48") int endingWithinHours,
    @DefaultValue("400") int keepDays,
    @DefaultValue("7") int freshDays) {
  public OfficialWatchPolicy {
    part2Keywords =
        part2Keywords == null
            ? List.of()
            : part2Keywords.stream().filter(k -> k != null && !k.isBlank()).toList();
    updateKeywords =
        updateKeywords == null
            ? List.of()
            : updateKeywords.stream().filter(k -> k != null && !k.isBlank()).toList();
    shopKeywords =
        shopKeywords == null
            ? List.of()
            : shopKeywords.stream().filter(k -> k != null && !k.isBlank()).toList();
  }
}
