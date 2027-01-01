package com.isdd.dancetv;
import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Credentials remain on device and are protected by an Android Keystore key. */
final class ShareConfig {
    private static final String ALIAS="dancetv.smb.credentials.v1";
    private static SecretKey key() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(!ks.containsAlias(ALIAS)){KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");g.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());g.generateKey();}
        return (SecretKey)ks.getKey(ALIAS,null);
    }
    static void save(Context ctx,String url,String username,String password) throws Exception {
        saveNamed(ctx,"share",url,username,password);
    }
    static void saveNamed(Context ctx,String pref,String url,String username,String password)throws Exception {
        JSONObject obj=new JSONObject();obj.put("url",url);obj.put("username",username);obj.put("password",password);
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());byte[] encrypted=cipher.doFinal(obj.toString().getBytes(StandardCharsets.UTF_8));
        ctx.getSharedPreferences(pref,0).edit().putString("iv",Base64.encodeToString(cipher.getIV(),Base64.NO_WRAP)).putString("data",Base64.encodeToString(encrypted,Base64.NO_WRAP)).apply();
    }
    static String[] load(Context ctx) throws Exception {
        return loadNamed(ctx,"share");
    }
    static String[] loadNamed(Context ctx,String pref)throws Exception {
        SharedPreferences p=ctx.getSharedPreferences(pref,0);String iv=p.getString("iv",null),data=p.getString("data",null);if(iv==null||data==null)return null;
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(iv,Base64.NO_WRAP)));
        JSONObject obj=new JSONObject(new String(cipher.doFinal(Base64.decode(data,Base64.NO_WRAP)),StandardCharsets.UTF_8));return new String[]{obj.getString("url"),obj.getString("username"),obj.getString("password")};
    }
}
