package com.esrat.anemiascreen;

import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.exifinterface.media.ExifInterface;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.esrat.anemiascreen.databinding.ActivityMainBinding;
import com.esrat.anemiascreen.ml.Screening;
import com.esrat.anemiascreen.ml.SelfTest;

import org.opencv.android.OpenCVLoader;

import java.io.File;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private ActivityMainBinding ui;
    private Bitmap picked;
    private Uri cameraUri;
    private Screening screening;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private ActivityResultLauncher<Uri> takePicture;
    private ActivityResultLauncher<String> pickImage;
    private ActivityResultLauncher<String> askCamera;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(ui.getRoot());

        if (!OpenCVLoader.initLocal()) {
            toast("OpenCV failed to initialise");
        }

        registerLaunchers();
        showConsentOnce();

        // Loading ~9 MB of JSON trees must not block the first frame.
        pool.execute(() -> {
            try {
                Screening s = new Screening(this);
                main.post(() -> screening = s);
            } catch (Exception e) {
                main.post(() -> toast(getString(R.string.err_model)));
            }
        });

        ui.btnCamera.setOnClickListener(v -> {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                    == PackageManager.PERMISSION_GRANTED) {
                launchCamera();
            } else {
                askCamera.launch(Manifest.permission.CAMERA);
            }
        });

        ui.btnGallery.setOnClickListener(v -> pickImage.launch("image/*"));
        ui.btnAnalyse.setOnClickListener(v -> analyse());
        ui.btnRecords.setOnClickListener(
                v -> startActivity(new Intent(this, RecordsActivity.class)));

        ui.tagline.setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.how_title)
                .setMessage(R.string.how_body)
                .setPositiveButton("Got it", null)
                .show());

        // Long-press the title to verify that this Java port still reproduces
        // the Python pipeline. Worth running once on any new device or after
        // touching Features/Preprocess.
        ui.title.setOnLongClickListener(v -> {
            toast("Running self-test…");
            pool.execute(() -> {
                SelfTest.Report rep = SelfTest.run(this);
                main.post(() -> new MaterialAlertDialogBuilder(this)
                        .setTitle(rep.passed ? "Self-test PASSED" : "Self-test FAILED")
                        .setMessage(rep.detail)
                        .setPositiveButton("Close", null)
                        .show());
            });
            return true;
        });
    }

    /**
     * One-time disclaimer. The app is distributed publicly, so the first person
     * to open it gets no verbal briefing -- the limits have to be stated in the
     * product itself, and acknowledged, before any result is shown.
     */
    private void showConsentOnce() {
        SharedPreferences prefs = getSharedPreferences("com.efty.com.efty.anemiascreen", MODE_PRIVATE);
        if (prefs.getBoolean("consent_v1", false)) return;
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.consent_title)
                .setMessage(R.string.consent_body)
                .setCancelable(false)
                .setPositiveButton(R.string.consent_agree,
                        (d, w) -> prefs.edit().putBoolean("consent_v1", true).apply())
                .setNegativeButton(R.string.consent_exit, (d, w) -> finish())
                .show();
    }

    private void registerLaunchers() {
        takePicture = registerForActivityResult(
                new ActivityResultContracts.TakePicture(), ok -> {
                    if (ok && cameraUri != null) load(cameraUri);
                });

        pickImage = registerForActivityResult(
                new ActivityResultContracts.GetContent(), uri -> {
                    if (uri != null) load(uri);
                });

        askCamera = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> {
                    if (granted) launchCamera();
                    else toast(getString(R.string.perm_camera_denied));
                });
    }

    private void launchCamera() {
        try {
            File dir = new File(getCacheDir(), "images");
            if (!dir.exists() && !dir.mkdirs()) { toast("Cannot open camera storage"); return; }
            File f = new File(dir, "capture.jpg");
            cameraUri = FileProvider.getUriForFile(
                    this, getPackageName() + ".fileprovider", f);
            takePicture.launch(cameraUri);
        } catch (Exception e) {
            toast("Camera unavailable on this device");
        }
    }

    /** Decode with downsampling and honour the EXIF orientation. */
    private void load(Uri uri) {
        pool.execute(() -> {
            Bitmap bmp = null;
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    BitmapFactory.decodeStream(in, null, bounds);
                }
                int sample = 1;
                int longest = Math.max(bounds.outWidth, bounds.outHeight);
                while (longest / sample > 2000) sample *= 2;

                BitmapFactory.Options opt = new BitmapFactory.Options();
                opt.inSampleSize = sample;
                opt.inPreferredConfig = Bitmap.Config.ARGB_8888;
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    bmp = BitmapFactory.decodeStream(in, null, opt);
                }
                if (bmp != null) {
                    try (InputStream in = getContentResolver().openInputStream(uri)) {
                        if (in != null) bmp = applyExif(bmp, new ExifInterface(in));
                    } catch (Exception ignored) { }
                }
            } catch (Exception ignored) { }

            final Bitmap out = bmp;
            main.post(() -> {
                if (out == null) { toast(getString(R.string.err_load)); return; }
                picked = out;
                ui.preview.setImageBitmap(out);
                ui.preview.setVisibility(android.view.View.VISIBLE);
                ui.placeholder.setVisibility(android.view.View.GONE);
                ui.btnAnalyse.setEnabled(true);
            });
        });
    }

    private static Bitmap applyExif(Bitmap src, ExifInterface exif) {
        int o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                                     ExifInterface.ORIENTATION_NORMAL);
        Matrix m = new Matrix();
        switch (o) {
            case ExifInterface.ORIENTATION_ROTATE_90:  m.postRotate(90);  break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(270); break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:   m.postScale(1, -1); break;
            default: return src;
        }
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
    }

    private void analyse() {
        if (picked == null) return;
        if (screening == null) { toast("Model still loading, one moment…"); return; }

        setBusy(true);
        pool.execute(() -> {
            Screening.Result r = null;
            String err = null;
            try {
                r = screening.analyse(picked);
            } catch (Throwable t) {
                err = t.getClass().getSimpleName();
            }
            final Screening.Result res = r;
            final String e = err;
            main.post(() -> {
                setBusy(false);
                if (res == null) { toast("Analysis failed: " + e); return; }
                ResultActivity.show(this, res);
            });
        });
    }

    private void setBusy(boolean busy) {
        ui.busy.setVisibility(busy ? android.view.View.VISIBLE : android.view.View.GONE);
        ui.btnAnalyse.setEnabled(!busy && picked != null);
        ui.btnAnalyse.setText(busy ? R.string.analysing : R.string.btn_analyse);
        ui.btnCamera.setEnabled(!busy);
        ui.btnGallery.setEnabled(!busy);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        pool.shutdownNow();
    }
}
