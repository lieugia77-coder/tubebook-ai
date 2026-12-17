package com.tubebook.ai;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Interactive dark bottom-sheet dialog for DeepSeek AI:
 * - Tab 0: Video Summary with clickable [MM:SS] timestamps that seek YouTube directly.
 * - Tab 1: Comment Synthesis (fetches up to 60 top YouTube comments via Innertube & analyzes with DeepSeek).
 * - Tab 2: Follow-up Q&A chat about the current video.
 */
public class AiBottomSheetDialog {
    public static final int TAB_SUMMARY = 0;
    public static final int TAB_COMMENTS = 1;
    public static final int TAB_QA = 2;

    public interface HostActions {
        void onSeekYouTubeTo(int seconds);
        void onReadTextAloud(String title, String text);
        void onOpenSettings();
    }

    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile("\\[(\\d{1,2}):(\\d{2})(?::(\\d{2}))?\\]");

    private final Context context;
    private final SettingsManager settings;
    private final DeepSeekClient deepSeek;
    private final HostActions hostActions;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private Dialog dialog;
    private TextView tabSummaryBtn, tabCommentsBtn, tabQaBtn;
    private TextView titleView, statusView, contentView;
    private ProgressBar progressBar;
    private ScrollView scrollView;
    private LinearLayout qaInputRow;
    private EditText qaInput;
    private TextView readBtn;

    private String videoId = "";
    private String videoTitle = "";
    private String videoAuthor = "";
    private int videoDurationSec = 0;
    private String transcriptText = "";

    private int currentTab = TAB_SUMMARY;
    private String summaryResult = "";
    private String commentsResult = "";
    private String qaResult = "";
    private AtomicBoolean activeCancel = new AtomicBoolean(false);

    public AiBottomSheetDialog(Context context, SettingsManager settings,
                               DeepSeekClient deepSeek, HostActions hostActions) {
        this.context = context;
        this.settings = settings;
        this.deepSeek = deepSeek;
        this.hostActions = hostActions;
    }

    public void show(int initialTab, String videoId, String title, String author,
                     int durationSec, String cachedTranscript) {
        if (dialog != null && dialog.isShowing()) {
            cancelActive();
            dialog.dismiss();
        }
        boolean sameVideo = videoId != null && videoId.equals(this.videoId) && !videoId.isEmpty();
        if (!sameVideo) {
            this.videoId = videoId == null ? "" : videoId;
            this.summaryResult = "";
            this.commentsResult = "";
            this.qaResult = "";
        }
        this.videoTitle = (title == null || title.isEmpty()) ? "Video YouTube" : title;
        this.videoAuthor = author == null ? "" : author;
        this.videoDurationSec = durationSec;
        if (cachedTranscript != null && !cachedTranscript.isEmpty()) {
            this.transcriptText = cachedTranscript;
        } else if (!sameVideo) {
            this.transcriptText = "";
        }

        buildDialog();
        dialog.show();
        switchTab(initialTab, false);
    }

    private void buildDialog() {
        dialog = new Dialog(context, R.style.DarkDialogTheme);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        root.setBackground(roundBg(0xFF12151B, 0xFF262C36, dp(16)));

        // Header row
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        titleView = new TextView(context);
        titleView.setText("DeepSeek AI · " + videoTitle);
        titleView.setTextColor(0xFFF3F4F6);
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setMaxLines(2);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        header.addView(titleView, tp);

        TextView closeBtn = makeChip("✕", 0xFF1C2029, 0xFFD4D8E1);
        closeBtn.setOnClickListener(v -> {
            cancelActive();
            dialog.dismiss();
        });
        header.addView(closeBtn);
        root.addView(header);

        // Tabs row
        LinearLayout tabsRow = new LinearLayout(context);
        tabsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams trp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trp.topMargin = dp(10);
        tabsRow.setLayoutParams(trp);

        tabSummaryBtn = makeTabButton("Tóm tắt");
        tabCommentsBtn = makeTabButton("Bình luận");
        tabQaBtn = makeTabButton("Hỏi AI");
        tabSummaryBtn.setOnClickListener(v -> switchTab(TAB_SUMMARY, false));
        tabCommentsBtn.setOnClickListener(v -> switchTab(TAB_COMMENTS, false));
        tabQaBtn.setOnClickListener(v -> switchTab(TAB_QA, false));

        tabsRow.addView(tabSummaryBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabsRow.addView(space(dp(6)));
        tabsRow.addView(tabCommentsBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tabsRow.addView(space(dp(6)));
        tabsRow.addView(tabQaBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(tabsRow);

        // Status + Spinner row
        LinearLayout statusRow = new LinearLayout(context);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srp.topMargin = dp(8);
        statusRow.setLayoutParams(srp);

        progressBar = new ProgressBar(context, null, android.R.attr.progressBarStyleSmall);
        progressBar.setVisibility(View.GONE);
        statusRow.addView(progressBar);

        statusView = new TextView(context);
        statusView.setTextColor(0xFF9CA3AF);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        statusView.setPadding(dp(6), 0, 0, 0);
        statusRow.addView(statusView);
        root.addView(statusRow);

        // Scrollable content area
        scrollView = new ScrollView(context);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(330));
        scLp.topMargin = dp(8);
        scrollView.setLayoutParams(scLp);
        scrollView.setBackground(roundBg(0xFF0B0D11, 0xFF1F242E, dp(10)));
        scrollView.setPadding(dp(12), dp(10), dp(12), dp(10));

        contentView = new TextView(context);
        contentView.setTextColor(0xFFE5E7EB);
        contentView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        contentView.setLineSpacing(dp(3), 1.08f);
        contentView.setTextIsSelectable(true);
        contentView.setMovementMethod(LinkMovementMethod.getInstance());
        scrollView.addView(contentView);
        root.addView(scrollView);

        // Q&A input row (shown only on TAB_QA)
        qaInputRow = new LinearLayout(context);
        qaInputRow.setOrientation(LinearLayout.HORIZONTAL);
        qaInputRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams qrp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qrp.topMargin = dp(8);
        qaInputRow.setLayoutParams(qrp);
        qaInputRow.setVisibility(View.GONE);

        qaInput = new EditText(context);
        qaInput.setHint("Hỏi DeepSeek về video này...");
        qaInput.setHintTextColor(0xFF6B7280);
        qaInput.setTextColor(0xFFFFFFFF);
        qaInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        qaInput.setBackground(roundBg(0xFF171A22, 0xFF2B313E, dp(8)));
        qaInput.setPadding(dp(10), dp(8), dp(10), dp(8));
        qaInput.setSingleLine(true);
        qaInputRow.addView(qaInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        qaInputRow.addView(space(dp(6)));
        TextView sendQaBtn = makeChip("Gửi", 0xFF283040, 0xFFFFFFFF);
        sendQaBtn.setOnClickListener(v -> sendFollowUpQuestion());
        qaInputRow.addView(sendQaBtn);
        root.addView(qaInputRow);

        // Footer actions row
        LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams arp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        arp.topMargin = dp(10);
        actions.setLayoutParams(arp);

        readBtn = makeChip("Đọc to", 0xFF283040, 0xFFFFFFFF);
        readBtn.setOnClickListener(v -> {
            String txt = getActiveResultText();
            if (txt.isEmpty()) {
                Toast.makeText(context, "Chưa có nội dung để đọc", Toast.LENGTH_SHORT).show();
                return;
            }
            String clean = txt.replace("**", "").replace("##", "").replace("#", "");
            hostActions.onReadTextAloud("DeepSeek · " + videoTitle, clean);
        });

        TextView copyBtn = makeChip("Copy", 0xFF1A1E26, 0xFFD4D8E1);
        copyBtn.setOnClickListener(v -> {
            String txt = getActiveResultText();
            if (!txt.isEmpty()) {
                ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("DeepSeek AI", txt));
                    Toast.makeText(context, "Đã sao chép nội dung", Toast.LENGTH_SHORT).show();
                }
            }
        });

        TextView regenBtn = makeChip("Tạo lại", 0xFF1A1E26, 0xFFD4D8E1);
        regenBtn.setOnClickListener(v -> switchTab(currentTab, true));

        TextView keyBtn = makeChip("API", 0xFF1A1E26, 0xFF9CA3AF);
        keyBtn.setOnClickListener(v -> {
            cancelActive();
            dialog.dismiss();
            hostActions.onOpenSettings();
        });

        actions.addView(readBtn);
        actions.addView(space(dp(6)));
        actions.addView(copyBtn);
        actions.addView(space(dp(6)));
        actions.addView(regenBtn);
        actions.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));
        actions.addView(keyBtn);
        root.addView(actions);

        dialog.setContentView(root);
        dialog.setOnDismissListener(d -> cancelActive());

        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawableResource(android.R.color.transparent);
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = (int) (context.getResources().getDisplayMetrics().widthPixels * 0.96f);
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.y = dp(10);
            win.setAttributes(lp);
        }
    }

    private void switchTab(int tab, boolean forceRegenerate) {
        cancelActive();
        currentTab = tab;
        updateTabStyles();
        qaInputRow.setVisibility(tab == TAB_QA ? View.VISIBLE : View.GONE);

        if (videoId.isEmpty()) {
            setLoading(false, "Hãy mở một video YouTube trước khi dùng DeepSeek AI.");
            contentView.setText("Chưa phát hiện video đang phát.\nVui lòng chọn một video YouTube bất kỳ rồi nhấn lại nút Tóm tắt hoặc Bình luận.");
            return;
        }

        if (tab == TAB_SUMMARY) {
            if (!forceRegenerate && !summaryResult.isEmpty()) {
                setLoading(false, "Đã hoàn tất tóm tắt (bấm mốc [MM:SS] để tua video)");
                renderFormattedText(summaryResult);
            } else {
                startVideoSummary();
            }
        } else if (tab == TAB_COMMENTS) {
            if (!forceRegenerate && !commentsResult.isEmpty()) {
                setLoading(false, "Đã tổng hợp bình luận cộng đồng");
                renderFormattedText(commentsResult);
            } else {
                startCommentSynthesis();
            }
        } else {
            setLoading(false, "Đặt câu hỏi bất kỳ về video này");
            if (qaResult.isEmpty()) {
                contentView.setText("Nhập câu hỏi bên dưới (ví dụ: \"Video này kết luận điều gì?\", \"Giải thích kỹ hơn đoạn 03:20\")...");
            } else {
                renderFormattedText(qaResult);
            }
        }
    }

    private void startVideoSummary() {
        final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activeCancel = cancelFlag;
        summaryResult = "";
        contentView.setText("");
        setLoading(true, "Đang chuẩn bị phụ đề và gọi DeepSeek (" + settings.getDeepSeekModel() + ")...");

        executor.execute(() -> {
            String transcript = this.transcriptText;
            String title = this.videoTitle;
            String author = this.videoAuthor;
            int durSec = this.videoDurationSec;

            // Fallback: fetch full timestamped captions & metadata via Innertube IOS/ANDROID if transcript isn't cached yet
            if (transcript == null || transcript.trim().length() < 30) {
                try {
                    YouTubeDataFetcher.CaptionResult cap = YouTubeDataFetcher.fetchCaptionsNative(videoId);
                    if (cap != null) {
                        if (!cap.title.isEmpty()) title = cap.title;
                        if (!cap.author.isEmpty()) author = cap.author;
                        if (cap.lengthSeconds > 0) durSec = cap.lengthSeconds;
                        if (cap.rawPayload != null && cap.rawPayload.trim().length() > 25) {
                            List<YouTubeDubbingManager.Cue> parsed =
                                    YouTubeDubbingManager.parseCaptionsPayload(cap.rawPayload, cap.alreadyVietnamese);
                            if (!parsed.isEmpty()) {
                                transcript = YouTubeDubbingManager.buildFormattedTranscript(parsed);
                                this.transcriptText = transcript;
                            }
                        }
                        if (transcript == null || transcript.trim().length() < 30) {
                            transcript = "(Video không có phụ đề công khai — tóm tắt dựa trên tiêu đề và mô tả)\n\n"
                                    + cap.description;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }

            if (cancelFlag.get()) return;
            String durStr = durSec > 0 ? String.format(Locale.US, "%d:%02d", durSec / 60, durSec % 60) : "Không rõ";
            final StringBuilder acc = new StringBuilder();

            deepSeek.streamVideoSummary(title, author, durStr, transcript, cancelFlag, new DeepSeekClient.StreamCallback() {
                @Override
                public void onDelta(String token) {
                    acc.append(token);
                    final String snap = acc.toString();
                    mainHandler.post(() -> {
                        if (cancelFlag.get()) return;
                        summaryResult = snap;
                        statusView.setText("DeepSeek đang viết tóm tắt...");
                        renderFormattedText(snap);
                    });
                }

                @Override
                public void onComplete(String fullText) {
                    mainHandler.post(() -> {
                        if (cancelFlag.get()) return;
                        summaryResult = fullText.isEmpty() ? acc.toString() : fullText;
                        setLoading(false, "Hoàn tất! Bấm mốc thời gian [MM:SS] để tua thẳng video.");
                        renderFormattedText(summaryResult);
                    });
                }

                @Override
                public void onError(String errorMessage) {
                    mainHandler.post(() -> {
                        if (cancelFlag.get()) return;
                        setLoading(false, "Có lỗi xảy ra");
                        contentView.setText(errorMessage);
                    });
                }
            });
        });
    }

    private void startCommentSynthesis() {
        final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activeCancel = cancelFlag;
        commentsResult = "";
        contentView.setText("");
        setLoading(true, "Đang thu thập bình luận hàng đầu từ YouTube...");

        executor.execute(() -> {
            List<YouTubeDataFetcher.CommentItem> comments;
            try {
                comments = YouTubeDataFetcher.fetchTopComments(videoId, 60);
            } catch (Throwable t) {
                mainHandler.post(() -> {
                    if (!cancelFlag.get()) {
                        setLoading(false, "Không tải được bình luận");
                        contentView.setText("Lỗi khi lấy bình luận YouTube: " + t.getMessage());
                    }
                });
                return;
            }
            if (cancelFlag.get()) return;
            if (comments.isEmpty()) {
                mainHandler.post(() -> {
                    setLoading(false, "Không có bình luận");
                    contentView.setText("Video này chưa có bình luận hoặc chủ kênh đã tắt bình luận.");
                });
                return;
            }

            mainHandler.post(() -> setLoading(true, "Đã lấy " + comments.size() + " bình luận. DeepSeek đang phân tích..."));

            final StringBuilder acc = new StringBuilder();
            deepSeek.streamCommentSynthesis(videoTitle, comments, cancelFlag, new DeepSeekClient.StreamCallback() {
                @Override
                public void onDelta(String token) {
                    acc.append(token);
                    final String snap = acc.toString();
                    mainHandler.post(() -> {
                        if (cancelFlag.get()) return;
                        commentsResult = snap;
                        renderFormattedText(snap);
                    });
                }

                @Override
                public void onComplete(String fullText) {
                    mainHandler.post(() -> {
                        if (cancelFlag.get()) return;
                        commentsResult = fullText.isEmpty() ? acc.toString() : fullText;
                        setLoading(false, "Đã tổng hợp từ " + comments.size() + " bình luận hàng đầu");
                        renderFormattedText(commentsResult);
                    });
                }

                @Override
                public void onError(String errorMessage) {
                    mainHandler.post(() -> {
                        if (cancelFlag.get()) return;
                        setLoading(false, "Lỗi DeepSeek API");
                        contentView.setText(errorMessage);
                    });
                }
            });
        });
    }

    private void sendFollowUpQuestion() {
        String q = qaInput.getText().toString().trim();
        if (q.isEmpty()) return;
        qaInput.setText("");
        cancelActive();

        final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activeCancel = cancelFlag;
        final String prefix = (qaResult.isEmpty() ? "" : qaResult + "\n\n") + "👤 Bạn: " + q + "\n\n🤖 DeepSeek:\n";
        qaResult = prefix;
        renderFormattedText(qaResult);
        setLoading(true, "DeepSeek đang trả lời...");

        executor.execute(() -> {
            final StringBuilder acc = new StringBuilder();
            deepSeek.streamFollowUpQuestion(videoTitle, transcriptText, summaryResult, q, cancelFlag,
                    new DeepSeekClient.StreamCallback() {
                        @Override
                        public void onDelta(String token) {
                            acc.append(token);
                            final String snap = prefix + acc.toString();
                            mainHandler.post(() -> {
                                if (cancelFlag.get()) return;
                                qaResult = snap;
                                renderFormattedText(snap);
                            });
                        }

                        @Override
                        public void onComplete(String fullText) {
                            mainHandler.post(() -> {
                                if (cancelFlag.get()) return;
                                qaResult = prefix + (fullText.isEmpty() ? acc.toString() : fullText);
                                setLoading(false, "Hoàn tất trả lời");
                                renderFormattedText(qaResult);
                            });
                        }

                        @Override
                        public void onError(String errorMessage) {
                            mainHandler.post(() -> {
                                if (cancelFlag.get()) return;
                                setLoading(false, "Lỗi DeepSeek API");
                                contentView.setText(prefix + errorMessage);
                            });
                        }
                    });
        });
    }

    /**
     * Renders simple Markdown bold/headers AND turns every [MM:SS] or [H:MM:SS] into a clickable
     * span that immediately seeks the YouTube video!
     */
    private void renderFormattedText(String raw) {
        if (raw == null) raw = "";
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        String[] lines = raw.split("\\n");
        for (int li = 0; li < lines.length; li++) {
            String line = lines[li];
            boolean isHeading = false;
            if (line.startsWith("### ")) {
                line = line.substring(4);
                isHeading = true;
            } else if (line.startsWith("## ")) {
                line = line.substring(3);
                isHeading = true;
            } else if (line.startsWith("# ")) {
                line = line.substring(2);
                isHeading = true;
            }

            int lineStart = ssb.length();
            // Parse inline **bold** segments
            int pos = 0;
            while (pos < line.length()) {
                int open = line.indexOf("**", pos);
                if (open == -1) {
                    ssb.append(line.substring(pos));
                    break;
                }
                int close = line.indexOf("**", open + 2);
                if (close == -1) {
                    ssb.append(line.substring(pos));
                    break;
                }
                ssb.append(line.substring(pos, open));
                int bStart = ssb.length();
                ssb.append(line.substring(open + 2, close));
                ssb.setSpan(new StyleSpan(Typeface.BOLD), bStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new ForegroundColorSpan(0xFFFFFFFF), bStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                pos = close + 2;
            }

            if (isHeading) {
                ssb.setSpan(new StyleSpan(Typeface.BOLD), lineStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new ForegroundColorSpan(0xFF60A5FA), lineStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (li < lines.length - 1) ssb.append('\n');
        }

        // Linkify every [MM:SS] / [H:MM:SS] timestamp
        String plain = ssb.toString();
        Matcher m = TIMESTAMP_PATTERN.matcher(plain);
        while (m.find()) {
            try {
                int p1 = Integer.parseInt(m.group(1));
                int p2 = Integer.parseInt(m.group(2));
                int seconds;
                if (m.group(3) != null) {
                    int p3 = Integer.parseInt(m.group(3));
                    seconds = p1 * 3600 + p2 * 60 + p3;
                } else {
                    seconds = p1 * 60 + p2;
                }
                final int targetSec = seconds;
                ssb.setSpan(new ClickableSpan() {
                    @Override
                    public void onClick(View widget) {
                        hostActions.onSeekYouTubeTo(targetSec);
                        Toast.makeText(context, "Tua đến " + m.group(0), Toast.LENGTH_SHORT).show();
                        if (dialog != null && dialog.isShowing()) dialog.dismiss();
                    }

                    @Override
                    public void updateDrawState(TextPaint ds) {
                        ds.setColor(0xFF38BDF8);
                        ds.setUnderlineText(true);
                        ds.setFakeBoldText(true);
                    }
                }, m.start(), m.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } catch (Throwable ignored) {
            }
        }

        contentView.setText(ssb);
    }

    private String getActiveResultText() {
        if (currentTab == TAB_SUMMARY) return summaryResult;
        if (currentTab == TAB_COMMENTS) return commentsResult;
        return qaResult;
    }

    private void setLoading(boolean loading, String msg) {
        progressBar.setVisibility(loading ? View.VISIBLE : View.GONE);
        statusView.setText(msg);
    }

    private void updateTabStyles() {
        styleTab(tabSummaryBtn, currentTab == TAB_SUMMARY);
        styleTab(tabCommentsBtn, currentTab == TAB_COMMENTS);
        styleTab(tabQaBtn, currentTab == TAB_QA);
    }

    private void styleTab(TextView tv, boolean active) {
        tv.setBackground(roundBg(active ? 0xFF283040 : 0xFF171A22, active ? 0xFF5A657A : 0xFF242934, dp(8)));
        tv.setTextColor(active ? 0xFFFFFFFF : 0xFF8B92A0);
    }

    private TextView makeTabButton(String label) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(8), dp(8), dp(8), dp(8));
        return tv;
    }

    private TextView makeChip(String text, int bgColor, int textColor) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(11), dp(7), dp(11), dp(7));
        tv.setBackground(roundBg(bgColor, 0xFF2B313E, dp(8)));
        return tv;
    }

    private void cancelActive() {
        activeCancel.set(true);
    }

    private GradientDrawable roundBg(int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        d.setStroke(dp(1), stroke);
        return d;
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
