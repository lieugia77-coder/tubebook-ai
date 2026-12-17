package com.tubebook.ai;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Centralized SharedPreferences manager for all TubeBook AI settings and persistent state.
 */
public class SettingsManager {
    private static final String PREFS_NAME = "tubebook_ai_prefs";

    // DeepSeek AI
    private static final String KEY_DEEPSEEK_API_KEY = "deepseek_api_key";
    private static final String KEY_DEEPSEEK_BASE_URL = "deepseek_base_url";
    private static final String KEY_DEEPSEEK_MODEL = "deepseek_model";

    // TTS & Dubbing Voices
    private static final String KEY_TTS_ENGINE = "tts_engine";           // "edge" or "android"
    private static final String KEY_EDGE_VOICE = "edge_voice";           // "vi-VN-HoaiMyNeural" or "vi-VN-NamMinhNeural"
    private static final String KEY_TTS_SPEED = "tts_speed";             // 0.75f .. 2.0f
    private static final String KEY_DUB_VOICE_MODE = "dub_voice_mode";   // "hoaimy", "namminh", "multispeaker", "android"
    private static final String KEY_DUB_VOICE_VOLUME = "dub_voice_vol";  // 0.0f .. 1.0f

    // YouTube
    private static final String KEY_YT_ADBLOCK = "yt_adblock";
    private static final String KEY_YT_HIDE_SHORTS = "yt_hide_shorts";
    private static final String KEY_YT_BG_PLAY = "yt_bg_play";
    private static final String KEY_YT_AUTO_DUB = "yt_auto_dub";
    private static final String KEY_YT_DUB_SUBS = "yt_dub_subs";
    private static final String KEY_YT_DUB_SUB_MODE = "yt_dub_sub_mode"; // 0=off, 1=vi only, 2=bilingual
    private static final String KEY_YT_DUB_SUB_SIZE = "yt_dub_sub_size"; // 0=small, 1=medium, 2=large
    private static final String KEY_YT_DUB_TRANSLATE = "yt_dub_translate"; // "fast" or "deepseek"
    private static final String KEY_YT_DUCK_VOLUME = "yt_duck_volume";     // 0.0f .. 1.0f (original video volume)
    private static final String KEY_YT_DUB_SKIP_SAME = "yt_dub_skip_same"; // skip dub if already Vietnamese
    private static final String KEY_YT_DUB_SYNC_RATE = "yt_dub_sync_rate"; // adapt to video 0.5x-2.0x speed

    // Facebook
    private static final String KEY_FB_ADBLOCK = "fb_adblock";
    private static final String KEY_FB_HIDE_SUGGESTIONS = "fb_hide_suggestions";
    private static final String KEY_FB_HIDE_REELS = "fb_hide_reels";
    private static final String KEY_FB_KEEP_ALIVE = "fb_keep_alive_overnight";
    private static final String KEY_FB_LAST_URL = "fb_last_url";
    private static final String KEY_FB_LAST_SCROLL_Y = "fb_last_scroll_y";

    // App state & Auto-Update (GitHub Releases)
    private static final String KEY_ACTIVE_TAB = "active_tab"; // 0 = YouTube, 1 = Facebook
    private static final String KEY_GITHUB_REPO = "github_repo";
    private static final String KEY_AUTO_CHECK_UPDATE = "auto_check_update";
    private static final String KEY_LAST_UPDATE_CHECK = "last_update_check_ms";

    public static final String DEFAULT_GITHUB_REPO = "lieugia77-coder/tubebook-ai";

    public static final String ENGINE_EDGE = "edge";
    public static final String ENGINE_ANDROID = "android";

    public static final String VOICE_HOAI_MY = "vi-VN-HoaiMyNeural";
    public static final String VOICE_NAM_MINH = "vi-VN-NamMinhNeural";

    public static final String DUB_VOICE_HOAIMY = "hoaimy";
    public static final String DUB_VOICE_NAMMINH = "namminh";
    public static final String DUB_VOICE_MULTI = "multispeaker";
    public static final String DUB_VOICE_GOOGLE = "google";
    public static final String DUB_VOICE_ANDROID = "android";

    public static final int SUB_MODE_HIDDEN = 0;
    public static final int SUB_MODE_VI_ONLY = 1;
    public static final int SUB_MODE_BILINGUAL = 2;

    public static final String TRANSLATE_FAST = "fast";
    public static final String TRANSLATE_DEEPSEEK = "deepseek";

    private final SharedPreferences prefs;

    public SettingsManager(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // --- DeepSeek ---
    public String getDeepSeekApiKey() {
        return prefs.getString(KEY_DEEPSEEK_API_KEY, "").trim();
    }

    public void setDeepSeekApiKey(String key) {
        prefs.edit().putString(KEY_DEEPSEEK_API_KEY, key == null ? "" : key.trim()).apply();
    }

    public String getDeepSeekBaseUrl() {
        String url = prefs.getString(KEY_DEEPSEEK_BASE_URL, "https://api.deepseek.com").trim();
        if (url.isEmpty()) return "https://api.deepseek.com";
        while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
        return url;
    }

    public void setDeepSeekBaseUrl(String url) {
        prefs.edit().putString(KEY_DEEPSEEK_BASE_URL, url == null ? "https://api.deepseek.com" : url.trim()).apply();
    }

    public String getDeepSeekModel() {
        return prefs.getString(KEY_DEEPSEEK_MODEL, "deepseek-chat");
    }

    public void setDeepSeekModel(String model) {
        prefs.edit().putString(KEY_DEEPSEEK_MODEL, model).apply();
    }

    // --- TTS & Dubbing Voices ---
    public String getTtsEngine() {
        return prefs.getString(KEY_TTS_ENGINE, ENGINE_EDGE);
    }

    public void setTtsEngine(String engine) {
        prefs.edit().putString(KEY_TTS_ENGINE, engine).apply();
    }

    public String getEdgeVoice() {
        return prefs.getString(KEY_EDGE_VOICE, VOICE_HOAI_MY);
    }

    public void setEdgeVoice(String voice) {
        prefs.edit().putString(KEY_EDGE_VOICE, voice).apply();
    }

    public String getDubVoiceMode() {
        String saved = prefs.getString(KEY_DUB_VOICE_MODE, "");
        if (!saved.isEmpty()) return saved;
        if (ENGINE_ANDROID.equals(getTtsEngine())) return DUB_VOICE_ANDROID;
        return getEdgeVoice().contains("NamMinh") ? DUB_VOICE_NAMMINH : DUB_VOICE_HOAIMY;
    }

    public void setDubVoiceMode(String mode) {
        SharedPreferences.Editor ed = prefs.edit().putString(KEY_DUB_VOICE_MODE, mode);
        if (DUB_VOICE_ANDROID.equals(mode)) {
            ed.putString(KEY_TTS_ENGINE, ENGINE_ANDROID);
        } else if (DUB_VOICE_NAMMINH.equals(mode)) {
            ed.putString(KEY_TTS_ENGINE, ENGINE_EDGE);
            ed.putString(KEY_EDGE_VOICE, VOICE_NAM_MINH);
        } else if (DUB_VOICE_HOAIMY.equals(mode) || DUB_VOICE_MULTI.equals(mode)) {
            ed.putString(KEY_TTS_ENGINE, ENGINE_EDGE);
            ed.putString(KEY_EDGE_VOICE, VOICE_HOAI_MY);
        }
        ed.apply();
    }

    public float getDubVoiceVolume() {
        return prefs.getFloat(KEY_DUB_VOICE_VOLUME, 1.0f);
    }

    public void setDubVoiceVolume(float volume) {
        float clamped = Math.max(0.0f, Math.min(1.0f, volume));
        prefs.edit().putFloat(KEY_DUB_VOICE_VOLUME, clamped).apply();
    }

    public float getTtsSpeed() {
        return prefs.getFloat(KEY_TTS_SPEED, 1.15f);
    }

    public void setTtsSpeed(float speed) {
        float clamped = Math.max(0.75f, Math.min(2.0f, speed));
        prefs.edit().putFloat(KEY_TTS_SPEED, clamped).apply();
    }

    // --- YouTube ---
    public boolean isYtAdBlockEnabled() {
        return prefs.getBoolean(KEY_YT_ADBLOCK, true);
    }

    public void setYtAdBlockEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_YT_ADBLOCK, enabled).apply();
    }

    public boolean isYtHideShortsEnabled() {
        return prefs.getBoolean(KEY_YT_HIDE_SHORTS, true);
    }

    public void setYtHideShortsEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_YT_HIDE_SHORTS, enabled).apply();
    }

    public boolean isYtBackgroundPlayEnabled() {
        return prefs.getBoolean(KEY_YT_BG_PLAY, true);
    }

    public void setYtBackgroundPlayEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_YT_BG_PLAY, enabled).apply();
    }

    public boolean isYtAutoDubEnabled() {
        return prefs.getBoolean(KEY_YT_AUTO_DUB, true);
    }

    public void setYtAutoDubEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_YT_AUTO_DUB, enabled).apply();
    }

    public boolean isYtDubSubtitlesEnabled() {
        return getYtDubSubMode() != SUB_MODE_HIDDEN;
    }

    public void setYtDubSubtitlesEnabled(boolean enabled) {
        prefs.edit()
                .putBoolean(KEY_YT_DUB_SUBS, enabled)
                .putInt(KEY_YT_DUB_SUB_MODE, enabled ? SUB_MODE_BILINGUAL : SUB_MODE_HIDDEN)
                .apply();
    }

    public int getYtDubSubMode() {
        if (!prefs.contains(KEY_YT_DUB_SUB_MODE)) {
            return prefs.getBoolean(KEY_YT_DUB_SUBS, true) ? SUB_MODE_BILINGUAL : SUB_MODE_HIDDEN;
        }
        return prefs.getInt(KEY_YT_DUB_SUB_MODE, SUB_MODE_BILINGUAL);
    }

    public void setYtDubSubMode(int mode) {
        prefs.edit()
                .putInt(KEY_YT_DUB_SUB_MODE, mode)
                .putBoolean(KEY_YT_DUB_SUBS, mode != SUB_MODE_HIDDEN)
                .apply();
    }

    public int getYtDubSubSize() {
        return prefs.getInt(KEY_YT_DUB_SUB_SIZE, 1);
    }

    public void setYtDubSubSize(int size) {
        prefs.edit().putInt(KEY_YT_DUB_SUB_SIZE, Math.max(0, Math.min(2, size))).apply();
    }

    public boolean isYtDubSkipSameLang() {
        return prefs.getBoolean(KEY_YT_DUB_SKIP_SAME, true);
    }

    public void setYtDubSkipSameLang(boolean skip) {
        prefs.edit().putBoolean(KEY_YT_DUB_SKIP_SAME, skip).apply();
    }

    public boolean isYtDubSyncVideoRate() {
        return prefs.getBoolean(KEY_YT_DUB_SYNC_RATE, true);
    }

    public void setYtDubSyncVideoRate(boolean sync) {
        prefs.edit().putBoolean(KEY_YT_DUB_SYNC_RATE, sync).apply();
    }

    public String getYtDubTranslateMode() {
        return prefs.getString(KEY_YT_DUB_TRANSLATE, TRANSLATE_FAST);
    }

    public void setYtDubTranslateMode(String mode) {
        prefs.edit().putString(KEY_YT_DUB_TRANSLATE, mode).apply();
    }

    public float getYtDuckVolume() {
        return prefs.getFloat(KEY_YT_DUCK_VOLUME, 0.15f);
    }

    public void setYtDuckVolume(float volume) {
        float clamped = Math.max(0.0f, Math.min(1.0f, volume));
        prefs.edit().putFloat(KEY_YT_DUCK_VOLUME, clamped).apply();
    }

    // --- Facebook ---
    public boolean isFbAdBlockEnabled() {
        return prefs.getBoolean(KEY_FB_ADBLOCK, true);
    }

    public void setFbAdBlockEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_FB_ADBLOCK, enabled).apply();
    }

    public boolean isFbHideSuggestionsEnabled() {
        return prefs.getBoolean(KEY_FB_HIDE_SUGGESTIONS, true);
    }

    public void setFbHideSuggestionsEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_FB_HIDE_SUGGESTIONS, enabled).apply();
    }

    public boolean isFbHideReelsEnabled() {
        return prefs.getBoolean(KEY_FB_HIDE_REELS, false);
    }

    public void setFbHideReelsEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_FB_HIDE_REELS, enabled).apply();
    }

    public boolean isFbKeepAliveOvernightEnabled() {
        return prefs.getBoolean(KEY_FB_KEEP_ALIVE, true);
    }

    public void setFbKeepAliveOvernightEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_FB_KEEP_ALIVE, enabled).apply();
    }

    public String getFbLastUrl() {
        return prefs.getString(KEY_FB_LAST_URL, "https://m.facebook.com/");
    }

    public void setFbLastUrl(String url) {
        if (url != null && url.startsWith("http")) {
            prefs.edit().putString(KEY_FB_LAST_URL, url).apply();
        }
    }

    public int getFbLastScrollY() {
        return prefs.getInt(KEY_FB_LAST_SCROLL_Y, 0);
    }

    public void setFbLastScrollY(int y) {
        prefs.edit().putInt(KEY_FB_LAST_SCROLL_Y, Math.max(0, y)).apply();
    }

    // --- Active Tab ---
    public int getActiveTab() {
        return prefs.getInt(KEY_ACTIVE_TAB, 0);
    }

    public void setActiveTab(int tab) {
        prefs.edit().putInt(KEY_ACTIVE_TAB, tab).apply();
    }

    // --- GitHub Releases Auto-Update ---
    public String getGithubRepo() {
        String saved = prefs.getString(KEY_GITHUB_REPO, DEFAULT_GITHUB_REPO).trim();
        if (saved.isEmpty() || "Nghiablake/tubebook-ai".equalsIgnoreCase(saved)) {
            return DEFAULT_GITHUB_REPO;
        }
        return saved;
    }

    public void setGithubRepo(String repo) {
        String cleaned = (repo == null) ? "" : repo.trim();
        prefs.edit().putString(KEY_GITHUB_REPO, cleaned.isEmpty() ? DEFAULT_GITHUB_REPO : cleaned).apply();
    }

    public boolean isAutoCheckUpdateEnabled() {
        return prefs.getBoolean(KEY_AUTO_CHECK_UPDATE, true);
    }

    public void setAutoCheckUpdateEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATE, enabled).apply();
    }

    public long getLastUpdateCheckMs() {
        return prefs.getLong(KEY_LAST_UPDATE_CHECK, 0L);
    }

    public void setLastUpdateCheckMs(long tsMs) {
        prefs.edit().putLong(KEY_LAST_UPDATE_CHECK, tsMs).apply();
    }
}
