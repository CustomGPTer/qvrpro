// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Review retained originals inside the same password gate as saved recordings. */
public final class RecoveryActivity extends ProtectedActivity {
  @Override protected boolean privateSurface() { return true; }
  private static final int EXPORT = 91;
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private String exportId;
  private Uri exportDestination;
  private boolean running;
  private String result = "";
  private int visit;

  @Override public void onCreate(Bundle state) {
    super.onCreate(state);
    if (state != null) {
      exportId = state.getString("export_id");
      String uri = state.getString("export_uri");
      if (uri != null) exportDestination = Uri.parse(uri);
    }
  }

  @Override protected void onSaveInstanceState(Bundle state) {
    super.onSaveInstanceState(state);
    state.putString("export_id", exportId);
    if (exportDestination != null) state.putString("export_uri", exportDestination.toString());
  }

  @Override protected void render() {
    int revision = ++visit;
    page(Str.t(R.string.recovery), true);
    if (running) { note(Str.t(R.string.working)); return; }
    if (exportDestination != null && exportId != null) {
      Uri destination = exportDestination;
      String id = exportId;
      exportDestination = null;
      exportId = null;
      run(session -> MediaFiles.recoveryAction(this, id, "export", destination, session));
      return;
    }
    if (!result.isEmpty()) note(result);
    if (MediaFiles.fileOperation.get()) {
      note(Str.t(R.string.wait_for_the_recording_or_save));
      button(Str.t(R.string.refresh), this::render);
      return;
    }
    note(Str.t(R.string.interrupted_recordings_are_kept_here_until));
    button(Str.t(R.string.retry_all_saves), () -> run(session -> MediaFiles.recover(this, session)));
    worker.execute(() -> {
      List<MediaFiles.RecoveryItem> items = MediaFiles.recoveryItems(this);
      runOnUiThread(() -> {
        if (revision != visit || isFinishing() || isDestroyed() || !mayDisplay()) return;
        if (items.isEmpty()) note(Str.t(R.string.there_are_no_retained_recordings));
        for (MediaFiles.RecoveryItem item : items) {
          row("file", item.name, Formatter.formatFileSize(this, item.bytes) + " · " + item.stage
              + (item.error.isEmpty() ? "" : "\n" + item.error), () -> actions(item));
        }
      });
    });
  }

  private void actions(MediaFiles.RecoveryItem item) {
    if (running || !mayDisplay()) return;
    Security.Session session = Security.session(this);
    showProtected(new AlertDialog.Builder(this).setTitle(item.name)
        .setItems(new String[] {Str.t(R.string.retry_save), Str.t(R.string.export_original), Str.t(R.string.delete_staged_original_2), Str.t(R.string.keep_original)}, (d, index) -> {
          if (!activeSession(session)) return;
          if (index == 0) run(authorized -> MediaFiles.recoveryAction(this, item.id, "retry", null, authorized));
          if (index == 1) {
            if (item.bytes == 0) { show(Str.t(R.string.original_unavailable), Str.t(R.string.there_are_no_staged_bytes_to)); return; }
            exportId = item.id;
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, "Unfinished_" + item.name);
            try { startActivityForResult(i, EXPORT); }
            catch (Exception e) { exportId = null; show(Str.t(R.string.export_unavailable), e.getMessage()); }
          }
          if (index == 2) showProtected(new AlertDialog.Builder(this).setTitle(Str.t(R.string.delete_staged_original))
              .setMessage(Str.t(R.string.this_permanently_deletes_the_bytes_retained))
              .setNegativeButton(Str.t(R.string.keep), null).setPositiveButton(Str.t(R.string.delete), (q, w) -> {
                if (activeSession(session)) run(authorized -> MediaFiles.recoveryAction(this, item.id, "delete", null, authorized));
              }).create());
        }).create());
  }

  private interface RecoveryWork { String run(Security.Session session) throws Exception; }

  private void run(RecoveryWork operation) {
    if (running || !mayDisplay()) return;
    running = true;
    Security.Session session = Security.session(this);
    render();
    worker.execute(() -> {
      String message;
      try { message = operation.run(session); }
      catch (Exception e) { message = e.getMessage() == null ? Str.t(R.string.the_operation_could_not_be_completed) : e.getMessage(); }
      String outcome = message;
      runOnUiThread(() -> {
        running = false;
        result = outcome;
        if (!isFinishing() && !isDestroyed() && mayDisplay() && body != null && body.isAttachedToWindow()) render();
      });
    });
  }

  @Override protected void onActivityResult(int request, int code, Intent data) {
    super.onActivityResult(request, code, data);
    if (request != EXPORT) return;
    if (code == RESULT_OK && data != null && data.getData() != null) exportDestination = data.getData();
    else exportId = null;
    pendingResultReady();
  }

  @Override public void onStop() { visit++; super.onStop(); }
  @Override protected void onDestroy() { worker.shutdown(); super.onDestroy(); }
}
