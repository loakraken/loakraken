package com.loakraken.character.domain;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/** 시험용 원본 표: 보석 계산만 읽는 표 j1(S3)과 팔찌 속도 계산만 읽는 표 HZ(S5a)를 몇 번 읽는지 센다(PM 총괄 12-07). */
public final class KrakenCountingTables extends ObjectNode {
  public int gemReads;
  public int speedReads;

  public KrakenCountingTables(ObjectNode source) {
    super(JsonNodeFactory.instance);
    setAll(source);
  }

  @Override
  public JsonNode path(String name) {
    if ("j1".equals(name)) gemReads++;
    if ("HZ".equals(name)) speedReads++;
    return super.path(name);
  }
}
