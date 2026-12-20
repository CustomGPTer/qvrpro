// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.app.AlertDialog;

/** Protected content is inflated only after the app-wide security check. */
public abstract class ProtectedActivity extends UiActivity {
  private AlertDialog gate;
  private boolean resumed;
  protected abstract void render();
  protected void applyPendingResult() {}

  protected final boolean activeSession(Security.Session session) {
    return resumed && !isFinishing() && !isDestroyed() && session.valid();
  }

  protected final void pendingResultReady() {
    if (resumed) refreshProtection();
  }

  private void renderUnlocked() {
    render();
    if (resumed && mayDisplay() && !isFinishing() && !isDestroyed()) applyPendingResult();
  }

  protected boolean mayDisplay() { return Security.canRead(this); }

  @Override public void onResume() {
    super.onResume();
    resumed = true;
    refreshProtection();
  }

  protected final void refreshProtection() {
    if (isFinishing() || isDestroyed()) return;
    applyCapturePrivacy();
    if (mayDisplay()) {
      if (gate != null) gate.dismiss();
      gate = null;
      renderUnlocked();
      return;
    }
    page(Str.t(R.string.qvr_pro_locked), true);
    note(Str.t(R.string.unlock_to_access_settings_and_recordings));
    if (gate != null && gate.isShowing()) return;
    gate = Security.unlock(this, () -> {
      gate = null;
      renderUnlocked();
    });
    gate.setOnCancelListener(d -> finish());
  }

  @Override protected void onPause() { resumed = false; super.onPause(); }

  @Override public void onStop() {
    super.onStop();
    if (gate != null) {
      gate.setOnCancelListener(null);
      gate.dismiss();
      gate = null;
    }
    if (Security.enabled(this)) page(Str.t(R.string.qvr_pro_locked), true);
  }
}
