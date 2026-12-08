# Developing the Android app

Gradle project in `android/` (Kotlin, Compose, minSdk 33, targetSdk 34, compileSdk 37).
Dependency versions live only in `android/gradle/libs.versions.toml`.

## Installing the environment (WSL, no sudo)

1. JDK 17 (Eclipse Temurin) from a tarball into `~/.local/share/jdk-17`:
   ```bash
   curl -L -o jdk.tgz "https://api.adoptium.net/v3/binary/latest/17/ga/linux/x64/jdk/hotspot/normal/eclipse"
   mkdir x && tar xzf jdk.tgz -C x && mv x/jdk-* ~/.local/share/jdk-17
   ```
2. SDK command-line tools into `~/Android/Sdk/cmdline-tools/latest`
   (zip `commandlinetools-linux-*_latest.zip` from https://developer.android.com/studio, section "Command line tools only").
3. Variables in `~/.bashrc`:
   ```bash
   export JAVA_HOME="$HOME/.local/share/jdk-17"
   export ANDROID_HOME="$HOME/Android/Sdk"
   export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
   ```
4. Packages and licences:
   ```bash
   yes | sdkmanager --licenses
   sdkmanager "platform-tools" "platforms;android-34" "platforms;android-37.0" "build-tools;34.0.0"
   ```
   (`android-37.0` is needed as compileSdk because current Compose/OkHttp require it; targetSdk is still 34.)
5. `android/local.properties` with `sdk.dir=/home/<user>/Android/Sdk` (not versioned).

## Build and test

```bash
cd android
./gradlew test assembleDebug     # unit tests + debug APK
./gradlew assembleRelease        # signed release APK (if the keystore exists)
```

Outputs: `android/app/build/outputs/apk/debug/app-debug.apk` and `.../release/app-release.apk`.

## Release signing

The keystore is at `~/.android-keys/car-trace.jks` and its details in
`~/.android-keys/car-trace.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`).
Both are outside the repo, with permissions 600. If the properties file does not exist,
the build works and the release APK is left unsigned. Back up the keystore:
without it, updates signed with the same key cannot be published.

## Installing the APK on the tablet

- **USB / storage**: copy `app-release.apk` to the tablet, open it from the file manager and allow
  "installing unknown apps" for that app.
- **adb over Wi-Fi**: on the tablet turn on Developer options > Wireless debugging and pair:
  ```bash
  adb pair <ip>:<pairing-port>
  adb connect <ip>:<port>
  adb install -r android/app/build/outputs/apk/release/app-release.apk
  ```
