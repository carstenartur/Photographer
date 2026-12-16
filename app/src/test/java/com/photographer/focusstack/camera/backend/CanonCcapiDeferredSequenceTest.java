package com.photographer.focusstack.camera.backend;

import com.photographer.focusstack.camera.exception.CameraException;
import com.photographer.focusstack.common.camera.CaptureResult;
import com.photographer.focusstack.common.camera.FocusCommand;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@SuppressWarnings("removal") // Matches the existing production RestTemplate transport.
class CanonCcapiDeferredSequenceTest {
    private static final String BASE = "http://camera.example:8080";
    private static final String API = BASE + "/ccapi/ver140";
    private static final String DIRECTORY = "/ccapi/ver140/contents/sd/100CANON";
    private static final String SHUTTER = API + "/shooting/control/shutterbutton";
    private final RestTemplate template = new RestTemplate();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(template).build();

    @Test
    void delaysAllOriginalsUntilAfterBothNoAfTriggersAndUsesEventOrder() {
        catalog(true);
        poll("STALE.JPG");
        snapshot("OLD.JPG");
        shutter();
        poll("OLD.JPG");
        poll("Z.JPG");
        server.expect(requestTo(API + "/shooting/control/drivefocus")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"value\":\"far1\"}"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        shutter();
        poll("Z.CR3", "A.CR3", "A.JPG");
        snapshot("A.JPG", "A.CR3", "OLD.JPG", "Z.CR3", "Z.JPG");
        download("Z.CR3", 7);
        download("A.CR3", 8);

        var backend = new CanonCcapiProductionBackend("camera", BASE, template);
        var frames = new ArrayList<CaptureResult>();
        try (var series = backend.prepareDeferredCapture(2, true)) {
            series.trigger();
            backend.setFocus(new FocusCommand(FocusCommand.Direction.FAR, 1));
            series.trigger();
            assertThrows(IllegalStateException.class, series::trigger);
            series.transfer(frames::add);
            assertThrows(IllegalStateException.class, () -> series.transfer(frames::add));
            assertThrows(IllegalStateException.class, series::trigger);
        }
        assertEquals(List.of("Z.CR3", "A.CR3"), frames.stream().map(CaptureResult::fileName).toList());
        assertEquals(List.of(0, 1), frames.stream().map(CaptureResult::focusPosition).toList());
        assertArrayEquals(new byte[]{7}, frames.getFirst().imageData());
        assertArrayEquals(new byte[]{8}, frames.getLast().imageData());
        server.verify();
    }

    @Test
    void allowsSingleCalibrationShotAndJpegOnlyCard() {
        catalog(true);
        poll();
        snapshot();
        shutter();
        poll("ONE.JPG");
        snapshot("ONE.JPG");
        download("ONE.JPG", 9);
        var backend = new CanonCcapiProductionBackend("camera", BASE, template);
        var frames = new ArrayList<CaptureResult>();
        try (var series = backend.prepareDeferredCapture(1, true)) {
            series.trigger();
            series.transfer(frames::add);
        }
        assertEquals("ONE.JPG", frames.getFirst().fileName());
        server.verify();
    }

    @Test
    void rejectsUncertainOrderingBeforeAnyDownload() {
        catalog(true);
        poll();
        snapshot();
        shutter();
        poll("FIRST.CR3");
        snapshot("FIRST.CR3", "UNEXPECTED.CR3");
        var backend = new CanonCcapiProductionBackend("camera", BASE, template);
        try (var series = backend.prepareDeferredCapture(1, true)) {
            series.trigger();
            assertThrows(CameraException.class, () -> series.transfer(ignored -> fail("Ambiguous frame")));
        }
        server.verify();
    }

    @Test
    void severalNewShutterEventsInvalidateTheSequence() {
        catalog(true);
        poll();
        snapshot();
        shutter();
        poll("FIRST.JPG", "SECOND.JPG");
        var backend = new CanonCcapiProductionBackend("camera", BASE, template);
        try (var series = backend.prepareDeferredCapture(2, true)) {
            assertThrows(CameraException.class, series::trigger);
            assertThrows(IllegalStateException.class, series::trigger);
            assertThrows(IllegalStateException.class, () -> series.transfer(ignored -> fail()));
        }
        server.verify();
    }

    @Test
    void uncertainShutterResponseMustNeverBeRetried() {
        catalog(true);
        poll();
        snapshot();
        server.expect(requestTo(SHUTTER)).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("Device busy"));
        var backend = new CanonCcapiProductionBackend("camera", BASE, template);
        try (var series = backend.prepareDeferredCapture(2, true)) {
            assertThrows(HttpServerErrorException.class, series::trigger);
            assertThrows(IllegalStateException.class, series::trigger);
        }
        server.verify();
    }

    @Test
    void refusesToReleaseWithOnCameraFocusBracketingEnabled() {
        json(BASE + "/ccapi", """
                {"ver140":[
                    {"path":"/ccapi/ver140/shooting/control/shutterbutton","post":true},
                    {"path":"/ccapi/ver140/shooting/settings/focusbracketing","get":true},
                    {"path":"/ccapi/ver140/contents","get":true},
                    {"path":"/ccapi/ver140/event/polling","get":true}]}
                """);
        json(API + "/shooting/settings/focusbracketing", "{\"value\":\"enable\"}");
        var backend = new CanonCcapiProductionBackend("camera", BASE, template);
        assertThrows(CameraException.class, () -> backend.prepareDeferredCapture(2, true));
        server.verify();
    }

    @Test
    void requiresACardBeforeAnyShutterCommand() {
        catalog(true);
        poll();
        json(API + "/contents", "{\"path\":[]}");
        var backend = new CanonCcapiProductionBackend("camera", BASE, template);
        assertThrows(CameraException.class, () -> backend.prepareDeferredCapture(1, true));
        server.verify();
    }

    @Test
    void requiresAnAdvertisedNoAfShutterBeforeStarting() {
        catalog(false);
        var backend = new CanonCcapiProductionBackend("camera", BASE, template);
        assertThrows(UnsupportedOperationException.class, () -> backend.prepareDeferredCapture(1, true));
        server.verify();
    }

    private void catalog(boolean post) {
        json(BASE + "/ccapi", """
                {"ver140":[
                    {"path":"/ccapi/ver140/shooting/control/shutterbutton","post":%s},
                    {"path":"/ccapi/ver140/shooting/control/drivefocus","post":true},
                    {"path":"/ccapi/ver140/contents","get":true},
                    {"path":"/ccapi/ver140/event/polling","get":true}]}
                """.formatted(post));
    }

    private void poll(String... names) {
        json(API + "/event/polling", "{\"addedcontents\":[" + paths(names).replace("ver140", "ver100") + "]}");
    }

    private static String paths(String... names) {
        return Arrays.stream(names).map(name -> "\"" + DIRECTORY + "/" + name + "\"").collect(Collectors.joining(","));
    }

    private void snapshot(String... names) {
        json(API + "/contents", "{\"path\":[\"/ccapi/ver140/contents/sd\"]}");
        json(API + "/contents/sd", "{\"path\":[\"" + DIRECTORY + "\"]}");
        json(BASE + DIRECTORY + "?type=all&kind=number",
                "{\"contentsnumber\":" + names.length + ",\"pagenumber\":" + (names.length == 0 ? 0 : 1) + "}");
        if (names.length > 0) {
            json(BASE + DIRECTORY + "?type=all&kind=list&page=1", "{\"path\":[" + paths(names) + "]}");
        }
    }

    private void json(String url, String json) {
        server.expect(requestTo(url)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
    }

    private void shutter() {
        server.expect(requestTo(SHUTTER)).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"af\":false}"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
    }

    private void download(String file, int value) {
        server.expect(requestTo(BASE + DIRECTORY + "/" + file)).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(new byte[]{(byte) value}, MediaType.APPLICATION_OCTET_STREAM));
    }
}
