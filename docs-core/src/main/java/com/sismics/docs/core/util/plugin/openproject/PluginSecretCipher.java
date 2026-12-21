package com.sismics.docs.core.util.plugin.openproject;

import com.google.common.base.Strings;
import com.sismics.docs.core.dao.UserDao;
import com.sismics.docs.core.model.jpa.User;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * AES-256-GCM cipher for encrypting sensitive plugin credentials (OAuth2 client secret, Admin API token)
 * at rest in {@code T_PLUGIN_DATA}, deriving the key from the installation's admin private key.
 */
public final class PluginSecretCipher {
    private static final String PREFIX = "enc:v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private PluginSecretCipher() {
    }

    public static String encrypt(String plaintext) {
        if (Strings.isNullOrEmpty(plaintext)) {
            return "";
        }
        if (plaintext.startsWith(PREFIX)) {
            return plaintext;
        }
        try {
            byte[] keyBytes = deriveKeyBytes();
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ct.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ct, 0, combined, iv.length, ct.length);
            return PREFIX + Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt plugin secret", e);
        }
    }

    public static String decrypt(String ciphertext) {
        if (Strings.isNullOrEmpty(ciphertext)) {
            return "";
        }
        if (!ciphertext.startsWith(PREFIX)) {
            return ciphertext;
        }
        try {
            byte[] combined = Base64.getDecoder().decode(ciphertext.substring(PREFIX.length()));
            if (combined.length <= IV_BYTES) {
                return "";
            }
            byte[] iv = Arrays.copyOfRange(combined, 0, IV_BYTES);
            byte[] ct = Arrays.copyOfRange(combined, IV_BYTES, combined.length);
            byte[] keyBytes = deriveKeyBytes();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] pt = cipher.doFinal(ct);
            return new String(pt, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to decrypt plugin secret", e);
        }
    }

    private static byte[] deriveKeyBytes() throws Exception {
        String seed = "VBear-OpenProject-Plugin-Fallback-Seed";
        try {
            UserDao userDao = new UserDao();
            User admin = userDao.getById("admin");
            if (admin == null) {
                admin = userDao.getActiveByUsername("admin");
            }
            if (admin != null && !Strings.isNullOrEmpty(admin.getPrivateKey())) {
                seed = "VBear-OP:" + admin.getPrivateKey();
            }
        } catch (Exception ignored) {
        }
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        return sha.digest(seed.getBytes(StandardCharsets.UTF_8));
    }
}
