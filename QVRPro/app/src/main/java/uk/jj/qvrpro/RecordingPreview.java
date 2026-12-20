// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.util.Size;

/** Called off the UI thread. No preview is written to shared storage or disk. */
final class RecordingPreview {
  final Bitmap bitmap;
  final long durationMs;

  RecordingPreview(Bitmap bitmap, long durationMs) {
    this.bitmap = bitmap;
    this.durationMs = durationMs;
  }

  static RecordingPreview load(Context c, Uri uri, String mime) {
    Bitmap frame = null;
    long duration = -1;
    if (mime.startsWith("image/")) {
      try {
        frame = android.graphics.ImageDecoder.decodeBitmap(
            android.graphics.ImageDecoder.createSource(c.getContentResolver(), uri),
            (decoder, info, source) -> {
              Size size = info.getSize();
              float scale = Math.min(1f, 260f / Math.max(size.getWidth(), size.getHeight()));
              decoder.setTargetSize(Math.max(1, Math.round(size.getWidth() * scale)),
                  Math.max(1, Math.round(size.getHeight() * scale)));
            });
      } catch (Exception ignored) {}
      return new RecordingPreview(frame, -1);
    }
    MediaMetadataRetriever retriever = new MediaMetadataRetriever();
    try {
      retriever.setDataSource(c, uri);
      String value = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
      if (value != null) duration = Long.parseLong(value);
      if (mime.startsWith("video/")) {
        // Prefer a frame a little into the clip to avoid a blank opening frame.
        long timeUs = duration > 0 ? Math.min(1000, duration / 2) * 1000L : 0;
        try {
          frame = retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 160);
          if (frame == null) frame = retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 240, 160);
        } catch (Exception ignored) {}
      }
    } catch (Exception ignored) {
    } finally {
      try { retriever.release(); } catch (Exception ignored) {}
    }
    return new RecordingPreview(frame, duration);
  }
}
