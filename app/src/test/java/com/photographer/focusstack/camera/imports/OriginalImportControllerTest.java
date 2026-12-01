package com.photographer.focusstack.camera.imports;

import com.photographer.focusstack.app.security.UserRepository;
import com.photographer.focusstack.camera.service.RawImagePreviewService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.HttpHeaders;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(OriginalImportController.class)
class OriginalImportControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean OriginalImportService imports;
    @MockitoBean RawImagePreviewService previews;
    @MockitoBean UserRepository users;
    @TempDir Path temp;

    @Test void browsingRequiresAuthenticationBeforeDeviceAccess() throws Exception {
        mvc.perform(get("/api/v1/cameras/p/originals").header("Accept", "application/json"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(imports);
    }

    @Test @WithMockUser(username = "local")
    void crossSiteCancellationIsRejectedBeforeLookingUpJob() throws Exception {
        mvc.perform(post("/api/v1/imports/" + UUID.randomUUID() + "/cancel")
                        .with(csrf()).header("Sec-Fetch-Site", "cross-site"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(imports);
    }

    @Test @WithMockUser(username = "local")
    void oversizedEmbeddedPreviewReturnsUnavailableAndOriginalRemainsByteExact() throws Exception {
        var data = new java.io.ByteArrayOutputStream();
        try (var box = new java.io.DataOutputStream(data)) {
            box.writeInt(16); box.writeBytes("ftypcrx "); box.writeInt(0);
            box.writeInt(8); box.writeBytes("moov");
            box.writeInt(8); box.writeBytes("mdat");
            box.writeInt(60); box.writeBytes("uuid");
            box.write(java.util.HexFormat.of().parseHex("eaf42b5e1c984b88b9fbb7dc406e4d16"));
            box.writeLong(0); // Canon UUID prefix before PRVW
            box.writeInt(28); box.writeBytes("PRVW");
            box.write(new byte[12]); box.writeInt(32 * 1024 * 1024 + 1);
            box.writeInt(0xffd8ffd9); // Tiny payload with an over-budget declared size.
        }
        byte[] raw = data.toByteArray();
        UUID id = UUID.randomUUID();
        Path file = Files.write(temp.resolve("oversize-preview"), raw);
        when(imports.original("local", id)).thenReturn(file);
        when(imports.status("local", id)).thenReturn(new OriginalImportService.Status(id, "c", "one.CR3",
                "VERIFIED", raw.length, (long)raw.length, "hash", false, "DISABLED", null, 1, 0));
        when(previews.extractFilePreview(file, "one.CR3"))
                .thenAnswer(call -> new RawImagePreviewService().extractFilePreview(file, "one.CR3"));
        mvc.perform(get("/api/v1/imports/" + id + "/preview")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/imports/" + id + "/original")).andExpect(status().isOk()).andExpect(content().bytes(raw));
    }

    @Test @WithMockUser(username = "local")
    void streamsUnmodifiedOriginalAndKeepsUnavailablePreviewSeparate() throws Exception {
        UUID id = UUID.randomUUID();
        byte[] raw = {0, 1, 2, 3};
        Path file = Files.write(temp.resolve("object"), raw);
        when(imports.original("local", id)).thenReturn(file);
        when(imports.status("local", id)).thenReturn(new OriginalImportService.Status(id, "c", "one.CR3",
                "VERIFIED", 4, 4L, "hash", false, "FAILED", null, 1, 0));
        mvc.perform(get("/api/v1/imports/" + id + "/original")).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_LENGTH, "4"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, org.hamcrest.Matchers.startsWith("attachment")))
                .andExpect(content().bytes(raw));
        mvc.perform(get("/api/v1/imports/" + id + "/preview")).andExpect(status().isNotFound());
    }
}
