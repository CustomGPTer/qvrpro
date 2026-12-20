// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.content.Context;
import android.hardware.camera2.*;
import android.util.SizeF;
import java.util.*;

public final class CameraCatalog {
  public static final class Entry {
    public String id, label, physical = "";
    public boolean front, rear;

    boolean matchesSide(boolean wantsFront) { return wantsFront ? front : rear; }
    public float equivalentFocalLength;

    Entry(String i, String l, boolean f) {
      id = i;
      label = l;
      front = f;
      rear = !f;
    }
  }

  public static List<Entry> list(Context c, String api, boolean physical) throws Exception {
    ArrayList<Entry> out = new ArrayList<>();
    if (api.equals("camera1")) {
      for (int n = 0; n < android.hardware.Camera.getNumberOfCameras(); n++) {
        android.hardware.Camera.CameraInfo info = new android.hardware.Camera.CameraInfo();
        android.hardware.Camera.getCameraInfo(n, info);
        boolean front = info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT;
        Entry entry = new Entry(
                Integer.toString(n),
                Str.f(R.string.camera_legacy_id, (front ? Str.t(R.string.front) : Str.t(R.string.rear)), n),
                front);
        entry.rear = info.facing == android.hardware.Camera.CameraInfo.CAMERA_FACING_BACK;
        out.add(entry);
      }
      return out;
    }
    CameraManager manager = c.getSystemService(CameraManager.class);
    for (String id : manager.getCameraIdList()) {
      CameraCharacteristics cc = manager.getCameraCharacteristics(id);
      boolean front = isFront(cc);
      boolean rear = Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(cc.get(CameraCharacteristics.LENS_FACING));
      String side = front ? Str.t(R.string.front) : rear ? Str.t(R.string.rear) : Str.t(R.string.external);
      Set<String> physicalIds = cc.getPhysicalCameraIds();
      Entry automatic =
          new Entry(
              id,
              side
                  + (physicalIds.isEmpty() ? Str.t(R.string.camera) : Str.t(R.string.automatic_lenses))
                  + " · ID "
                  + id
                  + (physicalIds.isEmpty() ? focalSuffix(cc) : ""),
              front);
      automatic.rear = rear;
      automatic.equivalentFocalLength = equivalentFocalLength(cc);
      out.add(automatic);
      if (physical && !physicalIds.isEmpty()) {
        LinkedHashMap<String, CameraCharacteristics> details = new LinkedHashMap<>();
        float main = Float.NaN, mainDistance = Float.MAX_VALUE;
        for (String pid : physicalIds) {
          try {
            CameraCharacteristics pc = manager.getCameraCharacteristics(pid);
            details.put(pid, pc);
            float equivalent = equivalentFocalLength(pc);
            if (!Float.isNaN(equivalent) && Math.abs(equivalent - 24f) < mainDistance) {
              main = equivalent;
              mainDistance = Math.abs(equivalent - 24f);
            }
          } catch (Exception ignored) {
            // Some OEMs advertise a physical ID but refuse direct characteristic lookup.
          }
        }
        if (Float.isNaN(main)) main = 24f;
        for (Map.Entry<String, CameraCharacteristics> detail : details.entrySet()) {
          String pid = detail.getKey();
          CameraCharacteristics pc = detail.getValue();
          float equivalent = equivalentFocalLength(pc), zoom = equivalent / main;
          boolean physicalFront = lensFacing(pc, front);
          String kind = zoom < .80f ? "ultra-wide" : zoom > 1.45f ? "telephoto" : "main";
          String zoomText =
              Float.isNaN(equivalent)
                  ? ""
                  : String.format(Locale.UK, " · ~%.1f×", Math.max(.1f, zoom));
          Entry e =
              new Entry(
                  id + "/" + pid,
                  Str.f(R.string.id_via, (physicalFront ? Str.t(R.string.front) : Str.t(R.string.rear)), Str.lensKind(kind), zoomText, pid, id, focalSuffix(pc)),
                  physicalFront);
          Integer lensFacing = pc.get(CameraCharacteristics.LENS_FACING);
          e.rear = lensFacing == null ? automatic.rear : lensFacing == CameraCharacteristics.LENS_FACING_BACK;
          e.physical = pid;
          e.equivalentFocalLength = equivalent;
          out.add(e);
        }
      }
    }
    return out;
  }

  private static boolean isFront(CameraCharacteristics cc) {
    return Integer.valueOf(CameraCharacteristics.LENS_FACING_FRONT)
        .equals(cc.get(CameraCharacteristics.LENS_FACING));
  }

  private static boolean lensFacing(CameraCharacteristics cc, boolean fallback) {
    Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
    return facing == null
        ? fallback
        : Integer.valueOf(CameraCharacteristics.LENS_FACING_FRONT).equals(facing);
  }

  private static float equivalentFocalLength(CameraCharacteristics cc) {
    float[] focal = cc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
    SizeF sensor = cc.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
    if (focal == null || focal.length == 0 || sensor == null || sensor.getWidth() <= 0)
      return Float.NaN;
    return focal[0] * 36f / sensor.getWidth();
  }

  private static String focalSuffix(CameraCharacteristics cc) {
    float equivalent = equivalentFocalLength(cc);
    return Float.isNaN(equivalent)
        ? ""
        : String.format(Locale.UK, Str.t(R.string.t_0f_mm_equivalent), equivalent);
  }

  public static Entry find(List<Entry> entries, String id) {
    if (id == null || id.isEmpty()) return null;
    for (Entry entry : entries) if (entry.id.equals(id)) return entry;
    return null;
  }

  public static Entry defaultForSide(List<Entry> entries, boolean front) {
    for (Entry entry : entries)
      if (entry.matchesSide(front) && entry.physical.isEmpty()) return entry;
    for (Entry entry : entries) if (entry.matchesSide(front)) return entry;
    return null;
  }

  public static String logical(String id) {
    return id == null ? "0" : id.split("/", 2)[0];
  }
}
