package com.skatingcoach.api;

import com.skatingcoach.gateway.LanguageModelGateway;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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

    @RestController
    static class SampleController {
        @GetMapping("/test/limit") int limit(@RequestParam("n") int n) { return n; }
        @PostMapping("/test/file") void upload(@RequestParam("file") MultipartFile file) {}
        @PostMapping("/test/large") void tooLarge() { throw new MaxUploadSizeExceededException(10); }
    }

    @Test void commonClientErrorsHaveActionableStatusAndCode() throws Exception {
        var mvc = MockMvcBuilders.standaloneSetup(new SampleController())
                .setControllerAdvice(new ApiExceptionHandler()).build();
        mvc.perform(get("/test/limit"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/test/limit").param("n", "invalid"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(multipart("/test/file"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(post("/test/limit"))
                .andExpect(status().isMethodNotAllowed()).andExpect(header().string("Allow", org.hamcrest.Matchers.containsString("GET")))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
        mvc.perform(post("/test/large"))
                .andExpect(status().is(413)).andExpect(jsonPath("$.code").value("UPLOAD_TOO_LARGE"));
    }
}
