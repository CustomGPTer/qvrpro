// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import java.io.*;
import java.nio.ByteBuffer;
import java.security.*;
import java.security.spec.MGF1ParameterSpec;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Seekable AES-GCM chunks. Each clip has a fresh key, sealed using the recording public key. */
final class EncryptedClip {
  static final int CHUNK = 256 * 1024;
  private static final int TAG = 16, ENVELOPE = 384, MAGIC = 0x51565231;
  private static final int HEADER = 4 + 8 + 8 + ENVELOPE;
  private static final OAEPParameterSpec OAEP = new OAEPParameterSpec(
      "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT);

  private EncryptedClip() {}

  static long storedSize(long length) {
    return HEADER + length + ((length + CHUNK - 1) / CHUNK) * TAG;
  }

  static void write(File clear, File temp, PublicKey writeKey) throws Exception {
    write(clear, temp, writeKey, ignored -> {});
  }

  static void write(File clear, File temp, PublicKey writeKey, java.util.function.LongConsumer progress) throws Exception {
    long length = clear.length();
    if (length <= 0) throw new IOException(Str.t(R.string.recording_contains_no_data));
    KeyGenerator keys = KeyGenerator.getInstance("AES");
    keys.init(256);
    SecretKey key = keys.generateKey();
    Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPPadding");
    rsa.init(Cipher.ENCRYPT_MODE, writeKey, OAEP);
    byte[] keyBytes = key.getEncoded();
    byte[] envelope;
    try {
      envelope = rsa.doFinal(keyBytes);
    } finally {
      Arrays.fill(keyBytes, (byte) 0);
    }
    if (envelope.length != ENVELOPE) throw new GeneralSecurityException(Str.t(R.string.unexpected_recording_key_size));
    long nonce = new SecureRandom().nextLong();
    byte[] header = ByteBuffer.allocate(HEADER).putInt(MAGIC).putLong(length)
        .putLong(nonce).put(envelope).array();
    byte[] block = new byte[CHUNK];
    try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(clear)));
         FileOutputStream out = new FileOutputStream(temp)) {
      out.write(header);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      for (int index = 0; length > (long) index * CHUNK; index++) {
        int count = (int) Math.min(CHUNK, length - (long) index * CHUNK);
        in.readFully(block, 0, count);
        init(cipher, Cipher.ENCRYPT_MODE, key, header, nonce, index);
        out.write(cipher.doFinal(block, 0, count));
        progress.accept(HEADER + (long) index * (CHUNK + TAG) + count + TAG);
      }
      out.getFD().sync();
    } finally {
      Arrays.fill(block, (byte) 0);
    }
  }

  static long size(File file) throws IOException {
    try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
      return checkHeader(input);
    }
  }

  private static long checkHeader(RandomAccessFile input) throws IOException {
    if (input.readInt() != MAGIC) throw new IOException(Str.t(R.string.unknown_encrypted_recording));
    long length = input.readLong();
    if (length <= 0 || length > (long) Integer.MAX_VALUE * CHUNK || storedSize(length) != input.length())
      throw new IOException(Str.t(R.string.incomplete_encrypted_recording));
    return length;
  }

  private static void init(Cipher cipher, int mode, SecretKey key, byte[] header, long nonce, int block)
      throws GeneralSecurityException {
    cipher.init(mode, key, new GCMParameterSpec(128,
        ByteBuffer.allocate(12).putLong(nonce).putInt(block).array()));
    cipher.updateAAD(header);
  }

  static SecretKey shareKey(File source, PrivateKey readKey) throws Exception {
    try (RandomAccessFile file = new RandomAccessFile(source, "r")) {
      checkHeader(file);
      byte[] header = new byte[HEADER];
      file.seek(0);
      file.readFully(header);
      return unwrap(header, readKey);
    }
  }

  private static SecretKey unwrap(byte[] header, PrivateKey readKey) throws Exception {
    Cipher rsa = Cipher.getInstance("RSA/ECB/OAEPPadding");
    rsa.init(Cipher.DECRYPT_MODE, readKey, OAEP);
    byte[] raw = rsa.doFinal(header, 20, ENVELOPE);
    try {
      if (raw.length != 32) throw new GeneralSecurityException(Str.t(R.string.unexpected_clip_key));
      return new SecretKeySpec(raw, "AES");
    } finally {
      Arrays.fill(raw, (byte) 0);
    }
  }

  static final class Reader implements Closeable {
    private final RandomAccessFile file;
    private final byte[] header = new byte[HEADER];
    private final Cipher cipher;
    private final SecretKey key;
    final long length;
    private final long nonce;
    private final byte[] encoded = new byte[CHUNK + TAG];
    private byte[] cached;
    private int cachedIndex = -1;

    Reader(File source, PrivateKey readKey, SecretKey shareKey) throws Exception {
      file = new RandomAccessFile(source, "r");
      try {
        length = checkHeader(file);
        file.seek(0);
        file.readFully(header);
        nonce = ByteBuffer.wrap(header).getLong(12);
        key = shareKey == null ? unwrap(header, readKey) : shareKey;
        cipher = Cipher.getInstance("AES/GCM/NoPadding");
      } catch (Exception e) {
        file.close();
        throw e;
      }
    }

    synchronized int read(long offset, int requested, byte[] target) throws Exception {
      if (offset < 0 || requested < 0 || requested > target.length) throw new IOException(Str.t(R.string.invalid_read));
      if (offset >= length) return 0;
      int count = (int) Math.min(requested, length - offset);
      int supplied = 0;
      while (supplied < count) {
        long position = offset + supplied;
        int index = (int) (position / CHUNK);
        int start = (int) (position % CHUNK);
        if (cachedIndex != index) {
          if (cached != null) Arrays.fill(cached, (byte) 0);
          cachedIndex = -1;
          int encrypted = (int) Math.min(CHUNK, length - (long) index * CHUNK) + TAG;
          file.seek(HEADER + (long) index * (CHUNK + TAG));
          file.readFully(encoded, 0, encrypted);
          init(cipher, Cipher.DECRYPT_MODE, key, header, nonce, index);
          cached = cipher.doFinal(encoded, 0, encrypted);
          cachedIndex = index;
        }
        int slice = Math.min(count - supplied, cached.length - start);
        System.arraycopy(cached, start, target, supplied, slice);
        supplied += slice;
      }
      return count;
    }

    @Override public synchronized void close() throws IOException {
      if (cached != null) Arrays.fill(cached, (byte) 0);
      file.close();
    }
  }
}
