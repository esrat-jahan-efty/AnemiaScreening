package com.esrat.anemiascreen;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.esrat.anemiascreen.databinding.ActivityResultBinding;
import com.esrat.anemiascreen.db.Backup;
import com.esrat.anemiascreen.db.RecordsDb;
import com.esrat.anemiascreen.db.ScanRecord;
import com.esrat.anemiascreen.ml.Screening;

import java.io.ByteArrayOutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Presents one screening result.
 *
 * The Result is handed over through a static field rather than an Intent extra:
 * it carries a Bitmap, and large bitmaps blow past the 1 MB Binder transaction
 * limit and crash with TransactionTooLargeException.
 */
public class ResultActivity extends AppCompatActivity {

    /** Longest side of the thumbnail kept with a saved record. */
    private static final int THUMB_PX = 256;

    private static Screening.Result pending;

    private ActivityResultBinding ui;
    private Screening.Result result;
    private boolean saved;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private ActivityResultLauncher<String> askStorage;

    public static void show(Activity from, Screening.Result r) {
        pending = r;
        from.startActivity(new Intent(from, ResultActivity.class));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = ActivityResultBinding.inflate(getLayoutInflater());
        setContentView(ui.getRoot());

        Screening.Result r = pending;
        if (r == null) { finish(); return; }
        result = r;

        // Android 9 and older need the legacy storage permission before the
        // Documents mirror can be written. Asked only at the first save, never
        // at launch, and a refusal costs nothing but that mirror.
        askStorage = registerForActivityResult(
                new ActivityResultContracts.RequestPermission(), granted -> mirror());

        bind(r);
        ui.btnAgain.setOnClickListener(v -> finish());
        ui.btnSave.setOnClickListener(v -> saveToRecords());
    }

    private void bind(Screening.Result r) {
        int tone = toneOf(r.level);
        int toneBg = toneBgOf(r.level);
        int toneColor = ContextCompat.getColor(this, tone);

        ui.headline.setText(r.headline);
        ui.headline.setTextColor(toneColor);
        ui.verdictCard.setCardBackgroundColor(ContextCompat.getColor(this, toneBg));
        ui.verdictCard.setStrokeColor(toneColor);

        double pct = r.probability * 100.0;
        ui.probValue.setText(String.format(Locale.US, "%.2f%%", pct));
        ui.probValue.setTextColor(toneColor);
        ui.probBar.setProgress((int) Math.round(r.probability * 1000));
        ui.probBar.setIndicatorColor(toneColor);

        // ---- severity -----------------------------------------------------
        ui.severityValue.setText(r.bandLabel);
        ui.severityValue.setTextColor(ContextCompat.getColor(this, bandToneOf(r.band)));
        buildSeverityScale(r.band);

        // ---- advice -------------------------------------------------------
        ui.actionTitle.setText(r.actionTitle);
        ui.actionTitle.setTextColor(toneColor);
        ui.advice.setText(r.advice);

        // ---- quality ------------------------------------------------------
        if (r.lowQuality && r.qualityNote != null && !r.qualityNote.isEmpty()) {
            ui.qualityCard.setVisibility(View.VISIBLE);
            ui.qualityText.setText(r.qualityNote);
        } else {
            ui.qualityCard.setVisibility(View.GONE);
        }
    }

    /** Green below the cut-off, amber around it, red once it scores like a positive. */
    private static int toneOf(Screening.Level l) {
        switch (l) {
            case VERY_LIKELY: return R.color.danger;
            case LIKELY:      return R.color.warn;
            case BORDERLINE:  return R.color.warn;
            default:          return R.color.ok;
        }
    }

    private static int toneBgOf(Screening.Level l) {
        switch (l) {
            case VERY_LIKELY: return R.color.danger_bg;
            case LIKELY:      return R.color.warn_bg;
            case BORDERLINE:  return R.color.warn_bg;
            default:          return R.color.ok_bg;
        }
    }

    private static int bandToneOf(Screening.Band b) {
        switch (b) {
            case SEVERE:   return R.color.sev_severe_on;
            case MODERATE: return R.color.sev_moderate_on;
            case MILD:     return R.color.sev_mild_on;
            default:       return R.color.sev_normal_on;
        }
    }

    /**
     * Fills in the severity scale. The row reads Severe to Normal left to right,
     * as in the reference design, and each segment is weighted to the width of
     * the percentage range it stands for (Severe 80-100, Moderate 60-80, Mild
     * 40-60, Normal 0-40) so the bar is a true scale rather than four equal
     * blocks. Only the band the result lands in is saturated.
     */
    private void buildSeverityScale(Screening.Band band) {
        Screening.Band[] order = {Screening.Band.SEVERE, Screening.Band.MODERATE,
                                  Screening.Band.MILD, Screening.Band.NORMAL};
        View[] segments = {ui.sevBarSevere, ui.sevBarModerate, ui.sevBarMild, ui.sevBarNormal};
        TextView[] labels = {ui.sevSevere, ui.sevModerate, ui.sevMild, ui.sevNormal};
        int[] paleOf = {R.color.sev_severe_pale, R.color.sev_moderate_pale,
                        R.color.sev_mild_pale, R.color.sev_normal_pale};

        // widths of each band, in the same Severe-to-Normal order as the row
        float[] widths = {(float) (100.0 - Screening.SEV_SEVERE),
                          (float) (Screening.SEV_SEVERE - Screening.SEV_MODERATE),
                          (float) (Screening.SEV_MODERATE - Screening.SEV_MILD),
                          (float) Screening.SEV_MILD};
        int muted = ContextCompat.getColor(this, R.color.muted);

        for (int i = 0; i < order.length; i++) {
            float weight = widths[i];
            boolean active = order[i] == band;
            int tone = ContextCompat.getColor(this, bandToneOf(order[i]));

            segments[i].setLayoutParams(new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, weight));
            segments[i].setBackgroundColor(
                    active ? tone : ContextCompat.getColor(this, paleOf[i]));

            labels[i].setLayoutParams(new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, weight));
            labels[i].setTypeface(null, active ? android.graphics.Typeface.BOLD
                                               : android.graphics.Typeface.NORMAL);
            labels[i].setTextColor(active ? tone : muted);
        }
    }

    // ---------------------------------------------------------------- saving

    /**
     * Nothing is written until this is pressed, so a test scan does not end up
     * in the register.
     */
    private void saveToRecords() {
        if (saved || result == null) return;

        ScanRecord rec = new ScanRecord();
        rec.anemic = result.anemic;
        rec.probability = result.probability;
        rec.band = result.bandLabel;
        rec.hb = result.hb;
        rec.thumb = jpeg(result.roiPreview);

        PatientDialog.show(this, R.string.dlg_save_title, R.string.btn_save, rec, r -> {
            RecordsDb.get(this).insert(r);
            saved = true;
            ui.btnSave.setEnabled(false);
            ui.btnSave.setText(R.string.btn_saved);
            Toast.makeText(this, getString(R.string.saved_toast, r.displayName()),
                    Toast.LENGTH_SHORT).show();

            if (Backup.needsLegacyPermission(this)) {
                askStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            } else {
                mirror();
            }
        });
    }

    /**
     * Refreshes the copy in Documents/AnemiaScreen. The database is wiped when
     * the app is uninstalled; that folder is not, so this is what actually
     * keeps the records.
     */
    private void mirror() {
        pool.execute(() -> Backup.mirror(this));
    }

    /** Downscales the ROI crop and encodes it; roughly 20-40 KB per record. */
    private static byte[] jpeg(Bitmap src) {
        if (src == null) return null;
        int w = src.getWidth(), h = src.getHeight();
        int longest = Math.max(w, h);
        Bitmap small = src;
        if (longest > THUMB_PX) {
            float s = THUMB_PX / (float) longest;
            small = Bitmap.createScaledBitmap(src, Math.max(1, Math.round(w * s)),
                                              Math.max(1, Math.round(h * s)), true);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        small.compress(Bitmap.CompressFormat.JPEG, 85, out);
        if (small != src) small.recycle();
        return out.toByteArray();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // shutdown, not shutdownNow: a mirror write queued by the last save must
        // be allowed to finish even if the screen is closed immediately after.
        pool.shutdown();
        if (isFinishing()) pending = null;
    }
}
