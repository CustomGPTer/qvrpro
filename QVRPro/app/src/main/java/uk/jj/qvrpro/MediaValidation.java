// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.Locale;

/** Bounded sample inspection for completed staging files. */
final class MediaValidation {
  private static final int MAX_SAMPLE_BYTES = 16 * 1024 * 1024;

  static String inspect(File file, String mime, boolean needsAudio) throws IOException {
    if (!file.isFile() || file.length() < 128) throw new IOException(Str.t(R.string.no_complete_recording_data));
    if (mime.equals("image/jpeg")) {
      BitmapFactory.Options options = new BitmapFactory.Options();
      options.inSampleSize = 8;
      Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath(), options);
      if (bitmap == null) throw new IOException(Str.t(R.string.jpeg_could_not_be_decoded));
      bitmap.recycle();
      try (RandomAccessFile input = new RandomAccessFile(file, "r")) {
        input.seek(input.length() - 2);
        if (input.readUnsignedShort() != 0xffd9) throw new IOException(Str.t(R.string.jpeg_end_marker_is_missing));
      }
      options.inJustDecodeBounds = true;
      BitmapFactory.decodeFile(file.getAbsolutePath(), options);
      return Str.f(R.string.jpeg, options.outWidth, options.outHeight);
    }

    MediaExtractor extractor = new MediaExtractor();
    try (FileInputStream input = new FileInputStream(file)) {
      extractor.setDataSource(input.getFD());
      int video = -1, audio = -1;
      for (int i = 0; i < extractor.getTrackCount(); i++) {
        String type = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
        if (type == null) continue;
        if (video < 0 && type.startsWith("video/")) video = i;
        if (audio < 0 && type.startsWith("audio/")) audio = i;
      }
      if (mime.startsWith("video/") && video < 0) throw new IOException(Str.t(R.string.video_track_is_missing));
      if ((mime.startsWith("audio/") || needsAudio) && audio < 0)
        throw new IOException(Str.t(R.string.audio_track_is_missing));
      MediaMetadataRetriever metadata = new MediaMetadataRetriever();
      try {
        metadata.setDataSource(input.getFD());
        int duration = number(metadata, MediaMetadataRetriever.METADATA_KEY_DURATION);
        if (duration <= 0) throw new IOException(Str.t(R.string.media_duration_is_missing));
        StringBuilder details = new StringBuilder();
        if (video >= 0) {
          scan(extractor, video, duration);
          MediaFormat format = extractor.getTrackFormat(video);
          details.append(format.getInteger(MediaFormat.KEY_WIDTH)).append(" × ")
              .append(format.getInteger(MediaFormat.KEY_HEIGHT)).append(" · ")
              .append(number(metadata, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)).append(Str.t(R.string.rotation));
          int frames = number(metadata, MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT);
          if (frames > 0) details.append(String.format(Locale.UK, Str.t(R.string.t_2f_fps_average), frames * 1000d / duration));
          details.append(" · ").append(format.getString(MediaFormat.KEY_MIME)).append('\n');
        }
        if (audio >= 0) {
          scan(extractor, audio, duration);
          MediaFormat format = extractor.getTrackFormat(audio);
          details.append(format.getString(MediaFormat.KEY_MIME)).append(" · ")
              .append(format.getInteger(MediaFormat.KEY_SAMPLE_RATE)).append(" Hz · ")
              .append(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)).append(Str.t(R.string.channel_s));
        } else details.append(Str.t(R.string.no_audio_track));
        return details.append(String.format(Locale.UK, "%.3f s", duration / 1000d)).toString();
      } finally { metadata.release(); }
    } catch (RuntimeException e) {
      throw new IOException(Str.t(R.string.android_could_not_inspect_the_saved), e);
    } finally { extractor.release(); }
  }

  private static int number(MediaMetadataRetriever metadata, int key) {
    String value = metadata.extractMetadata(key);
    try { return value == null ? 0 : Integer.parseInt(value); }
    catch (NumberFormatException ignored) { return 0; }
  }

  private static void scan(MediaExtractor extractor, int track, long durationMs) throws IOException {
    extractor.selectTrack(track);
    try {
      MediaFormat format = extractor.getTrackFormat(track);
      String mime = format.getString(MediaFormat.KEY_MIME);
      boolean nal = "video/avc".equals(mime) || "video/hevc".equals(mime);
      ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
      long end = durationMs * 1000;
      long latest = Long.MIN_VALUE;
      for (long target : new long[] {0, end / 3, end * 2 / 3, Math.max(0, end - 500_000)}) {
        extractor.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        for (int n = 0; n < 180 && extractor.getSampleTrackIndex() == track; n++) {
          long time = extractor.getSampleTime();
          long length = extractor.getSampleSize();
          if (length <= 0) throw new IOException(Str.f(R.string.empty_or_malformed_sample, mime));
          if (nal && length <= MAX_SAMPLE_BYTES) {
            if (buffer.capacity() < length) buffer = ByteBuffer.allocate((int) length);
            buffer.clear();
            int count = extractor.readSampleData(buffer, 0);
            if (count != length || !hasNal(buffer, count))
              throw new IOException(Str.f(R.string.damaged_packet_near_ms, mime, time / 1000));
          }
          // Negative AAC timestamps can be valid encoder priming. Require later playable data.
          latest = Math.max(latest, time);
          if (!extractor.advance() || (target < end - 500_000 && time > target + 250_000)) break;
        }
      }
      if (latest < 0) throw new IOException(Str.f(R.string.no_playable_samples, mime));
      if (latest < end - Math.max(1_500_000, end / 5))
        throw new IOException(Str.f(R.string.track_ends_before_its_declared_duration, mime));
    } finally { extractor.unselectTrack(track); }
  }

  // Android exposes AVC and HEVC samples with an Annex B prefix.
  private static boolean hasNal(ByteBuffer bytes, int size) {
    if (size < 4 || bytes.get(0) != 0 || bytes.get(1) != 0) return false;
    int start = bytes.get(2) == 1 ? 3 : size > 4 && bytes.get(2) == 0 && bytes.get(3) == 1 ? 4 : -1;
    if (start < 0 || start >= size || (bytes.get(start) & 0x80) != 0) return false;
    for (int i = start + 1; i < size; i++) if (bytes.get(i) != 0) return true;
    return false;
  }
}
