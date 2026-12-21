package de.danoeh.antennapod.net.common.learning;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import okhttp3.HttpUrl;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.ProviderException;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class LearningAiSettings {
    private static final String PREFERENCES = "subtitle_ai";
    private static final String KEY_ALIAS = "antennapod.subtitle_ai.v1";
    private static final String ANDROID_KEYSTORE = "AndroidKeyStore";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String CHAT_PATH = "/chat/completions";

    public final String baseUrl;
    public final String model;
    public final String explanationModel;
    final String revision;
    private final String encryptedKey;

    private LearningAiSettings(SharedPreferences prefs) {
        baseUrl = prefs.getString("base", "");
        model = prefs.getString("model", "");
        explanationModel = prefs.getString("explanation_model", "");
        encryptedKey = prefs.getString("key", "");
        revision = prefs.getString("revision", "");
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    static SharedPreferences studyPreferences(Context context) {
        return context.getSharedPreferences(context.getPackageName() + "_preferences", Context.MODE_PRIVATE);
    }

    public static synchronized LearningAiSettings load(Context context) {
        return new LearningAiSettings(preferences(context));
    }

    public boolean configured() {
        return !revision.isEmpty() && !encryptedKey.isEmpty() && validModel(model)
                && baseUrl.equals(normalizeBaseUrl(baseUrl));
    }

    public static String normalizeBaseUrl(String input) {
        String url = input.trim();
        if (url.length() > 1024 || !url.startsWith("https://") || url.contains("\\") || url.contains("@")
                || url.matches("(?s).*\\s.*")) {
            return null;
        }
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null || !parsed.isHttps() || parsed.query() != null || parsed.fragment() != null
                || !parsed.username().isEmpty() || !parsed.password().isEmpty()) {
            return null;
        }
        String base = parsed.toString().replaceAll("/+$", "");
        return base.endsWith(CHAT_PATH) ? base.substring(0, base.length() - CHAT_PATH.length()) : base;
    }

    public static boolean validModel(String name) {
        return !name.isEmpty() && name.length() <= 200 && !name.matches("(?s).*\\p{Cntrl}.*");
    }

    public boolean acceptsKey(String base, String token) {
        return token.isEmpty() ? configured() && baseUrl.equals(base) : token.matches("[!-~]{1,4096}");
    }

    public void save(Context context, String url, String translation, String explanation, String token)
            throws IOException {
        String base = normalizeBaseUrl(url);
        if (base == null || !validModel(translation) || (!explanation.isEmpty() && !validModel(explanation))
                || !acceptsKey(base, token)) {
            throw new IOException("Invalid learning settings");
        }
        String credential;
        if (token.isEmpty()) {
            apiKey();
            credential = encryptedKey;
        } else {
            credential = encrypt(base, token);
        }
        synchronized (LearningAiSettings.class) {
            requireCurrent(context);
            if (!preferences(context).edit().putString("base", base)
                    .putString("model", translation).putString("explanation_model", explanation)
                    .putString("key", credential).putString("revision", UUID.randomUUID().toString()).commit()) {
                throw new IOException("Cannot persist learning settings");
            }
        }
    }

    public void reset(Context context) throws IOException {
        synchronized (LearningAiSettings.class) {
            requireCurrent(context);
            if (!preferences(context).edit().clear().commit()) {
                throw new IOException("Cannot clear learning settings");
            }
            studyPreferences(context).edit().putBoolean("prefStudyAutoTranslate", false).apply();
            try {
                OfflineTranslations.clear(context);
            } finally {
                LearningAiCache.clear(context);
            }
        }
    }

    void requireCurrent(Context context) throws IOException {
        if (!revision.equals(preferences(context).getString("revision", ""))) {
            throw new IOException("Learning settings changed");
        }
    }

    String endpoint() {
        return baseUrl + CHAT_PATH;
    }

    private static SecretKey deviceKey(boolean create) throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance(ANDROID_KEYSTORE);
        store.load(null);
        if (store.containsAlias(KEY_ALIAS)) {
            return (SecretKey) store.getKey(KEY_ALIAS, null);
        }
        if (!create) {
            throw new GeneralSecurityException();
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    private static String encrypt(String base, String token) throws IOException {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, deviceKey(true));
            cipher.updateAAD(base.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(token.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP) + "."
                    + Base64.encodeToString(ciphertext, Base64.NO_WRAP);
        } catch (GeneralSecurityException | ProviderException e) {
            throw new IOException("Learning key unavailable");
        }
    }

    String apiKey() throws IOException {
        try {
            String[] parts = encryptedKey.split("\\.", 2);
            if (parts.length != 2) {
                throw new GeneralSecurityException();
            }
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, deviceKey(false),
                    new GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)));
            cipher.updateAAD(baseUrl.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | ProviderException | IllegalArgumentException e) {
            throw new IOException("Learning key unavailable");
        }
    }
}
