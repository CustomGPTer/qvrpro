// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

public final class EncryptedClipTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("qvr-pro-test-");
    File original = directory.resolve("original.mp4").toFile();
    File encrypted = directory.resolve("encrypted.qvr").toFile();
    File second = directory.resolve("second.qvr").toFile();
    File truncated = directory.resolve("truncated.qvr").toFile();
    KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(3072);
    KeyPair allowed = generator.generateKeyPair(), wrong = generator.generateKeyPair();
    int count = 0;
    try {
      Random random = new Random(20);
      for (int length : new int[] {1, 23, EncryptedClip.CHUNK, EncryptedClip.CHUNK + 1,
          EncryptedClip.CHUNK * 2 + 777}) {
        byte[] source = new byte[length];
        random.nextBytes(source);
        Files.write(original.toPath(), source);
        EncryptedClip.write(original, encrypted, allowed.getPublic());
        require(EncryptedClip.size(encrypted) == length);
        require(encrypted.length() == EncryptedClip.storedSize(length));
        count += 2;
        try (EncryptedClip.Reader reader = new EncryptedClip.Reader(encrypted, allowed.getPrivate(), null)) {
          byte[] full = new byte[length];
          require(reader.read(0, length, full) == length && Arrays.equals(source, full));
          require(reader.read(length, 1, new byte[1]) == 0);
          count += 2;
          for (int i = 0; i < 80; i++) {
            int offset = random.nextInt(length), wanted = random.nextInt(512) + 1;
            byte[] result = new byte[wanted];
            int actual = reader.read(offset, wanted, result);
            require(actual == Math.min(length - offset, wanted));
            require(Arrays.equals(Arrays.copyOfRange(source, offset, offset + actual),
                Arrays.copyOf(result, actual)));
            count += 2;
          }
        }
        try (EncryptedClip.Reader reader = new EncryptedClip.Reader(encrypted, null,
            EncryptedClip.shareKey(encrypted, allowed.getPrivate()))) {
          byte[] first = new byte[1];
          require(reader.read(0, 1, first) == 1 && first[0] == source[0]);
          count++;
        }
        EncryptedClip.write(original, second, allowed.getPublic());
        require(!Arrays.equals(Files.readAllBytes(encrypted.toPath()), Files.readAllBytes(second.toPath())));
        count++;
        expectFailure(() -> {
          try (EncryptedClip.Reader ignored = new EncryptedClip.Reader(encrypted, wrong.getPrivate(), null)) {}
        });
        count++;
        byte[] bytes = Files.readAllBytes(encrypted.toPath());
        Files.write(truncated.toPath(), Arrays.copyOf(bytes, bytes.length - 1));
        expectFailure(() -> EncryptedClip.size(truncated));
        count++;
        bytes[bytes.length - 1] ^= 1;
        Files.write(truncated.toPath(), bytes);
        expectFailure(() -> {
          try (EncryptedClip.Reader reader = new EncryptedClip.Reader(truncated, allowed.getPrivate(), null)) {
            reader.read(length - 1, 1, new byte[1]);
          }
        });
        count++;
      }
      System.out.println("PASS encrypted clip format, range reads and tamper rejection (" + count + " assertions)");
    } finally {
      Files.deleteIfExists(original.toPath());
      Files.deleteIfExists(encrypted.toPath());
      Files.deleteIfExists(second.toPath());
      Files.deleteIfExists(truncated.toPath());
      Files.deleteIfExists(directory);
    }
  }
  private interface Checked { void run() throws Exception; }
  private static void expectFailure(Checked op) throws Exception {
    try { op.run(); }
    catch (IOException e) { return; }
    catch (java.security.GeneralSecurityException e) { return; }
    throw new AssertionError("Invalid encrypted content was accepted");
  }
  private static void require(boolean value) {
    if (!value) throw new AssertionError("Encrypted clip regression");
  }
}
