package com.photographer.focusstack.camera.rawframes;

import com.photographer.focusstack.app.security.UserRepository;
import com.photographer.focusstack.camera.imports.OriginalImportService;
import com.photographer.focusstack.camera.recipes.CaptureRecipeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(OwnedRawFrameController.class)
class OwnedRawFrameControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean JobRawFrames frames;
    @MockitoBean OriginalImportService imports;
    @MockitoBean CaptureRecipeService recipes;
    @MockitoBean UserRepository users;

    @Test
    void deniesAnonymousRequestsBeforeOpeningAnOriginal() throws Exception {
        mvc.perform(get("/api/v1/imports/" + UUID.randomUUID() + "/raw-frames").header("Accept", "application/json"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/capture-recipes/runs/run/frames/frame/raw-frames").header("Accept", "application/json"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(frames, imports, recipes);
    }

    @Test
    void checksTheAuthenticatedOwnerBeforeAnyRawParsing() throws Exception {
        UUID id = UUID.randomUUID();
        when(imports.original("bob", id)).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));
        mvc.perform(get("/api/v1/imports/" + id + "/raw-frames").with(user("bob")))
                .andExpect(status().isNotFound());
        when(recipes.original("bob", "run", "frame")).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));
        mvc.perform(get("/api/v1/capture-recipes/runs/run/frames/frame/raw-frames/export")
                        .param("track", "2").param("first", "0").param("last", "0").param("format", "CRX").with(user("bob")))
                .andExpect(status().isNotFound());
        verifyNoInteractions(frames);
    }
}
