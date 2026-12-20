// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.*;
import android.util.*;
import java.util.*;

final class RecorderQuality {
  static final String[] ENCODERS = {"h264", "hevc", "mpeg4", "h263"};
  static final String[] ENCODER_LABELS = {"H.264", "HEVC / H.265", "MPEG-4 SP", "H.263"};

  private RecorderQuality() {}

  static CameraCharacteristics selectedCamera(Context c) throws Exception {
    SharedPreferences p = AppSettings.prefs(c);
    CameraManager manager = c.getSystemService(CameraManager.class);
    String id = p.getString("camera", "");
    if (p.getString("camera_api", "camera2").equals("camera1")) return null;
    List<CameraCatalog.Entry> cameras = CameraCatalog.list(c, "camera2", true);
    CameraCatalog.Entry selected = CameraCatalog.find(cameras, id);
    if (selected == null && !cameras.isEmpty()) selected = cameras.get(0);
    if (selected == null) return null;
    return manager.getCameraCharacteristics(selected.physical.isEmpty()
        ? CameraCatalog.logical(selected.id) : selected.physical);
  }

  static Size[] cameraSizes(CameraCharacteristics cc) {
    if (cc == null) return new Size[0];
    StreamConfigurationMap map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
    if (map == null) return new Size[0];
    Size[] sizes = map.getOutputSizes(MediaRecorder.class);
    return sizes == null ? new Size[0] : sizes;
  }

  static MediaCodecInfo.VideoCapabilities capabilities(String encoder, Size size) {
    String mime = CaptureOptions.mime(encoder);
    MediaCodecInfo.VideoCapabilities best = null;
    double bestRate = -1;
    for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
      if (!info.isEncoder()) continue;
      for (String type : info.getSupportedTypes()) {
        if (!type.equalsIgnoreCase(mime)) continue;
        try {
          MediaCodecInfo.VideoCapabilities cap = info.getCapabilitiesForType(type).getVideoCapabilities();
          if (cap == null) continue;
          if (size == null) return cap;
          if (!cap.isSizeSupported(size.getWidth(), size.getHeight())) continue;
          double rate = cap.getSupportedFrameRatesFor(size.getWidth(), size.getHeight()).getUpper();
          if (rate > bestRate) {
            best = cap;
            bestRate = rate;
          }
        } catch (IllegalArgumentException ignored) {}
      }
    }
    return best;
  }

  static Size requestedSize(String raw) {
    if (raw.equals("highest")) return null;
    try {
      return Size.parseSize(raw);
    } catch (IllegalArgumentException e) {
      return new Size(1920, 1080);
    }
  }

  static Size[] usableSizes(Size[] candidates, String encoder) {
    if (candidates == null) return new Size[0];
    ArrayList<Size> sizes = new ArrayList<>();
    for (Size candidate : candidates)
      if (candidate.getWidth() % 2 == 0 && candidate.getHeight() % 2 == 0
          && capabilities(encoder, candidate) != null) sizes.add(candidate);
    return sizes.toArray(new Size[0]);
  }

  static int cameraMaximum(CameraCharacteristics cc, Size size) {
    int fps = 30;
    Range<Integer>[] ranges = cc.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
    if (ranges != null && ranges.length > 0) {
      fps = 1;
      for (Range<Integer> range : ranges) fps = Math.max(fps, range.getUpper());
    }
    if (size == null) return fps;
    StreamConfigurationMap map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
    if (map == null) return fps;
    try {
      long duration = map.getOutputMinFrameDuration(MediaRecorder.class, size);
      if (duration > 0) fps = Math.min(fps, (int) Math.floor(1_000_000_000d / duration + 0.10));
    } catch (IllegalArgumentException ignored) {}
    return Math.max(1, fps);
  }

  static final class FrameChoice {
    final int rate;
    final Range<Integer> cameraRange;
    FrameChoice(int rate, Range<Integer> cameraRange) { this.rate = rate; this.cameraRange = cameraRange; }
  }

  static FrameChoice frameChoice(CameraCharacteristics cc, Size size,
      MediaCodecInfo.VideoCapabilities codec, int request, int[] legacy) {
    int preferred = request > 0 ? request : 30;
    int min = 1, max = cc == null ? 120 : cameraMaximum(cc, size);
    if (codec != null && size != null) {
      Range<Double> limits = codec.getSupportedFrameRatesFor(size.getWidth(), size.getHeight());
      min = Math.max(min, (int) Math.ceil(limits.getLower()));
      max = Math.min(max, (int) Math.floor(limits.getUpper()));
    }
    if (legacy != null) {
      min = Math.max(min, (legacy[0] + 999) / 1000);
      max = Math.min(max, legacy[1] / 1000);
    }
    if (max < min) return null;
    Range<Integer>[] ranges = cc == null ? null : cc.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
    if (ranges == null || ranges.length == 0)
      return new FrameChoice(Math.max(min, Math.min(preferred, max)), null);
    FrameChoice best = null;
    int cost = Integer.MAX_VALUE;
    for (Range<Integer> range : ranges) {
      int lo = Math.max(min, range.getLower()), hi = Math.min(max, range.getUpper());
      if (hi < lo) continue;
      int rate = Math.max(lo, Math.min(hi, preferred));
      int distance = Math.abs(rate - preferred) * 1000 + (range.getUpper() - range.getLower());
      if (distance < cost) { cost = distance; best = new FrameChoice(rate, range); }
    }
    return best;
  }

  static int targetBits(Size size, int fps, String encoder) {
    double bitsPerPixel = "hevc".equals(encoder) ? 0.095 : 0.155;
    double rate = (double) size.getWidth() * size.getHeight() * fps * bitsPerPixel;
    return (int) Math.min(80_000_000, Math.max(1_400_000, rate));
  }
}
