// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import java.io.*;
import java.util.*;

/** Pure helpers shared by the recordings UI and export worker. */
public final class RecordingListPolicy {
  private RecordingListPolicy() {}

  public static String duration(long milliseconds) {
    if (milliseconds < 0) return Str.t(R.string.duration_unavailable);
    long seconds = milliseconds / 1000;
    return seconds >= 3600
        ? String.format(Locale.UK, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        : String.format(Locale.UK, "%d:%02d", seconds / 60, seconds % 60);
  }

  public static String uniqueName(String requested, Set<String> existing) {
    String safe = requested.replace('/', '_').replace('\\', '_');
    int dot = safe.lastIndexOf('.');
    String stem = dot > 0 ? safe.substring(0, dot) : safe;
    String extension = dot > 0 ? safe.substring(dot) : "";
    String candidate = safe;
    int suffix = 1;
    while (containsName(existing, candidate)) candidate = stem + " (" + suffix++ + ")" + extension;
    existing.add(candidate);
    return candidate;
  }

  private static boolean containsName(Set<String> names, String candidate) {
    for (String name : names) if (candidate.equalsIgnoreCase(name)) return true;
    return false;
  }

  interface StreamOpener<T> { T open() throws IOException; }
  interface ExportCheck { void require() throws IOException; }

  static void exportNew(ExportCheck access, StreamOpener<InputStream> input,
      StreamOpener<OutputStream> output, ExportCheck discard) throws IOException {
    try {
      access.require();
      try (InputStream in = input.open()) {
        if (in == null) throw new IOException(Str.t(R.string.the_original_is_unavailable));
        access.require();
        try (OutputStream out = output.open()) {
          if (out == null) throw new IOException(Str.t(R.string.the_export_destination_is_unavailable));
          byte[] buffer = new byte[65536];
          while (true) {
            access.require();
            int count = in.read(buffer);
            if (count < 0) break;
            access.require();
            out.write(buffer, 0, count);
          }
          access.require();
          out.flush();
        }
      }
      access.require();
    } catch (Exception failure) {
      try { discard.require(); }
      catch (Exception cleanup) {
        failure.addSuppressed(cleanup);
        throw new IOException(Str.t(R.string.the_destination_refused_cleanup_a_partial), failure);
      }
      if (failure instanceof IOException) throw (IOException) failure;
      throw new IOException(Str.t(R.string.the_export_failed), failure);
    }
  }

  public static long copy(InputStream in, OutputStream out) throws IOException {
    if (in == null || out == null) throw new IOException(Str.t(R.string.unable_to_open_the_recording_or));
    byte[] buffer = new byte[65536];
    long total = 0;
    int n;
    while ((n = in.read(buffer)) != -1) {
      out.write(buffer, 0, n);
      total += n;
    }
    out.flush();
    return total;
  }
}
