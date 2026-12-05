package com.garbigo.wallet.settings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;

/**
 * Everything this service lets an administrator change. It is built from application.yml when the service starts: every
 * property that takes its value from an environment variable, such as ${MAIL_PASSWORD:}, becomes a setting, so a variable
 * added to application.yml later shows up here without any other change. The service's own extras (feature switches and
 * the routes they stop) come from {@link SettingsProfile}.
 */
@Component
public class SettingsCatalog {

    private static final Logger log = LoggerFactory.getLogger(SettingsCatalog.class);

    /** A request the feature switch stops while it is off. [method] is * for any method. A path that starts with = must match exactly. */
    public record FeatureRoute(String method, String pathPrefix, String feature, String message) {
        boolean matches(String requestMethod, String path) {
            if (!"*".equals(method) && !method.equalsIgnoreCase(requestMethod)) {
                return false;
            }
            if (pathPrefix.startsWith("=")) {
                return path.equals(pathPrefix.substring(1));
            }
            return path.equals(pathPrefix) || path.startsWith(pathPrefix + "/");
        }
    }

    /** Settings that must come from .env: the service needs them before the database can be reached, or every service shares them. */
    private static final List<String> LOCKED_PREFIXES = List.of(
            "internal.api-key", "auth.service.api-key", "spring.mongodb.", "spring.data.mongodb.", "jwt.", "server.port",
            "management.server.port", "settings.");

    /** Beans that are built once when the service starts, so a new value reaches them after a restart. */
    private static final List<String> RESTART_PREFIXES = List.of(
            "server.", "management.", "logging.", "spring.mongodb", "spring.data.", "spring.servlet.", "spring.task.",
            "spring.cache.", "spring.security.", "spring.rabbitmq", "spring.cloud.", "spring.jackson.", "feign.", "jwt.");

    private final List<SettingDef> settings;
    private final List<FeatureRoute> routes;

    public SettingsCatalog(SettingsProfile profile) {
        Map<String, SettingDef> byKey = new LinkedHashMap<>();
        Properties descriptions = descriptions();
        for (SettingDef found : scan()) {
            String key = found.key();
            boolean locked = LOCKED_PREFIXES.stream().anyMatch(p -> key.equals(p) || key.startsWith(p)) || profile.lockedKeys().contains(key);
            boolean restart = locked || RESTART_PREFIXES.stream().anyMatch(key::startsWith) || profile.restartKeys().contains(key);
            String text = descriptions.getProperty(key);
            byKey.put(key, found.withLocked(locked).withRestart(restart).withDescription(text == null ? found.description() : text));
        }
        for (SettingDef extra : profile.extras()) {
            byKey.put(extra.key(), extra);
        }
        this.settings = List.copyOf(byKey.values());
        this.routes = List.copyOf(profile.routes());
        log.info("Settings: {} can be changed from the dashboard", settings.size());
    }

    public List<SettingDef> all() {
        return settings;
    }

    public Optional<SettingDef> find(String key) {
        return settings.stream().filter(d -> d.key().equals(key)).findFirst();
    }

    public List<FeatureRoute> routes() {
        return routes;
    }

    // ------------------------------------------------------------------------------------------------ scanning

    private static Properties descriptions() {
        Properties p = new Properties();
        try (InputStream in = SettingsCatalog.class.getResourceAsStream("/settings-descriptions.properties")) {
            if (in != null) {
                p.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            log.debug("No setting descriptions: {}", e.getClass().getSimpleName());
        }
        return p;
    }

    private static List<SettingDef> scan() {
        List<SettingDef> out = new ArrayList<>();
        try {
            Resource yml = new ClassPathResource("application.yml");
            if (!yml.exists()) {
                return out;
            }
            for (PropertySource<?> ps : new YamlPropertySourceLoader().load("application", yml)) {
                if (!(ps instanceof EnumerablePropertySource<?> eps)) {
                    continue;
                }
                boolean profileDocument = false;
                for (String name : eps.getPropertyNames()) {
                    if (name.startsWith("spring.config.activate.")) {
                        profileDocument = true;
                        break;
                    }
                }
                if (profileDocument) {
                    continue;
                }
                for (String name : eps.getPropertyNames()) {
                    Object raw = eps.getProperty(name);
                    if (raw == null) {
                        continue;
                    }
                    Placeholder p = Placeholder.parse(String.valueOf(raw));
                    if (p != null) {
                        out.add(define(name, p));
                    }
                }
            }
        } catch (Exception | LinkageError e) {
            log.warn("The settings list could not be read from application.yml: {}", e.toString());
        }
        return out;
    }

    /** A value that is one ${NAME:default} and nothing else. [fallbackName] is the second variable of ${A:${B:}}. */
    record Placeholder(String name, String defaultValue, String fallbackName) {

        static Placeholder parse(String s) {
            String v = s.trim();
            if (v.length() < 4 || !v.startsWith("${") || !v.endsWith("}")) {
                return null;
            }
            int depth = 0;
            for (int i = 0; i < v.length(); i++) {
                if (v.startsWith("${", i)) {
                    depth++;
                    i++;
                } else if (v.charAt(i) == '}') {
                    depth--;
                    if (depth == 0 && i != v.length() - 1) {
                        return null;
                    }
                }
            }
            if (depth != 0) {
                return null;
            }
            String inner = v.substring(2, v.length() - 1);
            int colon = -1;
            int d = 0;
            for (int i = 0; i < inner.length(); i++) {
                if (inner.startsWith("${", i)) {
                    d++;
                    i++;
                } else if (inner.charAt(i) == '}') {
                    d--;
                } else if (inner.charAt(i) == ':' && d == 0) {
                    colon = i;
                    break;
                }
            }
            String name = colon < 0 ? inner : inner.substring(0, colon);
            String def = colon < 0 ? null : inner.substring(colon + 1);
            String fallback = null;
            if (def != null && def.startsWith("${")) {
                int end = def.indexOf(':');
                int close = def.indexOf('}');
                int stop = end > 0 && end < close ? end : close;
                fallback = stop > 2 ? def.substring(2, stop) : null;
                def = "";
            }
            return name.isBlank() ? null : new Placeholder(name.trim(), def, fallback);
        }
    }

    private static SettingDef define(String key, Placeholder p) {
        String lower = key.toLowerCase(Locale.ROOT);
        String def = p.defaultValue() == null ? "" : p.defaultValue().trim();
        SettingDef.Kind kind;
        if (isSecret(lower)) {
            kind = SettingDef.Kind.SECRET;
        } else if (def.equalsIgnoreCase("true") || def.equalsIgnoreCase("false") || lower.endsWith(".enabled")) {
            kind = SettingDef.Kind.SWITCH;
        } else if (def.matches("-?\\d+(\\.\\d+)?")) {
            kind = SettingDef.Kind.NUMBER;
        } else if (def.startsWith("http://") || def.startsWith("https://") || def.startsWith("ws://") || def.startsWith("wss://")
                || lower.endsWith("-url") || lower.endsWith(".url") || lower.endsWith("-uri") || lower.endsWith(".uri")) {
            kind = def.isEmpty() || def.startsWith("http") || def.startsWith("ws") ? SettingDef.Kind.URL : SettingDef.Kind.TEXT;
        } else {
            kind = SettingDef.Kind.TEXT;
        }
        String env = p.fallbackName() == null ? p.name() : p.name() + " (or " + p.fallbackName() + ")";
        return new SettingDef(key, label(key), group(key), kind, "", env, false, false, List.of());
    }

    static boolean isSecret(String lowerKey) {
        for (String word : new String[]{"password", "secret", "token", "api-key", "apikey", "private", "credential", "signing", "passphrase", "access-key"}) {
            if (lowerKey.contains(word)) {
                return true;
            }
        }
        return lowerKey.endsWith("-key") || lowerKey.endsWith(".key") || lowerKey.endsWith("-pin");
    }

    private static String[] segments(String key) {
        String k = key.startsWith("spring.") ? key.substring("spring.".length()) : key;
        return k.replaceAll("\\[(\\d+)]", ".$1").split("\\.");
    }

    private static String label(String key) {
        String[] s = segments(key);
        StringBuilder sb = new StringBuilder();
        for (String part : s) {
            if (part.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(part.replace('-', ' ').replace('_', ' '));
        }
        String text = sb.toString().trim();
        return text.isEmpty() ? key : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    private static String group(String key) {
        String[] s = segments(key);
        String g = s[0];
        if (g.equals("app") && s.length > 2) {
            g = s[1];
        } else if (g.equals("data") && s.length > 1) {
            g = s[1];
        }
        switch (g) {
            case "mail": return "Email";
            case "mongodb": case "mongo": return "Database";
            case "servlet": return "Uploads";
            case "jwt": return "Sign in tokens";
            case "internal": return "Service keys";
            case "rate": case "rate-limit": return "Rate limits";
            default:
                String text = g.replace('-', ' ').replace('_', ' ');
                return text.isEmpty() ? "General" : Character.toUpperCase(text.charAt(0)) + text.substring(1);
        }
    }

    /** Test hook for the profile: every key the catalog knows. */
    Set<String> keys() {
        Set<String> k = new java.util.LinkedHashSet<>();
        for (SettingDef d : settings) {
            k.add(d.key());
        }
        return k;
    }
}
