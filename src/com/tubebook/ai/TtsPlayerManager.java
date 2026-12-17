package com.tubebook.ai;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Unified Vietnamese Text-to-Speech player for Facebook Read-Aloud & DeepSeek summaries.
 * Features:
 * - Primary: Microsoft Edge Neural TTS (Hoài My / Nam Minh) with lookahead chunk pre-fetching.
 * - Secondary online fallback: Google Translate TTS MP3.
 * - Guaranteed offline fallback: Native Android TextToSpeech (Locale vi-VN).
 * - Full playback controls: Play/Pause, Next/Previous sentence, Speed control, Stop.
 */
public class TtsPlayerManager {
    private static final String TAG = "TtsPlayerManager";

    public interface Listener {
        void onTtsStateChanged(boolean active, boolean playing, String title, String currentText,
                               int index, int total, String engineBadge);
        void onTtsFinished(String sourceId);
    }

    private final Context context;
    private final SettingsManager settings;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService synthExecutor = Executors.newFixedThreadPool(2);
    private final File cacheDir;

    private TextToSpeech androidTts;
    private volatile boolean androidTtsReady = false;
    private MediaPlayer mediaPlayer;

    private final AtomicInteger sessionSeq = new AtomicInteger(0);
    private List<String> chunks = new ArrayList<>();
    private final Map<Integer, File> prefetchedFiles = new ConcurrentHashMap<>();
    private final Map<Integer, String> chunkEngineUsed = new ConcurrentHashMap<>();

    private String currentSourceId = "";
    private String currentTitle = "";
    private volatile int currentIndex = 0;
    private volatile boolean active = false;
    private volatile boolean playing = false;
    private volatile boolean paused = false;
    private volatile String activeEngineBadge = "Edge TTS";
    private volatile int edgeConsecutiveFailures = 0;
    private volatile long edgeRetryAfterMs = 0L;

    private Listener listener;

    public TtsPlayerManager(Context context, SettingsManager settings) {
        this.context = context.getApplicationContext();
        this.settings = settings;
        this.cacheDir = new File(this.context.getCacheDir(), "tts_read_cache");
        if (!cacheDir.exists()) cacheDir.mkdirs();
        initAndroidTts();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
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
                        @Override
                        public void onStart(String utteranceId) {
                        }

                        @Override
                        public void onDone(String utteranceId) {
                            onChunkCompleted(utteranceId);
                        }

                        @Override
                        public void onError(String utteranceId) {
                            onChunkCompleted(utteranceId);
                        }
                    });
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "Android TTS init error", t);
        }
    }

    public boolean isActive() {
        return active;
    }

    public boolean isPlaying() {
        return playing;
    }

    public String getCurrentSourceId() {
        return currentSourceId;
    }

    public void speakArticle(String sourceId, String title, String fullText) {
        stopInternal(false);
        List<String> split = splitVietnameseText(fullText, 220);
        if (split.isEmpty()) return;

        int seq = sessionSeq.incrementAndGet();
        this.currentSourceId = sourceId == null ? "" : sourceId;
        this.currentTitle = (title == null || title.trim().isEmpty()) ? "Đọc bài viết" : title.trim();
        this.chunks = split;
        this.currentIndex = 0;
        this.active = true;
        this.playing = true;
        this.paused = false;
        prefetchedFiles.clear();
        chunkEngineUsed.clear();
        cleanCacheDir();

        notifyState();
        playChunk(seq, 0);
    }

    public void speakShortSample(String sampleText) {
        speakArticle("sample_voice", "Thử giọng đọc", sampleText);
    }

    public void togglePlayPause() {
        if (!active) return;
        if (playing) {
            paused = true;
            playing = false;
            if (mediaPlayer != null) {
                try {
                    if (mediaPlayer.isPlaying()) mediaPlayer.pause();
                } catch (Throwable ignored) {
                }
            }
            if (androidTts != null) {
                try {
                    androidTts.stop();
                } catch (Throwable ignored) {
                }
            }
            notifyState();
        } else {
            paused = false;
            playing = true;
            if (mediaPlayer != null && !mediaPlayer.isPlaying()) {
                try {
                    applyMediaSpeed(mediaPlayer, settings.getTtsSpeed());
                    mediaPlayer.start();
                    notifyState();
                    return;
                } catch (Throwable ignored) {
                }
            }
            // Resume current chunk cleanly
            int seq = sessionSeq.get();
            notifyState();
            playChunk(seq, currentIndex);
        }
    }

    public void nextChunk() {
        if (!active) return;
        if (currentIndex + 1 < chunks.size()) {
            stopCurrentAudioOnly();
            currentIndex++;
            paused = false;
            playing = true;
            notifyState();
            playChunk(sessionSeq.get(), currentIndex);
        }
    }

    public void prevChunk() {
        if (!active) return;
        if (currentIndex > 0) {
            stopCurrentAudioOnly();
            currentIndex--;
            paused = false;
            playing = true;
            notifyState();
            playChunk(sessionSeq.get(), currentIndex);
        }
    }

    public void applySpeedChange(float newSpeed) {
        settings.setTtsSpeed(newSpeed);
        if (mediaPlayer != null && playing) {
            applyMediaSpeed(mediaPlayer, newSpeed);
        }
    }

    public void stop() {
        String finishedId = this.currentSourceId;
        stopInternal(true);
        Listener l = listener;
        if (l != null) {
            mainHandler.post(() -> l.onTtsFinished(finishedId));
        }
    }

    private void stopInternal(boolean notify) {
        sessionSeq.incrementAndGet();
        active = false;
        playing = false;
        paused = false;
        currentSourceId = "";
        stopCurrentAudioOnly();
        if (notify) notifyState();
    }

    private void stopCurrentAudioOnly() {
        if (mediaPlayer != null) {
            try {
                mediaPlayer.stop();
            } catch (Throwable ignored) {
            }
            try {
                mediaPlayer.release();
            } catch (Throwable ignored) {
            }
            mediaPlayer = null;
        }
        if (androidTts != null) {
            try {
                androidTts.stop();
            } catch (Throwable ignored) {
            }
        }
    }

    private void playChunk(final int seq, final int index) {
        if (seq != sessionSeq.get() || !active || paused) return;
        if (index < 0 || index >= chunks.size()) {
            final String doneId = currentSourceId;
            stopInternal(true);
            Listener l = listener;
            if (l != null) {
                mainHandler.post(() -> l.onTtsFinished(doneId));
            }
            return;
        }

        currentIndex = index;
        notifyState();

        // Trigger lookahead pre-synthesis for next 2 chunks when using online voice
        if (SettingsManager.ENGINE_EDGE.equals(settings.getTtsEngine())) {
            prefetchChunk(seq, index + 1);
            prefetchChunk(seq, index + 2);
        }

        final String text = chunks.get(index);
        if (SettingsManager.ENGINE_ANDROID.equals(settings.getTtsEngine())) {
            speakWithAndroidTts(seq, index, text);
            return;
        }

        // Check if already prefetched
        File cached = prefetchedFiles.get(index);
        if (cached != null && cached.exists() && cached.length() > 128) {
            activeEngineBadge = chunkEngineUsed.getOrDefault(index, "Edge TTS");
            playMp3File(seq, index, cached);
            return;
        }

        synthExecutor.execute(() -> {
            if (seq != sessionSeq.get()) return;
            File outFile = synthesizeChunkToFile(seq, index, text);
            if (seq != sessionSeq.get() || !active || paused) return;
            if (outFile != null && outFile.exists() && outFile.length() > 128) {
                activeEngineBadge = chunkEngineUsed.getOrDefault(index, "Edge TTS");
                mainHandler.post(() -> {
                    if (seq == sessionSeq.get() && active && !paused) {
                        notifyState();
                        playMp3File(seq, index, outFile);
                    }
                });
            } else {
                // Seamless automatic offline fallback to Android TTS
                activeEngineBadge = "Android TTS (Offline)";
                mainHandler.post(() -> {
                    if (seq == sessionSeq.get() && active && !paused) {
                        notifyState();
                        speakWithAndroidTts(seq, index, text);
                    }
                });
            }
        });
    }

    private void prefetchChunk(final int seq, final int index) {
        if (index >= chunks.size() || prefetchedFiles.containsKey(index)) return;
        final String text = chunks.get(index);
        synthExecutor.execute(() -> {
            if (seq != sessionSeq.get()) return;
            synthesizeChunkToFile(seq, index, text);
        });
    }

    private File synthesizeChunkToFile(int seq, int index, String text) {
        File existing = prefetchedFiles.get(index);
        if (existing != null && existing.exists() && existing.length() > 128) return existing;

        byte[] mp3 = null;
        String used = "Edge TTS";
        long now = System.currentTimeMillis();

        // 1. Primary: Microsoft Edge Neural TTS (HoaiMy / NamMinh)
        if (edgeConsecutiveFailures < 2 || now > edgeRetryAfterMs) {
            try {
                mp3 = EdgeTtsClient.synthesizeEdgeMp3(text, settings.getEdgeVoice(), 1.0f);
                edgeConsecutiveFailures = 0;
                used = settings.getEdgeVoice().contains("NamMinh") ? "Edge Nam Minh" : "Edge Hoài My";
            } catch (Throwable t) {
                Log.w(TAG, "Edge TTS failed: " + t.getMessage());
                edgeConsecutiveFailures++;
                if (edgeConsecutiveFailures >= 2) {
                    edgeRetryAfterMs = now + 90_000L; // back off 90s then retry
                }
            }
        }

        // 2. Secondary online fallback: Google Translate TTS Vietnamese
        if (mp3 == null || mp3.length < 128) {
            try {
                mp3 = EdgeTtsClient.synthesizeGoogleTtsMp3(text);
                used = "Google TTS";
            } catch (Throwable t) {
                Log.w(TAG, "Google TTS fallback failed: " + t.getMessage());
            }
        }

        if (mp3 == null || mp3.length < 128 || seq != sessionSeq.get()) {
            return null;
        }

        File out = new File(cacheDir, "chunk_" + seq + "_" + index + ".mp3");
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(mp3);
            prefetchedFiles.put(index, out);
            chunkEngineUsed.put(index, used);
            return out;
        } catch (Throwable t) {
            Log.e(TAG, "Failed writing TTS mp3", t);
            return null;
        }
    }

    private void playMp3File(final int seq, final int index, File file) {
        stopCurrentAudioOnly();
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build());
            mp.setDataSource(file.getAbsolutePath());
            mp.setOnPreparedListener(player -> {
                if (seq != sessionSeq.get() || !active || paused) {
                    try { player.release(); } catch (Throwable ignored) {}
                    return;
                }
                player.start();
                applyMediaSpeed(player, settings.getTtsSpeed());
            });
            mp.setOnCompletionListener(player -> {
                if (seq == sessionSeq.get() && active && !paused) {
                    playChunk(seq, index + 1);
                }
            });
            mp.setOnErrorListener((player, what, extra) -> {
                if (seq == sessionSeq.get() && active && !paused) {
                    speakWithAndroidTts(seq, index, chunks.get(index));
                }
                return true;
            });
            this.mediaPlayer = mp;
            mp.prepareAsync();
        } catch (Throwable t) {
            speakWithAndroidTts(seq, index, chunks.get(index));
        }
    }

    private void applyMediaSpeed(MediaPlayer mp, float speed) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Math.abs(speed - 1.0f) > 0.03f) {
            try {
                PlaybackParams params = new PlaybackParams();
                params.setSpeed(Math.max(0.75f, Math.min(2.0f, speed)));
                params.setPitch(1.0f);
                mp.setPlaybackParams(params);
            } catch (Throwable ignored) {
            }
        }
    }

    private void speakWithAndroidTts(final int seq, final int index, final String text) {
        if (!androidTtsReady || androidTts == null) {
            // Wait briefly if TTS engine is still initializing
            mainHandler.postDelayed(() -> {
                if (seq == sessionSeq.get() && active && !paused) {
                    if (androidTtsReady && androidTts != null) {
                        doAndroidSpeak(seq, index, text);
                    } else {
                        playChunk(seq, index + 1);
                    }
                }
            }, 600);
            return;
        }
        doAndroidSpeak(seq, index, text);
    }

    private void doAndroidSpeak(int seq, int index, String text) {
        activeEngineBadge = "Android TTS";
        notifyState();
        androidTts.setSpeechRate(settings.getTtsSpeed());
        String uid = seq + ":" + index;
        androidTts.speak(text, TextToSpeech.QUEUE_FLUSH, null, uid);
    }

    private void onChunkCompleted(String utteranceId) {
        if (utteranceId == null) return;
        String[] parts = utteranceId.split(":");
        if (parts.length != 2) return;
        try {
            int seq = Integer.parseInt(parts[0]);
            int idx = Integer.parseInt(parts[1]);
            mainHandler.post(() -> {
                if (seq == sessionSeq.get() && active && !paused && idx == currentIndex) {
                    playChunk(seq, idx + 1);
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private void notifyState() {
        Listener l = listener;
        if (l == null) return;
        String cur = (active && currentIndex >= 0 && currentIndex < chunks.size())
                ? chunks.get(currentIndex) : "";
        int total = chunks.size();
        int idx = currentIndex;
        boolean act = active;
        boolean ply = playing;
        String title = currentTitle;
        String badge = activeEngineBadge;
        mainHandler.post(() -> l.onTtsStateChanged(act, ply, title, cur, idx, total, badge));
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

    public static List<String> splitVietnameseText(String text, int maxLen) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        String cleaned = text.replace("\r\n", "\n")
                .replaceAll("https?://\\S+", " ")
                .replaceAll("#\\S+", " ")
                .replaceAll("[\\t ]+", " ")
                .trim();
        if (cleaned.isEmpty()) return out;

        String[] paragraphs = cleaned.split("\\n+");
        for (String para : paragraphs) {
            para = para.trim();
            if (para.isEmpty()) continue;
            // Split sentences on . ! ? … while keeping punctuation
            String[] sentences = para.split("(?<=[.!?…])\\s+");
            StringBuilder current = new StringBuilder();
            for (String s : sentences) {
                s = s.trim();
                if (s.isEmpty()) continue;
                if (s.length() > maxLen) {
                    if (current.length() > 0) {
                        out.add(current.toString().trim());
                        current.setLength(0);
                    }
                    // Break long run-on sentence on commas or spaces
                    String[] clauses = s.split("(?<=[,;:])\\s+");
                    for (String c : clauses) {
                        if (c.length() > maxLen) {
                            int start = 0;
                            while (start < c.length()) {
                                int end = Math.min(start + maxLen, c.length());
                                if (end < c.length()) {
                                    int sp = c.lastIndexOf(' ', end);
                                    if (sp > start + 40) end = sp;
                                }
                                out.add(c.substring(start, end).trim());
                                start = end;
                            }
                        } else if (current.length() + c.length() + 1 > maxLen) {
                            if (current.length() > 0) {
                                out.add(current.toString().trim());
                                current.setLength(0);
                            }
                            current.append(c);
                        } else {
                            if (current.length() > 0) current.append(' ');
                            current.append(c);
                        }
                    }
                } else if (current.length() + s.length() + 1 > maxLen) {
                    if (current.length() > 0) {
                        out.add(current.toString().trim());
                        current.setLength(0);
                    }
                    current.append(s);
                } else {
                    if (current.length() > 0) current.append(' ');
                    current.append(s);
                }
            }
            if (current.length() > 0) {
                out.add(current.toString().trim());
            }
        }
        return out;
    }

    public void destroy() {
        stopInternal(false);
        synthExecutor.shutdownNow();
        if (androidTts != null) {
            try {
                androidTts.shutdown();
            } catch (Throwable ignored) {
            }
        }
    }
}
