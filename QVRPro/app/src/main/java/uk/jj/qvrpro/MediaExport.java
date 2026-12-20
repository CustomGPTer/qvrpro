// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.io.InputStream;

/** Writes a newly created document and rolls it back if the authorised transfer fails. */
final class MediaExport {
  private MediaExport() {}

  static void copyRecording(Context c, Uri source, Uri target, Security.Session session) throws IOException {
    if (target != null && (source.equals(target) || sameDocument(c, source, target)))
      throw new IOException(Str.t(R.string.choose_a_different_destination_from_the));
    copyNew(c, target, session, () -> c.getContentResolver().openInputStream(source));
  }

  private static boolean sameDocument(Context c, Uri source, Uri target) {
    return source.getAuthority() != null && source.getAuthority().equals(target.getAuthority())
        && DocumentsContract.isDocumentUri(c, source) && DocumentsContract.isDocumentUri(c, target)
        && DocumentsContract.getDocumentId(source).equals(DocumentsContract.getDocumentId(target));
  }

  static void copyNew(Context c, Uri target, Security.Session session, RecordingListPolicy.StreamOpener<InputStream> source) throws IOException {
    if (target == null || !ContentResolver.SCHEME_CONTENT.equals(target.getScheme()))
      throw new IOException(Str.t(R.string.choose_a_document_destination));
    ContentResolver resolver = c.getContentResolver();
    RecordingListPolicy.exportNew(session::require, source,
        () -> resolver.openOutputStream(target, "w"), () -> removeFailedDocument(resolver, target));
  }

  static void discardNew(Context c, Uri target) throws IOException {
    try { removeFailedDocument(c.getContentResolver(), target); }
    catch (Exception e) {
      throw new IOException(Str.t(R.string.the_destination_refused_cleanup_an_export), e);
    }
  }

  private static void removeFailedDocument(ContentResolver resolver, Uri target) throws IOException {
    if (!DocumentsContract.deleteDocument(resolver, target)) throw new IOException(Str.t(R.string.could_not_remove_the_failed_export));
  }
}
