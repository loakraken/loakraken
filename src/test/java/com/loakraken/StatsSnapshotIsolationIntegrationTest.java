package com.loakraken;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.loakraken.stats.application.StatsSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.annotation.Transactional;

/**
 * 실시간 통계 스냅숏(운영 빈, 코드 리뷰 #1199 P2): 스냅숏 안에서 실패해도 괜찮은 선택 읽기가 바깥 트랜잭션에 참여해 실패하면 잡아도 바깥이
 * rollback-only라 커밋에서 UnexpectedRollbackException(→ 503)이다. isolated로 따로 읽으면 바깥은 그대로 끝난다.
 */
@Import({TestcontainersConfiguration.class, StatsSnapshotIsolationIntegrationTest.Config.class})
@SpringBootTest
class StatsSnapshotIsolationIntegrationTest {
  @Autowired StatsSnapshot snapshot;
  @Autowired Failing failing;

  /** 통계 질의처럼 readOnly 트랜잭션에 참여하다 실패하는 읽기. */
  static class Failing {
    @Transactional(readOnly = true)
    public String read() {
      throw new QueryTimeoutException("시험 시간 초과");
    }
  }

  @TestConfiguration
  static class Config {
    @Bean
    Failing failing() {
      return new Failing();
    }
  }

  @Test
  void 스냅숏_안에서_참여한_읽기가_실패하면_잡아도_바깥_커밋이_실패한다() {
    assertThatThrownBy(
            () ->
                snapshot.read(
                    () -> {
                      try {
                        failing.read();
                      } catch (QueryTimeoutException ignored) {
                        // 선택 읽기 실패를 잡아도
                      }
                      return "랭킹";
                    }))
        .isInstanceOf(UnexpectedRollbackException.class);
  }

  @Test
  void isolated로_따로_읽으면_실패해도_바깥_스냅숏은_끝난다() {
    var result =
        snapshot.read(
            () -> {
              try {
                snapshot.isolated(failing::read);
              } catch (QueryTimeoutException ignored) {
                // 선택 읽기는 null로
              }
              return "랭킹";
            });
    assertThat(result).isEqualTo("랭킹");
  }
}
