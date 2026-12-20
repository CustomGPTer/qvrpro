// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;

/** In-app playback keeps private media behind the same access session as the recording list. */
public final class PlaybackActivity extends ProtectedActivity {
  @Override protected boolean privateSurface() { return true; }
  private VideoView video;
  private int position;

  @Override public void onCreate(Bundle state) {
    super.onCreate(state);
    if (state != null) position = state.getInt("position");
  }

  @Override protected void render() {
    Uri uri = getIntent().getData();
    String mime = getIntent().getType();
    page(getIntent().getStringExtra("name"), true);
    if (uri == null || mime == null) return;
    root.removeViewAt(1);
    FrameLayout surface = new FrameLayout(this);
    surface.setBackgroundColor(0xff08111e);
    root.addView(surface, new LinearLayout.LayoutParams(-1, 0, 1));
    if (mime.startsWith("image/")) {
      ImageView image = new ImageView(this);
      image.setScaleType(ImageView.ScaleType.FIT_CENTER);
      surface.addView(image, new FrameLayout.LayoutParams(-1, -1));
      long generation = Security.generation();
      new Thread(() -> {
        try {
          android.graphics.Bitmap decoded = ImageDecoder.decodeBitmap(
              ImageDecoder.createSource(getContentResolver(), uri), (decoder, info, source) -> {
                int maximum = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                decoder.setTargetSampleSize(Math.max(1, (maximum + 2047) / 2048));
              });
          runOnUiThread(() -> {
            if (!isDestroyed() && image.isAttachedToWindow() && Security.generation() == generation
                && mayDisplay()) image.setImageBitmap(decoded);
            else decoded.recycle();
          });
        } catch (Exception e) {
          runOnUiThread(() -> {
            if (!isDestroyed() && image.isAttachedToWindow() && mayDisplay())
              show(Str.t(R.string.photo_unavailable), Str.t(R.string.the_saved_photo_could_not_be));
          });
        }
      }, "QVRPro-Photo").start();
      return;
    }
    VideoView clip = new VideoView(this);
    clip.setSecure(true);
    video = clip;
    surface.addView(clip, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
    MediaController controls = new MediaController(this);
    clip.setMediaController(controls);
    clip.setOnPreparedListener(player -> {
      if (clip != video || !mayDisplay()) return;
      if (position > 0) clip.seekTo(Math.min(position, clip.getDuration()));
      clip.start();
      controls.show(3500);
    });
    clip.setOnErrorListener((player, what, extra) -> {
      if (clip == video && mayDisplay()) show(Str.t(R.string.recording_unavailable), Str.t(R.string.the_saved_recording_could_not_be));
      return true;
    });
    clip.setVideoURI(uri);
  }

  @Override protected void onPause() {
    if (video != null) {
      position = video.getCurrentPosition();
      video.stopPlayback();
      video = null;
    }
    super.onPause();
  }

  @Override protected void onSaveInstanceState(Bundle state) {
    state.putInt("position", video == null ? position : video.getCurrentPosition());
    super.onSaveInstanceState(state);
  }
}
