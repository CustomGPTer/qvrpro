// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.content.*;
import android.content.pm.PackageManager;
import android.database.*;
import android.net.Uri;
import android.os.*;
import android.os.storage.StorageManager;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.*;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.SecretKey;
import org.json.*;

public final class RecordingProvider extends ContentProvider {
  public static final String AUTHORITY = "uk.jj.qvrpro.recordings";
  private static final String GENERIC_TYPE = "application/octet-stream";
  private static final long SHARE_MS = 10 * 60 * 1000L;
  private static final ConcurrentHashMap<String, Share> SHARES = new ConcurrentHashMap<>();
  private static final Handler EXPIRY = new Handler(Looper.getMainLooper());
  private Handler reads;

  private static final class Share {
    final Uri uri;
    final SecretKey key;
    final long expires = SystemClock.elapsedRealtime() + SHARE_MS;
    Share(Uri uri, SecretKey key) {
      this.uri = uri;
      this.key = key;
    }
  }

  @Override public boolean onCreate() {
    HandlerThread worker = new HandlerThread("QVRPro-PrivateReads");
    worker.start();
    reads = new Handler(worker.getLooper());
    return true;
  }

  public static File root(Context c) { return new File(c.getFilesDir(), "recordings"); }

  public static Uri uri(Context c, File f) throws IOException {
    if (!root(c).getCanonicalFile().equals(f.getCanonicalFile().getParentFile()))
      throw new IOException("File is outside private recording storage");
    return new Uri.Builder().scheme("content").authority(AUTHORITY)
        .appendPath("private").appendPath(f.getName()).build();
  }

  public static boolean owns(Uri uri) {
    return uri != null && AUTHORITY.equals(uri.getAuthority());
  }

  public static File file(Context c, Uri uri) throws IOException {
    if (!owns(uri) || uri.getPathSegments().size() != 2 || !uri.getPathSegments().get(0).equals("private")
        || !uri.getLastPathSegment().matches("[0-9a-f-]{36}\\.qvr"))
      throw new FileNotFoundException("Unknown recording");
    File file = new File(root(c), uri.getLastPathSegment()).getCanonicalFile();
    if (!file.getParentFile().equals(root(c).getCanonicalFile()))
      throw new FileNotFoundException("Unknown recording");
    return file;
  }

  static Uri share(Context c, Uri uri) throws Exception {
    Security.Session session = Security.session(c);
    session.require();
    if (!owns(uri)) return uri;
    SecretKey key = EncryptedClip.shareKey(file(c, uri), Security.readKey(c));
    session.require();
    String nonce = UUID.randomUUID().toString();
    Uri shareUri = uri.buildUpon().clearQuery().appendQueryParameter("share", nonce).build();
    Share share = new Share(shareUri, key);
    SHARES.put(nonce, share);
    Context app = c.getApplicationContext();
    EXPIRY.postDelayed(() -> {
      Share expired = SHARES.get(nonce);
      if (expired != null) revoke(app, nonce, expired);
    }, SHARE_MS);
    return shareUri;
  }

  static int revokeShares(Context c, Uri recording) {
    int removed = 0;
    for (java.util.Map.Entry<String, Share> entry : SHARES.entrySet()) {
      Share share = entry.getValue();
      if ((recording == null || share.uri.getPath().equals(recording.getPath()))
          && revoke(c, entry.getKey(), share)) removed++;
    }
    return removed;
  }

  private static boolean revoke(Context c, String nonce, Share share) {
    if (!SHARES.remove(nonce, share)) return false;
    try { c.revokeUriPermission(share.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
    catch (RuntimeException ignored) { /* The provider denies the removed capability. */ }
    return true;
  }

  private static Share shareFor(Uri uri) {
    String nonce = uri.getQueryParameter("share");
    Share share = nonce == null ? null : SHARES.get(nonce);
    return share != null && share.expires > SystemClock.elapsedRealtime()
        && share.uri.equals(uri) ? share : null;
  }

  private static boolean allowed(Context c, Uri uri, Share share) {
    int uid = Binder.getCallingUid();
    boolean sameApp = uid == android.os.Process.myUid();
    boolean shareUri = uri.getQueryParameterNames().contains("share");
    boolean granted = share != null && (sameApp || c.checkUriPermission(uri, Binder.getCallingPid(),
        uid, Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED);
    return AccessPolicy.providerRead(sameApp, shareUri, share != null, granted, Security.canRead(c));
  }

  private JSONObject item(Uri uri) {
    String canonical = uri.buildUpon().clearQuery().build().toString();
    return MediaFiles.item(getContext(), canonical);
  }

  @Override public String getType(Uri uri) {
    try {
      if (allowed(getContext(), uri, shareFor(uri)) && file(getContext(), uri).isFile())
        return item(uri).optString("mime", GENERIC_TYPE);
    } catch (Exception ignored) {}
    return GENERIC_TYPE;
  }

  @Override public String getTypeAnonymous(Uri uri) { return GENERIC_TYPE; }

  @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    if (!"r".equals(mode)) throw new FileNotFoundException("Private recordings are read-only");
    EncryptedClip.Reader input = null;
    try {
      Context c = getContext();
      Share share = shareFor(uri);
      Security.Session session = Security.session(c);
      if (!allowed(c, uri, share)) throw new FileNotFoundException("Recording access has ended");
      input = new EncryptedClip.Reader(file(c, uri), share == null ? Security.readKey(c) : null,
          share == null ? null : share.key);
      EncryptedClip.Reader reader = input;
      return c.getSystemService(StorageManager.class).openProxyFileDescriptor(
          ParcelFileDescriptor.MODE_READ_ONLY, new ProxyFileDescriptorCallback() {
            private boolean readable() {
              return share == null ? session.valid() : shareFor(uri) == share;
            }
            @Override public long onGetSize() throws ErrnoException {
              if (!readable()) throw new ErrnoException("Recording access has ended", OsConstants.EACCES);
              return reader.length;
            }
            @Override public int onRead(long offset, int size, byte[] data) throws ErrnoException {
              if (!readable()) {
                onRelease();
                throw new ErrnoException("Recording access has ended", OsConstants.EACCES);
              }
              int count;
              try { count = reader.read(offset, size, data); }
              catch (Exception e) {
                java.util.Arrays.fill(data, (byte) 0);
                throw new ErrnoException("Read recording", OsConstants.EIO, e);
              }
              if (!readable()) {
                java.util.Arrays.fill(data, (byte) 0);
                onRelease();
                throw new ErrnoException("Recording access has ended", OsConstants.EACCES);
              }
              return count;
            }
            @Override public void onRelease() {
              try { reader.close(); } catch (IOException ignored) {}
            }
          }, reads);
    } catch (Exception e) {
      if (input != null) try { input.close(); } catch (IOException ignored) {}
      throw new FileNotFoundException("Recording is unavailable");
    }
  }

  @Override public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) {
    String[] names = columns == null
        ? new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : columns;
    MatrixCursor result = new MatrixCursor(names);
    try {
      if (!allowed(getContext(), uri, shareFor(uri))) return result;
      File file = file(getContext(), uri);
      JSONObject item = item(uri);
      Object[] row = new Object[names.length];
      for (int i = 0; i < names.length; i++) {
        if (OpenableColumns.DISPLAY_NAME.equals(names[i])) row[i] = item.optString("name", "Recording");
        if (OpenableColumns.SIZE.equals(names[i])) row[i] = EncryptedClip.size(file);
      }
      result.addRow(row);
    } catch (Exception ignored) {}
    return result;
  }

  @Override public Uri insert(Uri uri, ContentValues v) { throw new UnsupportedOperationException(); }
  @Override public int update(Uri uri, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }
  @Override public int delete(Uri uri, String s, String[] a) { throw new UnsupportedOperationException(); }
}
