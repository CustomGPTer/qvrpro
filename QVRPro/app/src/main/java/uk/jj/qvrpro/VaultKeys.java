// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.ByteBuffer;
import java.security.*;
import java.security.spec.*;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Device-sealed write and read keys. Recording only needs the public key. */
final class VaultKeys {
  private static final String DEVICE = "qvrpro-device-v1";
  private static final String BIO = "qvrpro-bio-v1";
  private static final int PASSWORD_ROUNDS = 600000;
  private static final int[] WAITS = {0, 0, 0, 0, 30, 60, 300, 900, 1800, 3600, 10800};
  private static final SecureRandom RANDOM = new SecureRandom();

  private VaultKeys() {}

  static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("private_recording_keys", Context.MODE_PRIVATE);
  }

  static byte[] random(int size) {
    byte[] data = new byte[size];
    RANDOM.nextBytes(data);
    return data;
  }

  static String encode(byte[] bytes) {
    return Base64.encodeToString(bytes, Base64.NO_WRAP);
  }

  static byte[] decode(String value) {
    return Base64.decode(value, Base64.NO_WRAP);
  }

  private static KeyStore keystore() throws GeneralSecurityException, java.io.IOException {
    KeyStore store = KeyStore.getInstance("AndroidKeyStore");
    store.load(null);
    return store;
  }

  private static SecretKey deviceKey(boolean create) throws Exception {
    SecretKey key = (SecretKey) keystore().getKey(DEVICE, null);
    if (key != null || !create) return key;
    KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
    generator.init(new KeyGenParameterSpec.Builder(DEVICE,
        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(256)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .build());
    return generator.generateKey();
  }

  static synchronized PublicKey publicKey(Context c) throws Exception {
    SharedPreferences p = prefs(c);
    if (!p.contains("read_key")) {
      if (p.contains("write_key") || p.getBoolean("password", false))
        throw new GeneralSecurityException(Str.t(R.string.recording_key_data_is_incomplete));
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(3072);
      KeyPair pair = generator.generateKeyPair();
      byte[] secret = pair.getPrivate().getEncoded();
      try {
        byte[] sealed = seal(deviceKey(true), secret);
        save(p.edit().putString("write_key", encode(pair.getPublic().getEncoded()))
            .putString("read_key", encode(sealed)));
      } finally {
        Arrays.fill(secret, (byte) 0);
      }
    }
    return KeyFactory.getInstance("RSA").generatePublic(
        new X509EncodedKeySpec(decode(p.getString("write_key", ""))));
  }

  /** Verify the device-sealed envelope without unlocking the password wrapping layer. */
  static synchronized PublicKey recordingKey(Context c) throws Exception {
    PublicKey publicKey = publicKey(c);
    SecretKey device = deviceKey(false);
    if (device == null)
      throw new GeneralSecurityException(Str.t(R.string.the_phone_s_recording_key_is_2));
    SharedPreferences p = prefs(c);
    byte[] envelope = unseal(device, decode(p.getString("read_key", "")));
    try {
      if (p.getBoolean("password", false)) {
        if (envelope.length < 45) throw new GeneralSecurityException(Str.t(R.string.the_password_envelope_is_incomplete));
      } else if (!((java.security.interfaces.RSAPrivateKey) parse(envelope)).getModulus().equals(
          ((java.security.interfaces.RSAPublicKey) publicKey).getModulus())) {
        throw new GeneralSecurityException(Str.t(R.string.the_recording_keys_do_not_match));
      }
      return publicKey;
    } finally {
      Arrays.fill(envelope, (byte) 0);
    }
  }

  static synchronized PrivateKey privateKey(Context c, char[] password) throws Exception {
    publicKey(c);
    SecretKey key = deviceKey(false);
    if (key == null) throw new GeneralSecurityException(Str.t(R.string.the_phone_s_recording_key_is));
    SharedPreferences p = prefs(c);
    byte[] data = unseal(key, decode(p.getString("read_key", "")));
    try {
      if (!p.getBoolean("password", false)) return parse(data);
      if (password == null) throw new GeneralSecurityException(Str.t(R.string.unlock_qvr_pro_first_2));
      if (data.length < 45) throw new GeneralSecurityException(Str.t(R.string.recording_key_data_is_incomplete));
      byte[] salt = Arrays.copyOf(data, 16);
      byte[] clear = unseal(derive(password, salt), Arrays.copyOfRange(data, 16, data.length));
      try {
        return parse(clear);
      } finally {
        Arrays.fill(clear, (byte) 0);
      }
    } finally {
      Arrays.fill(data, (byte) 0);
    }
  }

  static synchronized void setPassword(Context c, PrivateKey key, char[] password) throws Exception {
    byte[] secret = key.getEncoded();
    byte[] data = secret;
    try {
      if (password != null) {
        byte[] salt = random(16);
        byte[] wrapped = seal(derive(password, salt), secret);
        data = ByteBuffer.allocate(salt.length + wrapped.length).put(salt).put(wrapped).array();
      }
      byte[] sealed = seal(deviceKey(false), data);
      save(prefs(c).edit().putBoolean("password", password != null).putString("read_key", encode(sealed))
          .remove("bio_key").remove("failures").remove("fail_at").remove("fail_boot"));
    } finally {
      Arrays.fill(secret, (byte) 0);
      if (data != secret) Arrays.fill(data, (byte) 0);
    }
  }

  private static SecretKey derive(char[] password, byte[] salt) throws GeneralSecurityException {
    PBEKeySpec spec = new PBEKeySpec(password, salt, PASSWORD_ROUNDS, 256);
    try {
      byte[] raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
      try {
        return new SecretKeySpec(raw, "AES");
      } finally {
        Arrays.fill(raw, (byte) 0);
      }
    } finally {
      spec.clearPassword();
    }
  }

  static PrivateKey parse(byte[] key) throws GeneralSecurityException {
    return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(key));
  }

  static Cipher gcm(int mode, SecretKey key, byte[] nonce) throws GeneralSecurityException {
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    if (nonce == null) cipher.init(mode, key);
    else cipher.init(mode, key, new GCMParameterSpec(128, nonce));
    return cipher;
  }

  private static byte[] seal(SecretKey key, byte[] data) throws GeneralSecurityException {
    Cipher cipher = gcm(Cipher.ENCRYPT_MODE, key, null);
    return combine(cipher, cipher.doFinal(data));
  }

  private static byte[] unseal(SecretKey key, byte[] data) throws GeneralSecurityException {
    if (data.length < 28) throw new GeneralSecurityException(Str.t(R.string.recording_key_data_is_incomplete));
    return gcm(Cipher.DECRYPT_MODE, key, Arrays.copyOf(data, 12)).doFinal(data, 12, data.length - 12);
  }

  private static byte[] combine(Cipher cipher, byte[] data) {
    return ByteBuffer.allocate(12 + data.length).put(cipher.getIV()).put(data).array();
  }

  static Cipher biometricCipher(Context c, boolean enrol) throws Exception {
    if (enrol) {
      KeyGenerator generator = KeyGenerator.getInstance("AES", "AndroidKeyStore");
      KeyGenParameterSpec.Builder builder = new KeyGenParameterSpec.Builder(BIO,
          KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
          .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
          .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
          .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true);
      if (Build.VERSION.SDK_INT >= 30)
        builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
      else builder.setUserAuthenticationValidityDurationSeconds(-1);
      generator.init(builder.build());
      return gcm(Cipher.ENCRYPT_MODE, generator.generateKey(), null);
    }
    byte[] data = decode(prefs(c).getString("bio_key", ""));
    return gcm(Cipher.DECRYPT_MODE, (SecretKey) keystore().getKey(BIO, null), Arrays.copyOf(data, 12));
  }

  static void enrolBiometric(Context c, Cipher cipher, PrivateKey key) throws Exception {
    byte[] bytes = key.getEncoded();
    try {
      save(prefs(c).edit().putString("bio_key", encode(combine(cipher, cipher.doFinal(bytes)))));
    } finally {
      Arrays.fill(bytes, (byte) 0);
    }
  }

  static PrivateKey biometricKey(Context c, Cipher cipher) throws Exception {
    byte[] data = decode(prefs(c).getString("bio_key", ""));
    byte[] clear = cipher.doFinal(data, 12, data.length - 12);
    try {
      return parse(clear);
    } finally {
      Arrays.fill(clear, (byte) 0);
    }
  }

  static void forgetBiometric(Context c) throws Exception {
    save(prefs(c).edit().remove("bio_key"));
    keystore().deleteEntry(BIO);
  }

  private static int boot(Context c) {
    return android.provider.Settings.Global.getInt(c.getContentResolver(),
        android.provider.Settings.Global.BOOT_COUNT, -1);
  }

  static synchronized long waitMs(Context c) throws Exception {
    SharedPreferences p = prefs(c);
    int failures = p.getInt("failures", 0);
    long duration = WAITS[Math.min(Math.max(0, failures), WAITS.length - 1)] * 1000L;
    if (duration == 0) return 0;
    long now = SystemClock.elapsedRealtime();
    long at = p.getLong("fail_at", now);
    int boot = boot(c);
    if (boot != p.getInt("fail_boot", -1) || now < at) {
      save(p.edit().putLong("fail_at", now).putInt("fail_boot", boot));
      return duration;
    }
    return Math.max(0L, duration - (now - at));
  }

  static synchronized void failure(Context c) throws Exception {
    SharedPreferences p = prefs(c);
    save(p.edit().putInt("failures", Math.min(WAITS.length, 1 + p.getInt("failures", 0)))
        .putLong("fail_at", SystemClock.elapsedRealtime()).putInt("fail_boot", boot(c)));
  }

  static synchronized void success(Context c) throws Exception {
    save(prefs(c).edit().remove("failures").remove("fail_at").remove("fail_boot"));
  }

  private static void save(SharedPreferences.Editor editor) throws java.io.IOException {
    if (!editor.commit()) throw new java.io.IOException(Str.t(R.string.security_settings_could_not_be_saved));
  }
}
