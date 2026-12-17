package com.tubebook.ai;

import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;
import java.util.concurrent.Executors;

/**
 * Native dark Settings modal for configuring DeepSeek AI, Vietnamese TTS voices,
 * YouTube ad-block/Shorts/dubbing options, and Facebook overnight keep-alive protection.
 */
public class SettingsDialog {

    public interface OnSettingsSavedListener {
        void onSettingsSaved();
        void onTestVoiceRequested();
    }

    public static void show(Context context, SettingsManager settings,
                            DeepSeekClient deepSeek, OnSettingsSavedListener listener) {
        Dialog dialog = new Dialog(context, R.style.DarkDialogTheme);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout outer = new LinearLayout(context);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12));
        outer.setBackground(roundBg(context, 0xFF12151B, 0xFF262C36, dp(context, 16)));

        // Header
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(context);
        title.setText("Cài đặt");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = makeBtn(context, "✕", 0xFF1C2029, 0xFFD4D8E1);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        header.addView(closeBtn);
        outer.addView(header);

        ScrollView scroll = new ScrollView(context);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (int) (context.getResources().getDisplayMetrics().heightPixels * 0.68f));
        scLp.topMargin = dp(context, 10);
        scroll.setLayoutParams(scLp);

        LinearLayout form = new LinearLayout(context);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(context, 2), dp(context, 2), dp(context, 2), dp(context, 10));

        // ===================== SECTION 1: DEEPSEEK AI =====================
        form.addView(makeSectionTitle(context, "DeepSeek AI"));

        form.addView(makeLabel(context, "API Key (platform.deepseek.com):"));
        EditText etApiKey = makeInput(context, "sk-xxxxxxxxxxxxxxxx", settings.getDeepSeekApiKey(), true);
        form.addView(etApiKey);

        form.addView(makeLabel(context, "Model:"));
        RadioGroup rgModel = new RadioGroup(context);
        rgModel.setOrientation(RadioGroup.HORIZONTAL);
        RadioButton rbChat = makeRadio(context, "deepseek-chat", "deepseek-chat".equals(settings.getDeepSeekModel()));
        RadioButton rbReasoner = makeRadio(context, "deepseek-reasoner", "deepseek-reasoner".equals(settings.getDeepSeekModel()));
        rgModel.addView(rbChat);
        rgModel.addView(rbReasoner);
        form.addView(rgModel);

        form.addView(makeLabel(context, "Base URL:"));
        EditText etBaseUrl = makeInput(context, "https://api.deepseek.com", settings.getDeepSeekBaseUrl(), false);
        form.addView(etBaseUrl);

        TextView btnTestApi = makeBtn(context, "Kiểm tra kết nối DeepSeek", 0xFF1F2530, 0xFFE5E7EB);
        LinearLayout.LayoutParams testLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        testLp.topMargin = dp(context, 8);
        btnTestApi.setLayoutParams(testLp);
        btnTestApi.setOnClickListener(v -> {
            settings.setDeepSeekApiKey(etApiKey.getText().toString());
            settings.setDeepSeekBaseUrl(etBaseUrl.getText().toString());
            settings.setDeepSeekModel(rbReasoner.isChecked() ? "deepseek-reasoner" : "deepseek-chat");
            btnTestApi.setText("Đang kiểm tra...");
            Executors.newSingleThreadExecutor().execute(() -> {
                String res = deepSeek.testApiKeySync();
                new Handler(Looper.getMainLooper()).post(() -> {
                    btnTestApi.setText("Kiểm tra kết nối DeepSeek");
                    Toast.makeText(context, res, Toast.LENGTH_LONG).show();
                });
            });
        });
        form.addView(btnTestApi);

        // ===================== SECTION 2: GIỌNG ĐỌC TTS =====================
        form.addView(makeSectionTitle(context, "Giọng đọc tiếng Việt"));

        RadioGroup rgVoice = new RadioGroup(context);
        rgVoice.setOrientation(RadioGroup.VERTICAL);
        String vm = settings.getDubVoiceMode();
        RadioButton rbHoaiMy = makeRadio(context, "Edge TTS — Hoài My (Nữ)", SettingsManager.DUB_VOICE_HOAIMY.equals(vm));
        RadioButton rbNamMinh = makeRadio(context, "Edge TTS — Nam Minh (Nam)", SettingsManager.DUB_VOICE_NAMMINH.equals(vm));
        RadioButton rbMulti = makeRadio(context, "Edge TTS — Đa giọng Nam/Nữ tự luân phiên", SettingsManager.DUB_VOICE_MULTI.equals(vm));
        RadioButton rbOffline = makeRadio(context, "Android TTS Offline (có sẵn trên máy)", SettingsManager.DUB_VOICE_ANDROID.equals(vm));
        rgVoice.addView(rbHoaiMy);
        rgVoice.addView(rbNamMinh);
        rgVoice.addView(rbMulti);
        rgVoice.addView(rbOffline);
        form.addView(rgVoice);

        TextView tvSpeed = makeLabel(context, String.format(Locale.US, "Tốc độ đọc: %.2fx", settings.getTtsSpeed()));
        form.addView(tvSpeed);
        SeekBar sbSpeed = new SeekBar(context);
        sbSpeed.setMax(25);
        sbSpeed.setProgress(Math.round((settings.getTtsSpeed() - 0.75f) / 0.05f));
        sbSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float sp = 0.75f + progress * 0.05f;
                tvSpeed.setText(String.format(Locale.US, "Tốc độ đọc: %.2fx", sp));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        form.addView(sbSpeed);

        TextView btnTestVoice = makeBtn(context, "Nghe thử giọng đọc", 0xFF1F2530, 0xFFE5E7EB);
        LinearLayout.LayoutParams tvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tvLp.topMargin = dp(context, 6);
        btnTestVoice.setLayoutParams(tvLp);
        btnTestVoice.setOnClickListener(v -> {
            if (rbOffline.isChecked()) settings.setDubVoiceMode(SettingsManager.DUB_VOICE_ANDROID);
            else if (rbNamMinh.isChecked()) settings.setDubVoiceMode(SettingsManager.DUB_VOICE_NAMMINH);
            else if (rbMulti.isChecked()) settings.setDubVoiceMode(SettingsManager.DUB_VOICE_MULTI);
            else settings.setDubVoiceMode(SettingsManager.DUB_VOICE_HOAIMY);
            settings.setTtsSpeed(0.75f + sbSpeed.getProgress() * 0.05f);
            if (listener != null) listener.onTestVoiceRequested();
        });
        form.addView(btnTestVoice);

        // ===================== SECTION 3: YOUTUBE =====================
        form.addView(makeSectionTitle(context, "YouTube"));

        Switch swYtAd = makeSwitch(context, "Chặn quảng cáo YouTube", settings.isYtAdBlockEnabled());
        Switch swYtShorts = makeSwitch(context, "Ẩn YouTube Shorts", settings.isYtHideShortsEnabled());
        Switch swYtBg = makeSwitch(context, "Phát nền khi tắt màn hình / chuyển tab", settings.isYtBackgroundPlayEnabled());
        Switch swYtAutoDub = makeSwitch(context, "Tự động lồng tiếng video nước ngoài", settings.isYtAutoDubEnabled());
        Switch swYtDubSubs = makeSwitch(context, "Hiển thị phụ đề tiếng Việt trên video", settings.isYtDubSubtitlesEnabled());
        form.addView(swYtAd);
        form.addView(swYtShorts);
        form.addView(swYtBg);
        form.addView(swYtAutoDub);
        form.addView(swYtDubSubs);

        form.addView(makeLabel(context, "Công cụ dịch lồng tiếng:"));
        RadioGroup rgTrans = new RadioGroup(context);
        rgTrans.setOrientation(RadioGroup.VERTICAL);
        boolean useDsTrans = SettingsManager.TRANSLATE_DEEPSEEK.equals(settings.getYtDubTranslateMode());
        RadioButton rbTransFast = makeRadio(context, "Nhanh miễn phí (Google / YouTube)", !useDsTrans);
        RadioButton rbTransDs = makeRadio(context, "DeepSeek AI (Dịch mượt theo ngữ cảnh)", useDsTrans);
        rgTrans.addView(rbTransFast);
        rgTrans.addView(rbTransDs);
        form.addView(rgTrans);

        int duckPct = Math.round(settings.getYtDuckVolume() * 100);
        TextView tvDuck = makeLabel(context, "Âm lượng video gốc khi lồng tiếng: " + duckPct + "%");
        form.addView(tvDuck);
        SeekBar sbDuck = new SeekBar(context);
        sbDuck.setMax(100);
        sbDuck.setProgress(duckPct);
        sbDuck.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                tvDuck.setText("Âm lượng video gốc khi lồng tiếng: " + progress + "%");
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        form.addView(sbDuck);

        // ===================== SECTION 4: FACEBOOK =====================
        form.addView(makeSectionTitle(context, "Facebook"));

        Switch swFbAd = makeSwitch(context, "Chặn quảng cáo & bài 'Được tài trợ'", settings.isFbAdBlockEnabled());
        Switch swFbSug = makeSwitch(context, "Ẩn 'Gợi ý cho bạn' & 'Người có thể biết'", settings.isFbHideSuggestionsEnabled());
        Switch swFbReels = makeSwitch(context, "Ẩn Reels trên bảng tin Facebook", settings.isFbHideReelsEnabled());
        Switch swFbKeep = makeSwitch(context, "Giữ Facebook qua đêm không tự reload", settings.isFbKeepAliveOvernightEnabled());
        form.addView(swFbAd);
        form.addView(swFbSug);
        form.addView(swFbReels);
        form.addView(swFbKeep);

        boolean isIgnoringBattery = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) isIgnoringBattery = pm.isIgnoringBatteryOptimizations(context.getPackageName());
        }
        TextView btnBattery = makeBtn(context,
                isIgnoringBattery ? "Đã tắt tối ưu pin (Chạy nền ổn định)" : "Cho phép chạy nền không giới hạn pin",
                isIgnoringBattery ? 0xFF1F2530 : 0xFF283040,
                0xFFFFFFFF);
        LinearLayout.LayoutParams batLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        batLp.topMargin = dp(context, 8);
        btnBattery.setGravity(Gravity.CENTER);
        btnBattery.setLayoutParams(batLp);
        btnBattery.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    intent.setData(Uri.parse("package:" + context.getPackageName()));
                    context.startActivity(intent);
                } catch (Throwable t) {
                    try {
                        context.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    } catch (Throwable ignored) {
                    }
                }
            }
        });
        form.addView(btnBattery);

        // ===================== SECTION 5: CẬP NHẬT ỨNG DỤNG (GITHUB) =====================
        form.addView(makeSectionTitle(context, "Cập nhật ứng dụng (GitHub)"));

        String installedVer = AppUpdateChecker.getInstalledVersionName(context);
        form.addView(makeLabel(context, "Phiên bản hiện tại: v" + installedVer));

        Switch swAutoUpdate = makeSwitch(context, "Tự động kiểm tra bản mới khi mở app", settings.isAutoCheckUpdateEnabled());
        form.addView(swAutoUpdate);

        form.addView(makeLabel(context, "Kho GitHub Releases (username/repo):"));
        EditText etGithubRepo = makeInput(context, SettingsManager.DEFAULT_GITHUB_REPO, settings.getGithubRepo(), false);
        form.addView(etGithubRepo);

        TextView btnCheckUpdate = makeBtn(context, "Kiểm tra cập nhật ngay", 0xFF1F2530, 0xFFE5E7EB);
        LinearLayout.LayoutParams updLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        updLp.topMargin = dp(context, 8);
        btnCheckUpdate.setGravity(Gravity.CENTER);
        btnCheckUpdate.setLayoutParams(updLp);
        btnCheckUpdate.setOnClickListener(v -> {
            settings.setGithubRepo(etGithubRepo.getText().toString());
            settings.setAutoCheckUpdateEnabled(swAutoUpdate.isChecked());
            if (context instanceof android.app.Activity) {
                AppUpdateChecker.checkForUpdates((android.app.Activity) context, settings, true);
            } else {
                Toast.makeText(context, "Không thể kiểm tra cập nhật từ ngữ cảnh hiện tại", Toast.LENGTH_SHORT).show();
            }
        });
        form.addView(btnCheckUpdate);

        scroll.addView(form);
        outer.addView(scroll);

        // Save button
        TextView saveBtn = makeBtn(context, "Lưu cài đặt", 0xFF283040, 0xFFFFFFFF);
        saveBtn.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svLp.topMargin = dp(context, 10);
        saveBtn.setPadding(dp(context, 14), dp(context, 11), dp(context, 14), dp(context, 11));
        saveBtn.setLayoutParams(svLp);
        saveBtn.setOnClickListener(v -> {
            settings.setDeepSeekApiKey(etApiKey.getText().toString());
            settings.setDeepSeekBaseUrl(etBaseUrl.getText().toString());
            settings.setDeepSeekModel(rbReasoner.isChecked() ? "deepseek-reasoner" : "deepseek-chat");

            if (rbOffline.isChecked()) settings.setDubVoiceMode(SettingsManager.DUB_VOICE_ANDROID);
            else if (rbNamMinh.isChecked()) settings.setDubVoiceMode(SettingsManager.DUB_VOICE_NAMMINH);
            else if (rbMulti.isChecked()) settings.setDubVoiceMode(SettingsManager.DUB_VOICE_MULTI);
            else settings.setDubVoiceMode(SettingsManager.DUB_VOICE_HOAIMY);
            settings.setTtsSpeed(0.75f + sbSpeed.getProgress() * 0.05f);

            settings.setYtAdBlockEnabled(swYtAd.isChecked());
            settings.setYtHideShortsEnabled(swYtShorts.isChecked());
            settings.setYtBackgroundPlayEnabled(swYtBg.isChecked());
            settings.setYtAutoDubEnabled(swYtAutoDub.isChecked());
            settings.setYtDubSubtitlesEnabled(swYtDubSubs.isChecked());
            settings.setYtDubTranslateMode(rbTransDs.isChecked() ? SettingsManager.TRANSLATE_DEEPSEEK : SettingsManager.TRANSLATE_FAST);
            settings.setYtDuckVolume(sbDuck.getProgress() / 100.0f);

            settings.setFbAdBlockEnabled(swFbAd.isChecked());
            settings.setFbHideSuggestionsEnabled(swFbSug.isChecked());
            settings.setFbHideReelsEnabled(swFbReels.isChecked());
            settings.setFbKeepAliveOvernightEnabled(swFbKeep.isChecked());

            settings.setAutoCheckUpdateEnabled(swAutoUpdate.isChecked());
            settings.setGithubRepo(etGithubRepo.getText().toString());

            dialog.dismiss();
            if (listener != null) listener.onSettingsSaved();
            Toast.makeText(context, "Đã lưu cài đặt", Toast.LENGTH_SHORT).show();
        });
        outer.addView(saveBtn);

        dialog.setContentView(outer);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawableResource(android.R.color.transparent);
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = (int) (context.getResources().getDisplayMetrics().widthPixels * 0.94f);
            lp.gravity = Gravity.CENTER;
            win.setAttributes(lp);
        }
        dialog.show();
    }

    private static TextView makeSectionTitle(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 14);
        lp.bottomMargin = dp(ctx, 5);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static TextView makeLabel(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(0xFF9CA3AF);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 6);
        lp.bottomMargin = dp(ctx, 3);
        tv.setLayoutParams(lp);
        return tv;
    }

    private static EditText makeInput(Context ctx, String hint, String value, boolean password) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setText(value);
        et.setHintTextColor(0xFF6B7280);
        et.setTextColor(0xFFFFFFFF);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        et.setSingleLine(true);
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        et.setBackground(roundBg(ctx, 0xFF0B0D11, 0xFF2A303C, dp(ctx, 8)));
        et.setPadding(dp(ctx, 10), dp(ctx, 9), dp(ctx, 10), dp(ctx, 9));
        return et;
    }

    private static RadioButton makeRadio(Context ctx, String text, boolean checked) {
        RadioButton rb = new RadioButton(ctx);
        rb.setText(text);
        rb.setTextColor(0xFFD4D8E1);
        rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        rb.setChecked(checked);
        rb.setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 8), dp(ctx, 4));
        return rb;
    }

    private static Switch makeSwitch(Context ctx, String text, boolean checked) {
        Switch sw = new Switch(ctx);
        sw.setText(text);
        sw.setTextColor(0xFFD4D8E1);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        sw.setChecked(checked);
        sw.setPadding(0, dp(ctx, 5), 0, dp(ctx, 5));
        return sw;
    }

    private static TextView makeBtn(Context ctx, String text, int bg, int fg) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        tv.setBackground(roundBg(ctx, bg, 0xFF313846, dp(ctx, 8)));
        return tv;
    }

    private static GradientDrawable roundBg(Context ctx, int fill, int stroke, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radius);
        d.setStroke(dp(ctx, 1), stroke);
        return d;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
