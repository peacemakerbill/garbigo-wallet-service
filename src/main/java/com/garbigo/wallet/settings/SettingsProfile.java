package com.garbigo.wallet.settings;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * What is particular to this service: its name, the settings that only change after a restart because a bean builds
 * something from them once, and its feature switches. The restart list is worked out from the source: a value read in a
 * configuration class, in a constructor or in a start-up method belongs there.
 */
@Component
public class SettingsProfile {

    public String id() {
        return "wallet";
    }

    public String name() {
        return "Wallet service";
    }

    /** Settings read once at start-up. */
    public Set<String> restartKeys() {
        return Set.of("auth.service.token-cache-seconds", "cors.allowed-origin-patterns", "frontend.url", "jwt.secret");
    }

    /** Settings shown but not changeable here. */
    public Set<String> lockedKeys() {
        return Set.of();
    }

    /** Feature switches. */
    public List<SettingDef> extras() {
        return List.of(SettingDef.feature("feature.wallet-deposits", "Deposits", "People can add money to their wallet."),
                SettingDef.feature("feature.wallet-transfers", "Transfers", "People can send money to other wallets."),
                SettingDef.feature("feature.wallet-payouts", "Withdrawals", "People can withdraw money from their wallet."));
    }

    /** The requests each feature switch stops. */
    public List<SettingsCatalog.FeatureRoute> routes() {
        return List.of(new SettingsCatalog.FeatureRoute("POST", "/wallet/deposit", "feature.wallet-deposits", "Deposits are switched off for now. Please try again later."),
                new SettingsCatalog.FeatureRoute("POST", "=/wallet/transfer", "feature.wallet-transfers", "Transfers are switched off for now. Please try again later."),
                new SettingsCatalog.FeatureRoute("POST", "/disbursements", "feature.wallet-payouts", "Withdrawals are switched off for now. Please try again later."));
    }
}
