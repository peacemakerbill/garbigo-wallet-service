package com.garbigo.wallet.settings;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Keeps secrets saved from the dashboard unreadable in the database. AES-256-GCM, with a key made from
 * SETTINGS_ENCRYPTION_KEY, or from INTERNAL_API_KEY (which every service already shares) when that is not set. Losing the
 * key means the saved secrets cannot be read and the .env values are used again.
 */
final class SettingsCrypto {

    static final String PREFIX = "enc:v1:";
    private static final SecureRandom RANDOM = new SecureRandom();

    private SettingsCrypto() {
    }

    private static SecretKeySpec key(String secret) throws GeneralSecurityException {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(("garbigo-settings|" + secret).getBytes(StandardCharsets.UTF_8));
        return new SecretKeySpec(hash, "AES");
    }

    static String encrypt(String plain, String secret) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("Saving a secret needs INTERNAL_API_KEY (or SETTINGS_ENCRYPTION_KEY) in .env.");
        }
        try {
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(secret), new GCMParameterSpec(128, iv));
            byte[] body = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            ByteBuffer out = ByteBuffer.allocate(iv.length + body.length);
            out.put(iv).put(body);
            return PREFIX + Base64.getEncoder().encodeToString(out.array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("The secret could not be encrypted.", e);
        }
    }

    /** The plain text, or null when the value cannot be read (wrong key or damaged). A value without the prefix is plain. */
    static String decrypt(String stored, String secret) {
        if (stored == null) {
            return null;
        }
        if (!stored.startsWith(PREFIX)) {
            return stored;
        }
        if (secret == null || secret.isBlank()) {
            return null;
        }
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if (all.length < 13) {
                return null;
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(secret), new GCMParameterSpec(128, all, 0, 12));
            return new String(cipher.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return null;
        }
    }

    static String secretFrom(org.springframework.core.env.PropertyResolver env) {
        for (String name : new String[]{"settings.encryption-key", "SETTINGS_ENCRYPTION_KEY", "internal.api-key", "auth.service.api-key"}) {
            String v = env.getProperty(name);
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }
}
