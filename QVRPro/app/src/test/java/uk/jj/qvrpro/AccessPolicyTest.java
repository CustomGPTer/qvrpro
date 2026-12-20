// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class AccessPolicyTest {
  private static int checked;

  private static void check(boolean passed, String label) {
    if (!passed) throw new AssertionError(label);
    checked++;
  }

  private interface Checked { void run() throws IOException; }

  private static IOException expectFailure(Checked action) throws IOException {
    try { action.run(); }
    catch (IOException expected) { checked++; return expected; }
    throw new AssertionError("Expected the export to fail");
  }

  public static void main(String[] args) throws IOException {
    check(AccessPolicy.providerRead(true, false, false, false, true), "Unlocked internal playback");
    check(!AccessPolicy.providerRead(true, false, false, false, false), "Locked internal playback denied");
    check(!AccessPolicy.providerRead(false, false, false, true, true), "External grant needs a share token");
    check(!AccessPolicy.providerRead(false, true, false, true, true), "Expired grant stays denied after app unlock");
    check(!AccessPolicy.providerRead(true, true, false, false, true), "Expired token cannot use internal session");
    check(!AccessPolicy.providerRead(false, true, true, false, false), "Android grant is required externally");
    check(AccessPolicy.providerRead(false, true, true, true, false), "Valid recipient may read its live share");
    check(AccessPolicy.currentSession(true, 7, 7, true), "Same unlocked session");
    check(!AccessPolicy.currentSession(true, 7, 8, true), "A fresh unlock cannot revive queued work");
    check(!AccessPolicy.currentSession(true, 7, 7, false), "Lock denies queued work");
    check(!AccessPolicy.currentSession(false, 7, 7, true), "Work created while locked never acquires authorisation");
    check(AccessPolicy.privateOutput(false, true, false), "New password makes pending output private");
    check(AccessPolicy.privateOutput(false, false, true), "New private selection makes pending output private");
    check(AccessPolicy.privateOutput(true, false, false), "A previously private capture stays private");
    check(!AccessPolicy.privateOutput(false, false, false), "An explicit shared capture still works");

    byte[] data = new byte[140000];
    for (int i = 0; i < data.length; i++) data[i] = (byte) i;
    ByteArrayOutputStream destination = new ByteArrayOutputStream();
    AtomicInteger discarded = new AtomicInteger();
    RecordingListPolicy.exportNew(() -> {}, () -> new ByteArrayInputStream(data),
        () -> destination, discarded::incrementAndGet);
    check(java.util.Arrays.equals(destination.toByteArray(), data), "Successful copy keeps all bytes");
    check(discarded.get() == 0, "A successful export keeps the destination");

    AtomicBoolean authorised = new AtomicBoolean(true);
    AtomicInteger reads = new AtomicInteger();
    ByteArrayOutputStream partial = new ByteArrayOutputStream();
    expectFailure(() -> RecordingListPolicy.exportNew(() -> {
      if (!authorised.get()) throw new IOException("session ended");
    }, () -> new ByteArrayInputStream(data) {
      @Override public synchronized int read(byte[] b, int off, int len) {
        int count = super.read(b, off, len);
        if (reads.incrementAndGet() == 2) authorised.set(false);
        return count;
      }
    }, () -> partial, discarded::incrementAndGet));
    check(partial.size() == 65536, "No further bytes are written after a mid-read lock");
    check(discarded.get() == 1, "A partial export is rolled back");

    AtomicBoolean opened = new AtomicBoolean();
    expectFailure(() -> RecordingListPolicy.exportNew(() -> { throw new IOException("locked"); },
        () -> new ByteArrayInputStream(data), () -> { opened.set(true); return partial; }, discarded::incrementAndGet));
    check(!opened.get() && discarded.get() == 2, "Locked export only cleans its allocated placeholder");

    expectFailure(() -> RecordingListPolicy.exportNew(() -> {}, () -> new ByteArrayInputStream(data),
        () -> new ByteArrayOutputStream() {
          @Override public void close() throws IOException { throw new IOException("provider close failed"); }
        }, discarded::incrementAndGet));
    check(discarded.get() == 3, "Failure on close rolls back the output");
    IOException refused = expectFailure(() -> RecordingListPolicy.exportNew(() -> {}, () -> null,
        () -> partial, () -> { throw new IOException("cleanup refused"); }));
    check(refused.getMessage().contains("partial export may remain"), "Failed rollback warns about residue");
    System.out.println("PASS " + checked + " privacy policy and export-rollback assertions");
  }
}
