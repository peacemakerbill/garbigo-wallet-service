package com.garbigo.wallet.settings;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The settings of this service for the auth service's admin gateway. The app never calls this: the auth service checks
 * that the person is an administrator, then calls here with the key every service shares (X-Internal-Api-Key). Answers
 * with { success, message, data }.
 */
@RestController
@RequestMapping("/internal/settings")
public class InternalSettingsController {

    private final RuntimeSettingsService settings;

    @Value("${internal.api-key:${auth.service.api-key:}}")
    private String serviceKey;

    public InternalSettingsController(RuntimeSettingsService settings) {
        this.settings = settings;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> list(
            @RequestHeader(value = "X-Internal-Api-Key", required = false) String key,
            @RequestHeader(value = "X-API-Key", required = false) String legacyKey) {
        ResponseEntity<Map<String, Object>> refused = check(key != null ? key : legacyKey);
        if (refused != null) {
            return refused;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("service", settings.info());
        data.put("settings", settings.view());
        return reply(HttpStatus.OK, true, "Settings retrieved", data);
    }

    @PutMapping("/{settingKey:.+}")
    public ResponseEntity<Map<String, Object>> update(
            @PathVariable String settingKey,
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "X-Internal-Api-Key", required = false) String key,
            @RequestHeader(value = "X-API-Key", required = false) String legacyKey,
            @RequestHeader(value = "X-Actor", required = false) String actor) {
        ResponseEntity<Map<String, Object>> refused = check(key != null ? key : legacyKey);
        if (refused != null) {
            return refused;
        }
        try {
            Object value = body == null ? null : body.get("value");
            return reply(HttpStatus.OK, true, "Setting saved",
                    settings.update(settingKey, value == null ? null : String.valueOf(value), who(actor)));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return reply(HttpStatus.BAD_REQUEST, false, e.getMessage(), null);
        }
    }

    @DeleteMapping("/{settingKey:.+}")
    public ResponseEntity<Map<String, Object>> reset(
            @PathVariable String settingKey,
            @RequestHeader(value = "X-Internal-Api-Key", required = false) String key,
            @RequestHeader(value = "X-API-Key", required = false) String legacyKey,
            @RequestHeader(value = "X-Actor", required = false) String actor) {
        ResponseEntity<Map<String, Object>> refused = check(key != null ? key : legacyKey);
        if (refused != null) {
            return refused;
        }
        try {
            return reply(HttpStatus.OK, true, "Setting reset to the .env value", settings.reset(settingKey, who(actor)));
        } catch (IllegalArgumentException e) {
            return reply(HttpStatus.BAD_REQUEST, false, e.getMessage(), null);
        }
    }

    private static String who(String actor) {
        return actor == null || actor.isBlank() ? "an administrator" : actor;
    }

    private ResponseEntity<Map<String, Object>> check(String provided) {
        if (serviceKey == null || serviceKey.isBlank()) {
            return reply(HttpStatus.SERVICE_UNAVAILABLE, false, "INTERNAL_API_KEY is not set in this service's .env.", null);
        }
        if (provided == null || !MessageDigest.isEqual(provided.getBytes(StandardCharsets.UTF_8), serviceKey.getBytes(StandardCharsets.UTF_8))) {
            return reply(HttpStatus.FORBIDDEN, false, "The service key is wrong or missing.", null);
        }
        return null;
    }

    private static ResponseEntity<Map<String, Object>> reply(HttpStatus status, boolean success, String message, Object data) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", success);
        body.put("message", message);
        body.put("data", data);
        return ResponseEntity.status(status).body(body);
    }
}
