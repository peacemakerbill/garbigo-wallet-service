package com.garbigo.wallet.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Serves the built-in Garbigo console (static/console/index.html) at
 * /console and /console/. The page is plain HTML and JavaScript with no
 * secrets in it; every call it makes goes through this service's normal
 * security, so signing in is still required for anything private.
 */
@Configuration
public class ConsoleConfig implements WebMvcConfigurer {

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/console").setViewName("forward:/console/index.html");
        registry.addViewController("/console/").setViewName("forward:/console/index.html");
    }
}
