package com.photographer.focusstack.camera.rawframes;

import com.photographer.focusstack.app.security.SecurityConfig;
import com.photographer.focusstack.app.security.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(JobRawFrameController.class)
@Import(SecurityConfig.class)
class JobRawFrameControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean UserRepository users;
    @MockitoBean JobRawFrames frames;
    static final String PATH = "/jobs/job/frames/foreign/raw-frames";
    @Test void bothApiPrefixesRequireAuthentication() throws Exception {
        for (var prefix : new String[]{"/api","/api/v1"}) {
            mvc.perform(get(prefix + PATH).accept("application/json")).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(frames);
    }

    @Test @WithMockUser void preservesSanitizedMembershipError() throws Exception {
        when(frames.describe("job","foreign")).thenThrow(new JobRawFrames.Problem(HttpStatus.NOT_FOUND, "Job frame was not found"));
        mvc.perform(get("/api/v1" + PATH)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Job frame was not found"));
    }
}
