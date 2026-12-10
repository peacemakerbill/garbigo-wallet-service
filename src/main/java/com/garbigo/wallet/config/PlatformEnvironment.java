package com.garbigo.wallet.config;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;

/**
 * Which deployment this is: development, sandbox, staging or production. It is read from platform.environment (the
 * APP_ENV variable) and read again on every call, so a change applies at once.
 *
 * Tools that only make sense for testing, such as saving a Stripe test card in one tap, are allowed in every environment
 * except production. When APP_ENV is not set, the M-Pesa environment decides: a sandbox Daraja means a test deployment,
 * and anything else is treated as production, so the safe answer is the default.
 */
@Component
public class PlatformEnvironment {

    private static final Set<String> TEST_ENVIRONMENTS =
            Set.of("development", "dev", "local", "test", "sandbox", "staging", "stage", "uat");

    private final Environment environment;
    private final MpesaConfig mpesa;

    public PlatformEnvironment(Environment environment, MpesaConfig mpesa) {
        this.environment = environment;
        this.mpesa = mpesa;
    }

    /** The lower case name of this deployment. */
    public String name() {
        String configured = environment.getProperty("platform.environment");
        if (configured != null && !configured.isBlank()) {
            return configured.trim().toLowerCase(Locale.ROOT);
        }
        return "sandbox".equalsIgnoreCase(mpesa.getEnvironment()) ? "sandbox" : "production";
    }

    public boolean isProduction() {
        return !TEST_ENVIRONMENTS.contains(name());
    }
}
