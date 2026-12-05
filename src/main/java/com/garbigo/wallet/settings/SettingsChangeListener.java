package com.garbigo.wallet.settings;

import java.util.Set;

/**
 * A bean that built something from settings when the service started (a mail sender, a client) implements this to rebuild
 * it when an administrator saves or resets a setting, so the change applies at once instead of after a restart.
 */
public interface SettingsChangeListener {

    /** [keys] are the property names that changed. The Environment already holds the new values. */
    void onSettingsChanged(Set<String> keys);
}
