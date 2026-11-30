package com.loakraken.specup.presentation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.loakraken.common.api.BusinessException;
import com.loakraken.common.infrastructure.GlobalExceptionHandler;
import com.loakraken.specup.application.GemRankingService;
import com.loakraken.specup.application.SpecUpErrorCode;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 젬 순위 계산 자리 거절의 응답 모양: 429 GEM_RANKING_BUSY와 Retry-After 헤더(초)(코드 리뷰 #1195 선택 시험). */
class GemRankingBusyResponseTest {
  @Test
  void 자리_거절은_429_GEM_RANKING_BUSY와_Retry_After_헤더다() throws Exception {
    var service = mock(GemRankingService.class);
    when(service.rank(any()))
        .thenThrow(new BusinessException(SpecUpErrorCode.GEM_RANKING_BUSY, Duration.ofSeconds(2)));
    var mvc =
        MockMvcBuilders.standaloneSetup(new GemRankingController(service))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();
    mvc.perform(
            post("/api/v1/characters/combat-power/gem-ranking")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"characterName\":\"자리시험\",\"grade\":\"HERO\",\"limit\":10}"))
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("GEM_RANKING_BUSY"))
        .andExpect(header().string("Retry-After", "2"));
  }
}
