package com.garbigo.wallet.settings;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Stops the requests of a feature an administrator switched off. The answer is 503 with a message the app can show.
 * Only the routes in the settings profile are ever stopped, so the admin screens stay open.
 */
@Component
public class FeatureSwitchFilter extends OncePerRequestFilter {

    private final SettingsCatalog catalog;
    private final RuntimeSettingsService settings;

    public FeatureSwitchFilter(SettingsCatalog catalog, RuntimeSettingsService settings) {
        this.catalog = catalog;
        this.settings = settings;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String method = request.getMethod();
        String path = request.getRequestURI();
        for (SettingsCatalog.FeatureRoute route : catalog.routes()) {
            if (route.matches(method, path) && !settings.enabled(route.feature())) {
                response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                response.setContentType("application/json");
                response.setCharacterEncoding("UTF-8");
                String message = route.message().replace("\\", "\\\\").replace("\"", "\\\"");
                response.getWriter().write("{\"success\":false,\"code\":\"FEATURE_DISABLED\",\"feature\":\""
                        + route.feature() + "\",\"message\":\"" + message + "\"}");
                return;
            }
        }
        chain.doFilter(request, response);
    }
}
