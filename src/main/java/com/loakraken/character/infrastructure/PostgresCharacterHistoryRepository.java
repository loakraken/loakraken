package com.loakraken.character.infrastructure;

import com.loakraken.character.application.CharacterHistoryPort;
import com.loakraken.character.application.CharacterObservationPoint;
import com.loakraken.character.application.CharacterTitleObservation;
import com.loakraken.character.domain.CharacterProfile;
import com.loakraken.common.gamedata.GameEra;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class PostgresCharacterHistoryRepository implements CharacterHistoryPort {
  private final JdbcClient jdbc;
  private final GameEra era;

  PostgresCharacterHistoryRepository(JdbcClient jdbc, GameEra era) {
    this.jdbc = jdbc;
    this.era = era;
  }

  @Override
  @Transactional(timeout = 3)
  public void record(CharacterProfile profile, Instant fetchedAt) {
    var at = fetchedAt.atOffset(ZoneOffset.UTC);
    var now = era.current();
    // UPSERT가 캐릭터 행을 잠가 같은 캐릭터의 최신 관측 비교와 추가를 직렬화한다.
    // 최고 전투력은 같은 시기 안에서만 GREATEST다. 시기가 바뀐 뒤 첫 관측은 그 값으로 바꾼다(개편 전 값과 섞지 않음, 계산 검증 12-04).
    // 프로필만으로는 장비 관측 값(젬·효율·포지션)이 새로 오지 않으므로, 시기가 바뀐 첫 기록에서 비운다(GameEraSql, 다음 장비 관측이 채움).
    var characterId =
        jdbc.sql(
                """
      INSERT INTO characters (character_id, character_name, server_name, class_name, item_level, combat_power, best_combat_power, expedition_level, guild_name, guild_member_grade, image_url, last_synced_at, profile_refreshed_at, profile_checked_at, last_observed_era)
      VALUES (:id, :name, :server, :className, :itemLevel, :combatPower, :combatPower, :expeditionLevel, :guildName, :guildGrade, :imageUrl, :fetchedAt, :fetchedAt, :fetchedAt, :era)
      ON CONFLICT (server_name, character_name) DO UPDATE SET
        class_name = EXCLUDED.class_name, item_level = EXCLUDED.item_level,
        combat_power = EXCLUDED.combat_power,
        best_combat_power = CASE WHEN characters.last_observed_era = EXCLUDED.last_observed_era
          THEN GREATEST(characters.best_combat_power, EXCLUDED.combat_power) ELSE EXCLUDED.combat_power END,
      """
                    + GameEraSql.RESET_ON_ERA_CHANGE
                    + """
        last_observed_era = EXCLUDED.last_observed_era,
        expedition_level = COALESCE(EXCLUDED.expedition_level, characters.expedition_level),
        guild_name = EXCLUDED.guild_name, guild_member_grade = EXCLUDED.guild_member_grade,
        image_url = COALESCE(EXCLUDED.image_url, characters.image_url),
        last_synced_at = EXCLUDED.last_synced_at,
        profile_refreshed_at = EXCLUDED.profile_refreshed_at, profile_checked_at = EXCLUDED.profile_checked_at
      WHERE characters.last_synced_at <= EXCLUDED.last_synced_at
      RETURNING character_id
      """)
            .param("id", UUID.randomUUID())
            .param("name", profile.characterName())
            .param("server", profile.serverName())
            .param("className", profile.className())
            .param("itemLevel", profile.itemLevel())
            .param("combatPower", profile.combatPower())
            .param("expeditionLevel", profile.expeditionLevel())
            .param("guildName", guildName(profile.guildName()))
            .param("guildGrade", guildGrade(profile))
            .param("imageUrl", imageUrl(profile.imageUrl()))
            .param("fetchedAt", at)
            .param("era", now)
            .query(UUID.class)
            .optional();
    // 더 최신 수집이 이미 반영됐다면 오래된 결과로 최신 관측을 덮어쓰지 않는다.
    if (characterId.isEmpty()) return;

    // 같은 시기의 마지막 관측과만 비교한다: 시기가 바뀌면 값이 같아도 새 관측 행을 만든다(시기를 이어 붙이지 않음).
    var latest =
        jdbc.sql(
                """
      SELECT observation_id, class_name, character_level, item_level, combat_power, expedition_level
      FROM character_observation WHERE character_id = :id AND game_era = :era
      ORDER BY observed_at DESC, observation_sequence DESC LIMIT 1
      """)
            .param("id", characterId.get())
            .param("era", now)
            .query(
                (rs, row) ->
                    new Latest(
                        rs.getObject("observation_id", UUID.class),
                        new Values(
                            rs.getString("class_name"),
                            rs.getObject("character_level", Integer.class),
                            rs.getBigDecimal("item_level"),
                            rs.getBigDecimal("combat_power"),
                            rs.getObject("expedition_level", Integer.class))))
            .optional();
    var current =
        new Values(
            profile.className(),
            profile.characterLevel(),
            profile.itemLevel(),
            profile.combatPower(),
            profile.expeditionLevel());
    if (profile.title() != null && !profile.title().isBlank())
      jdbc.sql(
              """
        INSERT INTO character_title_observation (character_id, title, first_observed_at, last_observed_at)
        VALUES (:id, :title, :at, :at)
        ON CONFLICT (character_id, title) DO UPDATE SET
          first_observed_at = LEAST(character_title_observation.first_observed_at, EXCLUDED.first_observed_at),
          last_observed_at = GREATEST(character_title_observation.last_observed_at, EXCLUDED.last_observed_at)
        """)
          .param("id", characterId.get())
          .param("title", profile.title().strip())
          .param("at", at)
          .update();
    // 휘장: 응답에 장식 구역이 있을 때만 그 시점의 집합으로 바꾼다(구역이 없으면 모르는 것이라 그대로 둔다).
    if (profile.inner() != null && profile.inner().decorations() != null)
      recordEmblems(characterId.get(), profile.inner().decorations().emblems(), at);
    if (latest.isPresent() && latest.get().values().sameAs(current)) {
      jdbc.sql(
              """
        UPDATE character_observation SET last_confirmed_at = GREATEST(last_confirmed_at, :at)
        WHERE observation_id = :id
        """)
          .param("at", at)
          .param("id", latest.get().id())
          .update();
      return;
    }
    jdbc.sql(
            """
      INSERT INTO character_observation (observation_id, character_id, observed_at, last_confirmed_at,
        class_name, character_level, item_level, combat_power, expedition_level, game_era)
      VALUES (:id, :characterId, :at, :at, :className, :characterLevel, :itemLevel, :combatPower, :expeditionLevel, :era)
      """)
        .param("era", now)
        .param("id", UUID.randomUUID())
        .param("characterId", characterId.get())
        .param("at", at)
        .param("className", current.className())
        .param("characterLevel", current.characterLevel())
        .param("itemLevel", current.itemLevel())
        .param("combatPower", current.combatPower())
        .param("expeditionLevel", current.expeditionLevel())
        .update();
  }

  @Override
  @Transactional(readOnly = true, timeout = 3)
  public List<CharacterObservationPoint> latest(
      String characterName, String serverName, int gameEra, int limit) {
    // 요청한 시기의 관측만(기본은 지금 시기). 처리정지 목록은 어느 시기를 읽든 지금 목록으로 거른다.
    var points =
        jdbc.sql(
                """
      SELECT o.observed_at, o.last_confirmed_at, o.class_name, o.character_level, o.item_level,
        o.combat_power, o.expedition_level
      FROM character_observation o JOIN characters c ON c.character_id = o.character_id
      WHERE c.server_name = :server AND c.character_name = :name AND o.game_era = :era
      """
                    + StopListSql.NOT_EXCLUDED
                    + " ORDER BY o.observed_at DESC, o.observation_sequence DESC LIMIT :limit")
            .param("server", serverName)
            .param("name", characterName)
            .param("era", gameEra)
            .param("limit", limit)
            .query(
                (rs, row) ->
                    new CharacterObservationPoint(
                        rs.getObject("observed_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("last_confirmed_at", OffsetDateTime.class).toInstant(),
                        rs.getString("class_name"),
                        rs.getObject("character_level", Integer.class),
                        rs.getBigDecimal("item_level"),
                        rs.getBigDecimal("combat_power"),
                        rs.getObject("expedition_level", Integer.class)))
            .list();
    var ascending = new ArrayList<>(points);
    java.util.Collections.reverse(ascending);
    return ascending;
  }

  @Override
  @Transactional(readOnly = true, timeout = 3)
  public List<RosterTitle> rosterTitles(
      String serverName, java.util.Collection<String> characterNames) {
    if (characterNames.isEmpty()) return List.of();
    return jdbc.sql(
            """
      SELECT title, first_observed_at, last_observed_at, character_name FROM (
        SELECT t.title, t.first_observed_at, c.character_name,
          MAX(t.last_observed_at) OVER (PARTITION BY t.title) AS last_observed_at,
          ROW_NUMBER() OVER (PARTITION BY t.title ORDER BY t.first_observed_at, c.character_name) AS rn
        FROM character_title_observation t JOIN characters c ON c.character_id = t.character_id
        WHERE c.server_name = :server AND c.character_name IN (:names)
      """
                + StopListSql.NOT_EXCLUDED
                + """

      ) x WHERE rn = 1
      ORDER BY first_observed_at, title
      """)
        .param("server", serverName)
        .param("names", List.copyOf(characterNames))
        .query(
            (rs, row) ->
                new RosterTitle(
                    rs.getString("title"),
                    rs.getObject("first_observed_at", OffsetDateTime.class).toInstant(),
                    rs.getObject("last_observed_at", OffsetDateTime.class).toInstant(),
                    rs.getString("character_name")))
        .list();
  }

  @Override
  public int titleObservedCharacters(
      String serverName, java.util.Collection<String> characterNames) {
    if (characterNames.isEmpty()) return 0;
    return jdbc.sql(
            """
      SELECT COUNT(DISTINCT t.character_id)
      FROM character_title_observation t JOIN characters c ON c.character_id = t.character_id
      WHERE c.server_name = :server AND c.character_name IN (:names)
      """
                + StopListSql.NOT_EXCLUDED)
        .param("server", serverName)
        .param("names", List.copyOf(characterNames))
        .query(Integer.class)
        .single();
  }

  @Override
  public List<CharacterTitleObservation> titles(String characterName, String serverName) {
    return jdbc.sql(
            """
      SELECT t.title, t.first_observed_at, t.last_observed_at
      FROM character_title_observation t JOIN characters c ON c.character_id = t.character_id
      WHERE c.server_name = :server AND c.character_name = :name
      """
                + StopListSql.NOT_EXCLUDED
                + " ORDER BY t.first_observed_at, t.title")
        .param("server", serverName)
        .param("name", characterName)
        .query(
            (rs, row) ->
                new CharacterTitleObservation(
                    rs.getString("title"),
                    rs.getObject("first_observed_at", OffsetDateTime.class).toInstant(),
                    rs.getObject("last_observed_at", OffsetDateTime.class).toInstant()))
        .list();
  }

  private record Latest(UUID id, Values values) {}

  private record Values(
      String className,
      Integer characterLevel,
      BigDecimal itemLevel,
      BigDecimal combatPower,
      Integer expeditionLevel) {
    boolean sameAs(Values other) {
      return Objects.equals(className, other.className)
          && Objects.equals(characterLevel, other.characterLevel)
          && same(itemLevel, other.itemLevel)
          && same(combatPower, other.combatPower)
          && Objects.equals(expeditionLevel, other.expeditionLevel);
    }

    private static boolean same(BigDecimal left, BigDecimal right) {
      return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }
  }

  /** 길드 이름(#301): 공백·빈 값은 길드 없음(NULL), 64자를 넘으면 저장하지 않는다. */
  private static String guildName(String value) {
    if (value == null || value.isBlank()) return null;
    var name = value.strip();
    return name.length() > 64 ? null : name;
  }

  /** 길드 직위(공식 문자열 그대로, L36). 길드가 없으면 직위도 남기지 않는다(옛 직위가 남지 않게). */
  private static String guildGrade(CharacterProfile profile) {
    if (guildName(profile.guildName()) == null || profile.inner() == null) return null;
    var grade = profile.inner().guildMemberGrade();
    if (grade == null || grade.isBlank()) return null;
    var value = grade.strip();
    return value.length() > 32 ? null : value;
  }

  /** 자동완성 초상(#369). https 주소만 512자까지 저장한다. */
  private void recordEmblems(UUID characterId, List<String> emblems, OffsetDateTime at) {
    jdbc.sql("DELETE FROM character_emblem WHERE character_id = :id")
        .param("id", characterId)
        .update();
    var urls = new java.util.LinkedHashSet<String>();
    for (var emblem : emblems) {
      var url = emblemUrl(emblem);
      if (url != null) urls.add(url);
    }
    for (var url : urls)
      jdbc.sql("INSERT INTO character_emblem (character_id, icon_url) VALUES (:id, :url)")
          .param("id", characterId)
          .param("url", url)
          .update();
    jdbc.sql("UPDATE characters SET emblems_observed_at = :at WHERE character_id = :id")
        .param("at", at)
        .param("id", characterId)
        .update();
  }

  /** 공식 이미지 서버 주소만(https, 호스트 소문자), 쿼리·조각을 뺀다. 묶음 기준이라 같은 그림은 같은 문자열이 된다. 그 밖은 null. */
  static String emblemUrl(String value) {
    if (value == null || value.isBlank()) return null;
    try {
      var uri = java.net.URI.create(value.strip());
      var host = uri.getHost() == null ? null : uri.getHost().toLowerCase(java.util.Locale.ROOT);
      if (!"https".equalsIgnoreCase(uri.getScheme()) || !OFFICIAL_IMAGE_HOST.equals(host))
        return null;
      if (uri.getPort() != -1 || uri.getRawPath() == null || uri.getRawPath().isEmpty())
        return null;
      var url = "https://" + host + uri.getRawPath();
      return url.length() <= 512 ? url : null;
    } catch (IllegalArgumentException exception) {
      return null;
    }
  }

  static final String OFFICIAL_IMAGE_HOST = "cdn-lostark.game.onstove.com";

  private static String imageUrl(String value) {
    if (value == null || value.isBlank()) return null;
    var url = value.strip();
    return url.startsWith("https://") && url.length() <= 512 ? url : null;
  }
}
