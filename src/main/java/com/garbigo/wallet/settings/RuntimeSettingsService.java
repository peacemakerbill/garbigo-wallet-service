package com.garbigo.wallet.settings;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.AutowiredAnnotationBeanPostProcessor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.stereotype.Service;
import org.springframework.util.ClassUtils;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Settings an administrator can change from the app. The value in the database wins, and Reset goes back to .env.
 *
 * Saved values sit first in the Environment, so every property read sees them. After each change the configuration
 * classes bound with @ConfigurationProperties are bound again, every @Value field is injected again and every
 * {@link SettingsChangeListener} rebuilds what it made from the old values, so most settings apply at once. Only what a
 * bean built from a value when the service started needs a restart, and the setting says so. Feature switches are read
 * on every request, so they apply at once.
 *
 * Passwords, keys and tokens are encrypted before they are saved and are never sent back to the app.
 */
@Service
public class RuntimeSettingsService {

    private static final Logger log = LoggerFactory.getLogger(RuntimeSettingsService.class);

    private final RuntimeSettingRepository repository;
    private final SettingsCatalog catalog;
    private final SettingsProfile profile;
    private final ConfigurableEnvironment environment;
    private final ApplicationEventPublisher publisher;
    private final ApplicationContext context;

    /** The values first in the Environment. Shared with the boot listener, which filled it before the context started. */
    private final Map<String, Object> live;
    private final Map<String, RuntimeSetting> saved = new ConcurrentHashMap<>();
    private final Set<String> pendingRestart = ConcurrentHashMap.newKeySet();
    private volatile Instant startedAt = Instant.now();

    public RuntimeSettingsService(RuntimeSettingRepository repository, SettingsCatalog catalog, SettingsProfile profile,
                                  ConfigurableEnvironment environment, ApplicationEventPublisher publisher,
                                  ApplicationContext context) {
        this.repository = repository;
        this.catalog = catalog;
        this.profile = profile;
        this.environment = environment;
        this.publisher = publisher;
        this.context = context;
        PropertySource<?> existing = environment.getPropertySources().get(RuntimeSettingsBootListener.SOURCE_NAME);
        if (existing instanceof MapPropertySource shared) {
            // The boot listener built it as a MapPropertySource, so its map is already typed.
            this.live = shared.getSource();
        } else {
            this.live = new ConcurrentHashMap<>();
            environment.getPropertySources().addFirst(new MapPropertySource(RuntimeSettingsBootListener.SOURCE_NAME, live));
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void onReady() {
        startedAt = Instant.now();
        String secret = SettingsCrypto.secretFrom(environment);
        try {
            for (RuntimeSetting s : repository.findAll()) {
                if (catalog.find(s.getKey()).isEmpty()) {
                    continue;
                }
                String plain = SettingsCrypto.decrypt(s.getValue(), secret);
                if (plain == null) {
                    log.warn("The saved secret {} cannot be decrypted with the current key, so the .env value is used.", s.getKey());
                    continue;
                }
                saved.put(s.getKey(), s);
                live.putIfAbsent(s.getKey(), plain);
            }
        } catch (RuntimeException e) {
            log.warn("Saved settings could not be listed: {}", e.getClass().getSimpleName());
        }
    }

    // ------------------------------------------------------------------------------------------------- reading

    /** True unless the feature is switched off, so a feature nobody touched is on. */
    public boolean enabled(String feature) {
        String v = environment.getProperty(feature);
        if (v == null || v.isBlank()) {
            return true;
        }
        String t = v.trim().toLowerCase(Locale.ROOT);
        return !(t.equals("false") || t.equals("off") || t.equals("no") || t.equals("0"));
    }

    /** The value now in force: the saved one, otherwise .env, otherwise null. */
    public String get(String key) {
        return environment.getProperty(key);
    }

    /** The value .env gives, ignoring anything saved. */
    private String envValue(String key) {
        MutablePropertySources without = new MutablePropertySources();
        for (PropertySource<?> ps : environment.getPropertySources()) {
            if (!RuntimeSettingsBootListener.SOURCE_NAME.equals(ps.getName())) {
                without.addLast(ps);
            }
        }
        try {
            return new PropertySourcesPropertyResolver(without).getProperty(key);
        } catch (RuntimeException e) {
            return null;
        }
    }

    public List<Map<String, Object>> view() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (SettingDef d : catalog.all()) {
            out.add(describe(d));
        }
        return out;
    }

    public Map<String, Object> viewOne(String key) {
        return describe(find(key));
    }

    private Map<String, Object> describe(SettingDef d) {
        RuntimeSetting s = saved.get(d.key());
        String env = envValue(d.key());
        boolean secret = d.kind() == SettingDef.Kind.SECRET;
        String effective = s != null ? live.get(d.key()) == null ? null : String.valueOf(live.get(d.key())) : env;
        if (d.isFeature() && (effective == null || effective.isBlank())) {
            effective = "true";
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", d.key());
        m.put("label", d.label());
        m.put("group", d.group());
        m.put("kind", d.kind().name().toLowerCase(Locale.ROOT));
        m.put("description", d.description());
        m.put("envName", d.envName());
        m.put("restart", d.restart());
        m.put("locked", d.locked());
        m.put("secret", secret);
        m.put("choices", d.choices());
        m.put("source", s != null ? "DATABASE" : "ENV");
        m.put("overridden", s != null);
        if (secret) {
            // A secret is never sent back, only whether one is in force.
            m.put("value", null);
            m.put("envValue", null);
            m.put("isSet", effective != null && !effective.isBlank());
            m.put("envSet", env != null && !env.isBlank());
        } else {
            m.put("value", effective);
            m.put("envValue", d.isFeature() && (env == null || env.isBlank()) ? "true" : env);
            m.put("isSet", effective != null && !effective.isBlank());
            m.put("envSet", env != null && !env.isBlank());
        }
        m.put("pendingRestart", pendingRestart.contains(d.key()));
        m.put("updatedBy", s == null ? null : s.getUpdatedBy());
        m.put("updatedAt", s == null || s.getUpdatedAt() == null ? null : s.getUpdatedAt().toString());
        return m;
    }

    public Map<String, Object> info() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", profile.id());
        m.put("service", environment.getProperty("spring.application.name", profile.name()));
        m.put("name", profile.name());
        m.put("startedAt", startedAt.toString());
        m.put("uptimeSeconds", Duration.between(startedAt, Instant.now()).toSeconds());
        m.put("javaVersion", System.getProperty("java.version"));
        m.put("profiles", List.of(environment.getActiveProfiles()));
        m.put("savedCount", saved.size());
        m.put("pendingRestart", new ArrayList<>(pendingRestart));
        m.put("settingsCount", catalog.all().size());
        m.put("encryptionReady", SettingsCrypto.secretFrom(environment) != null);
        return m;
    }

    // ------------------------------------------------------------------------------------------------- changing

    public Map<String, Object> update(String key, String raw, String by) {
        SettingDef d = find(key);
        refuseIfLocked(d);
        String value = validate(d, raw);
        String stored = value;
        if (d.kind() == SettingDef.Kind.SECRET) {
            stored = SettingsCrypto.encrypt(value, SettingsCrypto.secretFrom(environment));
        }
        RuntimeSetting s = new RuntimeSetting();
        s.setKey(key);
        s.setValue(stored);
        s.setUpdatedBy(by);
        s.setUpdatedAt(Instant.now());
        repository.save(s);
        saved.put(key, s);
        live.put(key, value);
        afterChange(d);
        log.info("Setting {} was changed by {}", key, by);
        return describe(d);
    }

    public Map<String, Object> reset(String key, String by) {
        SettingDef d = find(key);
        refuseIfLocked(d);
        repository.deleteById(key);
        saved.remove(key);
        live.remove(key);
        afterChange(d);
        log.info("Setting {} was reset to .env by {}", key, by);
        return describe(d);
    }

    private SettingDef find(String key) {
        return catalog.find(key).orElseThrow(() -> new IllegalArgumentException("There is no setting called " + key + "."));
    }

    private static void refuseIfLocked(SettingDef d) {
        if (d.locked()) {
            throw new IllegalArgumentException(d.label() + " is set in the .env file only. The service needs it before it can reach "
                    + "the database, or every service has to share the same value, so change it there and restart.");
        }
    }

    private void afterChange(SettingDef d) {
        if (d.restart()) {
            pendingRestart.add(d.key());
        }
        announce(Set.of(d.key()));
        reinjectValues();
        notifyListeners(Set.of(d.key()));
    }

    private void notifyListeners(Set<String> keys) {
        for (SettingsChangeListener listener : context.getBeansOfType(SettingsChangeListener.class).values()) {
            try {
                listener.onSettingsChanged(keys);
            } catch (RuntimeException e) {
                log.warn("{} could not apply the change: {}", listener.getClass().getSimpleName(), e.toString());
            }
        }
    }

    /**
     * Hands the value now in force to every bean of this service again, for its @Value fields and setters, so a changed
     * address, sender or limit applies at once without a restart. What a bean built from a value when it started (a client
     * or a filter) or took through its constructor keeps the old value until the service restarts, and the catalog marks
     * those settings as needing a restart.
     */
    private void reinjectValues() {
        try {
            ConfigurableListableBeanFactory factory = ((ConfigurableApplicationContext) context).getBeanFactory();
            AutowiredAnnotationBeanPostProcessor injector = factory.getBean(AutowiredAnnotationBeanPostProcessor.class);
            String base = getClass().getPackageName().replaceAll("\\.settings$", "");
            for (String name : factory.getBeanDefinitionNames()) {
                Object bean = factory.containsSingleton(name) ? factory.getSingleton(name) : null;
                if (bean == null) {
                    continue;
                }
                Object target = AopUtils.isAopProxy(bean) ? AopProxyUtils.getSingletonTarget(bean) : bean;
                if (target == null) {
                    continue;
                }
                Class<?> type = ClassUtils.getUserClass(target);
                if (type.getName().startsWith(base) && hasValueMembers(type)) {
                    injector.processInjection(target);
                }
            }
        } catch (RuntimeException e) {
            log.warn("The saved values were not handed to the running beans: {}", e.getClass().getSimpleName());
        }
    }

    private static boolean hasValueMembers(Class<?> type) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                if (f.isAnnotationPresent(Value.class)) {
                    return true;
                }
            }
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.isAnnotationPresent(Value.class)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Binds every @ConfigurationProperties bean of this service again, when Spring Cloud is not there to do it. */
    private void rebindProperties() {
        try {
            ConfigurableListableBeanFactory factory = ((ConfigurableApplicationContext) context).getBeanFactory();
            String base = getClass().getPackageName().replaceAll("\\.settings$", "");
            for (String name : factory.getBeanNamesForAnnotation(ConfigurationProperties.class)) {
                Object bean = factory.containsSingleton(name) ? factory.getSingleton(name) : null;
                if (bean != null && ClassUtils.getUserClass(bean).getName().startsWith(base)) {
                    factory.initializeBean(bean, name);
                }
            }
        } catch (RuntimeException e) {
            log.warn("The configuration classes were not bound again: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Tells Spring Cloud which properties changed so every @ConfigurationProperties bean binds again. Spring Cloud is
     * optional: without it the configuration classes are bound again here.
     */
    private void announce(Set<String> keys) {
        try {
            Class<?> type = Class.forName("org.springframework.cloud.context.environment.EnvironmentChangeEvent");
            Object event = type.getConstructor(ApplicationContext.class, Set.class).newInstance(context, keys);
            publisher.publishEvent(event);
        } catch (ClassNotFoundException e) {
            rebindProperties();
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.warn("The configuration was not rebound after a change: {}", e.getClass().getSimpleName());
        }
    }

    private static String validate(SettingDef d, String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) {
            throw new IllegalArgumentException("Enter a value, or use Reset to go back to the .env value.");
        }
        if (v.length() > 4000) {
            throw new IllegalArgumentException("That value is too long.");
        }
        switch (d.kind()) {
            case SWITCH -> {
                String t = v.toLowerCase(Locale.ROOT);
                if (!t.equals("true") && !t.equals("false")) {
                    throw new IllegalArgumentException("Choose on or off.");
                }
                return t;
            }
            case NUMBER -> {
                try {
                    new BigDecimal(v);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Enter a number.");
                }
                return v;
            }
            case URL -> {
                try {
                    URI uri = new URI(v);
                    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
                    boolean ok = scheme.equals("http") || scheme.equals("https") || scheme.equals("ws") || scheme.equals("wss");
                    if (!ok || uri.getHost() == null && uri.getAuthority() == null) {
                        throw new IllegalArgumentException("Enter a full address that starts with https:// or http://.");
                    }
                } catch (java.net.URISyntaxException e) {
                    throw new IllegalArgumentException("That is not a valid address.");
                }
                return v;
            }
            case CHOICE -> {
                for (String c : d.choices()) {
                    if (c.equalsIgnoreCase(v)) {
                        return c;
                    }
                }
                throw new IllegalArgumentException("Choose one of: " + String.join(", ", d.choices()) + ".");
            }
            default -> {
                // TEXT and SECRET are kept exactly as typed, apart from the spaces around them.
                return raw == null ? v : (d.kind() == SettingDef.Kind.SECRET ? stripEnds(raw) : v);
            }
        }
    }

    /** A secret keeps its inside spaces (a Google app password is written in groups of four) but not a stray new line. */
    private static String stripEnds(String raw) {
        return raw.replace("\r", "").replace("\n", "").trim();
    }
}
