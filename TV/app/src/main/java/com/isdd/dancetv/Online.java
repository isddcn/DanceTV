package com.isdd.dancetv;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.net.*;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

final class Online {
    private static final String ALIAS = "dtv.network.v1";
    private static SharedPreferences prefs;
    static volatile String base = "", relay = "", page = "";
    private static String key = "";
    static volatile boolean enabled, allowed;
    static synchronized void init(Context c) {
        prefs = c.getSharedPreferences("online", 0);
        if (!BuildConfig.PUBLIC_EDITION) {
            base=BuildConfig.PRESET_API;key=BuildConfig.PRESET_KEY;
            relay=BuildConfig.PRESET_RELAY;page=BuildConfig.PRESET_PAGE;
            enabled=prefs.getBoolean("enabled",!relay.isEmpty());
            allowed=prefs.getBoolean("allowed",true);
            return;
        }
        base = prefs.getString("api", BuildConfig.PRESET_API);
        relay = prefs.getString("relay", BuildConfig.PRESET_RELAY);
        page = prefs.getString("page", BuildConfig.PRESET_PAGE);
        enabled = prefs.getBoolean("enabled", !relay.isEmpty());
        allowed = prefs.getBoolean("allowed", true);
        key = "";
        try {
            if (prefs.contains("cipher")) key = crypt(false, prefs.getString("cipher",""), base);
            else if (base.equals(BuildConfig.PRESET_API)) key = BuildConfig.PRESET_KEY;
        } catch (Exception unavailable) { key = ""; }
    }
    static String api() throws java.io.IOException {
        String u = base;
        if (u.isEmpty()) throw new java.io.IOException("请先在联机功能中设置接口");
        return u;
    }
    static boolean presetHost(URL u) {
        return !BuildConfig.PRESET_API.isEmpty() && u.getHost().equalsIgnoreCase(URI.create(BuildConfig.PRESET_API).getHost());
    }
    static synchronized void authorize(HttpURLConnection c) {
        URL target = c.getURL();
        if (base.isEmpty() || key.isEmpty()) return;
        URI a = URI.create(base);
        if ("https".equals(target.getProtocol()) && a.getHost().equalsIgnoreCase(target.getHost())
                && a.getPort() == target.getPort() && a.getRawPath().equals(target.getPath())) {
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("X-API-Key", key);
        }
    }
    static boolean ready() { return enabled && allowed && !relay.isEmpty() && !page.isEmpty(); }
    static boolean hasKey() { return !key.isEmpty(); }
    static void toggle(boolean on) { enabled = on; prefs.edit().putBoolean("enabled", on).apply(); }
    static void policy(boolean on) { allowed = on; prefs.edit().putBoolean("allowed", on).apply(); }
    private static void check(String url, String scheme) {
        if (url.isEmpty()) return;
        URI u = URI.create(url);
        if (!scheme.equals(u.getScheme()) || u.getHost()==null || u.getRawUserInfo()!=null
                || u.getRawQuery()!=null || u.getRawFragment()!=null || u.getPort()==0 || u.getPort()>65535)
            throw new IllegalArgumentException();
    }
    static synchronized void save(Context ctx, String api, String token, String ws, String web) throws Exception {
        check(api,"https"); check(ws,"wss"); check(web,"https");
        if (ws.isEmpty()!=web.isEmpty() || !token.matches("[!-~]{0,256}") || (api.isEmpty() && !token.isEmpty()))
            throw new IllegalArgumentException();
        SharedPreferences.Editor e = prefs.edit().putString("api",api).putString("relay",ws).putString("page",web);
        if (!base.equals(api)) e.remove("cipher").remove("allowed");
        if (!token.isEmpty()) e.putString("cipher",crypt(true,token,api));
        e.apply(); init(ctx);
    }
    static synchronized void reset(Context c) { prefs.edit().clear().apply(); init(c); }
    private static String crypt(boolean encode,String value,String address) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(ALIAS) && encode) {
            KeyGenerator gen = KeyGenerator.getInstance("AES","AndroidKeyStore");
            gen.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            gen.generateKey();
        }
        java.security.Key k = ks.getKey(ALIAS,null);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        if (encode) {
            cipher.init(Cipher.ENCRYPT_MODE,k);
            cipher.updateAAD(address.getBytes("UTF-8"));
            return Base64.encodeToString(cipher.getIV(),2)+"."+Base64.encodeToString(cipher.doFinal(value.getBytes("UTF-8")),2);
        }
        String[] parts = value.split("[.]");
        cipher.init(Cipher.DECRYPT_MODE,k,new GCMParameterSpec(128,Base64.decode(parts[0],2)));
        cipher.updateAAD(address.getBytes("UTF-8"));
        return new String(cipher.doFinal(Base64.decode(parts[1],2)),"UTF-8");
    }
}
