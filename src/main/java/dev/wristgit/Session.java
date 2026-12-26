package dev.wristgit;

import android.content.SharedPreferences;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

final class Session {
    private static final String KEY = "WristGit.session";
    private final SharedPreferences prefs;
    volatile String token = "";
    String login = "";
    boolean persistent;

    Session(SharedPreferences prefs) {
        this.prefs = prefs;
        if (Build.VERSION.SDK_INT < 23 || !prefs.contains("box")) return;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128,
                Base64.decode(prefs.getString("iv",""), Base64.NO_WRAP)));
            byte[] data = cipher.doFinal(Base64.decode(prefs.getString("box",""), Base64.NO_WRAP));
            JSONObject json = new JSONObject(new String(data, "UTF-8"));
            login = json.getString("login");
            token = json.getString("token");
            persistent = true;
        } catch (Exception e) { clear(); }
    }

    @android.annotation.TargetApi(23)
    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(KEY)) return (SecretKey) store.getKey(KEY,null);
        KeyGenerator generator = KeyGenerator.getInstance("AES","AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }

    void save(String name, String value) {
        clear();
        login = name;
        token = value;
        if (Build.VERSION.SDK_INT < 23) return;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            JSONObject json = new JSONObject().put("login",name).put("token",value);
            byte[] data = cipher.doFinal(json.toString().getBytes("UTF-8"));
            persistent = prefs.edit().putString("iv",Base64.encodeToString(cipher.getIV(),2))
                .putString("box",Base64.encodeToString(data,2)).commit();
        } catch (Exception e) { prefs.edit().clear().apply(); }
    }

    void clear() {
        login = token = "";
        persistent = false;
        prefs.edit().clear().apply();
    }
}
