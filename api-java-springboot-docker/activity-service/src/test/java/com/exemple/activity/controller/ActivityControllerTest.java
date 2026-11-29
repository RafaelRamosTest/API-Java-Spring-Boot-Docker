package com.exemple.activity.controller;

import com.exemple.activity.dto.ActivityResponseInternal;
import com.exemple.activity.service.ActivityService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ActivityControllerTest {

    private final ActivityService service = mock(ActivityService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new ActivityController(service))
            .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
            .build();

    @BeforeEach
    void authenticate() {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject("user-1").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void allActivitiesIncludesCountAndResults() throws Exception {
        when(service.listAllActivitiesInternal("user-1", "GET /activities/all"))
                .thenReturn(List.of(
                        ActivityResponseInternal.builder().id("1").title("First").build(),
                        ActivityResponseInternal.builder().id("2").title("Second").build()));

        mvc.perform(get("/activities/all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalActivities").value(2))
                .andExpect(jsonPath("$.activities.length()").value(2))
                .andExpect(jsonPath("$.activities[0].id").value("1"))
                .andExpect(jsonPath("$.activities[1].id").value("2"));

        verify(service).listAllActivitiesInternal("user-1", "GET /activities/all");
    }

    @Test
    void allActivitiesReturnsZeroAndEmptyList() throws Exception {
        when(service.listAllActivitiesInternal("user-1", "GET /activities/all")).thenReturn(List.of());

        mvc.perform(get("/activities/all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalActivities").value(0))
                .andExpect(jsonPath("$.activities").isArray())
                .andExpect(jsonPath("$.activities.length()").value(0));
    }
}
