package com.tubebook.ai;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

/**
 * Minimalist translucent on-video quick settings overlay + Subtitle Editor modeled after
 * "YouTube Dubbing – Translate & Dub".
 * Works directly over the video player in BOTH portrait and fullscreen landscape,
 * applying voice, translation engine, dual volume sliders, speed sync, and subtitle
 * style changes live without leaving the video.
 */
public class VideoDubbingOverlayDialog {

    public interface HostActions {
        void onRefetchCaptions();
        void onSeekToSeconds(int seconds);
        void onOpenDeepSeekSummary();
        void onOpenFullSettings();
        void onSubtitleStyleChanged();
    }

    private final Context context;
    private final SettingsManager settings;
    private final YouTubeDubbingManager dubbing;
    private final DeepSeekClient deepSeek;
    private final HostActions host;

    private Dialog dialog;
    private LinearLayout settingsView;
    private LinearLayout editorView;
    private LinearLayout editorListContainer;
    private TextView headerTitle;
    private TextView statusPill;

    private TextView chipHoaiMy, chipNamMinh, chipMulti, chipGoogle, chipOffline;
    private TextView chipTransFast, chipTransDeepSeek;
    private TextView chipSubBilingual, chipSubVi, chipSubOff;
    private TextView chipSizeSm, chipSizeMd, chipSizeLg;

    public VideoDubbingOverlayDialog(Context context, SettingsManager settings,
                                     YouTubeDubbingManager dubbing, DeepSeekClient deepSeek,
                                     HostActions host) {
        this.context = context;
        this.settings = settings;
        this.dubbing = dubbing;
        this.deepSeek = deepSeek;
        this.host = host;
    }

    public void show() {
        if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
        dialog = new Dialog(context, R.style.DarkDialogTheme);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        root.setBackground(roundBg(0xF012151B, 0xFF282E3A, dp(16)));

        // Header
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleBox = new LinearLayout(context);
        titleBox.setOrientation(LinearLayout.VERTICAL);

        headerTitle = new TextView(context);
        headerTitle.setText("Lồng tiếng & Dịch");
        headerTitle.setTextColor(0xFFFFFFFF);
        headerTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        headerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        titleBox.addView(headerTitle);

        statusPill = new TextView(context);
        statusPill.setText(buildStatusLine());
        statusPill.setTextColor(0xFF9CA3AF);
        statusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        titleBox.addView(statusPill);

        header.addView(titleBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = makeChip("✕", 0xFF1C2029, 0xFFD4D8E1);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        header.addView(closeBtn);
        root.addView(header);

        ScrollView scroll = new ScrollView(context);
        int maxHeight = (int) (context.getResources().getDisplayMetrics().heightPixels * 0.66f);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, maxHeight);
        scLp.topMargin = dp(8);
        scroll.setLayoutParams(scLp);

        LinearLayout wrapper = new LinearLayout(context);
        wrapper.setOrientation(LinearLayout.VERTICAL);

        settingsView = buildSettingsPanel();
        editorView = buildSubtitleEditorPanel();
        editorView.setVisibility(View.GONE);

        wrapper.addView(settingsView);
        wrapper.addView(editorView);
        scroll.addView(wrapper);
        root.addView(scroll);

        dialog.setContentView(root);

        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawableResource(android.R.color.transparent);
            WindowManager.LayoutParams lp = win.getAttributes();
            int screenW = context.getResources().getDisplayMetrics().widthPixels;
            lp.width = Math.min(dp(430), (int) (screenW * 0.94f));
            lp.dimAmount = 0.28f;
            lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
            lp.y = dp(10);
            win.setAttributes(lp);
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        refreshChips();
        dialog.show();
    }

    private LinearLayout buildSettingsPanel() {
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(2), dp(2), dp(2), dp(6));

        Switch swNow = makeSwitch("Bật lồng tiếng video này", dubbing.isDubbingActive());
        swNow.setTextColor(0xFFFFFFFF);
        swNow.setTypeface(Typeface.DEFAULT_BOLD);
        swNow.setOnCheckedChangeListener((btn, checked) -> {
            dubbing.setDubbingEnabled(checked);
            if (checked && dubbing.getCueCount() == 0) {
                host.onRefetchCaptions();
            }
            statusPill.setText(buildStatusLine());
        });
        panel.addView(swNow);

        Switch swAuto = makeSwitch("Tự động bật với video nước ngoài", settings.isYtAutoDubEnabled());
        swAuto.setOnCheckedChangeListener((btn, checked) -> settings.setYtAutoDubEnabled(checked));
        panel.addView(swAuto);

        Switch swSkipSame = makeSwitch("Bỏ qua nếu video đã là tiếng Việt", settings.isYtDubSkipSameLang());
        swSkipSame.setOnCheckedChangeListener((btn, checked) -> settings.setYtDubSkipSameLang(checked));
        panel.addView(swSkipSame);

        panel.addView(makeLabel("Giọng đọc"));
        LinearLayout voiceRow1 = makeRow();
        chipHoaiMy = makeSelectChip("Hoài My (Nữ)");
        chipNamMinh = makeSelectChip("Nam Minh (Nam)");
        chipHoaiMy.setOnClickListener(v -> selectVoice(SettingsManager.DUB_VOICE_HOAIMY));
        chipNamMinh.setOnClickListener(v -> selectVoice(SettingsManager.DUB_VOICE_NAMMINH));
        voiceRow1.addView(chipHoaiMy, weightLp());
        voiceRow1.addView(hSpace(dp(6)));
        voiceRow1.addView(chipNamMinh, weightLp());
        panel.addView(voiceRow1);

        LinearLayout voiceRow2 = makeRow();
        chipMulti = makeSelectChip("Đa giọng");
        chipGoogle = makeSelectChip("Google (Nhanh)");
        chipOffline = makeSelectChip("Offline");
        chipMulti.setOnClickListener(v -> selectVoice(SettingsManager.DUB_VOICE_MULTI));
        chipGoogle.setOnClickListener(v -> selectVoice(SettingsManager.DUB_VOICE_GOOGLE));
        chipOffline.setOnClickListener(v -> selectVoice(SettingsManager.DUB_VOICE_ANDROID));
        voiceRow2.addView(chipMulti, weightLp());
        voiceRow2.addView(hSpace(dp(5)));
        voiceRow2.addView(chipGoogle, weightLp());
        voiceRow2.addView(hSpace(dp(5)));
        voiceRow2.addView(chipOffline, weightLp());
        panel.addView(voiceRow2);

        panel.addView(makeLabel("Công cụ dịch"));
        LinearLayout transRow = makeRow();
        chipTransFast = makeSelectChip("Nhanh (Miễn phí)");
        chipTransDeepSeek = makeSelectChip("DeepSeek AI");
        chipTransFast.setOnClickListener(v -> {
            settings.setYtDubTranslateMode(SettingsManager.TRANSLATE_FAST);
            refreshChips();
            dubbing.applyTranslateModeChange();
            Toast.makeText(context, "Đã chọn dịch nhanh miễn phí", Toast.LENGTH_SHORT).show();
        });
        chipTransDeepSeek.setOnClickListener(v -> {
            if (!deepSeek.hasApiKey()) {
                Toast.makeText(context, "Cần nhập DeepSeek API Key trong Cài đặt", Toast.LENGTH_LONG).show();
                dialog.dismiss();
                host.onOpenFullSettings();
                return;
            }
            settings.setYtDubTranslateMode(SettingsManager.TRANSLATE_DEEPSEEK);
            refreshChips();
            dubbing.applyTranslateModeChange();
            Toast.makeText(context, "Đã bật dịch mượt DeepSeek AI", Toast.LENGTH_SHORT).show();
        });
        transRow.addView(chipTransFast, weightLp());
        transRow.addView(hSpace(dp(6)));
        transRow.addView(chipTransDeepSeek, weightLp());
        panel.addView(transRow);

        int voicePct = Math.round(settings.getDubVoiceVolume() * 100);
        TextView tvVoiceVol = makeLabel("Âm lượng lồng tiếng: " + voicePct + "%");
        panel.addView(tvVoiceVol);
        SeekBar sbVoiceVol = new SeekBar(context);
        sbVoiceVol.setMax(100);
        sbVoiceVol.setProgress(voicePct);
        sbVoiceVol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvVoiceVol.setText("Âm lượng lồng tiếng: " + progress + "%");
                if (fromUser) {
                    settings.setDubVoiceVolume(progress / 100.0f);
                    dubbing.applyLiveVoiceVolume();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        panel.addView(sbVoiceVol);

        int origPct = Math.round(settings.getYtDuckVolume() * 100);
        TextView tvOrigVol = makeLabel("Âm lượng gốc (nhạc nền): " + origPct + "%");
        panel.addView(tvOrigVol);
        SeekBar sbOrigVol = new SeekBar(context);
        sbOrigVol.setMax(100);
        sbOrigVol.setProgress(origPct);
        sbOrigVol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvOrigVol.setText("Âm lượng gốc (nhạc nền): " + progress + "%");
                if (fromUser) {
                    settings.setYtDuckVolume(progress / 100.0f);
                    dubbing.applyLiveBackgroundVolume();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        panel.addView(sbOrigVol);

        TextView tvSpeed = makeLabel(String.format(Locale.US, "Tốc độ giọng: %.2fx", settings.getTtsSpeed()));
        panel.addView(tvSpeed);
        SeekBar sbSpeed = new SeekBar(context);
        sbSpeed.setMax(25);
        sbSpeed.setProgress(Math.round((settings.getTtsSpeed() - 0.75f) / 0.05f));
        sbSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float sp = 0.75f + progress * 0.05f;
                tvSpeed.setText(String.format(Locale.US, "Tốc độ giọng: %.2fx", sp));
                if (fromUser) settings.setTtsSpeed(sp);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        panel.addView(sbSpeed);

        Switch swSyncRate = makeSwitch("Đồng bộ theo tốc độ phát video (0.5x – 2.0x)", settings.isYtDubSyncVideoRate());
        swSyncRate.setOnCheckedChangeListener((btn, checked) -> settings.setYtDubSyncVideoRate(checked));
        panel.addView(swSyncRate);

        panel.addView(makeLabel("Phụ đề trên video"));
        LinearLayout subModeRow = makeRow();
        chipSubBilingual = makeSelectChip("Song ngữ");
        chipSubVi = makeSelectChip("Tiếng Việt");
        chipSubOff = makeSelectChip("Ẩn");
        chipSubBilingual.setOnClickListener(v -> selectSubMode(SettingsManager.SUB_MODE_BILINGUAL));
        chipSubVi.setOnClickListener(v -> selectSubMode(SettingsManager.SUB_MODE_VI_ONLY));
        chipSubOff.setOnClickListener(v -> selectSubMode(SettingsManager.SUB_MODE_HIDDEN));
        subModeRow.addView(chipSubBilingual, weightLp());
        subModeRow.addView(hSpace(dp(5)));
        subModeRow.addView(chipSubVi, weightLp());
        subModeRow.addView(hSpace(dp(5)));
        subModeRow.addView(chipSubOff, weightLp());
        panel.addView(subModeRow);

        LinearLayout subSizeRow = makeRow();
        chipSizeSm = makeSelectChip("Nhỏ");
        chipSizeMd = makeSelectChip("Vừa");
        chipSizeLg = makeSelectChip("Lớn");
        chipSizeSm.setOnClickListener(v -> selectSubSize(0));
        chipSizeMd.setOnClickListener(v -> selectSubSize(1));
        chipSizeLg.setOnClickListener(v -> selectSubSize(2));
        subSizeRow.addView(chipSizeSm, weightLp());
        subSizeRow.addView(hSpace(dp(5)));
        subSizeRow.addView(chipSizeMd, weightLp());
        subSizeRow.addView(hSpace(dp(5)));
        subSizeRow.addView(chipSizeLg, weightLp());
        panel.addView(subSizeRow);

        LinearLayout toolsRow = makeRow();
        ((LinearLayout.LayoutParams) toolsRow.getLayoutParams()).topMargin = dp(10);

        TextView btnTestVoice = makeChip("Thử giọng", 0xFF1F2530, 0xFFE5E7EB);
        btnTestVoice.setGravity(Gravity.CENTER);
        btnTestVoice.setOnClickListener(v -> {
            Toast.makeText(context, "Đang phát thử giọng lồng tiếng...", Toast.LENGTH_SHORT).show();
            dubbing.speakTestVoice(() -> {
                if (statusPill != null) statusPill.setText(buildStatusLine());
            });
        });

        TextView btnEditor = makeChip("Sửa PĐ", 0xFF1F2530, 0xFFE5E7EB);
        btnEditor.setGravity(Gravity.CENTER);
        btnEditor.setOnClickListener(v -> openSubtitleEditorView());

        TextView btnReload = makeChip("Tải lại PĐ", 0xFF1F2530, 0xFFE5E7EB);
        btnReload.setGravity(Gravity.CENTER);
        btnReload.setOnClickListener(v -> {
            host.onRefetchCaptions();
            if (statusPill != null) statusPill.setText(buildStatusLine());
            Toast.makeText(context, "Đang tải lại phụ đề...", Toast.LENGTH_SHORT).show();
        });

        TextView btnSummary = makeChip("Tóm tắt AI", 0xFF1F2530, 0xFFE5E7EB);
        btnSummary.setGravity(Gravity.CENTER);
        btnSummary.setOnClickListener(v -> {
            dialog.dismiss();
            host.onOpenDeepSeekSummary();
        });

        toolsRow.addView(btnTestVoice, weightLp());
        toolsRow.addView(hSpace(dp(5)));
        toolsRow.addView(btnEditor, weightLp());
        toolsRow.addView(hSpace(dp(5)));
        toolsRow.addView(btnReload, weightLp());
        toolsRow.addView(hSpace(dp(5)));
        toolsRow.addView(btnSummary, weightLp());
        panel.addView(toolsRow);

        return panel;
    }

    private LinearLayout buildSubtitleEditorPanel() {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = makeRow();
        TextView backBtn = makeChip("← Quay lại", 0xFF1C2029, 0xFFE5E7EB);
        backBtn.setOnClickListener(v -> {
            editorView.setVisibility(View.GONE);
            settingsView.setVisibility(View.VISIBLE);
            headerTitle.setText("Lồng tiếng & Dịch");
        });

        TextView copyBtn = makeChip("Copy", 0xFF1C2029, 0xFFD4D8E1);
        copyBtn.setOnClickListener(v -> {
            String all = dubbing.getCachedFormattedTranscript();
            if (all.isEmpty()) {
                Toast.makeText(context, "Chưa có phụ đề", Toast.LENGTH_SHORT).show();
                return;
            }
            ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Subtitles", all));
                Toast.makeText(context, "Đã sao chép phụ đề", Toast.LENGTH_SHORT).show();
            }
        });

        TextView pasteBtn = makeChip("Dán dịch", 0xFF1C2029, 0xFFD4D8E1);
        pasteBtn.setOnClickListener(v -> showBulkPasteDialog());

        TextView aiOptBtn = makeChip("DeepSeek dịch", 0xFF283040, 0xFFFFFFFF);
        aiOptBtn.setOnClickListener(v -> {
            if (!deepSeek.hasApiKey()) {
                Toast.makeText(context, "Cần nhập DeepSeek API Key trong Cài đặt", Toast.LENGTH_LONG).show();
                return;
            }
            aiOptBtn.setText("Đang dịch...");
            aiOptBtn.setEnabled(false);
            dubbing.optimizeSubtitlesWithDeepSeek(() -> {
                aiOptBtn.setText("DeepSeek dịch");
                aiOptBtn.setEnabled(true);
                populateEditorList();
                Toast.makeText(context, "Đã tối ưu phụ đề bằng DeepSeek", Toast.LENGTH_SHORT).show();
            });
        });

        bar.addView(backBtn);
        bar.addView(hSpace(dp(5)));
        bar.addView(copyBtn);
        bar.addView(hSpace(dp(5)));
        bar.addView(pasteBtn);
        bar.addView(hSpace(dp(5)));
        bar.addView(aiOptBtn);
        box.addView(bar);

        TextView tip = new TextView(context);
        tip.setText("Chạm mốc [MM:SS] để tua • Chạm câu để sửa lời lồng tiếng");
        tip.setTextColor(0xFF8B92A0);
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tip.setPadding(0, dp(6), 0, dp(6));
        box.addView(tip);

        editorListContainer = new LinearLayout(context);
        editorListContainer.setOrientation(LinearLayout.VERTICAL);
        box.addView(editorListContainer);

        return box;
    }

    private void openSubtitleEditorView() {
        headerTitle.setText("Chỉnh sửa phụ đề");
        settingsView.setVisibility(View.GONE);
        editorView.setVisibility(View.VISIBLE);
        populateEditorList();
    }

    private void populateEditorList() {
        editorListContainer.removeAllViews();
        List<YouTubeDubbingManager.Cue> list = dubbing.getCuesSnapshot();
        if (list.isEmpty()) {
            TextView empty = new TextView(context);
            empty.setText("Video chưa có phụ đề. Hãy bấm 'Tải lại PĐ' hoặc bật CC trên video.");
            empty.setTextColor(0xFF9CA3AF);
            empty.setPadding(dp(8), dp(14), dp(8), dp(14));
            editorListContainer.addView(empty);
            return;
        }
        int maxRender = Math.min(list.size(), 150);
        for (int i = 0; i < maxRender; i++) {
            final int idx = i;
            final YouTubeDubbingManager.Cue c = list.get(i);
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(8), dp(7), dp(8), dp(7));
            row.setBackground(roundBg(0xFF181C24, 0xFF252B36, dp(8)));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(5);
            row.setLayoutParams(rlp);

            long sec = c.startMs / 1000;
            TextView ts = new TextView(context);
            ts.setText(String.format(Locale.US, "[%02d:%02d]", sec / 60, sec % 60));
            ts.setTextColor(0xFFD4D8E1);
            ts.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
            ts.setTypeface(Typeface.DEFAULT_BOLD);
            ts.setPadding(0, 0, dp(8), 0);
            ts.setOnClickListener(v -> host.onSeekToSeconds((int) sec));

            LinearLayout texts = new LinearLayout(context);
            texts.setOrientation(LinearLayout.VERTICAL);

            TextView viTv = new TextView(context);
            viTv.setText((c.viText != null && !c.viText.isEmpty()) ? c.viText : "(Chưa dịch)");
            viTv.setTextColor(0xFFFFFFFF);
            viTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            texts.addView(viTv);

            if (!c.originalText.equals(c.viText)) {
                TextView origTv = new TextView(context);
                origTv.setText(c.originalText);
                origTv.setTextColor(0xFF8B92A0);
                origTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
                texts.addView(origTv);
            }

            texts.setOnClickListener(v -> showEditSingleCueDialog(idx, c, viTv));
            row.addView(ts);
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            editorListContainer.addView(row);
        }
    }

    private void showEditSingleCueDialog(int idx, YouTubeDubbingManager.Cue c, TextView targetTv) {
        EditText et = new EditText(context);
        et.setText(c.viText != null && !c.viText.isEmpty() ? c.viText : c.originalText);
        et.setTextColor(0xFFFFFFFF);
        et.setPadding(dp(14), dp(12), dp(14), dp(12));
        new AlertDialog.Builder(context, R.style.DarkDialogTheme)
                .setTitle("Sửa câu #" + (idx + 1))
                .setMessage(c.originalText)
                .setView(et)
                .setPositiveButton("Lưu", (d, w) -> {
                    String updated = et.getText().toString().trim();
                    dubbing.updateCueVietnamese(idx, updated);
                    targetTv.setText(updated);
                })
                .setNegativeButton("Huỷ", null)
                .show();
    }

    private void showBulkPasteDialog() {
        EditText et = new EditText(context);
        et.setHint("Dán các dòng phụ đề tiếng Việt (mỗi dòng 1 câu)...");
        et.setHintTextColor(0xFF6B7280);
        et.setTextColor(0xFFFFFFFF);
        et.setMinLines(6);
        et.setMaxLines(12);
        et.setGravity(Gravity.TOP | Gravity.START);
        new AlertDialog.Builder(context, R.style.DarkDialogTheme)
                .setTitle("Dán bản dịch tùy chỉnh")
                .setView(et)
                .setPositiveButton("Áp dụng", (d, w) -> {
                    int n = dubbing.applyBulkVietnameseScript(et.getText().toString());
                    populateEditorList();
                    Toast.makeText(context, "Đã cập nhật " + n + " câu", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Huỷ", null)
                .show();
    }

    private void selectVoice(String mode) {
        settings.setDubVoiceMode(mode);
        refreshChips();
        dubbing.applyVoiceModeChange();
    }

    private void selectSubMode(int mode) {
        settings.setYtDubSubMode(mode);
        refreshChips();
        host.onSubtitleStyleChanged();
        dubbing.refreshSubtitleDisplay();
    }

    private void selectSubSize(int size) {
        settings.setYtDubSubSize(size);
        refreshChips();
        host.onSubtitleStyleChanged();
    }

    private void refreshChips() {
        String vm = settings.getDubVoiceMode();
        styleSelectChip(chipHoaiMy, SettingsManager.DUB_VOICE_HOAIMY.equals(vm));
        styleSelectChip(chipNamMinh, SettingsManager.DUB_VOICE_NAMMINH.equals(vm));
        styleSelectChip(chipMulti, SettingsManager.DUB_VOICE_MULTI.equals(vm));
        styleSelectChip(chipGoogle, SettingsManager.DUB_VOICE_GOOGLE.equals(vm));
        styleSelectChip(chipOffline, SettingsManager.DUB_VOICE_ANDROID.equals(vm));

        boolean isDs = SettingsManager.TRANSLATE_DEEPSEEK.equals(settings.getYtDubTranslateMode());
        styleSelectChip(chipTransFast, !isDs);
        styleSelectChip(chipTransDeepSeek, isDs);

        int sm = settings.getYtDubSubMode();
        styleSelectChip(chipSubBilingual, sm == SettingsManager.SUB_MODE_BILINGUAL);
        styleSelectChip(chipSubVi, sm == SettingsManager.SUB_MODE_VI_ONLY);
        styleSelectChip(chipSubOff, sm == SettingsManager.SUB_MODE_HIDDEN);

        int sz = settings.getYtDubSubSize();
        styleSelectChip(chipSizeSm, sz == 0);
        styleSelectChip(chipSizeMd, sz == 1);
        styleSelectChip(chipSizeLg, sz == 2);
        if (statusPill != null) {
            statusPill.setText(buildStatusLine());
        }
    }

    private String buildStatusLine() {
        return dubbing.getDiagnosticSummary();
    }

    private LinearLayout makeRow() {
        LinearLayout r = new LinearLayout(context);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(5);
        r.setLayoutParams(lp);
        return r;
    }

    private LinearLayout.LayoutParams weightLp() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private TextView makeLabel(String text) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(0xFF9CA3AF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        lp.bottomMargin = dp(2);
        tv.setLayoutParams(lp);
        return tv;
    }

    private Switch makeSwitch(String text, boolean checked) {
        Switch sw = new Switch(context);
        sw.setText(text);
        sw.setTextColor(0xFFD4D8E1);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        sw.setChecked(checked);
        sw.setPadding(0, dp(5), 0, dp(5));
        return sw;
    }

    private TextView makeSelectChip(String label) {
        TextView tv = new TextView(context);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(8), dp(8), dp(8), dp(8));
        return tv;
    }

    private void styleSelectChip(TextView tv, boolean active) {
        if (tv == null) return;
        tv.setBackground(roundBg(active ? 0xFF283040 : 0xFF171A22, active ? 0xFF6B778F : 0xFF242934, dp(8)));
        tv.setTextColor(active ? 0xFFFFFFFF : 0xFF8B92A0);
    }

    private TextView makeChip(String text, int bg, int fg) {
        TextView tv = new TextView(context);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(10), dp(7), dp(10), dp(7));
        tv.setBackground(roundBg(bg, 0xFF2C3340, dp(8)));
        return tv;
    }

    private GradientDrawable roundBg(int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        d.setStroke(dp(1), stroke);
        return d;
    }

    private View hSpace(int w) {
        View v = new View(context);
        v.setLayoutParams(new LinearLayout.LayoutParams(w, 1));
        return v;
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
