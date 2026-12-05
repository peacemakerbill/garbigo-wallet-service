package com.garbigo.wallet.settings;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * A value an administrator saved. It overrides the value from .env until it is reset. The document id is the setting key.
 * A secret is stored as enc:v1:... and is decrypted only inside the running service.
 */
@Document(collection = "runtime_settings")
public class RuntimeSetting {

    @Id
    private String key;
    private String value;
    private String updatedBy;
    private Instant updatedAt;

    public String getKey() { return key; }
    public void setKey(String key) { this.key = key; }
    public String getValue() { return value; }
    public void setValue(String value) { this.value = value; }
    public String getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
