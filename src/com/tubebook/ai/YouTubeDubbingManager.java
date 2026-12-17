package com.tubebook.ai;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Full-featured real-time Vietnamese AI Dubbing engine modeled after YouTube Dubbing – Translate & Dub:
 * - Bulletproof caption acquisition: Native Innertube IOS (JSON3) -> ANDROID (XML3) -> WebView pot= sniffer -> Live DOM CC
 * - Ultra-fast free translation (translate.googleapis.com gtx ~0.24s -> clients5 -> MyMemory) OR DeepSeek AI
 * - Zero-silence hybrid voice pipeline: Instant cold-start Google TTS (~0.33s) while prefetching 4 cues ahead
 *   with Microsoft Edge Neural TTS (Hoài My / Nam Minh / Multi-speaker), plus Android Offline TTS fallback
 * - Independent Voice Volume (0-100%) and Original Background Audio Volume (0-100%)
 * - Adaptive 0.5x - 2.0x video playbackRate synchronization
 * - Bilingual subtitle emission (Vietnamese + Original text) & Live Subtitle Editor
 */
public class YouTubeDubbingManager {
    private static final String TAG = "YouTubeDubbing";

    public static class Cue {
        public long startMs;
        public long endMs;
        public String originalText;
        public volatile String viText;
        public volatile boolean translated;
        public int speakerIndex; // 0 = female (Hoài My), 1 = male (Nam Minh)

        public Cue(long startMs, long endMs, String text, boolean isVi) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.originalText = text;
            this.viText = isVi ? text : "";
            this.translated = isVi;
            this.speakerIndex = 0;
        }
    }

    public interface Callback {
        void onDubStatusChanged(String badgeText, boolean active, boolean hasVideo);
        void onDubSubtitleChanged(String vietnameseLine, String originalLine);
        void onDuckVideoVolume(boolean ducked, float targetOriginalVolume);
        void onDirectStreamReady(String videoId, String streamUrl, String userAgent);
    }

    private static final Pattern VI_DIACRITICS = Pattern.compile(
            "[ăâđêôơưàáạảãằắặẳẵầấậẩẫèéẹẻẽềếệểễìíịỉĩòóọỏõồốộổỗờớợởỡùúụủũừứựửữỳýỵỷỹ]",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern SPEAKER_PREFIX = Pattern.compile("^([-–—•>>]+|[A-Z][a-zA-Z0-9 ]{1,16}:)\\s*");
    private static final Pattern P_TAG_PATTERN = Pattern.compile("<p\\b([^>]*)>(.*?)</p>", Pattern.DOTALL);
    private static final Pattern ATTR_T_PATTERN = Pattern.compile("\\bt=\"(\\d+)\"");
    private static final Pattern ATTR_D_PATTERN = Pattern.compile("\\bd=\"(\\d+)\"");
    private static final Pattern TEXT_TAG_PATTERN = Pattern.compile("<text[^>]*start=\"([\\d.]+)\"(?:[^>]*dur=\"([\\d.]+)\")?[^>]*>(.*?)</text>", Pattern.DOTALL);
    private static final Pattern NUMERIC_ENTITY = Pattern.compile("&#(x?[0-9a-fA-F]+);");

    private final Context context;
    private final SettingsManager settings;
    private final DeepSeekClient deepSeekClient;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService workerPool = Executors.newFixedThreadPool(4);
    private final File cacheDir;

    private TextToSpeech androidTts;
    private volatile boolean androidTtsReady = false;
    private MediaPlayer dubPlayer;

    private final AtomicInteger videoEpoch = new AtomicInteger(0);
    private volatile String currentVideoId = "";
    private volatile String currentVideoTitle = "";
    private volatile String currentVideoAuthor = "";
    private volatile int currentVideoDurationSec = 0;
    private volatile String sourceLang = "";
    private volatile boolean isForeignVideo = false;
    private volatile boolean dubEnabledForVideo = false;
    private volatile boolean forceDubOverride = false;
    private volatile float currentVideoPlaybackRate = 1.0f;

    private volatile List<Cue> cues = new ArrayList<>();
    private volatile String cachedFormattedTranscript = "";
    private final Map<Integer, File> audioCache = new ConcurrentHashMap<>();
    private final Map<Integer, Boolean> inflightSynth = new ConcurrentHashMap<>();
    private final Map<Integer, Boolean> inflightTranslateBatch = new ConcurrentHashMap<>();
    private final Map<Integer, Long> failedTranslateCooldown = new ConcurrentHashMap<>();

    private volatile int lastSpokenCueIdx = -1;
    private volatile int currentlyPlayingCueIdx = -1;
    private volatile long lastVideoTimeMs = -1;
    private volatile boolean isVideoPlaying = false;
    private volatile boolean isDucking = false;
    private volatile int edgeFailures = 0;
    private volatile long edgeBackoffUntil = 0L;
    private volatile String lastLiveDomText = "";
    private volatile String captionSourceState = "Đang chờ video";
    private volatile String lastEngineUsed = "";

    private Callback callback;

    public YouTubeDubbingManager(Context context, SettingsManager settings, DeepSeekClient deepSeekClient) {
        this.context = context.getApplicationContext();
        this.settings = settings;
        this.deepSeekClient = deepSeekClient;
        this.cacheDir = new File(this.context.getCacheDir(), "yt_dub_cache");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        initAndroidTts();
    }

    public void setCallback(Callback callback) {
        this.callback = callback;
    }

    private void initAndroidTts() {
        try {
            androidTts = new TextToSpeech(context, status -> {
                if (status == TextToSpeech.SUCCESS) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        try {
                            androidTts.setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build());
                        } catch (Throwable ignored) {
                        }
                    }
                    int res = androidTts.setLanguage(new Locale("vi", "VN"));
                    androidTtsReady = (res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED);
                    if (!androidTtsReady) {
                        androidTts.setLanguage(Locale.getDefault());
                        androidTtsReady = true;
                    }
                    androidTts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                        @Override public void onStart(String utteranceId) {}
                        @Override public void onDone(String utteranceId) { onDubUtteranceFinished(); }
                        @Override public void onError(String utteranceId) { onDubUtteranceFinished(); }
                    });
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "Android TTS init error", t);
        }
    }

    public void onVideoChanged(String videoId, String title, String author, int durationSec) {
        if (videoId == null) videoId = "";
        if (videoId.equals(currentVideoId) && !videoId.isEmpty()) {
            if (title != null && !title.isEmpty()) currentVideoTitle = title;
            if (author != null && !author.isEmpty()) currentVideoAuthor = author;
            if (durationSec > 0) currentVideoDurationSec = durationSec;
            return;
        }
        final int epoch = videoEpoch.incrementAndGet();
        stopPlaybackOnly();
        currentVideoId = videoId;
        currentVideoTitle = title == null ? "" : title;
        currentVideoAuthor = author == null ? "" : author;
        currentVideoDurationSec = durationSec;
        sourceLang = "";
        isForeignVideo = false;
        dubEnabledForVideo = false;
        forceDubOverride = false;
        cues = new ArrayList<>();
        cachedFormattedTranscript = "";
        audioCache.clear();
        inflightSynth.clear();
        inflightTranslateBatch.clear();
        failedTranslateCooldown.clear();
        lastSpokenCueIdx = -1;
        currentlyPlayingCueIdx = -1;
        lastVideoTimeMs = -1;
        lastLiveDomText = "";
        lastEngineUsed = "";
        cleanCacheDir();
        emitSubtitle("", "");

        if (videoId.isEmpty()) {
            captionSourceState = "Chưa mở video";
            emitStatus("", false, false);
        } else {
            captionSourceState = "Đang tải phụ đề...";
            emitStatus(settings.isYtAutoDubEnabled() ? "Đang tải PĐ..." : "Dịch", false, true);
            fetchNativeCaptionsAsync(epoch, videoId);
        }
    }

    /**
     * Forces an immediate native Innertube IOS/ANDROID caption re-fetch for the active video.
     */
    public void forceReloadCaptions() {
        final String vid = currentVideoId;
        if (vid == null || vid.isEmpty()) return;
        final int epoch = videoEpoch.get();
        cues = new ArrayList<>();
        audioCache.clear();
        inflightSynth.clear();
        inflightTranslateBatch.clear();
        failedTranslateCooldown.clear();
        lastSpokenCueIdx = -1;
        captionSourceState = "Đang tải lại phụ đề...";
        emitStatus("Đang tải PĐ...", dubEnabledForVideo, true);
        fetchNativeCaptionsAsync(epoch, vid);
    }

    private void fetchNativeCaptionsAsync(final int epoch, final String videoId) {
        workerPool.execute(() -> {
            if (epoch != videoEpoch.get()) return;
            try {
                YouTubeDataFetcher.CaptionResult res = YouTubeDataFetcher.fetchCaptionsNative(videoId);
                if (epoch != videoEpoch.get()) return;

                if (res != null) {
                    if (!res.title.isEmpty() && (currentVideoTitle.isEmpty() || "YouTube".equalsIgnoreCase(currentVideoTitle))) {
                        currentVideoTitle = res.title;
                    }
                    if (!res.author.isEmpty() && currentVideoAuthor.isEmpty()) {
                        currentVideoAuthor = res.author;
                    }
                    if (res.lengthSeconds > 0 && currentVideoDurationSec <= 0) {
                        currentVideoDurationSec = res.lengthSeconds;
                    }
                    if (res.streamUrl != null && !res.streamUrl.isEmpty()) {
                        emitDirectStream(videoId, res.streamUrl, res.streamUserAgent);
                    } else {
                        fetchDirectStreamFallbackAsync(epoch, videoId);
                    }
                    if (res.rawPayload != null && res.rawPayload.trim().length() > 25) {
                        String lang = !res.spokenLang.isEmpty() ? res.spokenLang : res.trackLang;
                        applyCaptionsPayloadInternal(epoch, videoId, lang, res.alreadyVietnamese,
                                res.rawPayload, res.clientUsed, true);
                        return;
                    }
                } else {
                    fetchDirectStreamFallbackAsync(epoch, videoId);
                }
                if (epoch == videoEpoch.get() && cues.isEmpty()) {
                    if (res != null && res.trackCount == 0) {
                        captionSourceState = "Video không có phụ đề";
                        emitStatus("Không có PĐ", false, true);
                    } else {
                        captionSourceState = "Đang chờ phụ đề WebView...";
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "Native caption fetch error: " + t.getMessage());
                if (epoch == videoEpoch.get() && cues.isEmpty()) {
                    captionSourceState = "Lỗi mạng khi tải phụ đề";
                }
            }
        });
    }

    private void fetchDirectStreamFallbackAsync(final int epoch, final String videoId) {
        workerPool.execute(() -> {
            if (epoch != videoEpoch.get()) return;
            try {
                YouTubeDataFetcher.DirectStreamResult sr = YouTubeDataFetcher.fetchDirectStreamUrl(videoId);
                if (epoch == videoEpoch.get() && sr != null && sr.url != null && !sr.url.isEmpty()) {
                    emitDirectStream(videoId, sr.url, sr.userAgent);
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private void emitDirectStream(String videoId, String streamUrl, String userAgent) {
        Callback cb = callback;
        if (cb != null && streamUrl != null && !streamUrl.isEmpty()) {
            mainHandler.post(() -> cb.onDirectStreamReady(videoId, streamUrl, userAgent == null ? "" : userAgent));
        }
    }

    public void onCaptionsPayload(final String videoId, final String langCode,
                                  final boolean alreadyVietnamese, final String rawPayload) {
        if (videoId == null || videoId.isEmpty()) return;
        if (!videoId.equals(currentVideoId)) {
            onVideoChanged(videoId, "", "", 0);
        }
        // Native IOS/ANDROID captions already loaded -> avoid clobbering mid-playback
        if (!cues.isEmpty()) return;
        final int epoch = videoEpoch.get();
        workerPool.execute(() -> applyCaptionsPayloadInternal(
                epoch, videoId, langCode, alreadyVietnamese, rawPayload, "WebView", false));
    }

    private void applyCaptionsPayloadInternal(final int epoch, final String videoId, final String langCode,
                                              final boolean alreadyVietnamese, final String rawPayload,
                                              final String sourceTag, final boolean fromNative) {
        if (epoch != videoEpoch.get() || !videoId.equals(currentVideoId)) return;
        if (!fromNative && !cues.isEmpty()) return;

        List<Cue> rawCues = parseCaptionsPayload(rawPayload, alreadyVietnamese);
        if (epoch != videoEpoch.get()) return;
        if (rawCues.isEmpty()) {
            if (cues.isEmpty()) {
                captionSourceState = "Phụ đề trống";
                emitStatus("Không có PĐ", false, true);
            }
            return;
        }

        List<Cue> merged = mergeCuesForDubbing(rawCues, alreadyVietnamese);
        assignSpeakers(merged);
        if (epoch != videoEpoch.get()) return;

        String cleanLang = (langCode == null || langCode.trim().isEmpty()) ? "auto" : langCode.trim();
        sourceLang = cleanLang;
        String baseLang = baseLangCode(cleanLang);

        // Determine native Vietnamese strictly from spoken audio language (never fooled by auto-translated VN titles!)
        boolean nativeVi;
        if (!baseLang.isEmpty() && !"auto".equals(baseLang)) {
            nativeVi = "vi".equals(baseLang);
        } else {
            nativeVi = !alreadyVietnamese && countVietnameseCues(merged) > merged.size() * 0.5;
        }
        isForeignVideo = !nativeVi;

        cues = merged;
        audioCache.clear();
        inflightSynth.clear();
        inflightTranslateBatch.clear();
        failedTranslateCooldown.clear();
        lastSpokenCueIdx = -1;
        cachedFormattedTranscript = buildFormattedTranscript(merged);
        captionSourceState = sourceTag + " (" + merged.size() + " câu)";

        boolean shouldEnable = forceDubOverride
                || (settings.isYtAutoDubEnabled() && (isForeignVideo || !settings.isYtDubSkipSameLang()));

        if (shouldEnable) {
            dubEnabledForVideo = true;
            emitStatus(getShortVoiceLabel(), true, true);
            setDucking(true);
            int startIdx = Math.max(0, findCueIndexForTime(merged, Math.max(0, lastVideoTimeMs)));
            if (!alreadyVietnamese) {
                ensureBatchTranslated(epoch, startIdx);
                ensureBatchTranslated(epoch, startIdx + 12);
            } else {
                prefetchAhead(epoch, startIdx);
            }
        } else if (!isForeignVideo) {
            dubEnabledForVideo = false;
            emitStatus("Video VN", false, true);
        } else {
            dubEnabledForVideo = false;
            emitStatus("Dịch (" + merged.size() + ")", false, true);
        }
    }

    /**
     * Fallback for livestreams or restricted tracks where timedtext couldn't be fetched:
     * translates & speaks live captions captured from DOM .ytp-caption-segment.
     */
    public void onLiveCaptionCue(final String videoId, final long timeMs, final String rawText) {
        if (!dubEnabledForVideo || videoId == null || !videoId.equals(currentVideoId)) return;
        if (!cues.isEmpty()) return;
        final String clean = cleanCaptionText(rawText);
        if (clean.length() < 4 || clean.equals(lastLiveDomText)) return;
        lastLiveDomText = clean;
        captionSourceState = "Live CC";
        final int epoch = videoEpoch.get();

        workerPool.execute(() -> {
            if (epoch != videoEpoch.get() || !dubEnabledForVideo) return;
            String vi = looksVietnameseText(clean)
                    ? clean
                    : YouTubeDataFetcher.translateSingleFastToVietnamese(clean);
            if (epoch != videoEpoch.get() || !dubEnabledForVideo) return;
            emitSubtitle(vi, clean);
            setDucking(true);
            speakAdhocText(epoch, vi);
        });
    }

    private void speakAdhocText(int epoch, String vi) {
        if (vi == null || vi.trim().isEmpty()) return;
        if (SettingsManager.DUB_VOICE_ANDROID.equals(settings.getDubVoiceMode())) {
            mainHandler.post(() -> speakCueWithAndroidTts(epoch, -99, vi));
            return;
        }
        // Live caption needs instant voice (<0.4s)
        File f = synthesizeTextFile(epoch, -Math.abs(vi.hashCode() % 99999), vi, 0, true);
        if (epoch != videoEpoch.get() || !dubEnabledForVideo) return;
        if (f != null && f.exists()) {
            mainHandler.post(() -> playCueMp3(epoch, -99, f, 4500));
        } else {
            mainHandler.post(() -> speakCueWithAndroidTts(epoch, -99, vi));
        }
    }

    /**
     * Plays a quick Vietnamese test voice using the currently selected dubbing voice mode
     * so the user can immediately verify audio output inside the on-video overlay.
     */
    public void speakTestVoice(final Runnable onStatusUpdated) {
        final int epoch = videoEpoch.get();
        final String sample = "Xin chào, đây là giọng lồng tiếng miễn phí của TubeBook AI.";
        final String mode = settings.getDubVoiceMode();
        if (SettingsManager.DUB_VOICE_ANDROID.equals(mode)) {
            lastEngineUsed = "Offline (Máy)";
            mainHandler.post(() -> {
                speakCueWithAndroidTts(epoch, -500, sample);
                if (onStatusUpdated != null) onStatusUpdated.run();
            });
            return;
        }
        workerPool.execute(() -> {
            boolean fastOnly = SettingsManager.DUB_VOICE_GOOGLE.equals(mode);
            File f = synthesizeTextFile(epoch, -500, sample, 0, fastOnly);
            mainHandler.post(() -> {
                if (f != null && f.exists() && f.length() > 128) {
                    playTestMp3(f);
                } else {
                    lastEngineUsed = "Offline (Máy)";
                    speakCueWithAndroidTts(epoch, -500, sample);
                }
                if (onStatusUpdated != null) onStatusUpdated.run();
            });
        });
    }

    private void playTestMp3(File file) {
        releaseDubPlayer();
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            mp.setDataSource(file.getAbsolutePath());
            mp.setOnPreparedListener(player -> {
                float v = settings.getDubVoiceVolume();
                player.setVolume(v, v);
                player.start();
                float sp = settings.getTtsSpeed();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Math.abs(sp - 1.0f) > 0.03f) {
                    try {
                        PlaybackParams p = new PlaybackParams();
                        p.setSpeed(Math.max(0.6f, Math.min(2.0f, sp)));
                        p.setPitch(1.0f);
                        player.setPlaybackParams(p);
                    } catch (Throwable ignored) {}
                }
            });
            mp.setOnCompletionListener(player -> onDubUtteranceFinished());
            mp.setOnErrorListener((player, what, extra) -> {
                onDubUtteranceFinished();
                return true;
            });
            this.dubPlayer = mp;
            mp.prepareAsync();
        } catch (Throwable ignored) {
        }
    }

    public boolean toggleDubbingManually() {
        return setDubbingEnabled(!dubEnabledForVideo);
    }

    public boolean setDubbingEnabled(boolean enable) {
        if (currentVideoId.isEmpty()) return false;
        if (!enable) {
            dubEnabledForVideo = false;
            forceDubOverride = false;
            stopPlaybackOnly();
            emitSubtitle("", "");
            emitStatus("Dịch", false, true);
            return false;
        } else {
            forceDubOverride = true;
            dubEnabledForVideo = true;
            lastSpokenCueIdx = -1;
            setDucking(true);
            if (!cues.isEmpty()) {
                emitStatus(getShortVoiceLabel(), true, true);
                int idx = Math.max(0, findCueIndexForTime(cues, Math.max(0, lastVideoTimeMs)));
                ensureBatchTranslated(videoEpoch.get(), idx);
                ensureBatchTranslated(videoEpoch.get(), idx + 12);
                prefetchAhead(videoEpoch.get(), idx);
            } else {
                emitStatus("Đang tải PĐ...", true, true);
                forceReloadCaptions();
            }
            return true;
        }
    }

    public boolean isDubbingActive() {
        return dubEnabledForVideo;
    }

    public boolean hasActiveVideo() {
        return !currentVideoId.isEmpty();
    }

    public String getDiagnosticSummary() {
        String state = dubEnabledForVideo ? "● Đang bật" : "○ Đang tắt";
        int count = cues.size();
        String lang = getSourceLanguageLabel();
        String eng = lastEngineUsed.isEmpty() ? getShortVoiceLabel() : lastEngineUsed;
        if (count > 0) {
            return state + "  ·  " + lang + " → VI (" + count + " câu)  ·  " + eng;
        }
        return state + "  ·  " + captionSourceState;
    }

    // --- Live On-Video Settings Application ---

    public void applyLiveVoiceVolume() {
        if (dubPlayer != null) {
            try {
                float v = settings.getDubVoiceVolume();
                dubPlayer.setVolume(v, v);
            } catch (Throwable ignored) {
            }
        }
    }

    public void applyLiveBackgroundVolume() {
        if (dubEnabledForVideo) {
            Callback cb = callback;
            if (cb != null) {
                float vol = settings.getYtDuckVolume();
                mainHandler.post(() -> cb.onDuckVideoVolume(true, vol));
            }
        }
    }

    public void applyVoiceModeChange() {
        audioCache.clear();
        inflightSynth.clear();
        cleanCacheDir();
        lastEngineUsed = "";
        if (dubEnabledForVideo) {
            emitStatus(getShortVoiceLabel(), true, true);
            int idx = Math.max(0, findCueIndexForTime(cues, Math.max(0, lastVideoTimeMs)));
            prefetchAhead(videoEpoch.get(), idx);
        }
    }

    public void applyTranslateModeChange() {
        List<Cue> list = this.cues;
        if (list == null || list.isEmpty()) return;
        int cur = Math.max(0, findCueIndexForTime(list, Math.max(0, lastVideoTimeMs)));
        for (int i = cur; i < list.size(); i++) {
            Cue c = list.get(i);
            if (!c.originalText.isEmpty() && !looksVietnameseText(c.originalText)) {
                c.translated = false;
                c.viText = "";
                audioCache.remove(i);
            }
        }
        inflightTranslateBatch.clear();
        failedTranslateCooldown.clear();
        inflightSynth.clear();
        if (dubEnabledForVideo) {
            ensureBatchTranslated(videoEpoch.get(), cur);
            ensureBatchTranslated(videoEpoch.get(), cur + 12);
        }
    }

    public void refreshSubtitleDisplay() {
        List<Cue> list = this.cues;
        if (!dubEnabledForVideo || list == null || list.isEmpty()) {
            emitSubtitle("", "");
            return;
        }
        int idx = currentlyPlayingCueIdx >= 0 ? currentlyPlayingCueIdx : lastSpokenCueIdx;
        if (idx >= 0 && idx < list.size()) {
            Cue c = list.get(idx);
            emitSubtitle(c.viText, c.originalText);
        }
    }

    // --- Subtitle Editor & DeepSeek Bulk Optimization ---

    public List<Cue> getCuesSnapshot() {
        return new ArrayList<>(this.cues);
    }

    public String getSourceLanguageLabel() {
        if (sourceLang == null || sourceLang.isEmpty()) return "AUTO";
        return sourceLang.toUpperCase(Locale.US);
    }

    public int getCueCount() {
        return cues.size();
    }

    public void updateCueVietnamese(int index, String newViText) {
        List<Cue> list = this.cues;
        if (index < 0 || index >= list.size()) return;
        Cue c = list.get(index);
        c.viText = newViText == null ? "" : newViText.trim();
        c.translated = true;
        audioCache.remove(index);
        cachedFormattedTranscript = buildFormattedTranscript(list);
        if (index == currentlyPlayingCueIdx || index == lastSpokenCueIdx) {
            emitSubtitle(c.viText, c.originalText);
        }
    }

    public int applyBulkVietnameseScript(String multilineText) {
        List<Cue> list = this.cues;
        if (list == null || list.isEmpty() || multilineText == null) return 0;
        String[] lines = multilineText.split("\\r?\\n");
        int updated = 0;
        int sequentialIdx = 0;
        Pattern numbered = Pattern.compile("^\\[?(\\d{1,2}:\\d{2})\\]?\\s*(.*)$");
        for (String raw : lines) {
            String t = raw.trim();
            if (t.isEmpty()) continue;
            Matcher m = numbered.matcher(t);
            String cleanLine = m.matches() ? m.group(2).trim() : t;
            if (sequentialIdx < list.size() && !cleanLine.isEmpty()) {
                Cue c = list.get(sequentialIdx);
                c.viText = cleanLine;
                c.translated = true;
                audioCache.remove(sequentialIdx);
                updated++;
            }
            sequentialIdx++;
        }
        cachedFormattedTranscript = buildFormattedTranscript(list);
        lastSpokenCueIdx = -1;
        return updated;
    }

    public void optimizeSubtitlesWithDeepSeek(final Runnable onCompleteUi) {
        final List<Cue> list = this.cues;
        final int epoch = videoEpoch.get();
        if (list == null || list.isEmpty() || !deepSeekClient.hasApiKey()) {
            if (onCompleteUi != null) mainHandler.post(onCompleteUi);
            return;
        }
        workerPool.execute(() -> {
            int batchSize = 20;
            for (int start = 0; start < list.size() && epoch == videoEpoch.get(); start += batchSize) {
                int end = Math.min(list.size(), start + batchSize);
                List<String> src = new ArrayList<>();
                for (int i = start; i < end; i++) src.add(list.get(i).originalText);
                List<String> tr = deepSeekClient.translateSubtitlesForDubbing(src);
                if (epoch != videoEpoch.get()) return;
                for (int i = 0; i < tr.size() && (start + i) < list.size(); i++) {
                    Cue c = list.get(start + i);
                    c.viText = tr.get(i);
                    c.translated = true;
                    audioCache.remove(start + i);
                }
            }
            cachedFormattedTranscript = buildFormattedTranscript(list);
            if (onCompleteUi != null) mainHandler.post(onCompleteUi);
        });
    }

    // --- Playback Time & Speed Sync (Always invoked on Main Thread via MainActivity bridge) ---

    public void onVideoTimeUpdate(String videoId, long currentTimeMs, boolean playing, float playbackRate,
                                  String title, String author) {
        if (videoId != null && !videoId.isEmpty() && !videoId.equals(currentVideoId)) {
            onVideoChanged(videoId, title, author, 0);
        }
        this.isVideoPlaying = playing;
        if (playbackRate >= 0.4f && playbackRate <= 2.5f) {
            this.currentVideoPlaybackRate = playbackRate;
        }

        if (!playing) {
            if (dubPlayer != null) {
                try {
                    if (dubPlayer.isPlaying()) dubPlayer.pause();
                } catch (Throwable ignored) {
                }
            }
            if (androidTts != null && currentlyPlayingCueIdx >= 0) {
                try {
                    androidTts.stop();
                } catch (Throwable ignored) {
                }
                currentlyPlayingCueIdx = -1;
            }
            lastVideoTimeMs = currentTimeMs;
            return;
        } else if (dubPlayer != null && currentlyPlayingCueIdx >= 0) {
            try {
                if (!dubPlayer.isPlaying()) dubPlayer.start();
            } catch (Throwable ignored) {
            }
        }

        // Detect seek jump (> 2.2s discontinuity)
        if (lastVideoTimeMs >= 0 && Math.abs(currentTimeMs - lastVideoTimeMs) > 2200) {
            stopPlaybackOnly();
            lastSpokenCueIdx = -1;
            emitSubtitle("", "");
            if (dubEnabledForVideo) setDucking(true);
        }
        lastVideoTimeMs = currentTimeMs;

        if (!dubEnabledForVideo) return;
        List<Cue> list = this.cues;
        if (list == null || list.isEmpty()) return;

        int idx = findCueIndexForTime(list, currentTimeMs);
        if (idx < 0) {
            if (currentlyPlayingCueIdx < 0) {
                emitSubtitle("", "");
            }
            return;
        }

        final int epoch = videoEpoch.get();
        Cue cue = list.get(idx);

        if (!cue.translated) {
            ensureBatchTranslated(epoch, idx);
            ensureBatchTranslated(epoch, idx + 12);
            return;
        }
        ensureBatchTranslated(epoch, idx + 8);
        prefetchAhead(epoch, idx + 1);

        if (idx != lastSpokenCueIdx && idx != currentlyPlayingCueIdx) {
            if (currentTimeMs <= cue.endMs + 1400) {
                playCue(epoch, idx, list, currentTimeMs);
            }
        }
    }

    private void playCue(final int epoch, final int idx, final List<Cue> list, final long videoTimeMs) {
        if (epoch != videoEpoch.get() || !dubEnabledForVideo || !isVideoPlaying) return;
        final Cue cue = list.get(idx);
        final String vi = cue.viText;
        if (vi == null || vi.trim().isEmpty()) return;

        lastSpokenCueIdx = idx;
        currentlyPlayingCueIdx = idx;

        emitSubtitle(vi, cue.originalText);
        setDucking(true);

        long nextStartMs = (idx + 1 < list.size()) ? list.get(idx + 1).startMs : (cue.endMs + 1500);
        float rateScale = settings.isYtDubSyncVideoRate() ? Math.max(0.5f, currentVideoPlaybackRate) : 1.0f;
        final long realWindowMs = Math.max(1000, (long) ((nextStartMs - videoTimeMs) / rateScale));

        String voiceMode = settings.getDubVoiceMode();
        if (SettingsManager.DUB_VOICE_ANDROID.equals(voiceMode)) {
            lastEngineUsed = "Offline (Máy)";
            speakCueWithAndroidTts(epoch, idx, vi);
            return;
        }

        // Cache HIT -> play immediately with 0ms latency (usually Edge Hoài My / Nam Minh from 4-cue lookahead!)
        File cached = audioCache.get(idx);
        if (cached != null && cached.exists() && cached.length() > 128) {
            playCueMp3(epoch, idx, cached, realWindowMs);
            return;
        }

        // Cache MISS (cold start on Cue 0 or right after user scrubs timeline):
        // Use instant Google TTS (~0.33s) for THIS immediate cue so user hears voice RIGHT NOW with ZERO silence,
        // while prefetchAhead() simultaneously fetches idx+1..idx+4 with Edge Neural Hoài My / Nam Minh!
        prefetchAhead(epoch, idx + 1);
        workerPool.execute(() -> {
            File file = synthesizeTextFile(epoch, idx, vi, cue.speakerIndex, true);
            if (epoch != videoEpoch.get() || !dubEnabledForVideo || !isVideoPlaying) return;
            if (lastVideoTimeMs > cue.endMs + 4500) {
                mainHandler.post(() -> {
                    if (currentlyPlayingCueIdx == idx) currentlyPlayingCueIdx = -1;
                });
                return;
            }
            if (file != null && file.exists() && file.length() > 128) {
                mainHandler.post(() -> {
                    if (epoch == videoEpoch.get() && dubEnabledForVideo && isVideoPlaying) {
                        playCueMp3(epoch, idx, file, realWindowMs);
                    }
                });
            } else {
                mainHandler.post(() -> {
                    if (epoch == videoEpoch.get() && dubEnabledForVideo && isVideoPlaying) {
                        lastEngineUsed = "Offline (Máy)";
                        speakCueWithAndroidTts(epoch, idx, vi);
                    }
                });
            }
        });
    }

    private void playCueMp3(final int epoch, final int idx, File file, final long windowMs) {
        releaseDubPlayer();
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            mp.setDataSource(file.getAbsolutePath());
            mp.setOnPreparedListener(player -> {
                if (epoch != videoEpoch.get() || !dubEnabledForVideo || !isVideoPlaying) {
                    try { player.release(); } catch (Throwable ignored) {}
                    return;
                }
                float voiceVol = settings.getDubVoiceVolume();
                player.setVolume(voiceVol, voiceVol);

                float baseSpeed = settings.getTtsSpeed();
                if (settings.isYtDubSyncVideoRate()) {
                    baseSpeed *= currentVideoPlaybackRate;
                }
                int audioDur = player.getDuration();
                float adaptiveSpeed = baseSpeed;
                if (audioDur > 0 && windowMs > 0) {
                    float needed = (float) audioDur / (float) windowMs;
                    if (needed > baseSpeed) {
                        adaptiveSpeed = Math.min(1.90f, Math.max(baseSpeed, needed * 1.03f));
                    }
                }
                // Always start() BEFORE setPlaybackParams() for Android 10-14 OEM compatibility
                player.start();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Math.abs(adaptiveSpeed - 1.0f) > 0.03f) {
                    try {
                        PlaybackParams p = new PlaybackParams();
                        p.setSpeed(Math.max(0.55f, Math.min(2.0f, adaptiveSpeed)));
                        p.setPitch(1.0f);
                        player.setPlaybackParams(p);
                    } catch (Throwable ignored) {
                    }
                }
            });
            mp.setOnCompletionListener(player -> onDubUtteranceFinished());
            mp.setOnErrorListener((player, what, extra) -> {
                onDubUtteranceFinished();
                return true;
            });
            this.dubPlayer = mp;
            mp.prepareAsync();
        } catch (Throwable t) {
            if (idx >= 0 && idx < cues.size()) {
                speakCueWithAndroidTts(epoch, idx, cues.get(idx).viText);
            } else {
                onDubUtteranceFinished();
            }
        }
    }

    private void speakCueWithAndroidTts(int epoch, int idx, String text) {
        if (!androidTtsReady || androidTts == null || epoch != videoEpoch.get()) {
            onDubUtteranceFinished();
            return;
        }
        float speed = settings.getTtsSpeed() * (settings.isYtDubSyncVideoRate() ? currentVideoPlaybackRate : 1.0f);
        androidTts.setSpeechRate(Math.max(0.6f, Math.min(2.0f, speed)));
        Bundle params = new Bundle();
        params.putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, settings.getDubVoiceVolume());
        androidTts.speak(text, TextToSpeech.QUEUE_FLUSH, params, "dub_" + epoch + "_" + idx);
    }

    private void onDubUtteranceFinished() {
        mainHandler.post(() -> currentlyPlayingCueIdx = -1);
    }

    private String resolveEdgeVoiceForSpeaker(int speakerIndex) {
        String mode = settings.getDubVoiceMode();
        if (SettingsManager.DUB_VOICE_NAMMINH.equals(mode)) {
            return SettingsManager.VOICE_NAM_MINH;
        }
        if (SettingsManager.DUB_VOICE_MULTI.equals(mode)) {
            return (speakerIndex % 2 == 1) ? SettingsManager.VOICE_NAM_MINH : SettingsManager.VOICE_HOAI_MY;
        }
        return SettingsManager.VOICE_HOAI_MY;
    }

    private String getShortVoiceLabel() {
        String mode = settings.getDubVoiceMode();
        if (SettingsManager.DUB_VOICE_ANDROID.equals(mode)) return "Offline";
        if (SettingsManager.DUB_VOICE_GOOGLE.equals(mode)) return "Google";
        if (SettingsManager.DUB_VOICE_NAMMINH.equals(mode)) return "Nam Minh";
        if (SettingsManager.DUB_VOICE_MULTI.equals(mode)) return "Đa giọng";
        return "Hoài My";
    }

    private void prefetchAhead(final int epoch, final int startIdx) {
        if (SettingsManager.DUB_VOICE_ANDROID.equals(settings.getDubVoiceMode())) return;
        for (int k = 0; k < 4; k++) {
            prefetchAudio(epoch, startIdx + k);
        }
    }

    private void prefetchAudio(final int epoch, final int idx) {
        if (SettingsManager.DUB_VOICE_ANDROID.equals(settings.getDubVoiceMode())) return;
        List<Cue> list = this.cues;
        if (list == null || idx < 0 || idx >= list.size()) return;
        if (audioCache.containsKey(idx) || inflightSynth.putIfAbsent(idx, Boolean.TRUE) != null) return;
        final Cue cue = list.get(idx);
        if (!cue.translated || cue.viText == null || cue.viText.trim().isEmpty()) {
            inflightSynth.remove(idx);
            return;
        }
        final boolean googleOnly = SettingsManager.DUB_VOICE_GOOGLE.equals(settings.getDubVoiceMode());
        workerPool.execute(() -> {
            try {
                if (epoch != videoEpoch.get()) return;
                synthesizeTextFile(epoch, idx, cue.viText, cue.speakerIndex, googleOnly);
            } finally {
                inflightSynth.remove(idx);
            }
        });
    }

    /**
     * Synthesizes a Vietnamese audio clip to local MP3 cache.
     * @param fastInstantMode true for cold-start immediate playback or explicit Google TTS mode (~0.33s);
     *                        false for background lookahead prefetch using Edge Neural Hoài My / Nam Minh first.
     */
    private File synthesizeTextFile(int epoch, int idx, String viText, int speakerIndex, boolean fastInstantMode) {
        if (idx >= 0) {
            File existing = audioCache.get(idx);
            if (existing != null && existing.exists() && existing.length() > 128) return existing;
        }
        byte[] mp3 = null;
        String usedEngine = "";

        if (!fastInstantMode && !SettingsManager.DUB_VOICE_GOOGLE.equals(settings.getDubVoiceMode())) {
            String voice = resolveEdgeVoiceForSpeaker(speakerIndex);
            long now = System.currentTimeMillis();
            if (edgeFailures < 2 || now > edgeBackoffUntil) {
                try {
                    mp3 = EdgeTtsClient.synthesizeEdgeMp3(viText, voice, 1.0f, 4000, 6500);
                    edgeFailures = 0;
                    usedEngine = voice.contains("NamMinh") ? "Edge Nam Minh" : "Edge Hoài My";
                } catch (Throwable t) {
                    Log.w(TAG, "Edge TTS failed: " + t.getMessage());
                    edgeFailures++;
                    if (edgeFailures >= 2) edgeBackoffUntil = now + 60_000L;
                }
            }
        }

        if (mp3 == null || mp3.length < 128) {
            try {
                mp3 = EdgeTtsClient.synthesizeGoogleTtsMp3(viText);
                usedEngine = "Google TTS";
            } catch (Throwable t) {
                Log.w(TAG, "Google TTS failed: " + t.getMessage());
            }
        }
        if (mp3 == null || mp3.length < 128 || epoch != videoEpoch.get()) return null;

        if (!usedEngine.isEmpty()) lastEngineUsed = usedEngine;

        File f = new File(cacheDir, "dub_" + epoch + "_" + idx + "_" + System.nanoTime() + ".mp3");
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(mp3);
            if (idx >= 0) audioCache.put(idx, f);
            return f;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private void ensureBatchTranslated(final int epoch, int startIndex) {
        final List<Cue> list = this.cues;
        if (list == null || list.isEmpty() || startIndex >= list.size()) return;
        final int batchId = startIndex / 12;
        final int from = batchId * 12;
        final int to = Math.min(list.size(), from + 12);

        Long cool = failedTranslateCooldown.get(batchId);
        if (cool != null && System.currentTimeMillis() < cool) return;

        boolean needsAny = false;
        for (int i = from; i < to; i++) {
            if (!list.get(i).translated) {
                needsAny = true;
                break;
            }
        }
        if (!needsAny) return;
        if (inflightTranslateBatch.putIfAbsent(batchId, Boolean.TRUE) != null) return;

        workerPool.execute(() -> {
            try {
                if (epoch != videoEpoch.get()) return;
                List<String> srcLines = new ArrayList<>();
                for (int i = from; i < to; i++) {
                    srcLines.add(list.get(i).originalText);
                }
                List<String> translated;
                if (SettingsManager.TRANSLATE_DEEPSEEK.equals(settings.getYtDubTranslateMode())
                        && deepSeekClient.hasApiKey()) {
                    translated = deepSeekClient.translateSubtitlesForDubbing(srcLines);
                } else {
                    translated = YouTubeDataFetcher.translateBatchFastChecked(srcLines);
                }
                if (epoch != videoEpoch.get()) return;
                for (int i = 0; i < translated.size() && (from + i) < list.size(); i++) {
                    Cue c = list.get(from + i);
                    c.viText = translated.get(i);
                    c.translated = true;
                }
                failedTranslateCooldown.remove(batchId);
                // Immediately prefetch audio for upcoming translated cues
                prefetchAhead(epoch, from);
            } catch (Throwable t) {
                Log.w(TAG, "Batch translate error (batch " + batchId + "): " + t.getMessage());
                // Retry after 3 seconds instead of permanently caching untranslated text
                failedTranslateCooldown.put(batchId, System.currentTimeMillis() + 3000L);
            } finally {
                inflightTranslateBatch.remove(batchId);
            }
        });
    }

    private int findCueIndexForTime(List<Cue> list, long timeMs) {
        if (list == null || list.isEmpty()) return -1;
        int lo = 0, hi = list.size() - 1;
        int candidate = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (list.get(mid).startMs <= timeMs + 180) {
                candidate = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (candidate >= 0 && timeMs <= list.get(candidate).endMs + 1400) {
            return candidate;
        }
        return -1;
    }

    public String getCurrentVideoId() { return currentVideoId; }
    public String getCurrentVideoTitle() { return currentVideoTitle; }
    public String getCurrentVideoAuthor() { return currentVideoAuthor; }
    public int getCurrentVideoDurationSec() { return currentVideoDurationSec; }
    public String getCachedFormattedTranscript() { return cachedFormattedTranscript; }

    public void stopPlaybackOnly() {
        currentlyPlayingCueIdx = -1;
        releaseDubPlayer();
        if (androidTts != null) {
            try { androidTts.stop(); } catch (Throwable ignored) {}
        }
        setDucking(false);
    }

    private void releaseDubPlayer() {
        if (dubPlayer != null) {
            try { dubPlayer.stop(); } catch (Throwable ignored) {}
            try { dubPlayer.release(); } catch (Throwable ignored) {}
            dubPlayer = null;
        }
    }

    private void setDucking(boolean duck) {
        isDucking = duck;
        Callback cb = callback;
        if (cb != null) {
            float targetOriginal = duck ? settings.getYtDuckVolume() : 1.0f;
            mainHandler.post(() -> cb.onDuckVideoVolume(duck, targetOriginal));
        }
    }

    private void emitStatus(String text, boolean active, boolean hasVideo) {
        Callback cb = callback;
        if (cb != null) {
            mainHandler.post(() -> cb.onDubStatusChanged(text, active, hasVideo));
        }
    }

    private void emitSubtitle(String viLine, String origLine) {
        Callback cb = callback;
        if (cb != null) {
            mainHandler.post(() -> cb.onDubSubtitleChanged(viLine == null ? "" : viLine, origLine == null ? "" : origLine));
        }
    }

    private void cleanCacheDir() {
        try {
            File[] files = cacheDir.listFiles();
            if (files != null) {
                for (File f : files) f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    public void destroy() {
        stopPlaybackOnly();
        workerPool.shutdownNow();
        if (androidTts != null) {
            try { androidTts.shutdown(); } catch (Throwable ignored) {}
        }
    }

    // --- Caption parsing, ASR overlap normalization, merging, and heuristic multi-speaker labeling ---

    private static void assignSpeakers(List<Cue> list) {
        int currentSpeaker = 0;
        for (int i = 0; i < list.size(); i++) {
            Cue cur = list.get(i);
            boolean explicitChange = SPEAKER_PREFIX.matcher(cur.originalText).find();
            boolean dialogueTurn = false;
            if (i > 0) {
                Cue prev = list.get(i - 1);
                long gap = cur.startMs - prev.endMs;
                if (explicitChange || (gap > 1800 && prev.originalText.trim().endsWith("?"))) {
                    dialogueTurn = true;
                }
            }
            if (dialogueTurn) {
                currentSpeaker = 1 - currentSpeaker;
            }
            cur.speakerIndex = currentSpeaker;
        }
    }

    public static List<Cue> parseCaptionsPayload(String raw, boolean isVi) {
        List<Cue> list = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) return list;
        String trimmed = raw.trim();

        if (trimmed.startsWith("{")) {
            try {
                JSONObject root = new JSONObject(trimmed);
                JSONArray events = root.optJSONArray("events");
                if (events != null) {
                    for (int i = 0; i < events.length(); i++) {
                        JSONObject ev = events.optJSONObject(i);
                        if (ev == null) continue;
                        JSONArray segs = ev.optJSONArray("segs");
                        if (segs == null || segs.length() == 0) continue;
                        long startMs = ev.optLong("tStartMs", -1);
                        long durMs = ev.optLong("dDurationMs", 2500);
                        if (startMs < 0) continue;
                        StringBuilder sb = new StringBuilder();
                        for (int j = 0; j < segs.length(); j++) {
                            JSONObject s = segs.optJSONObject(j);
                            if (s != null) sb.append(s.optString("utf8", ""));
                        }
                        String txt = cleanCaptionText(sb.toString());
                        if (!txt.isEmpty()) {
                            list.add(new Cue(startMs, startMs + Math.max(700, durMs), txt, isVi));
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "json3 parse error: " + t.getMessage());
            }
        } else if (trimmed.startsWith("<")) {
            // Format 3 XML (<p t="..." d="..."><s>...</s></p>) with attributes in any order & optional d
            Matcher m = P_TAG_PATTERN.matcher(trimmed);
            while (m.find()) {
                String attrs = m.group(1);
                Matcher mt = ATTR_T_PATTERN.matcher(attrs);
                if (!mt.find()) continue;
                long start = Long.parseLong(mt.group(1));
                Matcher md = ATTR_D_PATTERN.matcher(attrs);
                long dur = md.find() ? Long.parseLong(md.group(1)) : 2500L;
                String inner = cleanCaptionText(m.group(2).replaceAll("<[^>]+>", " "));
                if (!inner.isEmpty()) {
                    list.add(new Cue(start, start + Math.max(700, dur), inner, isVi));
                }
            }
            if (list.isEmpty()) {
                Matcher m2 = TEXT_TAG_PATTERN.matcher(trimmed);
                while (m2.find()) {
                    long start = (long) (Double.parseDouble(m2.group(1)) * 1000.0);
                    double durSec = m2.group(2) != null ? Double.parseDouble(m2.group(2)) : 2.5;
                    String inner = cleanCaptionText(m2.group(3).replaceAll("<[^>]+>", " "));
                    if (!inner.isEmpty()) {
                        list.add(new Cue(start, start + Math.max(700, (long) (durSec * 1000.0)), inner, isVi));
                    }
                }
            }
        }
        return list;
    }

    private static List<Cue> mergeCuesForDubbing(List<Cue> raw, boolean isVi) {
        List<Cue> merged = new ArrayList<>();
        if (raw.isEmpty()) return merged;

        Collections.sort(raw, new Comparator<Cue>() {
            @Override
            public int compare(Cue a, Cue b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });

        Cue cur = new Cue(raw.get(0).startMs, raw.get(0).endMs, raw.get(0).originalText, isVi);
        for (int i = 1; i < raw.size(); i++) {
            Cue next = raw.get(i);
            if (next.originalText.equalsIgnoreCase(cur.originalText)) continue;

            long gap = next.startMs - cur.endMs;
            long totalDur = Math.max(next.endMs, cur.endMs) - cur.startMs;
            boolean endsSentence = cur.originalText.endsWith(".")
                    || cur.originalText.endsWith("?")
                    || cur.originalText.endsWith("!")
                    || cur.originalText.endsWith("。");
            boolean startsNewSpeaker = SPEAKER_PREFIX.matcher(next.originalText).find();

            if (!endsSentence && !startsNewSpeaker && gap < 750 && totalDur < 6200
                    && (cur.originalText.length() + next.originalText.length() < 135)) {
                cur.originalText = cur.originalText + " " + next.originalText;
                if (isVi) cur.viText = cur.originalText;
                cur.endMs = Math.max(cur.endMs, next.endMs);
            } else {
                // Clamp overlapping ASR duration cleanly to next cue start
                if (cur.endMs > next.startMs && next.startMs > cur.startMs + 400) {
                    cur.endMs = next.startMs;
                }
                merged.add(cur);
                cur = new Cue(next.startMs, next.endMs, next.originalText, isVi);
            }
        }
        merged.add(cur);
        return merged;
    }

    public static String buildFormattedTranscript(List<Cue> cueList) {
        StringBuilder sb = new StringBuilder();
        for (Cue c : cueList) {
            long sec = c.startMs / 1000;
            long mm = sec / 60;
            long ss = sec % 60;
            String text = (c.translated && c.viText != null && !c.viText.isEmpty()) ? c.viText : c.originalText;
            sb.append(String.format(Locale.US, "[%02d:%02d] %s\n", mm, ss, text));
        }
        return sb.toString();
    }

    private static String cleanCaptionText(String s) {
        if (s == null) return "";
        String dec = s.replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">");
        if (dec.contains("&#")) {
            Matcher m = NUMERIC_ENTITY.matcher(dec);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                try {
                    String num = m.group(1);
                    int code = num.startsWith("x") || num.startsWith("X")
                            ? Integer.parseInt(num.substring(1), 16)
                            : Integer.parseInt(num, 10);
                    m.appendReplacement(sb, Matcher.quoteReplacement(String.valueOf((char) code)));
                } catch (Throwable ignored) {
                }
            }
            m.appendTail(sb);
            dec = sb.toString();
        }
        return dec.replace("\n", " ")
                .replace("\r", " ")
                .replaceAll("\\[.*?\\]", "")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static String baseLangCode(String code) {
        if (code == null) return "";
        String lower = code.trim().toLowerCase(Locale.US);
        int dash = lower.indexOf('-');
        return dash > 0 ? lower.substring(0, dash) : lower;
    }

    public static boolean looksVietnameseText(String s) {
        if (s == null || s.isEmpty()) return false;
        Matcher m = VI_DIACRITICS.matcher(s);
        int count = 0;
        while (m.find()) {
            count++;
            if (count >= 2) return true;
        }
        return false;
    }

    private static int countVietnameseCues(List<Cue> list) {
        int limit = Math.min(list.size(), 15);
        int hits = 0;
        for (int i = 0; i < limit; i++) {
            if (looksVietnameseText(list.get(i).originalText)) hits++;
        }
        return hits;
    }
}
