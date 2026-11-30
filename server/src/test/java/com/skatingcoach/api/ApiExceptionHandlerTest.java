package com.skatingcoach.api;

import com.skatingcoach.gateway.LanguageModelGateway;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ApiExceptionHandlerTest {
    @Test void unavailableEndpointReportsNotFoundToClients() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new HealthController(mock(LanguageModelGateway.class)))
                .setControllerAdvice(new ApiExceptionHandler())
                .build();
        mvc.perform(get("/api/v1/unavailable-feature"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
}
