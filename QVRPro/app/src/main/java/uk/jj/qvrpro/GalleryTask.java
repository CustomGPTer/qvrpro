// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.app.Fragment;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;
import org.json.*;

/** A retained worker owns application context only; a rotated/locked page never receives old views. */
public final class GalleryTask extends Fragment {
  private boolean running;
  private int completed, total;
  private String verb = "", result;
  private final Handler main = new Handler(Looper.getMainLooper());

  @Override public void onCreate(Bundle state) { super.onCreate(state); setRetainInstance(true); }
  boolean running() { return running; }
  String progress() { return Str.f(R.string.of_keep_qvr_pro_open_until, verb, completed, total); }
  String takeResult() { String text = result; result = null; return text; }

  private void notifyPage() {
    if (getActivity() instanceof GalleryActivity) ((GalleryActivity) getActivity()).taskChanged();
  }

  void start(String action, JSONArray recordings, Uri destination) {
    if (running || recordings.length() == 0) return;
    final Context context = getActivity().getApplicationContext();
    final String snapshot = recordings.toString();
    final Security.Session session = Security.session(context);
    running = true;
    completed = 0;
    total = recordings.length();
    verb = action.equals("delete") ? Str.t(R.string.deleting) : Str.t(R.string.exporting);
    result = null;
    notifyPage();
    new Thread(() -> {
      int successes = 0, failures = 0;
      StringBuilder errors = new StringBuilder();
      try {
        JSONArray items = new JSONArray(snapshot);
        Set<String> names = action.equals("export") && session.valid() ? names(context, destination) : new HashSet<>();
        for (int n = 0; n < items.length(); n++) {
          JSONObject item = items.getJSONObject(n);
          String name = item.optString("name", Str.t(R.string.recording_2));
          try {
            if (!action.equals("single")) session.require();
            Uri source = Uri.parse(item.getString("uri"));
            if (action.equals("delete")) MediaFiles.deleteRecording(context, source);
            else if (action.equals("single")) MediaExport.copyRecording(context, source, destination, session);
            else {
              Uri parent = DocumentsContract.buildDocumentUriUsingTree(destination, DocumentsContract.getTreeDocumentId(destination));
              Uri target = DocumentsContract.createDocument(context.getContentResolver(), parent,
                  item.getString("mime"), RecordingListPolicy.uniqueName(name, names));
              if (target == null) throw new IOException(Str.t(R.string.the_selected_folder_did_not_create));
              if (target.equals(source)) throw new IOException(Str.t(R.string.destination_returned_the_original_file_export));
              MediaExport.copyRecording(context, source, target, session);
            }
            successes++;
          } catch (Exception e) {
            failures++;
            if (!session.valid()) {
              failures += items.length() - n - 1;
              errors.append(Str.t(R.string.qvr_pro_locked_the_remaining_items));
              if (e.getMessage() != null) errors.append("\n").append(e.getMessage());
              break;
            }
            if (failures <= 8) errors.append("\n").append(name).append(": ").append(e.getMessage());
          }
          final int done = n + 1;
          main.post(() -> { completed = done; notifyPage(); });
        }
      } catch (Exception e) {
        failures = total - successes;
        errors.append("\n").append(e.getMessage());
      }
      if (action.equals("delete")) FolderAccess.pruneLater(context);
      String summary = Str.f(R.string.of, successes, total, (action.equals("delete") ? Str.t(R.string.recordings_deleted) : Str.t(R.string.recordings_exported_originals_remain_in_qvr_2)));
      if (failures > 0) summary += Str.f(R.string.failed_failed_originals_were_retained, failures, errors);
      final String message = summary;
      main.post(() -> { running = false; result = message; notifyPage(); });
    }, "QVRPro-RecordingBatch").start();
  }

  private static Set<String> names(Context c, Uri tree) throws Exception {
    Set<String> names = new HashSet<>();
    Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
    try (Cursor cursor = c.getContentResolver().query(children,
        new String[] {DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
      if (cursor == null) throw new IOException(Str.t(R.string.cannot_read_the_selected_folder));
      while (cursor.moveToNext()) names.add(cursor.getString(0));
    }
    return names;
  }

}
