package dev.local.altinvpn;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.LruCache;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

public class MainActivity extends Activity {
    private static final int REQ_FILE_CHOOSER = 1042;
    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;
    private final LruCache<String, byte[]> iconCache = new LruCache<>(180);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window w = getWindow();
        w.setStatusBarColor(Color.parseColor("#09090B"));
        w.setNavigationBarColor(Color.parseColor("#0C0C0F"));

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#09090B"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setDatabaseEnabled(true);

        webView.addJavascriptInterface(new AltinBridge(), "AltinAndroid");

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Altin")
                        .setMessage(message)
                        .setPositiveButton(android.R.string.ok, (d, which) -> result.confirm())
                        .setNegativeButton(android.R.string.cancel, (d, which) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onShowFileChooser(
                    WebView webView,
                    ValueCallback<Uri[]> callback,
                    FileChooserParams params
            ) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("*/*");
                    intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain"});
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest req) {
                if (req != null && req.getUrl() != null) {
                    Uri u = req.getUrl();
                    String path = u.getPath();
                    if (path != null && path.startsWith("/app-icon/")) {
                        try {
                            String pkg = URLDecoder.decode(path.substring("/app-icon/".length()), "UTF-8");
                            byte[] png = loadAppIconPng(pkg);
                            if (png != null && png.length > 0) {
                                return new WebResourceResponse("image/png", null, new ByteArrayInputStream(png));
                            }
                        } catch (Exception ignored) {}
                        return new WebResourceResponse("image/png", null, new ByteArrayInputStream(new byte[0]));
                    }
                }
                return super.shouldInterceptRequest(view, req);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req != null && req.isForMainFrame()) {
                    String html = "<html><body style='background:#09090b;color:#f4f4f5;font-family:sans-serif;"
                            + "display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;margin:0;padding:24px;text-align:center'>"
                            + "<h2 style='color:#d4af37;margin:0 0 8px'>Altin VPN</h2>"
                            + "<p style='color:#8b8b97;font-size:14px;margin:0 0 20px'>Daemon is starting or not installed.<br>Ensure Altin KernelSU module is active.</p>"
                            + "<button onclick=\"location.href='" + AltinApi.BASE_URL + "/'\" "
                            + "style='background:#d4af37;color:#0a0a0c;border:none;border-radius:12px;padding:12px 24px;font-weight:700;font-size:14px'>Retry</button>"
                            + "</body></html>";
                    view.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
                }
            }
        });

        setContentView(webView);
        webView.loadUrl(AltinApi.BASE_URL + "/");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback != null) {
                Uri[] results = null;
                if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private byte[] loadAppIconPng(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        byte[] cached = iconCache.get(pkg);
        if (cached != null) return cached;
        try {
            PackageManager pm = getPackageManager();
            Drawable d = pm.getApplicationIcon(pkg);
            Bitmap bmp;
            if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                Bitmap orig = ((BitmapDrawable) d).getBitmap();
                bmp = Bitmap.createScaledBitmap(orig, 72, 72, true);
            } else {
                bmp = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bmp);
                d.setBounds(0, 0, 72, 72);
                d.draw(canvas);
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream(2048);
            bmp.compress(Bitmap.CompressFormat.PNG, 90, baos);
            byte[] bytes = baos.toByteArray();
            iconCache.put(pkg, bytes);
            return bytes;
        } catch (Exception e) {
            return null;
        }
    }

    private final class AltinBridge {
        @JavascriptInterface
        public String getAppLabelsJson() {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            StringBuilder sb = new StringBuilder(apps.size() * 48);
            sb.append('{');
            boolean first = true;
            for (ApplicationInfo ai : apps) {
                if (ai == null || ai.packageName == null) continue;
                CharSequence cs = pm.getApplicationLabel(ai);
                String label = cs != null ? cs.toString() : ai.packageName;
                if (!first) sb.append(',');
                first = false;
                appendJsonStr(sb, ai.packageName);
                sb.append(':');
                appendJsonStr(sb, label);
            }
            sb.append('}');
            return sb.toString();
        }

        @JavascriptInterface
        public String saveBackupFile(String filename, String content) {
            try {
                String safeName = (filename == null || filename.trim().isEmpty())
                        ? "altin-backup.json"
                        : filename.replaceAll("[^a-zA-Z0-9._-]", "_");
                byte[] bytes = (content != null ? content : "").getBytes(StandardCharsets.UTF_8);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    cv.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                    cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (uri == null) return "{\"ok\":false,\"error\":\"MediaStore insert failed\"}";
                    try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                        if (os == null) return "{\"ok\":false,\"error\":\"Cannot open output stream\"}";
                        os.write(bytes);
                    }
                    return "{\"ok\":true,\"path\":\"Downloads/" + safeName + "\"}";
                } else {
                    File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (!dir.exists()) dir.mkdirs();
                    File f = new File(dir, safeName);
                    try (FileOutputStream fos = new FileOutputStream(f)) {
                        fos.write(bytes);
                    }
                    return "{\"ok\":true,\"path\":\"Downloads/" + safeName + "\"}";
                }
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage().replace("\"", "'") : "write failed";
                return "{\"ok\":false,\"error\":\"" + msg + "\"}";
            }
        }

        @JavascriptInterface
        public void shareText(String title, String content) {
            runOnUiThread(() -> {
                try {
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("text/plain");
                    send.putExtra(Intent.EXTRA_SUBJECT, title != null ? title : "Altin VPN Backup");
                    send.putExtra(Intent.EXTRA_TEXT, content != null ? content : "");
                    startActivity(Intent.createChooser(send, title != null ? title : "Export Altin Backup"));
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public boolean copyToClipboard(String text) {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Altin", text != null ? text : ""));
                    return true;
                }
            } catch (Exception ignored) {}
            return false;
        }
    }

    private static void appendJsonStr(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
        AltinApi.requestTileRefresh(getApplicationContext());
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }
}
