// SPDX-License-Identifier: GPL-3.0-only
// QVR Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.qvrpro;

import android.app.*;
import android.content.*;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.*;
import android.text.*;
import android.text.method.PasswordTransformationMethod;
import android.view.*;
import android.widget.*;
import java.security.PrivateKey;
import java.util.Arrays;
import java.util.concurrent.*;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;

/** One app-wide access session, independent of the foreground recorder. */
public final class Security {
  static final int DEFAULT_LOCK_SECONDS = 30;
  static final int[] LOCK_SECONDS = {0, 30, 60, 300};
  static String[] lockLabels() {
    return new String[] {Str.t(R.string.immediately), Str.t(R.string.after_30_seconds), Str.t(R.string.after_1_minute), Str.t(R.string.after_5_minutes)};
  }
  private static final Handler MAIN = new Handler(Looper.getMainLooper());
  private static final ExecutorService KEYS = Executors.newSingleThreadExecutor();
  private static final Runnable AUTO_LOCK = () -> lock(null);
  private static volatile PrivateKey sessionKey;
  private static final java.util.concurrent.atomic.AtomicLong ACCESS_GENERATION =
      new java.util.concurrent.atomic.AtomicLong();
  private static int visiblePages;
  private static boolean initialized;
  private static boolean changingPassword;

  static void register(Application app) {
    if (initialized) return;
    initialized = true;
    app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
      @Override public void onActivityStarted(Activity a) {
        if (a instanceof QuickStartActivity) return;
        ++visiblePages;
        MAIN.removeCallbacks(AUTO_LOCK);
      }
      @Override public void onActivityStopped(Activity a) {
        if (a instanceof QuickStartActivity) return;
        if (--visiblePages != 0) return;
        if (changingPassword) {
          lock(a);
          return;
        }
        if (!enabled(a)) return;
        int delay = AppSettings.prefs(a).getInt("auto_lock", DEFAULT_LOCK_SECONDS);
        // Briefly coalesce the activity callbacks for an in-app transition or rotation.
        MAIN.postDelayed(AUTO_LOCK, delay == 0 ? 150L : delay * 1000L);
      }
      @Override public void onActivityCreated(Activity a, Bundle b) {}
      @Override public void onActivityResumed(Activity a) {}
      @Override public void onActivityPaused(Activity a) {}
      @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
      @Override public void onActivityDestroyed(Activity a) {}
    });
    BroadcastReceiver screen = new BroadcastReceiver() {
      @Override public void onReceive(Context c, Intent i) { lock(c); }
    };
    IntentFilter screenOff = new IntentFilter(Intent.ACTION_SCREEN_OFF);
    if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(screen, screenOff, Context.RECEIVER_NOT_EXPORTED);
    else app.registerReceiver(screen, screenOff);
  }

  static void warmUp(Context c) {
    Context app = c.getApplicationContext();
    KEYS.execute(() -> {
      try { VaultKeys.publicKey(app); }
      catch (Exception e) { android.util.Log.w("QVRPro", Str.t(R.string.private_recording_key_unavailable), e); }
    });
  }

  static boolean enabled(Context c) {
    return VaultKeys.prefs(c).getBoolean("password", false);
  }

  static boolean canRead(Context c) {
    return !enabled(c) || sessionKey != null;
  }

  static PrivateKey readKey(Context c) throws Exception {
    if (!enabled(c)) return VaultKeys.privateKey(c, null);
    PrivateKey key = sessionKey;
    if (key == null) throw new java.io.IOException(Str.t(R.string.unlock_qvr_pro_first_2));
    return key;
  }

  static final class Session {
    private final Context app;
    private final long authorisedGeneration;
    private final boolean authorised;
    Session(Context context) {
      app = context.getApplicationContext();
      authorisedGeneration = generation();
      authorised = canRead(app);
    }
    boolean valid() {
      boolean readable = canRead(app);
      return AccessPolicy.currentSession(authorised, authorisedGeneration, generation(), readable);
    }
    void require() throws java.io.IOException {
      if (!valid()) throw new java.io.IOException(Str.t(R.string.qvr_pro_locked_during_the_operation));
    }
  }

  static Session session(Context c) { return new Session(c); }

  static long generation() { return ACCESS_GENERATION.get(); }

  static void lock(Context c) {
    MAIN.removeCallbacks(AUTO_LOCK);
    sessionKey = null;
    ACCESS_GENERATION.incrementAndGet();
  }

  static String autoLockLabel(Context c) {
    int value = AppSettings.prefs(c).getInt("auto_lock", DEFAULT_LOCK_SECONDS);
    for (int i = 0; i < LOCK_SECONDS.length; i++)
      if (LOCK_SECONDS[i] == value) return lockLabels()[i];
    return lockLabels()[1];
  }

  static boolean biometricEnabled(Context c) {
    return VaultKeys.prefs(c).contains("bio_key");
  }

  static boolean biometricAvailable(Context c) {
    BiometricManager manager = c.getSystemService(BiometricManager.class);
    if (manager == null) return false;
    return Build.VERSION.SDK_INT >= 30
        ? manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            == BiometricManager.BIOMETRIC_SUCCESS
        : manager.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS;
  }

  private static LinearLayout fields(Activity a) {
    LinearLayout box = new LinearLayout(a);
    box.setOrientation(LinearLayout.VERTICAL);
    int pad = (int) (24 * a.getResources().getDisplayMetrics().density);
    box.setPadding(pad, pad / 2, pad, 0);
    return box;
  }

  private static EditText field(LinearLayout parent, String hint) {
    EditText input = new EditText(parent.getContext());
    input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    input.setSingleLine(true);
    input.setTransformationMethod(PasswordTransformationMethod.getInstance());
    input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
    input.setFilters(new InputFilter[] {new InputFilter.LengthFilter(256)});
    input.setHint(hint);
    LinearLayout row = new LinearLayout(parent.getContext());
    row.setGravity(android.view.Gravity.CENTER_VERTICAL);
    row.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
    android.widget.ToggleButton reveal = new android.widget.ToggleButton(parent.getContext());
    reveal.setTextOn(Str.t(R.string.hide_2));
    reveal.setTextOff(Str.t(R.string.show_3));
    reveal.setChecked(false);
    reveal.setContentDescription(Str.f(R.string.show_2, hint));
    reveal.setOnCheckedChangeListener((button, checked) -> {
      int start = input.getSelectionStart(), end = input.getSelectionEnd();
      input.setTransformationMethod(checked ? null : PasswordTransformationMethod.getInstance());
      if (start >= 0 && end >= 0) input.setSelection(start, end);
      reveal.setContentDescription((checked ? Str.t(R.string.hide) : Str.t(R.string.show)) + hint);
    });
    row.addView(reveal, -2, -2);
    parent.addView(row, -1, -2);
    return input;
  }

  private static void protect(AlertDialog dialog) {
    dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
  }

  private static char[] take(EditText field) {
    Editable text = field.getText();
    char[] password = new char[text.length()];
    TextUtils.getChars(text, 0, text.length(), password, 0);
    field.getText().clear();
    return password;
  }

  private static String seconds(long ms) {
    long seconds = (ms + 999) / 1000;
    return seconds >= 60 ? Str.f(R.string.min, ((seconds + 59) / 60)) : Str.f(R.string.sec, seconds);
  }

  private interface AuthWork { PrivateKey run(char[] password) throws Exception; }

  private static void run(Activity a, AlertDialog dialog, EditText field, AuthWork action,
      java.util.function.Consumer<PrivateKey> complete, Runnable cleanup) {
    Button submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
    submit.setEnabled(false);
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
    dialog.setCancelable(false);
    char[] password = take(field);
    long generation = generation();
    Context c = a.getApplicationContext();
    KEYS.execute(() -> {
      PrivateKey key = null;
      String error = null;
      try {
        long wait = VaultKeys.waitMs(c);
        if (wait > 0) error = Str.f(R.string.try_again_in, seconds(wait));
        else {
          key = action.run(password);
          VaultKeys.success(c);
        }
      } catch (AEADBadTagException e) {
        try {
          VaultKeys.failure(c);
          long wait = VaultKeys.waitMs(c);
          error = wait > 0 ? Str.f(R.string.wrong_password_try_again_in, seconds(wait)) : Str.t(R.string.wrong_password);
        } catch (Exception ignored) {
          error = Str.t(R.string.could_not_update_the_password_retry);
        }
      } catch (Exception e) {
        error = e.getMessage() == null ? Str.t(R.string.the_recording_key_could_not_be) : e.getMessage();
      } finally {
        Arrays.fill(password, '\0');
        cleanup.run();
      }
      PrivateKey result = key;
      String message = error;
      MAIN.post(() -> {
        if (a.isDestroyed() || !dialog.isShowing() || generation != generation() || visiblePages == 0) {
          if (dialog.isShowing()) dialog.dismiss();
          return;
        }
        submit.setEnabled(true);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
        dialog.setCancelable(true);
        if (message != null) field.setError(message);
        else {
          dialog.dismiss();
          complete.accept(result);
        }
      });
    });
  }

  static AlertDialog unlock(Activity a, Runnable done) {
    LinearLayout group = fields(a);
    EditText password = field(group, Str.t(R.string.password));
    boolean bio = biometricEnabled(a) && biometricAvailable(a);
    AlertDialog.Builder builder = new AlertDialog.Builder(a).setTitle(Str.t(R.string.unlock_qvr_pro))
        .setView(group).setNegativeButton(Str.t(R.string.cancel), (d, w) -> d.cancel())
        .setPositiveButton(Str.t(R.string.unlock), null);
    if (bio) builder.setNeutralButton(Str.t(R.string.use_biometrics), null);
    AlertDialog dialog = builder.create();
    CancellationSignal cancel = new CancellationSignal();
    dialog.setOnDismissListener(d -> cancel.cancel());
    dialog.show();
    protect(dialog);
    Runnable submit = () -> run(a, dialog, password, p -> VaultKeys.privateKey(a, p), key -> {
      sessionKey = key;
      done.run();
    }, () -> {});
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> submit.run());
    password.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
    password.setOnEditorActionListener((v, id, event) -> {
      if (id != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
      if (dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled()) submit.run();
      return true;
    });
    if (bio) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
      if (!dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled()) return;
      try {
        long generation = generation();
        prompt(a, false, cancel, cipher -> {
          if (!dialog.isShowing() || a.isDestroyed() || visiblePages == 0 || generation != generation()) return;
          sessionKey = VaultKeys.biometricKey(a, cipher);
          dialog.dismiss();
          done.run();
        });
      } catch (Exception e) {
        password.setError(Str.t(R.string.biometrics_unavailable_use_your_password));
      }
    });
    return dialog;
  }

  static void change(Activity a, Runnable done) { change(a, false, done); }
  static void disable(Activity a, Runnable done) { change(a, true, done); }

  private static void change(Activity a, boolean disable, Runnable done) {
    boolean current = enabled(a);
    LinearLayout group = fields(a);
    EditText prior = current ? field(group, Str.t(R.string.current_password)) : null;
    EditText next = disable ? null : field(group, Str.t(R.string.new_password_at_least_8_characters));
    EditText confirm = disable ? null : field(group, Str.t(R.string.confirm_new_password));
    EditText action = prior == null ? next : prior;
    AlertDialog dialog = new AlertDialog.Builder(a)
        .setTitle(disable ? Str.t(R.string.turn_off_password) : current ? Str.t(R.string.change_password) : Str.t(R.string.turn_on_password))
        .setView(group).setNegativeButton(Str.t(R.string.cancel), null).setPositiveButton(Str.t(R.string.save), null).show();
    protect(dialog);
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
      if (next != null && (next.length() < 8 || !TextUtils.equals(next.getText(), confirm.getText()))) {
        next.setError(next.length() < 8 ? Str.t(R.string.use_at_least_8_characters) : Str.t(R.string.passwords_do_not_match));
        return;
      }
      char[] replacement = next == null ? null : take(next);
      if (confirm != null) confirm.getText().clear();
      changingPassword = true;
      run(a, dialog, action, password -> {
        PrivateKey key = VaultKeys.privateKey(a, current ? password : null);
        MediaFiles.changePassword(a, key, replacement);
        return key;
      }, key -> {
        ACCESS_GENERATION.incrementAndGet();
        sessionKey = disable ? null : key;
        if (!disable) {
          a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } else a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        done.run();
      }, () -> {
        if (replacement != null) Arrays.fill(replacement, '\0');
        MAIN.post(() -> changingPassword = false);
      });
    });
  }

  private interface BiometricWork { void use(Cipher cipher) throws Exception; }

  private static void prompt(Activity a, boolean enrol, CancellationSignal cancellation,
      BiometricWork done) throws Exception {
    Cipher cipher = VaultKeys.biometricCipher(a, enrol);
    BiometricPrompt.Builder builder = new BiometricPrompt.Builder(a)
        .setTitle(enrol ? Str.t(R.string.turn_on_biometric_unlock) : Str.t(R.string.unlock_qvr_pro))
        .setNegativeButton(Str.t(R.string.cancel), a.getMainExecutor(), (d, w) -> {});
    if (Build.VERSION.SDK_INT >= 30)
      builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
    builder.build().authenticate(new BiometricPrompt.CryptoObject(cipher), cancellation,
        a.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
          @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
            try { done.use(result.getCryptoObject().getCipher()); }
            catch (Exception e) {
              Toast.makeText(a, Str.t(R.string.biometric_unlock_could_not_be_completed), Toast.LENGTH_SHORT).show();
            }
          }
        });
  }

  static void setBiometrics(Activity a, boolean on, Runnable done) {
    try {
      if (!on) {
        VaultKeys.forgetBiometric(a);
        done.run();
        return;
      }
      if (!biometricAvailable(a)) {
        Toast.makeText(a, Str.t(R.string.no_supported_fingerprint_or_face_unlock), Toast.LENGTH_LONG).show();
        return;
      }
      long generation = generation();
      prompt(a, true, new CancellationSignal(), cipher -> {
        if (a.isDestroyed() || visiblePages == 0 || generation != generation()) return;
        VaultKeys.enrolBiometric(a, cipher, readKey(a));
        done.run();
      });
    } catch (Exception e) {
      Toast.makeText(a, Str.t(R.string.biometrics_could_not_be_changed), Toast.LENGTH_LONG).show();
    }
  }
}
