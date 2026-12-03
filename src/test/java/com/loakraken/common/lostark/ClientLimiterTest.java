package com.loakraken.common.lostark;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.loakraken.common.api.BusinessException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ClientLimiterTest {
  private final MutableClock clock = new MutableClock();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

  @Test
  void 버킷마다_분당_한도를_넘으면_창이_끝날_때까지_거절한다() {
    var limiter = limiter(new ClientLimitProperties(true, 2, 2, 3, 3, true, 2, 6, 20, 5, 5));
    String client = limiter.clientKey("203.0.113.7");
    for (int i = 0; i < 3; i++)
      assertThat(limiter.check(ClientLimiter.Bucket.GENERAL, client).allowed()).isTrue();
    var rejected = limiter.check(ClientLimiter.Bucket.GENERAL, client);
    assertThat(rejected.allowed()).isFalse();
    // 2026-10-04T00:00:20Z → 창 끝(00:01:00)까지 40초
    assertThat(rejected.retryAfterSeconds()).isEqualTo(40);
    // 다른 클라이언트·다른 버킷은 따로 센다.
    assertThat(
            limiter.check(ClientLimiter.Bucket.GENERAL, limiter.clientKey("203.0.113.8")).allowed())
        .isTrue();
    assertThat(limiter.check(ClientLimiter.Bucket.STATS, client).allowed()).isTrue();
    clock.now = clock.now.plusSeconds(40);
    assertThat(limiter.check(ClientLimiter.Bucket.GENERAL, client).allowed()).isTrue();
    assertThat(
            registry
                .get("loakraken.client.limit")
                .tag("bucket", "general")
                .tag("event", "reject")
                .counter()
                .count())
        .isEqualTo(1);
  }

  @Test
  void 클라이언트_키는_주소를_담지_않고_같은_주소면_같다() {
    var limiter = limiter(new ClientLimitProperties(true, 2, 2, 3, 3, true, 2, 6, 20, 5, 5));
    String key = limiter.clientKey("203.0.113.7");
    assertThat(key).hasSize(32).doesNotContain("203").isEqualTo(limiter.clientKey("203.0.113.7"));
    assertThat(key).isNotEqualTo(limiter.clientKey("203.0.113.8"));
  }

  @Test
  void 저장소_장애면_제한하지_않고_지표를_남긴다() {
    var limiter =
        new ClientLimiter(
            new ClientLimitProperties(true, 1, 1, 1, 1, true, 2, 6, 20, 5, 5),
            (key, ttl) -> {
              throw new ClientLimitStore.Unavailable(new IllegalStateException("down"));
            },
            clock,
            registry,
            "key");
    for (int i = 0; i < 3; i++)
      assertThat(limiter.check(ClientLimiter.Bucket.GENERAL, "c").allowed()).isTrue();
    assertThat(registry.get("loakraken.client.limit").tag("event", "unavailable").counter().count())
        .isEqualTo(3);
  }

  @Test
  void 공식_호출은_요청_클라이언트에만_매기고_공유_예산을_쓰기_전에_거절한다() {
    var limiter = limiter(new ClientLimitProperties(true, 2, 10, 10, 10, true, 2, 6, 20, 5, 5));
    var gateStore = new MemoryGateStore(clock);
    var gate =
        new LostArkRequestGate(
            clock, properties(), new LostArkMetrics(registry), gateStore, limiter);
    // 클라이언트가 없는 호출(수집기·예열)은 세지 않는다.
    for (int i = 0; i < 5; i++) {
      gate.acquire();
      gate.release();
    }
    limiter.enter("client-a");
    try {
      for (int i = 0; i < 2; i++) {
        gate.acquire();
        gate.release();
      }
      assertThatThrownBy(gate::acquire)
          .isInstanceOfSatisfying(
              BusinessException.class,
              exception ->
                  assertThat(exception.errorCode())
                      .isEqualTo(LostArkErrorCode.CLIENT_RATE_LIMITED));
    } finally {
      limiter.exit();
    }
    // 거절된 호출은 공유 예산(90)에 기록되지 않았다: 5 + 2 = 7회만 썼다.
    assertThat(gateStore.available(7, 0)).isFalse();
    assertThat(gateStore.available(8, 0)).isTrue();
    // 사용자 몫을 남기는 호출(withReserve)은 클라이언트 한도에 매기지 않는다.
    limiter.enter("client-a");
    try {
      gate.withReserve(
          10,
          () -> {
            gate.acquire();
            gate.release();
            return null;
          });
    } finally {
      limiter.exit();
    }
    // 다른 클라이언트는 영향이 없다.
    limiter.enter("client-b");
    try {
      gate.acquire();
      gate.release();
    } finally {
      limiter.exit();
    }
  }

  @Test
  void 남은_공식_칸을_올리지_않고_읽고_일괄_불러오기는_6을_남기고_멈춘다() {
    // #614: 공식 칸 10. 세지 않는 경로(클라이언트 없음)는 막지 않으므로 '남은 칸'도 끝이 없다.
    var limiter = limiter(new ClientLimitProperties(true, 10, 10, 10, 10, true, 2, 6, 20, 5, 5));
    var gate =
        new LostArkRequestGate(
            clock, properties(), new LostArkMetrics(registry), new MemoryGateStore(clock), limiter);
    assertThat(gate.remainingClientOfficial()).isEqualTo(Integer.MAX_VALUE);
    assertThat(gate.bulkMayContinue()).isTrue();
    limiter.enter("client-bulk");
    try {
      assertThat(gate.remainingClientOfficial()).isEqualTo(10);
      for (int i = 0; i < 3; i++) {
        gate.acquire();
        gate.release();
      }
      // 읽기는 칸을 쓰지 않는다.
      assertThat(gate.remainingClientOfficial()).isEqualTo(7);
      assertThat(gate.remainingClientOfficial()).isEqualTo(7);
      assertThat(gate.bulkMayContinue()).isTrue();
      gate.acquire();
      gate.release();
      // 남은 6 = BULK_KEEP_OFFICIAL이면 더 부르지 않는다.
      assertThat(gate.remainingClientOfficial()).isEqualTo(LostArkRequestGate.BULK_KEEP_OFFICIAL);
      assertThat(gate.bulkMayContinue()).isFalse();
      // 창이 바뀌면 다시 찬다.
      clock.now = clock.now.plusSeconds(60);
      assertThat(gate.remainingClientOfficial()).isEqualTo(10);
    } finally {
      limiter.exit();
    }
  }

  @Test
  @org.junit.jupiter.api.extension.ExtendWith(
      org.springframework.boot.test.system.OutputCaptureExtension.class)
  void 거절_로그는_버킷_경로_키_앞_6자리만_남기고_한_분에_처음_몇_건만이다(
      org.springframework.boot.test.system.CapturedOutput output) {
    // #616: 경로는 자원명까지만(이름이 들어갈 수 있는 뒤쪽은 …), 클라이언트는 HMAC 키 앞 6자리, 주소·이름 없음.
    var limiter = limiter(new ClientLimitProperties(true, 2, 2, 1, 1, true, 2, 6, 20, 5, 5));
    var client = limiter.clientKey("203.0.113.77");
    limiter.enterRoute("GET", "/api/v1/characters/검증캐릭터/siblings");
    try {
      for (int i = 0; i < 1 + ClientLimiter.REJECT_LOGS_PER_WINDOW + 3; i++)
        limiter.check(ClientLimiter.Bucket.GENERAL, client);
    } finally {
      limiter.exitRoute();
    }
    var lines =
        output.getOut().lines().filter(line -> line.contains("event=client_limit_reject")).toList();
    assertThat(lines).hasSize(ClientLimiter.REJECT_LOGS_PER_WINDOW);
    assertThat(lines.getFirst())
        .contains("bucket=general")
        .contains("route=GET /api/v1/characters/…")
        .contains("client=" + client.substring(0, 6))
        .doesNotContain("검증캐릭터")
        .doesNotContain("203.0.113.77")
        .doesNotContain(client.substring(0, 7));
    // 지표는 거절을 전부 센다.
    assertThat(registry.get("loakraken.client.limit").tag("event", "reject").counter().count())
        .isEqualTo(ClientLimiter.REJECT_LOGS_PER_WINDOW + 3);
  }

  @Test
  @org.junit.jupiter.api.extension.ExtendWith(
      org.springframework.boot.test.system.OutputCaptureExtension.class)
  void 되돌리는_버킷의_거절도_한_분에_처음_몇_건만_로그에_남긴다(
      org.springframework.boot.test.system.CapturedOutput output) {
    // 되돌리는 버킷(재료 검색 클라이언트 몫)은 거절 때 카운터를 되돌려 한도 + 1에 머물므로 로그 상한을 따로 센다.
    var limiter =
        limiter(new ClientLimitProperties(true, 2, 2, 10, 10, true, 2, 6, 20, 5, 5, 10, 3, 1, 36));
    var client = limiter.clientKey("203.0.113.78");
    limiter.enter(client);
    limiter.enterRoute("POST", "/api/v1/markets/material-prices");
    int rejected = 0;
    try {
      for (int i = 0; i < 1 + ClientLimiter.REJECT_LOGS_PER_WINDOW + 3; i++)
        try {
          limiter.chargeRefundable(ClientLimiter.Bucket.MATERIAL_SEARCH);
        } catch (com.loakraken.common.api.BusinessException exception) {
          rejected++;
        }
    } finally {
      limiter.exitRoute();
      limiter.exit();
    }
    assertThat(rejected).isEqualTo(ClientLimiter.REJECT_LOGS_PER_WINDOW + 3);
    var lines =
        output.getOut().lines().filter(line -> line.contains("event=client_limit_reject")).toList();
    assertThat(lines).hasSize(ClientLimiter.REJECT_LOGS_PER_WINDOW);
    assertThat(lines.getFirst())
        .contains("bucket=material_search")
        .contains("route=POST /api/v1/markets/…")
        .contains("client=" + client.substring(0, 6))
        .doesNotContain("203.0.113.78");
  }

  @Test
  void 로그용_경로와_키는_값을_남기지_않는다() {
    assertThat(ClientLimiter.routeHint("POST", "/api/v1/characters/roster-combat-power/refresh"))
        .isEqualTo("POST /api/v1/characters/…");
    assertThat(ClientLimiter.routeHint("GET", "/api/v1/guilds/서버/길드"))
        .isEqualTo("GET /api/v1/guilds/…");
    assertThat(ClientLimiter.routeHint("GET", "/api/v1/rankings"))
        .isEqualTo("GET /api/v1/rankings");
    assertThat(ClientLimiter.routeHint("GET", "/api/v1/Name")).isEqualTo("GET /api/v1/*");
    // 알려진 자원명이 아니면 소문자여도 남기지 않는다.
    assertThat(ClientLimiter.routeHint("GET", "/api/v1/secret-token/x"))
        .isEqualTo("GET /api/v1/*/…");
    assertThat(ClientLimiter.routeHint("GET", "/other/v9/characters")).isEqualTo("GET *");
    assertThat(ClientLimiter.routeHint("GET", "/api")).isEqualTo("GET *");
    assertThat(ClientLimiter.shortKey("0123456789abcdef")).isEqualTo("012345");
    assertThat(ClientLimiter.shortKey("bot:fedcba9876543210")).isEqualTo("bot:fedcba");
    assertThat(ClientLimiter.shortKey("all")).isEqualTo("bot-all");
    assertThat(ClientLimiter.shortKey("shared")).isEqualTo("shared");
    // 요청 밖(백그라운드)은 경로가 없다.
    assertThat(ClientLimiter.route()).isEqualTo("-");
  }

  @Test
  void 끄면_세지_않는다() {
    var limiter = limiter(new ClientLimitProperties(false, 0, 0, 0, 0, true, 2, 6, 20, 5, 5));
    assertThat(limiter.check(ClientLimiter.Bucket.GENERAL, "c").allowed()).isTrue();
    limiter.enter("c");
    try {
      limiter.chargeOfficial();
    } finally {
      limiter.exit();
    }
  }

  @Test
  void 랭킹_아래_경로도_통계_칸으로_센다() {
    for (var path :
        new String[] {
          "/api/v1/rankings",
          "/api/v1/rankings/bracelets",
          "/api/v1/rankings/ark-grid-gems",
          "/api/v1/rankings/rosters",
          "/api/v1/rankings/guilds",
          "/api/v1/rankings/collectibles",
          "/api/v1/rankings/collectibles/standing",
          "/api/v1/rankings/class-engravings",
          "/api/v1/stats/summary",
          "/api/v1/characters/rank",
          // 캐릭터 순위 기록(보안 12-03 조건 3): 일반 칸(240/분)이 아니라 통계 칸으로.
          "/api/v1/characters/rank-history"
        }) assertThat(ClientLimitFilter.stats(path)).as(path).isTrue();
    for (var path :
        new String[] {
          "/api/v1/rankingsx",
          "/api/v1/characters/search",
          "/api/v1/markets/board",
          "/api/v1/characters/rank-history/x"
        }) assertThat(ClientLimitFilter.stats(path)).as(path).isFalse();
  }

  @Test
  void 경로_판정은_원문_URI가_아니라_정규화된_서블릿_경로로_한다() {
    // 원문 URI에 경로 매개변수(';…')가 있어도 컨테이너가 정한 서블릿 경로로 판정한다.
    var request = new MockHttpServletRequest("GET", "/api/v1/rankings;x=1/guilds");
    request.setServletPath("/api/v1/rankings/guilds");
    assertThat(ClientLimitFilter.path(request)).isEqualTo("/api/v1/rankings/guilds");
    assertThat(ClientLimitFilter.stats(ClientLimitFilter.path(request))).isTrue();
    var prefixed = new MockHttpServletRequest("GET", "/api;x/v1/markets/tabs");
    prefixed.setServletPath("/api/v1/markets/tabs");
    assertThat(ClientLimitFilter.path(prefixed)).isEqualTo("/api/v1/markets/tabs");
    // 서블릿 경로가 비면(서블릿 테스트) 원문 URI에서 문맥 경로를 뺀다.
    var bare = new MockHttpServletRequest("GET", "/ctx/api/v1/rankings");
    bare.setContextPath("/ctx");
    assertThat(ClientLimitFilter.path(bare)).isEqualTo("/api/v1/rankings");
  }

  @Test
  void 기본_한도에서_사람이_랭킹을_넘겨_보는_정도는_막히지_않는다() throws Exception {
    // 기본값(STATS 60, GENERAL 240). 웹은 페이지·탭·조건을 바꿀 때마다 한 번 부른다(입력은 0.3초 뒤). 1분 안에 랭킹 30쪽 넘기기 + 캐릭터
    // 10명 보기(순위·수집품 순위 2번씩) = 통계 칸 50번 — 모두 통과하고, 그 분의 61번째 통계 요청부터 막힌다.
    var limiter = limiter(new ClientLimitProperties(true, 20, 60, 240, 120, true, 2, 6, 20, 5, 5));
    var filter = filter(limiter);
    var address = "203.0.113.90";
    var tabs =
        new String[] {
          "/api/v1/rankings",
          "/api/v1/rankings/rosters",
          "/api/v1/rankings/guilds",
          "/api/v1/rankings/collectibles",
          "/api/v1/rankings/bracelets"
        };
    for (int i = 0; i < 30; i++)
      assertThat(run(filter, tabs[i % tabs.length], address, null).getStatus()).isEqualTo(200);
    for (int i = 0; i < 10; i++) {
      assertThat(run(filter, "/api/v1/characters/rank", address, null).getStatus()).isEqualTo(200);
      assertThat(run(filter, "/api/v1/rankings/collectibles/standing", address, null).getStatus())
          .isEqualTo(200);
    }
    for (int i = 0; i < 10; i++)
      assertThat(run(filter, "/api/v1/rankings/guilds", address, null).getStatus()).isEqualTo(200);
    assertThat(run(filter, "/api/v1/rankings/guilds", address, null).getStatus()).isEqualTo(429);
    // 통계가 아닌 경로는 일반 칸만 센다.
    assertThat(run(filter, "/api/v1/markets/board", address, null).getStatus()).isEqualTo(200);
  }

  @Test
  void 필터는_주소를_세고_루프백은_세지_않는다() throws Exception {
    var limiter = limiter(new ClientLimitProperties(true, 2, 1, 3, 3, true, 2, 6, 20, 5, 5));
    var filter = filter(limiter);
    for (int i = 0; i < 5; i++)
      assertThat(run(filter, "/api/v1/markets/tabs", "127.0.0.1", null).getStatus()).isEqualTo(200);
    // 사설 주소도 센다(GENERAL 3): 네 번째는 거절.
    for (int i = 0; i < 3; i++)
      assertThat(run(filter, "/api/v1/markets/tabs", "172.18.0.5", null).getStatus())
          .isEqualTo(200);
    assertThat(run(filter, "/api/v1/markets/tabs", "172.18.0.5", null).getStatus()).isEqualTo(429);
    // STATS는 1회: 두 번째 통계 요청은 GENERAL 안이어도 거절
    assertThat(run(filter, "/api/v1/stats/summary", "203.0.113.7", null).getStatus())
        .isEqualTo(200);
    var rejected = run(filter, "/api/v1/rankings", "203.0.113.7", null);
    assertThat(rejected.getStatus()).isEqualTo(429);
    assertThat(rejected.getHeader("Retry-After")).isEqualTo("40");
    assertThat(rejected.getContentAsString())
        .contains("\"code\":\"CLIENT_RATE_LIMITED\"")
        .contains("\"data\":null");
    // IPv6는 /64로 묶는다.
    assertThat(run(filter, "/api/v1/markets/tabs", "2001:db8:1:2::1", null).getStatus())
        .isEqualTo(200);
    assertThat(run(filter, "/api/v1/markets/tabs", "2001:db8:1:2::2", null).getStatus())
        .isEqualTo(200);
    assertThat(run(filter, "/api/v1/markets/tabs", "2001:db8:1:2::3", null).getStatus())
        .isEqualTo(200);
    assertThat(run(filter, "/api/v1/markets/tabs", "2001:db8:1:2::4", null).getStatus())
        .isEqualTo(429);
  }

  @Test
  void 봇은_주소별로_세어_한_주소가_다른_봇_주소를_막지_않는다() throws Exception {
    var limiter = limiter(new ClientLimitProperties(true, 2, 10, 10, 2, true, 2, 6, 20, 5, 5));
    var filter = filter(limiter);
    assertThat(run(filter, "/api/v1/characters/search", "66.249.66.1", "1").getStatus())
        .isEqualTo(200);
    assertThat(run(filter, "/api/v1/characters/search", "66.249.66.1", "1").getStatus())
        .isEqualTo(200);
    // 같은 주소의 세 번째 봇 요청은 그 주소의 BOT 한도(2)에 걸린다.
    assertThat(run(filter, "/api/v1/characters/search", "66.249.66.1", "1").getStatus())
        .isEqualTo(429);
    // 다른 봇 주소는 막히지 않는다.
    assertThat(run(filter, "/api/v1/characters/search", "66.249.66.2", "1").getStatus())
        .isEqualTo(200);
    // 사람 요청은 BOT과 따로 센다.
    assertThat(run(filter, "/api/v1/characters/search", "66.249.66.1", null).getStatus())
        .isEqualTo(200);
  }

  /**
   * 봇 표시는 웹이 User-Agent로 붙여 흉내 낼 수 있다(#458 P2 ①). 역방향 DNS로 크롤러 이름이 확인되지 않는 주소의 봇 표시 요청은 봇 칸이 아니라 그
   * 주소의 사람 칸(GENERAL)을 쓰고, 공식 호출은 확인된 봇의 합계 상한이 아니라 사람 클라이언트 한도로 센다(주소별 봇 한도와 따로 둔 합계 상한도 함께, 아래
   * 테스트).
   */
  @Test
  void 크롤러로_확인되지_않은_주소의_봇_표시는_사람_칸으로_센다() throws Exception {
    // GENERAL 3, BOT 2.
    var limiter = limiter(new ClientLimitProperties(true, 2, 10, 3, 2, true, 2, 6, 20, 5, 5));
    var filter = filter(limiter);
    var spoofed = "203.0.113.66";
    for (int i = 0; i < 3; i++)
      assertThat(run(filter, "/api/v1/characters/search", spoofed, "1").getStatus()).isEqualTo(200);
    // 봇 칸(2)이었다면 세 번째가 이미 막혔다. 사람 칸(3)을 다 썼으므로 같은 주소의 표시 없는 요청도 막힌다.
    assertThat(run(filter, "/api/v1/characters/search", spoofed, null).getStatus()).isEqualTo(429);
    // 그 요청 안의 공식 호출은 사람 클라이언트 한도(OFFICIAL 2)와 주소별 봇 한도(5) 가운데 작은 쪽까지다.
    var request = request("/api/v1/characters/search", "203.0.113.67", "1");
    var remaining = new java.util.concurrent.atomic.AtomicInteger(-1);
    filter.doFilter(
        request,
        new MockHttpServletResponse(),
        (req, res) -> remaining.set(limiter.remainingOfficial()));
    assertThat(remaining).hasValue(2);
    // 확인된 크롤러 주소는 지금처럼 봇 칸이다.
    var crawler = "66.249.66.9";
    assertThat(run(filter, "/api/v1/characters/search", crawler, "1").getStatus()).isEqualTo(200);
    assertThat(run(filter, "/api/v1/characters/search", crawler, "1").getStatus()).isEqualTo(200);
    assertThat(run(filter, "/api/v1/characters/search", crawler, "1").getStatus()).isEqualTo(429);
  }

  /**
   * 크롤러로 확인되지 않은 주소의 봇 표시 요청이 일으키는 공식 호출: 주소마다 봇 주소별 한도(기본 5)를 받고, 그런 요청이 모두 함께 쓰는 합계 상한(기본 20)을 넘지
   * 못한다. 사람 한도(주소마다 20, 주소 사이 상한 없음)로 세면 주소를 늘려 공유 게이트를 다 쓸 수 있다. 확인된 크롤러의 합계 상한과는 따로 센다.
   */
  @Test
  void 확인되지_않은_봇_표시_요청의_공식_호출은_주소별_한도와_따로_둔_합계_상한을_받는다() throws Exception {
    var limiter = limiter(new ClientLimitProperties(true, 20, 60, 240, 120, true, 2, 6, 20, 5, 5));
    var filter = filter(limiter);
    var allowed = new java.util.ArrayList<Integer>();
    for (int n = 0; n < 6; n++)
      allowed.add(officialCalls(filter, limiter, "203.0.113." + (100 + n), "1", 8));
    // 주소마다 5회, 여섯 주소 합계 20회까지(사람 한도였다면 주소마다 8회, 합계 48회).
    assertThat(allowed).allMatch(count -> count <= 5);
    assertThat(allowed.stream().mapToInt(Integer::intValue).sum()).isEqualTo(20);
    // 다섯 번째 주소부터는 주소별 칸이 남아 있어도 합계 상한에 막힌다.
    assertThat(allowed).containsExactly(5, 5, 5, 5, 0, 0);
    assertThat(
            registry
                .find("loakraken.client.limit")
                .tag("bucket", "unverified_bot_official")
                .tag("event", "reject")
                .counter())
        .isNotNull();
    // 확인된 크롤러는 그 합계를 쓰지 않는다(자기 주소별 5회).
    assertThat(officialCalls(filter, limiter, "66.249.66.20", "1", 6)).isEqualTo(5);
    // 같은 주소의 표시 없는 요청은 사람 한도(20)에서 표시 요청이 쓴 5회를 뺀 만큼이다.
    assertThat(officialCalls(filter, limiter, "203.0.113.100", null, 20)).isEqualTo(15);
    // 합계 상한은 주소별 봇 한도보다 커야 한다(한 주소가 합계를 혼자 다 쓰지 못하게).
    assertThatThrownBy(
            () ->
                new ClientLimitProperties(
                    true, 20, 60, 240, 120, true, 2, 6, 20, 5, 5, 10, 3, 15, 36, 5))
        .isInstanceOf(IllegalArgumentException.class);
  }

  /**
   * 실제 기본 설정(@DefaultValue로 묶은 값)에서 확인되지 않은 표시 요청이 볼 수 있는 남은 공식 호출은 주소별 봇 한도(5)까지다(사람 한도 20이 아니라).
   * 손으로 만든 설정이 아니라 설정 묶기로 만들어, 기본값이 바뀌면 이 시험이 알린다(#1071 코드 리뷰 P3).
   */
  @Test
  void 기본_설정에서_확인되지_않은_표시_요청의_남은_공식_호출은_주소별_봇_한도다() throws Exception {
    var defaults =
        new org.springframework.boot.context.properties.bind.Binder(
                new org.springframework.boot.context.properties.source
                    .MapConfigurationPropertySource())
            .bindOrCreate("lostark.client-limit", ClientLimitProperties.class);
    assertThat(defaults.officialPerMinute()).isEqualTo(20);
    assertThat(defaults.botAddressOfficialPerMinute()).isEqualTo(5);
    assertThat(defaults.unverifiedBotOfficialPerMinute()).isEqualTo(20);
    var limiter = limiter(defaults);
    var filter = filter(limiter);
    var remaining = new java.util.concurrent.atomic.AtomicInteger(-1);
    filter.doFilter(
        request("/api/v1/characters/search", "203.0.113.150", "1"),
        new MockHttpServletResponse(),
        (req, res) -> remaining.set(limiter.remainingOfficial()));
    assertThat(remaining).hasValue(defaults.botAddressOfficialPerMinute());
    // 표시 없는 같은 주소는 사람 한도 그대로.
    filter.doFilter(
        request("/api/v1/characters/search", "203.0.113.150", null),
        new MockHttpServletResponse(),
        (req, res) -> remaining.set(limiter.remainingOfficial()));
    assertThat(remaining).hasValue(defaults.officialPerMinute());
  }

  /** 한 요청 안에서 공식 호출을 tries번 해 보고 허락된 횟수를 돌려준다. */
  private static int officialCalls(
      ClientLimitFilter filter, ClientLimiter limiter, String address, String bot, int tries)
      throws Exception {
    var allowed = new java.util.concurrent.atomic.AtomicInteger();
    filter.doFilter(
        request("/api/v1/characters/search", address, bot),
        new MockHttpServletResponse(),
        (req, res) -> {
          for (int i = 0; i < tries; i++) {
            try {
              limiter.chargeOfficial();
              allowed.incrementAndGet();
            } catch (BusinessException rejected) {
              // 거절은 세지 않는다.
            }
          }
        });
    return allowed.get();
  }

  @Test
  void 봇_표시_요청도_통계_경로는_그_주소의_STATS_한도를_받는다() throws Exception {
    var limiter = limiter(new ClientLimitProperties(true, 20, 60, 240, 120, true, 2, 6, 20, 5, 5));
    var filter = filter(limiter);
    for (int i = 0; i < 60; i++)
      assertThat(run(filter, "/api/v1/rankings", "66.249.70.1", "1").getStatus()).isEqualTo(200);
    var rejected = run(filter, "/api/v1/stats/summary", "66.249.70.1", "1");
    assertThat(rejected.getStatus()).isEqualTo(429);
    assertThat(rejected.getContentAsString()).contains("CLIENT_RATE_LIMITED");
    // 통계가 아닌 경로는 BOT 한도(120) 안이면 계속 되고, 다른 봇 주소의 통계 경로도 된다.
    assertThat(run(filter, "/api/v1/characters/search", "66.249.70.1", "1").getStatus())
        .isEqualTo(200);
    assertThat(run(filter, "/api/v1/stats/summary", "66.249.70.2", "1").getStatus()).isEqualTo(200);
  }

  @Test
  void 봇_공식_호출은_주소별_한도와_모든_봇_합계_상한을_함께_센다() {
    // 봇 주소별 공식 호출 2, 모든 봇 합계 3.
    var limiter = limiter(new ClientLimitProperties(true, 2, 10, 10, 10, true, 2, 6, 3, 2, 5));
    Runnable charge = limiter::chargeOfficial;
    limiter.enter(limiter.botKey("66.249.66.1"));
    try {
      charge.run();
      charge.run();
      // 같은 봇 주소의 세 번째는 주소별 한도.
      assertThatThrownBy(charge::run).isInstanceOf(BusinessException.class);
    } finally {
      limiter.exit();
    }
    limiter.enter(limiter.botKey("66.249.66.2"));
    try {
      // 주소별로 거절된 호출은 합계에 세지 않는다. 앞 주소 2회 + 이 주소 1회 = 합계 3까지 되고, 이 주소의 두 번째(주소별 2 이내)는
      // 모든 봇 합계 상한 3에 걸린다.
      charge.run();
      assertThatThrownBy(charge::run).isInstanceOf(BusinessException.class);
    } finally {
      limiter.exit();
    }
    // 사람 클라이언트는 봇 합계 상한과 관계없다.
    limiter.enter(limiter.clientKey("203.0.113.9"));
    try {
      charge.run();
    } finally {
      limiter.exit();
    }
  }

  @Test
  void 봇_한_주소는_기본값으로_공식_호출_5회까지이고_사람_클라이언트는_20회다() {
    // 한 봇 주소가 모든 봇 합계 상한(20)을 혼자 다 쓰지 못한다.
    var limiter = limiter(new ClientLimitProperties(true, 20, 60, 240, 120, true, 2, 5, 20, 5, 5));
    limiter.enter(limiter.botKey("66.249.66.3"));
    try {
      for (int i = 0; i < 5; i++) limiter.chargeOfficial();
      assertThatThrownBy(limiter::chargeOfficial).isInstanceOf(BusinessException.class);
    } finally {
      limiter.exit();
    }
    limiter.enter(limiter.botKey("66.249.66.4"));
    try {
      limiter.chargeOfficial();
    } finally {
      limiter.exit();
    }
    limiter.enter(limiter.clientKey("203.0.113.10"));
    try {
      for (int i = 0; i < 20; i++) limiter.chargeOfficial();
      assertThatThrownBy(limiter::chargeOfficial).isInstanceOf(BusinessException.class);
    } finally {
      limiter.exit();
    }
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new ClientLimitProperties(true, 20, 60, 240, 120, true, 2, 5, 20, 20, 5))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void 봇_한도는_일반_클라이언트_한도보다_클_수_없다() {
    var defaults = new ClientLimitProperties(true, 20, 60, 240, 120, true, 2, 6, 20, 5, 5);
    assertThat(defaults.botPerMinute()).isLessThanOrEqualTo(defaults.generalPerMinute());
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new ClientLimitProperties(true, 20, 60, 240, 241, true, 2, 6, 20, 5, 5))
        .isInstanceOf(IllegalArgumentException.class);
    // 끈 상태는 검사하지 않는다.
    new ClientLimitProperties(false, 0, 0, 0, 1, true, 2, 6, 20, 5, 5);
  }

  @Test
  void 필터는_요청을_처리하는_동안만_클라이언트를_스레드에_둔다() throws Exception {
    var limiter = limiter(new ClientLimitProperties(true, 1, 10, 10, 10, true, 2, 6, 20, 5, 5));
    var filter = filter(limiter);
    var request = request("/api/v1/characters/search", "203.0.113.9", null);
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    filter.doFilter(
        request,
        new MockHttpServletResponse(),
        (req, res) -> {
          limiter.chargeOfficial();
          calls.incrementAndGet();
          assertThatThrownBy(limiter::chargeOfficial).isInstanceOf(BusinessException.class);
        });
    assertThat(calls).hasValue(1);
    // 요청이 끝나면 지워져 같은 스레드의 백그라운드 호출에 매기지 않는다.
    limiter.chargeOfficial();
    limiter.chargeOfficial();
  }

  @Test
  void 제외는_루프백만이다() {
    assertThat(ClientLimitFilter.loopback("127.0.0.1")).isTrue();
    assertThat(ClientLimitFilter.loopback("127.0.0.53")).isTrue();
    assertThat(ClientLimitFilter.loopback("::1")).isTrue();
    // 사설망·링크 로컬·고유 로컬은 더는 제외하지 않는다.
    assertThat(ClientLimitFilter.loopback("10.1.2.3")).isFalse();
    assertThat(ClientLimitFilter.loopback("172.31.250.10")).isFalse();
    assertThat(ClientLimitFilter.loopback("192.168.0.1")).isFalse();
    assertThat(ClientLimitFilter.loopback("169.254.1.1")).isFalse();
    assertThat(ClientLimitFilter.loopback("fd00::1")).isFalse();
    assertThat(ClientLimitFilter.loopback("203.0.113.7")).isFalse();
    assertThat(ClientLimitFilter.loopback("not-an-ip")).isFalse();
    assertThat(ClientLimitFilter.loopback("")).isFalse();
    assertThat(ClientLimitFilter.loopback(null)).isFalse();
  }

  @Test
  void 신뢰_프록시를_거친_요청은_넘긴_주소가_사설이나_루프백이어도_센다() throws Exception {
    // GENERAL 1: 두 번째 요청은 429. 연결 상대는 프록시(사설), 원격 주소는 프록시가 넘긴 값.
    var limiter = limiter(new ClientLimitProperties(true, 1, 10, 1, 1, true, 2, 6, 20, 5, 5));
    var filter = filter(limiter);
    for (var forwarded : new String[] {"10.0.0.1", "127.0.0.1", "172.31.250.10"}) {
      assertThat(proxied(filter, "172.31.250.10", forwarded, true).getStatus())
          .as(forwarded)
          .isEqualTo(200);
      assertThat(proxied(filter, "172.31.250.10", forwarded, true).getStatus())
          .as(forwarded)
          .isEqualTo(429);
    }
    // 프록시가 주소 없이 보낸 요청(원격 주소 = 프록시)도 프록시 주소 하나로 센다 — 위 마지막 줄과 같은 칸이라 이미 막힘.
    assertThat(proxied(filter, "172.31.250.10", "172.31.250.10", false).getStatus()).isEqualTo(429);
    // 같은 호스트(연결 상대 루프백, 넘겨받은 주소 없음)만 세지 않는다.
    for (int i = 0; i < 3; i++)
      assertThat(proxied(filter, "127.0.0.1", "127.0.0.1", false).getStatus()).isEqualTo(200);
    // 루프백 프록시가 넘긴 주소는 센다(같은 호스트에서 X-Forwarded-For를 붙인 요청).
    assertThat(proxied(filter, "127.0.0.1", "203.0.113.50", true).getStatus()).isEqualTo(200);
    assertThat(proxied(filter, "127.0.0.1", "203.0.113.50", true).getStatus()).isEqualTo(429);
    // 같은 호스트라도 X-Forwarded-For가 붙어 있으면(값이 루프백이어도) 센다 — 위에서 127.0.0.1 칸을 이미 써서 바로 429(제외면 200).
    assertThat(proxied(filter, "127.0.0.1", "127.0.0.1", true).getStatus()).isEqualTo(429);
    // 헤더가 없으면 같은 칸이 차 있어도 제외라 200.
    assertThat(proxied(filter, "127.0.0.1", "127.0.0.1", false).getStatus()).isEqualTo(200);
    // 밸브가 없는 환경(서블릿 테스트)은 원격 주소를 연결 상대로 본다.
    assertThat(run(filter, "/api/v1/markets/tabs", "127.0.0.1", null).getStatus()).isEqualTo(200);
    assertThat(run(filter, "/api/v1/markets/tabs", "10.9.9.9", null).getStatus()).isEqualTo(200);
    assertThat(run(filter, "/api/v1/markets/tabs", "10.9.9.9", null).getStatus()).isEqualTo(429);
  }

  private static MockHttpServletResponse proxied(
      ClientLimitFilter filter, String peer, String resolved, boolean forwarded) throws Exception {
    var request = request("/api/v1/markets/tabs", resolved, null);
    request.setAttribute(PeerAddressValve.ATTRIBUTE, peer);
    request.setAttribute(PeerAddressValve.FORWARDED_ATTRIBUTE, forwarded);
    var response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    return response;
  }

  private ClientLimiter limiter(ClientLimitProperties properties) {
    return new ClientLimiter(properties, new ClientLimitStore.Memory(), clock, registry, "key");
  }

  /** 66.249.x만 진짜 크롤러(역방향 crawl-….googlebot.com, 정방향 같은 주소)로 보이는 가짜 이름 해석. 그 밖의 주소는 이름이 없다. */
  private ClientLimitFilter filter(ClientLimiter limiter) {
    var resolver =
        new CrawlerVerifier.Resolver() {
          @Override
          public String reverse(java.net.InetAddress address) {
            var text = address.getHostAddress();
            return text.startsWith("66.249.")
                ? "crawl-" + text.replace('.', '-') + ".googlebot.com"
                : null;
          }

          @Override
          public java.util.List<java.net.InetAddress> forward(String host) {
            var ip = host.substring("crawl-".length(), host.indexOf('.')).replace('-', '.');
            return java.util.List.of(java.net.InetAddress.ofLiteral(ip));
          }
        };
    var crawlers =
        new CrawlerVerifier(
            new CrawlerVerifyProperties(
                java.util.List.of("googlebot.com"),
                Duration.ofMillis(300),
                Duration.ofHours(24),
                Duration.ofHours(1),
                100,
                8),
            resolver,
            Runnable::run,
            clock,
            registry);
    return new ClientLimitFilter(limiter, crawlers);
  }

  private static MockHttpServletResponse run(
      ClientLimitFilter filter, String path, String address, String bot) throws Exception {
    var response = new MockHttpServletResponse();
    filter.doFilter(request(path, address, bot), response, new MockFilterChain());
    return response;
  }

  private static MockHttpServletRequest request(String path, String address, String bot) {
    var request = new MockHttpServletRequest("GET", path);
    request.setRemoteAddr(address);
    if (bot != null) request.addHeader(ClientLimitFilter.BOT_HEADER, bot);
    return request;
  }

  private static LostArkProperties properties() {
    return new LostArkProperties(
        URI.create("https://example.com"),
        "test",
        Duration.ofSeconds(3),
        Duration.ofSeconds(5),
        90,
        4,
        Duration.ofMinutes(5));
  }

  private static class MutableClock extends Clock {
    Instant now = Instant.parse("2026-10-04T00:00:20Z");

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }
}
