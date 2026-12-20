// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.app.Application;
import android.content.*;
import android.content.res.Configuration;
import android.hardware.camera2.*;
import java.util.*;

/** Persisted user preferences. Capture takes a snapshot, never a live reference. */
public final class AppSettings extends Application {
  private static long settingsVisit = System.nanoTime();

  public static long settingsVisit() {
    return settingsVisit;
  }

  public static void leaveForHome() {
    settingsVisit++;
  }

  public static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences("qvr", 0);
  }

  @Override
  protected void attachBaseContext(Context base) {
    super.attachBaseContext(base);
    Str.init(this);
  }

  @Override
  public void onCreate() {
    super.onCreate();
    initialise(this);
    registerActivityLifecycleCallbacks(new LanguageWatch());
    IconStore.refreshPinned(this);
    Security.register(this);
    Security.warmUp(this);
    FolderAccess.pruneLater(this);
    retireReminders();
    // Android 15+ isolates this app’s implicit DND rule. On legacy Android a new process
    // cannot tell whether the global filter still belongs to the old recording session.
    if (prefs(this).getBoolean("dnd_owned", false)) {
      try {
        android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
        if (android.os.Build.VERSION.SDK_INT >= 35 && manager.isNotificationPolicyAccessGranted())
          manager.setInterruptionFilter(android.app.NotificationManager.INTERRUPTION_FILTER_ALL);
      } catch (RuntimeException ignored) {
      } finally { prefs(this).edit().remove("dnd_owned").apply(); }
    }
  }

  public static void initialise(Context c) {
    SharedPreferences p = prefs(c);
    if (p.getInt("settings_schema", 0) >= 1) return;
    p.edit()
        .putString("resolution", "1920x1080").putInt("fps", 30)
        .putString("encoder", "h264").putBoolean("audio", true)
        .putBoolean("complete_notice", false).putBoolean("show_timer", true)
        .putBoolean("stabilize", false).putBoolean("hide_system", true)
        .putBoolean("size_on", true).putInt("clip_mb", 300)
        .putBoolean("repeat", true).putInt("repeat_count", 0)
        .putString("theme", "dark").putInt("settings_schema", 1).apply();
  }

  public static boolean dark(Context c) {
    String value = prefs(c).getString("theme", "system");
    return value.equals("dark")
        || (value.equals("system")
            && (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES);
  }

  public static int seconds(Context c) {
    SharedPreferences p = prefs(c);
    if (p.getBoolean("time_on", false)) return Math.max(1, p.getInt("clip_seconds", 600));
    return 0;
  }

  /** Reminders were removed in 1.0.1: cancel any alarm an earlier version left and its channel. */
  private void retireReminders() {
    if (prefs(this).getBoolean("reminders_retired", false)) return;
    try {
      Intent old = new Intent().setComponent(new ComponentName(this, "uk.jj.qvrpro.ReminderReceiver"));
      android.app.PendingIntent pending =
          android.app.PendingIntent.getBroadcast(
              this,
              51,
              old,
              android.app.PendingIntent.FLAG_NO_CREATE | android.app.PendingIntent.FLAG_IMMUTABLE);
      if (pending != null) {
        getSystemService(android.app.AlarmManager.class).cancel(pending);
        pending.cancel();
      }
      getSystemService(android.app.NotificationManager.class).deleteNotificationChannel("reminders");
    } catch (Exception ignored) {
    }
    prefs(this).edit().putBoolean("reminders_retired", true).apply();
  }

  public static Intent capture(Context c, String preset) throws Exception {
    initialise(c);
    SharedPreferences p = prefs(c);
    String api = p.getString("camera_api", "camera2");
    org.json.JSONObject icon = preset == null || preset.equals("main") ? null : IconStore.get(c, preset);
    String action = icon == null ? "main" : icon.optString("type", preset);
    String mode = action.equals("main") ? p.getString("capture_mode", "video") : "video";
    List<CameraCatalog.Entry> cameras = mode.equals("audio") ? Collections.emptyList() : CameraCatalog.list(c, api, true);
    boolean followsMain = icon == null || (!icon.has("camera") && action.equals("current"));
    String requested = followsMain ? p.getString("camera", "") : icon.optString("camera", "");
    boolean explicitSide = action.equals("front") || action.equals("back");
    String side = explicitSide ? action : followsMain ? p.getString("camera_side", "")
        : icon.has("camera_front") ? (icon.optBoolean("camera_front") ? "front" : "back") : "";
    boolean sameApi = followsMain || !icon.has("camera_api") || api.equals(icon.optString("camera_api"));
    CameraCatalog.Entry chosen = sameApi ? CameraCatalog.find(cameras, requested) : null;
    boolean front = side.equals("front");
    if (chosen != null && !side.isEmpty() && !chosen.matchesSide(front)) chosen = null;
    String selectionNote = "";
    if (chosen == null && !mode.equals("audio")) {
      if (!side.isEmpty()) chosen = CameraCatalog.defaultForSide(cameras, front);
      else if (!cameras.isEmpty() && (requested.isEmpty() || followsMain)) chosen = cameras.get(0);
      if (chosen == null)
        throw new IllegalStateException(side.isEmpty() ? Str.t(R.string.selected_camera_is_unavailable) : Str.f(R.string.no_camera_is_available_2, Str.side(side)));
      if (!requested.isEmpty()) selectionNote = Str.f(R.string.saved_camera_unavailable_using, chosen.label);
    }
    Intent i = new Intent(c, RecordingService.class).setAction(RecordingService.START);
    i.putExtra("mode", mode).putExtra("audio", p.getBoolean("audio", true));
    if (chosen != null) i.putExtra("camera", chosen.id).putExtra("physical", chosen.physical)
        .putExtra("camera_side", chosen.front ? "front" : chosen.rear ? "back" : "");
    if (!selectionNote.isEmpty()) i.putExtra("camera_selection_note", selectionNote);
    int rotation =
        c.getSystemService(android.view.WindowManager.class).getDefaultDisplay().getRotation();
    i.putExtra("rotation", rotation * 90);
    i.putExtra("seconds", seconds(c));
    i.putExtra("max_mb", p.getBoolean("size_on", true) ? p.getInt("clip_mb", 300) : 0);
    i.putExtra("settings", new android.os.Bundle());
    android.os.Bundle b = new android.os.Bundle();
    for (Map.Entry<String, ?> e : p.getAll().entrySet()) {
      Object v = e.getValue();
      // Never copy PIN material, the media index, or shortcut image metadata into intents.
      if (e.getKey().startsWith("pin_")
          || e.getKey().equals("media")
          || e.getKey().startsWith("icon_")
          || e.getKey().startsWith("widget_")
          || e.getKey().equals(IconStore.LAUNCH_KEY)) continue;
      if (v instanceof String) b.putString(e.getKey(), (String) v);
      else if (v instanceof Integer) b.putInt(e.getKey(), (Integer) v);
      else if (v instanceof Boolean) b.putBoolean(e.getKey(), (Boolean) v);
      else if (v instanceof Float) b.putFloat(e.getKey(), (Float) v);
    }
    i.putExtra("settings", b);
    return i;
  }

  public static String duration(int n) {
    return Str.f(R.string.minutes_seconds, n / 60, n % 60);
  }

  /** Notices a language change (in the app, Android's App languages or the phone) as a screen opens. */
  private final class LanguageWatch implements ActivityLifecycleCallbacks {
    @Override
    public void onActivityPreCreated(android.app.Activity a, android.os.Bundle b) {
      Str.recheck();
      try {
        String now = Str.current();
        SharedPreferences p = prefs(AppSettings.this);
        if (!now.equals(p.getString("labels_language", ""))) {
          p.edit().putString("labels_language", now).apply();
          IconStore.languageChanged(AppSettings.this);
        }
      } catch (Exception ignored) {
      }
    }

    @Override public void onActivityCreated(android.app.Activity a, android.os.Bundle b) {}
    @Override public void onActivityStarted(android.app.Activity a) {}
    @Override public void onActivityResumed(android.app.Activity a) {}
    @Override public void onActivityPaused(android.app.Activity a) {}
    @Override public void onActivityStopped(android.app.Activity a) {}
    @Override public void onActivitySaveInstanceState(android.app.Activity a, android.os.Bundle b) {}
    @Override public void onActivityDestroyed(android.app.Activity a) {}
  }
}
