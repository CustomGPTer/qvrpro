// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.util.AtomicFile;
import java.io.*;
import java.text.SimpleDateFormat;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/**
 * Stage -> validate -> copy into a pending MediaStore item -> publish -> remove stage. Incomplete
 * files remain in staging after a crash. Never infer success from file existence.
 */
public final class MediaFiles {
  public static final long RESERVE = 128L * 1024 * 1024;
  private static final java.util.concurrent.locks.ReentrantLock SHARED_OUTPUT =
      new java.util.concurrent.locks.ReentrantLock();
  private static final long WRITE_MARGIN = 24L * 1024 * 1024;
  public final File file, journal;
  public final String name, mime;
  private final Context context;
  private final JSONObject metadata;
  private volatile long writtenBytes;
  private volatile long bytesToSave;
  private volatile boolean localSave;
  private volatile String measured = "";

  String measured() { return measured; }

  void expectSave() {
    localSave = usesLocalSpace();
    bytesToSave = isPrivate() ? EncryptedClip.storedSize(file.length()) : file.length();
  }

  long remainingLocalBytes() {
    if (!localSave) return 0;
    return Math.max(0, bytesToSave - writtenBytes);
  }

  boolean usesLocalSpace() {
    if (isPrivate()) return true;
    String tree = metadata.optString("tree");
    if (tree.isEmpty()) return true;
    try {
      Uri uri = Uri.parse(tree);
      return "com.android.externalstorage.documents".equals(uri.getAuthority())
          && DocumentsContract.getTreeDocumentId(uri).startsWith("primary:");
    } catch (IllegalArgumentException e) { return false; }
  }

  private boolean isPrivate() {
    return AccessPolicy.privateOutput(metadata.optBoolean("private", false), Security.enabled(context),
        AppSettings.prefs(context).getBoolean("hide_system", true));
  }

  static boolean applyPrivateSetting(Context c, boolean enabled) {
    if (!SHARED_OUTPUT.tryLock()) return false;
    try { return AppSettings.prefs(c).edit().putBoolean("hide_system", enabled).commit(); }
    finally { SHARED_OUTPUT.unlock(); }
  }

  static void changePassword(Context c, java.security.PrivateKey key, char[] password) throws Exception {
    if (!SHARED_OUTPUT.tryLock()) throw new IOException(Str.t(R.string.wait_for_the_shared_save_to));
    try {
      VaultKeys.setPassword(c, key, password);
      if (password != null) AppSettings.prefs(c).edit().putBoolean("hide_system", true).apply();
    } finally { SHARED_OUTPUT.unlock(); }
  }

  static String utf8Prefix(String input, int budget) {
    int end = 0, bytes = 0;
    while (end < input.length()) {
      int codePoint = input.codePointAt(end);
      int width = codePoint <= 0x7f ? 1 : codePoint <= 0x7ff ? 2 : codePoint <= 0xffff ? 3 : 4;
      if (bytes + width > budget) break;
      bytes += width;
      end += Character.charCount(codePoint);
    }
    return input.substring(0, end);
  }

  private MediaFiles(Context c, File f, File j, JSONObject m) throws JSONException {
    context = c.getApplicationContext();
    file = f;
    journal = j;
    metadata = m;
    name = m.getString("name");
    mime = m.getString("mime");
  }

  public static File directory(Context c) throws IOException {
    File root = new File(c.getFilesDir(), "staging");
    if (!root.isDirectory() && !root.mkdirs())
      throw new IOException(Str.t(R.string.cannot_create_recording_staging_folder));
    return root;
  }

  public static MediaFiles create(Context c, String mode) throws Exception {
    return create(c, mode, new Bundle(), "");
  }

  public static boolean canContinue(Context c, File active, long savingBytes) throws IOException {
    long scratch = active == null ? 0 : EncryptedClip.storedSize(active.length());
    return new StatFs(directory(c).getAbsolutePath()).getAvailableBytes()
        >= RESERVE + WRITE_MARGIN + scratch + savingBytes;
  }

  public static MediaFiles create(Context c, String mode, Bundle settings, String sequence) throws Exception {
    File root = directory(c);
    if (!canContinue(c, null, 0))
      throw new IOException(Str.t(R.string.free_some_storage_before_recording));
    String extension =
        mode.equals("photo")
            ? "jpg"
            : mode.equals("audio") ? "m4a" : settings.getString("file_extension", "mp4");
    if (!extension.matches("[A-Za-z0-9]{1,10}")) extension = "mp4";
    String mime =
        mode.equals("photo") ? "image/jpeg" : mode.equals("audio") ? "audio/mp4" : "video/mp4";
    String pattern = settings.getString("file_pattern", "yyyy_MM_dd_HH_mm_ss"), date;
    try {
      date = new SimpleDateFormat(pattern, Locale.UK).format(new Date(settings.getLong("session_file_time", System.currentTimeMillis())));
    } catch (Exception e) {
      date = new SimpleDateFormat("yyyy_MM_dd_HH_mm_ss", Locale.UK).format(new Date(settings.getLong("session_file_time", System.currentTimeMillis())));
    }
    String prefix = settings.getString("file_prefix", "");
    String stem =
        (prefix + date).replace('/', '_').replace('\\', '_').replaceAll("\\p{Cntrl}", "_");
    if (stem.isEmpty()) stem = "QVR Pro";
    // Reserve room for a sequence, collision suffix, extension and AtomicFile's journal suffix.
    String suffix = sequence + "_000000." + extension + ".json.new";
    stem = utf8Prefix(stem, 240 - suffix.getBytes(StandardCharsets.UTF_8).length);
    String name = stem + sequence + "." + extension;
    // A short random suffix protects rapid repeats and recordings exported to the same folder.
    if (new File(root, name + ".part").exists() || new File(root, name + ".json").exists()
        || existsInIndex(c, name))
      name = stem + sequence + "_" + UUID.randomUUID().toString().substring(0, 6) + "." + extension;
    File file = new File(root, name + ".part"), journal = new File(root, name + ".json");
    JSONObject m =
        new JSONObject()
            .put("name", name)
            .put("mime", mime)
            .put("tree", settings.getString("tree", ""))
            .put("private", Security.enabled(c) || settings.getBoolean("hide_system", true))
            .put("audio_expected", mode.equals("audio") || mode.equals("video") && settings.getBoolean("audio", false))
            .put("created", System.currentTimeMillis());
    if (!m.optBoolean("private") && !m.optString("tree").isEmpty()) {
      Uri tree = Uri.parse(m.getString("tree"));
      boolean granted = false;
      for (UriPermission permission : c.getContentResolver().getPersistedUriPermissions())
        if (tree.equals(permission.getUri()) && permission.isWritePermission() && permission.isReadPermission()) granted = true;
      if (!granted) throw new IOException(Str.t(R.string.the_selected_folder_needs_permission_again));
    }
    MediaFiles result = new MediaFiles(c, file, journal, m);
    result.writeJournal();
    return result;
  }

  private static boolean existsInIndex(Context c, String name) {
    JSONArray a = index(c);
    for (int n = 0; n < a.length(); n++)
      if (name.equals(a.optJSONObject(n).optString("name"))) return true;
    return false;
  }

  public void discardUnstarted() {
    file.delete();
    journal.delete();
  }

  private void writeJournal() throws IOException {
    android.util.AtomicFile atom = new android.util.AtomicFile(journal);
    FileOutputStream out = atom.startWrite();
    try {
      out.write(metadata.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
      atom.finishWrite(out);
    } catch (IOException e) {
      atom.failWrite(out);
      throw e;
    }
  }

  public boolean valid() {
    try {
      measured = MediaValidation.inspect(file, mime, metadata.optBoolean("audio_expected"));
      return true;
    } catch (IOException e) { return false; }
  }

  public Uri publish() throws Exception {
    expectSave();
    try {
      return publishVerified();
    } catch (Exception failure) {
      try {
        metadata.put("last_error", failure.getMessage() == null ? Str.t(R.string.save_could_not_be_verified) : failure.getMessage());
        writeJournal();
      } catch (Exception ignored) {}
      throw failure;
    }
  }

  private Uri publishVerified() throws Exception {
    String published = metadata.optString("published");
    if (!published.isEmpty()) {
      Uri uri = Uri.parse(published);
      if (presence(context, uri) != Presence.MISSING) {
        if (RecordingProvider.owns(uri)) verifyPrivate(RecordingProvider.file(context, uri));
        else verifyShared(uri);
        return register(uri);
      }
      metadata.remove("published");
      writeJournal();
    }
    if (isPrivate() && !metadata.has("copied") && !metadata.has("pending")) {
      inspectOriginal();
      return publishPrivate();
    }

    // Only shared publication and policy writes share this lock. Private capture stays available.
    SHARED_OUTPUT.lock();
    try {
      String copied = metadata.optString("copied");
      if (isPrivate()) {
        inspectOriginal();
        if (!copied.isEmpty() && !metadata.has("pending")) {
          metadata.put("pending", copied);
          writeJournal();
        }
        clearPending();
        metadata.remove("copied");
        metadata.put("private", true);
        writeJournal();
      } else {
        if (!copied.isEmpty()) {
          Uri uri = Uri.parse(copied);
          if (presence(context, uri) != Presence.MISSING) {
            verifyShared(uri);
            return finishShared(uri);
          }
          metadata.remove("copied");
          metadata.remove("pending");
          writeJournal();
        }
        inspectOriginal();
        clearPending();
        return copyShared();
      }
    } finally { SHARED_OUTPUT.unlock(); }
    return publishPrivate();
  }

  private void inspectOriginal() throws Exception {
    measured = MediaValidation.inspect(file, mime, metadata.optBoolean("audio_expected"));
    metadata.put("measured", measured).put("length", file.length());
  }

  private Uri publishPrivate() throws Exception {
    File folder = RecordingProvider.root(context);
    if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory())
      throw new IOException(Str.t(R.string.cannot_create_private_recording_folder));
    String id = metadata.optString("private_target");
    if (id.isEmpty()) {
      id = UUID.randomUUID() + ".qvr";
      metadata.put("private", true).put("private_target", id);
      writeJournal();
    }
    File target = RecordingProvider.file(context, RecordingProvider.uri(context, new File(folder, id)));
    File temporary = new File(folder, id + ".tmp");
    java.security.PublicKey key = VaultKeys.recordingKey(context);
    if (!target.isFile()) {
      if (new StatFs(folder.getAbsolutePath()).getAvailableBytes() < bytesToSave + WRITE_MARGIN)
        throw new IOException(Str.t(R.string.free_storage_and_use_recover_recordings));
      try {
        EncryptedClip.write(file, temporary, key, written -> writtenBytes = written);
        if (EncryptedClip.size(temporary) != file.length() || !temporary.renameTo(target))
          throw new IOException(Str.t(R.string.encrypted_recording_cannot_be_confirmed));
      } finally { temporary.delete(); }
    } else verifyPrivate(target);
    Uri uri = RecordingProvider.uri(context, target);
    metadata.put("published", uri.toString());
    writeJournal();
    return register(uri);
  }

  private void verifyPrivate(File target) throws Exception {
    VaultKeys.recordingKey(context);
    if (EncryptedClip.size(target) != metadata.optLong("length", file.length()))
      throw new IOException(Str.t(R.string.encrypted_recording_size_does_not_match));
  }

  private boolean usesDocumentTree() { return !metadata.optString("tree").isEmpty(); }

  private Uri newSharedDestination() throws Exception {
    ContentResolver cr = context.getContentResolver();
    if (usesDocumentTree()) {
      Uri tree = Uri.parse(metadata.getString("tree"));
      Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
      return DocumentsContract.createDocument(cr, parent, mime, name);
    }
    Uri collection = mime.startsWith("image/") ? MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        : mime.startsWith("audio/") ? MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        : MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
    ContentValues values = new ContentValues();
    values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
    values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
    values.put(MediaStore.MediaColumns.IS_PENDING, 1);
    values.put(MediaStore.MediaColumns.RELATIVE_PATH, mime.startsWith("audio/") ? "Music/QVR Pro" : "DCIM/QVR Pro");
    return cr.insert(collection, values);
  }

  private Uri copyShared() throws Exception {
    Uri uri = newSharedDestination();
    if (uri == null) throw new IOException(Str.t(R.string.the_destination_did_not_create_a));
    boolean copied = false;
    try {
      metadata.put("pending", uri.toString());
      writeJournal();
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      try (FileInputStream input = new FileInputStream(file);
          ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(uri, "w")) {
        if (fd == null) throw new IOException(Str.t(R.string.cannot_open_destination));
        ensureFree(fd);
        try (FileOutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(fd)) {
          byte[] buffer = new byte[65536];
          int n;
          while ((n = input.read(buffer)) != -1) {
            output.write(buffer, 0, n);
            digest.update(buffer, 0, n);
            writtenBytes += n;
          }
          output.flush();
          try { output.getFD().sync(); } catch (SyncFailedException ignored) {}
        }
      }
      metadata.put("sha256", VaultKeys.encode(digest.digest()));
      verifyShared(uri);
      metadata.put("copied", uri.toString());
      writeJournal();
      copied = true;
      return finishShared(uri);
    } finally {
      if (!copied) try { clearPending(); } catch (Exception ignored) {}
    }
  }

  private void ensureFree(ParcelFileDescriptor fd) throws IOException {
    try {
      FileDescriptor descriptor = fd.getFileDescriptor();
      if (!android.system.OsConstants.S_ISREG(android.system.Os.fstat(descriptor).st_mode)) return;
      android.system.StructStatVfs volume = android.system.Os.fstatvfs(descriptor);
      if (volume.f_frsize > 0 && volume.f_bavail * volume.f_frsize < file.length())
        throw new IOException(Str.t(R.string.the_selected_destination_is_low_on));
    } catch (android.system.ErrnoException ignored) { /* Remote providers may expose only a pipe. */ }
  }

  private void verifyShared(Uri uri) throws Exception {
    MessageDigest actual = MessageDigest.getInstance("SHA-256");
    long size;
    try (InputStream input = context.getContentResolver().openInputStream(uri)) {
      if (input == null) throw new IOException(Str.t(R.string.the_destination_is_unavailable_original_retained));
      size = hash(input, actual);
    }
    long expected = metadata.optLong("length", file.length());
    String digest = metadata.optString("sha256");
    if (digest.isEmpty()) {
      MessageDigest original = MessageDigest.getInstance("SHA-256");
      try (InputStream input = new FileInputStream(file)) { hash(input, original); }
      digest = VaultKeys.encode(original.digest());
      metadata.put("sha256", digest).put("length", expected);
    }
    if (size != expected || !MessageDigest.isEqual(actual.digest(), VaultKeys.decode(digest)))
      throw new IOException(Str.t(R.string.the_destination_does_not_match_the));
  }

  private static long hash(InputStream input, MessageDigest digest) throws IOException {
    long size = 0;
    byte[] buffer = new byte[65536];
    int n;
    while ((n = input.read(buffer)) != -1) { digest.update(buffer, 0, n); size += n; }
    return size;
  }

  private void clearPending() throws Exception {
    String pending = metadata.optString("pending");
    if (pending.isEmpty()) return;
    Uri uri = Uri.parse(pending);
    ContentResolver cr = context.getContentResolver();
    if (presence(context, uri) != Presence.MISSING) {
      boolean deleted = usesDocumentTree() ? DocumentsContract.deleteDocument(cr, uri) : cr.delete(uri, null, null) > 0;
      if (!deleted && presence(context, uri) != Presence.MISSING)
        throw new IOException(Str.t(R.string.the_previous_partial_save_is_unavailable));
    }
    metadata.remove("pending");
    writeJournal();
  }

  private Uri finishShared(Uri uri) throws Exception {
    if (!usesDocumentTree()) {
      ContentResolver cr = context.getContentResolver();
      ContentValues values = new ContentValues();
      values.put(MediaStore.MediaColumns.IS_PENDING, 0);
      if (cr.update(uri, values, null, null) < 1)
        throw new IOException(Str.t(R.string.the_recording_could_not_be_published));
    }
    // MediaStore finalisation changes the entry state. Confirm the final readable bytes too.
    if (!usesDocumentTree()) verifyShared(uri);
    else try (InputStream input = context.getContentResolver().openInputStream(uri)) {
      if (input == null || input.read() == -1) throw new IOException(Str.t(R.string.published_destination_is_inaccessible));
    }
    metadata.put("published", uri.toString());
    metadata.remove("pending");
    metadata.remove("copied");
    writeJournal();
    return register(uri);
  }

  private Uri register(Uri uri) throws Exception {
    addToIndex(context, uri, name, mime, metadata);
    measured = metadata.optString("measured");
    removeStage();
    return uri;
  }

  public static void deleteRecording(Context c, Uri uri) throws Exception {
    // Already deleted elsewhere (for example in the phone's Gallery): just drop it from the list.
    if (!exists(c, uri)) {
      forget(c, uri.toString());
      return;
    }
    boolean deleted;
    try {
      deleted =
          RecordingProvider.owns(uri)
              ? RecordingProvider.file(c, uri).delete()
              : DocumentsContract.isDocumentUri(c, uri)
                  ? DocumentsContract.deleteDocument(c.getContentResolver(), uri)
                  : c.getContentResolver().delete(uri, null, null) > 0;
    } catch (FileNotFoundException e) {
      deleted = false;
    }
    if (!deleted && exists(c, uri))
      throw new IOException(Str.t(R.string.the_destination_refused_deletion));
    if (RecordingProvider.owns(uri)) RecordingProvider.revokeShares(c, uri);
    forget(c, uri.toString());
  }

  enum Presence { PRESENT, MISSING, INACCESSIBLE }

  static Presence presence(Context c, Uri uri) {
    try {
      if (RecordingProvider.owns(uri)) return RecordingProvider.file(c, uri).isFile() ? Presence.PRESENT : Presence.MISSING;
      boolean document = DocumentsContract.isDocumentUri(c, uri);
      String column = document ? DocumentsContract.Document.COLUMN_DOCUMENT_ID : MediaStore.MediaColumns._ID;
      try (android.database.Cursor cursor = c.getContentResolver().query(uri,
          new String[] {column}, null, null, null)) {
        if (cursor == null) return Presence.INACCESSIBLE;
        if (cursor.moveToFirst()) return Presence.PRESENT;
        // A missing SAF row can also mean the selected volume is detached.
        return document ? Presence.INACCESSIBLE : Presence.MISSING;
      }
    } catch (Exception e) { return Presence.INACCESSIBLE; }
  }

  public static boolean exists(Context c, Uri uri) { return presence(c, uri) != Presence.MISSING; }

  public static int pruneMissing(Context c) {
    Map<String, String> missing = new HashMap<>();
    JSONArray snapshot = index(c);
    for (int i = 0; i < snapshot.length(); i++) {
      JSONObject row = snapshot.optJSONObject(i);
      if (row != null && row.has("uri") && presence(c, Uri.parse(row.optString("uri"))) == Presence.MISSING)
        missing.put(row.optString("uri"), row.toString());
    }
    if (missing.isEmpty()) return 0;
    synchronized (MediaFiles.class) {
      JSONArray current = index(c), remaining = new JSONArray();
      int removed = 0;
      for (int i = 0; i < current.length(); i++) {
        JSONObject row = current.optJSONObject(i);
        if (row != null && row.toString().equals(missing.get(row.optString("uri")))) removed++;
        else remaining.put(row);
      }
      return removed > 0 && AppSettings.prefs(c).edit().putString("media", remaining.toString()).commit()
          ? removed : 0;
    }
  }

  private static String indexedJson;
  private static Map<String, JSONObject> indexedRows = Collections.emptyMap();

  static synchronized JSONObject item(Context context, String uri) {
    String serialized = AppSettings.prefs(context).getString("media", "[]");
    if (!serialized.equals(indexedJson)) {
      Map<String, JSONObject> rows = new HashMap<>();
      try {
        JSONArray data = new JSONArray(serialized);
        for (int i = 0; i < data.length(); i++) {
          JSONObject row = data.optJSONObject(i);
          if (row != null) rows.put(row.optString("uri"), row);
        }
      } catch (JSONException ignored) {}
      indexedRows = rows;
      indexedJson = serialized;
    }
    JSONObject row = indexedRows.get(uri);
    return row == null ? new JSONObject() : row;
  }

  private void removeStage() {
    file.delete();
    journal.delete();
  }

  public void discardIfEmpty() {
    if (!file.exists() || file.length() == 0) removeStage();
  }

  public static synchronized JSONArray index(Context c) {
    try {
      return new JSONArray(c.getSharedPreferences("qvr", 0).getString("media", "[]"));
    } catch (JSONException e) {
      return new JSONArray();
    }
  }

  private static synchronized void addToIndex(
      Context c, Uri uri, String name, String mime, JSONObject meta)
      throws JSONException, IOException {
    JSONArray data = index(c);
    for (int i = 0; i < data.length(); i++)
      if (data.getJSONObject(i).getString("uri").equals(uri.toString())) return;
    data.put(
        new JSONObject()
            .put("uri", uri.toString())
            .put("name", name)
            .put("mime", mime)
            .put("private", meta.optBoolean("private", false))
            .put("measured", meta.optString("measured"))
            .put("created", meta.optLong("created", System.currentTimeMillis())));
    if (!c.getSharedPreferences("qvr", 0).edit().putString("media", data.toString()).commit())
      throw new IOException(Str.t(R.string.media_saved_but_its_library_index));
  }

  public static synchronized void forget(Context c, String uri) throws JSONException {
    JSONArray src = index(c), dst = new JSONArray();
    for (int i = 0; i < src.length(); i++) {
      JSONObject o = src.getJSONObject(i);
      if (!o.getString("uri").equals(uri)) dst.put(o);
    }
    c.getSharedPreferences("qvr", 0).edit().putString("media", dst.toString()).apply();
  }

  public static final java.util.concurrent.atomic.AtomicBoolean fileOperation =
      new java.util.concurrent.atomic.AtomicBoolean(false);
  public static volatile boolean recovering = false;

  static final class RecoveryItem {
    final String id, name, mime, stage, error;
    final long bytes;
    RecoveryItem(String id, JSONObject meta, long bytes) {
      this.id = id;
      name = meta.optString("name", id);
      mime = meta.optString("mime", "application/octet-stream");
      this.bytes = bytes;
      stage = meta.has("published") ? Str.t(R.string.publication_needs_confirmation)
          : meta.has("copied") ? Str.t(R.string.saved_copy_needs_confirmation)
          : meta.has("pending") ? Str.t(R.string.partial_destination_copy)
          : bytes > 0 ? Str.t(R.string.retained_original) : Str.t(R.string.unfinished_journal);
      error = meta.optString("last_error", meta.length() == 0 ? Str.t(R.string.recording_journal_is_missing_or_unreadable) : "");
    }
  }

  private static JSONObject readJournal(File journal) throws IOException, JSONException {
    try (InputStream input = new AtomicFile(journal).openRead()) {
      ByteArrayOutputStream data = new ByteArrayOutputStream();
      RecordingListPolicy.copy(input, data);
      return new JSONObject(new String(data.toByteArray(), StandardCharsets.UTF_8));
    }
  }

  static Set<String> referencedTrees(Context c) throws IOException, JSONException {
    Set<String> trees = new HashSet<>();
    JSONArray items = index(c);
    for (int i = 0; i < items.length(); i++) {
      JSONObject row = items.optJSONObject(i);
      if (row != null) trees.add(FolderAccess.treeKey(Uri.parse(row.optString("uri"))));
    }
    File[] journals = directory(c).listFiles((folder, name) -> name.endsWith(".json") || name.endsWith(".json.bak"));
    if (journals == null) throw new IOException(Str.t(R.string.could_not_inspect_retained_recordings));
    for (File file : journals) {
      if (file.getName().endsWith(".bak")) file = new File(file.getParentFile(),
          file.getName().substring(0, file.getName().length() - 4));
      JSONObject row = readJournal(file);
      for (String key : new String[] {"tree", "pending", "copied", "published"})
        trees.add(FolderAccess.treeKey(Uri.parse(row.optString(key))));
    }
    return trees;
  }

  static List<RecoveryItem> recoveryItems(Context context) {
    if (!Security.canRead(context) || RecordingService.busy || fileOperation.get()) return Collections.emptyList();
    ArrayList<RecoveryItem> result = new ArrayList<>();
    try {
      File root = directory(context);
      String[] files = root.list();
      if (files == null) return result;
      TreeSet<String> ids = new TreeSet<>(Collections.reverseOrder());
      for (String file : files) {
        if (file.endsWith(".part") || file.endsWith(".json")) ids.add(file.substring(0, file.length() - 5));
      }
      for (String id : ids) {
        JSONObject metadata;
        try { metadata = readJournal(new File(root, id + ".json")); }
        catch (Exception ignored) { metadata = new JSONObject(); }
        result.add(new RecoveryItem(id, metadata, new File(root, id + ".part").length()));
      }
    } catch (IOException ignored) {}
    return result;
  }

  static String recoveryAction(Context context, String id, String action, Uri destination,
      Security.Session session) throws Exception {
    if (!session.valid() || !fileOperation.compareAndSet(false, true)) {
      if (action.equals("export") && destination != null) MediaExport.discardNew(context, destination);
      session.require();
      throw new IOException(Str.t(R.string.wait_for_recording_or_saving_to));
    }
    recovering = true;
    try {
      if (id.isEmpty() || id.contains("/") || id.contains("\\") || id.equals(".") || id.equals("..")) {
        if (action.equals("export") && destination != null) MediaExport.discardNew(context, destination);
        throw new IOException(Str.t(R.string.invalid_recovery_item));
      }
      File root = directory(context), file = new File(root, id + ".part"), journal = new File(root, id + ".json");
      if (action.equals("export")) {
        MediaExport.copyNew(context, destination, session, () -> new FileInputStream(file));
        return Str.t(R.string.original_exported_qvr_pro_kept_the);
      }
      session.require();
      if (action.equals("delete")) {
        if (file.exists() && !file.delete()) throw new IOException(Str.t(R.string.could_not_delete_the_staged_file));
        new AtomicFile(journal).delete();
        return Str.t(R.string.staged_original_deleted);
      }
      if (!action.equals("retry")) throw new IOException(Str.t(R.string.unknown_recovery_action));
      new MediaFiles(context, file, journal, readJournal(journal)).publish();
      return Str.t(R.string.recording_recovered_and_added_to_recordings);
    } finally {
      recovering = false;
      fileOperation.set(false);
      FolderAccess.pruneLater(context);
    }
  }

  static boolean hasRecovery(Context c) {
    try {
      String[] journals = directory(c).list((root, name) -> name.endsWith(".json"));
      return journals != null && journals.length != 0;
    } catch (IOException e) {
      return false;
    }
  }

  public static String recover(Context c) {
    return recover(c, Security.session(c));
  }

  static String recover(Context c, Security.Session session) {
    if (!session.valid()) return Str.t(R.string.unlock_qvr_pro_first);
    if (!fileOperation.compareAndSet(false, true))
      return Str.t(R.string.stop_recording_and_wait_for_any);
    recovering = true;
    try {
      return recoverInternal(c, session);
    } finally {
      recovering = false;
      fileOperation.set(false);
      FolderAccess.pruneLater(c);
    }
  }

  private static String recoverInternal(Context c, Security.Session session) {
    int recovered = 0, retained = 0;
    try {
      File[] files = directory(c).listFiles((d, n) -> n.endsWith(".json"));
      if (files == null) return Str.t(R.string.no_recoverable_recordings_found);
      for (File j : files) {
        if (!session.valid()) break;
        try {
          MediaFiles item = new MediaFiles(c,
              new File(j.getParentFile(), j.getName().replaceFirst("\\.json$", ".part")), j, readJournal(j));
          if (!item.file.exists() || item.file.length() == 0) {
            if (item.metadata.has("published") || item.metadata.has("copied")) item.publish();
            else { item.clearPending(); item.discardIfEmpty(); continue; }
          } else item.publish();
          recovered++;
        } catch (Exception e) { retained++; }
      }
    } catch (Exception e) {
      return Str.f(R.string.recovery_error, e.getMessage());
    }
    return Str.f(R.string.recording_s_recovered_incomplete_file_s, recovered, retained);
  }
}
