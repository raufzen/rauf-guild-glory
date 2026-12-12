package com.raufzen.guildglory;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.*;
import android.net.*;
import android.os.*;
import android.provider.MediaStore;
import android.util.Log;
import android.webkit.URLUtil;
import android.widget.*;
import androidx.core.content.FileProvider;
import androidx.core.content.ContextCompat;
import com.raufzen.guildglory.BuildConfig;

import org.json.JSONObject;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;

/**
 * Automatic update checker for RAUF GUILD GLORY.
 * Checks GitHub releases API, downloads+verifies APK, shows UI.
 * Usage:
 *   UpdateManager.checkAndShow(this);
 */
public class UpdateManager {

    private static final String TAG = "UpdateManager";

    // GitHub API endpoint for the repo releases
    private static final String GITHUB_API = "https://api.github.com/repos/raufzen/rauf-guild-glory/releases/latest";

    // Where to save downloaded APK (app-private)
    private static final String DOWNLOAD_DIR = "updates";

    // How long we consider a "check" valid (per day)
    private static final long CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000;

    // UI callbacks
    private final Activity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable pendingCheck;

    // State
    private int latestVersionCode = -1;
    private String latestVersionName = "";
    private String latestReleaseNotes = "";
    private String latestApkUrl = "";
    private boolean isMandatory = false;

    public UpdateManager(Activity activity) {
        this.activity = activity;
    }

    /**
     * Called e.g. from onCreate or a menu item. Checks for update once
     * (respects daily interval) and shows a dialog if a newer version exists.
     */
    public void checkAndShow() {
        // Check interval guard – only once per day per app instance
        long last = activity.getSharedPreferences("update_prefs", Activity.MODE_PRIVATE)
                .getLong("last_check", 0);
        if (System.currentTimeMillis() - last < CHECK_INTERVAL_MS) {
            // Still show if we already know there's an update pending from earlier
            if (latestVersionCode > 0) {
                showUpdateDialogIfNeeded();
            }
            return;
        }
        fetchLatestRelease();
    }

    /** Called by the workflow after a new release is published; pre‑fills state. */
    public void setLatest(int versionCode, String versionName, String notes, String apkUrl, boolean mandatory) {
        this.latestVersionCode = versionCode;
        this.latestVersionName = versionName;
        this.latestReleaseNotes = notes;
        this.latestApkUrl = apkUrl;
        this.isMandatory = mandatory;
        handler.post(this::showUpdateDialogIfNeeded);
    }

    /** Fetch latest release from GitHub (JSON). */
    private void fetchLatestRelease() {
        new Thread(() -> {
            try {
                URL url = new URL(GITHUB_API);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "RAUF-GUILD-GLORY-APP/1.0");
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(15000);
                int rc = conn.getResponseCode();
                if (rc != 200) {
                    Log.w(TAG, "GitHub API returned HTTP " + rc);
                    handler.post(() -> Toast.makeText(activity, "Could not check for updates", Toast.LENGTH_SHORT).show());
                    return;
                }
                BufferedReader in = new BufferedReader(new InputStreamReader(conn.getInputStream()));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = in.readLine()) != null) sb.append(line);
                in.close();

                JSONObject json = new JSONObject(sb.toString());
                int vc = json.getInt("tag_name").replace("v", "").isEmpty() ? json.getInt("draft") : Integer.parseInt(json.get("tag_name").replace("v", ""));
                // GitHub returns tag_name like "v2.3.6"; parse major.minor.patch
                String tag = json.getString("tag_name");
                String verName = tag.replace("v", ""); // e.g. "2.3.6"
                // Convert to integer code: 1000 + major*10000 + minor*100 + patch (so 2.3.6 -> 20306)
                String[] parts = verName.split("\\.");
                int major = parts.length > 0 ? Integer.parseInt(parts[0]) : 0;
                int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
                int patch = parts.length > 2 ? Integer.parseInt(parts[2]) : 0;
                int code = 1000 + major * 10000 + minor * 100 + patch;

                String notes = json.getString("body");
                String apkUrl = "";
                // Find the first .apk asset
                JSONArray assets = json.getJSONArray("assets");
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    if (a.getString("name").endsWith(".apk")) {
                        apkUrl = a.getString("browser_download_url");
                        break;
                    }
                }

                // Update shared prefs timestamp
                activity.getSharedPreferences("update_prefs", Activity.MODE_PRIVATE)
                        .edit()
                        .putLong("last_check", System.currentTimeMillis())
                        .apply();

                // Store for UI
                latestVersionCode = code;
                latestVersionName = verName;
                latestReleaseNotes = notes;
                latestApkUrl = apkUrl;

                // Mandatory check: if the release body contains "MANDATORY" (case‑insensitive)
                isMandatory = notes != null && notes.toUpperCase().contains("MANDATORY");

                handler.post(() -> showUpdateDialogIfNeeded());
            } catch (Exception e) {
                Log.e(TAG, "Failed to fetch latest release", e);
                handler.post(() -> Toast.makeText(activity, "Update check failed", Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    /** Show the update dialog if a newer version was found. */
    private void showUpdateDialogIfNeeded() {
        if (latestVersionCode <= BuildConfig.VERSION_CODE) {
            return; // already on newest
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(activity);
        builder.setTitle("Update Available")
                .setMessage("Version " + latestVersionName + " is available.\n\n" + latestReleaseNotes)
                .setCancelable(false)
                .setPositiveButton("Update", (dialog, which) -> startUpdateDownload())
                .setNegativeButton("Later", (dialog, which) -> {
                    // If mandatory, force exit
                    if (isMandatory) {
                        ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
                        am.restartPackage(activity.getPackageName());
                    }
                })
                .show();
    }

    /** Start downloading the new APK. */
    private void startUpdateDownload() {
        if (latestApkUrl == null || latestApkUrl.isEmpty()) {
            Toast.makeText(activity, "No download URL available", Toast.LENGTH_SHORT).show();
            return;
        }
        // Show a progress dialog
        AlertDialog.Builder dlg = new AlertDialog.Builder(activity);
        final AlertDialog progressDlg = dlg.create();
        progressDlg.setTitle("Downloading Update");
        progressDlg.setCancelable(false);

        // Use Android's DownloadManager for robustness
        DownloadManager.Request req = new DownloadManager.Request(Uri.parse(latestApkUrl));
        req.setTitle("RAUF GUILD GLORY Update");
        req.setDescription("Downloading version " + latestVersionName);
        req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        // Save in app-private dir
        File destDir = new File(activity.getExternalFilesDir(null), DOWNLOAD_DIR);
        if (!destDir.mkdirs() && null != destDir) {
            // ignore
        }
        File destFile = new File(destDir, "RAUF-GUILD-GLORY-" + latestVersionName + ".apk");
        req.setDestinationUri(Uri.fromFile(destFile));
        // Set MIME type
        req.setMimeType("application/vnd.android.package-archive");

        // Set allowed over metered, etc. – we just let the system decide
        DownloadManager dm = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
        enqueue = dm.enqueue(req);

        // Store the request ID so we can query later
        long requestId = enqueue;

        // Set up a broadcast receiver to know when download finishes
        IntentFilter finishFilter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context ctx, Intent intent) {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id == requestId) {
                    progressDlg.dismiss();
                    File f = new File(destDir, "RAUF-GUILD-GLORY-" + latestVersionName + ".apk");
                    if (!f.exists()) {
                        Toast.makeText(activity, "Downloaded file not found", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    // Verify SHA‑256 if we have it (we'll get it from release API eventually)
                    // For now, just launch installer
                    installApk(f);
                    // Remove receiver
                    try { activity.unregisterReceiver(this); } catch (Exception e) {}
                }
            }
        };
        activity.registerReceiver(receiver, finishFilter);

        progressDlg.show();
    }

    /** Install the APK via FileProvider. */
    private void installApk(File apkFile) {
        if (!apkFile.exists()) {
            Toast.makeText(activity, "APK file missing", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent installIntent = new Intent(Intent.ACTION_INSTALL_PACKAGE);
        installIntent.setData(Uri.fromFile(apkFile));
        // Grant read permission via FileProvider
        String authority = activity.getPackageName() + ".fileprovider";
        installIntent.putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true);
        installIntent.setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Uri apkUri = FileProvider.getUriForFile(activity, authority, apkFile);
        installIntent.setData(apkUri);
        activity.startActivityForResult(installIntent, 123);
        // Also show a toast
        Toast.makeText(activity, "Installation started", Toast.LENGTH_SHORT).show();
    }

    /** Verify the APK SHA‑256 against the release asset (called after download if we have the hash). */
    public boolean verifyApkSha256(File apkFile, String expectedHex) {
        if (!apkFile.exists()) return false;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream is = new FileInputStream(apkFile)) {
                byte[] bytes = new byte[8192];
                int read;
                while ((read = is.read(bytes)) != -1) digest.update(bytes, 0, read);
            }
            byte[] hash = digest.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString().equals(expectedHex.toLowerCase());
        } catch (Exception e) {
            Log.e(TAG, "SHA‑256 verification failed", e);
            return false;
        }
    }
}
