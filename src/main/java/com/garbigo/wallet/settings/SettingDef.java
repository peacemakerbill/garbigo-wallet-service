package com.garbigo.wallet.settings;

import java.util.List;

/**
 * One setting an administrator can see and change: what it is called, how it is edited, which .env variable it normally
 * comes from, and whether a change applies at once or after the service restarts.
 *
 * The key is the Spring property name, for example spring.mail.password, so a saved value replaces the one from .env
 * everywhere that property is read. A feature switch has a key that starts with feature. and is on unless it is set to
 * false. A SECRET (password, key, token) is stored encrypted and is never shown again. A locked setting is shown but
 * cannot be changed here, because the service needs it before the database can be reached or because every service has
 * to share the same value.
 */
public record SettingDef(String key, String label, String group, Kind kind, String description, String envName,
                         boolean restart, boolean locked, List<String> choices) {

    public enum Kind { TEXT, URL, NUMBER, SWITCH, CHOICE, SECRET }

    public SettingDef withRestart(boolean value) {
        return new SettingDef(key, label, group, kind, description, envName, value, locked, choices);
    }

    public SettingDef withLocked(boolean value) {
        return new SettingDef(key, label, group, kind, description, envName, restart, value, choices);
    }

    public SettingDef withDescription(String value) {
        return new SettingDef(key, label, group, kind, value, envName, restart, locked, choices);
    }

    public boolean isFeature() {
        return key.startsWith("feature.");
    }

    /** A feature switch. It applies at once: the request filter reads it on every request. */
    public static SettingDef feature(String key, String label, String description) {
        return new SettingDef(key, label, "Features", Kind.SWITCH, description, null, false, false, List.of());
    }
}
