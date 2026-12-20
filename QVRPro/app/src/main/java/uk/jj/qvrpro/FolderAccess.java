// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Retains tree grants only while a destination or recording still refers to the tree. */
final class FolderAccess {
  static final int READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
  private static final ExecutorService MAINTENANCE = Executors.newSingleThreadExecutor();

  private FolderAccess() {}

  static String treeKey(Uri uri) {
    if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
        || !DocumentsContract.isTreeUri(uri)) return "";
    try { return uri.getAuthority() + "\n" + DocumentsContract.getTreeDocumentId(uri); }
    catch (IllegalArgumentException ignored) { return ""; }
  }

  static synchronized void select(Context c, Uri tree, int flags) throws IOException {
    if (treeKey(tree).isEmpty() || (flags & READ_WRITE) != READ_WRITE)
      throw new IOException(Str.t(R.string.choose_a_folder_that_grants_read));
    c.getContentResolver().takePersistableUriPermission(tree, READ_WRITE);
    if (!AppSettings.prefs(c).edit().putString("tree", tree.toString()).commit()) {
      pruneLater(c);
      throw new IOException(Str.t(R.string.could_not_save_the_selected_folder));
    }
    pruneLater(c);
  }

  static synchronized void useGallery(Context c) {
    AppSettings.prefs(c).edit().remove("tree").apply();
    pruneLater(c);
  }

  static synchronized List<UriPermission> grants(Context c) {
    List<UriPermission> trees = new ArrayList<>();
    for (UriPermission grant : c.getContentResolver().getPersistedUriPermissions())
      if (!treeKey(grant.getUri()).isEmpty()) trees.add(grant);
    return trees;
  }

  static String label(Uri target) { return DocumentsContract.getTreeDocumentId(target); }

  static synchronized void revoke(Context c, UriPermission grant) {
    release(c, grant);
    if (treeKey(grant.getUri()).equals(currentKey(c))) useGallery(c);
  }

  private static String currentKey(Context c) {
    return treeKey(Uri.parse(AppSettings.prefs(c).getString("tree", "")));
  }

  private static void release(Context c, UriPermission grant) {
    int flags = (grant.isReadPermission() ? Intent.FLAG_GRANT_READ_URI_PERMISSION : 0)
        | (grant.isWritePermission() ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0);
    if (flags != 0) c.getContentResolver().releasePersistableUriPermission(grant.getUri(), flags);
  }

  static void pruneLater(Context c) {
    Context app = c.getApplicationContext();
    MAINTENANCE.execute(() -> pruneUnused(app));
  }

  private static synchronized void pruneUnused(Context c) {
    if (MediaFiles.fileOperation.get()) return;
    try {
      List<UriPermission> trees = grants(c);
      if (trees.isEmpty()) return;
      Set<String> required = new HashSet<>(MediaFiles.referencedTrees(c));
      required.add(currentKey(c));
      for (UriPermission grant : trees) {
        if (MediaFiles.fileOperation.get()) return;
        if (!required.contains(treeKey(grant.getUri()))) {
          try { release(c, grant); } catch (RuntimeException ignored) { /* Already revoked. */ }
        }
      }
    } catch (Exception ignored) {
      // A damaged journal can still refer to a tree. Keep grants until the references are known.
    }
  }
}
