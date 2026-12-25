package com.bdp.server;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("h2")
class DisabledAuthenticationIntegrationTest {
    @Test
    void browserGetsDevelopmentIdentityButWorkloadsStillRequireBearer(@Autowired MockMvc mvc) throws Exception {
        mvc.perform(get("/api/v1/auth/me")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(0))
                .andExpect(jsonPath("$.data.username").value("dev-admin"))
                .andExpect(jsonPath("$.data.displayName").value("Dev Admin"))
                .andExpect(jsonPath("$.data.role").value("ADMIN"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.authEnabled").value(false));
        mvc.perform(get("/api/v1/internal/flink/attempts/1/bootstrap-spec"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ATTEMPT_TOKEN_UNAUTHORIZED"));
    }
}
