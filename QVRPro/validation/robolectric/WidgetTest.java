// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.app.Application;
import android.appwidget.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.view.View;
import android.widget.*;
import android.os.Bundle;
import java.io.*;
import java.lang.reflect.Field;
import org.json.JSONObject;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowAppWidgetManager;
import org.robolectric.shadow.api.Shadow;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, application=Application.class, qualifiers="en-rGB-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class WidgetTest {
  private Context c;
  private AppWidgetManager manager;
  private ShadowAppWidgetManager host;
  private SharedPreferences prefs;
  private Field owner;
  private int id, other;
  private final boolean baseline = Boolean.getBoolean("baseline");
  private static final String NAME = "My Music", CUSTOM = "preset-one";
  private String name = NAME;

  @Before public void install() throws Exception {
    c = RuntimeEnvironment.getApplication();
    Str.init(c);
    prefs = AppSettings.prefs(c);
    AppSettings.initialise(c);
    owner = RecordingService.class.getDeclaredField("activePreset");
    owner.setAccessible(true);
    manager = AppWidgetManager.getInstance(c);
    host = Shadow.extract(manager);
    id = host.createWidget(RecorderWidget.class, R.layout.recorder_widget);
    other = host.createWidget(RecorderWidget.class, R.layout.recorder_widget);
    prefs.edit().putString("widget_" + id, CUSTOM).putString("widget_" + other,"front").commit();
    IconStore.save(c, new JSONObject().put("id",CUSTOM).put("name",NAME).put("builtin","music").put("type","back"));
    IconStore.save(c, new JSONObject().put("id","front").put("name","Desk").put("builtin","calendar").put("type","front"));
  }

  private void check(String phase, String kind) throws Exception {
    View v = host.getViewFor(id);
    String caption = ((TextView) v.findViewById(R.id.widget_label)).getText().toString();
    ImageView image = v.findViewById(R.id.widget_icon);
    String description = image.getContentDescription().toString();
    String translated = RecordingService.phaseLabel(phase);
    System.out.println("Widget " + phase + " => " + caption + " / " + description);
    assertEquals(baseline && !phase.isEmpty() ? translated : name, caption);
    assertTrue(description.startsWith(name));
    if (!phase.isEmpty()) assertTrue(description.contains(translated));
    String otherCaption = baseline && RecordingService.ownsPreset("front")
        ? RecordingService.phaseLabel(RecordingService.widgetPhase) : "Desk";
    assertEquals(otherCaption, ((TextView)host.getViewFor(other).findViewById(R.id.widget_label)).getText().toString());
    assertEquals(name, IconStore.get(c, CUSTOM).getString("name"));
    Bitmap b = ((BitmapDrawable)image.getDrawable()).getBitmap();
    if (kind.equals("stop")) {
      assertEquals(0xffffffff,b.getPixel(302,70));
      assertEquals(RecordingService.recording ? 0xffe64452 : 0xffaa6800,b.getPixel(284,42));
    } else if (kind.equals("warn") && !baseline) {
      assertEquals(0xffaa6800,b.getPixel(284,42));
      assertEquals(0xffffffff,b.getPixel(314,96));
      assertNotEquals(0xffffffff,b.getPixel(302,70));
    } else {
      assertNotEquals(0xffaa6800,b.getPixel(284,42));
      assertNotEquals(0xffe64452,b.getPixel(284,42));
    }
    if (System.getProperty("capture") != null && NAME.equals(name) && Str.language().isEmpty()) {
      v.measure(View.MeasureSpec.makeMeasureSpec(300,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(325,View.MeasureSpec.EXACTLY));
      v.layout(0,0,300,325);
      Bitmap frame = Bitmap.createBitmap(300,325,Bitmap.Config.ARGB_8888);
      frame.eraseColor(0xff121420);
      v.draw(new Canvas(frame));
      String file = phase.isEmpty() ? "Idle" : phase.replace(" ","_");
      try (FileOutputStream f = new FileOutputStream(System.getProperty("capture")+"/"+file+".png")){
        frame.compress(Bitmap.CompressFormat.PNG,100,f);
      }
    }
  }

  private void state(String phase, String preset) throws Exception {
    owner.set(null,preset);
    RecordingService.busy = preset != null;
    RecordingService.recording = phase.equals("Recording") || phase.equals("Paused");
    RecordingService.paused = phase.equals("Paused");
    RecordingService.widgetPhase = phase;
    RecorderWidget.refresh(c);
  }

  @Test public void transitions() throws Exception {
    check("", "idle");
    for (String s : new String[]{"Starting","Recording","Paused","Recording","Saving"}) {
      state(s, CUSTOM);
      check(s,"stop");
    }
    state("Ready",null);
    check("","idle");
    for (String error : new String[]{"Start failed","Check save"}) {
      prefs.edit().putString("failed_preset",CUSTOM).putString("failed_phase",error).commit();
      RecorderWidget.refresh(c);
      check(error,"warn");
      RemoteViews stale = new RemoteViews(c.getPackageName(), R.layout.recorder_widget);
      stale.setTextViewText(R.id.widget_label, "Stale caption");
      manager.updateAppWidget(id, stale);
      assertEquals("Stale caption", ((TextView)host.getViewFor(id).findViewById(R.id.widget_label)).getText().toString());
      new RecorderWidget().onReceive(c,new Intent(Intent.ACTION_MY_PACKAGE_REPLACED));
      check(error,"warn");
    }
    prefs.edit().remove("failed_preset").commit();
    state("Recording","front");
    check("", "idle");
    state("Recording", CUSTOM);
    for(String lang : Str.LANGUAGES) {
      prefs.edit().putString("app_language",lang).commit();
      RecorderWidget.refresh(c);
      check("Recording","stop");
    }
    name = "音楽 02";
    IconStore.save(c, IconStore.get(c,CUSTOM).put("name",name));
    check("Recording","stop");
    for(int n : new int[]{75,100,135}) {
      IconStore.save(c, IconStore.get(c,CUSTOM).put("widget_scale",n));
      new RecorderWidget().onAppWidgetOptionsChanged(c,manager,id,new Bundle());
      check("Recording","stop");
    }
    state("Ready",null);
    check("","idle");
  }

  @Test public void tapWithoutCamera() throws Exception {
    org.robolectric.shadows.ShadowApplication app = Shadow.extract(c);
    app.denyPermissions(android.Manifest.permission.CAMERA, android.Manifest.permission.RECORD_AUDIO);
    state("Ready", null);
    assertTrue(host.getViewFor(id).findViewById(R.id.widget_root).performClick());
    org.robolectric.shadows.ShadowLooper.idleMainLooper();
    Intent started = app.getNextStartedService();
    assertNotNull(started);
    assertEquals(RecordingService.TOGGLE, started.getAction());
    assertEquals(CUSTOM, started.getStringExtra("preset"));
    assertEquals(new ComponentName(c,RecordingService.class), started.getComponent());
    org.robolectric.android.controller.ServiceController<RecordingService> sc =
            Robolectric.buildService(RecordingService.class, started).create();
    try {
      sc.get().onStartCommand(started,0,1);
      assertFalse(RecordingService.busy);
      assertEquals(CUSTOM, prefs.getString("failed_preset",""));
      assertEquals("Start failed", prefs.getString("failed_phase",""));
      check("Start failed","warn");
    } finally {
      sc.destroy();
    }
  }
}
