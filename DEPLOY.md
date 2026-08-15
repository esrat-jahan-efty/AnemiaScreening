# Running AnemiaScreen on your phone

---

## 0. Check your Android Studio version first

**Help → About.** You need **Koala (2024.1.1) or newer**, because this project
uses Android Gradle Plugin 8.5.2.

If yours is older, don't upgrade just for this — open `build.gradle` (the one in
the project root) and downgrade instead:

```groovy
plugins {
    id 'com.android.application' version '8.1.4' apply false   // was 8.5.2
}
```

and in `gradle/wrapper/gradle-wrapper.properties`:

```
distributionUrl=https\://services.gradle.org/distributions/gradle-8.0-bin.zip
```

---

## 1. Open the project

**File → Open** → select the **`AnemiaScreenApp`** folder.

Pick that exact folder — not `PAPER_FINAL_ANEMIA` above it, and not `app` inside
it. Android Studio looks for `settings.gradle`, which lives in `AnemiaScreenApp`.

---

## 2. Let Gradle sync

It runs automatically. First sync takes 3–10 minutes: it downloads Gradle,
AndroidX, Material, and OpenCV 4.10 (~40 MB of native libraries).

**You need internet for this sync.** After it succeeds everything is cached and
the app itself never touches the network.

If the wrapper is missing, Android Studio regenerates it silently — that's
expected, `gradle-wrapper.jar` is binary and isn't committed.

---

## 3. Put your phone in developer mode

On the phone:

1. **Settings → About phone**
2. Tap **Build number** seven times — it says "You are now a developer"
3. Back out to **Settings → System → Developer options**
4. Turn on **USB debugging**
5. Connect the USB cable, then tap **Allow** on the "Allow USB debugging?" prompt

Use a cable that carries data. Charge-only cables are a common time-waster here —
if the phone charges but never appears in Android Studio, swap the cable first.

---

## 4. Run

Your phone should now appear in the device dropdown in the toolbar. Select it and
press **Run ▶** (or Shift+F10).

First install takes a minute. The app launches straight into the disclaimer.

---

## 5. Verify the port before you trust any number

**Long-press the "AnemiaScreen" title on the home screen.**

This replays four images that the training notebook computed reference values
for, through the Java pipeline on your actual phone, and compares. You want
**Self-test PASSED**.

If it fails, the dialog names the worst-drifting feature. Send me that and I'll
fix it — a failure means the on-screen result is not the model you trained.

---

## Troubleshooting

**"Could not find org.opencv:opencv:4.10.0"**
No internet during sync, or a proxy is blocking Maven Central. The artifact does
exist (verified). Try **File → Invalidate Caches → Invalidate and Restart**.

**"Unsupported class file major version" / JDK errors**
**File → Settings → Build → Build Tools → Gradle → Gradle JDK** → choose the
bundled **JetBrains Runtime 17**. The project targets Java 17.

**"Installation failed: INSTALL_FAILED_USER_RESTRICTED"** (common on Xiaomi/Redmi)
In Developer options, also enable **Install via USB** and turn off **MIUI
optimisation**.

**Phone not listed**
Try another USB port and a data-capable cable. Then re-tap "Allow USB debugging"
on the phone — the prompt sometimes appears behind the lock screen.

**App installs but crashes on launch**
Open **Logcat** in Android Studio, filter to `AnemiaScreen`, and send me the red
stack trace.

**Emulator instead of a phone?**
Gallery works; the emulator camera renders a fake scene, so it's useless for real
screening. Test on hardware.

---

## Wireless, if the cable is a nuisance

Android 11+: Developer options → **Wireless debugging** → *Pair device with
pairing code*, then in Android Studio use the **Pair Devices Using Wi-Fi** entry
in the device dropdown.
