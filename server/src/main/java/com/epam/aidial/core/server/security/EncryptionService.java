package com.epam.aidial.core.server.security;

import com.epam.aidial.core.storage.util.Base58;
import io.vertx.core.json.JsonObject;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.spec.KeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.Objects;
import javax.annotation.Nullable;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

@Slf4j
public class EncryptionService {

    private static final String TRANSFORMATION = "AES/CBC/PKCS5Padding";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private static final String UPSTREAM_HASH_LABEL = "web-search-affinity";
    private static final int UPSTREAM_HASH_BYTES = 12;

    private final SecretKey key;
    private final SecretKey upstreamHashKey;
    private final IvParameterSpec iv = new IvParameterSpec(
            new byte[]{25, -13, -25, -119, -42, 117, -118, -128, -101, 20, -103, -81, -48, -23, -54, -113});

    public EncryptionService(JsonObject settings) {
        if (settings.containsKey("password") || settings.containsKey("salt")) {
            log.error("The encryption properties `password` and `salt` are obsolete and shouldn't be used any longer. Please use `secret` and `key` instead.");
            throw new IllegalArgumentException("Unsupported encryption properties");
        }
        this.key = getSecretKey(settings.getString("secret"), settings.getString("key"));
        this.upstreamHashKey = deriveHmacKey(key, UPSTREAM_HASH_LABEL);
    }

    /**
     * Returns an opaque, stable tag of an upstream id: the first 12 bytes of its HMAC-SHA256, in base64url. The HMAC key
     * is derived from the encryption settings, so a holder of the tag cannot find the id by hashing likely names.
     */
    public String upstreamHash(String upstreamId) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(upstreamHashKey);
            byte[] digest = mac.doFinal(upstreamId.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(digest, UPSTREAM_HASH_BYTES));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SecretKey deriveHmacKey(SecretKey source, String label) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(source.getEncoded(), HMAC_ALGORITHM));
            return new SecretKeySpec(mac.doFinal(label.getBytes(StandardCharsets.UTF_8)), HMAC_ALGORITHM);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static SecretKey getSecretKey(String secret, String key) {
        Objects.requireNonNull(secret, "Encryption secret is not set");
        Objects.requireNonNull(key, "Encryption key is not set");
        try {
            SecretKeyFactory secretKeyFactory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
            KeySpec spec = new PBEKeySpec(secret.toCharArray(), key.getBytes(), 3000, 256);
            return new SecretKeySpec(secretKeyFactory.generateSecret(spec).getEncoded(), "AES");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    public String encrypt(String value) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, iv);
            return Base58.encode(cipher.doFinal(value.getBytes()));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Nullable
    public String decrypt(String value) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, iv);
            return new String(cipher.doFinal(Base58.decode(value)));
        } catch (Exception e) {
            log.warn("Failed to decrypt value " + value, e);
            return null;
        }
    }
}
