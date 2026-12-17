package com.tubebook.ai;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Message;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Clean, isolated Google/YouTube Sign-In modal WebView.
 *
 * Why a dedicated clean WebView is essential:
 * - Zero JavascriptInterface bridges (Google BotGuard detects injected window bridges)
 * - Zero JS injection or AdBlock interception during authentication
 * - Uses genuine WebSettings.getDefaultUserAgent(context) matching real Chromium Sec-CH-UA headers
 *   (identical to Metrolist/InnerTune's proven 2026 sign-in flow)
 * - Full support for multi-window popups (2FA, Workspace SSO, account switchers)
 * - Shares CookieManager automatically with MainActivity's YouTube WebView
 * - Includes mode switcher (Default / No-WV / EmbeddedSetup) + manual Cookie import fallback
 */
public class YouTubeLoginDialog {

    public interface Callback {
        void onLoginSuccess();
    }

    private static final String URL_MODE_DEFAULT =
            "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fmusic.youtube.com";
    private static final String URL_MODE_MWEB =
            "https://accounts.google.com/ServiceLogin?continue=https%3A%2F%2Fm.youtube.com";
    private static final String URL_MODE_EMBEDDED =
            "https://accounts.google.com/EmbeddedSetup?continue=https%3A%2F%2Fm.youtube.com";

    private final Context context;
    private final Callback callback;

    private Dialog dialog;
    private WebView loginWebView;
    private ProgressBar progressBar;
    private TextView statusHint;
    private TextView modeBtn;
    private final List<WebView> popupWebViews = new ArrayList<>();

    private int loginMode = 0; // 0 = Default (Metrolist), 1 = Clean Chrome UA, 2 = EmbeddedSetup
    private boolean completed = false;

    public YouTubeLoginDialog(Context context, Callback callback) {
        this.context = context;
        this.callback = callback;
    }

    public static boolean isYouTubeLoggedIn() {
        CookieManager cm = CookieManager.getInstance();
        String c1 = cm.getCookie("https://m.youtube.com");
        String c2 = cm.getCookie("https://music.youtube.com");
        String c3 = cm.getCookie("https://www.youtube.com");
        return hasAuthCookies(c1) || hasAuthCookies(c2) || hasAuthCookies(c3);
    }

    private static boolean hasAuthCookies(String cookies) {
        if (cookies == null || cookies.isEmpty()) return false;
        return cookies.contains("SAPISID=")
                || cookies.contains("__Secure-3PAPISID=")
                || cookies.contains("LOGIN_INFO=");
    }

    @SuppressLint("SetJavaScriptEnabled")
    public void show() {
        completed = false;
        dialog = new Dialog(context, android.R.style.Theme_Material_NoActionBar);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0F131D);

        // --- Top Bar ---
        LinearLayout topBar = new LinearLayout(context);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xFF101318);
        topBar.setPadding(dp(10), dp(8), dp(10), dp(8));

        TextView closeBtn = makeBtn("✕", 0xFF1A1E26, 0xFFD4D8E1);
        closeBtn.setOnClickListener(v -> dismissSafely());

        TextView titleTv = new TextView(context);
        titleTv.setText("Đăng nhập YouTube");
        titleTv.setTextColor(0xFFFFFFFF);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setPadding(dp(10), 0, dp(6), 0);

        modeBtn = makeBtn("Chế độ 1", 0xFF1A1E26, 0xFFD4D8E1);
        modeBtn.setOnClickListener(v -> cycleModeAndReload());

        TextView cookieBtn = makeBtn("Cookie", 0xFF1A1E26, 0xFFD4D8E1);
        cookieBtn.setOnClickListener(v -> showManualCookieDialog());

        TextView doneBtn = makeBtn("Xong", 0xFF283040, 0xFFFFFFFF);
        doneBtn.setOnClickListener(v -> finishAndCheckCookies(true));

        topBar.addView(closeBtn);
        topBar.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(modeBtn);
        topBar.addView(space(dp(5)));
        topBar.addView(cookieBtn);
        topBar.addView(space(dp(5)));
        topBar.addView(doneBtn);
        root.addView(topBar);

        // Thin loading bar + hint bar
        progressBar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setIndeterminate(true);
        progressBar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));
        root.addView(progressBar);

        statusHint = new TextView(context);
        statusHint.setText("Chế độ 1 (WebView gốc). Nếu bị chặn, bấm 'Chế độ 1' để đổi chế độ hoặc dùng '📋 Cookie'.");
        statusHint.setTextColor(0xFF94A3B8);
        statusHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        statusHint.setBackgroundColor(0xFF0B0E14);
        statusHint.setPadding(dp(10), dp(5), dp(10), dp(5));
        root.addView(statusHint);

        // --- Pristine Login WebView (ZERO JS interfaces, ZERO injection, ZERO adblocking) ---
        loginWebView = new WebView(context);
        configureLoginWebView(loginWebView, false);
        root.addView(loginWebView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(root);
        dialog.setOnDismissListener(d -> cleanupWebViews());

        Window win = dialog.getWindow();
        if (win != null) {
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        dialog.show();
        loadCurrentMode();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureLoginWebView(WebView wv, boolean isPopup) {
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(wv, true);

        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        ws.setAllowFileAccess(false);
        ws.setAllowContentAccess(false);
        ws.setSupportZoom(true);
        ws.setBuiltInZoomControls(true);
        ws.setDisplayZoomControls(false);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        ws.setSupportMultipleWindows(true);
        ws.setJavaScriptCanOpenWindowsAutomatically(true);
        ws.setUserAgentString(getUaForCurrentMode());

        if (!isPopup) {
            wv.setWebViewClient(new WebViewClient() {
                @Override
                public void onPageStarted(WebView view, String url, Bitmap favicon) {
                    super.onPageStarted(view, url, favicon);
                    if (progressBar != null) progressBar.setVisibility(View.VISIBLE);
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    if (progressBar != null) progressBar.setVisibility(View.INVISIBLE);
                    checkUrlForAutoComplete(url);
                }

                @Override
                public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                    super.doUpdateVisitedHistory(view, url, isReload);
                    checkUrlForAutoComplete(url);
                }

                @Override
                public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                    Uri uri = request.getUrl();
                    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
                    if (!"https".equals(scheme) && !"http".equals(scheme)) {
                        // Block intent://, market://, googleapp:// so login never breaks with ERR_UNKNOWN_URL_SCHEME
                        return true;
                    }
                    return false;
                }
            });

            wv.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                    if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) {
                        return false;
                    }
                    WebView popup = new WebView(context);
                    configureLoginWebView(popup, true);
                    popup.setWebViewClient(new WebViewClient() {
                        @Override
                        public void onPageStarted(WebView pv, String url, Bitmap favicon) {
                            if (url != null && url.startsWith("https://")) {
                                loginWebView.loadUrl(url);
                                disposePopup(pv);
                            }
                        }

                        @Override
                        public boolean shouldOverrideUrlLoading(WebView pv, WebResourceRequest request) {
                            String url = request.getUrl().toString();
                            if (url.startsWith("https://")) {
                                loginWebView.loadUrl(url);
                            }
                            disposePopup(pv);
                            return true;
                        }
                    });
                    popupWebViews.add(popup);
                    ((WebView.WebViewTransport) resultMsg.obj).setWebView(popup);
                    resultMsg.sendToTarget();
                    return true;
                }
            });
        }
    }

    private void disposePopup(WebView popup) {
        if (loginWebView != null) {
            loginWebView.post(() -> {
                if (popupWebViews.remove(popup)) {
                    try {
                        popup.stopLoading();
                        popup.removeAllViews();
                        popup.destroy();
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
    }

    private String getUaForCurrentMode() {
        String nativeUa = WebSettings.getDefaultUserAgent(context);
        if (loginMode == 1) {
            // Strip "; wv" marker while preserving exact Chromium version matching Sec-CH-UA
            return nativeUa.replace("; wv)", ")").replace("; wv;", ";");
        }
        // Mode 0 (Metrolist default) & Mode 2 (EmbeddedSetup) use unmodified native WebView UA
        return nativeUa;
    }

    private void loadCurrentMode() {
        if (loginWebView == null) return;
        loginWebView.getSettings().setUserAgentString(getUaForCurrentMode());
        if (loginMode == 0) {
            modeBtn.setText("Chế độ 1");
            statusHint.setText("Chế độ 1 (WebView gốc chuẩn Metrolist) — đang tải đăng nhập Google...");
            loginWebView.loadUrl(URL_MODE_DEFAULT);
        } else if (loginMode == 1) {
            modeBtn.setText("Chế độ 2");
            statusHint.setText("Chế độ 2 (Chrome Mobile không đánh dấu wv) — đang tải đăng nhập...");
            loginWebView.loadUrl(URL_MODE_MWEB);
        } else {
            modeBtn.setText("Chế độ 3");
            statusHint.setText("Chế độ 3 (Google EmbeddedSetup) — đang tải đăng nhập...");
            loginWebView.loadUrl(URL_MODE_EMBEDDED);
        }
    }

    private void cycleModeAndReload() {
        loginMode = (loginMode + 1) % 3;
        loadCurrentMode();
    }

    private void checkUrlForAutoComplete(String url) {
        if (completed || url == null) return;
        String lower = url.toLowerCase(Locale.US);
        boolean backOnYouTube = (lower.startsWith("https://music.youtube.com")
                || lower.startsWith("https://m.youtube.com")
                || lower.startsWith("https://www.youtube.com"))
                && !lower.contains("/signin");

        if (backOnYouTube && isYouTubeLoggedIn()) {
            finishAndCheckCookies(false);
        }
    }

    private void finishAndCheckCookies(boolean manualClick) {
        if (completed) return;
        try {
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {
        }
        if (isYouTubeLoggedIn()) {
            completed = true;
            Toast.makeText(context, "Đăng nhập YouTube thành công!", Toast.LENGTH_SHORT).show();
            dismissSafely();
            if (callback != null) callback.onLoginSuccess();
        } else if (manualClick) {
            Toast.makeText(context, "Chưa thấy cookie đăng nhập YouTube. Hãy đăng nhập xong hoặc bấm '📋 Cookie'.", Toast.LENGTH_LONG).show();
        }
    }

    private void showManualCookieDialog() {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(12), dp(16), dp(8));

        TextView guide = new TextView(context);
        guide.setText("Dùng khi tài khoản Google bật bảo mật cao chặn WebView:\n"
                + "Dán chuỗi Cookie từ youtube.com (dạng SAPISID=...; SID=...; HSID=...; SSID=...; APISID=...):");
        guide.setTextColor(0xFFCBD5E1);
        guide.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        box.addView(guide);

        EditText input = new EditText(context);
        input.setHint("SAPISID=...; SID=...; LOGIN_INFO=...");
        input.setHintTextColor(0xFF64748B);
        input.setTextColor(0xFFFFFFFF);
        input.setMinLines(4);
        input.setMaxLines(6);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        box.addView(input);

        new AlertDialog.Builder(context, R.style.DarkDialogTheme)
                .setTitle("📋 Nhập Cookie YouTube thủ công")
                .setView(box)
                .setPositiveButton("Áp dụng Cookie", (d, which) -> {
                    String raw = input.getText().toString().trim();
                    if (raw.isEmpty() || !raw.contains("=")) {
                        Toast.makeText(context, "Chuỗi cookie không hợp lệ", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    importCookieString(raw);
                    completed = true;
                    Toast.makeText(context, "Đã nạp Cookie YouTube thành công!", Toast.LENGTH_SHORT).show();
                    dismissSafely();
                    if (callback != null) callback.onLoginSuccess();
                })
                .setNegativeButton("Huỷ", null)
                .show();
    }

    private void importCookieString(String cookieHeader) {
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        String[] pairs = cookieHeader.split(";");
        for (String pair : pairs) {
            String trimmed = pair.trim();
            if (!trimmed.contains("=")) continue;
            String withAttrs = trimmed + "; Domain=.youtube.com; Path=/; Secure";
            cm.setCookie("https://m.youtube.com", withAttrs);
            cm.setCookie("https://www.youtube.com", withAttrs);
            cm.setCookie("https://music.youtube.com", withAttrs);
        }
        cm.flush();
    }

    private void dismissSafely() {
        if (dialog != null && dialog.isShowing()) {
            try {
                dialog.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    private void cleanupWebViews() {
        for (WebView pv : popupWebViews) {
            try {
                pv.stopLoading();
                pv.removeAllViews();
                pv.destroy();
            } catch (Throwable ignored) {
            }
        }
        popupWebViews.clear();
        if (loginWebView != null) {
            try {
                loginWebView.stopLoading();
                loginWebView.removeAllViews();
                loginWebView.destroy();
            } catch (Throwable ignored) {
            }
            loginWebView = null;
        }
    }

    private TextView makeBtn(String text, int bg, int fg) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(9), dp(6), dp(9), dp(6));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bg);
        gd.setCornerRadius(dp(10));
        gd.setStroke(dp(1), 0x33FFFFFF);
        tv.setBackground(gd);
        return tv;
    }

    private View space(int w) {
        View v = new View(context);
        v.setLayoutParams(new LinearLayout.LayoutParams(w, 1));
        return v;
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
