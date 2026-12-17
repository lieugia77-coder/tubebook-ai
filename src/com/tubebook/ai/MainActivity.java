package com.tubebook.ai;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MainActivity hosting persistent Dual-WebView YouTube (Browse + Floating 16:9 Mini-Player/PiP)
 * and overnight anti-reload Facebook in a unified minimalist dark UI:
 * - Hybrid Native Hardware SurfaceView+MediaPlayer System PiP (HLS/MP4) with hardened WebView PiP fallback
 * - Native-style YouTube Floating 16:9 Mini-Player (shrinks live video in-place with zero detach/pause!)
 * - 1080p HD quality booster & zero-reflow 60/120fps WebView smoothness
 * - Automatic Vietnamese dubbing for foreign YouTube videos + DeepSeek Summary & Comment Synthesis
 * - Overnight zero-reload Facebook + ad-blocking + per-post Vietnamese Read-Aloud TTS
 */
public class MainActivity extends Activity implements KeepAliveMediaService.MediaControlCallback {

    private static final String YOUTUBE_HOME = "https://m.youtube.com/";
    private static final String FACEBOOK_HOME = "https://m.facebook.com/";
    private static final String ACTION_PIP_PLAY_PAUSE = "com.tubebook.ai.PIP_PLAY_PAUSE";
    private static final String ACTION_PIP_REWIND = "com.tubebook.ai.PIP_REWIND";
    private static final String ACTION_PIP_FORWARD = "com.tubebook.ai.PIP_FORWARD";
    private String cleanMobileUa;

    private final BroadcastReceiver pipActionReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            if (ACTION_PIP_PLAY_PAUSE.equals(act)) {
                onMediaPlayPause();
            } else if (ACTION_PIP_REWIND.equals(act)) {
                onMediaRewind();
            } else if (ACTION_PIP_FORWARD.equals(act)) {
                onMediaForward();
            }
        }
    };
    private boolean pipReceiverRegistered = false;

    private enum PlayerMode { HIDDEN, EXPANDED, MINI }

    private SettingsManager settings;
    private AdBlockEngine adBlockEngine;
    private DeepSeekClient deepSeekClient;
    private TtsPlayerManager ttsPlayer;
    private YouTubeDubbingManager dubbingManager;
    private AiBottomSheetDialog aiDialog;
    private VideoDubbingOverlayDialog videoDubDialog;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    // Core UI views
    private FrameLayout masterFrame;
    private LinearLayout rootLayout;
    private LinearLayout ytToolbar, fbToolbar;
    private TextView ytShieldBadge, ytLoginBtn, ytDubTopBtn;
    private TextView fbShieldBadge, fbLockBadge;
    private FrameLayout webContainer;
    private FrameLayout miniPlayerHost;
    private PersistentWebView ytBrowseWebView, ytWebView, fbWebView;
    private String lastOpenedVideoId = "";
    private long lastOpenedVideoMs = 0L;

    // Floating 16:9 Rounded Mini-Player container & native overlay controls (YouTube Premium style!)
    private FrameLayout ytPlayerContainer;
    private FrameLayout miniControlsOverlay;
    private TextView miniPlayBtn, miniCloseBtn;
    private View miniProgressFill;
    private final ViewOutlineProvider miniOutlineProvider = new ViewOutlineProvider() {
        @Override
        public void getOutline(View view, Outline outline) {
            outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(12));
        }
    };

    // Native Hardware System PiP Player (100% MediaCodec hardware decoding — never frozen by ColorOS/Chromium!)
    private FrameLayout nativePipContainer;
    private SurfaceView nativePipSurface;
    private ProgressBar nativePipSpinner;
    private MediaPlayer nativePipPlayer;
    private boolean nativePipSurfaceReady = false;
    private boolean nativePipActive = false;
    private boolean nativePipPrepared = false;
    private boolean nativePipUserPaused = false;
    private long nativePipTargetStartMs = 0L;
    private long nativePipLastPosMs = 0L;
    private boolean exitedPipPendingResume = false;
    private boolean hasPendingNativeHandoff = false;
    private long pendingNativeHandoffMs = 0L;
    private boolean pendingNativeHandoffPlay = false;
    private String cachedStreamVideoId = "";
    private String cachedStreamUrl = "";
    private String cachedStreamUa = "";

    private final Runnable nativePipTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!nativePipActive || nativePipPlayer == null) return;
            try {
                if (nativePipPrepared) {
                    int pos = nativePipPlayer.getCurrentPosition();
                    boolean playing = nativePipPlayer.isPlaying();
                    if (pos >= 0) {
                        nativePipLastPosMs = pos;
                        ytLastPositionMs = pos;
                        ytLastPositionWallMs = System.currentTimeMillis();
                    }
                    if (playing != ytIsPlaying) {
                        ytIsPlaying = playing;
                        updateSystemPipActions();
                        syncBackgroundService();
                    }
                    dubbingManager.onVideoTimeUpdate(currentWatchVideoId, nativePipLastPosMs, playing, 1.0f,
                            ytLastTitle, ytLastAuthor);
                }
            } catch (Throwable ignored) {
            }
            if (nativePipActive) {
                mainHandler.postDelayed(this, 300);
            }
        }
    };

    // Portrait docked minimalist Dubbing & Subtitle bar (zero overlap with video or YouTube header!)
    private LinearLayout portraitDubDock;
    private LinearLayout portraitSubBox;
    private TextView portraitSubVi, portraitSubOrig;
    private TextView portraitMinimizeBtn, portraitPipBtn;
    private LinearLayout portraitDubToggle;
    private View portraitDubDot;
    private TextView portraitDubToggleText, portraitDubMeta, portraitDubGearBtn;

    // Fullscreen-only sleek auto-fading micro-capsule + centered subtitle overlay
    private LinearLayout videoDubFloatBar;
    private View fsDubDot;
    private TextView videoDubToggleBtn, videoDubGearBtn;
    private LinearLayout dubSubtitleBox;
    private TextView dubSubtitleVi, dubSubtitleOrig;
    private final Runnable fsFloatFadeRunnable = () -> {
        if (videoDubFloatBar != null && videoDubFloatBar.getVisibility() == View.VISIBLE) {
            videoDubFloatBar.animate().alpha(0.35f).setDuration(420).start();
        }
    };

    // TTS Mini-Player Bar
    private LinearLayout ttsMiniBar;
    private TextView ttsMiniTitle, ttsMiniText, ttsMiniPlayBtn, ttsMiniSpeedBtn;

    // Bottom Navigation Tabs
    private LinearLayout bottomTabBar;
    private TextView tabYtBtn, tabFbBtn;

    // Fullscreen video support
    private FrameLayout fullscreenContainer;
    private View customFullscreenView;
    private WebChromeClient.CustomViewCallback customViewCallback;

    // State
    private int activeTab = 0; // 0 = YouTube, 1 = Facebook
    private PlayerMode playerMode = PlayerMode.HIDDEN;
    private PlayerMode modeBeforePip = PlayerMode.EXPANDED;
    private boolean isInSystemPip = false;
    private String currentWatchVideoId = "";
    private boolean ytIsPlaying = false;
    private long ytLastPositionMs = 0L;
    private long ytLastPositionWallMs = 0L;
    private String ytLastTitle = "";
    private String ytLastAuthor = "";
    private String lastDubBadge = "";
    private boolean lastDubActive = false;
    private boolean lastDubHasVideo = false;
    private String lastSubVi = "";
    private String lastSubOrig = "";
    private long lastBackPressMs = 0L;
    private boolean fbRestoredScrollOnce = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        settings = new SettingsManager(this);
        adBlockEngine = new AdBlockEngine();
        deepSeekClient = new DeepSeekClient(settings);
        ttsPlayer = new TtsPlayerManager(this, settings);
        dubbingManager = new YouTubeDubbingManager(this, settings, deepSeekClient);

        aiDialog = new AiBottomSheetDialog(this, settings, deepSeekClient, new AiBottomSheetDialog.HostActions() {
            @Override
            public void onSeekYouTubeTo(int seconds) {
                if (ytWebView != null) {
                    ytWebView.evaluateJavascript("window.__tbYtSeekTo && window.__tbYtSeekTo(" + seconds + ");", null);
                }
            }

            @Override
            public void onReadTextAloud(String title, String text) {
                if (ytWebView != null) {
                    ytWebView.evaluateJavascript("window.__tbYtPause && window.__tbYtPause();", null);
                }
                dubbingManager.stopPlaybackOnly();
                ttsPlayer.speakArticle("deepseek_ai", title, text);
            }

            @Override
            public void onOpenSettings() {
                openSettingsModal();
            }
        });

        videoDubDialog = new VideoDubbingOverlayDialog(this, settings, dubbingManager, deepSeekClient,
                new VideoDubbingOverlayDialog.HostActions() {
                    @Override
                    public void onRefetchCaptions() {
                        dubbingManager.forceReloadCaptions();
                        if (ytWebView != null) {
                            ytWebView.evaluateJavascript("window.__tbYtRefetchCaptions && window.__tbYtRefetchCaptions();", null);
                        }
                    }

                    @Override
                    public void onSeekToSeconds(int seconds) {
                        if (ytWebView != null) {
                            ytWebView.evaluateJavascript("window.__tbYtSeekTo && window.__tbYtSeekTo(" + seconds + ");", null);
                        }
                    }

                    @Override
                    public void onOpenDeepSeekSummary() {
                        openAiDialog(AiBottomSheetDialog.TAB_SUMMARY);
                    }

                    @Override
                    public void onOpenFullSettings() {
                        openSettingsModal();
                    }

                    @Override
                    public void onSubtitleStyleChanged() {
                        applyDubSubtitleSizes();
                        injectYouTubeScript();
                    }
                });

        setupListeners();
        buildUi();
        setupWebViews();

        KeepAliveMediaService.setCallback(this);
        try {
            IntentFilter pipFilter = new IntentFilter();
            pipFilter.addAction(ACTION_PIP_PLAY_PAUSE);
            pipFilter.addAction(ACTION_PIP_REWIND);
            pipFilter.addAction(ACTION_PIP_FORWARD);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(pipActionReceiver, pipFilter, 0x4); // Context.RECEIVER_NOT_EXPORTED
            } else {
                registerReceiver(pipActionReceiver, pipFilter);
            }
            pipReceiverRegistered = true;
        } catch (Throwable ignored) {
        }
        requestNotificationPermissionIfNeeded();
        syncBackgroundService();

        // Handle shared link or restore last active tab
        if (!handleIncomingIntent(getIntent())) {
            switchTab(settings.getActiveTab());
        }

        // Silent GitHub Releases auto-update check (throttled to every 6 hours)
        mainHandler.postDelayed(() -> AppUpdateChecker.checkForUpdates(MainActivity.this, settings, false), 4000);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent);
    }

    private boolean handleIncomingIntent(Intent intent) {
        if (intent == null) return false;
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null) {
                if (shared.contains("youtu.be") || shared.contains("youtube.com")) {
                    String url = extractFirstUrl(shared);
                    if (url != null) {
                        switchTab(0);
                        String vid = extractYouTubeVideoId(url);
                        if (vid != null && !vid.isEmpty()) {
                            openVideoInPlayer("https://m.youtube.com/watch?v=" + vid, vid);
                        } else if (ytBrowseWebView != null) {
                            ytBrowseWebView.loadUrl(url);
                        }
                        return true;
                    }
                } else if (shared.contains("facebook.com") || shared.contains("fb.watch")) {
                    String url = extractFirstUrl(shared);
                    if (url != null) {
                        switchTab(1);
                        fbWebView.loadUrl(url);
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void setupListeners() {
        dubbingManager.setCallback(new YouTubeDubbingManager.Callback() {
            @Override
            public void onDubStatusChanged(String badgeText, boolean active, boolean hasVideo) {
                lastDubBadge = badgeText == null ? "" : badgeText.replace("🔊 ", "").replace("🎙️ ", "").trim();
                lastDubActive = active;
                lastDubHasVideo = hasVideo;
                refreshDubUiLayout();
            }

            @Override
            public void onDubSubtitleChanged(String vietnameseLine, String originalLine) {
                lastSubVi = vietnameseLine == null ? "" : vietnameseLine.trim();
                lastSubOrig = originalLine == null ? "" : originalLine.trim();
                refreshDubUiLayout();
            }

            @Override
            public void onDuckVideoVolume(boolean ducked, float targetOriginalVolume) {
                if (ytWebView != null) {
                    ytWebView.evaluateJavascript(
                            "window.__tbYtSetDucking && window.__tbYtSetDucking(" + ducked + "," + targetOriginalVolume + ");", null);
                }
                if (nativePipActive && nativePipPlayer != null && nativePipPrepared) {
                    try {
                        float v = ducked ? Math.max(0f, Math.min(1f, targetOriginalVolume)) : 1.0f;
                        nativePipPlayer.setVolume(v, v);
                    } catch (Throwable ignored) {
                    }
                }
            }

            @Override
            public void onDirectStreamReady(String videoId, String streamUrl, String userAgent) {
                cacheDirectStreamUrl(videoId, streamUrl, userAgent);
            }
        });

        ttsPlayer.setListener(new TtsPlayerManager.Listener() {
            @Override
            public void onTtsStateChanged(boolean active, boolean playing, String title, String currentText,
                                          int index, int total, String engineBadge) {
                if (ttsMiniBar == null) return;
                ttsMiniBar.setVisibility(active ? View.VISIBLE : View.GONE);
                if (active) {
                    ttsMiniTitle.setText(title + "  ·  " + (index + 1) + "/" + total + " · " + engineBadge);
                    ttsMiniText.setText(currentText);
                    ttsMiniPlayBtn.setText(playing ? "❚❚" : "▶");
                    ttsMiniSpeedBtn.setText(String.format(Locale.US, "%.2fx", settings.getTtsSpeed()));
                    KeepAliveMediaService.startOrUpdate(MainActivity.this, "tts",
                            "Đang đọc: " + title,
                            currentText.isEmpty() ? engineBadge : currentText,
                            playing);
                } else {
                    syncBackgroundService();
                }
            }

            @Override
            public void onTtsFinished(String sourceId) {
                if (fbWebView != null) {
                    fbWebView.evaluateJavascript("window.__tbFbSetActivePost && window.__tbFbSetActivePost('');", null);
                }
                syncBackgroundService();
            }
        });
    }

    @SuppressLint("ClickableViewAccessibility")
    private void buildUi() {
        masterFrame = new FrameLayout(this);
        masterFrame.setBackgroundColor(0xFF0B0D11);

        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);

        // --- Minimalist Top Toolbar Container ---
        FrameLayout topBarContainer = new FrameLayout(this);
        topBarContainer.setBackgroundColor(0xFF101318);
        topBarContainer.setPadding(dp(8), dp(6), dp(8), dp(6));

        // YouTube Minimalist Toolbar
        HorizontalScrollView ytScroll = new HorizontalScrollView(this);
        ytScroll.setHorizontalScrollBarEnabled(false);
        ytToolbar = new LinearLayout(this);
        ytToolbar.setOrientation(LinearLayout.HORIZONTAL);
        ytToolbar.setGravity(Gravity.CENTER_VERTICAL);

        ytLoginBtn = makePill("Đăng nhập", 0xFF1A1E26, 0xFFE5E7EB);
        ytLoginBtn.setOnClickListener(v -> openYouTubeSignIn());

        ytDubTopBtn = makePill("Dịch", 0xFF1A1E26, 0xFFD4D8E1);
        ytDubTopBtn.setOnClickListener(v -> videoDubDialog.show());

        TextView ytSummaryBtn = makePill("Tóm tắt", 0xFF1A1E26, 0xFFD4D8E1);
        ytSummaryBtn.setOnClickListener(v -> openAiDialog(AiBottomSheetDialog.TAB_SUMMARY));

        TextView ytCommentsBtn = makePill("Bình luận", 0xFF1A1E26, 0xFFD4D8E1);
        ytCommentsBtn.setOnClickListener(v -> openAiDialog(AiBottomSheetDialog.TAB_COMMENTS));

        TextView ytHomeBtn = makePill("Trang chủ", 0xFF1A1E26, 0xFF9CA3AF);
        ytHomeBtn.setOnClickListener(v -> {
            if (playerMode == PlayerMode.EXPANDED) {
                minimizeVideoToMini();
            }
            if (ytBrowseWebView != null) {
                ytBrowseWebView.loadUrl(YOUTUBE_HOME);
            }
        });

        ytShieldBadge = makePill("0 QC", 0xFF141820, 0xFF71717A);

        TextView ytSettingsBtn = makePill("Cài đặt", 0xFF1A1E26, 0xFFD4D8E1);
        ytSettingsBtn.setOnClickListener(v -> openSettingsModal());

        ytToolbar.addView(ytLoginBtn);
        ytToolbar.addView(hSpace(dp(5)));
        ytToolbar.addView(ytDubTopBtn);
        ytToolbar.addView(hSpace(dp(5)));
        ytToolbar.addView(ytSummaryBtn);
        ytToolbar.addView(hSpace(dp(5)));
        ytToolbar.addView(ytCommentsBtn);
        ytToolbar.addView(hSpace(dp(5)));
        ytToolbar.addView(ytHomeBtn);
        ytToolbar.addView(hSpace(dp(5)));
        ytToolbar.addView(ytSettingsBtn);
        ytToolbar.addView(hSpace(dp(5)));
        ytToolbar.addView(ytShieldBadge);
        ytScroll.addView(ytToolbar);
        topBarContainer.addView(ytScroll);

        // Facebook Minimalist Toolbar
        HorizontalScrollView fbScroll = new HorizontalScrollView(this);
        fbScroll.setHorizontalScrollBarEnabled(false);
        fbToolbar = new LinearLayout(this);
        fbToolbar.setOrientation(LinearLayout.HORIZONTAL);
        fbToolbar.setGravity(Gravity.CENTER_VERTICAL);

        TextView fbReadBtn = makePill("Đọc bài viết", 0xFF232936, 0xFFFFFFFF);
        fbReadBtn.setOnClickListener(v -> {
            if (fbWebView != null) {
                fbWebView.evaluateJavascript("window.__tbFbReadVisiblePost && window.__tbFbReadVisiblePost();", null);
            }
        });

        TextView fbReloadBtn = makePill("Tải lại", 0xFF1A1E26, 0xFFD4D8E1);
        fbReloadBtn.setOnClickListener(v -> {
            if (fbWebView != null) {
                fbWebView.evaluateJavascript("window.__tbFbManualReload ? window.__tbFbManualReload() : location.reload();", null);
            }
        });

        fbLockBadge = makePill("Giữ nền", 0xFF1A1E26, 0xFF9CA3AF);
        fbLockBadge.setOnClickListener(v -> Toast.makeText(this,
                "Đang bật bảo vệ Facebook chạy nền qua đêm không tự tải lại trang.", Toast.LENGTH_SHORT).show());

        TextView fbSettingsBtn = makePill("Cài đặt", 0xFF1A1E26, 0xFFD4D8E1);
        fbSettingsBtn.setOnClickListener(v -> openSettingsModal());

        fbShieldBadge = makePill("0 QC", 0xFF141820, 0xFF71717A);

        fbToolbar.addView(fbReadBtn);
        fbToolbar.addView(hSpace(dp(6)));
        fbToolbar.addView(fbReloadBtn);
        fbToolbar.addView(hSpace(dp(6)));
        fbToolbar.addView(fbLockBadge);
        fbToolbar.addView(hSpace(dp(6)));
        fbToolbar.addView(fbSettingsBtn);
        fbToolbar.addView(hSpace(dp(6)));
        fbToolbar.addView(fbShieldBadge);
        fbScroll.addView(fbToolbar);
        fbScroll.setVisibility(View.GONE);
        topBarContainer.addView(fbScroll);

        // Subtle divider line below top bar
        ytToolbar.setTag(ytScroll);
        fbToolbar.setTag(fbScroll);
        rootLayout.addView(topBarContainer);

        View topDivider = new View(this);
        topDivider.setBackgroundColor(0xFF1E222B);
        rootLayout.addView(topDivider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // --- Persistent Dual-WebView Container ---
        webContainer = new FrameLayout(this);
        LinearLayout.LayoutParams wcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        webContainer.setLayoutParams(wcLp);
        webContainer.addOnLayoutChangeListener((v, left, top, right, bottom, ol, ot, or, ob) -> {
            if (playerMode == PlayerMode.EXPANDED && !isInSystemPip) {
                // MUST post() after layout pass so Android 14 never drops requestLayout() and portraitDubDock is NEVER covered!
                webContainer.post(this::alignExpandedPlayerToWebContainer);
            }
        });
        rootLayout.addView(webContainer);

        // --- Portrait Docked Minimalist Dubbing & Minimize Strip (NEVER covers video or YouTube header!) ---
        portraitDubDock = new LinearLayout(this);
        portraitDubDock.setOrientation(LinearLayout.VERTICAL);
        portraitDubDock.setBackgroundColor(0xFF101319);
        portraitDubDock.setVisibility(View.GONE);

        View dubTopHairline = new View(this);
        dubTopHairline.setBackgroundColor(0xFF1E232E);
        portraitDubDock.addView(dubTopHairline, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // Clean docked bilingual subtitle strip (only appears while speaking in Portrait)
        portraitSubBox = new LinearLayout(this);
        portraitSubBox.setOrientation(LinearLayout.VERTICAL);
        portraitSubBox.setGravity(Gravity.CENTER_HORIZONTAL);
        portraitSubBox.setBackgroundColor(0xFF0C0F14);
        portraitSubBox.setPadding(dp(12), dp(6), dp(12), dp(6));
        portraitSubBox.setVisibility(View.GONE);

        portraitSubVi = new TextView(this);
        portraitSubVi.setTextColor(0xFFF8FAFC);
        portraitSubVi.setTypeface(Typeface.DEFAULT_BOLD);
        portraitSubVi.setGravity(Gravity.CENTER);
        portraitSubVi.setMaxLines(2);
        portraitSubBox.addView(portraitSubVi);

        portraitSubOrig = new TextView(this);
        portraitSubOrig.setTextColor(0xFF8B93A3);
        portraitSubOrig.setGravity(Gravity.CENTER);
        portraitSubOrig.setPadding(0, dp(2), 0, 0);
        portraitSubOrig.setMaxLines(2);
        portraitSubOrig.setVisibility(View.GONE);
        portraitSubBox.addView(portraitSubOrig);
        portraitDubDock.addView(portraitSubBox);

        // Sleek 1-line minimalist control bar: [ ⌄ Thu nhỏ ] [ ● Đang dịch ]  EN→VI · Hoài My  [ Tùy chỉnh ]
        LinearLayout dubCtrlRow = new LinearLayout(this);
        dubCtrlRow.setOrientation(LinearLayout.HORIZONTAL);
        dubCtrlRow.setGravity(Gravity.CENTER_VERTICAL);
        dubCtrlRow.setPadding(dp(8), dp(6), dp(10), dp(6));

        portraitMinimizeBtn = new TextView(this);
        portraitMinimizeBtn.setText("⌄");
        portraitMinimizeBtn.setTextColor(0xFFE5E7EB);
        portraitMinimizeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        portraitMinimizeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        portraitMinimizeBtn.setGravity(Gravity.CENTER);
        portraitMinimizeBtn.setPadding(dp(10), dp(2), dp(10), dp(5));
        portraitMinimizeBtn.setBackground(roundBg(0xFF181C25, 0xFF283040, dp(16)));
        portraitMinimizeBtn.setOnClickListener(v -> {
            if (playerMode == PlayerMode.EXPANDED) {
                minimizeVideoToMini();
            } else if (playerMode == PlayerMode.MINI) {
                expandVideoFromMini();
            }
        });

        portraitPipBtn = new TextView(this);
        portraitPipBtn.setText("PiP");
        portraitPipBtn.setTextColor(0xFFD4D8E1);
        portraitPipBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        portraitPipBtn.setTypeface(Typeface.DEFAULT_BOLD);
        portraitPipBtn.setGravity(Gravity.CENTER);
        portraitPipBtn.setPadding(dp(9), dp(6), dp(9), dp(6));
        portraitPipBtn.setBackground(roundBg(0xFF181C25, 0xFF283040, dp(16)));
        portraitPipBtn.setOnClickListener(v -> enterSystemPipNow());

        portraitDubToggle = new LinearLayout(this);
        portraitDubToggle.setOrientation(LinearLayout.HORIZONTAL);
        portraitDubToggle.setGravity(Gravity.CENTER_VERTICAL);
        portraitDubToggle.setPadding(dp(10), dp(6), dp(11), dp(6));
        portraitDubToggle.setBackground(roundBg(0xFF181C25, 0xFF283040, dp(18)));

        portraitDubDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotLp.rightMargin = dp(6);
        portraitDubDot.setLayoutParams(dotLp);
        portraitDubDot.setBackground(circleBg(0xFF64748B));
        portraitDubToggle.addView(portraitDubDot);

        portraitDubToggleText = new TextView(this);
        portraitDubToggleText.setText("Lồng tiếng");
        portraitDubToggleText.setTextColor(0xFFD4D8E1);
        portraitDubToggleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        portraitDubToggleText.setTypeface(Typeface.DEFAULT_BOLD);
        portraitDubToggle.addView(portraitDubToggleText);

        portraitDubToggle.setOnClickListener(v -> toggleDubbingFromUi());

        portraitDubMeta = new TextView(this);
        portraitDubMeta.setTextColor(0xFF8B93A3);
        portraitDubMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        portraitDubMeta.setSingleLine(true);
        portraitDubMeta.setEllipsize(android.text.TextUtils.TruncateAt.END);
        portraitDubMeta.setPadding(dp(8), dp(4), dp(8), dp(4));
        portraitDubMeta.setOnClickListener(v -> videoDubDialog.show());

        portraitDubGearBtn = new TextView(this);
        portraitDubGearBtn.setText("Tùy chỉnh");
        portraitDubGearBtn.setTextColor(0xFFD4D8E1);
        portraitDubGearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        portraitDubGearBtn.setTypeface(Typeface.DEFAULT_BOLD);
        portraitDubGearBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        portraitDubGearBtn.setBackground(roundBg(0xFF181C25, 0xFF283040, dp(16)));
        portraitDubGearBtn.setOnClickListener(v -> videoDubDialog.show());

        dubCtrlRow.addView(portraitMinimizeBtn);
        dubCtrlRow.addView(hSpace(dp(5)));
        dubCtrlRow.addView(portraitPipBtn);
        dubCtrlRow.addView(hSpace(dp(5)));
        dubCtrlRow.addView(portraitDubToggle);
        dubCtrlRow.addView(portraitDubMeta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dubCtrlRow.addView(portraitDubGearBtn);
        portraitDubDock.addView(dubCtrlRow);
        rootLayout.addView(portraitDubDock);

        // --- Minimalist TTS Mini-Player Bar ---
        ttsMiniBar = new LinearLayout(this);
        ttsMiniBar.setOrientation(LinearLayout.VERTICAL);
        ttsMiniBar.setBackgroundColor(0xFF141820);
        ttsMiniBar.setPadding(dp(10), dp(7), dp(10), dp(7));
        ttsMiniBar.setVisibility(View.GONE);

        ttsMiniTitle = new TextView(this);
        ttsMiniTitle.setTextColor(0xFF9CA3AF);
        ttsMiniTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        ttsMiniTitle.setTypeface(Typeface.DEFAULT_BOLD);
        ttsMiniTitle.setSingleLine(true);
        ttsMiniBar.addView(ttsMiniTitle);

        LinearLayout ttsCtrlRow = new LinearLayout(this);
        ttsCtrlRow.setOrientation(LinearLayout.HORIZONTAL);
        ttsCtrlRow.setGravity(Gravity.CENTER_VERTICAL);
        ttsCtrlRow.setPadding(0, dp(3), 0, 0);

        ttsMiniText = new TextView(this);
        ttsMiniText.setTextColor(0xFFF3F4F6);
        ttsMiniText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        ttsMiniText.setMaxLines(2);
        ttsCtrlRow.addView(ttsMiniText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView prevBtn = makeMiniBtn("‹");
        prevBtn.setOnClickListener(v -> ttsPlayer.prevChunk());
        ttsMiniPlayBtn = makeMiniBtn("❚❚");
        ttsMiniPlayBtn.setOnClickListener(v -> ttsPlayer.togglePlayPause());
        TextView nextBtn = makeMiniBtn("›");
        nextBtn.setOnClickListener(v -> ttsPlayer.nextChunk());
        ttsMiniSpeedBtn = makeMiniBtn("1.15x");
        ttsMiniSpeedBtn.setOnClickListener(v -> cycleTtsSpeed());
        TextView stopBtn = makeMiniBtn("✕");
        stopBtn.setOnClickListener(v -> ttsPlayer.stop());

        ttsCtrlRow.addView(hSpace(dp(4)));
        ttsCtrlRow.addView(prevBtn);
        ttsCtrlRow.addView(hSpace(dp(3)));
        ttsCtrlRow.addView(ttsMiniPlayBtn);
        ttsCtrlRow.addView(hSpace(dp(3)));
        ttsCtrlRow.addView(nextBtn);
        ttsCtrlRow.addView(hSpace(dp(3)));
        ttsCtrlRow.addView(ttsMiniSpeedBtn);
        ttsCtrlRow.addView(hSpace(dp(3)));
        ttsCtrlRow.addView(stopBtn);
        ttsMiniBar.addView(ttsCtrlRow);
        rootLayout.addView(ttsMiniBar);

        View botDivider = new View(this);
        botDivider.setBackgroundColor(0xFF1E222B);
        rootLayout.addView(botDivider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        // --- Minimalist Bottom 2-Tab Navigation Bar ---
        bottomTabBar = new LinearLayout(this);
        bottomTabBar.setOrientation(LinearLayout.HORIZONTAL);
        bottomTabBar.setBackgroundColor(0xFF0C0E13);
        bottomTabBar.setPadding(dp(10), dp(6), dp(10), dp(8));

        tabYtBtn = new TextView(this);
        tabYtBtn.setText("YouTube");
        tabYtBtn.setGravity(Gravity.CENTER);
        tabYtBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tabYtBtn.setTypeface(Typeface.DEFAULT_BOLD);
        tabYtBtn.setPadding(dp(10), dp(9), dp(10), dp(9));
        tabYtBtn.setOnClickListener(v -> switchTab(0));

        tabFbBtn = new TextView(this);
        tabFbBtn.setText("Facebook");
        tabFbBtn.setGravity(Gravity.CENTER);
        tabFbBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tabFbBtn.setTypeface(Typeface.DEFAULT_BOLD);
        tabFbBtn.setPadding(dp(10), dp(9), dp(10), dp(9));
        tabFbBtn.setOnClickListener(v -> switchTab(1));

        bottomTabBar.addView(tabYtBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bottomTabBar.addView(hSpace(dp(8)));
        bottomTabBar.addView(tabFbBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rootLayout.addView(bottomTabBar);

        masterFrame.addView(rootLayout, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Dedicated floating host layer for the 16:9 Rounded Mini-Player & seamless System PiP
        miniPlayerHost = new FrameLayout(this);
        masterFrame.addView(miniPlayerHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Fullscreen container sits on top of main UI & mini-player host
        fullscreenContainer = new FrameLayout(this);
        fullscreenContainer.setBackgroundColor(Color.BLACK);
        fullscreenContainer.setVisibility(View.GONE);
        masterFrame.addView(fullscreenContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // --- Fullscreen-ONLY Ultra-Compact Auto-Fading Dubbing Capsule (tucked top-left, draggable) ---
        videoDubFloatBar = new LinearLayout(this);
        videoDubFloatBar.setOrientation(LinearLayout.HORIZONTAL);
        videoDubFloatBar.setGravity(Gravity.CENTER_VERTICAL);
        videoDubFloatBar.setBackground(roundBg(0x9E0D1016, 0x38FFFFFF, dp(18)));
        videoDubFloatBar.setPadding(dp(8), dp(4), dp(6), dp(4));
        videoDubFloatBar.setVisibility(View.GONE);

        LinearLayout fsToggleHit = new LinearLayout(this);
        fsToggleHit.setOrientation(LinearLayout.HORIZONTAL);
        fsToggleHit.setGravity(Gravity.CENTER_VERTICAL);
        fsToggleHit.setPadding(dp(2), dp(2), dp(7), dp(2));

        fsDubDot = new View(this);
        LinearLayout.LayoutParams fsDotLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        fsDotLp.rightMargin = dp(5);
        fsDubDot.setLayoutParams(fsDotLp);
        fsDubDot.setBackground(circleBg(0xFF64748B));
        fsToggleHit.addView(fsDubDot);

        videoDubToggleBtn = new TextView(this);
        videoDubToggleBtn.setText("VI");
        videoDubToggleBtn.setTextColor(0xFFD4D8E1);
        videoDubToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        videoDubToggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
        fsToggleHit.addView(videoDubToggleBtn);

        View floatSep = new View(this);
        floatSep.setBackgroundColor(0x2EFFFFFF);
        floatSep.setLayoutParams(new LinearLayout.LayoutParams(dp(1), dp(12)));

        videoDubGearBtn = new TextView(this);
        videoDubGearBtn.setText("⚙");
        videoDubGearBtn.setTextColor(0xFFD4D8E1);
        videoDubGearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        videoDubGearBtn.setPadding(dp(8), dp(1), dp(5), dp(1));

        videoDubFloatBar.addView(fsToggleHit);
        videoDubFloatBar.addView(floatSep);
        videoDubFloatBar.addView(videoDubGearBtn);

        FrameLayout.LayoutParams floatLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        floatLp.gravity = Gravity.TOP | Gravity.START;
        floatLp.topMargin = dp(12);
        floatLp.leftMargin = dp(14);
        masterFrame.addView(videoDubFloatBar, floatLp);

        // Allow dragging the fullscreen micro-capsule anywhere while preserving crisp clicks & waking opacity
        attachDraggableClick(fsToggleHit, videoDubFloatBar, () -> {
            wakeFullscreenFloatBar();
            toggleDubbingFromUi();
        });
        attachDraggableClick(videoDubGearBtn, videoDubFloatBar, () -> {
            wakeFullscreenFloatBar();
            videoDubDialog.show();
        });

        // --- Fullscreen-ONLY Bilingual Subtitle Overlay ---
        dubSubtitleBox = new LinearLayout(this);
        dubSubtitleBox.setOrientation(LinearLayout.VERTICAL);
        dubSubtitleBox.setGravity(Gravity.CENTER_HORIZONTAL);
        dubSubtitleBox.setPadding(dp(12), dp(6), dp(12), dp(6));
        dubSubtitleBox.setBackground(roundBg(0xB80B0D11, 0x2BFFFFFF, dp(10)));
        dubSubtitleBox.setVisibility(View.GONE);

        dubSubtitleVi = new TextView(this);
        dubSubtitleVi.setTextColor(0xFFFFFFFF);
        dubSubtitleVi.setTypeface(Typeface.DEFAULT_BOLD);
        dubSubtitleVi.setGravity(Gravity.CENTER);
        dubSubtitleBox.addView(dubSubtitleVi);

        dubSubtitleOrig = new TextView(this);
        dubSubtitleOrig.setTextColor(0xFFB4BAC6);
        dubSubtitleOrig.setGravity(Gravity.CENTER);
        dubSubtitleOrig.setPadding(0, dp(2), 0, 0);
        dubSubtitleOrig.setVisibility(View.GONE);
        dubSubtitleBox.addView(dubSubtitleOrig);
        applyDubSubtitleSizes();

        FrameLayout.LayoutParams subLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        subLp.bottomMargin = dp(24);
        subLp.leftMargin = dp(18);
        subLp.rightMargin = dp(18);
        masterFrame.addView(dubSubtitleBox, subLp);

        setContentView(masterFrame);
    }

    private void toggleDubbingFromUi() {
        boolean nowOn = dubbingManager.toggleDubbingManually();
        if (nowOn && ytWebView != null && dubbingManager.getCueCount() == 0) {
            ytWebView.evaluateJavascript("window.__tbYtRefetchCaptions && window.__tbYtRefetchCaptions();", null);
        }
    }

    private void refreshDubUiLayout() {
        boolean isYt = (activeTab == 0);
        boolean isFullscreen = (customFullscreenView != null);
        boolean hasVideo = (playerMode != PlayerMode.HIDDEN) && (lastDubHasVideo || dubbingManager.hasActiveVideo() || !currentWatchVideoId.isEmpty());

        if (isInSystemPip) {
            if (portraitDubDock != null) portraitDubDock.setVisibility(View.GONE);
            if (videoDubFloatBar != null) videoDubFloatBar.setVisibility(View.GONE);
            if (dubSubtitleBox != null) dubSubtitleBox.setVisibility(View.GONE);
            return;
        }

        if (ytDubTopBtn != null) {
            if (lastDubActive && hasVideo) {
                ytDubTopBtn.setText("● Dịch");
                ytDubTopBtn.setBackground(roundBg(0xFF212836, 0xFF475569, dp(10)));
                ytDubTopBtn.setTextColor(0xFFFFFFFF);
            } else {
                ytDubTopBtn.setText("Dịch");
                ytDubTopBtn.setBackground(roundBg(0xFF1A1E26, 0xFF282E3A, dp(10)));
                ytDubTopBtn.setTextColor(0xFFD4D8E1);
            }
        }

        // 1. Portrait Docked Bar (ONLY shown in Portrait on YouTube tab when a video is open — zero overlap!)
        if (portraitDubDock != null) {
            boolean showDock = isYt && hasVideo && !isFullscreen;
            portraitDubDock.setVisibility(showDock ? View.VISIBLE : View.GONE);
            if (showDock) {
                if (portraitMinimizeBtn != null) {
                    portraitMinimizeBtn.setText(playerMode == PlayerMode.MINI ? "⌃" : "⌄");
                }
                if (lastDubActive) {
                    portraitDubToggle.setBackground(roundBg(0xFF212836, 0xFF475569, dp(18)));
                    portraitDubDot.setBackground(circleBg(0xFF4ADE80));
                    portraitDubToggleText.setText("Đang dịch");
                    portraitDubToggleText.setTextColor(0xFFFFFFFF);
                } else {
                    portraitDubToggle.setBackground(roundBg(0xFF171B24, 0xFF283040, dp(18)));
                    portraitDubDot.setBackground(circleBg(0xFF64748B));
                    portraitDubToggleText.setText("Lồng tiếng");
                    portraitDubToggleText.setTextColor(0xFFB4BAC6);
                }
                String metaText = buildCompactMetaText();
                portraitDubMeta.setText(metaText);
            }
        }

        // 2. Fullscreen-ONLY Ultra-Compact Micro-Capsule
        if (videoDubFloatBar != null) {
            boolean showFs = isYt && hasVideo && isFullscreen;
            boolean wasVisible = videoDubFloatBar.getVisibility() == View.VISIBLE;
            videoDubFloatBar.setVisibility(showFs ? View.VISIBLE : View.GONE);
            if (showFs) {
                if (lastDubActive) {
                    fsDubDot.setBackground(circleBg(0xFF4ADE80));
                    videoDubToggleBtn.setText("VI");
                    videoDubToggleBtn.setTextColor(0xFFFFFFFF);
                    videoDubFloatBar.setBackground(roundBg(0xB3121720, 0x4D94A3B8, dp(18)));
                } else {
                    fsDubDot.setBackground(circleBg(0xFF64748B));
                    videoDubToggleBtn.setText("VI");
                    videoDubToggleBtn.setTextColor(0xFF9CA3AF);
                    videoDubFloatBar.setBackground(roundBg(0x990C0F14, 0x33FFFFFF, dp(18)));
                }
                if (!wasVisible) {
                    wakeFullscreenFloatBar();
                }
            } else {
                mainHandler.removeCallbacks(fsFloatFadeRunnable);
            }
        }

        // 3. Subtitles: docked cleanly inside portraitDubDock in Portrait; frosted overlay ONLY in Fullscreen
        int subMode = settings.getYtDubSubMode();
        boolean hasVi = !lastSubVi.isEmpty();
        boolean showSub = (subMode != SettingsManager.SUB_MODE_HIDDEN) && isYt && hasVideo && hasVi;
        boolean showOrig = (subMode == SettingsManager.SUB_MODE_BILINGUAL)
                && !lastSubOrig.isEmpty()
                && !lastSubOrig.equalsIgnoreCase(lastSubVi);

        if (portraitSubBox != null) {
            boolean showPortraitSub = showSub && !isFullscreen;
            portraitSubBox.setVisibility(showPortraitSub ? View.VISIBLE : View.GONE);
            if (showPortraitSub) {
                portraitSubVi.setText(lastSubVi);
                portraitSubOrig.setVisibility(showOrig ? View.VISIBLE : View.GONE);
                if (showOrig) portraitSubOrig.setText(lastSubOrig);
            }
        }

        if (dubSubtitleBox != null) {
            boolean showFsSub = showSub && isFullscreen;
            dubSubtitleBox.setVisibility(showFsSub ? View.VISIBLE : View.GONE);
            if (showFsSub) {
                dubSubtitleVi.setText(lastSubVi);
                dubSubtitleOrig.setVisibility(showOrig ? View.VISIBLE : View.GONE);
                if (showOrig) dubSubtitleOrig.setText(lastSubOrig);
            }
        }

        if (playerMode == PlayerMode.EXPANDED && !isInSystemPip && webContainer != null) {
            webContainer.post(this::alignExpandedPlayerToWebContainer);
        }
    }

    private String buildCompactMetaText() {
        int cues = dubbingManager.getCueCount();
        String lang = dubbingManager.getSourceLanguageLabel();
        if (cues > 0) {
            String voice = lastDubBadge.isEmpty() ? "VI" : lastDubBadge;
            if (lastDubActive) {
                return lang + " → VI  ·  " + voice;
            }
            return lang + " → VI  ·  " + cues + " câu";
        }
        return lastDubBadge.isEmpty() ? "Chạm Tùy chỉnh" : lastDubBadge;
    }

    private void wakeFullscreenFloatBar() {
        if (videoDubFloatBar == null) return;
        mainHandler.removeCallbacks(fsFloatFadeRunnable);
        videoDubFloatBar.animate().cancel();
        videoDubFloatBar.setAlpha(1.0f);
        mainHandler.postDelayed(fsFloatFadeRunnable, 3500);
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachDraggableClick(View child, View container, Runnable onClick) {
        final float[] downRaw = new float[2];
        final float[] startTrans = new float[2];
        final boolean[] moved = new boolean[1];
        child.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    wakeFullscreenFloatBar();
                    downRaw[0] = event.getRawX();
                    downRaw[1] = event.getRawY();
                    startTrans[0] = container.getTranslationX();
                    startTrans[1] = container.getTranslationY();
                    moved[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - downRaw[0];
                    float dy = event.getRawY() - downRaw[1];
                    if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                        moved[0] = true;
                        container.setTranslationX(startTrans[0] + dx);
                        container.setTranslationY(startTrans[1] + dy);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    wakeFullscreenFloatBar();
                    if (!moved[0] && onClick != null) {
                        onClick.run();
                    }
                    return true;
            }
            return false;
        });
    }

    private void applyDubSubtitleSizes() {
        int sz = settings.getYtDubSubSize();
        float viSp = (sz == 0) ? 12.5f : (sz == 2 ? 16.5f : 14f);
        float origSp = (sz == 0) ? 10.5f : (sz == 2 ? 13f : 11.5f);
        if (dubSubtitleVi != null) dubSubtitleVi.setTextSize(TypedValue.COMPLEX_UNIT_SP, viSp);
        if (dubSubtitleOrig != null) dubSubtitleOrig.setTextSize(TypedValue.COMPLEX_UNIT_SP, origSp);
        if (portraitSubVi != null) portraitSubVi.setTextSize(TypedValue.COMPLEX_UNIT_SP, viSp);
        if (portraitSubOrig != null) portraitSubOrig.setTextSize(TypedValue.COMPLEX_UNIT_SP, origSp);
    }

    // --- Floating 16:9 Rounded YouTube Mini-Player Lifecycle ---

    private void openVideoInPlayer(String watchUrl, String videoId) {
        if (watchUrl == null || watchUrl.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (videoId != null && !videoId.isEmpty() && videoId.equals(lastOpenedVideoId) && (now - lastOpenedVideoMs) < 850) {
            if (playerMode == PlayerMode.MINI) expandVideoFromMini();
            return;
        }
        if (videoId != null && !videoId.isEmpty()) {
            lastOpenedVideoId = videoId;
            lastOpenedVideoMs = now;
        }
        switchTab(0);
        boolean sameVideo = videoId != null && !videoId.isEmpty() && videoId.equals(currentWatchVideoId);
        if (sameVideo && playerMode == PlayerMode.MINI) {
            expandVideoFromMini();
            return;
        }
        releaseNativePipPlayer();
        currentWatchVideoId = (videoId != null && !videoId.isEmpty()) ? videoId : "";
        ytLastPositionMs = 0L;
        ytLastPositionWallMs = now;
        if (!currentWatchVideoId.equals(cachedStreamVideoId)) {
            cachedStreamVideoId = "";
            cachedStreamUrl = "";
            cachedStreamUa = "";
        }
        if (!currentWatchVideoId.isEmpty()) {
            // Start native IOS/ANDROID caption + HLS stream pre-fetch immediately at t=0ms!
            dubbingManager.onVideoChanged(currentWatchVideoId, "", "", 0);
        }
        mountPlayerExpanded(true);
        ytWebView.loadUrl(watchUrl);
    }

    private void alignExpandedPlayerToWebContainer() {
        if (ytPlayerContainer == null || webContainer == null) return;
        int top = webContainer.getTop();
        int height = webContainer.getHeight();
        if (height <= 0) {
            webContainer.post(this::alignExpandedPlayerToWebContainer);
            return;
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) ytPlayerContainer.getLayoutParams();
        if (lp == null) {
            lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height);
        }
        boolean changed = (lp.width != ViewGroup.LayoutParams.MATCH_PARENT)
                || (lp.height != height)
                || (lp.topMargin != top)
                || (lp.rightMargin != 0)
                || (lp.leftMargin != 0)
                || (lp.gravity != (Gravity.TOP | Gravity.START));
        if (changed) {
            lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            lp.height = height;
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.topMargin = top;
            lp.leftMargin = 0;
            lp.rightMargin = 0;
            lp.bottomMargin = 0;
            ytPlayerContainer.setLayoutParams(lp);
        }
    }

    private void mountPlayerExpanded(boolean animateSlideUp) {
        if (ytPlayerContainer == null || ytWebView == null) return;
        boolean wasPlaying = ytIsPlaying;
        playerMode = PlayerMode.EXPANDED;
        ytWebView.evaluateJavascript("window.__tbYtSetMiniMode && window.__tbYtSetMiniMode(false);", null);

        ytPlayerContainer.animate().cancel();
        alignExpandedPlayerToWebContainer();
        ytPlayerContainer.setClipToOutline(false);
        ytPlayerContainer.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        ytPlayerContainer.setElevation(0f);
        ytPlayerContainer.setTranslationX(0f);
        ytPlayerContainer.setTranslationY(0f);
        ytPlayerContainer.setScaleX(1f);
        ytPlayerContainer.setScaleY(1f);
        ytPlayerContainer.setVisibility(View.VISIBLE);
        if (miniControlsOverlay != null) miniControlsOverlay.setVisibility(View.GONE);
        if (miniProgressFill != null) {
            ViewGroup.LayoutParams lp = miniProgressFill.getLayoutParams();
            lp.width = 0;
            miniProgressFill.setLayoutParams(lp);
        }

        if (animateSlideUp) {
            ytPlayerContainer.setTranslationY(dp(56));
            ytPlayerContainer.setAlpha(0.75f);
            ytPlayerContainer.animate()
                    .translationY(0f)
                    .alpha(1f)
                    .setDuration(200)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
        } else {
            ytPlayerContainer.setAlpha(1f);
        }
        if (wasPlaying) {
            ytWebView.evaluateJavascript("window.__tbYtEnsurePlaying && window.__tbYtEnsurePlaying();", null);
        }
        syncTabWebViewVisibility();
        refreshDubUiLayout();
        syncAutoEnterPip();
    }

    private void minimizeVideoToMini() {
        if (ytPlayerContainer == null || ytWebView == null || playerMode == PlayerMode.HIDDEN) return;
        if (customFullscreenView != null) {
            exitFullscreenVideo();
        }
        boolean wasPlaying = ytIsPlaying;
        playerMode = PlayerMode.MINI;
        ytWebView.evaluateJavascript("window.__tbYtSetMiniMode && window.__tbYtSetMiniMode(true);", null);

        ytPlayerContainer.animate().cancel();
        int miniW = dp(196);
        int miniH = dp(110); // Crisp 16:9 ratio matching YouTube Premium floating mini-player
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(miniW, miniH);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.topMargin = dp(52);
        lp.rightMargin = dp(10);
        ytPlayerContainer.setLayoutParams(lp);

        ytPlayerContainer.setOutlineProvider(miniOutlineProvider);
        ytPlayerContainer.setClipToOutline(true);
        ytPlayerContainer.setElevation(dp(12));
        ytPlayerContainer.setTranslationX(0f);
        ytPlayerContainer.setTranslationY(0f);
        ytPlayerContainer.setAlpha(1f);
        ytPlayerContainer.setVisibility(View.VISIBLE);
        ytPlayerContainer.setScaleX(0.92f);
        ytPlayerContainer.setScaleY(0.92f);
        ytPlayerContainer.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(180)
                .setInterpolator(new DecelerateInterpolator())
                .start();

        if (miniControlsOverlay != null) miniControlsOverlay.setVisibility(View.VISIBLE);
        if (miniPlayBtn != null) miniPlayBtn.setText(wasPlaying ? "❚❚" : "▶");

        if (wasPlaying) {
            ytWebView.evaluateJavascript("window.__tbYtEnsurePlaying && window.__tbYtEnsurePlaying();", null);
        }
        syncTabWebViewVisibility();
        refreshDubUiLayout();
        syncAutoEnterPip();
    }

    private void expandVideoFromMini() {
        if (playerMode == PlayerMode.HIDDEN) return;
        if (activeTab != 0) {
            activeTab = 0;
            settings.setActiveTab(0);
            updateBottomTabStyles();
        }
        mountPlayerExpanded(false);
    }

    private void closeVideoPlayer() {
        if (customFullscreenView != null) {
            exitFullscreenVideo();
        }
        releaseNativePipPlayer();
        playerMode = PlayerMode.HIDDEN;
        currentWatchVideoId = "";
        cachedStreamVideoId = "";
        cachedStreamUrl = "";
        cachedStreamUa = "";
        ytLastPositionMs = 0L;
        ytIsPlaying = false;
        dubbingManager.stopPlaybackOnly();
        dubbingManager.onVideoChanged("", "", "", 0);
        if (ytWebView != null) {
            ytWebView.evaluateJavascript("window.__tbYtPause && window.__tbYtPause();", null);
            ytWebView.evaluateJavascript("window.__tbYtSetMiniMode && window.__tbYtSetMiniMode(false);", null);
            ytWebView.loadUrl("about:blank");
        }
        if (ytPlayerContainer != null) {
            ytPlayerContainer.animate().cancel();
            ytPlayerContainer.setClipToOutline(false);
            ytPlayerContainer.setElevation(0f);
            ytPlayerContainer.setVisibility(View.GONE);
        }
        if (miniControlsOverlay != null) miniControlsOverlay.setVisibility(View.GONE);
        syncTabWebViewVisibility();
        refreshDubUiLayout();
        updateBottomTabStyles();
        syncBackgroundService();
        syncAutoEnterPip();
    }

    private void snapMiniPlayerToEdge() {
        if (ytPlayerContainer == null || miniPlayerHost == null || playerMode != PlayerMode.MINI) return;
        int hostW = miniPlayerHost.getWidth();
        int hostH = miniPlayerHost.getHeight();
        int w = ytPlayerContainer.getWidth();
        int h = ytPlayerContainer.getHeight();
        if (hostW <= 0 || hostH <= 0 || w <= 0 || h <= 0) return;

        float margin = dp(10);
        float topLimit = dp(48);
        float bottomLimit = hostH - h - dp(72);

        float curLeft = ytPlayerContainer.getLeft() + ytPlayerContainer.getTranslationX();
        float curTop = ytPlayerContainer.getTop() + ytPlayerContainer.getTranslationY();

        // Magnetic snap to nearest left or right edge
        float targetLeft = (curLeft + w / 2f < hostW / 2f) ? margin : (hostW - w - margin);
        float targetTop = Math.max(topLimit, Math.min(bottomLimit, curTop));

        ytPlayerContainer.animate()
                .translationX(targetLeft - ytPlayerContainer.getLeft())
                .translationY(targetTop - ytPlayerContainer.getTop())
                .setDuration(220)
                .setInterpolator(new DecelerateInterpolator())
                .start();
    }

    private void updateMiniPlayerProgress(long curMs, long durMs) {
        if (miniProgressFill == null || playerMode != PlayerMode.MINI || durMs <= 0) return;
        int totalW = ytPlayerContainer != null ? ytPlayerContainer.getWidth() : dp(196);
        if (totalW <= 0) totalW = dp(196);
        float frac = Math.max(0f, Math.min(1f, (float) curMs / (float) durMs));
        ViewGroup.LayoutParams lp = miniProgressFill.getLayoutParams();
        int newW = Math.round(totalW * frac);
        if (Math.abs(lp.width - newW) >= 2) {
            lp.width = newW;
            miniProgressFill.setLayoutParams(lp);
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "ClickableViewAccessibility"})
    private void setupWebViews() {
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);

        // --- 1A. YouTube Browse PersistentWebView (Home / Search / Subscriptions / Channels / Library) ---
        ytBrowseWebView = new PersistentWebView(this);
        configureCommonWebSettings(ytBrowseWebView);
        cm.setAcceptThirdPartyCookies(ytBrowseWebView, true);
        ytBrowseWebView.setKeepRunningInBackground(true);
        ytBrowseWebView.addJavascriptInterface(new YouTubeBrowseJsBridge(), "AndroidYTBrowse");
        ytBrowseWebView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (settings.isYtAdBlockEnabled() && !isGoogleAuthUrl(u != null ? u.toString() : "")
                        && adBlockEngine.shouldBlockYouTube(u)) {
                    updateAdBadgesAsync();
                    return adBlockEngine.createEmptyResponse();
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (isYouTubePage(url)) {
                    injectYouTubeBrowseScript();
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (isYouTubePage(url)) {
                    try {
                        CookieManager.getInstance().flush();
                    } catch (Throwable ignored) {
                    }
                    updateYouTubeLoginButtonState();
                    injectYouTubeBrowseScript();
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                if (url == null) return;
                String vid = extractYouTubeVideoId(url);
                if (vid != null && !vid.isEmpty()) {
                    // YouTube SPA navigated ytBrowseWebView to /watch or /shorts! Silence it, restore browse page, and open in ytWebView!
                    view.evaluateJavascript(
                            "(function(){var vs=document.querySelectorAll('video');for(var i=0;i<vs.length;i++){vs[i].muted=true;if(!vs[i].paused)vs[i].pause();}})();",
                            null);
                    if (view.canGoBack()) {
                        view.goBack();
                    }
                    openVideoInPlayer("https://m.youtube.com/watch?v=" + vid, vid);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String urlStr = uri.toString();
                String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
                String lowerUrl = urlStr.toLowerCase(Locale.US);

                if (lowerUrl.contains("/logout") || lowerUrl.contains("accounts.google.com/logout")) {
                    logoutYouTubeOnly();
                    return true;
                }
                if (isGoogleAuthUrl(urlStr)) {
                    launchCleanYouTubeLoginDialog();
                    return true;
                }
                if (host.contains("youtube.com") || host.contains("youtu.be")) {
                    String vid = extractYouTubeVideoId(urlStr);
                    if (vid != null && !vid.isEmpty()) {
                        String watchUrl = (uri.getPath() != null && uri.getPath().startsWith("/shorts/"))
                                ? ("https://m.youtube.com/watch?v=" + vid) : urlStr;
                        openVideoInPlayer(watchUrl, vid);
                        return true;
                    }
                    return false;
                }
                if (host.contains(".google.") || host.endsWith("google.com")
                        || host.contains("gstatic.com") || host.contains("googleapis.com")
                        || host.contains("googleusercontent.com")) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    return true;
                } catch (Throwable ignored) {
                    return false;
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                mainHandler.post(() -> ytBrowseWebView.loadUrl(YOUTUBE_HOME));
                return true;
            }
        });
        ytBrowseWebView.setWebChromeClient(new WebChromeClient());

        // --- 1B. YouTube Player PersistentWebView (1080p HD Watch / Floating 16:9 Mini-Player / System PiP) ---
        ytWebView = new PersistentWebView(this);
        configureCommonWebSettings(ytWebView);
        cm.setAcceptThirdPartyCookies(ytWebView, true);
        ytWebView.setKeepRunningInBackground(settings.isYtBackgroundPlayEnabled());
        ytWebView.addJavascriptInterface(new YouTubeJsBridge(), "AndroidYT");
        ytWebView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (settings.isYtAdBlockEnabled() && !isGoogleAuthUrl(u != null ? u.toString() : "")
                        && adBlockEngine.shouldBlockYouTube(u)) {
                    updateAdBadgesAsync();
                    return adBlockEngine.createEmptyResponse();
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                if (isYouTubePage(url)) {
                    injectYouTubeScript();
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (isYouTubePage(url)) {
                    try {
                        CookieManager.getInstance().flush();
                    } catch (Throwable ignored) {
                    }
                    updateYouTubeLoginButtonState();
                    injectYouTubeScript();
                    if (playerMode == PlayerMode.MINI || isInSystemPip) {
                        ytWebView.evaluateJavascript("window.__tbYtSetMiniMode && window.__tbYtSetMiniMode(true);", null);
                    }
                }
            }

            @Override
            public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
                super.doUpdateVisitedHistory(view, url, isReload);
                if (url == null || !isYouTubePage(url)) return;
                String vid = extractYouTubeVideoId(url);
                if (vid != null && !vid.isEmpty()) {
                    if (!vid.equals(currentWatchVideoId)) {
                        currentWatchVideoId = vid;
                        ytLastPositionMs = 0L;
                        ytLastPositionWallMs = System.currentTimeMillis();
                        if (!vid.equals(cachedStreamVideoId)) {
                            cachedStreamVideoId = "";
                            cachedStreamUrl = "";
                            cachedStreamUa = "";
                        }
                        dubbingManager.onVideoChanged(vid, "", "", 0);
                        refreshDubUiLayout();
                    }
                    injectYouTubeScript();
                } else {
                    try {
                        Uri u = Uri.parse(url);
                        String path = u.getPath() == null ? "" : u.getPath();
                        if (path.equals("/") || path.startsWith("/@") || path.startsWith("/channel/")
                                || path.startsWith("/feed/") || path.startsWith("/results")) {
                            if (view.canGoBack()) view.goBack();
                            minimizeVideoToMini();
                            if (ytBrowseWebView != null) ytBrowseWebView.loadUrl(url);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String urlStr = uri.toString();
                String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
                String lowerUrl = urlStr.toLowerCase(Locale.US);

                if (lowerUrl.contains("/logout") || lowerUrl.contains("accounts.google.com/logout")) {
                    logoutYouTubeOnly();
                    return true;
                }
                if (isGoogleAuthUrl(urlStr)) {
                    launchCleanYouTubeLoginDialog();
                    return true;
                }
                if (host.contains("youtube.com") || host.contains("youtu.be")
                        || host.contains(".google.") || host.endsWith("google.com")
                        || host.contains("gstatic.com") || host.contains("googleapis.com")
                        || host.contains("googleusercontent.com")) {
                    String path = uri.getPath() == null ? "" : uri.getPath();
                    if (settings.isYtHideShortsEnabled() && path.startsWith("/shorts/")) {
                        String vid = extractYouTubeVideoId(urlStr);
                        if (vid != null && !vid.isEmpty()) {
                            view.loadUrl("https://m.youtube.com/watch?v=" + vid);
                            return true;
                        }
                    }
                    // Navigating to Home, Channel, Feed or Search from Watch page minimizes player & opens in Browse!
                    if (host.contains("youtube.com") && (path.equals("/") || path.startsWith("/@")
                            || path.startsWith("/channel/") || path.startsWith("/feed/") || path.startsWith("/results"))) {
                        minimizeVideoToMini();
                        if (ytBrowseWebView != null) ytBrowseWebView.loadUrl(urlStr);
                        return true;
                    }
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    return true;
                } catch (Throwable ignored) {
                    return false;
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                return true;
            }
        });

        ytWebView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customFullscreenView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customFullscreenView = view;
                customViewCallback = callback;
                fullscreenContainer.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                fullscreenContainer.setVisibility(View.VISIBLE);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
                refreshDubUiLayout();
            }

            @Override
            public void onHideCustomView() {
                exitFullscreenVideo();
            }
        });

        // Build ytPlayerContainer with native YouTube-Premium-style Floating Mini-Player controls overlay
        ytPlayerContainer = new FrameLayout(this);
        ytPlayerContainer.setBackgroundColor(Color.BLACK);
        ytPlayerContainer.addView(ytWebView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        miniControlsOverlay = new FrameLayout(this);
        miniControlsOverlay.setVisibility(View.GONE);

        // Full-card drag & tap-to-expand hit area
        View miniDragLayer = new View(this);
        final float[] dragDown = new float[2];
        final float[] dragStart = new float[2];
        final boolean[] dragMoved = new boolean[1];
        miniDragLayer.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dragDown[0] = event.getRawX();
                    dragDown[1] = event.getRawY();
                    dragStart[0] = ytPlayerContainer.getTranslationX();
                    dragStart[1] = ytPlayerContainer.getTranslationY();
                    dragMoved[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = event.getRawX() - dragDown[0];
                    float dy = event.getRawY() - dragDown[1];
                    if (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6)) {
                        dragMoved[0] = true;
                        ytPlayerContainer.setTranslationX(dragStart[0] + dx);
                        ytPlayerContainer.setTranslationY(dragStart[1] + dy);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!dragMoved[0]) {
                        expandVideoFromMini();
                    } else {
                        snapMiniPlayerToEdge();
                    }
                    return true;
            }
            return false;
        });
        miniControlsOverlay.addView(miniDragLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top-left circular Play/Pause button (matching YouTube Premium floating mini-player!)
        miniPlayBtn = new TextView(this);
        miniPlayBtn.setText("❚❚");
        miniPlayBtn.setTextColor(0xFFFFFFFF);
        miniPlayBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        miniPlayBtn.setTypeface(Typeface.DEFAULT_BOLD);
        miniPlayBtn.setGravity(Gravity.CENTER);
        miniPlayBtn.setBackground(circleBg(0x88000000));
        miniPlayBtn.setOnClickListener(v -> {
            if (ytWebView != null) {
                ytWebView.evaluateJavascript("window.__tbYtTogglePlay && window.__tbYtTogglePlay();", null);
            }
        });
        FrameLayout.LayoutParams playLp = new FrameLayout.LayoutParams(dp(32), dp(32));
        playLp.gravity = Gravity.TOP | Gravity.START;
        playLp.topMargin = dp(6);
        playLp.leftMargin = dp(6);
        miniControlsOverlay.addView(miniPlayBtn, playLp);

        // Top-right circular Close button
        miniCloseBtn = new TextView(this);
        miniCloseBtn.setText("✕");
        miniCloseBtn.setTextColor(0xFFFFFFFF);
        miniCloseBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        miniCloseBtn.setTypeface(Typeface.DEFAULT_BOLD);
        miniCloseBtn.setGravity(Gravity.CENTER);
        miniCloseBtn.setBackground(circleBg(0x88000000));
        miniCloseBtn.setOnClickListener(v -> closeVideoPlayer());
        FrameLayout.LayoutParams closeLp = new FrameLayout.LayoutParams(dp(32), dp(32));
        closeLp.gravity = Gravity.TOP | Gravity.END;
        closeLp.topMargin = dp(6);
        closeLp.rightMargin = dp(6);
        miniControlsOverlay.addView(miniCloseBtn, closeLp);

        // Sleek bottom hairline progress bar
        FrameLayout progBg = new FrameLayout(this);
        progBg.setBackgroundColor(0x44FFFFFF);
        miniProgressFill = new View(this);
        miniProgressFill.setBackgroundColor(0xFFEF4444);
        progBg.addView(miniProgressFill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        FrameLayout.LayoutParams progLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2));
        progLp.gravity = Gravity.BOTTOM;
        miniControlsOverlay.addView(progBg, progLp);

        ytPlayerContainer.addView(miniControlsOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ytPlayerContainer.setVisibility(View.GONE);

        // --- 2. Facebook PersistentWebView ---
        fbWebView = new PersistentWebView(this);
        configureCommonWebSettings(fbWebView);
        cm.setAcceptThirdPartyCookies(fbWebView, true);
        fbWebView.setKeepRunningInBackground(settings.isFbKeepAliveOvernightEnabled());
        fbWebView.addJavascriptInterface(new FacebookJsBridge(), "AndroidFB");
        fbWebView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (settings.isFbAdBlockEnabled() && adBlockEngine.shouldBlockFacebook(request.getUrl())) {
                    updateAdBadgesAsync();
                    return adBlockEngine.createEmptyResponse();
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                injectFacebookScript();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                injectFacebookScript();
                if (url != null && url.contains("facebook.com")) {
                    settings.setFbLastUrl(url);
                }
                // Restore last scroll position once after cold launch
                if (!fbRestoredScrollOnce) {
                    fbRestoredScrollOnce = true;
                    int savedY = settings.getFbLastScrollY();
                    if (savedY > 100) {
                        mainHandler.postDelayed(() -> fbWebView.evaluateJavascript(
                                "window.scrollTo(0, " + savedY + ");", null), 1200);
                    }
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.US);
                // Block fb:// or intent:// deep links trying to hijack user into native Facebook app!
                if ("fb".equals(scheme) || "intent".equals(scheme) || "market".equals(scheme)) {
                    return true;
                }
                return false;
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                mainHandler.post(() -> {
                    fbRestoredScrollOnce = false;
                    fbWebView.loadUrl(settings.getFbLastUrl());
                });
                return true;
            }
        });
        fbWebView.setWebChromeClient(new WebChromeClient());

        // Mount ALL WebViews permanently: ytPlayerContainer lives in miniPlayerHost forever (ZERO detach/pause on resize or PiP!)
        webContainer.addView(fbWebView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webContainer.addView(ytBrowseWebView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        miniPlayerHost.addView(ytPlayerContainer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ytBrowseWebView.loadUrl(YOUTUBE_HOME);
        fbWebView.loadUrl(settings.getFbLastUrl());
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureCommonWebSettings(WebView wv) {
        if (cleanMobileUa == null) {
            String def = WebSettings.getDefaultUserAgent(this);
            cleanMobileUa = def.replace("; wv)", ")").replace("; wv;", ";");
        }
        WebSettings ws = wv.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setDatabaseEnabled(true);
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setUserAgentString(cleanMobileUa);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(false);
        ws.setSupportZoom(false);
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        ws.setCacheMode(WebSettings.LOAD_DEFAULT);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        wv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        wv.setVerticalScrollBarEnabled(false);
        wv.setHorizontalScrollBarEnabled(false);
        wv.setBackgroundColor(0xFF0B0D11);
    }

    private void injectYouTubeBrowseScript() {
        if (ytBrowseWebView != null) {
            ytBrowseWebView.evaluateJavascript(YouTubeJsInjector.buildBrowseInjectionScript(settings), null);
        }
    }

    private void injectYouTubeScript() {
        if (ytWebView != null) {
            ytWebView.evaluateJavascript(YouTubeJsInjector.buildInjectionScript(settings), null);
        }
    }

    private void injectFacebookScript() {
        if (fbWebView != null) {
            fbWebView.evaluateJavascript(FacebookJsInjector.buildInjectionScript(settings), null);
        }
    }

    private void openYouTubeSignIn() {
        if (ytBrowseWebView == null) return;
        switchTab(0);
        if (YouTubeLoginDialog.isYouTubeLoggedIn()) {
            String[] items = {
                    "Mở Thư viện / Kênh của bạn",
                    "Đổi tài khoản Google",
                    "Đăng xuất YouTube"
            };
            new AlertDialog.Builder(this, R.style.DarkDialogTheme)
                    .setTitle("Tài khoản YouTube")
                    .setItems(items, (d, which) -> {
                        if (which == 0) {
                            if (playerMode == PlayerMode.EXPANDED) minimizeVideoToMini();
                            ytBrowseWebView.loadUrl("https://m.youtube.com/feed/library");
                        } else if (which == 1) {
                            logoutYouTubeOnly(false);
                            launchCleanYouTubeLoginDialog();
                        } else if (which == 2) {
                            logoutYouTubeOnly(true);
                        }
                    })
                    .show();
        } else {
            launchCleanYouTubeLoginDialog();
        }
    }

    private void logoutYouTubeOnly() {
        logoutYouTubeOnly(true);
    }

    /**
     * Reliably logs out ONLY YouTube & Google cookies/storage while keeping Facebook 100% logged in!
     */
    private void logoutYouTubeOnly(boolean reloadHome) {
        closeVideoPlayer();
        CookieManager cm = CookieManager.getInstance();
        String[] ytGoogleUrls = {
                "https://m.youtube.com",
                "https://www.youtube.com",
                "https://music.youtube.com",
                "https://youtube.com",
                "https://accounts.youtube.com",
                "https://accounts.google.com",
                "https://myaccount.google.com",
                "https://google.com",
                "https://www.google.com"
        };
        String[] rootDomains = {".youtube.com", ".google.com"};

        for (String url : ytGoogleUrls) {
            String cookieHeader = cm.getCookie(url);
            if (cookieHeader == null || cookieHeader.trim().isEmpty()) continue;
            String[] parts = cookieHeader.split(";");
            for (String part : parts) {
                int eq = part.indexOf('=');
                if (eq <= 0) continue;
                String name = part.substring(0, eq).trim();
                if (name.isEmpty()) continue;
                String expireBase = name + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/";
                cm.setCookie(url, expireBase);
                cm.setCookie(url, expireBase + "; Secure");
                for (String dom : rootDomains) {
                    if (url.contains(dom.substring(1))) {
                        cm.setCookie(url, expireBase + "; Domain=" + dom);
                        cm.setCookie(url, expireBase + "; Domain=" + dom + "; Secure");
                    }
                }
            }
        }
        String[] authKeys = {
                "SAPISID", "APISID", "SSID", "HSID", "SID", "SIDCC", "LOGIN_INFO",
                "__Secure-1PSID", "__Secure-3PSID", "__Secure-1PAPISID", "__Secure-3PAPISID",
                "__Secure-1PSIDTS", "__Secure-3PSIDTS", "__Secure-1PSIDCC", "__Secure-3PSIDCC",
                "LSID", "ACCOUNT_CHOOSER", "GAPS", "__Host-GAPS", "OSID", "__Secure-OSID"
        };
        for (String key : authKeys) {
            String exp = key + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/";
            cm.setCookie("https://m.youtube.com", exp + "; Domain=.youtube.com; Secure");
            cm.setCookie("https://www.youtube.com", exp + "; Domain=.youtube.com; Secure");
            cm.setCookie("https://music.youtube.com", exp + "; Domain=.youtube.com; Secure");
            cm.setCookie("https://accounts.google.com", exp + "; Secure");
            cm.setCookie("https://accounts.google.com", exp + "; Domain=.google.com; Secure");
            cm.setCookie("https://www.google.com", exp + "; Domain=.google.com; Secure");
        }
        try {
            cm.flush();
        } catch (Throwable ignored) {
        }
        try {
            WebStorage ws = WebStorage.getInstance();
            ws.deleteOrigin("https://m.youtube.com");
            ws.deleteOrigin("https://www.youtube.com");
            ws.deleteOrigin("https://music.youtube.com");
            ws.deleteOrigin("https://accounts.google.com");
        } catch (Throwable ignored) {
        }
        if (ytWebView != null) ytWebView.clearCache(false);
        if (ytBrowseWebView != null) {
            ytBrowseWebView.clearCache(false);
            if (reloadHome) {
                ytBrowseWebView.loadUrl(YOUTUBE_HOME);
            }
        }
        updateYouTubeLoginButtonState();
        if (reloadHome) {
            Toast.makeText(this, "Đã đăng xuất YouTube (Facebook vẫn giữ nguyên)", Toast.LENGTH_SHORT).show();
        }
    }

    private void launchCleanYouTubeLoginDialog() {
        new YouTubeLoginDialog(this, () -> {
            updateYouTubeLoginButtonState();
            if (ytBrowseWebView != null) {
                ytBrowseWebView.loadUrl(YOUTUBE_HOME);
            }
        }).show();
    }

    private void updateYouTubeLoginButtonState() {
        if (ytLoginBtn == null) return;
        if (YouTubeLoginDialog.isYouTubeLoggedIn()) {
            ytLoginBtn.setText("Tài khoản");
            ytLoginBtn.setBackground(roundBg(0xFF232936, 0xFF3E4759, dp(10)));
            ytLoginBtn.setTextColor(0xFFFFFFFF);
        } else {
            ytLoginBtn.setText("Đăng nhập");
            ytLoginBtn.setBackground(roundBg(0xFF1A1E26, 0xFF282E3A, dp(10)));
            ytLoginBtn.setTextColor(0xFFE5E7EB);
        }
    }

    private static boolean isGoogleAuthUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.US);
        return lower.contains("accounts.google.")
                || lower.contains("accounts.youtube.com")
                || lower.contains("/servicelogin")
                || lower.contains("/signin");
    }

    private static boolean isYouTubePage(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.US);
        return (lower.contains("m.youtube.com") || lower.contains("www.youtube.com"))
                && !lower.contains("/signin");
    }

    private void syncTabWebViewVisibility() {
        if (ytBrowseWebView == null || fbWebView == null || ytPlayerContainer == null) return;
        if (activeTab == 0) {
            fbWebView.setVisibility(View.INVISIBLE);
            if (playerMode == PlayerMode.EXPANDED) {
                ytBrowseWebView.setVisibility(View.INVISIBLE);
                ytPlayerContainer.setVisibility(View.VISIBLE);
                ytPlayerContainer.bringToFront();
            } else {
                ytBrowseWebView.setVisibility(View.VISIBLE);
                ytBrowseWebView.bringToFront();
                // In MINI mode, ytPlayerContainer floats cleanly inside miniPlayerHost above rootLayout!
                if (playerMode == PlayerMode.HIDDEN) {
                    ytPlayerContainer.setVisibility(View.GONE);
                } else {
                    ytPlayerContainer.setVisibility(View.VISIBLE);
                }
            }
        } else {
            ytBrowseWebView.setVisibility(View.INVISIBLE);
            fbWebView.setVisibility(View.VISIBLE);
            fbWebView.bringToFront();
            if (playerMode == PlayerMode.EXPANDED) {
                // Keep EXPANDED ytPlayerContainer INVISIBLE (not GONE) so background YouTube keeps playing!
                ytPlayerContainer.setVisibility(View.INVISIBLE);
            } else if (playerMode == PlayerMode.MINI) {
                // In MINI mode, keep the floating 16:9 mini-player visible even while browsing Facebook!
                ytPlayerContainer.setVisibility(View.VISIBLE);
            } else {
                ytPlayerContainer.setVisibility(View.GONE);
            }
        }
    }

    private void switchTab(int tab) {
        activeTab = (tab == 1) ? 1 : 0;
        settings.setActiveTab(activeTab);

        View ytToolbarScroll = (View) ytToolbar.getTag();
        View fbToolbarScroll = (View) fbToolbar.getTag();

        if (activeTab == 0) {
            ytToolbarScroll.setVisibility(View.VISIBLE);
            fbToolbarScroll.setVisibility(View.GONE);
        } else {
            ytToolbarScroll.setVisibility(View.GONE);
            fbToolbarScroll.setVisibility(View.VISIBLE);
        }
        syncTabWebViewVisibility();
        refreshDubUiLayout();
        updateBottomTabStyles();
    }

    private void updateBottomTabStyles() {
        boolean isYt = activeTab == 0;
        String ytLabel = (ytIsPlaying && !isYt) ? "YouTube  •" : "YouTube";
        tabYtBtn.setText(ytLabel);
        tabYtBtn.setBackground(roundBg(isYt ? 0xFF1F242F : 0xFF11141A, isYt ? 0xFF3A4254 : 0xFF1C2029, dp(10)));
        tabYtBtn.setTextColor(isYt ? 0xFFFFFFFF : 0xFF71717A);

        tabFbBtn.setBackground(roundBg(!isYt ? 0xFF1F242F : 0xFF11141A, !isYt ? 0xFF3A4254 : 0xFF1C2029, dp(10)));
        tabFbBtn.setTextColor(!isYt ? 0xFFFFFFFF : 0xFF71717A);
    }

    private void openAiDialog(int tab) {
        aiDialog.show(
                tab,
                dubbingManager.getCurrentVideoId(),
                dubbingManager.getCurrentVideoTitle(),
                dubbingManager.getCurrentVideoAuthor(),
                dubbingManager.getCurrentVideoDurationSec(),
                dubbingManager.getCachedFormattedTranscript()
        );
    }

    private void openSettingsModal() {
        SettingsDialog.show(this, settings, deepSeekClient, new SettingsDialog.OnSettingsSavedListener() {
            @Override
            public void onSettingsSaved() {
                ytWebView.setKeepRunningInBackground(settings.isYtBackgroundPlayEnabled());
                fbWebView.setKeepRunningInBackground(settings.isFbKeepAliveOvernightEnabled());
                applyDubSubtitleSizes();
                injectYouTubeBrowseScript();
                injectYouTubeScript();
                injectFacebookScript();
                fbLockBadge.setText(settings.isFbKeepAliveOvernightEnabled() ? "Giữ nền" : "Reload thường");
                syncBackgroundService();
            }

            @Override
            public void onTestVoiceRequested() {
                String voiceName = SettingsManager.ENGINE_ANDROID.equals(settings.getTtsEngine())
                        ? "Android Offline"
                        : (settings.getEdgeVoice().contains("NamMinh") ? "Nam Minh" : "Hoài My");
                ttsPlayer.speakShortSample("Xin chào, đây là giọng đọc " + voiceName
                        + " của ứng dụng TubeBook AI. Chúc bạn xem YouTube và lướt Facebook vui vẻ.");
            }
        });
    }

    private void cycleTtsSpeed() {
        float cur = settings.getTtsSpeed();
        float next;
        if (cur < 1.05f) next = 1.15f;
        else if (cur < 1.25f) next = 1.35f;
        else if (cur < 1.50f) next = 1.60f;
        else next = 1.00f;
        ttsPlayer.applySpeedChange(next);
        ttsMiniSpeedBtn.setText(String.format(Locale.US, "%.2fx", next));
    }

    private void updateAdBadgesAsync() {
        mainHandler.post(() -> {
            if (ytShieldBadge != null) ytShieldBadge.setText(adBlockEngine.getYtBlockedCount() + " QC");
            if (fbShieldBadge != null) fbShieldBadge.setText(adBlockEngine.getFbBlockedCount() + " QC");
        });
    }

    private void syncBackgroundService() {
        if (ttsPlayer.isActive()) return;
        if (ytIsPlaying && settings.isYtBackgroundPlayEnabled()) {
            String title = ytLastTitle.isEmpty() ? "Đang phát YouTube nền" : ytLastTitle;
            String sub = ytLastAuthor.isEmpty() ? "TubeBook AI • Không quảng cáo" : ytLastAuthor;
            if (dubbingManager.isDubbingActive()) sub = "🎙️ Thuyết minh VN • " + sub;
            KeepAliveMediaService.startOrUpdate(this, "youtube", title, sub, true);
        } else if (settings.isFbKeepAliveOvernightEnabled()) {
            KeepAliveMediaService.startOrUpdate(this, "keepalive",
                    "TubeBook AI • Giữ Facebook không reload",
                    "Đang bảo vệ phiên chạy nền qua đêm (tiết kiệm pin)",
                    false);
        } else {
            KeepAliveMediaService.stopService(this);
        }
    }

    // --- Media Control Callbacks (from PiP RemoteActions / Lock Screen / Notification / Bluetooth) ---

    @Override
    public void onMediaPlay() {
        mainHandler.post(() -> {
            if (ttsPlayer.isActive()) {
                if (!ttsPlayer.isPlaying()) ttsPlayer.togglePlayPause();
                return;
            }
            if (nativePipActive && nativePipPlayer != null && nativePipPrepared) {
                try {
                    nativePipUserPaused = false;
                    if (!nativePipPlayer.isPlaying()) nativePipPlayer.start();
                    ytIsPlaying = true;
                    updateSystemPipActions();
                    syncBackgroundService();
                } catch (Throwable ignored) {
                }
            } else if (ytWebView != null) {
                ytWebView.evaluateJavascript("window.__tbYtPlay && window.__tbYtPlay();", null);
            }
        });
    }

    @Override
    public void onMediaPause() {
        mainHandler.post(() -> {
            if (ttsPlayer.isActive()) {
                if (ttsPlayer.isPlaying()) ttsPlayer.togglePlayPause();
                return;
            }
            if (nativePipActive && nativePipPlayer != null && nativePipPrepared) {
                try {
                    nativePipUserPaused = true;
                    if (nativePipPlayer.isPlaying()) nativePipPlayer.pause();
                    ytIsPlaying = false;
                    dubbingManager.stopPlaybackOnly();
                    updateSystemPipActions();
                    syncBackgroundService();
                } catch (Throwable ignored) {
                }
            } else if (ytWebView != null) {
                ytWebView.evaluateJavascript("window.__tbYtPause && window.__tbYtPause();", null);
            }
        });
    }

    @Override
    public void onMediaPlayPause() {
        mainHandler.post(() -> {
            if (ttsPlayer.isActive()) {
                ttsPlayer.togglePlayPause();
                return;
            }
            if (nativePipActive && nativePipPlayer != null && nativePipPrepared) {
                try {
                    if (nativePipPlayer.isPlaying()) {
                        nativePipUserPaused = true;
                        nativePipPlayer.pause();
                        ytIsPlaying = false;
                        dubbingManager.stopPlaybackOnly();
                    } else {
                        nativePipUserPaused = false;
                        nativePipPlayer.start();
                        ytIsPlaying = true;
                    }
                    updateSystemPipActions();
                    syncBackgroundService();
                } catch (Throwable ignored) {
                }
            } else if (ytWebView != null) {
                ytWebView.evaluateJavascript("window.__tbYtTogglePlay && window.__tbYtTogglePlay();", null);
            }
        });
    }

    @Override
    public void onMediaRewind() {
        mainHandler.post(() -> {
            if (ttsPlayer.isActive()) {
                ttsPlayer.prevChunk();
                return;
            }
            if (nativePipActive && nativePipPlayer != null && nativePipPrepared) {
                try {
                    int target = Math.max(0, nativePipPlayer.getCurrentPosition() - 10_000);
                    seekNativePip(target);
                    nativePipLastPosMs = target;
                    ytLastPositionMs = target;
                } catch (Throwable ignored) {
                }
            } else if (ytWebView != null) {
                ytWebView.evaluateJavascript("window.__tbYtSeekRelative && window.__tbYtSeekRelative(-10);", null);
            }
        });
    }

    @Override
    public void onMediaForward() {
        mainHandler.post(() -> {
            if (ttsPlayer.isActive()) {
                ttsPlayer.nextChunk();
                return;
            }
            if (nativePipActive && nativePipPlayer != null && nativePipPrepared) {
                try {
                    int dur = nativePipPlayer.getDuration();
                    int target = nativePipPlayer.getCurrentPosition() + 10_000;
                    if (dur > 0) target = Math.min(dur - 500, target);
                    seekNativePip(Math.max(0, target));
                    nativePipLastPosMs = target;
                    ytLastPositionMs = target;
                } catch (Throwable ignored) {
                }
            } else if (ytWebView != null) {
                ytWebView.evaluateJavascript("window.__tbYtSeekRelative && window.__tbYtSeekRelative(10);", null);
            }
        });
    }

    @Override
    public void onMediaStop() {
        mainHandler.post(() -> {
            ttsPlayer.stop();
            dubbingManager.stopPlaybackOnly();
            releaseNativePipPlayer();
            if (ytWebView != null) {
                ytWebView.evaluateJavascript("window.__tbYtPause && window.__tbYtPause();", null);
            }
            ytIsPlaying = false;
            if (miniPlayBtn != null) miniPlayBtn.setText("▶");
            updateBottomTabStyles();
            syncAutoEnterPip();
        });
    }

    // --- Hybrid Native Hardware System PiP (Layer 1: SurfaceView+MediaPlayer HLS/MP4 | Layer 2: Hardened WebView) ---

    private void cacheDirectStreamUrl(String videoId, String streamUrl, String userAgent) {
        if (videoId == null || videoId.isEmpty() || streamUrl == null || !streamUrl.startsWith("http")) return;
        if (!currentWatchVideoId.isEmpty() && !videoId.equals(currentWatchVideoId)) return;
        // Prefer adaptive HLS (.m3u8) over progressive 360p MP4 if already cached for this video
        if (videoId.equals(cachedStreamVideoId)
                && cachedStreamUrl.contains("hls_playlist")
                && !streamUrl.contains("hls_playlist")) {
            return;
        }
        cachedStreamVideoId = videoId;
        cachedStreamUrl = streamUrl;
        cachedStreamUa = (userAgent != null && !userAgent.isEmpty())
                ? userAgent
                : "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";
    }

    private void seekNativePip(int targetMs) {
        if (nativePipPlayer == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nativePipPlayer.seekTo(targetMs, MediaPlayer.SEEK_CLOSEST);
            } else {
                nativePipPlayer.seekTo(targetMs);
            }
        } catch (Throwable ignored) {
        }
    }

    private void attachNativePipDisplayIfReady() {
        if (nativePipActive && nativePipPlayer != null && nativePipSurfaceReady && nativePipSurface != null) {
            try {
                nativePipPlayer.setDisplay(nativePipSurface.getHolder());
            } catch (Throwable ignored) {
            }
        }
    }

    private void startNativePipPlayback(long startPosMs) {
        releaseNativePipPlayer();
        if (cachedStreamUrl == null || cachedStreamUrl.isEmpty() || nativePipContainer == null || nativePipSurface == null) {
            enterHardenedWebViewPip(true);
            return;
        }
        nativePipActive = true;
        nativePipPrepared = false;
        nativePipUserPaused = false;
        nativePipTargetStartMs = Math.max(0L, startPosMs);
        nativePipLastPosMs = nativePipTargetStartMs;

        // Pause WebView cleanly (never detach!) so there is zero double audio
        if (ytWebView != null) {
            ytWebView.evaluateJavascript("window.__tbYtPause && window.__tbYtPause();", null);
        }
        if (ytPlayerContainer != null) {
            ytPlayerContainer.setVisibility(View.INVISIBLE);
        }
        nativePipContainer.setVisibility(View.VISIBLE);
        nativePipContainer.bringToFront();
        if (nativePipSpinner != null) nativePipSpinner.setVisibility(View.VISIBLE);

        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build());
            mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);

            Map<String, String> headers = new HashMap<>();
            if (cachedStreamUa != null && !cachedStreamUa.isEmpty()) {
                headers.put("User-Agent", cachedStreamUa);
            }
            mp.setDataSource(this, Uri.parse(cachedStreamUrl), headers);
            nativePipPlayer = mp;
            attachNativePipDisplayIfReady();

            mp.setOnPreparedListener(player -> {
                if (!nativePipActive || player != nativePipPlayer) {
                    try { player.release(); } catch (Throwable ignored) {}
                    return;
                }
                nativePipPrepared = true;
                if (nativePipSpinner != null) nativePipSpinner.setVisibility(View.GONE);
                attachNativePipDisplayIfReady();
                float vol = dubbingManager.isDubbingActive() ? settings.getYtDuckVolume() : 1.0f;
                try { player.setVolume(vol, vol); } catch (Throwable ignored) {}
                if (nativePipTargetStartMs > 1500) {
                    seekNativePip((int) nativePipTargetStartMs);
                }
                if (!nativePipUserPaused) {
                    player.start();
                    ytIsPlaying = true;
                }
                updateSystemPipActions();
                syncBackgroundService();
                mainHandler.removeCallbacks(nativePipTickRunnable);
                mainHandler.postDelayed(nativePipTickRunnable, 300);
            });

            mp.setOnCompletionListener(player -> {
                if (!nativePipActive) return;
                ytIsPlaying = false;
                nativePipUserPaused = true;
                updateSystemPipActions();
                syncBackgroundService();
            });

            mp.setOnErrorListener((player, what, extra) -> {
                if (nativePipActive && isInSystemPip) {
                    // Seamless automatic fallback to Layer 2 (Hardened WebView PiP) if stream fails!
                    releaseNativePipPlayer();
                    enterHardenedWebViewPip(true);
                }
                return true;
            });

            mp.prepareAsync();
        } catch (Throwable t) {
            releaseNativePipPlayer();
            enterHardenedWebViewPip(true);
        }
    }

    private void releaseNativePipPlayer() {
        mainHandler.removeCallbacks(nativePipTickRunnable);
        nativePipActive = false;
        nativePipPrepared = false;
        MediaPlayer mp = nativePipPlayer;
        nativePipPlayer = null;
        if (mp != null) {
            try { mp.setDisplay(null); } catch (Throwable ignored) {}
            try { mp.stop(); } catch (Throwable ignored) {}
            try { mp.release(); } catch (Throwable ignored) {}
        }
        if (nativePipContainer != null) {
            nativePipContainer.setVisibility(View.GONE);
        }
        if (nativePipSpinner != null) {
            nativePipSpinner.setVisibility(View.GONE);
        }
    }

    private void enterHardenedWebViewPip(boolean shouldPlay) {
        if (rootLayout != null) rootLayout.setVisibility(View.GONE);
        if (miniControlsOverlay != null) miniControlsOverlay.setVisibility(View.GONE);
        if (ytPlayerContainer != null) {
            ytPlayerContainer.animate().cancel();
            FrameLayout.LayoutParams pipLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            pipLp.gravity = Gravity.TOP | Gravity.START;
            pipLp.topMargin = 0;
            pipLp.leftMargin = 0;
            pipLp.rightMargin = 0;
            pipLp.bottomMargin = 0;
            ytPlayerContainer.setLayoutParams(pipLp);
            ytPlayerContainer.setClipToOutline(false);
            ytPlayerContainer.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            ytPlayerContainer.setElevation(0f);
            ytPlayerContainer.setTranslationX(0f);
            ytPlayerContainer.setTranslationY(0f);
            ytPlayerContainer.setScaleX(1f);
            ytPlayerContainer.setScaleY(1f);
            ytPlayerContainer.setAlpha(1f);
            ytPlayerContainer.setVisibility(View.VISIBLE);
            ytPlayerContainer.bringToFront();
        }
        if (ytWebView != null) {
            // Wake Chromium compositor explicitly on Android 14 / ColorOS so frames keep committing in PiP!
            ytWebView.onResume();
            ytWebView.resumeTimers();
            ytWebView.evaluateJavascript("window.__tbYtEnterPip && window.__tbYtEnterPip(true);", null);
            if (shouldPlay) {
                ytWebView.evaluateJavascript("window.__tbYtEnsurePlaying && window.__tbYtEnsurePlaying();", null);
            }
            mainHandler.postDelayed(() -> {
                if (isInSystemPip && ytWebView != null) {
                    ytWebView.onResume();
                    ytWebView.resumeTimers();
                    ytWebView.evaluateJavascript("window.__tbYtEnterPip && window.__tbYtEnterPip(true);", null);
                    if (shouldPlay) {
                        ytWebView.evaluateJavascript("window.__tbYtEnsurePlaying && window.__tbYtEnsurePlaying();", null);
                    }
                }
            }, 260);
            mainHandler.postDelayed(() -> {
                if (isInSystemPip && ytWebView != null) {
                    ytWebView.onResume();
                    ytWebView.resumeTimers();
                    if (shouldPlay) {
                        ytWebView.evaluateJavascript("window.__tbYtEnsurePlaying && window.__tbYtEnsurePlaying();", null);
                    }
                }
            }, 720);
        }
    }

    private PictureInPictureParams buildPipParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null;
        PictureInPictureParams.Builder builder = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(16, 9));
        try {
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | 0x04000000; // FLAG_IMMUTABLE
            List<RemoteAction> actions = new ArrayList<>();

            Intent rewIntent = new Intent(ACTION_PIP_REWIND).setPackage(getPackageName());
            PendingIntent rewPi = PendingIntent.getBroadcast(this, 101, rewIntent, piFlags);
            actions.add(new RemoteAction(
                    Icon.createWithResource(this, android.R.drawable.ic_media_rew),
                    "Tua lùi", "Tua lùi 10 giây", rewPi));

            Intent ppIntent = new Intent(ACTION_PIP_PLAY_PAUSE).setPackage(getPackageName());
            PendingIntent ppPi = PendingIntent.getBroadcast(this, 102, ppIntent, piFlags);
            int ppIcon = ytIsPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play;
            String ppLabel = ytIsPlaying ? "Tạm dừng" : "Phát";
            actions.add(new RemoteAction(
                    Icon.createWithResource(this, ppIcon),
                    ppLabel, ppLabel, ppPi));

            Intent ffIntent = new Intent(ACTION_PIP_FORWARD).setPackage(getPackageName());
            PendingIntent ffPi = PendingIntent.getBroadcast(this, 103, ffIntent, piFlags);
            actions.add(new RemoteAction(
                    Icon.createWithResource(this, android.R.drawable.ic_media_ff),
                    "Tua tới", "Tua tới 10 giây", ffPi));

            builder.setActions(actions);
        } catch (Throwable ignored) {
        }
        // Android 12+ (API 31+): enable smooth auto-enter AND seamless resize (no grey cross-fade overlay!)
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                boolean canAuto = ytIsPlaying && playerMode != PlayerMode.HIDDEN && !currentWatchVideoId.isEmpty();
                builder.getClass().getMethod("setAutoEnterEnabled", boolean.class).invoke(builder, canAuto);
                builder.getClass().getMethod("setSeamlessResizeEnabled", boolean.class).invoke(builder, true);
            } catch (Throwable ignored) {
            }
        }
        return builder.build();
    }

    private void syncAutoEnterPip() {
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                PictureInPictureParams params = buildPipParams();
                if (params != null) setPictureInPictureParams(params);
            } catch (Throwable ignored) {
            }
        }
    }

    private void updateSystemPipActions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInSystemPip) {
            try {
                PictureInPictureParams params = buildPipParams();
                if (params != null) setPictureInPictureParams(params);
            } catch (Throwable ignored) {
            }
        }
    }

    private void enterSystemPipNow() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, "Thiết bị cần Android 8.0+ để dùng PiP ngoài màn hình", Toast.LENGTH_SHORT).show();
            return;
        }
        if (playerMode == PlayerMode.HIDDEN || currentWatchVideoId.isEmpty()) {
            Toast.makeText(this, "Hãy mở một video YouTube trước khi bật PiP", Toast.LENGTH_SHORT).show();
            return;
        }
        if (customFullscreenView != null) {
            exitFullscreenVideo();
        }
        // Pre-stage full-bleed video BEFORE enterPictureInPictureMode so ColorOS 14 transition frame has zero header/chrome!
        modeBeforePip = (playerMode == PlayerMode.HIDDEN) ? PlayerMode.EXPANDED : playerMode;
        enterHardenedWebViewPip(ytIsPlaying);
        try {
            PictureInPictureParams params = buildPipParams();
            if (params != null) {
                enterPictureInPictureMode(params);
            }
        } catch (Throwable t) {
            if (rootLayout != null) rootLayout.setVisibility(View.VISIBLE);
            if (modeBeforePip == PlayerMode.MINI) minimizeVideoToMini();
            else mountPlayerExpanded(false);
            Toast.makeText(this, "Hãy cấp quyền Ảnh trong ảnh (PiP) trong Cài đặt ứng dụng", Toast.LENGTH_LONG).show();
        }
    }

    // Invoked directly by Android 11-14 (API 30+) SystemUI when user swipes Home with gesture navigation!
    public boolean onPictureInPictureRequested() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && ytIsPlaying
                && playerMode != PlayerMode.HIDDEN
                && !currentWatchVideoId.isEmpty()
                && !isInSystemPip) {
            enterSystemPipNow();
            return true;
        }
        return false;
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && ytIsPlaying
                && playerMode != PlayerMode.HIDDEN
                && !currentWatchVideoId.isEmpty()
                && !isInSystemPip) {
            enterSystemPipNow();
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        boolean wasPlaying = ytIsPlaying;
        isInSystemPip = isInPictureInPictureMode;
        if (isInPictureInPictureMode) {
            exitedPipPendingResume = false;
            modeBeforePip = (playerMode == PlayerMode.HIDDEN) ? PlayerMode.EXPANDED : playerMode;
            if (customFullscreenView != null) {
                exitFullscreenVideo();
            }
            // Pure unified zero-detach full-bleed WebView PiP (zero SurfaceView grey hole, zero HLS codec errors!)
            enterHardenedWebViewPip(wasPlaying);
            refreshDubUiLayout();
            updateSystemPipActions();
        } else {
            exitedPipPendingResume = true;
            hasPendingNativeHandoff = false;
            if (ytWebView != null) {
                ytWebView.evaluateJavascript("window.__tbYtEnterPip && window.__tbYtEnterPip(false);", null);
            }
            if (rootLayout != null) rootLayout.setVisibility(View.VISIBLE);
            if (modeBeforePip == PlayerMode.MINI) {
                minimizeVideoToMini();
            } else if (playerMode != PlayerMode.HIDDEN) {
                mountPlayerExpanded(false);
            } else {
                refreshDubUiLayout();
            }
        }
    }

    // --- Activity Lifecycle (NEVER call WebView.onPause() so background YouTube & overnight FB survive!) ---

    @Override
    protected void onResume() {
        super.onResume();
        exitedPipPendingResume = false;
        if (hasPendingNativeHandoff) {
            hasPendingNativeHandoff = false;
            if (ytWebView != null && playerMode != PlayerMode.HIDDEN) {
                double sec = pendingNativeHandoffMs / 1000.0;
                String js = String.format(Locale.US,
                        "window.__tbYtSeekTo && window.__tbYtSeekTo(%.2f, %s);",
                        sec, pendingNativeHandoffPlay ? "true" : "false");
                ytWebView.evaluateJavascript(js, null);
                ytIsPlaying = pendingNativeHandoffPlay;
                if (miniPlayBtn != null) miniPlayBtn.setText(pendingNativeHandoffPlay ? "❚❚" : "▶");
            }
        }
        if (playerMode == PlayerMode.EXPANDED && !isInSystemPip && ytWebView != null) {
            if (webContainer != null) webContainer.post(this::alignExpandedPlayerToWebContainer);
            ytWebView.requestLayout();
            ytWebView.postDelayed(() -> {
                if (playerMode == PlayerMode.EXPANDED && !isInSystemPip && ytWebView != null) {
                    ytWebView.evaluateJavascript("window.__tbYtRelayoutPlayer && window.__tbYtRelayoutPlayer();", null);
                }
            }, 120);
        }
        if (fbWebView != null && settings.isFbKeepAliveOvernightEnabled()) {
            fbWebView.evaluateJavascript("window.__tbOnAppResume && window.__tbOnAppResume();", null);
        }
        syncBackgroundService();
        syncAutoEnterPip();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            CookieManager.getInstance().flush();
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // If user explicitly dismissed the System PiP window (tapped X / swiped away while screen is ON), pause cleanly!
        if (exitedPipPendingResume && !isInSystemPip) {
            exitedPipPendingResume = false;
            hasPendingNativeHandoff = false;
            boolean screenOn = true;
            try {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) screenOn = pm.isInteractive();
            } catch (Throwable ignored) {
            }
            if (screenOn) {
                releaseNativePipPlayer();
                dubbingManager.stopPlaybackOnly();
                if (ytWebView != null) {
                    ytWebView.evaluateJavascript("window.__tbYtPause && window.__tbYtPause();", null);
                }
                ytIsPlaying = false;
                if (miniPlayBtn != null) miniPlayBtn.setText("▶");
                syncBackgroundService();
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (customFullscreenView != null) {
            exitFullscreenVideo();
            return;
        }
        // Pressing Back on an expanded YouTube video minimizes it cleanly into the Floating Mini-Player (just like YouTube app!)
        if (activeTab == 0 && playerMode == PlayerMode.EXPANDED) {
            minimizeVideoToMini();
            return;
        }
        WebView current = (activeTab == 0) ? ytBrowseWebView : fbWebView;
        if (current != null && current.canGoBack()) {
            current.goBack();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackPressMs < 1800) {
            moveTaskToBack(true);
        } else {
            lastBackPressMs = now;
            Toast.makeText(this, "Nhấn Back lần nữa để ẩn xuống nền (không tắt app)", Toast.LENGTH_SHORT).show();
        }
    }

    private void exitFullscreenVideo() {
        if (customFullscreenView != null) {
            fullscreenContainer.removeView(customFullscreenView);
            customFullscreenView = null;
        }
        fullscreenContainer.setVisibility(View.GONE);
        if (customViewCallback != null) {
            try { customViewCallback.onCustomViewHidden(); } catch (Throwable ignored) {}
            customViewCallback = null;
        }
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (videoDubFloatBar != null) {
            videoDubFloatBar.setTranslationX(0f);
            videoDubFloatBar.setTranslationY(0f);
        }
        refreshDubUiLayout();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(fsFloatFadeRunnable);
        releaseNativePipPlayer();
        if (pipReceiverRegistered) {
            try {
                unregisterReceiver(pipActionReceiver);
            } catch (Throwable ignored) {
            }
            pipReceiverRegistered = false;
        }
        KeepAliveMediaService.setCallback(null);
        ttsPlayer.destroy();
        dubbingManager.destroy();
        super.onDestroy();
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1001);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    // --- JavaScript Bridges ---

    private class YouTubeBrowseJsBridge {
        @JavascriptInterface
        public void openVideo(String watchUrl, String videoId) {
            mainHandler.post(() -> openVideoInPlayer(watchUrl, videoId));
        }
    }

    private class YouTubeJsBridge {
        @JavascriptInterface
        public void onVideoMeta(String videoId, String title, String author, int durationSec) {
            mainHandler.post(() -> {
                if (videoId != null && !videoId.isEmpty()) currentWatchVideoId = videoId;
                ytLastTitle = title == null ? "" : title;
                ytLastAuthor = author == null ? "" : author;
                dubbingManager.onVideoChanged(videoId, ytLastTitle, ytLastAuthor, durationSec);
                syncBackgroundService();
            });
        }

        @JavascriptInterface
        public void onDirectStreamUrl(String videoId, String url) {
            mainHandler.post(() -> cacheDirectStreamUrl(videoId, url, cleanMobileUa));
        }

        @JavascriptInterface
        public void onCaptionsLoaded(String videoId, String langCode, boolean alreadyVi, String rawPayload) {
            mainHandler.post(() -> dubbingManager.onCaptionsPayload(videoId, langCode, alreadyVi, rawPayload));
        }

        @JavascriptInterface
        public void onPlaybackTick(String videoId, long currentTimeMs, long durationMs,
                                   boolean playing, float playbackRate,
                                   String title, String author) {
            mainHandler.post(() -> {
                // While Native Hardware PiP MediaPlayer is driving playback, ignore paused WebView ticks!
                if (nativePipActive) return;
                if (videoId != null && !videoId.isEmpty()) currentWatchVideoId = videoId;
                ytLastPositionMs = Math.max(0L, currentTimeMs);
                ytLastPositionWallMs = System.currentTimeMillis();
                dubbingManager.onVideoTimeUpdate(videoId, currentTimeMs, playing, playbackRate, title, author);
                boolean stateChanged = (playing != ytIsPlaying);
                ytIsPlaying = playing;
                if (title != null && !title.isEmpty()) ytLastTitle = title;
                if (author != null && !author.isEmpty()) ytLastAuthor = author;
                updateMiniPlayerProgress(currentTimeMs, durationMs);
                if (stateChanged) {
                    if (miniPlayBtn != null) miniPlayBtn.setText(playing ? "❚❚" : "▶");
                    updateSystemPipActions();
                    updateBottomTabStyles();
                    syncBackgroundService();
                    syncAutoEnterPip();
                }
            });
        }

        @JavascriptInterface
        public void onRequestMinimize(String targetBrowseUrl) {
            mainHandler.post(() -> {
                minimizeVideoToMini();
                if (targetBrowseUrl != null && !targetBrowseUrl.isEmpty() && ytBrowseWebView != null) {
                    if (!targetBrowseUrl.equals("https://m.youtube.com/")) {
                        ytBrowseWebView.loadUrl(targetBrowseUrl);
                    }
                }
            });
        }

        @JavascriptInterface
        public void onLiveCaptionCue(String videoId, long currentTimeMs, String text) {
            mainHandler.post(() -> dubbingManager.onLiveCaptionCue(videoId, currentTimeMs, text));
        }

        @JavascriptInterface
        public void onAdSkipped() {
            adBlockEngine.addYtDomBlocked(1);
            updateAdBadgesAsync();
        }
    }

    private class FacebookJsBridge {
        @JavascriptInterface
        public void speakPost(String postId, String author, String text) {
            mainHandler.post(() -> {
                // Pause YouTube automatically when reading a Facebook post aloud
                if (ytWebView != null && ytIsPlaying) {
                    ytWebView.evaluateJavascript("window.__tbYtPause && window.__tbYtPause();", null);
                }
                dubbingManager.stopPlaybackOnly();
                String spoken = (author != null && !author.isEmpty() && !text.startsWith(author))
                        ? ("Bài viết của " + author + ". " + text)
                        : text;
                ttsPlayer.speakArticle(postId, author, spoken);
            });
        }

        @JavascriptInterface
        public void stopSpeaking() {
            mainHandler.post(() -> ttsPlayer.stop());
        }

        @JavascriptInterface
        public void onAdsBlocked(int count) {
            adBlockEngine.addFbDomBlocked(count);
            updateAdBadgesAsync();
        }

        @JavascriptInterface
        public void onScrollUpdate(String url, int scrollY) {
            if (url != null && url.contains("facebook.com")) {
                settings.setFbLastUrl(url);
                settings.setFbLastScrollY(scrollY);
            }
        }

        @JavascriptInterface
        public void showToast(String msg) {
            mainHandler.post(() -> Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show());
        }
    }

    // --- UI Helpers ---

    private TextView makePill(String text, int bg, int fg) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        tv.setBackground(roundBg(bg, 0xFF282E3A, dp(10)));
        return tv;
    }

    private TextView makeMiniBtn(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(0xFFE5E7EB);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(6), dp(8), dp(6));
        tv.setBackground(roundBg(0xFF1E232D, 0xFF2D3442, dp(8)));
        return tv;
    }

    private GradientDrawable roundBg(int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        d.setStroke(dp(1), stroke);
        return d;
    }

    private GradientDrawable circleBg(int fill) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        return d;
    }

    private View hSpace(int w) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(w, 1));
        return v;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static String extractFirstUrl(String text) {
        if (text == null) return null;
        int idx = text.indexOf("http");
        if (idx == -1) return null;
        int end = idx;
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))) end++;
        return text.substring(idx, end);
    }

    private static String extractYouTubeVideoId(String urlStr) {
        if (urlStr == null || urlStr.isEmpty()) return null;
        try {
            Uri uri = Uri.parse(urlStr);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
            String path = uri.getPath() == null ? "" : uri.getPath();
            if (host.contains("youtu.be")) {
                String seg = path.startsWith("/") ? path.substring(1) : path;
                int slash = seg.indexOf('/');
                if (slash > 0) seg = seg.substring(0, slash);
                return seg.length() >= 6 ? seg : null;
            }
            if (host.contains("youtube.com")) {
                if ("/watch".equals(path)) {
                    String v = uri.getQueryParameter("v");
                    return (v != null && v.length() >= 6) ? v : null;
                }
                if (path.startsWith("/shorts/") || path.startsWith("/live/") || path.startsWith("/embed/")) {
                    String[] parts = path.split("/");
                    if (parts.length >= 3 && parts[2].length() >= 6) return parts[2];
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
