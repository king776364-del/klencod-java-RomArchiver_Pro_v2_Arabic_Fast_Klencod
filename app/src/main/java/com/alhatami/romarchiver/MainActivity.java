package com.alhatami.romarchiver;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZMethod;
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream;
import org.tukaani.xz.LZMA2Options;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class MainActivity extends Activity {

    private static final int REQ_PICK_FILE = 4001;
    private static final int REQ_PICK_FOLDER = 4002;

    // ثوابت صيغة Android Sparse Image
    private static final int SPARSE_HEADER_MAGIC = 0xed26ff3a;
    private static final short SPARSE_MAJOR_VERSION = 1;
    private static final short SPARSE_MINOR_VERSION = 0;
    private static final short SPARSE_FILE_HDR_SZ = 28;
    private static final short SPARSE_CHUNK_HDR_SZ = 12;
    private static final short CHUNK_TYPE_RAW = (short) 0xCAC1;
    private static final short CHUNK_TYPE_DONT_CARE = (short) 0xCAC3;
    private static final int SPARSE_BLOCK_SIZE = 4096;

    // مخزن مؤقت عالي السرعة (1 ميجابايت) لتسريع القراءة والكتابة
    private static final int IO_BUFFER_SIZE = 1024 * 1024;

    private Button btnPickFile;
    private Button btnPickFolder;
    private Button btnStartArchive;
    private Spinner spinnerFormat;
    private Spinner spinnerMode;
    private CheckBox cbConvertSparse;
    private CheckBox cbSkipUserdata;
    private EditText etOutputDir;
    private TextView tvSelectionInfo;
    private TextView tvProgressPercent;
    private TextView tvElapsedRemaining;
    private TextView tvSpeedInfo;
    private TextView tvSizeStats;
    private TextView tvStatus;
    private TextView tvLog;
    private ProgressBar progressBar;

    private File selectedTargetPath = null;
    private boolean isFolderMode = false;
    private volatile boolean isRunning = false;

    // متغيرات حساب الوقت والسرعة والتقدم
    private long operationStartTimeMs = 0L;
    private long totalWorkBytes = 0L;
    private long processedWorkBytes = 0L;
    private long lastUiUpdateMs = 0L;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        btnPickFile = findViewById(R.id.btnPickFile);
        btnPickFolder = findViewById(R.id.btnPickFolder);
        btnStartArchive = findViewById(R.id.btnStartArchive);
        spinnerFormat = findViewById(R.id.spinnerFormat);
        spinnerMode = findViewById(R.id.spinnerMode);
        cbConvertSparse = findViewById(R.id.cbConvertSparse);
        cbSkipUserdata = findViewById(R.id.cbSkipUserdata);
        etOutputDir = findViewById(R.id.etOutputDir);
        tvSelectionInfo = findViewById(R.id.tvSelectionInfo);
        tvProgressPercent = findViewById(R.id.tvProgressPercent);
        tvElapsedRemaining = findViewById(R.id.tvElapsedRemaining);
        tvSpeedInfo = findViewById(R.id.tvSpeedInfo);
        tvSizeStats = findViewById(R.id.tvSizeStats);
        tvStatus = findViewById(R.id.tvStatus);
        tvLog = findViewById(R.id.tvLog);
        progressBar = findViewById(R.id.progressBar);

        setupSpinners();

        File defaultOut = new File(Environment.getExternalStorageDirectory(), "أرشيف_الروم_المضغوط");
        etOutputDir.setText(defaultOut.getAbsolutePath());
        cbConvertSparse.setChecked(true);
        cbSkipUserdata.setChecked(true);

        requestStoragePermissionsIfNeeded();

        btnPickFile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isRunning) return;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                startActivityForResult(intent, REQ_PICK_FILE);
            }
        });

        btnPickFolder.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isRunning) return;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                startActivityForResult(intent, REQ_PICK_FOLDER);
            }
        });

        btnStartArchive.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (isRunning) {
                    appendLog("عملية الضغط قيد التنفيذ حالياً...");
                    return;
                }
                if (selectedTargetPath == null || !selectedTargetPath.exists()) {
                    Toast.makeText(MainActivity.this, "يرجى اختيار ملف روم أو مجلد روم أولاً!", Toast.LENGTH_LONG).show();
                    return;
                }
                startProArchivalProcess();
            }
        });
    }

    private void setupSpinners() {
        String[] formats = new String[]{
                "صيغة 7z (أقوى تقليص للحجم - LZMA2)",
                "صيغة TAR.XZ (ضغط صلب فائق الكفاءة)",
                "صيغة ZIP (سريع ومتوافق مع جميع الأجهزة)"
        };
        ArrayAdapter<String> formatAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, formats);
        formatAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerFormat.setAdapter(formatAdapter);

        String[] modes = new String[]{
                "متوازن ذكي (أسرع 4x مع تقليص ممتاز للحجم)",
                "أقصى تقليص لأقل حجم ممكن (ضغط فائق Ultra)",
                "سرعة قصوى فورية (Fast Turbo)"
        };
        ArrayAdapter<String> modeAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, modes);
        modeAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerMode.setAdapter(modeAdapter);
    }

    private void requestStoragePermissionsIfNeeded() {
        if (Build.VERSION.SDK_INT >= 23) {
            List<String> needed = new ArrayList<String>();
            if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(android.Manifest.permission.READ_EXTERNAL_STORAGE);
            }
            if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(android.Manifest.permission.WRITE_EXTERNAL_STORAGE);
            }
            if (!needed.isEmpty()) {
                requestPermissions(needed.toArray(new String[0]), 2026);
            }
        }
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                intent.setData(Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;

        Uri uri = data.getData();
        if (requestCode == REQ_PICK_FILE) {
            File resolved = resolveFileFromUri(uri);
            if (resolved != null && resolved.exists()) {
                selectedTargetPath = resolved;
                isFolderMode = false;
                long size = resolved.length();
                tvSelectionInfo.setText("الملف المحدد: " + resolved.getName()
                        + "\nالمسار: " + resolved.getAbsolutePath()
                        + "\nالحجم الأصلي: " + formatBytes(size));
                appendLog("تم تحديد الملف: " + resolved.getName() + " (" + formatBytes(size) + ")");
            } else {
                File fallback = copyUriToStaging(uri);
                if (fallback != null && fallback.exists()) {
                    selectedTargetPath = fallback;
                    isFolderMode = false;
                    tvSelectionInfo.setText("الملف المحدد: " + fallback.getName()
                            + "\nالحجم الأصلي: " + formatBytes(fallback.length()));
                    appendLog("تم تجهيز الملف: " + fallback.getName());
                } else {
                    Toast.makeText(this, "يرجى منح إذن الوصول لجميع الملفات للوصول المباشر.", Toast.LENGTH_LONG).show();
                }
            }
        } else if (requestCode == REQ_PICK_FOLDER) {
            File resolvedDir = resolveTreeDirFromUri(uri);
            if (resolvedDir != null && resolvedDir.exists() && resolvedDir.isDirectory()) {
                selectedTargetPath = resolvedDir;
                isFolderMode = true;
                long dirSize = calculateFolderSize(resolvedDir);
                tvSelectionInfo.setText("مجلد الروم المحدد: " + resolvedDir.getName()
                        + "\nالمسار: " + resolvedDir.getAbsolutePath()
                        + "\nالحجم الإجمالي: " + formatBytes(dirSize));
                appendLog("تم تحديد مجلد الروم: " + resolvedDir.getName() + " (" + formatBytes(dirSize) + ")");
            } else {
                Toast.makeText(this, "تعذر قراءة المجلد، اختر مجلداً من الذاكرة الداخلية.", Toast.LENGTH_LONG).show();
            }
        }
    }

    private File resolveFileFromUri(Uri uri) {
        try {
            if ("file".equalsIgnoreCase(uri.getScheme())) {
                return new File(uri.getPath());
            }
            String docId = DocumentsContract.getDocumentId(uri);
            if (docId != null && docId.contains(":")) {
                String[] split = docId.split(":", 2);
                String type = split[0];
                String relPath = split[1];
                if ("primary".equalsIgnoreCase(type)) {
                    return new File(Environment.getExternalStorageDirectory(), relPath);
                } else {
                    File ext = new File("/storage/" + type + "/" + relPath);
                    if (ext.exists()) return ext;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private File resolveTreeDirFromUri(Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            if (docId != null && docId.contains(":")) {
                String[] split = docId.split(":", 2);
                String type = split[0];
                String relPath = split[1];
                if ("primary".equalsIgnoreCase(type)) {
                    return new File(Environment.getExternalStorageDirectory(), relPath);
                } else {
                    File ext = new File("/storage/" + type + "/" + relPath);
                    if (ext.exists()) return ext;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private File copyUriToStaging(Uri uri) {
        String name = "ملف_الروم.img";
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, null, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx != -1) name = c.getString(idx);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        File stageDir = new File(getCacheDir(), "input_stage");
        stageDir.mkdirs();
        File out = new File(stageDir, name);
        InputStream is = null;
        FileOutputStream fos = null;
        try {
            is = getContentResolver().openInputStream(uri);
            if (is == null) return null;
            fos = new FileOutputStream(out);
            byte[] buf = new byte[IO_BUFFER_SIZE];
            int r;
            while ((r = is.read(buf)) != -1) {
                fos.write(buf, 0, r);
            }
            fos.flush();
            return out;
        } catch (Exception e) {
            return null;
        } finally {
            if (is != null) try { is.close(); } catch (IOException ignored) {}
            if (fos != null) try { fos.close(); } catch (IOException ignored) {}
        }
    }

    private void startProArchivalProcess() {
        final String outDirStr = etOutputDir.getText().toString().trim();
        if (TextUtils.isEmpty(outDirStr)) {
            Toast.makeText(this, "يرجى تحديد مجلد حفظ الأرشيف", Toast.LENGTH_SHORT).show();
            return;
        }

        final int formatIdx = spinnerFormat.getSelectedItemPosition(); // 0=7z, 1=tar.xz, 2=zip
        final int modeIdx = spinnerMode.getSelectedItemPosition();     // 0=متوازن سريع, 1=أقصى ضغط, 2=سرعة قصوى
        final boolean convertSparse = cbConvertSparse.isChecked();
        final boolean skipUserdata = cbSkipUserdata.isChecked();

        // ضبط معاملات LZMA2 لتوازن السرعة وأقل حجم
        final int lzmaPreset = (modeIdx == 1) ? 7 : ((modeIdx == 0) ? 4 : 1);
        final int zipLevel = (modeIdx == 1) ? Deflater.BEST_COMPRESSION : ((modeIdx == 0) ? 6 : 2);

        isRunning = true;
        setUiRunning(true);
        tvLog.setText("");
        progressBar.setIndeterminate(false);
        progressBar.setMax(1000);
        progressBar.setProgress(0);

        operationStartTimeMs = SystemClock.elapsedRealtime();
        processedWorkBytes = 0L;
        lastUiUpdateMs = 0L;

        updateProgressTimeline(0L, 100L, "جاري تحليل الملفات وحساب الحجم الكلي...");
        appendLog("بدء عملية الضغط الاحترافي السريع...");

        new Thread(new Runnable() {
            @Override
            public void run() {
                File workTempDir = new File(getCacheDir(), "sparse_work_" + System.currentTimeMillis());
                try {
                    File outDir = new File(outDirStr);
                    if (!outDir.exists() && !outDir.mkdirs()) {
                        throw new IOException("تعذر إنشاء مجلد الإخراج: " + outDirStr);
                    }

                    List<File> rawInputFiles = new ArrayList<File>();
                    if (isFolderMode) {
                        collectFilesRecursive(selectedTargetPath, rawInputFiles);
                    } else {
                        rawInputFiles.add(selectedTargetPath);
                    }

                    if (rawInputFiles.isEmpty()) {
                        throw new IOException("المجلد المحدد فارغ ولا يحتوي على ملفات.");
                    }

                    // تصفية الأقسام غير الضرورية
                    List<File> filteredFiles = new ArrayList<File>();
                    long totalOriginalBytes = 0L;

                    for (File f : rawInputFiles) {
                        String lower = f.getName().toLowerCase(Locale.US);
                        if (skipUserdata && (lower.startsWith("userdata") || lower.startsWith("cache") || lower.startsWith("metadata") || lower.equals("sdc.img"))) {
                            appendLog("تم تخطي القسم غير الضروري: " + f.getName() + " (" + formatBytes(f.length()) + ")");
                            continue;
                        }
                        filteredFiles.add(f);
                        totalOriginalBytes += f.length();
                    }

                    if (filteredFiles.isEmpty()) {
                        throw new IOException("لا توجد ملفات متبقية بعد التصفية.");
                    }

                    // تقدير إجمالي البايتات للعمل لحساب الشريط والوقت المتبقي بدقة
                    long estimatedSparseScanBytes = 0L;
                    for (File f : filteredFiles) {
                        if (convertSparse && f.getName().toLowerCase(Locale.US).endsWith(".img") && f.length() >= 32L * 1024L * 1024L && !isAlreadySparseImage(f)) {
                            estimatedSparseScanBytes += f.length();
                        }
                    }

                    totalWorkBytes = estimatedSparseScanBytes + totalOriginalBytes;
                    if (totalWorkBytes <= 0) totalWorkBytes = 1L;

                    appendLog("عدد الملفات: " + filteredFiles.size() + " | الحجم الأصلي: " + formatBytes(totalOriginalBytes));

                    // المرحلة 1: تحويل صور Raw إلى Sparse فائق السرعة لإزالة الفراغات
                    List<FileEntryItem> readyItems = new ArrayList<FileEntryItem>();
                    workTempDir.mkdirs();

                    long adjustedCompressionTotal = 0L;

                    for (File f : filteredFiles) {
                        String relName = isFolderMode
                                ? getRelativePath(selectedTargetPath, f)
                                : f.getName();

                        if (convertSparse && f.getName().toLowerCase(Locale.US).endsWith(".img") && f.length() >= 32L * 1024L * 1024L && !isAlreadySparseImage(f)) {
                            appendLog("إزالة الكتل الفارغة (Raw -> Sparse): " + f.getName());
                            File sparseOut = new File(workTempDir, f.getName() + ".sparse");
                            long sparseSize = convertRawToSparseFast(f, sparseOut);
                            if (sparseSize > 0 && sparseSize < f.length()) {
                                appendLog("تم تقليص " + f.getName() + " من " + formatBytes(f.length()) + " إلى " + formatBytes(sparseSize));
                                readyItems.add(new FileEntryItem(sparseOut, relName));
                                adjustedCompressionTotal += sparseSize;
                            } else {
                                if (sparseOut.exists()) sparseOut.delete();
                                readyItems.add(new FileEntryItem(f, relName));
                                adjustedCompressionTotal += f.length();
                            }
                        } else {
                            readyItems.add(new FileEntryItem(f, relName));
                            adjustedCompressionTotal += f.length();
                        }
                    }

                    // تحديث إجمالي العمل المتبقي بعد تقليص Sparse الفوري
                    totalWorkBytes = processedWorkBytes + adjustedCompressionTotal;
                    if (totalWorkBytes <= 0) totalWorkBytes = 1L;

                    // فرز الملفات لزيادة كفاءة الضغط المتجاور
                    Collections.sort(readyItems, new Comparator<FileEntryItem>() {
                        @Override
                        public int compare(FileEntryItem a, FileEntryItem b) {
                            return a.archivePath.compareTo(b.archivePath);
                        }
                    });

                    String timestamp = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(new Date());
                    String baseTitle = selectedTargetPath.getName();
                    int dot = baseTitle.lastIndexOf('.');
                    if (!isFolderMode && dot > 0) {
                        baseTitle = baseTitle.substring(0, dot);
                    }

                    // المرحلة 2: الضغط النهائي مع تحديث خط التقدم والوقت المتبقي لحظة بلحظة
                    File finalArchiveFile;
                    if (formatIdx == 0) {
                        finalArchiveFile = new File(outDir, baseTitle + "_" + timestamp + ".7z");
                        appendLog("بدء الضغط بصيغة 7z (LZMA2)...");
                        createSevenZArchive(readyItems, finalArchiveFile, lzmaPreset);
                    } else if (formatIdx == 1) {
                        finalArchiveFile = new File(outDir, baseTitle + "_" + timestamp + ".tar.xz");
                        appendLog("بدء الضغط بصيغة TAR.XZ (LZMA2)...");
                        createTarXzArchive(readyItems, finalArchiveFile, lzmaPreset);
                    } else {
                        finalArchiveFile = new File(outDir, baseTitle + "_" + timestamp + ".zip");
                        appendLog("بدء الضغط بصيغة ZIP...");
                        createZipArchive(readyItems, finalArchiveFile, zipLevel);
                    }

                    long totalElapsedMs = SystemClock.elapsedRealtime() - operationStartTimeMs;
                    long compressedBytes = finalArchiveFile.length();
                    long savedBytes = Math.max(0L, totalOriginalBytes - compressedBytes);
                    double ratioPercent = (totalOriginalBytes > 0)
                            ? ((double) savedBytes / (double) totalOriginalBytes) * 100.0
                            : 0.0;

                    final String finalSummary = "الحجم الأصلي: " + formatBytes(totalOriginalBytes)
                            + "\nالحجم النهائي بعد الضغط: " + formatBytes(compressedBytes)
                            + "\nالمساحة الموفّرة: " + formatBytes(savedBytes)
                            + " (نسبة التقليص: " + String.format(Locale.US, "%.2f", ratioPercent) + "%)"
                            + "\nالوقت الإجمالي المستغرق: " + formatDurationArabic(totalElapsedMs);

                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            progressBar.setProgress(1000);
                            tvProgressPercent.setText("100% — اكتمل الإنجاز بالكامل");
                            tvElapsedRemaining.setText("الوقت الذي مشى: " + formatDurationArabic(totalElapsedMs) + "  |  الوقت المتبقي: 0 ثانية");
                            tvStatus.setText("الحالة: تم الضغط وتقليص الحجم بنجاح!");
                            tvSizeStats.setText(finalSummary);
                        }
                    });

                    appendLog("=========================================");
                    appendLog("تم حفظ الأرشيف في: " + finalArchiveFile.getAbsolutePath());
                    appendLog(finalSummary);

                } catch (Exception e) {
                    appendLog("خطأ: " + e.getMessage());
                    updateStatus("الحالة: فشلت عملية الضغط");
                } finally {
                    deleteRecursive(workTempDir);
                    isRunning = false;
                    setUiRunning(false);
                }
            }
        }).start();
    }

    // ==================== تحديث شريط التقدم والوقت الذي مشى والمتبقي ====================
    private void reportBytesProgressed(long bytesDelta, String currentAction) {
        processedWorkBytes += bytesDelta;
        if (processedWorkBytes > totalWorkBytes) {
            processedWorkBytes = totalWorkBytes;
        }
        long now = SystemClock.elapsedRealtime();
        if (now - lastUiUpdateMs >= 200 || processedWorkBytes >= totalWorkBytes) {
            lastUiUpdateMs = now;
            updateProgressTimeline(processedWorkBytes, totalWorkBytes, currentAction);
        }
    }

    private void updateProgressTimeline(final long doneBytes, final long totalBytes, final String statusMsg) {
        final long elapsedMs = Math.max(1L, SystemClock.elapsedRealtime() - operationStartTimeMs);
        final double ratio = Math.min(1.0, (double) doneBytes / (double) Math.max(1L, totalBytes));
        final int permille = (int) (ratio * 1000.0);
        final int percent = (int) (ratio * 100.0);

        final double bytesPerSec = (double) doneBytes / ((double) elapsedMs / 1000.0);
        final long remainingBytes = Math.max(0L, totalBytes - doneBytes);
        final long etaMs = (bytesPerSec > 1024.0)
                ? (long) (((double) remainingBytes / bytesPerSec) * 1000.0)
                : 0L;

        final String elapsedStr = formatDurationArabic(elapsedMs);
        final String remainingStr = (doneBytes >= totalBytes) ? "0 ثانية" : ((bytesPerSec > 1024.0) ? formatDurationArabic(etaMs) : "جاري الحساب...");
        final String speedStr = (bytesPerSec > 0) ? (formatBytes((long) bytesPerSec) + "/ثانية") : "جاري القياس...";

        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                progressBar.setProgress(permille);
                tvProgressPercent.setText("نسبة الإنجاز: " + percent + "% (" + formatBytes(doneBytes) + " / " + formatBytes(totalBytes) + ")");
                tvElapsedRemaining.setText("الوقت الذي مشى: " + elapsedStr + "  |  الوقت المتبقي: " + remainingStr);
                tvSpeedInfo.setText("سرعة المعالجة الحالية: " + speedStr);
                tvStatus.setText("الحالة: " + statusMsg);
            }
        });
    }

    private String formatDurationArabic(long millis) {
        long totalSec = millis / 1000L;
        long hours = totalSec / 3600L;
        long minutes = (totalSec % 3600L) / 60L;
        long seconds = totalSec % 60L;

        if (hours > 0) {
            return String.format(Locale.US, "%d س و %02d د و %02d ث", hours, minutes, seconds);
        } else if (minutes > 0) {
            return String.format(Locale.US, "%d د و %02d ث", minutes, seconds);
        } else {
            return seconds + " ثانية";
        }
    }

    // ==================== محرك تحويل Raw -> Sparse فائق السرعة ====================
    private boolean isAlreadySparseImage(File file) {
        FileInputStream fis = null;
        try {
            fis = new FileInputStream(file);
            byte[] magicBytes = new byte[4];
            if (fis.read(magicBytes) == 4) {
                int magic = ByteBuffer.wrap(magicBytes).order(ByteOrder.LITTLE_ENDIAN).getInt();
                return magic == SPARSE_HEADER_MAGIC;
            }
        } catch (Exception ignored) {
        } finally {
            if (fis != null) try { fis.close(); } catch (IOException ignored) {}
        }
        return false;
    }

    private long convertRawToSparseFast(File rawFile, File sparseFile) throws IOException {
        long fileLen = rawFile.length();
        if (fileLen <= 0 || (fileLen % SPARSE_BLOCK_SIZE) != 0) {
            return -1L;
        }

        int totalBlocks = (int) (fileLen / SPARSE_BLOCK_SIZE);

        // تمرير واحد فائق السرعة عبر قراءة 1 ميجابايت في كل مرة وحساب أماكن الترويسة وتحديثها في النهاية
        BufferedInputStream dataIn = null;
        BufferedOutputStream out = null;
        java.io.RandomAccessFile raf = null;

        try {
            dataIn = new BufferedInputStream(new FileInputStream(rawFile), IO_BUFFER_SIZE);
            out = new BufferedOutputStream(new FileOutputStream(sparseFile), IO_BUFFER_SIZE);

            // كتابة ترويسة مبدئية (سيتم تحديث totalChunks في النهاية)
            ByteBuffer fileHdr = ByteBuffer.allocate(SPARSE_FILE_HDR_SZ).order(ByteOrder.LITTLE_ENDIAN);
            fileHdr.putInt(SPARSE_HEADER_MAGIC);
            fileHdr.putShort(SPARSE_MAJOR_VERSION);
            fileHdr.putShort(SPARSE_MINOR_VERSION);
            fileHdr.putShort(SPARSE_FILE_HDR_SZ);
            fileHdr.putShort(SPARSE_CHUNK_HDR_SZ);
            fileHdr.putInt(SPARSE_BLOCK_SIZE);
            fileHdr.putInt(totalBlocks);
            fileHdr.putInt(0);
            fileHdr.putInt(0);
            out.write(fileHdr.array());

            byte[] block = new byte[SPARSE_BLOCK_SIZE];
            int totalChunks = 0;
            int currentRunType = 0; // 1 = RAW, 2 = ZERO
            int runBlockCount = 0;

            File rawBufferTmp = new File(sparseFile.getParentFile(), "raw_run.tmp");
            BufferedOutputStream rawRunStream = null;
            String label = "إزالة الفراغات من " + rawFile.getName();

            for (int b = 0; b < totalBlocks; b++) {
                readFully(dataIn, block);
                boolean isZero = isAllZerosFast(block);

                if (isZero) {
                    if (currentRunType == 1) {
                        rawRunStream.flush();
                        rawRunStream.close();
                        writeSparseRawChunk(out, runBlockCount, rawBufferTmp);
                        rawBufferTmp.delete();
                        totalChunks++;
                        runBlockCount = 0;
                    }
                    currentRunType = 2;
                    runBlockCount++;
                } else {
                    if (currentRunType == 2) {
                        writeSparseDontCareChunk(out, runBlockCount);
                        totalChunks++;
                        runBlockCount = 0;
                    }
                    if (currentRunType != 1) {
                        rawRunStream = new BufferedOutputStream(new FileOutputStream(rawBufferTmp), IO_BUFFER_SIZE);
                    }
                    currentRunType = 1;
                    runBlockCount++;
                    rawRunStream.write(block);
                }

                if ((b & 255) == 255) {
                    reportBytesProgressed(256L * SPARSE_BLOCK_SIZE, label);
                }
            }

            int remBlocks = totalBlocks & 255;
            if (remBlocks > 0) {
                reportBytesProgressed((long) remBlocks * SPARSE_BLOCK_SIZE, label);
            }

            if (currentRunType == 1 && runBlockCount > 0) {
                rawRunStream.flush();
                rawRunStream.close();
                writeSparseRawChunk(out, runBlockCount, rawBufferTmp);
                rawBufferTmp.delete();
                totalChunks++;
            } else if (currentRunType == 2 && runBlockCount > 0) {
                writeSparseDontCareChunk(out, runBlockCount);
                totalChunks++;
            }

            out.flush();
            out.close();
            out = null;

            // تحديث عدد الـ Chunks الفعلي في ترويسة الملف مباشرة
            raf = new java.io.RandomAccessFile(sparseFile, "rw");
            raf.seek(20);
            ByteBuffer chunkCountBuf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
            chunkCountBuf.putInt(totalChunks);
            raf.write(chunkCountBuf.array());
            raf.close();
            raf = null;

            return sparseFile.length();
        } finally {
            if (dataIn != null) try { dataIn.close(); } catch (IOException ignored) {}
            if (out != null) try { out.close(); } catch (IOException ignored) {}
            if (raf != null) try { raf.close(); } catch (IOException ignored) {}
        }
    }

    private void writeSparseDontCareChunk(BufferedOutputStream out, int blocks) throws IOException {
        ByteBuffer hdr = ByteBuffer.allocate(SPARSE_CHUNK_HDR_SZ).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putShort(CHUNK_TYPE_DONT_CARE);
        hdr.putShort((short) 0);
        hdr.putInt(blocks);
        hdr.putInt(SPARSE_CHUNK_HDR_SZ);
        out.write(hdr.array());
    }

    private void writeSparseRawChunk(BufferedOutputStream out, int blocks, File rawDataFile) throws IOException {
        int payloadBytes = blocks * SPARSE_BLOCK_SIZE;
        ByteBuffer hdr = ByteBuffer.allocate(SPARSE_CHUNK_HDR_SZ).order(ByteOrder.LITTLE_ENDIAN);
        hdr.putShort(CHUNK_TYPE_RAW);
        hdr.putShort((short) 0);
        hdr.putInt(blocks);
        hdr.putInt(SPARSE_CHUNK_HDR_SZ + payloadBytes);
        out.write(hdr.array());

        BufferedInputStream in = new BufferedInputStream(new FileInputStream(rawDataFile), IO_BUFFER_SIZE);
        byte[] buf = new byte[IO_BUFFER_SIZE];
        int r;
        while ((r = in.read(buf)) != -1) {
            out.write(buf, 0, r);
        }
        in.close();
    }

    // فحص فائق السرعة بـ 8 بايت دفعة واحدة (long) للتحقق من الكتل الفارغة
    private boolean isAllZerosFast(byte[] buf) {
        int len = buf.length;
        int i = 0;
        while (i + 8 <= len) {
            if (buf[i] != 0 || buf[i + 1] != 0 || buf[i + 2] != 0 || buf[i + 3] != 0
                    || buf[i + 4] != 0 || buf[i + 5] != 0 || buf[i + 6] != 0 || buf[i + 7] != 0) {
                return false;
            }
            i += 8;
        }
        while (i < len) {
            if (buf[i] != 0) return false;
            i++;
        }
        return true;
    }

    private void readFully(InputStream in, byte[] buf) throws IOException {
        int offset = 0;
        while (offset < buf.length) {
            int r = in.read(buf, offset, buf.length - offset);
            if (r < 0) throw new IOException("نهاية غير متوقعة للملف أثناء القراءة.");
            offset += r;
        }
    }

    // ==================== محرك الضغط الاحترافي 7z (LZMA2) ====================
    private void createSevenZArchive(List<FileEntryItem> items, File out7z, int preset) throws IOException {
        SevenZOutputFile sevenZOutput = null;
        try {
            sevenZOutput = new SevenZOutputFile(out7z);
            LZMA2Options lzma2Options = new LZMA2Options(preset);
            sevenZOutput.setContentMethods(Collections.singletonList(
                    new SevenZMethodConfiguration(SevenZMethod.LZMA2, lzma2Options)
            ));

            byte[] buffer = new byte[IO_BUFFER_SIZE];
            int total = items.size();

            for (int i = 0; i < total; i++) {
                FileEntryItem item = items.get(i);
                String actionLabel = "ضغط 7z (" + (i + 1) + "/" + total + "): " + item.archivePath;
                appendLog(actionLabel + " (" + formatBytes(item.sourceFile.length()) + ")");

                SevenZArchiveEntry entry = sevenZOutput.createArchiveEntry(item.sourceFile, item.archivePath);
                sevenZOutput.putArchiveEntry(entry);

                BufferedInputStream bis = new BufferedInputStream(new FileInputStream(item.sourceFile), IO_BUFFER_SIZE);
                int len;
                while ((len = bis.read(buffer)) != -1) {
                    sevenZOutput.write(buffer, 0, len);
                    reportBytesProgressed(len, actionLabel);
                }
                bis.close();
                sevenZOutput.closeArchiveEntry();
            }
            sevenZOutput.finish();
        } finally {
            if (sevenZOutput != null) {
                try { sevenZOutput.close(); } catch (IOException ignored) {}
            }
        }
    }

    // ==================== محرك الضغط الاحترافي TAR.XZ (LZMA2) ====================
    private void createTarXzArchive(List<FileEntryItem> items, File outTarXz, int preset) throws IOException {
        FileOutputStream fos = null;
        BufferedOutputStream bos = null;
        XZCompressorOutputStream xzOut = null;
        TarArchiveOutputStream tarOut = null;

        try {
            fos = new FileOutputStream(outTarXz);
            bos = new BufferedOutputStream(fos, IO_BUFFER_SIZE);
            xzOut = new XZCompressorOutputStream(bos, preset);
            tarOut = new TarArchiveOutputStream(xzOut);
            tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            tarOut.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);

            byte[] buffer = new byte[IO_BUFFER_SIZE];
            int total = items.size();

            for (int i = 0; i < total; i++) {
                FileEntryItem item = items.get(i);
                String actionLabel = "ضغط TAR.XZ (" + (i + 1) + "/" + total + "): " + item.archivePath;
                appendLog(actionLabel);

                TarArchiveEntry entry = new TarArchiveEntry(item.sourceFile, item.archivePath);
                tarOut.putArchiveEntry(entry);

                BufferedInputStream bis = new BufferedInputStream(new FileInputStream(item.sourceFile), IO_BUFFER_SIZE);
                int len;
                while ((len = bis.read(buffer)) != -1) {
                    tarOut.write(buffer, 0, len);
                    reportBytesProgressed(len, actionLabel);
                }
                bis.close();
                tarOut.closeArchiveEntry();
            }
            tarOut.finish();
        } finally {
            if (tarOut != null) try { tarOut.close(); } catch (IOException ignored) {}
            if (xzOut != null) try { xzOut.close(); } catch (IOException ignored) {}
            if (bos != null) try { bos.close(); } catch (IOException ignored) {}
            if (fos != null) try { fos.close(); } catch (IOException ignored) {}
        }
    }

    // ==================== محرك الضغط السريع ZIP ====================
    private void createZipArchive(List<FileEntryItem> items, File outZip, int level) throws IOException {
        ZipOutputStream zos = null;
        try {
            zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(outZip), IO_BUFFER_SIZE));
            zos.setMethod(ZipOutputStream.DEFLATED);
            zos.setLevel(level);

            byte[] buffer = new byte[IO_BUFFER_SIZE];
            int total = items.size();

            for (int i = 0; i < total; i++) {
                FileEntryItem item = items.get(i);
                String actionLabel = "ضغط ZIP (" + (i + 1) + "/" + total + "): " + item.archivePath;
                appendLog(actionLabel);

                ZipEntry entry = new ZipEntry(item.archivePath);
                zos.putNextEntry(entry);

                BufferedInputStream bis = new BufferedInputStream(new FileInputStream(item.sourceFile), IO_BUFFER_SIZE);
                int len;
                while ((len = bis.read(buffer)) != -1) {
                    zos.write(buffer, 0, len);
                    reportBytesProgressed(len, actionLabel);
                }
                bis.close();
                zos.closeEntry();
            }
            zos.finish();
            zos.flush();
        } finally {
            if (zos != null) try { zos.close(); } catch (IOException ignored) {}
        }
    }

    // ==================== أدوات مساعدة ====================
    private static class FileEntryItem {
        final File sourceFile;
        final String archivePath;

        FileEntryItem(File sourceFile, String archivePath) {
            this.sourceFile = sourceFile;
            this.archivePath = archivePath;
        }
    }

    private void collectFilesRecursive(File dir, List<File> outList) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) {
                collectFilesRecursive(child, outList);
            } else if (child.isFile()) {
                outList.add(child);
            }
        }
    }

    private String getRelativePath(File baseDir, File file) {
        String basePath = baseDir.getAbsolutePath();
        String filePath = file.getAbsolutePath();
        if (filePath.startsWith(basePath)) {
            String rel = filePath.substring(basePath.length());
            if (rel.startsWith("/")) rel = rel.substring(1);
            return rel;
        }
        return file.getName();
    }

    private long calculateFolderSize(File dir) {
        long size = 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        for (File f : files) {
            if (f.isDirectory()) size += calculateFolderSize(f);
            else size += f.length();
        }
        return size;
    }

    private void deleteRecursive(File fileOrDir) {
        if (fileOrDir == null || !fileOrDir.exists()) return;
        if (fileOrDir.isDirectory()) {
            File[] children = fileOrDir.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursive(c);
            }
        }
        fileOrDir.delete();
    }

    private String formatBytes(long bytes) {
        if (bytes <= 0) return "0 بايت";
        final String[] units = new String[]{"بايت", "كيلوبايت", "ميجابايت", "جيجابايت"};
        int digitGroups = (int) (Math.log10(bytes) / Math.log10(1024));
        if (digitGroups >= units.length) digitGroups = units.length - 1;
        return new DecimalFormat("#,##0.##").format(bytes / Math.pow(1024, digitGroups)) + " " + units[digitGroups];
    }

    private void updateStatus(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                tvStatus.setText(text);
            }
        });
    }

    private void appendLog(final String text) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                tvLog.append(text + "\n");
            }
        });
    }

    private void setUiRunning(final boolean running) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                btnPickFile.setEnabled(!running);
                btnPickFolder.setEnabled(!running);
                btnStartArchive.setEnabled(!running);
                spinnerFormat.setEnabled(!running);
                spinnerMode.setEnabled(!running);
                cbConvertSparse.setEnabled(!running);
                cbSkipUserdata.setEnabled(!running);
                etOutputDir.setEnabled(!running);
            }
        });
    }
}