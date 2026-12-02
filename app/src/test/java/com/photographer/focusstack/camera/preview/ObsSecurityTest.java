package com.photographer.focusstack.camera.preview;

import com.photographer.focusstack.app.security.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest({ObsPage.class, PreviewFrames.class})
@Import({SecurityConfig.class, ObsSecurity.class})
class ObsSecurityTest {
    @Autowired MockMvc mvc;
    @Autowired PasswordEncoder encoder;
    @MockitoBean UserRepository users;
    @MockitoBean CameraPreviewService previews;
    final String viewer = UUID.randomUUID().toString();

    @BeforeEach void user() {
        when(users.findByUsername("viewer")).thenReturn(Optional.of(
                new UserEntity("viewer", encoder.encode("local-test-password"), UserRole.USER)));
    }

    @Test void normalFrameDemandRequiresAuthAndCannotBeStartedByHtmlForms() throws Exception {
        String path = "/api/v1/cameras/left/preview";
        var login = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                .httpBasic("viewer","local-test-password");
        mvc.perform(post(path).param("viewer",viewer).with(login)).andExpect(status().isForbidden());
        mvc.perform(post(path).param("viewer",viewer).header("X-Requested-With","XMLHttpRequest"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(previews);
        when(previews.poll(anyString(),anyString(),anyString())).thenReturn(CameraPreviewService.Result.state("waiting"));
        mvc.perform(post(path).param("viewer",viewer).with(login).header("X-Requested-With","XMLHttpRequest"))
                .andExpect(status().isAccepted());
    }

    @Test void formSessionIsScopedAndCsrfProtected() throws Exception {
        var entry = mvc.perform(get("/obs").queryParam("camera","left"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/obs/login")).andReturn();
        var session = (MockHttpSession) entry.getRequest().getSession();
        var form = mvc.perform(get("/obs/login").session(session)).andExpect(status().isOk()).andReturn();
        var token = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"").matcher(form.getResponse().getContentAsString());
        assertThat(token.find()).isTrue();
        mvc.perform(post("/obs/login").session(session).param("_csrf",token.group(1))
                .param("username","viewer").param("password","local-test-password"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("http://localhost/obs?camera=left"));
        mvc.perform(get("/obs").session(session)).andExpect(forwardedUrl("/index.html"));
        var bootstrap = mvc.perform(get("/obs/session").session(session)).andExpect(status().isOk()).andReturn();
        var csrf = new tools.jackson.databind.ObjectMapper().readTree(bootstrap.getResponse().getContentAsString());
        mvc.perform(post("/obs/frames/left").session(session).param("viewer",viewer)).andExpect(status().isForbidden());
        mvc.perform(post("/obs/frames/left").session(session).param("viewer",viewer)
                .header("Origin","https://elsewhere.invalid").header(csrf.get("header").asText(),csrf.get("token").asText()))
                .andExpect(status().isForbidden());
        verifyNoInteractions(previews);
        when(previews.poll(anyString(),anyString(),anyString())).thenReturn(CameraPreviewService.Result.state("waiting"));
        mvc.perform(post("/obs/frames/left").session(session).param("viewer",viewer)
                .header(csrf.get("header").asText(),csrf.get("token").asText()))
                .andExpect(status().isAccepted()).andExpect(header().string("Cache-Control","private, no-store"));
        mvc.perform(get("/api/v1/cameras").accept("application/json").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(get("/ws/plain").accept("application/json").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(get("/obs/session")).andExpect(status().isUnauthorized());
        mvc.perform(post("/obs/logout").session(session).header(csrf.get("header").asText(),csrf.get("token").asText()))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get("/obs/session").session(session)).andExpect(status().isUnauthorized());
    }
}
