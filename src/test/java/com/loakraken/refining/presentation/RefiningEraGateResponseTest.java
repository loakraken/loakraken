package com.loakraken.refining.presentation;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.loakraken.common.gamedata.GameEra;
import com.loakraken.common.infrastructure.GlobalExceptionHandler;
import com.loakraken.market.application.MaterialUnitPriceService;
import com.loakraken.market.application.RefiningMaterialPriceService;
import com.loakraken.refining.application.AdvancedPlanCache;
import com.loakraken.refining.application.RefiningPlanService;
import com.loakraken.refining.application.SpecialStoneValueService;
import com.loakraken.refining.domain.AdvancedRefineRules;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 2부 대비 재련 막기(PM 총괄 12-08, 계약 2026-12-08): 데이터 시기 2 이상이면 네 재련 작업이 422 GAME_UPDATE_UNSUPPORTED이고 숫자를
 * 내지 않는다. 본문 검사 400이 먼저이고, 422는 스위치·시세·풀이보다 먼저다(아무것도 읽지 않는다). 시기 1은 오늘과 같다.
 */
class RefiningEraGateResponseTest {
  private static final String MESSAGE = "게임 업데이트로 재련 규칙이 바뀌어 아직 계산하지 않아요.";
  private static final String PART =
      "{\"grade\":\"UPHWA\",\"equipmentType\":\"ARMOR\",\"fromStage\":18,\"toStage\":20}";

  private final RefiningPlanService service = mock(RefiningPlanService.class);
  private final RefiningMaterialPriceService materials = mock(RefiningMaterialPriceService.class);
  private final MaterialUnitPriceService unitPrices = mock(MaterialUnitPriceService.class);
  private final Environment environment = mock(Environment.class);
  private final AdvancedRefineRules advancedRules = mock(AdvancedRefineRules.class);
  private final AdvancedPlanCache advancedCache = mock(AdvancedPlanCache.class);
  private final SpecialStoneValueService specialStones = mock(SpecialStoneValueService.class);

  private MockMvc mvc(GameEra era) {
    var controller =
        new RefiningController(
            service,
            materials,
            unitPrices,
            environment,
            advancedRules,
            advancedCache,
            specialStones);
    if (era != null) controller.gameEra(era);
    return MockMvcBuilders.standaloneSetup(controller)
        .setControllerAdvice(new GlobalExceptionHandler())
        .build();
  }

  private static final String[][] VALID = {
    {"/api/v1/refining/plans", PART},
    {"/api/v1/refining/plans/total", "{\"parts\":[" + PART + "]}"},
    {
      "/api/v1/refining/advanced-plans",
      "{\"grade\":\"UPHWA\",\"equipmentType\":\"ARMOR\",\"fromStage\":0,\"toStage\":10}"
    },
    {
      "/api/v1/refining/special-stone-values",
      "{\"targets\":[{\"grade\":\"JEONYUL\",\"equipmentType\":\"WEAPON\",\"fromStage\":20}]}"
    },
  };

  private static final String[][] MALFORMED = {
    {
      "/api/v1/refining/plans",
      "{\"grade\":\"UPHWA\",\"equipmentType\":\"ARMOR\",\"fromStage\":18,\"toStage\":26}"
    },
    {"/api/v1/refining/plans/total", "{\"parts\":[]}"},
    {
      "/api/v1/refining/advanced-plans",
      "{\"grade\":\"UPHWA\",\"equipmentType\":\"ARMOR\",\"fromStage\":0,\"toStage\":41}"
    },
    {"/api/v1/refining/special-stone-values", "{\"targets\":[]}"},
  };

  @Test
  void 시기_2면_네_작업_모두_422_GAME_UPDATE_UNSUPPORTED이고_아무것도_읽지_않는다() throws Exception {
    var mvc = mvc(GameEra.of(2));
    for (var c : VALID)
      mvc.perform(post(c[0]).contentType(MediaType.APPLICATION_JSON).content(c[1]))
          .andExpect(status().is(422))
          .andExpect(jsonPath("$.code").value("GAME_UPDATE_UNSUPPORTED"))
          .andExpect(jsonPath("$.message").value(MESSAGE))
          .andExpect(jsonPath("$.data").doesNotExist());
    // 스위치(환경)·시세·풀이·캐시보다 먼저 막는다.
    verifyNoInteractions(
        service, materials, unitPrices, environment, advancedRules, advancedCache, specialStones);
  }

  @Test
  void 시기_2여도_본문_검사_400이_먼저다() throws Exception {
    var mvc = mvc(GameEra.of(2));
    for (var c : MALFORMED)
      mvc.perform(post(c[0]).contentType(MediaType.APPLICATION_JSON).content(c[1]))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
  }

  @Test
  void 시기_1이면_막지_않는다_스위치가_꺼진_작업은_오늘처럼_404와_400() throws Exception {
    when(environment.getProperty("refining.special-stone.enabled", Boolean.class, false))
        .thenReturn(false);
    when(environment.getProperty("refining.advanced.enabled", Boolean.class, false))
        .thenReturn(false);
    for (var era : new GameEra[] {null, GameEra.FIRST}) {
      var mvc = mvc(era);
      mvc.perform(post(VALID[3][0]).contentType(MediaType.APPLICATION_JSON).content(VALID[3][1]))
          .andExpect(status().isNotFound());
      mvc.perform(post(VALID[2][0]).contentType(MediaType.APPLICATION_JSON).content(VALID[2][1]))
          .andExpect(status().isBadRequest());
    }
  }
}
