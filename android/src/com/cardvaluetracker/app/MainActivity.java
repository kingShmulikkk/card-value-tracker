package com.cardvaluetracker.app;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Shows the bundled page in a full-screen WebView and gives it the few things a web page can't do alone. */
public class MainActivity extends Activity {
    private static final String HOST = "appassets.androidplatform.net"; // reserved for apps, never a real site
    private static final String HOME = "https://raw.githubusercontent.com/kingShmulikkk/card-value-tracker/main/";
    private static final int SAVE = 1, OPEN = 2;
    /** BUILT_IN is the version of the page packed inside this app. SHELL goes up when this Java code changes. */
    static final int BUILT_IN = 3, SHELL = 3;
    private SharedPreferences prefs;
    private volatile File page;      // downloaded page in use, or null for the built-in one
    private long checked;
    private final ExecutorService updates = Executors.newSingleThreadExecutor();
    private WebView web;
    private String backup;
    private ValueCallback<Uri[]> chooser;
    private final ExecutorService net = Executors.newSingleThreadExecutor();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("app", MODE_PRIVATE);
        // A downloaded page that never reported it had started is broken: skip it from now on
        int trying = prefs.getInt("trying", 0);
        if (trying > 0) prefs.edit().putInt("skip", trying).putInt("trying", 0).commit();
        choosePage();
        web = new WebView(this);
        web.setBackgroundColor(Color.TRANSPARENT);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.addJavascriptInterface(new Bridge(), "AndroidApp");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                if (!HOST.equals(r.getUrl().getHost())) return null;
                try {
                    if ("/index.html".equals(r.getUrl().getPath())) {
                        choosePage();
                        File f = page;
                        return new WebResourceResponse("text/html", "utf-8", f != null ? new FileInputStream(f) : getAssets().open("index.html"));
                    }
                } catch (IOException e) { /* falls through to an empty reply */ }
                return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            }
            // Overrides the Android 7+ method; no @Override because the build kit here is older than that
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (HOST.equals(u.getHost())) return false;
                if ("https".equals(u.getScheme()) || "http".equals(u.getScheme())) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (Exception e) { say("No browser found"); }
                }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (chooser != null) chooser.onReceiveValue(null);
                chooser = cb;
                try {
                    startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), OPEN);
                } catch (Exception e) { chooser = null; return false; }
                return true;
            }
        });
        if (state == null || web.restoreState(state) == null) web.loadUrl("https://" + HOST + "/index.html");
    }

    @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); web.saveState(out); }
    @Override protected void onResume() { super.onResume(); web.onResume(); checkForUpdate(); }
    @Override protected void onPause() { web.onPause(); super.onPause(); }
    @Override protected void onDestroy() { net.shutdownNow(); updates.shutdownNow(); web.destroy(); super.onDestroy(); }

    @Override public void onBackPressed() { if (web.canGoBack()) web.goBack(); else super.onBackPressed(); }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        Uri u = result == RESULT_OK && data != null ? data.getData() : null;
        if (code == OPEN && chooser != null) {
            chooser.onReceiveValue(u == null ? null : new Uri[] {u});
            chooser = null;
        } else if (code == SAVE && u != null && backup != null) {
            try {
                OutputStream o = getContentResolver().openOutputStream(u, "wt");
                try { o.write(backup.getBytes("UTF-8")); } finally { o.close(); }
                say("✓");
            } catch (Exception e) { say("The backup was not saved"); }
            backup = null;
        }
    }

    private synchronized void choosePage() {
        File f = Updater.newest(getFilesDir(), BUILT_IN, prefs.getInt("skip", 0));
        page = f;
        // Marked until the page says it has started; only the first run of a new version is on trial
        int v = f == null ? 0 : Updater.version(f);
        if (v > 0 && prefs.getInt("good", 0) != v) prefs.edit().putInt("trying", v).commit();
    }

    private int version() { File f = page; return f == null ? BUILT_IN : Updater.version(f); }

    /** Looks for a newer page when the app opens, then at most once an hour. Without internet nothing changes. */
    private void checkForUpdate() {
        long now = System.currentTimeMillis();
        if (now - checked < 3600000L || updates.isShutdown()) return;
        checked = now;
        updates.execute(new Runnable() { @Override public void run() {
            final int found;
            try { found = Updater.check(HOME, getFilesDir(), version(), prefs.getInt("skip", 0), SHELL); }
            catch (Exception e) { checked = 0; return; }
            if (found == Updater.NOTHING) return;
            final String js = found == Updater.NEW_PAGE ? "window.appUpdated&&appUpdated()" : "window.appNeedsInstall&&appNeedsInstall()";
            runOnUiThread(new Runnable() { @Override public void run() { if (!isDestroyed()) web.evaluateJavascript(js, null); } });
        } });
    }

    private void say(String m) { Toast.makeText(this, m, Toast.LENGTH_SHORT).show(); }

    private final class Bridge {
        /** The page has started properly. */
        @JavascriptInterface public void ready(int v) { prefs.edit().putInt("good", v).putInt("trying", 0).commit(); }

        /** Lets the person choose where the backup file goes. */
        @JavascriptInterface public void saveBackup(final String json) {
            runOnUiThread(new Runnable() { @Override public void run() {
                backup = json;
                try {
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE, "card-value-tracker-backup.json"), SAVE);
                } catch (Exception e) { say("The backup was not saved"); }
            } });
        }

        /** Colours the system bars to match the theme. */
        @JavascriptInterface public void bar(final String top, final String bottom, final boolean darkTop, final boolean darkBottom) {
            runOnUiThread(new Runnable() { @Override public void run() {
                try {
                    getWindow().setStatusBarColor(Color.parseColor(top));
                    getWindow().setNavigationBarColor(Color.parseColor(bottom.length() == 4 ? "#" + bottom.charAt(1) + bottom.charAt(1) + bottom.charAt(2) + bottom.charAt(2) + bottom.charAt(3) + bottom.charAt(3) : bottom));
                    int f = 0;
                    if (darkTop) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                    if (darkBottom) f |= 0x10; // SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR, Android 8+
                    getWindow().getDecorView().setSystemUiVisibility(f);
                } catch (IllegalArgumentException e) { /* keep the old colours */ }
            } });
        }

        /** Looks one card up in PokeInvest's public search. The address is fixed, so the page can't reach other sites this way. */
        @JavascriptInterface public void chinesePrice(final String id, final String query) {
            if (net.isShutdown()) return;
            net.execute(new Runnable() { @Override public void run() {
                String body = "";
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL("https://www.pokeinvest.io/api/search?q=" + URLEncoder.encode(query, "UTF-8")).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(9000);
                    c.setRequestProperty("Accept", "application/json");
                    if (c.getResponseCode() == 200) {
                        InputStream in = c.getInputStream();
                        ByteArrayOutputStream b = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0 && b.size() < 500000) b.write(buf, 0, n);
                        body = b.toString("UTF-8");
                    }
                } catch (Exception e) { body = ""; } finally { if (c != null) c.disconnect(); }
                final String js = "window.cnDone&&cnDone(" + JSONObject.quote(id) + "," + JSONObject.quote(body) + ")";
                runOnUiThread(new Runnable() { @Override public void run() { if (!isDestroyed()) web.evaluateJavascript(js, null); } });
            } });
        }
    }
}
