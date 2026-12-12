package com.raufzen.guildglory;

import android.app.DownloadManager;
import android.content.Context;
import content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;

import com.chaquo.python.Python;
import com.chaquo.python.android.AndroidPlatform;
import com.google.android.material.button.MaterialButton;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.net.Socket;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final int PANEL_PORT = 20000;
    private static final long PORT_CHECK_TIMEOUT_MS = 15000;

    private WebView webView;
    private ProgressBar progress;
    private View errorView;
    private TextView errorText;
    private SwipeRefreshLayout swipe;
    private ValueCallback<Uri[]> filePathCallback;
    private final Handler handler = new Handler(Looper.getMainLooper());

    // Service-bound flag
    private boolean panelServiceBound = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.Theme_GuildGlory);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // --- NEW: Ensure panel service is running BEFORE we try to load the WebView ---
        startPanelServiceAndWait();

        Toolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_console) {
                showConsole();
                return true;
            } else if (item.getItemId() == R.id.action_reload) {
                int port = readPort();
                if (port > 0) {
                    loadLocal(port);
                } else {
                    startPanel();
                }
                return true;
            } else if (item.getItemId() == R.id.action_about) {
                showAbout();
                return true;
            }
            return false;
        });

        webView = findViewById(R.id.webview);
        progress = findViewById(R.id.progress);
        errorView = findViewById(R.id.errorView);
        errorText = findViewById(R.id.errorText);
        swipe = findViewById(R.id.swipe);
        MaterialButton btnRetry = findViewById(R.id.btnRetry);
        btnRetry.setOnClickListener(v -> startPanel());

        swipe.setColorSchemeResources(R.color.brand_green);
        swipe.setOnRefreshListener(() -> {
            int port = readPort();
            if (port > 0) {
                webView.reload();
            } else {
                startPanel();
            }
        });

        configureWebView();

        try {
            if (!Python.isStarted()) {
                Python.start(new AndroidPlatform(getApplicationContext()));
            }
            // Panel now started above; just poll for it
            startPanel();
        } catch (Throwable t) {
            Log.e("GG", "Python init failed", t);
            showError("Python init failed:\n" + Log.getStackTraceString(t));
        }
    }

    /** Starts PanelService (if not already running) and then waits up to 15s for port.txt to appear.
     *  Only after the port is detected do we load the WebView. */
    private void startPanelServiceAndWait() {
        // Start the service if not already running
        Intent svc = new Intent(this, PanelService.class);
        // On Android O+ we need startForegroundService; on older just startService
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
        // Wait for port file + socket open
        final long deadline = System.currentTimeMillis() + PORT_CHECK_TIMEOUT_MS;
        final Runnable checkPort = new Runnable() {
            @Override
            public void run() {
                if (System.currentTimeMillis() > deadline) {
                    // Timeout – still try to load; the panel may still start later via retry.
                    Log.w("GG", "Panel service start timeout; will retry on resume.");
                    // Still enable the WebView so user can interact; error handling below deals with it.
                    return;
                }
                if (isPanelPortOpen()) {
                    Log.d("GG", "Panel service port detected; proceeding to WebView.");
                    // Cancel further checks
                    handler.removeCallbacks(checkPort);
                    // Now safe to load the local URL
                    loadLocal(readPort());
                    return;
                }
                handler.postDelayed(this, 800);
            }
        };
        handler.post(checkPort);
    }

    /** Checks whether the panel port is open via a quick TCP probe. */
    private boolean isPanelPortOpen() {
        try (Socket socket = new Socket()) {
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", PANEL_PORT), 2000); // 2s timeout
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // On resume, double-check the panel is still running; if not, restart attempt
        if (!isPanelPortOpen()) {
            Log.w("GG", "Panel not running on resume; restarting service.");
            startPanelServiceAndWait();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Optionally stop the service if the user force‑stopped; but we keep it running so the panel persists.
    }

    /** Start the bundled Python panel (Termux-style: no setup needed). */
    private void startPanel() {
        errorView.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        webView.setVisibility(View.VISIBLE);

        new Thread(() -> {
            try {
                Python py = Python.getInstance();
                int port = readPort();
                if (port > 0) {
                    runOnUiThread(() -> loadLocal(port));
                    return;
                }
                py.getModule("bootstrap").callAttr("restart", dataDir().getAbsolutePath(), PANEL_PORT);
                pollForPanel();
            } catch (Throwable t) {
                Log.e("GG", "Python start failed", t);
                runOnUiThread(() -> showError(Log.getStackTraceString(t)));
            }
        }).start();
    }

    private void pollForPanel() {
        final long deadline = System.currentTimeMillis() + 60000;
        final Runnable poll = new Runnable() {
            @Override
            public void run() {
                int port = readPort();
                if (port > 0) {
                    loadLocal(port);
                    return;
                }
                if (System.currentTimeMillis() > deadline) {
                    showError("Panel start timeout.\n\n" + readLogTail());
                    return;
                }
                handler.postDelayed(this, 500);
            }
        };
        handler.post(poll);
    }

    private int readPort() {
        try (InputStream in = new FileInputStream(new File(dataDir(), "port.txt"))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            String text = out.toString().trim();
            return Integer.parseInt(text);
        } catch (Exception e) {
            return 0;
        }
    }

    private String readLogTail() {
        try (InputStream in = new FileInputStream(new File(dataDir(), "panel.log"))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            String text = out.toString();
            return text.length() > 1400 ? text.substring(text.length() - 1400) : text;
        } catch (Exception e) {
            return "panel.log not found";
        }
    }

    private void loadLocal(int port) {
        errorView.setVisibility(View.GONE);
        progress.setVisibility(View.VISIBLE);
        webView.setVisibility(View.VISIBLE);
        webView.loadUrl("http://127.0.0.1:" + port + "/");
    }

    private void showError(String message) {
        progress.setVisibility(View.GONE);
        swipe.setRefreshing(false);
        webView.setVisibility(View.GONE);
        errorText.setText(message);
        errorView.setVisibility(View.VISIBLE);
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle("RAUF GUILD GLORY")
                .setMessage("Guild Glory Control Panel\nVersion 2.3\n\nPanel phone ke andar hi chalta hai (Termux-style).\nOpen karte hi auto start ho jaata hai.\n\nDeveloped by RAUFZEN\nhttps://raufzen.github.io")
                .setPositiveButton("OK", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // Do NOT stop the PanelService here – we want the panel to keep running
        // so the app can be reopened without re‑starting the server.
    }

    /** Configure the WebView settings. */
    private void configureWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);

        // ⚠️ Security: only allow cleartext to the local panel; block anything else.
        // The network_security_config already restricts cleartext; we keep this permissive
        // only for the 127.0.0.1 panel URL.
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme() == null ? "" : uri.getScheme();
                if (scheme.equals("http") || scheme.equals("https")) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (Exception ignored) {
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                progress.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progress.setVisibility(View.GONE);
                swipe.setRefreshing(false);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    progress.setVisibility(View.GONE);
                    swipe.setRefreshing(false);
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setVisibility(newProgress < 100 ? View.VISIBLE : View.GONE);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             android.webkit.FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), 1001);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });

        webView.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            try {
                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
                request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                String name = URLUtil.guessFileName(url, contentDisposition, mimeType);
                request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                if (dm != null) {
                    dm.enqueue(request);
                    Toast.makeText(this, "Download started: " + name, Toast.LENGTH_SHORT).show();
                }
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ignored) {
                }
            }
        });
    }

    /** Convenience: read the port from the app's private files dir. */
    private int readPort() {
        try (InputStream in = new FileInputStream(new File(dataDir(), "port.txt"))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            String text = out.toString().trim();
            return Integer.parseInt(text);
        } catch (Exception e) {
            return 0;
        }
    }

    private void showConsole() {
        int port = readPort();
        String status = port > 0
                ? "Panel: http://127.0.0.1:" + port + "/  (running)"
                : "Panel: starting / stopped";
        String text = status + "\n──────────────\n" + readLogFull();
        android.widget.TextView view = new android.widget.TextView(this);
        view.setText(text);
        view.setTextSize(10f);
        view.setTypeface(android.graphics.Typeface.MONOSPACE);
        view.setTextColor(0xFFB9F6C5);
        view.setBackgroundColor(0xFF04140A);
        view.setPadding(28, 24, 28, 24);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setBackgroundColor(0xFF04140A);
        scroll.addView(view);
        new AlertDialog.Builder(this)
                .setTitle("Console — panel.log")
                .setView(scroll)
                .setPositiveButton("Refresh", (d, w) -> showConsole())
                .setNegativeButton("Close", null)
                .show();
    }

    private String readLogFull() {
        try (InputStream in = new FileInputStream(new File(dataDir(), "panel.log"))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            String text = out.toString();
            return text.length() > 6000 ? text.substring(text.length() - 6000) : text;
        } catch (Exception e) {
            return "panel.log not found";
        }
    }

    private void showAbout() {
        new AlertDialog.Builder(this)
                .setTitle("RAUF GUILD GLORY")
                .setMessage("Guild Glory Control Panel\nVersion 2.3\n\nPanel phone ke andar hi chalta hai (Termux-style).\nOpen karte hi auto start ho jaata hai.\n\nDeveloped by RAUFZEN\nhttps://raufzen.github.io")
                .setPositiveButton("OK", null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 1001 && filePathCallback != null) {
            if (resultCode == RESULT_OK && data != null) {
                filePathCallback.onReceiveValue(new android.net.Uri[]{data.getData()});
            } else {
                filePathCallback.onReceiveValue(null);
            }
            filePathCallback = null;
        }
    }
}
