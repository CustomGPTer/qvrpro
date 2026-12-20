// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.AtomicFile;
import android.view.WindowManager;
import android.widget.*;
import java.io.*;
import java.util.concurrent.Callable;
import org.json.*;

public final class SmokeInstrumentation extends Instrumentation {
  private Context c;
  private MainActivity activity;
  private int checked;
  private boolean lockedOnly;
  private final StringBuilder output = new StringBuilder();

  @Override public void onCreate(Bundle arguments) {
    super.onCreate(arguments);
    lockedOnly = "true".equals(arguments.getString("locked_only"));
    start();
  }

  private void check(String label, boolean condition) {
    if (!condition) throw new AssertionError(label + " · status: " + RecordingService.status);
    checked++;
    output.append("PASS ").append(label).append('\n');
    Bundle status = new Bundle();
    status.putString("stream", "PASS " + label + "\n");
    sendStatus(0, status);
  }

  private void waitUntil(String label, int seconds, Callable<Boolean> condition) throws Exception {
    long deadline = SystemClock.elapsedRealtime() + seconds * 1000L;
    while (SystemClock.elapsedRealtime() < deadline) {
      if (condition.call()) { check(label, true); return; }
      SystemClock.sleep(120);
    }
    check(label, condition.call());
  }

  private void control(String action, String preset) {
    runOnMainSync(() -> c.startForegroundService(new Intent(c, RecordingService.class)
        .setAction(action).putExtra("preset", preset)));
  }

  private void quick(String preset) {
    JSONObject icon = IconStore.get(c, preset);
    runOnMainSync(() -> c.startActivity(IconStore.launch(c, icon).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
  }

  private JSONObject newest() throws Exception {
    JSONArray rows = MediaFiles.index(c);
    return rows.getJSONObject(rows.length() - 1);
  }

  private long duration(JSONObject clip) throws Exception {
    MediaMetadataRetriever metadata = new MediaMetadataRetriever();
    try {
      metadata.setDataSource(c, Uri.parse(clip.getString("uri")));
      return Long.parseLong(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
    } finally { metadata.release(); }
  }

  private void capture(boolean fast) throws Exception {
    SharedPreferences p = AppSettings.prefs(c);
    int before = MediaFiles.index(c).length();
    p.edit().putBoolean("repeat", true).putBoolean("fast_repeat", fast)
        .putBoolean("time_on", true).putInt("clip_seconds", 3)
        .putInt("repeat_count", 2).apply();
    control(RecordingService.TOGGLE, "back");
    waitUntil((fast ? "Fast" : "Standard") + " repeat capture started", 45,
        () -> RecordingService.recording);
    waitUntil((fast ? "Fast" : "Standard") + " repeat finished two clips", 70,
        () -> !RecordingService.busy && MediaFiles.index(c).length() == before + 2);
    JSONArray rows = MediaFiles.index(c);
    JSONObject first = rows.getJSONObject(before);
    JSONObject second = rows.getJSONObject(before + 1);
    check("Repeat names and playable durations",
        first.optString("name").contains("_00001") && second.optString("name").contains("_00002")
            && duration(first) > 0 && duration(second) > 0);
  }

  @Override public void onStart() {
    c = getTargetContext();
    int result = Activity.RESULT_OK;
    try {
      MainActivity.openingOff = true;
      activity = (MainActivity) startActivitySync(new Intent(c, MainActivity.class)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      SharedPreferences p = AppSettings.prefs(c);
      check("QVR Pro defaults and notification permission independence",
          (lockedOnly || p.getString("resolution", "").equals("1920x1080") && !p.getBoolean("fast_repeat", false))
              && !Security.enabled(c) && c.checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                  != PackageManager.PERMISSION_GRANTED);
      check("Storage guard distinguishes available storage and impossible reserve",
          MediaFiles.canContinue(c, null, 0) && !MediaFiles.canContinue(c, null, 64L * 1024 * 1024 * 1024));
      Activity gallery = startActivitySync(new Intent(c, GalleryActivity.class)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      check("Recordings window is secure without an app password",
          (gallery.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
      runOnMainSync(gallery::finish);
      waitForIdleSync();
      p.edit().putString("resolution", "640x480").putString("camera_api", "camera2")
          .putString("capture_mode", "video").putBoolean("repeat", false)
          .putBoolean("time_on", false).putBoolean("size_on", false)
          .putBoolean("audio", false).putBoolean("hide_system", true).commit();
      char[] password = "test-run-password".toCharArray();
      VaultKeys.setPassword(c, VaultKeys.privateKey(c, null), password);
      Security.lock(c);
      if (!lockedOnly) rejectWrongPassword();
      check("App protected while quick recording stays available", Security.enabled(c) && !Security.canRead(c));
      Security.Session unauthorisedWork = Security.session(c);
      long handoffs = RecordingService.startRequestsHandled;
      runOnMainSync(() -> c.startActivity(new Intent(c, QuickStartActivity.class)
          .putExtra("setup_only", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)));
      SystemClock.sleep(900);
      check("Launcher entry ignores launches without a trusted key",
          !RecordingService.busy && RecordingService.startRequestsHandled == handoffs);
      int initial = MediaFiles.index(c).length();
      quick("back");
      waitUntil("Trusted launcher icon starts video while app is locked", 55, () -> RecordingService.recording);
      control(RecordingService.TOGGLE, "front");
      SystemClock.sleep(900);
      check("Different shortcut leaves the active session recording", RecordingService.recording);
      control(RecordingService.PAUSE, "back");
      waitUntil("Pause succeeds while locked", 8, () -> RecordingService.paused);
      control(RecordingService.PAUSE, "back");
      waitUntil("Resume succeeds while locked", 8, () -> RecordingService.recording && !RecordingService.paused);
      SystemClock.sleep(900);
      quick("back");
      waitUntil("Same launcher icon stops and saves while locked", 60,
          () -> !RecordingService.busy && MediaFiles.index(c).length() == initial + 1);
      JSONObject saved = newest();
      Uri uri = Uri.parse(saved.getString("uri"));
      File sealed = RecordingProvider.file(c, uri);
      check("Private clip written in authenticated encrypted format", EncryptedClip.size(sealed) > 4096);
      try (InputStream ignored = c.getContentResolver().openInputStream(uri)) {
        throw new AssertionError("A locked provider exposed private media");
      } catch (FileNotFoundException expected) {
        check("Locked provider denies playback", true);
      }
      check("Recovery requires an unlocked QVR Pro session", MediaFiles.recover(c).contains("Unlock QVR Pro"));
      if (lockedOnly) rejectWrongPassword();
      runOnMainSync(() -> {
        AlertDialog unlock = Security.unlock(activity, () -> {});
        EditText field = firstEdit(unlock.getWindow().getDecorView());
        field.setText(new String(password));
        unlock.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      });
      waitUntil("Password dialog unlocks protected playback", 180, () -> Security.canRead(c));
      check("Work created while locked remains unauthorised after unlock", !unauthorisedWork.valid());
      check("Saved video plays through the seekable Android provider", duration(saved) > 0);
      byte[] raw;
      try (InputStream input = c.getContentResolver().openInputStream(uri);
           ByteArrayOutputStream copy = new ByteArrayOutputStream()) {
        RecordingListPolicy.copy(input, copy);
        raw = copy.toByteArray();
      }
      check("Export exposes standard MP4 bytes", raw[4] == 'f' && raw[5] == 't' && raw[6] == 'y' && raw[7] == 'p');
      Uri share = RecordingProvider.share(c, uri);
      try (InputStream input = c.getContentResolver().openInputStream(share)) {
        check("Temporary share reads the authorised clip", input != null && input.read() == (raw[0] & 255));
      }
      check("Explicit revocation removes the share while QVR Pro remains unlocked",
          RecordingProvider.revokeShares(c, uri) == 1 && Security.canRead(c));
      try (InputStream denied = c.getContentResolver().openInputStream(share)) {
        throw new AssertionError("A revoked share still exposed a private clip");
      } catch (FileNotFoundException expected) {
        check("Revoked share cannot open a new stream", true);
      }
      check("Revoked share returns generic MIME and ordinary playback still works",
          "application/octet-stream".equals(c.getContentResolver().getType(share)) && duration(saved) > 0);
      try (android.database.Cursor cursor = c.getContentResolver().query(share, null, null, null, null)) {
        check("Revoked share returns no display name or size", cursor != null && !cursor.moveToFirst());
      }
      verifyPendingSharedSave(raw);
      if (lockedOnly) {
        Bundle report = new Bundle();
        report.putString("stream", "\n" + checked + " runtime assertions passed.\n" + output);
        finish(Activity.RESULT_OK, report);
        return;
      }
      MediaFiles staged = MediaFiles.create(c, "video");
      try (FileOutputStream stream = new FileOutputStream(staged.file)) { stream.write(raw); }
      check("Recovery publishes an interrupted but complete staged clip",
          MediaFiles.recover(c).startsWith("1 recording(s) recovered") && duration(newest()) > 0);
      capture(false);
      capture(true);
      int count = MediaFiles.index(c).length();
      p.edit().putString("capture_mode", "audio").putBoolean("repeat", false)
          .putBoolean("time_on", false).commit();
      control(RecordingService.TOGGLE, "main");
      waitUntil("Audio-only capture starts", 40, () -> RecordingService.recording);
      SystemClock.sleep(1400);
      control(RecordingService.STOP, "main");
      waitUntil("Audio-only capture saves", 50, () -> !RecordingService.busy && MediaFiles.index(c).length() == count + 1);
      check("Saved audio has positive playback duration", duration(newest()) > 0);
    } catch (Throwable failure) {
      result = Activity.RESULT_CANCELED;
      output.append("FAIL ").append(android.util.Log.getStackTraceString(failure)).append('\n');
    }
    Bundle report = new Bundle();
    report.putString("stream", "\n" + checked + " runtime assertions passed.\n" + output);
    finish(result, report);
  }

  private void verifyPendingSharedSave(byte[] raw) throws Exception {
    MediaFiles.changePassword(c, Security.readKey(c), null);
    Security.lock(c);
    check("Shared capture can be selected with the password off", MediaFiles.applyPrivateSetting(c, false));
    MediaFiles staged = MediaFiles.create(c, "video");
    try (FileOutputStream stream = new FileOutputStream(staged.file)) { stream.write(raw); }
    ContentValues values = new ContentValues();
    values.put(MediaStore.MediaColumns.DISPLAY_NAME, "QVR security test.mp4");
    values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
    values.put(MediaStore.MediaColumns.RELATIVE_PATH, "DCIM/QVR Pro");
    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
    ContentResolver resolver = c.getContentResolver();
    Uri pending = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
    if (pending == null) throw new IOException("MediaStore did not create the test destination");
    try {
      try (OutputStream out = resolver.openOutputStream(pending)) { out.write(raw); }
      AtomicFile journal = new AtomicFile(staged.journal);
      java.nio.charset.Charset utf8 = java.nio.charset.StandardCharsets.UTF_8;
      JSONObject data = new JSONObject(new String(journal.readFully(), utf8));
      data.put("pending", pending.toString()).put("copied", pending.toString());
      FileOutputStream write = journal.startWrite();
      try {
        write.write(data.toString().getBytes(utf8));
        journal.finishWrite(write);
      } catch (IOException e) {
        journal.failWrite(write);
        throw e;
      }
      check("Private output enables while an earlier shared copy is pending",
          MediaFiles.applyPrivateSetting(c, true));
      String recovery = MediaFiles.recover(c);
      JSONObject recovered = newest();
      check("Recovery rolls back the pending shared copy and publishes a readable encrypted original",
          recovery.startsWith("1 recording(s) recovered") && !staged.file.exists()
              && MediaFiles.presence(c, pending) == MediaFiles.Presence.MISSING
              && RecordingProvider.owns(Uri.parse(recovered.getString("uri"))) && duration(recovered) > 0);
    } finally {
      if (MediaFiles.presence(c, pending) == MediaFiles.Presence.PRESENT)
        resolver.delete(pending, null, null);
    }
  }

  private void rejectWrongPassword() throws Exception {
    try {
      VaultKeys.privateKey(c, "wrong-test-password".toCharArray());
      throw new AssertionError("Wrong password unlocked the private recording key");
    } catch (javax.crypto.AEADBadTagException expected) {
      check("Wrong password is rejected by encrypted key", true);
    }
  }

  private EditText firstEdit(android.view.View view) {
    if (view instanceof EditText) return (EditText) view;
    if (view instanceof android.view.ViewGroup) {
      android.view.ViewGroup group = (android.view.ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) {
        EditText child = firstEdit(group.getChildAt(i));
        if (child != null) return child;
      }
    }
    return null;
  }
}
