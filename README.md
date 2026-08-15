# AnemiaScreen — Android app

Non-invasive anemia screening from a palpebral-conjunctiva photograph.
Java, offline, no server.

---

## Open it

1. **Android Studio → Open** → select this `AnemiaScreenApp` folder (not the parent).
2. Let Gradle sync. It downloads OpenCV 4.10 from Maven Central — needs internet the first time only.
3. Plug in a phone (USB debugging on) → **Run**.

`minSdk 24` (Android 7.0), `targetSdk 34`. VS Code works for editing, but the build/run cycle needs Android Studio or `./gradlew assembleDebug`.

---

## Build an APK for GitHub Releases

```
gradlew.bat assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk` — attach that to a GitHub
Release. A debug APK installs fine on any phone; it is not tied to the Play Store.

Expect roughly **50-60 MB**, most of it OpenCV's native libraries. To cut that
down, add ABI splits to `app/build.gradle` and upload the `arm64-v8a` APK only —
that covers essentially every phone made since 2017:

```groovy
android {
    splits { abi { enable true; reset(); include 'arm64-v8a', 'armeabi-v7a'; universalApk false } }
}
```

If `gradlew.bat` is missing, open the project in Android Studio once — it
generates the wrapper on first sync. (`gradle-wrapper.jar` is binary and is not
committed here; `gradle/wrapper/gradle-wrapper.properties` is.)

---

## For people installing it from GitHub

1. Download the `.apk` from Releases.
2. Android will warn about installing from an unknown source — allow it for your
   browser or file manager.
3. Open the app and read the disclaimer on first launch.

**This is a research prototype, not a medical device.** It was validated on a
clinical dataset, not on phone photos. It can be wrong in both directions, and it
cannot reliably detect severe anemia. Do not use it to decide whether to seek
medical care.

---

## What it does

| Step | Where |
|---|---|
| Locate the conjunctiva (CIE-Lab `a*` ≥ P80 ∧ S>35 ∧ 40<V<250 → morphology → largest component → bbox +8%) | `ml/Preprocess.java` |
| CLAHE on the L channel only, so the chroma that carries pallor survives | `ml/Preprocess.java` |
| Compute the 212-D descriptor | `ml/Features.java`, `ml/Stats.java`, `ml/Texture.java` |
| Random Forest → P(anemic) | `ml/Forest.java` + `assets/rf_model.json` |
| Random Forest regressor → estimated Hb (stored, not displayed) | `ml/Forest.java` + `assets/hb_regressor.json` |
| Verdict, likelihood band, advice | `ml/Screening.java` |

All inference is plain Java over JSON decision trees. There is no TensorFlow Lite,
no ONNX, and no network call — the phone never uploads the photo.

---

## Which model is shipped, and why

The paper's headline model is **RF + Swin-T, 91.5888%**. The app ships the
**colour+texture Random Forest, 87.8505%** (AUC 94.2951%). Two reasons:

* the hybrid's Random Forest was never exported — only the handcrafted one was;
* Swin-T is a 111 MB PyTorch checkpoint, and PyTorch→ONNX→TFLite conversion for
  Swin is fragile and would dominate the APK.

The 3.7-point gap buys a self-contained 9 MB asset bundle that runs offline in
well under a second. If you later want the hybrid on-device, export the hybrid RF
and convert Swin-T separately — the feature pipeline here is already the hard half.

---

## The self-test — run this first on any new device

**Long-press the "AnemiaScreen" title on the home screen.**

Porting 212 features from Python to Java is where an app like this silently loses
accuracy: one wrong histogram bin edge, one percentile interpolated differently,
one off-by-one in the GLCM offsets, and the app keeps returning plausible numbers
that are quietly wrong.

`assets/selftest.json` holds descriptors and forest probabilities that the
**training notebook** computed for four deterministic synthetic images.
`ml/SelfTest.java` regenerates those exact images in Java — including a
bit-exact port of numpy's MT19937 gaussian stream — pushes them through this
pipeline, and reports the largest disagreement.

Expected: **PASSED**, with worst feature drift and probability drift both well
under the 0.02 tolerance. If it fails, the number on screen cannot be trusted;
the dialog names the worst-drifting feature so you know where to look.

Regenerate the reference with `scratchpad/gen_reference.py` if the notebook
pipeline ever changes.

---

## Honest limits — please keep these visible in the UI

* **The result screen reports one number, and everything on it derives from
  that number.** The percentage is P(anemic) from the classifier. The band
  underneath it (Unlikely / Borderline / Likely / Very likely) is that same
  percentage placed against how this model scored the held-out set: the mean
  score of a confirmed non-anemic image (0.4019), the operating threshold
  (0.5622), and the mean score of a confirmed anemic image (0.8131). The
  boundaries are measurements, not round numbers, and the four labels are
  weighted to the width of the range each covers so they line up under the bar.

* **The WHO severity band was removed from the display, on purpose.** It came
  from a *second* model (`hb_regressor.json`, trained on a different cohort,
  Eyes-Defy rather than CP-AnemiC), so it regularly contradicted the percentage
  beside it — 38% next to "Moderate" with nothing on screen explaining why. It
  is also the weakest output in the project: MAE 1.33 g/dL, R² 0.48, WHO 4-band
  accuracy 67%, and it recovered **0 of 9 Severe cases**.

  The tempting alternative — deriving a severity from the classifier score —
  would be worse, not better. A confidence is not a severity; relabelling one as
  the other manufactures a clinical grading the model never produces. So the
  scale says what the number honestly is: how *likely* anemia is. The Hb value
  is still computed and still stored with every saved record, so nothing is lost
  for the write-up; it is simply not presented as a finding.

* **Domain shift — the most important caveat here.** The model was trained on
  CP-AnemiC, whose images are already tightly cropped conjunctiva regions, and
  the automatic localiser cannot bridge that gap: its redness test is
  `a* >= percentile(a*, 80)`, a *relative* threshold, so it returns the reddest
  fifth of whatever it is handed, eye or not. It has no reject option and cannot
  fail — hand it a keyboard and it returns a number.

  Measured on real phone photos: the localiser's output on an untrimmed photo of
  a whole eye scores mean a\* **131-135**, on a red plastic chair **144**. The
  split points inside the 800 trees put the training data between **135 and
  174** (median 154). An untrimmed eye photo is therefore *below everything the
  forest was fitted on*, and the forest answers near its prior — a keyboard and
  two different people's eyes came back at 0.50, 0.44 and 0.45. That is not
  three measurements, it is the same shrug three times. A hand-crop onto the red
  tissue alone moves those same photos to a\* 138-154, inside the training
  range.

  **Do not quote the dataset accuracy as the app's accuracy.** Until it is
  validated on phone captures, treat every number this app prints on a phone
  photo as unverified.

* **Not a diagnosis.** Every screen carries the disclaimer. Keep it there.

---

## Project layout

```
app/src/main/
├── assets/
│   ├── rf_model.json        2.7 MB   800-tree classifier, 212 features
│   ├── hb_regressor.json    6.2 MB   700-tree Hb regressor
│   ├── app_bundle.json               thresholds, bands, reported metrics
│   └── selftest.json         10 KB   Python reference values
├── java/com/zikra/anemiascreen/
│   ├── MainActivity.java             camera / gallery, centred photo card
│   ├── ResultActivity.java           verdict, likelihood scale, advice, save
│   ├── RecordsActivity.java          saved screenings; hold to edit / delete
│   ├── PatientDialog.java            name / age / sex / date form
│   ├── db/
│   │   ├── RecordsDb.java            SQLite register (no Room, no new deps)
│   │   └── ScanRecord.java           one saved screening
│   └── ml/
│       ├── Preprocess.java           ROI + CLAHE
│       ├── Features.java             212-D descriptor
│       ├── Stats.java                numpy/scipy-compatible moments
│       ├── Texture.java              LBP, GLCM, entropy (skimage-compatible)
│       ├── Forest.java               JSON tree inference
│       ├── Screening.java            orchestration, bands, advice
│       └── SelfTest.java             Python-parity harness
└── res/layout/
    ├── activity_main.xml             photo card centred vertically
    ├── activity_result.xml
    ├── activity_records.xml
    ├── item_record.xml
    └── dialog_patient.xml
```

---

## Records

Results are **not** saved automatically — a test scan should not land in the
register. Press **Save to records** on the result screen, fill in name, age, sex
and date, and it is written to a local SQLite database (`anemiascreen.db`) along
with the verdict, the probability, the likelihood band and a 256 px JPEG of the
analysed crop (~20–40 KB per row).

Open the register with the icon at the top-right of the home screen. Tap a row
for its details; **press and hold** for Edit and Delete. Editing changes the
patient details only — the model's output is never rewritten.

The database is plain `SQLiteOpenHelper`, deliberately: no Room, no annotation
processor, no new Gradle dependency.

### Keeping the records

`anemiascreen.db` lives in app-private storage, which Android **erases on
uninstall and on "Clear data"**. Google's auto-backup is not a substitute — for a
sideloaded debug APK it very often never restores. So every change (save, edit,
delete, import) also rewrites a mirror archive:

```
Documents/AnemiaScreen/anemiascreen-records.zip
```

That folder is shared storage: it survives uninstalling the app, and you can
copy it off with a USB cable. On Android 10+ this needs no permission
(MediaStore); on Android 9 and older the app asks for storage permission at the
first save, and declining costs only the mirror.

**Export** on the Records screen writes the same archive anywhere you choose
through the system file picker — Downloads, Drive, email to yourself.
**Import** reads one back; rows already present (same timestamp and probability)
are skipped, so importing twice is harmless.

The archive is deliberately dumb, so it is still readable years from now without
this app:

```
records.csv      name, age, sex, date, timestamp, verdict, probability, band, hb
photos/0001.jpg  the analysed conjunctiva crop for that row
```

`records.csv` opens directly in Excel — that is the file to use when you write
the cohort up.
