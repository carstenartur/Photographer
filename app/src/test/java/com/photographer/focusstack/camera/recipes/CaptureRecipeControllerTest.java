package com.photographer.focusstack.camera.recipes;

import com.photographer.focusstack.app.security.UserRepository;
import com.photographer.focusstack.camera.service.DirectCameraControlExecutor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CaptureRecipeController.class)
class CaptureRecipeControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean CaptureRecipeService service;
    @MockitoBean DirectCameraControlExecutor cameras;
    @MockitoBean UserRepository users;

    @Test
    void anonymousCannotListHistoryOrReleaseTheShutter() throws Exception {
        mvc.perform(get("/api/v1/capture-recipes/runs").header("Accept", "application/json"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/capture-recipes/other/runs").with(csrf()).header("Accept", "application/json")
                        .contentType("application/json").content("{\"cameraId\":\"cam\"}"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(service, cameras);
    }

    @Test
    void passesAuthenticatedOwnerAndPreservesNotFoundBoundary() throws Exception {
        when(service.get("alice", "private-run")).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));
        mvc.perform(get("/api/v1/capture-recipes/runs/private-run").with(user("alice")))
                .andExpect(status().isNotFound());
        verify(service).get("alice", "private-run");
    }
}
