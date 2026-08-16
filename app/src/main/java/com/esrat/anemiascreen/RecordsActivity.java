package com.esrat.anemiascreen;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.esrat.anemiascreen.databinding.ActivityRecordsBinding;
import com.esrat.anemiascreen.databinding.ItemRecordBinding;
import com.esrat.anemiascreen.db.Backup;
import com.esrat.anemiascreen.db.RecordsDb;
import com.esrat.anemiascreen.db.ScanRecord;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The saved screenings, newest first. Tap opens the details; press and hold
 * offers Edit and Delete.
 */
public class RecordsActivity extends AppCompatActivity {

    private ActivityRecordsBinding ui;
    private final List<ScanRecord> rows = new ArrayList<>();
    private final Map<Long, Bitmap> thumbs = new HashMap<>();
    private Adapter adapter;

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private ActivityResultLauncher<String> createZip;
    private ActivityResultLauncher<String[]> openZip;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = ActivityRecordsBinding.inflate(getLayoutInflater());
        setContentView(ui.getRoot());

        adapter = new Adapter();
        ui.list.setAdapter(adapter);
        ui.btnBack.setOnClickListener(v -> finish());

        registerFileLaunchers();
        ui.btnExport.setOnClickListener(v -> {
            if (rows.isEmpty()) { toast(getString(R.string.export_nothing)); return; }
            createZip.launch(Backup.exportName());
        });
        ui.btnImport.setOnClickListener(v -> openZip.launch(new String[]{
                "application/zip", "application/x-zip-compressed", "application/octet-stream"}));

        ui.list.setOnItemClickListener((p, v, pos, id) -> showDetails(rows.get(pos)));
        ui.list.setOnItemLongClickListener((p, v, pos, id) -> {
            showActions(rows.get(pos));
            return true;
        });

        reload();
    }

    /** Reads the table and decodes the thumbnails off the main thread. */
    private void reload() {
        pool.execute(() -> {
            List<ScanRecord> loaded = RecordsDb.get(this).all();
            Map<Long, Bitmap> decoded = new HashMap<>();
            for (ScanRecord r : loaded) {
                if (r.thumb == null) continue;
                Bitmap b = BitmapFactory.decodeByteArray(r.thumb, 0, r.thumb.length);
                if (b != null) decoded.put(r.id, b);
            }
            main.post(() -> {
                rows.clear();
                rows.addAll(loaded);
                thumbs.clear();
                thumbs.putAll(decoded);
                adapter.notifyDataSetChanged();
                boolean none = rows.isEmpty();
                ui.empty.setVisibility(none ? View.VISIBLE : View.GONE);
                ui.list.setVisibility(none ? View.GONE : View.VISIBLE);

                // Tell the user where the automatic copy lives, so the records
                // are not something they only find out they lost later.
                String where = Backup.lastMirror(this);
                ui.subtitle.setText(where == null
                        ? getString(R.string.records_hint)
                        : getString(R.string.records_hint_backup, where));
            });
        });
    }

    // ------------------------------------------------------- export / import

    /**
     * Both go through the system file picker, so the app needs no storage
     * permission and the user decides where the copy lives — Downloads, Drive,
     * a USB cable to a PC.
     */
    private void registerFileLaunchers() {
        createZip = registerForActivityResult(
                new ActivityResultContracts.CreateDocument("application/zip"), uri -> {
                    if (uri != null) exportTo(uri);
                });

        openZip = registerForActivityResult(
                new ActivityResultContracts.OpenDocument(), uri -> {
                    if (uri != null) importFrom(uri);
                });
    }

    private void exportTo(Uri uri) {
        pool.execute(() -> {
            String err = null;
            try (OutputStream os = getContentResolver().openOutputStream(uri, "w")) {
                if (os == null) throw new IllegalStateException("no stream");
                Backup.write(this, os);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String e = err;
            main.post(() -> toast(e == null
                    ? getString(R.string.export_done, rows.size())
                    : getString(R.string.export_failed)));
        });
    }

    private void importFrom(Uri uri) {
        pool.execute(() -> {
            Backup.Imported res;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                res = Backup.read(this, in);
            } catch (Exception e) {
                res = new Backup.Imported();
                res.error = getString(R.string.import_failed);
            }
            Backup.mirror(this);
            final Backup.Imported r = res;
            main.post(() -> {
                if (r.error != null) {
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.import_failed)
                            .setMessage(r.error)
                            .setPositiveButton(R.string.btn_close, null)
                            .show();
                } else {
                    toast(getString(R.string.import_done, r.added, r.duplicates));
                }
                reload();
            });
        });
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ------------------------------------------------------------- actions

    private void showDetails(ScanRecord r) {
        String body = String.format(Locale.US,
                "%s\n%s\n%s\n\nResult: %s\nProbability of anemia: %s (%s)",
                r.displayName(), r.subtitle(), r.dateText(),
                r.anemic ? "Possible anemia" : "No signs of anemia",
                r.probText(), r.band);

        new MaterialAlertDialogBuilder(this)
                .setTitle(r.displayName())
                .setMessage(body)
                .setPositiveButton(R.string.btn_close, null)
                .show();
    }

    /** The press-and-hold menu. */
    private void showActions(ScanRecord r) {
        String[] items = {getString(R.string.act_edit), getString(R.string.act_delete)};
        new MaterialAlertDialogBuilder(this)
                .setTitle(r.displayName())
                .setItems(items, (d, which) -> {
                    if (which == 0) edit(r); else confirmDelete(r);
                })
                .show();
    }

    private void edit(ScanRecord r) {
        PatientDialog.show(this, R.string.dlg_edit_title, R.string.btn_save, r, edited -> {
            pool.execute(() -> {
                RecordsDb.get(this).updateDetails(edited);
                Backup.mirror(this);
                main.post(this::reload);
            });
        });
    }

    private void confirmDelete(ScanRecord r) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dlg_delete_title)
                .setMessage(getString(R.string.dlg_delete_body, r.displayName()))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.act_delete, (d, w) -> pool.execute(() -> {
                    RecordsDb.get(this).delete(r.id);
                    Backup.mirror(this);
                    main.post(() -> {
                        Toast.makeText(this, R.string.deleted_toast, Toast.LENGTH_SHORT).show();
                        reload();
                    });
                }))
                .show();
    }

    // ------------------------------------------------------------- adapter

    private final class Adapter extends BaseAdapter {

        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return rows.get(i).id; }
        @Override public boolean hasStableIds() { return true; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            ItemRecordBinding b;
            if (convertView == null) {
                b = ItemRecordBinding.inflate(LayoutInflater.from(parent.getContext()),
                                              parent, false);
                b.getRoot().setTag(b);
            } else {
                b = (ItemRecordBinding) convertView.getTag();
            }

            ScanRecord r = rows.get(position);
            b.name.setText(r.displayName());
            b.meta.setText(r.subtitle() + "  ·  " + r.dateText());

            // r.band now holds the severity label, so the strongest tone keys off
            // "Severe" rather than the old "Very likely" likelihood wording.
            // Records saved by an earlier build still carry that wording, so both
            // are accepted and neither crashes the list.
            boolean worst = "Severe".equals(r.band) || "Very likely".equals(r.band);
            int tone = ContextCompat.getColor(RecordsActivity.this,
                    r.anemic ? (worst ? R.color.danger : R.color.warn) : R.color.ok);
            b.verdict.setText(r.anemic ? R.string.verdict_anemic : R.string.verdict_clear);
            b.verdict.setTextColor(tone);
            b.prob.setText(r.probText() + "  ·  " + r.band);

            Bitmap t = thumbs.get(r.id);
            if (t != null) b.thumb.setImageBitmap(t);
            else b.thumb.setImageDrawable(null);

            return b.getRoot();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // shutdown, not shutdownNow: a pending mirror write must not be cut off.
        pool.shutdown();
    }
}
