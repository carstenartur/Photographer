package com.photographer.focusstack.camera.backend;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class CanonCcapiExposureClientTest {
    static final String BASE = "http://camera.example:8080";
    static final String EXPOSURE = "/ccapi/ver100/shooting/settings/exposure";
    static final String MODE = "/ccapi/ver100/shooting/settings/shootingmodedial";

    @Test
    void parsesAdvertisedFractionsAndSendsTheExactAdvertisedWireValue() {
        var rest = new RestTemplate();
        var server = MockRestServiceServer.bindTo(rest).build();
        server.expect(requestTo(BASE + MODE)).andRespond(withSuccess("{\"value\":\"av\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + EXPOSURE)).andRespond(withSuccess(
                "{\"value\":\"+0.0\",\"ability\":[\"-0_1/3\",\"+0.0\",\"+0_1/3\"]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + EXPOSURE)).andExpect(method(HttpMethod.PUT))
                .andExpect(content().json("{\"value\":\"-0_1/3\"}"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        client(rest, true).setExposureCompensation(-1.0 / 3);
        server.verify();
    }

    @Test
    void rejectsManualModeBeforeSettingOrReleasingShutter() {
        var rest = new RestTemplate();
        var server = MockRestServiceServer.bindTo(rest).build();
        server.expect(requestTo(BASE + MODE)).andRespond(withSuccess("{\"value\":\"m\"}", MediaType.APPLICATION_JSON));
        assertThrows(UnsupportedOperationException.class, () -> client(rest, true).getExposureCompensation());
        server.verify();
    }

    @Test
    void refusesAReadOnlyOrMethodlessEndpointWithoutContactingIt() {
        var rest = new RestTemplate();
        var server = MockRestServiceServer.bindTo(rest).build();
        assertThrows(UnsupportedOperationException.class, () -> client(rest, false).getExposureCompensation());
        server.verify();
    }

    @Test
    void doesNotRoundUnsupportedOffsetsToAChoice() {
        var rest = new RestTemplate();
        var server = MockRestServiceServer.bindTo(rest).build();
        server.expect(requestTo(BASE + MODE)).andRespond(withSuccess("{\"value\":\"p\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + EXPOSURE)).andRespond(withSuccess(
                "{\"value\":\"+0.0\",\"ability\":[\"+0.0\",\"+0_1/3\"]}", MediaType.APPLICATION_JSON));
        assertThrows(IllegalArgumentException.class, () -> client(rest, true).setExposureCompensation(0.5));
        server.verify();
    }

    @Test
    void acceptsHalfAndThirdStopsButRejectsNonFiniteAndMalformedValues() {
        assertEquals(-2.0 / 3, CanonCcapiExposureClient.parseEv("-0_2/3"), 0.000001);
        assertEquals(1.5, CanonCcapiExposureClient.parseEv("+1_1/2"));
        assertEquals(-2.0, CanonCcapiExposureClient.parseEv("-2.0"));
        for (String invalid : List.of("NaN", "Infinity", "1/0", "-0_4/3", "1;remote", "100000")) {
            assertThrows(IllegalArgumentException.class, () -> CanonCcapiExposureClient.parseEv(invalid));
        }
    }

    private CanonCcapiExposureClient client(RestTemplate rest, boolean writable) {
        return new CanonCcapiExposureClient("profile", rest, () -> CcapiEndpointCatalogTest.catalog(BASE,
                Map.of("ver100", List.of(Map.of("path", EXPOSURE, "get", true, "put", writable),
                        Map.of("path", MODE, "get", true)))));
    }
}
