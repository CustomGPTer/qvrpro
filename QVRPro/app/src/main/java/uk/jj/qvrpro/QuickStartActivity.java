// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.widget.Toast;

/**
 * Transparent launcher entry. It never inflates a recorder/control page or requests permissions.
 * Widgets bypass this activity entirely. Explicit permission setup lives in RecordingSetupActivity.
 */
public final class QuickStartActivity extends Activity {
  private final Handler ui = new Handler(Looper.getMainLooper());
  private boolean attempted = false, redirecting = false;
  private final Runnable timeout = () -> {
    if (isFinishing() || isDestroyed()) return;
    Toast.makeText(this, Str.t(R.string.open_qvr_pro_to_check_recording), Toast.LENGTH_LONG).show();
    finish();
  };

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().setWindowAnimations(0);
    if (Build.VERSION.SDK_INT >= 34) {
      overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0);
      overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
    } else overridePendingTransition(0, 0);
    // Only QVR Pro's own icons carry the launch key; ignore launches from any other app.
    if (!IconStore.trusted(this, getIntent())) {
      redirecting = true;
      finish();
    }
  }

  @Override
  public void onResume() {
    super.onResume();
    if (!redirecting && !attempted) {
      attempted = true;
      begin();
    }
  }

  private void begin() {
    String mode =
        "main".equals(getIntent().getStringExtra("preset"))
            ? AppSettings.prefs(this).getString("capture_mode", "video")
            : "video";
    boolean camera =
        mode.equals("audio")
            || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    boolean microphone =
        !(mode.equals("audio")
                || (mode.equals("video") && AppSettings.prefs(this).getBoolean("audio", true)))
            || checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    if (!RecordingService.busy && (!camera || !microphone)) {
      Toast.makeText(this, Str.t(R.string.open_qvr_pro_once_and_allow), Toast.LENGTH_LONG)
          .show();
      finish();
      return;
    }
    try {
      ResultReceiver outcome = new ResultReceiver(ui) {
        @Override protected void onReceiveResult(int code, Bundle data) {
          if (isFinishing() || isDestroyed()) return;
          if (code != 0 && data != null) Toast.makeText(QuickStartActivity.this,
              data.getString("message", Str.t(R.string.could_not_start_recording)), Toast.LENGTH_LONG).show();
          finish();
        }
      };
      startForegroundService(new Intent(this, RecordingService.class)
          .setAction(RecordingService.TOGGLE)
          .putExtra("preset", getIntent().getStringExtra("preset"))
          .putExtra("start_result", outcome));
      ui.postDelayed(timeout, 48_000);

    } catch (Exception e) {
      Toast.makeText(this, RecordingService.attention(), Toast.LENGTH_LONG)
          .show();
      finish();
    }
  }

  @Override
  public void finish() {
    super.finish();
    if (Build.VERSION.SDK_INT >= 34) overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0);
    else overridePendingTransition(0, 0);
  }

  @Override
  public void onDestroy() {
    ui.removeCallbacks(timeout);
    super.onDestroy();
  }
}
