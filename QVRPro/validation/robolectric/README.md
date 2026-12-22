# Widget and About regression tests

These host tests are separate from the Android application and the validation APK. They use the SDK build's compiled Java classes, an APK's compiled resources and native graphics in Robolectric. The suite simulates the app's recording states, sends a package replacement broadcast over a stale caption, checks the rendered bitmap and spoken status, and exercises a widget click through to the recording service with camera and audio permissions denied.

1. Build the release as described in the top-level README. For an unsigned build, set WIDGET_TEST_APK to the absolute path of build-sdk/aligned.apk.
2. Use JDK 21. Set WIDGET_TEST_CP to an absolute Java classpath containing JUnit 4.13.2, Robolectric 4.15.1 and their runtime dependencies. Include the native runtime and the classes.jar files from AndroidX Test monitor and Espresso idling resource AARs. A single directory of jars with a trailing /* works.
3. Set ROBOLECTRIC_SDK_DIR to the directory containing android-all-instrumented-15-robolectric-12650502-i7.jar. Run ./validation/robolectric/run.sh from the project root.

The tests run offline after the dependencies are prepared. Rendered examples are in build-tests/widget/frames. My Music and Desk are test names only. The test class also supports the system property -Dbaseline=true when separately run against the compiled 1.0.9 code and resources to confirm its prior behaviour.

AboutTest launches Settings and the main activity at 360 dp, checks the exact developer credit, and taps both More apps entries and Check for updates in each of the eight app languages. Each tap must emit one browsable HTTPS intent to the correct destination. The test also checks the website, privacy and source links in English. It renders the English About section to About.png. No real browser or camera is required.
