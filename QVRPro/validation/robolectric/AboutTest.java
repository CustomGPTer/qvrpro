// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.app.Application;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowApplication;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, application=Application.class, qualifiers="en-rGB-w360dp-h780dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class AboutTest {
  private static final String CREDIT = "Developed by Jonathan Jackson ©";
  private static final String HOME = "https://torusapps.com";
  private static final String PAGE = "https://torusapps.com/qvrpro/";
  private SharedPreferences prefs;
  private ShadowApplication app;

  @Before public void prepare() {
    Application c = RuntimeEnvironment.getApplication();
    Str.init(c);
    AppSettings.initialise(c);
    prefs = AppSettings.prefs(c);
    app = Shadow.extract(c);
    MainActivity.openingOff = true;
  }

  @After public void reset() { MainActivity.openingOff = false; }

  private static TextView find(View v, String text) {
    if (v instanceof TextView && text.contentEquals(((TextView)v).getText())) return (TextView)v;
    if (v instanceof ViewGroup) {
      ViewGroup group = (ViewGroup)v;
      for (int i=0; i<group.getChildCount(); i++) {
        TextView child = find(group.getChildAt(i),text);
        if (child != null) return child;
      }
    }
    return null;
  }

  private static TextView requireText(View v, String text) {
    TextView found = find(v,text);
    assertNotNull(text, found);
    assertEquals(View.VISIBLE,found.getVisibility());
    return found;
  }

  private void tap(UiActivity a, int title, String url) {
    View row = requireText(a.body, Str.t(title));
    while (!row.isClickable() && row.getParent() instanceof View) row = (View)row.getParent();
    assertTrue(row.performClick());
    Intent launched = app.getNextStartedActivity();
    assertNotNull(launched);
    assertEquals(Intent.ACTION_VIEW, launched.getAction());
    assertTrue(launched.hasCategory(Intent.CATEGORY_BROWSABLE));
    assertEquals(url, launched.getDataString());
    assertNull(launched.getPackage());
    assertNull(launched.getComponent());
    assertNull(app.getNextStartedActivity());
    assertNull(app.getNextStartedService());
  }

  private void inspectAbout(SettingsActivity a, String language) throws Exception {
    int width = a.dp(360);
    a.body.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    a.body.layout(0,0,width,a.body.getMeasuredHeight());
    TextView credit = requireText(a.body,CREDIT);
    TextView start = requireText(a.body,Str.t(R.string.about_qvr_pro).toUpperCase(Locale.UK));
    TextView end = requireText(a.body,Str.t(R.string.help_every_setting_explained).toUpperCase(Locale.UK));
    assertTrue(start.getTop()<credit.getTop() && credit.getBottom()<end.getTop());
    assertEquals(1,credit.getLineCount());
    assertEquals(0,credit.getLayout().getEllipsisCount(0));
    requireText(a.body,Str.f(R.string.installed_version_open_qvr_pro_page,Torus.friendlyVersion(a)));
    if ("en".equals(language) && System.getProperty("capture") != null) {
      int height = end.getTop()-start.getTop();
      Bitmap bmp = Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
      Canvas canvas = new Canvas(bmp);
      canvas.drawColor(a.paper);
      canvas.translate(0,-start.getTop());
      a.body.draw(canvas);
      try (FileOutputStream stream = new FileOutputStream(new File(System.getProperty("capture"),"About.png"))) {
        bmp.compress(Bitmap.CompressFormat.PNG,100,stream);
      }
    }
  }

  @Test public void aboutAndHomeLinks() throws Exception {
    for (String language : Str.LANGUAGES) {
      prefs.edit().putString("app_language",language).commit();
      try (ActivityController<SettingsActivity> settings = Robolectric.buildActivity(SettingsActivity.class).setup()) {
        SettingsActivity a = settings.get();
        inspectAbout(a, language);
        tap(a,R.string.more_apps, HOME);
        tap(a,R.string.check_for_updates, PAGE);
        if ("en".equals(language)) {
          tap(a,R.string.website, HOME);
          tap(a,R.string.open_source_gpl,"https://github.com/CustomGPTer/qvrpro");
          tap(a,R.string.privacy_policy,"https://torusapps.com/privacy/");
        }
      }
      try (ActivityController<MainActivity> main = Robolectric.buildActivity(MainActivity.class).setup()) {
        tap(main.get(),R.string.more_apps, HOME);
      }
      System.out.println("PASS " + language + " developer credit, both More apps rows and update link");
    }
  }
}
