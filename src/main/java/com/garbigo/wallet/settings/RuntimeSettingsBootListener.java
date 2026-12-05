package com.garbigo.wallet.settings;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import org.bson.Document;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Reads the values administrators saved from the database and puts them first in the Environment, before any bean is
 * built. That is why a saved value reaches every @Value and every configuration class after a restart, not only the
 * ones that read it later. Register it in main: application.addListeners(new RuntimeSettingsBootListener()).
 *
 * It uses its own short lived connection and never fails the start: when the database cannot be reached the service
 * starts with the .env values and says so.
 */
public class RuntimeSettingsBootListener implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

    static final String SOURCE_NAME = "garbigoRuntimeSettings";
    static final String COLLECTION = "runtime_settings";

    @Override
    public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
        ConfigurableEnvironment environment = event.getEnvironment();
        if (environment.getPropertySources().contains(SOURCE_NAME)) {
            return;
        }
        Map<String, Object> loaded = new ConcurrentHashMap<>();
        try {
            String uri = environment.getProperty("spring.mongodb.uri");
            if (uri == null || uri.isBlank()) {
                uri = environment.getProperty("spring.data.mongodb.uri");
            }
            if (uri != null && !uri.isBlank()) {
                read(uri, environment, loaded);
            }
        } catch (RuntimeException e) {
            System.err.println("Saved settings could not be read at start up, the .env values are used: " + e.getClass().getSimpleName());
        }
        environment.getPropertySources().addFirst(new MapPropertySource(SOURCE_NAME, loaded));
        if (!loaded.isEmpty()) {
            System.out.println("Saved settings applied from the database: " + loaded.size());
        }
    }

    private static void read(String uri, ConfigurableEnvironment environment, Map<String, Object> into) {
        ConnectionString connection = new ConnectionString(uri);
        String database = connection.getDatabase();
        if (database == null || database.isBlank()) {
            database = environment.getProperty("spring.mongodb.database");
        }
        if (database == null || database.isBlank()) {
            database = environment.getProperty("spring.data.mongodb.database");
        }
        if (database == null || database.isBlank()) {
            return;
        }
        String secret = SettingsCrypto.secretFrom(environment);
        MongoClientSettings settings = MongoClientSettings.builder()
                .applyConnectionString(connection)
                .applyToClusterSettings(b -> b.serverSelectionTimeout(3, TimeUnit.SECONDS))
                .build();
        try (MongoClient client = MongoClients.create(settings)) {
            for (Document d : client.getDatabase(database).getCollection(COLLECTION).find()) {
                Object key = d.get("_id");
                Object value = d.get("value");
                if (key == null || value == null) {
                    continue;
                }
                String plain = SettingsCrypto.decrypt(value.toString(), secret);
                if (plain == null) {
                    System.err.println("A saved secret could not be decrypted and is ignored: " + key);
                    continue;
                }
                into.put(key.toString(), plain);
            }
        }
    }
}
