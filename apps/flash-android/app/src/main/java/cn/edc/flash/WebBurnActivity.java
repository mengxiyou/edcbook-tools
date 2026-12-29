package cn.edc.flash;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.webkit.*;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStream;
import java.util.Scanner;

/** 分享、验证及烧录均由 M5 官方网页完成。只给指定的顶层分享页提供串口。 */
public final class WebBurnActivity extends Activity {
    static final String ORIGIN = "https://burner.m5stack.com";
    private WebView web;
    private TextView status;
    private WebUsbSession session;
    private String page, script;
    private boolean failed, injecting;
    private int navigation;

    @SuppressLint("SetJavaScriptEnabled")
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String code = getIntent().getStringExtra("share");
        if (!ShareSource.webCode(code)) { finish(); return; }
        page = ORIGIN + "/share/firmware/" + code;
        setContentView(R.layout.web_burn);
        web = findViewById(R.id.web);
        status = findViewById(R.id.web_status);
        findViewById(R.id.web_back).setOnClickListener(v -> leave());
        try (InputStream input = getAssets().open("web-serial.js");
             Scanner scanner = new Scanner(input, "UTF-8")) {
            script = scanner.useDelimiter("\\A").next();
        } catch (IOException e) { unavailable(); return; }
        WebSettings settings = web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);
        settings.setUseWideViewPort(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return r.isForMainFrame() && !page.equals(r.getUrl().toString());
            }
            @Override public void onPageStarted(WebView v, String url, Bitmap icon) {
                detach();
                if (!page.equals(url)) { v.stopLoading(); unavailable(); return; }
                failed = false;
                status.setText(R.string.web_loading);
            }
            @Override public void onPageCommitVisible(WebView v, String url) { connect(url); }
            @Override public void onPageFinished(WebView v, String url) { connect(url); }
            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) unavailable();
            }
            @Override public void onReceivedHttpError(WebView v, WebResourceRequest r, WebResourceResponse e) {
                if (r.isForMainFrame()) unavailable();
            }
            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail detail) {
                detach();
                finish();
                return true;
            }
        });
        web.loadUrl(page);
    }

    private void connect(String url) {
        if (failed || injecting || session != null || !page.equals(url) || !page.equals(web.getUrl())) return;
        int current = navigation;
        injecting = true;
        web.evaluateJavascript(script, result -> {
            if (navigation != current || isFinishing() || isDestroyed()) return;
            injecting = false;
            if (!"true".equals(result) || !page.equals(web.getUrl())) { unavailable(); return; }
            WebMessagePort[] pair = web.createWebMessageChannel();
            session = new WebUsbSession(this, pair[0], status, () -> page.equals(web.getUrl()));
            web.postWebMessage(new WebMessage("edc-serial", new WebMessagePort[]{pair[1]}), Uri.parse(ORIGIN));
            status.setText(R.string.web_select);
        });
    }

    private void detach() {
        navigation++;
        injecting = false;
        if (session != null) { session.close(); session = null; }
    }

    private void unavailable() {
        failed = true;
        detach();
        status.setText(R.string.web_error);
    }

    private void leave() {
        if (session == null || !session.authorized()) { finish(); return; }
        new AlertDialog.Builder(this).setMessage(R.string.web_exit)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.web_exit_yes, (dialog, which) -> finish()).show();
    }

    @Override public void onBackPressed() { leave(); }
    @Override protected void onDestroy() {
        detach();
        if (web != null) {
            web.setWebViewClient(new WebViewClient());
            web.stopLoading();
            ((android.view.ViewGroup) web.getParent()).removeView(web);
            web.destroy();
        }
        super.onDestroy();
    }
}
