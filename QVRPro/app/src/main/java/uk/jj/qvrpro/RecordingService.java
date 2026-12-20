// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.hardware.camera2.*;
import android.hardware.camera2.params.*;
import android.media.*;
import android.os.*;
import android.util.*;
import android.view.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;

/** Serial camera ownership. User-tapped widgets may start the typed foreground service directly. */
public final class RecordingService extends Service {
  public static final String START = "uk.jj.qvrpro.START",
      STOP = "uk.jj.qvrpro.STOP",
      PAUSE = "uk.jj.qvrpro.PAUSE",
      TOGGLE = "uk.jj.qvrpro.TOGGLE";
  public static volatile boolean busy = false, recording = false, paused = false;
  public static volatile String status = Str.t(R.string.ready);
  static volatile String widgetPhase = "Ready";
  static String attention() {
    return Str.t(R.string.recording_needs_attention_open_qvr_pro);
  }

  /** Widget text for an internal recording phase; the phase values themselves stay fixed. */
  static String phaseLabel(String phase) {
    switch (phase) {
      case "Ready": return Str.t(R.string.ready);
      case "Starting": return Str.t(R.string.starting);
      case "Recording": return Str.t(R.string.recording_2);
      case "Paused": return Str.t(R.string.paused_2);
      case "Saving": return Str.t(R.string.saving);
      case "Start failed": return Str.t(R.string.start_failed);
      case "Check save": return Str.t(R.string.check_save);
      default: return phase;
    }
  }

  static String publicStatus() {
    switch (widgetPhase) {
      case "Recording": return Str.t(R.string.recording_2);
      case "Paused": return Str.t(R.string.recording_paused);
      case "Saving": return Str.t(R.string.saving_recording);
      case "Starting": return Str.t(R.string.preparing_recording);
      default: return Str.t(R.string.ready_to_record);
    }
  }
  private volatile ResultReceiver startResult;
  private String requestPreset = "main";
  private String requestedSetup = "", configuredSetup = "", measuredSetup = "";
  private Surface legacyPreview;
  public static volatile long startRequestsHandled = 0;
  public static volatile long startTime = 0, pausedAt = 0, pauseTotal = 0;
  private final LinkedHashSet<String> notes = new LinkedHashSet<>();
  private HandlerThread thread;
  private Handler work;
  private CameraDevice camera;
  private CameraCaptureSession session;
  private android.hardware.Camera legacy;
  private SurfaceTexture dummyTexture, photoTexture;
  private Surface photoSurface;
  private boolean warmupRejected = false;
  private MediaRecorder recorder;
  private ImageReader reader;
  private Surface recordingSurface;
  private CameraCharacteristics characteristics;
  private Surface outputTarget;
  private Size videoSize;
  private MediaFiles media;
  private PowerManager.WakeLock wake;
  private NotificationManager notifications;
  private Intent config;
  private Bundle cfg;
  private String mode, api, cameraId, physical, cameraSelectionNote = "";
  private boolean withAudio,
      started = false,
      ending = false,
      finishing = false,
      fallback = false,
      dndApplied = false;
  private volatile boolean stopRequested = false;
  private int previousDnd = NotificationManager.INTERRUPTION_FILTER_ALL, clips = 0;
  private long generation = 0, clipStartedAt = 0, lastStartTap, wakeRenewed;
  private long savedElapsed;
  private static volatile long recordedMs;
  private static volatile String activePreset;
  static boolean ownsPreset(String preset) { return busy && preset.equals(activePreset); }
  private final ExecutorService saves = Executors.newSingleThreadExecutor();
  private Future<SaveResult> pendingSave;
  private MediaFiles savingClip;
  private long pendingBytes() { return savingClip == null ? 0 : savingClip.remainingLocalBytes(); }
  private int savedCount;
  private String saveError = "";

  private static final class SaveResult {
    final String error, measured;
    SaveResult(String error, String measured) { this.error = error; this.measured = measured; }
  }

  public static long elapsedMs() {
    long end = paused && pausedAt > 0 ? pausedAt : SystemClock.elapsedRealtime();
    return recording ? recordedMs + Math.max(0, end - startTime - pauseTotal) : recordedMs;
  }

  private String str(String k, String d) {
    return cfg.getString(k, d);
  }

  private boolean opt(String k, boolean d) {
    return cfg.getBoolean(k, d);
  }

  private int num(String k, int d) {
    return cfg.getInt(k, d);
  }

  private float dec(String k, float d) {
    return cfg.getFloat(k, d);
  }

  private void note(String text) {
    notes.add(text);
  }

  @Override
  public void onCreate() {
    super.onCreate();
    thread = new HandlerThread("QVRPro-Capture");
    thread.start();
    work = new Handler(thread.getLooper());
    notifications = getSystemService(NotificationManager.class);
    notifications.createNotificationChannel(
        new NotificationChannel(
            "recording", Str.t(R.string.active_recording), NotificationManager.IMPORTANCE_LOW));
    notifications.createNotificationChannel(
        new NotificationChannel(
            "complete", Str.t(R.string.recording_results), NotificationManager.IMPORTANCE_DEFAULT));
  }

  @Override
  public IBinder onBind(Intent i) {
    return null;
  }

  @Override
  public int onStartCommand(Intent i, int flags, int id) {
    if (i == null) {
      if (!busy) stopSelf();
      return START_NOT_STICKY;
    }
    String action = i.getAction();
    String preset = i.getStringExtra("preset");
    if (preset == null) preset = "main";
    ResultReceiver reply = i.getParcelableExtra("start_result");
    if (TOGGLE.equals(action) && busy) {
      reply(reply, ownsPreset(preset) ? null : Str.t(R.string.another_qvr_pro_shortcut_is_already));
      startRequestsHandled++;
      if (!ownsPreset(preset) || stopRequested
          || SystemClock.elapsedRealtime() - lastStartTap < 350) return START_NOT_STICKY;
    }
    if (STOP.equals(action) || (TOGGLE.equals(action) && busy)) {
      if (!busy) {
        stopSelf();
        return START_NOT_STICKY;
      }
      stopRequested = true;
      work.post(() -> finishClip(Str.t(R.string.stopped), true, false));
      return START_NOT_STICKY;
    }
    if (PAUSE.equals(action)) {
      if (!busy) {
        stopSelf();
        return START_NOT_STICKY;
      }
      work.post(this::togglePause);
      return START_NOT_STICKY;
    }

    if ((!START.equals(action) && !TOGGLE.equals(action)) || busy) return START_NOT_STICKY;
    startResult = reply;
    requestPreset = preset;
    if (TOGGLE.equals(action))
      try {
        i = AppSettings.capture(this, i.getStringExtra("preset"));
      } catch (Exception e) {
        failure(Str.f(R.string.cannot_start, e.getMessage()));
        return START_NOT_STICKY;
      }
    mode = i.getStringExtra("mode");
    if (!"video".equals(mode) && !"audio".equals(mode) && !"photo".equals(mode)) {
      failure(Str.t(R.string.choose_a_capture_mode_first));
      return START_NOT_STICKY;
    }
    cfg = i.getBundleExtra("settings");
    if (cfg == null) cfg = new Bundle();
    api = str("camera_api", "camera2");
    cameraId = CameraCatalog.logical(i.getStringExtra("camera"));
    physical = i.getStringExtra("physical");
    if (physical == null) physical = "";
    withAudio = mode.equals("audio") || (mode.equals("video") && i.getBooleanExtra("audio", true));
    if ((!mode.equals("audio")
            && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
        || (withAudio
            && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED)) {
      failure(
          Str.t(R.string.open_qvr_pro_and_allow_the));
      return START_NOT_STICKY;
    }
    if (!MediaFiles.fileOperation.compareAndSet(false, true)) {
      failure(Str.t(R.string.wait_for_recovery_or_saving_to));
      return START_NOT_STICKY;
    }
    config = new Intent(i);
    activePreset = preset;
    lastStartTap = SystemClock.elapsedRealtime();
    busy = true;
    recording = false;
    paused = false;
    stopRequested = false;
    ending = false;
    finishing = false;
    fallback = false;
    clips = 0;
    savedCount = 0;
    savedElapsed = 0;
    recordedMs = 0;
    pendingSave = null;
    savingClip = null;
    requestedSetup = mode.equals("video")
        ? str("resolution", "1920x1080") + " · " + (num("fps", 30) == 0 ? Str.t(R.string.auto_fps) : num("fps", 30) + " fps")
            + " · " + str("encoder", "h264") + (withAudio ? Str.t(R.string.microphone_on) : Str.t(R.string.no_audio))
        : mode.equals("photo") ? Str.t(R.string.jpeg_photo) : Str.t(R.string.aac_microphone_audio);
    configuredSetup = "";
    measuredSetup = "";
    widgetPhase = "Starting";
    AppSettings.prefs(this).edit().remove("failed_preset").apply();
    saveError = "";
    media = null;
    cfg.putLong("session_file_time", System.currentTimeMillis());
    notes.clear();
    cameraSelectionNote = i.getStringExtra("camera_selection_note");
    if (cameraSelectionNote == null) cameraSelectionNote = "";
    if (!cameraSelectionNote.isEmpty()) note(cameraSelectionNote);
    startTime = 0;
    pauseTotal = 0;
    pausedAt = 0;
    try {
      int type =
          (mode.equals("audio") ? 0 : ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
              | (withAudio ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE : 0);
      if (Build.VERSION.SDK_INT >= 30)
        startForeground(41, notification(), type);
      else startForeground(41, notification());
    } catch (RuntimeException e) {
      busy = false;
      MediaFiles.fileOperation.set(false);
      failure(Str.f(R.string.android_refused_recording, e.getMessage()));
      return START_NOT_STICKY;
    }
    startRequestsHandled++;
    RecorderWidget.refresh(this);
    work.post(
        () -> {
          PowerManager pm = getSystemService(PowerManager.class);
          wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "qvr:recording");
          wake.setReferenceCounted(false);
          wake.acquire(120000);
          wakeRenewed = SystemClock.elapsedRealtime();
          openClip();
        });
    return START_NOT_STICKY;
  }

  private static void reply(ResultReceiver receiver, String error) {
    if (receiver == null) return;
    Bundle result = new Bundle();
    if (error != null) result.putString("message", error);
    receiver.send(error == null ? 0 : 1, result);
  }

  private void answerStart(String error) {
    ResultReceiver receiver = startResult;
    startResult = null;
    reply(receiver, error);
  }

  private void failure(String text) {
    boolean launcherWillShow = startResult != null;
    answerStart(attention());
    AppSettings.prefs(this).edit().putString("failed_preset", requestPreset).putString("failed_phase", "Start failed").apply();
    leaveForegroundCleanly();
    startRequestsHandled++;
    ending = true;
    message(text, attention());
    try {
      notifications.notify(
          42,
          new Notification.Builder(this, "complete")
              .setSmallIcon(R.drawable.ic_camera)
              .setContentTitle(Str.t(R.string.qvr_pro_could_not_start))
              .setContentText(attention())
              .setVisibility(Notification.VISIBILITY_PRIVATE)
              .setContentIntent(openApp())
              .setAutoCancel(true)
              .build());
    } catch (SecurityException ignored) {
    }
    if (!launcherWillShow) android.widget.Toast.makeText(this, attention(), android.widget.Toast.LENGTH_LONG).show();
    RecorderWidget.refresh(this);
    stopSelf();
  }

  /**
   * Starts were requested as foreground services (widget, icon, main screen). Android ends the app
   * if such a service stops before entering the foreground, so a start that cannot record enters
   * it briefly with a permission-free short service, then leaves straight away.
   */
  private void leaveForegroundCleanly() {
    try {
      Notification n =
          new Notification.Builder(this, "complete")
              .setSmallIcon(R.drawable.ic_camera)
              .setContentTitle(Str.t(R.string.qvr_pro_could_not_start))
              .build();
      if (Build.VERSION.SDK_INT >= 34)
        startForeground(43, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE);
      else startForeground(43, n, 0);
    } catch (Exception ignored) {
    }
    try {
      stopForeground(STOP_FOREGROUND_REMOVE);
    } catch (Exception ignored) {
    }
  }

  private PendingIntent openApp() {
    return PendingIntent.getActivity(
        this,
        0,
        new Intent(this, MainActivity.class),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
  }

  private Notification notification() {
    Notification.Builder b =
        new Notification.Builder(this, "recording")
            .setSmallIcon(R.drawable.ic_camera)
            .setContentTitle(
                "QVR Pro"
                    + " · "
                    + (paused ? Str.t(R.string.paused_2) : recording ? Str.t(R.string.recording_2) : Str.t(R.string.preparing_or_saving)))
            .setContentText(publicStatus())
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                new Notification.Action.Builder(null, Str.t(R.string.stop_save), control(STOP, 1)).build());
    if (cfg != null && !"photo".equals(mode) && opt("notification_pause", false))
      b.addAction(
          new Notification.Action.Builder(null, paused ? Str.t(R.string.resume) : Str.t(R.string.pause), control(PAUSE, 2))
              .build());
    if (recording && startTime > 0)
      b.setWhen(System.currentTimeMillis() - elapsedMs()).setUsesChronometer(!paused);
    return b.build();
  }

  private PendingIntent control(String a, int id) {
    return PendingIntent.getService(
        this,
        id,
        new Intent(this, RecordingService.class).setAction(a),
        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
  }

  private void setStatus(String text) {
    status = text;
    // Permission changes affect notification visibility, never the capture lifecycle.
    if (!notifications.areNotificationsEnabled()) return;
    if (Build.VERSION.SDK_INT >= 33
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return;
    try {
      notifications.notify(41, notification());
    } catch (SecurityException ignored) {
    }
  }

  private void message(String detail, String publicText) {
    status = detail;
    AppSettings.prefs(this).edit().putString("last_status", detail)
        .putString("last_public_status", publicText).apply();
  }

  private final Runnable pulse =
      new Runnable() {
        public void run() {
          if (!busy || ending) return;
          try {
            if (pendingSave != null && pendingSave.isDone()) {
              collectSave();
              if (!saveError.isEmpty()) {
                finishClip(Str.t(R.string.repeat_stopped_after_a_save_problem), true, false);
                return;
              }
            }
            if (!MediaFiles.canContinue(RecordingService.this, media == null || !media.usesLocalSpace() ? null : media.file, pendingBytes())) {
              stopRequested = true;
              finishClip(Str.t(R.string.stopped_storage_is_nearly_full), true, false);
              return;
            }
            PowerManager power = getSystemService(PowerManager.class);
            if (power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_EMERGENCY) {
              finishClip(Str.t(R.string.stopped_phone_temperature_is_too_high), true, false);
              return;
            }
            long now = SystemClock.elapsedRealtime();
            if (wake != null && now - wakeRenewed >= 30000) {
              if (wake.isHeld()) wake.release();
              wake.acquire(120000);
              wakeRenewed = now;
            }
            int limit = config.getIntExtra("seconds", 0);
            if (recording && !paused && limit > 0 && elapsedMs() - recordedMs >= 1000L * limit) {
              finishClip(Str.t(R.string.time_limit_reached), true, true);
              return;
            }
            if (started
                && !paused
                && opt("size_on", false)
                && media != null) {
              long max = (long) config.getIntExtra("max_mb", 300) * 1024 * 1024;
              if (media.file.length() >= Math.max(128 * 1024, max * 95 / 100)) {
                finishClip(Str.t(R.string.file_size_watchdog_limit), true, true);
              }
            }
          } catch (Exception e) {
            stopRequested = true;
            finishClip(Str.f(R.string.storage_check_failed, describe(e)), true, false);
            return;
          }
          if (busy && !ending) work.postDelayed(this, 250);
        }
      };

  private void openClip() {
    if (ending || stopRequested) {
      finishClip(Str.t(R.string.stopped), true, false);
      return;
    }
    try {
      finishing = false;
      started = false;
      paused = false;
      warmupRejected = false;
      clipStartedAt = 0;
      if (!MediaFiles.canContinue(this, null, pendingBytes())) {
        finishClip(Str.t(R.string.stopped_storage_is_nearly_full), false, false);
        return;
      }
      String sequence = opt("repeat", false) && !mode.equals("photo")
          ? String.format(Locale.ROOT, "_%05d", clips + 1) : "";
      try { media = MediaFiles.create(this, mode, cfg, sequence); }
      catch (Exception storage) {
        finishClip(Str.f(R.string.could_not_prepare_recording, describe(storage)), false, false);
        return;
      }
      long token = ++generation;
      widgetPhase = "Starting";
      setStatus(clips == 0 ? Str.preparing(mode) : Str.f(R.string.preparing_clip, (clips + 1)));
      RecorderWidget.refresh(this);
      if (mode.equals("audio")) {
        prepareRecorder(null, null, 0, false);
        recorder.start();
        didStart(Str.t(R.string.audio_recording));
      } else if (api.equals("camera1")) openLegacy(token);
      else openCamera(token);
      work.postDelayed(
          () -> {
            if (busy && !started && !ending && !finishing && generation == token)
              startupFailure(Str.t(R.string.camera_did_not_start_within_20));
          },
          20000);
    } catch (Exception e) {
      startupFailure(Str.f(R.string.could_not_start, describe(e)));
    }
  }

  private int orientation(int sensor, boolean front) {
    return CapturePolicy.orientation(
        sensor,
        CaptureOptions.rotation(str("orientation", "auto"), config.getIntExtra("rotation", 0)),
        front);
  }

  private Size chooseSize(Size[] sizes) {
    if (sizes == null || sizes.length == 0)
      throw new IllegalStateException(Str.t(R.string.camera_has_no_recording_sizes));
    String requested = fallback ? "1280x720" : str("resolution", "1920x1080");
    int w = 1920, h = 1080;
    try {
      String[] v = requested.split("x");
      w = Integer.parseInt(v[0]);
      h = Integer.parseInt(v[1]);
    } catch (Exception ignored) {
    }
    int[][] dims = new int[sizes.length][2];
    for (int n = 0; n < sizes.length; n++) {
      dims[n][0] = sizes[n].getWidth();
      dims[n][1] = sizes[n].getHeight();
    }
    Size best =
        sizes[
            CapturePolicy.negotiateSize(
                dims, w, h, opt("aspect_fix", false), requested.equals("highest"))];
    if (!requested.equals("highest") && (best.getWidth() != w || best.getHeight() != h))
      note(Str.f(R.string.resolution_x, requested, best.getWidth(), best.getHeight()));
    return best;
  }

  private static Size warmupSize(Size[] sizes, Size photo) {
    if (sizes == null || sizes.length == 0) return null;
    double aspect = (double) photo.getWidth() / photo.getHeight();
    Size best = null;
    double score = Double.MAX_VALUE;
    for (Size s : sizes) {
      if (s.getWidth() > 1920 || s.getHeight() > 1080) continue;
      double d =
          Math.abs((double) s.getWidth() / s.getHeight() - aspect) * 10
              + Math.abs(s.getWidth() - 1280) / 1000d;
      if (d < score) {
        score = d;
        best = s;
      }
    }
    return best;
  }

  private void openCamera(final long token) throws Exception {
    CameraManager manager = getSystemService(CameraManager.class);
    CameraCharacteristics logical = manager.getCameraCharacteristics(cameraId);
    characteristics = physical.isEmpty() ? logical : manager.getCameraCharacteristics(physical);
    StreamConfigurationMap map =
        characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
    if (map == null) throw new IOException(Str.t(R.string.camera_has_no_output_configuration));
    Integer sensor = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION),
        facing = characteristics.get(CameraCharacteristics.LENS_FACING);
    int rotation =
        orientation(
            sensor == null ? 0 : sensor,
            Integer.valueOf(CameraCharacteristics.LENS_FACING_FRONT).equals(facing));
    if (mode.equals("photo")) {
      Size z = chooseSize(map.getOutputSizes(ImageFormat.JPEG));
      reader = ImageReader.newInstance(z.getWidth(), z.getHeight(), ImageFormat.JPEG, 2);
      reader.setOnImageAvailableListener(
          r -> {
            if (ending || finishing || generation != token) return;
            try (Image image = r.acquireNextImage()) {
              if (image == null) return;
              ByteBuffer b = image.getPlanes()[0].getBuffer();
              try (FileOutputStream out = new FileOutputStream(media.file)) {
                byte[] bytes = new byte[b.remaining()];
                b.get(bytes);
                out.write(bytes);
                out.getFD().sync();
              }
              started = true;
              clips++;

              finishClip(Str.t(R.string.photo_captured), true, false);
            } catch (Exception e) {
              finishClip(Str.f(R.string.photo_failed, describe(e)), false, false);
            }
          },
          work);
      outputTarget = reader.getSurface();
      configuredSetup = Str.f(R.string.jpeg_orientation, z.getWidth(), z.getHeight(), rotation);
      prepareWarmup(map, z);
    } else {
      Size[] supported = map.getOutputSizes(MediaRecorder.class);
      Size[] usable = RecorderQuality.usableSizes(supported, fallback ? "h264" : str("encoder", "h264"));
      videoSize = chooseSize(usable.length == 0 ? supported : usable);
      prepareRecorder(characteristics, videoSize, rotation, false);
      recordingSurface = recorder.getSurface();
      outputTarget = recordingSurface;
      prepareWarmup(map, videoSize);
    }
    if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
      throw new SecurityException(Str.t(R.string.camera_permission_was_revoked));
    manager.openCamera(
        cameraId,
        new CameraDevice.StateCallback() {
          public void onOpened(CameraDevice device) {
            if (ending || finishing || generation != token) {
              device.close();
              return;
            }
            camera = device;
            createCameraSession(token, rotation);
          }

          public void onDisconnected(CameraDevice d) {
            d.close();
            if (!ending && !finishing && generation == token)
              finishClip(Str.t(R.string.camera_disconnected), true, false);
          }

          public void onError(CameraDevice d, int error) {
            d.close();
            if (!ending && !finishing && generation == token) {
              if (!started) startupFailure(Str.f(R.string.camera_error, error));
              else finishClip(Str.f(R.string.camera_error, error), true, false);
            }
          }
        },
        work);
  }

  private void prepareWarmup(StreamConfigurationMap map, Size size) {
    try {
      Size warm = warmupSize(map.getOutputSizes(SurfaceTexture.class), size);
      if (warm == null) return;
      photoTexture = new SurfaceTexture(false);
      photoTexture.setDefaultBufferSize(warm.getWidth(), warm.getHeight());
      photoSurface = new Surface(photoTexture);
    } catch (RuntimeException e) { note(Str.t(R.string.camera_warm_up_stream_unavailable)); }
  }

  private static boolean oneShot(CaptureRequest.Builder builder) {
    Integer af = builder.get(CaptureRequest.CONTROL_AF_MODE);
    return af != null && (af == CaptureRequest.CONTROL_AF_MODE_AUTO || af == CaptureRequest.CONTROL_AF_MODE_MACRO);
  }

  private void settleCamera(CameraCaptureSession current, Surface warmup, long token, Runnable next)
      throws CameraAccessException {
    CaptureRequest.Builder preview = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
    preview.addTarget(warmup);
    configureRequest(preview, characteristics);
    boolean focus = oneShot(preview);
    long earliest = SystemClock.elapsedRealtime() + 180;
    final boolean[] done = {false};
    Runnable proceed = () -> {
      if (done[0] || ending || finishing || generation != token || session != current) return;
      done[0] = true;
      next.run();
    };
    CameraCaptureSession.CaptureCallback watch = new CameraCaptureSession.CaptureCallback() {
      @Override public void onCaptureCompleted(CameraCaptureSession session, CaptureRequest request, TotalCaptureResult result) {
        Integer awb = result.get(CaptureResult.CONTROL_AWB_STATE);
        Integer af = result.get(CaptureResult.CONTROL_AF_STATE);
        boolean colourReady = awb == null || awb == CaptureResult.CONTROL_AWB_STATE_CONVERGED
            || awb == CaptureResult.CONTROL_AWB_STATE_LOCKED;
        boolean focusReady = !focus || af != null && (af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
            || af == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED);
        if (colourReady && focusReady && SystemClock.elapsedRealtime() >= earliest) proceed.run();
      }
    };
    current.setRepeatingRequest(preview.build(), watch, work);
    if (focus) {
      preview.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
      current.capture(preview.build(), watch, work);
    }
    work.postDelayed(proceed, 950);
  }

  private void startCamera2Capture(CameraCaptureSession current, long token, int rotation, boolean warmed) {
    if (ending || finishing || generation != token || session != current) return;
    try {
      boolean photo = mode.equals("photo");
      CaptureRequest.Builder request = camera.createCaptureRequest(photo ? CameraDevice.TEMPLATE_STILL_CAPTURE : CameraDevice.TEMPLATE_RECORD);
      request.addTarget(outputTarget);
      configureRequest(request, characteristics);
      if (photo) {
        current.stopRepeating();
        request.set(CaptureRequest.JPEG_ORIENTATION, rotation);
        if (!warmed && oneShot(request)) {
          note(Str.t(R.string.one_shot_focus_settling_unavailable_on));
          request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
        }
        current.capture(request.build(), new CameraCaptureSession.CaptureCallback() {
          @Override public void onCaptureFailed(CameraCaptureSession s, CaptureRequest r, CaptureFailure failure) {
            if (generation == token && !finishing) startupFailure(Str.t(R.string.photo_capture_failed_2));
          }
        }, work);
      } else {
        recorder.start();
        current.setRepeatingRequest(request.build(), null, work);
        if (!warmed && oneShot(request)) {
          request.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
          current.capture(request.build(), null, work);
        }
        didStart(Str.f(R.string.recording_configured_fps, config.getStringExtra("actual_size"), config.getIntExtra("actual_fps", 30), (withAudio ? Str.t(R.string.microphone_on) : Str.t(R.string.no_audio))));
      }
    } catch (Exception e) { startupFailure(Str.f(R.string.capture_failed, describe(e))); }
  }

  private void createCameraSession(final long token, final int rotation) {
    if (camera == null || ending || finishing) return;
    ArrayList<OutputConfiguration> outputs = new ArrayList<>();
    final Surface warmup = !warmupRejected ? photoSurface : null;
    for (Surface target :
        warmup == null ? new Surface[] {outputTarget} : new Surface[] {outputTarget, warmup}) {
      OutputConfiguration out = new OutputConfiguration(target);
      if (!physical.isEmpty()) out.setPhysicalCameraId(physical);
      outputs.add(out);
    }
    try {
      camera.createCaptureSession(
          new SessionConfiguration(
              SessionConfiguration.SESSION_REGULAR,
              outputs,
              command -> work.post(command),
              new CameraCaptureSession.StateCallback() {
                public void onConfigured(CameraCaptureSession s) {
                  if (ending || finishing || generation != token) {
                    s.close();
                    return;
                  }
                  session = s;
                  try {
                    Runnable next = () -> startCamera2Capture(s, token, rotation, warmup != null);
                    if (warmup == null) next.run();
                    else settleCamera(s, warmup, token, next);
                  } catch (Exception e) {
                    if (!started) startupFailure(Str.f(R.string.capture_failed, describe(e)));
                    else {
                      note(Str.f(R.string.camera_control_update_failed, describe(e)));
                      setStatus(Str.t(R.string.recording_camera_control_update_unavailable));
                    }
                  }
                }

                public void onConfigureFailed(CameraCaptureSession s) {
                  if (generation != token || ending || finishing) return;
                  if (warmup != null) {
                    warmupRejected = true;
                    note(Str.t(R.string.camera_rejected_the_warm_up_stream));
                    createCameraSession(token, rotation);
                  } else startupFailure(Str.t(R.string.camera_rejected_the_requested_stream_configurati));
                }
              }));
    } catch (Exception e) {
      startupFailure(Str.f(R.string.cannot_configure_camera, describe(e)));
    }
  }

  private void prepareRecorder(CameraCharacteristics cc, Size size, int rotation, boolean old)
      throws Exception {
    recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
    if (old) recorder.setCamera(legacy);
    if (withAudio) {
      String source =
          fallback
              ? (mode.equals("audio") ? "mic" : "camcorder")
              : str("audio_source", mode.equals("audio") ? "mic" : "camcorder");
      if (source.equals("unprocessed")
          && !"true"
              .equals(
                  getSystemService(AudioManager.class)
                      .getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED))) {
        source = "mic";
        note(Str.t(R.string.unprocessed_audio_unavailable_microphone));
      }
      recorder.setAudioSource(CaptureOptions.audioSource(source));
    }
    if (!mode.equals("audio"))
      recorder.setVideoSource(
          old ? MediaRecorder.VideoSource.CAMERA : MediaRecorder.VideoSource.SURFACE);
    recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
    recorder.setOutputFile(media.file.getAbsolutePath());
    if (withAudio) {
      recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
      recorder.setAudioEncodingBitRate((fallback ? 128 : num("audio_kbps", 128)) * 1000);
      recorder.setAudioSamplingRate(fallback ? 48000 : num("audio_hz", 48000));
      recorder.setAudioChannels(1);
    }
    if (!mode.equals("audio")) {
      int requested = fallback ? 30 : num("fps", 30);
      String encoder = fallback ? "h264" : str("encoder", "h264");
      MediaCodecInfo.VideoCapabilities caps = RecorderQuality.capabilities(encoder, size);
      if (caps == null && !encoder.equals("h264")) {
        note(Str.f(R.string.unavailable_at_this_size_using_h, encoder));
        encoder = "h264";
        caps = RecorderQuality.capabilities(encoder, size);
      }
      if (caps == null) throw new IOException(Str.f(R.string.no_compatible_video_encoder_for, size));
      int[] legacyRates = old ? config.getIntArrayExtra("legacy_range") : null;
      RecorderQuality.FrameChoice choice = RecorderQuality.frameChoice(cc, size, caps, requested, legacyRates);
      if (choice == null) throw new IOException(Str.f(R.string.camera_and_encoder_have_no_shared, size));
      int fps = choice.rate;
      if (choice.cameraRange != null) config.putExtra("range_lo", choice.cameraRange.getLower())
          .putExtra("range_hi", choice.cameraRange.getUpper());
      else config.removeExtra("range_lo");
      if (requested > 0 && fps != requested) note(Str.f(R.string.frame_rate_request_fps_configured_fps, requested, fps));
      int bits = RecorderQuality.targetBits(size, fps, encoder);
      if (caps != null) bits = caps.getBitrateRange().clamp(bits);
      config
          .putExtra("actual_fps", fps)
          .putExtra("actual_size", size.getWidth() + "×" + size.getHeight())
          .putExtra("actual_encoder", encoder)
          .putExtra("actual_bitrate", bits);
      recorder.setVideoEncoder(CaptureOptions.encoder(encoder));
      recorder.setVideoSize(size.getWidth(), size.getHeight());
      recorder.setVideoFrameRate(fps);
      recorder.setVideoEncodingBitRate(bits);
      recorder.setOrientationHint(rotation);
      if (old && legacyPreview != null) recorder.setPreviewDisplay(legacyPreview);
      configuredSetup = Str.f(R.string.fps_mbps_orientation, size, fps, encoder, bits / 1_000_000f, rotation, (withAudio ? Str.t(R.string.aac_mono) : Str.t(R.string.no_audio)));

    }

    if (mode.equals("audio")) configuredSetup = "AAC mono · "
        + (fallback ? 48000 : num("audio_hz", 48000)) + " Hz";
    // Limits are applied by the capture worker so MediaRecorder has a single stop owner.
    recorder.setMaxFileSize(3_800_000_000L);
    recorder.setOnInfoListener(
        (r, what, extra) -> {
          if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED
              || what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED)
            work.post(
                () -> {
                  if (r == recorder && !finishing && !ending)
                    finishClip(Str.t(R.string.recording_limit_reached), true, true);
                });
        });
    recorder.setOnErrorListener(
        (r, what, extra) ->
            work.post(
                () -> {
                  if (r == recorder && !ending && !finishing)
                    finishClip(Str.f(R.string.encoder_error, what, extra), true, false);
                }));
    recorder.prepare();
  }

  private void configureRequest(CaptureRequest.Builder b, CameraCharacteristics cc) {
    b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
    int af =
        str("focus", "continuous").equals("off") || str("focus", "continuous").equals("infinity")
            ? 0
            : str("focus", "continuous").equals("auto")
                ? 1
                : str("focus", "continuous").equals("macro") ? 2 : 3;
    int[] modes = cc.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
    if (!CaptureOptions.contains(modes, af)) {
      note(Str.t(R.string.focus_mode_unavailable_camera_default));
      af = CaptureOptions.contains(modes, 3) ? 3 : CaptureOptions.contains(modes, 1) ? 1 : 0;
    }
    if (CaptureOptions.contains(modes, af)) {
      b.set(CaptureRequest.CONTROL_AF_MODE, af);
      if (af == 0 && str("focus", "continuous").equals("infinity"))
        b.set(CaptureRequest.LENS_FOCUS_DISTANCE, 0f);
    }
    if (!mode.equals("photo") && config.hasExtra("range_lo"))
      b.set(
          CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
          new Range<>(config.getIntExtra("range_lo", 15), config.getIntExtra("range_hi", 30)));
    if (Boolean.TRUE.equals(cc.get(CameraCharacteristics.FLASH_INFO_AVAILABLE)))
      b.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
    if (opt("stabilize", false)) {
      if (CaptureOptions.contains(
          cc.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES), 1))
        b.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, 1);
      else if (CaptureOptions.contains(
          cc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION), 1)) {
        b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, 1);
        note(Str.t(R.string.using_optical_stabilisation_instead_of_video));
      } else note(Str.t(R.string.stabilisation_unavailable_on_this_camera));
    }
    int noise = CaptureOptions.noise(str("noise", "default"));
    if (noise >= 0) {
      if (CaptureOptions.contains(
          cc.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES), noise))
        b.set(CaptureRequest.NOISE_REDUCTION_MODE, noise);
      else note(Str.t(R.string.noise_reduction_mode_unavailable_camera_default));
    }
    int wb = CaptureRequest.CONTROL_AWB_MODE_AUTO;
    if (CaptureOptions.contains(cc.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES), wb)) {
      b.set(CaptureRequest.CONTROL_AWB_MODE, wb);
      if (Boolean.TRUE.equals(cc.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE)))
        b.set(CaptureRequest.CONTROL_AWB_LOCK, false);
    }
    if (mode.equals("photo") && CaptureOptions.contains(cc.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES),
        CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY))
      b.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY);
    int effect = CaptureOptions.effect(str("effect", "none"));
    if (CaptureOptions.contains(cc.get(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS), effect))
      b.set(CaptureRequest.CONTROL_EFFECT_MODE, effect);
    else if (effect != 0) note(Str.t(R.string.colour_effect_unavailable_none));
    float ev = 0;
    if (opt("night_vision", false)) {
      if (mode.equals("photo") && CaptureOptions.contains(
          cc.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES),
          CaptureRequest.CONTROL_SCENE_MODE_NIGHT)) {
        b.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_USE_SCENE_MODE);
        b.set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_NIGHT);
      } else {
        ev = mode.equals("photo") ? 1f : .65f;
        note(mode.equals("photo") ? Str.t(R.string.using_low_light_exposure_compensation)
            : Str.t(R.string.using_moderate_low_light_exposure_compensation));
      }
    }
    Range<Integer> range = cc.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
    Rational step = cc.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
    if (range != null && step != null && step.floatValue() > 0) {
      int request = Math.round(ev / step.floatValue()), actual = range.clamp(request);
      b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, actual);
      if (request != actual) note(Str.f(R.string.exposure_limited_to_ev, (actual * step.floatValue())));
    } else if (ev != 0) note(Str.t(R.string.exposure_compensation_unavailable));
    float requested = Math.max(1, dec("zoom", 1));
    if (android.os.Build.VERSION.SDK_INT >= 30) {
      Range<Float> zoomRange = cc.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);
      if (zoomRange != null) {
        float z = zoomRange.clamp(requested);
        b.set(CaptureRequest.CONTROL_ZOOM_RATIO, z);
        if (z != requested) note(Str.f(R.string.zoom_limited_to, z));
        return;
      }
    }
    Float max = cc.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
    float z = Math.max(1, Math.min(max == null ? 1 : max, requested));
    if (z != requested) note(Str.f(R.string.zoom_limited_to, z));
    Rect sensor = cc.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
    if (z > 1 && sensor != null) {
      int w = (int) (sensor.width() / z), h = (int) (sensor.height() / z);
      b.set(
          CaptureRequest.SCALER_CROP_REGION,
          new Rect(
              sensor.centerX() - w / 2,
              sensor.centerY() - h / 2,
              sensor.centerX() + w / 2,
              sensor.centerY() + h / 2));
    }
  }

  private void openLegacy(long token) throws Exception {
    int id = Integer.parseInt(cameraId);
    legacy = android.hardware.Camera.open(id);
    android.hardware.Camera.CameraInfo info = new android.hardware.Camera.CameraInfo();
    android.hardware.Camera.getCameraInfo(id, info);
    android.hardware.Camera.Parameters p = legacy.getParameters();
    List<android.hardware.Camera.Size> sizes =
        mode.equals("photo") ? p.getSupportedPictureSizes() : p.getSupportedVideoSizes();
    if (sizes == null) sizes = p.getSupportedPreviewSizes();
    Size[] translated = new Size[sizes.size()];
    for (int n = 0; n < sizes.size(); n++)
      translated[n] = new Size(sizes.get(n).width, sizes.get(n).height);
    videoSize = chooseSize(translated);
    Size preview = videoSize;
    double error = Double.MAX_VALUE;
    for (android.hardware.Camera.Size z : p.getSupportedPreviewSizes()) {
      double score =
          Math.abs(
                      (double) z.width / z.height
                          - (double) videoSize.getWidth() / videoSize.getHeight())
                  * 10
              + Math.abs(z.width - videoSize.getWidth()) / 1000d;
      if (score < error) {
        error = score;
        preview = new Size(z.width, z.height);
      }
    }
    p.setPreviewSize(preview.getWidth(), preview.getHeight());
    p.setRecordingHint(!mode.equals("photo"));
    if (mode.equals("photo")) {
      p.setPictureSize(videoSize.getWidth(), videoSize.getHeight());
      p.setRotation(
          orientation(
              info.orientation,
              info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT));
    }
    String focus =
        str("focus", "continuous").equals("continuous")
            ? "continuous-video"
            : str("focus", "continuous").equals("off") ? "fixed" : str("focus", "continuous");
    if (p.getSupportedFocusModes() != null && p.getSupportedFocusModes().contains(focus))
      p.setFocusMode(focus);
    else note(Str.t(R.string.legacy_focus_mode_unavailable_camera_default));
    String wb = "auto";
    if (p.getSupportedWhiteBalance() != null && p.getSupportedWhiteBalance().contains(wb))
      p.setWhiteBalance(wb);
    if (p.isAutoWhiteBalanceLockSupported()) p.setAutoWhiteBalanceLock(false);
    String effect = str("effect", "none");
    if (p.getSupportedColorEffects() != null && p.getSupportedColorEffects().contains(effect))
      p.setColorEffect(effect);
    else if (!effect.equals("none")) note(Str.t(R.string.legacy_colour_effect_unavailable_none));
    if (p.getSupportedFlashModes() != null && p.getSupportedFlashModes().contains("off"))
      p.setFlashMode("off");
    if (opt("stabilize", false)) {
      if (p.isVideoStabilizationSupported()) p.setVideoStabilization(true);
      else note(Str.t(R.string.legacy_video_stabilisation_unavailable));
    }
    float ev = 0;
    if (opt("night_vision", false)) {
      if (mode.equals("photo") && p.getSupportedSceneModes() != null && p.getSupportedSceneModes().contains("night"))
        p.setSceneMode("night");
      else {
        ev = mode.equals("photo") ? 1f : .65f;
        note(Str.t(R.string.using_legacy_low_light_exposure_compensation));
      }
    }
    if (p.getExposureCompensationStep() > 0) {
      int request = Math.round(ev / p.getExposureCompensationStep()),
          value =
              Math.max(
                  p.getMinExposureCompensation(),
                  Math.min(p.getMaxExposureCompensation(), request));
      p.setExposureCompensation(value);
      if (value != request) note(Str.t(R.string.legacy_exposure_limited_by_camera));
    }
    if (p.isZoomSupported()) {
      List<Integer> ratios = p.getZoomRatios();
      int best = 0;
      float diff = Float.MAX_VALUE;
      for (int n = 0; n < ratios.size(); n++) {
        float d = Math.abs(ratios.get(n) / 100f - dec("zoom", 1));
        if (d < diff) {
          best = n;
          diff = d;
        }
      }
      p.setZoom(best);
      if (diff > .06f) note(Str.f(R.string.legacy_zoom_adjusted_to, ratios.get(best) / 100f));
    } else if (dec("zoom", 1) > 1) note(Str.t(R.string.legacy_zoom_unavailable));
    if (!str("noise", "default").equals("default"))
      note(Str.t(R.string.legacy_camera1_has_no_standard_noise));
    if (!physical.isEmpty()) note(Str.t(R.string.physical_lens_selection_is_available_only));
    int requested = fallback ? 30 : num("fps", 30);
    if (requested <= 0) requested = 30;
    List<int[]> rates = p.getSupportedPreviewFpsRange();
    int[] best = null;
    long bestScore = Long.MAX_VALUE;
    for (int[] rate : rates) {
      long score =
          Math.abs(rate[1] - requested * 1000L) + Math.abs(rate[0] - requested * 1000L) / 4;
      if (score < bestScore) {
        bestScore = score;
        best = rate;
      }
    }
    config.removeExtra("legacy_range");
    if (best != null) {
      p.setPreviewFpsRange(best[0], best[1]);
      config.putExtra("legacy_range", best);
    }
    legacy.setParameters(p);
    legacy.setDisplayOrientation(
        orientation(
            info.orientation,
            info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT));
    dummyTexture = new SurfaceTexture(0);
    dummyTexture.setDefaultBufferSize(preview.getWidth(), preview.getHeight());
    legacy.setPreviewTexture(dummyTexture);
    try {
      legacy.enableShutterSound(false);
    } catch (Exception ignored) {
    }
    legacy.startPreview();
    final android.hardware.Camera owner = legacy;
    boolean still = mode.equals("photo");
    if (!still) legacyPreview = new Surface(dummyTexture);
    Runnable capture = () -> {
      if (ending || finishing || generation != token || legacy != owner) return;
      if (still) {
            if (ending || finishing || generation != token || legacy != owner) return;
            try {
              owner.takePicture(
                  null,
                  null,
                  (bytes, c) ->
                      work.post(
                          () -> {
                            if (ending || finishing || generation != token) return;
                            try (FileOutputStream out = new FileOutputStream(media.file)) {
                              out.write(bytes);
                              out.getFD().sync();
                              started = true;
                              clips++;
                              finishClip(Str.t(R.string.photo_captured), true, false);
                        } catch (Exception e) {
                          finishClip(Str.f(R.string.photo_failed, describe(e)), false, false);
                        }
                      }));
            } catch (Exception e) {
              finishClip(Str.f(R.string.photo_failed, describe(e)), false, false);
            }
      } else {
        try {
          owner.unlock();
          prepareRecorder(null, videoSize, orientation(info.orientation,
              info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT), true);
          recorder.start();
          didStart(Str.f(R.string.recording_camera1, config.getStringExtra("actual_size")));
        } catch (Exception e) { startupFailure(Str.f(R.string.camera1_could_not_start, describe(e))); }
      }
    };
    boolean[] proceeded = {false};
    Runnable proceed = () -> {
      if (proceeded[0]) return;
      proceeded[0] = true;
      capture.run();
    };
    if ("auto".equals(p.getFocusMode()) || "macro".equals(p.getFocusMode())) {
      try { owner.autoFocus((success, ignored) -> work.post(proceed)); }
      catch (RuntimeException e) { note(Str.t(R.string.camera1_autofocus_could_not_be_triggered)); }
      work.postDelayed(proceed, 950);
    } else work.postDelayed(proceed, still ? 850 : 300);
  }

  private void startupFailure(String reason) {
    if (ending || finishing) return;
    if (!started && !fallback && !stopRequested) {
      fallback = true;
      generation++;
      closeCapture();
      if (media != null) media.discardIfEmpty();
      if (api.equals("camera1") && config.hasExtra("camera_side") && !config.getStringExtra("camera_side").isEmpty()) {
        try {
          CameraCatalog.Entry sameSide = CameraCatalog.defaultForSide(CameraCatalog.list(this, "camera2", false),
              config.getStringExtra("camera_side").equals("front"));
          if (sameSide != null) {
            api = "camera2";
            cameraId = sameSide.id;
            note(Str.f(R.string.camera1_could_not_start_using_through, sameSide.label));
          }
        } catch (Exception ignored) {}
      }
      note(
          Str.f(R.string.compatibility_retry_using_720p_30_fps, reason));
      cfg.putString("resolution", "1280x720");
      cfg.putInt("fps", 30);
      cfg.putString("encoder", "h264");
      cfg.putString("focus", "continuous");
      cfg.putString("noise", "default");
      cfg.putString("effect", "none");
      cfg.putBoolean("night_vision", false);
      cfg.putBoolean("stabilize", false);
      cfg.putFloat("zoom", 1);
      if (!physical.isEmpty()) {
        cameraSelectionNote = Str.f(R.string.selected_physical_lens_unavailable_using_automat, physical);
        note(cameraSelectionNote);
        physical = "";
      }
      openClip();
    } else finishClip(reason, false, false);
  }

  private void didStart(String text) {
    started = true;
    recording = true;
    paused = false;
    clips++;
    clipStartedAt = SystemClock.elapsedRealtime();
    startTime = clipStartedAt;
    pausedAt = 0;
    pauseTotal = 0;
    if (clips == 1) applyDnd();
    widgetPhase = "Recording";
    work.removeCallbacks(pulse);
    work.postDelayed(pulse, 250);
    answerStart(null);
    updateDetails();
    setStatus(text + (notes.isEmpty() ? "" : Str.t(R.string.see_recording_details_2)));
    RecorderWidget.refresh(this);
  }

  private void updateDetails() {
    String details = Str.f(R.string.requested_configured_saved_media, requestedSetup, (configuredSetup.isEmpty() ? Str.t(R.string.no_confirmed_encoder_configuration) : configuredSetup), (measuredSetup.isEmpty() ? Str.t(R.string.waiting_for_a_verified_save) : measuredSetup));
    if (!notes.isEmpty()) details += Str.f(R.string.compatibility_adjustments, android.text.TextUtils.join("\n", notes));
    AppSettings.prefs(this).edit().putString("last_capture_report", details).apply();
  }

  private void applyDnd() {
    if (!opt("dnd", false) || dndApplied) return;
    try {
      if (notifications.isNotificationPolicyAccessGranted()) {
        previousDnd = notifications.getCurrentInterruptionFilter();
        AppSettings.prefs(this)
            .edit()
            .putBoolean("dnd_owned", true)
            .putInt("dnd_previous", previousDnd)
            .apply();
        notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_NONE);
        dndApplied = true;
        IntentFilter filter = new IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
        if (Build.VERSION.SDK_INT >= 33 && Build.VERSION.SDK_INT < 35)
          registerReceiver(dndWatcher, filter, Context.RECEIVER_NOT_EXPORTED);
        else if (Build.VERSION.SDK_INT < 33) registerReceiver(dndWatcher, filter);
      } else note(Str.t(R.string.do_not_disturb_access_missing_setting));
    } catch (Exception e) {
      note(Str.t(R.string.do_not_disturb_could_not_be));
    }
  }

  private volatile boolean dndOverridden;
  private final BroadcastReceiver dndWatcher = new BroadcastReceiver() {
    @Override public void onReceive(Context context, Intent i) {
      if (notifications.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_NONE)
        dndOverridden = true;
    }
  };

  private void releaseDnd() {
    if (!dndApplied) return;
    try {
      if (Build.VERSION.SDK_INT >= 35) notifications.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
      else if (!dndOverridden && notifications.getCurrentInterruptionFilter() == NotificationManager.INTERRUPTION_FILTER_NONE)
        notifications.setInterruptionFilter(previousDnd);
    } catch (RuntimeException ignored) {
    } finally {
      if (Build.VERSION.SDK_INT < 35) try { unregisterReceiver(dndWatcher); } catch (RuntimeException ignored) {}
      AppSettings.prefs(this).edit().remove("dnd_owned").apply();
      dndApplied = false;
      dndOverridden = false;
    }
  }

  private void togglePause() {
    if (!started || ending || finishing || recorder == null) return;
    try {
      if (paused) {
        recorder.resume();
        pauseTotal += SystemClock.elapsedRealtime() - pausedAt;
        pausedAt = 0;
      } else {
        recorder.pause();
        pausedAt = SystemClock.elapsedRealtime();
      }
      paused = !paused;
      widgetPhase = paused ? "Paused" : "Recording";
      setStatus(paused ? (mode.equals("audio") ? Str.t(R.string.audio_recording_paused) : Str.t(R.string.paused_camera_remains_active))
          : Str.t(R.string.recording_resumed));
      RecorderWidget.refresh(this);
    } catch (Exception e) {
      finishClip(Str.f(R.string.pause_resume_failed, describe(e)), true, false);
    }
  }

  /** Disconnect the Camera2 producer before stopping/resetting its encoder consumer. */
  private void closeCameraInput() {
    CameraCaptureSession closingSession = session;
    session = null;
    if (closingSession != null) {
      try { closingSession.stopRepeating(); } catch (Exception ignored) {}
      try { closingSession.close(); } catch (Exception ignored) {}
    }
    CameraDevice closingCamera = camera;
    camera = null;
    if (closingCamera != null)
      try { closingCamera.close(); } catch (Exception ignored) {}
  }

  private void closeCapture() {
    if (photoSurface != null) {
      try {
        photoSurface.release();
      } catch (Exception ignored) {
      }
      photoSurface = null;
    }
    if (photoTexture != null) {
      try {
        photoTexture.release();
      } catch (Exception ignored) {
      }
      photoTexture = null;
    }
    closeCameraInput();
    if (recorder != null) {
      try {
        recorder.reset();
      } catch (Exception ignored) {
      }
      try {
        recorder.release();
      } catch (Exception ignored) {
      }
      recorder = null;
    }
    if (legacy != null) {
      try { legacy.lock(); } catch (RuntimeException ignored) {}
      try { legacy.stopPreview(); } catch (RuntimeException ignored) {}
      try { legacy.release(); } catch (RuntimeException ignored) {}
      legacy = null;
    }
    if (reader != null) {
      reader.close();
      reader = null;
    }
    if (recordingSurface != null) {
      recordingSurface.release();
      recordingSurface = null;
    }
    if (legacyPreview != null) {
      legacyPreview.release();
      legacyPreview = null;
    }
    if (dummyTexture != null) {
      dummyTexture.release();
      dummyTexture = null;
    }

  }

  private SaveResult saveClip(MediaFiles clip) {
    try {
      clip.publish();
      return new SaveResult("", clip.measured());
    } catch (Exception e) {
      return new SaveResult(Str.f(R.string.save_needs_recovery_2, (e.getMessage() == null
          ? Str.t(R.string.the_original_was_retained) : e.getMessage())), "");
    }
  }

  private void applySave(SaveResult result) {
    if (result.error.isEmpty()) {
      savedCount++;
      measuredSetup = result.measured;
      updateDetails();
    }
    else if (saveError.isEmpty()) saveError = result.error;
  }

  private void collectSave() {
    if (pendingSave == null) return;
    try {
      applySave(pendingSave.get());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      saveError = Str.t(R.string.saving_was_interrupted_check_recover_recordings);
    } catch (ExecutionException e) {
      saveError = Str.t(R.string.saving_failed_check_recover_recordings);
    } finally {
      pendingSave = null;
      savingClip = null;
    }
  }

  private void finishClip(String reason, boolean save, boolean limit) {
    if (ending || finishing) return;
    finishing = true;
    generation++;
    if (recording && startTime > 0) {
      savedElapsed = elapsedMs();
      recording = false;
      recordedMs = savedElapsed;
    }
    closeCameraInput();
    boolean encoded = started && save;
    if (recorder != null && started) {
      try {
        recorder.stop();
      } catch (Exception e) {
        encoded = false;
        reason += Str.t(R.string.encoder_reported_an_error_while_stopping);
      }
    }
    closeCapture();
    recording = false;
    paused = false;
    MediaFiles completed = media;
    media = null;

    collectSave();
    boolean canRepeat = limit && !stopRequested && saveError.isEmpty()
        && !mode.equals("photo") && opt("repeat", false)
        && (num("repeat_count", 0) == 0 || clips < num("repeat_count", 0));
    if (completed != null && (encoded || save && completed.valid())) {
      widgetPhase = "Saving";
      setStatus(Str.t(R.string.saving_recording));
      RecorderWidget.refresh(this);
      if (canRepeat && opt("fast_repeat", false)) {
        completed.expectSave();
        savingClip = completed;
        pendingSave = saves.submit(() -> saveClip(completed));
      } else applySave(saveClip(completed));
    } else if (completed != null) {
      completed.discardIfEmpty();
      if (completed.file.exists() && saveError.isEmpty())
        saveError = Str.t(R.string.incomplete_recording_kept_for_recovery);
      canRepeat = false;
    }
    if (canRepeat && saveError.isEmpty() && !stopRequested && completed != null) {
      started = false;
      finishing = false;
      work.postDelayed(this::openClip, opt("fast_repeat", false) ? 120 : 250);
      return;
    }

    collectSave();
    ending = true;
    releaseDnd();
    if (wake != null && wake.isHeld()) wake.release();
    boolean published = savedCount > 0;
    String result = reason + (published ? ". " + savedCount + (savedCount == 1 ? Str.t(R.string.clip_saved) : Str.t(R.string.clips_saved)) : ".");
    if (!saveError.isEmpty()) result += " " + saveError;
    if (!cameraSelectionNote.isEmpty()) result += " " + cameraSelectionNote + ".";
    else if (!notes.isEmpty()) result += Str.t(R.string.see_recording_details);
    if (!published && api.equals("camera1") && !saveError.isEmpty()) result += Str.t(R.string.try_the_same_camera_using_camera2);
    String finalResult = result;
    new Handler(getMainLooper()).post(() -> {
      boolean launchWasPending = startResult != null;
      boolean failed = !published || !saveError.isEmpty();
      String publicResult = failed ? attention() : Str.t(R.string.recording_saved);
      message(finalResult, publicResult);
      answerStart(published ? null : attention());
      if (failed) {
        AppSettings.prefs(this).edit().putString("failed_preset", requestPreset)
            .putString("failed_phase", clips == 0 ? "Start failed" : "Check save").apply();
        if (!launchWasPending && clips == 0)
          android.widget.Toast.makeText(this, attention(), android.widget.Toast.LENGTH_LONG).show();
      }
      widgetPhase = "Ready";
      stopForeground(STOP_FOREGROUND_REMOVE);
      try {
        if ((opt("complete_notice", false) || failed) && notifications.areNotificationsEnabled())
          notifications.notify(42,
              new Notification.Builder(this, "complete")
                  .setSmallIcon(R.drawable.ic_camera)
                  .setContentTitle(failed ? Str.t(R.string.recording_needs_attention) : Str.t(R.string.recording_complete))
                  .setContentText(publicResult)
                  .setContentIntent(openApp()).setVisibility(Notification.VISIBILITY_PRIVATE)
                  .setAutoCancel(true).build());
      } catch (SecurityException ignored) {}
      stopSelf();
      MediaFiles.fileOperation.set(false);
      FolderAccess.pruneLater(this);
      busy = false;
      activePreset = null;
      RecorderWidget.refresh(this);
    });
  }

  private static String describe(Exception e) {
    return e.getClass().getSimpleName() + ": " + e.getMessage();
  }

  @Override
  public void onDestroy() {
    if (work != null)
      work.post(
          () -> {
            if (!ending && busy && cfg != null) finishClip(Str.t(R.string.service_closed), true, false);
            closeCapture();
            releaseDnd();
            saves.shutdown();
            thread.quitSafely();
          });
    super.onDestroy();
  }
}
