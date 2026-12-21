package com.photographer.focusstack.camera.backend;

import com.photographer.focusstack.common.camera.ExposureCompensationProvider;
import com.photographer.focusstack.common.camera.ExposureCompensationState;
import com.photographer.focusstack.camera.exception.CameraOperationException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

final class CanonCcapiExposureClient implements ExposureCompensationProvider {
    private static final String EXPOSURE = "/shooting/settings/exposure";
    private static final Pattern EV = Pattern.compile("([+-]?)(\\d{1,2})(?:\\.(\\d{1,3})|_(\\d)/(\\d))?");
    private final String profileId;
    private final RestTemplate rest;
    private final Supplier<CcapiEndpointCatalog> catalog;
    private final ObjectMapper json = new ObjectMapper();

    CanonCcapiExposureClient(String profileId, RestTemplate rest, Supplier<CcapiEndpointCatalog> catalog) {
        this.profileId = profileId;
        this.rest = rest;
        this.catalog = catalog;
    }

    public ExposureCompensationState getExposureCompensation() {
        var snapshot = read();
        return new ExposureCompensationState(snapshot.current(), snapshot.values().keySet().stream().toList());
    }

    public void setExposureCompensation(double ev) {
        var snapshot = read();
        String wireValue = snapshot.values().entrySet().stream()
                .filter(entry -> ExposureCompensationState.matches(entry.getKey(), ev))
                .map(Map.Entry::getValue).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Requested EV is not supported by the camera"));
        request(snapshot.url(), HttpMethod.PUT, Map.of("value", wireValue));
    }

    private String settingUrl(String name) {
        var methods = name.equals("tv") ? Set.of(HttpMethod.GET, HttpMethod.PUT) : Set.of(HttpMethod.GET);
        return catalog.get().findOperation("/shooting/settings/" + name, methods, false)
                .orElseThrow(() -> new IllegalArgumentException("Missing CCAPI setting " + name)).url();
    }

    CalibrationExposure.Settings calibrationSettings() {
        var mode = catalog.get().findOperation("/shooting/settings/shootingmodedial", Set.of(HttpMethod.GET), false)
                .map(CcapiEndpointCatalog.Endpoint::url).orElseGet(() -> settingUrl("shootingmode"));
        if (!"m".equalsIgnoreCase(request(mode, HttpMethod.GET, null).path("value").asText())) {
            throw new IllegalArgumentException("Set the camera to M before calibration");
        }
        var tv = request(settingUrl("tv"), HttpMethod.GET, null);
        var choices = new java.util.HashSet<String>();
        if (tv.path("ability").isArray()) {
            tv.path("ability").forEach(v -> { if (v.isTextual()) choices.add(v.asText()); });
        }
        return CalibrationExposure.Settings.parse(tv.path("value").asText(),
                request(settingUrl("iso"), HttpMethod.GET, null).path("value").asText(),
                request(settingUrl("av"), HttpMethod.GET, null).path("value").asText(), choices);
    }

    private java.util.Optional<String> writable(String path, HttpMethod method) {
        return catalog.get().findOperation("/shooting/" + path, Set.of(HttpMethod.GET, method), false)
                .map(CcapiEndpointCatalog.Endpoint::url);
    }

    Map<Double,String> apertureChoices() {
        var url = writable("settings/av", HttpMethod.PUT);
        Map<Double,String> values = new LinkedHashMap<>();
        if (url.isPresent()) {
            var list = request(url.get(), HttpMethod.GET, null).path("ability");
            if (list.isArray()) for (var item : list) {
                String label = item.asText();
                if (label.matches("f/?[0-9]{1,2}([.][0-9]+)?")) {
                    values.put(Double.parseDouble(label.replaceFirst("^f/?","")), label);
                }
            }
        }
        return values;
    }

    void aperture(double value) {
        var wire = apertureChoices().get(value);
        if (wire == null) throw new IllegalArgumentException("Aperture unavailable at this zoom position");
        request(writable("settings/av", HttpMethod.PUT).orElseThrow(), HttpMethod.PUT, Map.of("value",wire));
    }

    CalibrationExposure.Zoom zoom() {
        var url = writable("control/zoom", HttpMethod.POST);
        if (url.isEmpty()) return null;
        var state = request(url.get(), HttpMethod.GET, null);
        var range = state.path("ability");
        var zoom = new CalibrationExposure.Zoom(state.path("value").asInt(-1), range.path("min").asInt(-1),
                range.path("max").asInt(-1), range.path("step").asInt(0));
        if (zoom.min() < 0 || !zoom.supports(zoom.value())) throw rejected();
        return zoom;
    }

    void zoom(int position) {
        var state = zoom();
        if (state == null || !state.supports(position)) throw new IllegalArgumentException("Invalid zoom position");
        request(writable("control/zoom", HttpMethod.POST).orElseThrow(), HttpMethod.POST, Map.of("value",position));
    }

    CalibrationExposure.Exposure currentExposure() {
        String iso = request(settingUrl("iso"), HttpMethod.GET, null).path("value").asText();
        String av = request(settingUrl("av"), HttpMethod.GET, null).path("value").asText();
        var lens = zoom();
        return new CalibrationExposure.Exposure(Integer.parseInt(iso), Double.parseDouble(av.replaceFirst("^f/?", "")),
                lens == null ? null : lens.value());
    }

    private String writableIso() {
        return catalog.get().findOperation("/shooting/settings/iso", Set.of(HttpMethod.GET, HttpMethod.PUT), false)
                .orElseThrow(() -> new IllegalArgumentException("ISO control unavailable")).url();
    }

    Set<Integer> isoChoices() {
        var choices = new java.util.TreeSet<Integer>();
        var ability = request(writableIso(), HttpMethod.GET, null).path("ability");
        if (ability.isArray()) {
            for (var item : ability) {
                if (item.isTextual() && item.asText().matches("[1-9][0-9]{0,5}")) choices.add(item.asInt());
            }
        }
        return choices;
    }

    void calibrationIso(int iso) {
        request(writableIso(), HttpMethod.PUT, Map.of("value", Integer.toString(iso)));
    }

    void calibrationShutter(String value) {
        request(settingUrl("tv"), HttpMethod.PUT, Map.of("value", value));
    }

    private Snapshot read() {
        var endpoints = catalog.get();
        var exposure = endpoints.findOperation(EXPOSURE, Set.of(HttpMethod.GET, HttpMethod.PUT), false)
                .orElseThrow(() -> new UnsupportedOperationException("Writable exposure compensation is unavailable"));
        var mode = endpoints.findOperation("/shooting/settings/shootingmodedial", Set.of(HttpMethod.GET), false)
                .or(() -> endpoints.findOperation("/shooting/settings/shootingmode", Set.of(HttpMethod.GET), false))
                .orElseThrow(() -> new UnsupportedOperationException("The exposure mode cannot be verified"));
        String modeValue = request(mode.url(), HttpMethod.GET, null).path("value").asText("").toLowerCase(Locale.ROOT);
        if (!Set.of("p", "av", "tv").contains(modeValue)) {
            throw new UnsupportedOperationException("Exposure recipes require P, Av or Tv mode");
        }
        JsonNode response = request(exposure.url(), HttpMethod.GET, null);
        JsonNode ability = response.path("ability");
        if (!ability.isArray() || ability.isEmpty() || ability.size() > 256 || !response.path("value").isTextual()) {
            throw rejected();
        }
        try {
            Map<Double, String> values = new LinkedHashMap<>();
            for (JsonNode entry : ability) {
                if (!entry.isTextual()) throw rejected();
                values.putIfAbsent(parseEv(entry.asText()), entry.asText());
            }
            double current = parseEv(response.path("value").asText());
            return new Snapshot(exposure.url(), current, values);
        } catch (IllegalArgumentException malformed) {
            throw rejected();
        }
    }

    private JsonNode request(String url, HttpMethod method, Map<String, ?> body) {
        try {
            JsonNode response = rest.execute(url, method, request -> {
                request.getHeaders().setAccept(java.util.List.of(MediaType.APPLICATION_JSON));
                if (body != null) {
                    request.getHeaders().setContentType(MediaType.APPLICATION_JSON);
                    request.getBody().write(json.writeValueAsBytes(body));
                }
            }, result -> {
                byte[] data = result.getBody().readNBytes(16_385);
                if (data.length > 16_384) throw rejected();
                return data.length == 0 ? json.createObjectNode() : json.readTree(data);
            });
            if (response == null || !response.isObject()) throw rejected();
            return response;
        } catch (CameraOperationException typed) {
            throw typed;
        } catch (RestClientException failure) {
            throw rejected();
        }
    }

    static double parseEv(String value) {
        var match = EV.matcher(value == null ? "" : value);
        if (!match.matches()) throw new IllegalArgumentException("Invalid EV value");
        double magnitude = Integer.parseInt(match.group(2));
        if (match.group(3) != null) magnitude += Double.parseDouble("0." + match.group(3));
        if (match.group(4) != null) {
            int numerator = Integer.parseInt(match.group(4));
            int denominator = Integer.parseInt(match.group(5));
            if ((denominator != 2 && denominator != 3) || numerator == 0 || numerator >= denominator) {
                throw new IllegalArgumentException("Invalid EV fraction");
            }
            magnitude += (double) numerator / denominator;
        }
        if (magnitude > 20) throw new IllegalArgumentException("Invalid EV range");
        return "-".equals(match.group(1)) ? -magnitude : magnitude;
    }

    private CameraOperationException rejected() {
        return new CameraOperationException(profileId, CameraOperationException.Reason.CAMERA_REJECTED, null);
    }

    private record Snapshot(String url, double current, Map<Double, String> values) { }
}
