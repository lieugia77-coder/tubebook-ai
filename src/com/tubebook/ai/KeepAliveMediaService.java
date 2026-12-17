package com.tubebook.ai;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Foreground Service powering:
 * 1) YouTube background playback & Lock Screen / Bluetooth media controls via MediaSession.
 * 2) Facebook overnight keep-alive protection (keeps app process in FOREGROUND_SERVICE oom_adj
 *    with 0% active CPU when idle, so Android LMK doesn't kill the WebView overnight).
 * 3) Screen-off TTS reading for Facebook posts and DeepSeek summaries.
 */
public class KeepAliveMediaService extends Service {
    public static final String CHANNEL_MEDIA = "tubebook_media_channel";
    public static final int NOTIF_ID = 7701;

    public static final String ACTION_START_KEEPALIVE = "com.tubebook.ai.ACTION_START_KEEPALIVE";
    public static final String ACTION_UPDATE_STATE = "com.tubebook.ai.ACTION_UPDATE_STATE";
    public static final String ACTION_PLAY_PAUSE = "com.tubebook.ai.ACTION_PLAY_PAUSE";
    public static final String ACTION_REWIND = "com.tubebook.ai.ACTION_REWIND";
    public static final String ACTION_FORWARD = "com.tubebook.ai.ACTION_FORWARD";
    public static final String ACTION_STOP = "com.tubebook.ai.ACTION_STOP";

    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_SUBTITLE = "subtitle";
    public static final String EXTRA_PLAYING = "playing";
    public static final String EXTRA_MODE = "mode"; // "youtube", "tts", "keepalive"

    public interface MediaControlCallback {
        void onMediaPlay();
        void onMediaPause();
        void onMediaPlayPause();
        void onMediaRewind();
        void onMediaForward();
        void onMediaStop();
    }

    private static volatile MediaControlCallback callback;
    private static volatile boolean running = false;

    private MediaSession mediaSession;
    private PowerManager.WakeLock wakeLock;

    private String currentTitle = "TubeBook AI đang giữ phiên chạy nền";
    private String currentSubtitle = "Facebook chống reload qua đêm • YouTube sẵn sàng";
    private boolean isPlaying = false;
    private String currentMode = "keepalive";

    public static void setCallback(MediaControlCallback cb) {
        callback = cb;
    }

    public static boolean isRunning() {
        return running;
    }

    public static void startOrUpdate(Context context, String mode, String title, String subtitle, boolean playing) {
        Intent intent = new Intent(context, KeepAliveMediaService.class);
        intent.setAction(ACTION_UPDATE_STATE);
        intent.putExtra(EXTRA_MODE, mode);
        intent.putExtra(EXTRA_TITLE, title);
        intent.putExtra(EXTRA_SUBTITLE, subtitle);
        intent.putExtra(EXTRA_PLAYING, playing);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent);
            } else {
                context.startService(intent);
            }
        } catch (Throwable ignored) {
        }
    }

    public static void stopService(Context context) {
        try {
            context.stopService(new Intent(context, KeepAliveMediaService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        createNotificationChannel();
        initMediaSession();
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TubeBookAI:MediaWakeLock");
            wakeLock.setReferenceCounted(false);
        }
        startForeground(NOTIF_ID, buildNotification());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getAction() != null) {
            String action = intent.getAction();
            if (ACTION_UPDATE_STATE.equals(action) || ACTION_START_KEEPALIVE.equals(action)) {
                String mode = intent.getStringExtra(EXTRA_MODE);
                String title = intent.getStringExtra(EXTRA_TITLE);
                String subtitle = intent.getStringExtra(EXTRA_SUBTITLE);
                if (mode != null) currentMode = mode;
                if (title != null && !title.isEmpty()) currentTitle = title;
                if (subtitle != null && !subtitle.isEmpty()) currentSubtitle = subtitle;
                isPlaying = intent.getBooleanExtra(EXTRA_PLAYING, false);
                updateWakeLock();
                updateMediaSessionState();
                startForeground(NOTIF_ID, buildNotification());
            } else if (ACTION_PLAY_PAUSE.equals(action)) {
                MediaControlCallback cb = callback;
                if (cb != null) cb.onMediaPlayPause();
            } else if (ACTION_REWIND.equals(action)) {
                MediaControlCallback cb = callback;
                if (cb != null) cb.onMediaRewind();
            } else if (ACTION_FORWARD.equals(action)) {
                MediaControlCallback cb = callback;
                if (cb != null) cb.onMediaForward();
            } else if (ACTION_STOP.equals(action)) {
                MediaControlCallback cb = callback;
                if (cb != null) cb.onMediaStop();
                isPlaying = false;
                updateWakeLock();
                stopForeground(true);
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        return START_STICKY;
    }

    private void updateWakeLock() {
        try {
            if (wakeLock == null) return;
            // Only hold partial wakelock while actively playing audio/TTS to preserve overnight battery!
            if (isPlaying) {
                if (!wakeLock.isHeld()) {
                    wakeLock.acquire(4 * 60 * 60 * 1000L); // max 4h safety cap
                }
            } else {
                if (wakeLock.isHeld()) {
                    wakeLock.release();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private void initMediaSession() {
        mediaSession = new MediaSession(this, "TubeBookAIMediaSession");
        mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                MediaControlCallback cb = callback;
                if (cb != null) cb.onMediaPlay();
            }

            @Override
            public void onPause() {
                MediaControlCallback cb = callback;
                if (cb != null) cb.onMediaPause();
            }

            @Override
            public void onRewind() {
                MediaControlCallback cb = callback;
                if (cb != null) cb.onMediaRewind();
            }

            @Override
            public void onFastForward() {
                MediaControlCallback cb = callback;
                if (cb != null) cb.onMediaForward();
            }

            @Override
            public void onStop() {
                MediaControlCallback cb = callback;
                if (cb != null) cb.onMediaStop();
            }
        });
        mediaSession.setActive(true);
    }

    private void updateMediaSessionState() {
        if (mediaSession == null) return;
        int state = isPlaying ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        long actions = PlaybackState.ACTION_PLAY
                | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_REWIND
                | PlaybackState.ACTION_FAST_FORWARD
                | PlaybackState.ACTION_STOP;
        mediaSession.setPlaybackState(new PlaybackState.Builder()
                .setActions(actions)
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, isPlaying ? 1.0f : 0.0f)
                .build());
        mediaSession.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, currentTitle)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, currentSubtitle)
                .build());
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_MEDIA,
                    "Phát nền & Giữ phiên TubeBook AI",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("Điều khiển phát nền YouTube, đọc bài Facebook và giữ phiên không reload qua đêm");
            channel.setShowBadge(false);
            channel.setSound(null, null);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentPi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        PendingIntent rewindPi = servicePendingIntent(ACTION_REWIND, 1, piFlags);
        PendingIntent playPausePi = servicePendingIntent(ACTION_PLAY_PAUSE, 2, piFlags);
        PendingIntent forwardPi = servicePendingIntent(ACTION_FORWARD, 3, piFlags);
        PendingIntent stopPi = servicePendingIntent(ACTION_STOP, 4, piFlags);

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_MEDIA)
                : new Notification.Builder(this);

        builder.setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(currentTitle)
                .setContentText(currentSubtitle)
                .setContentIntent(contentPi)
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC);

        if ("youtube".equals(currentMode) || "tts".equals(currentMode)) {
            builder.addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_media_rew, "-10s", rewindPi).build());
            builder.addAction(new Notification.Action.Builder(
                    isPlaying ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                    isPlaying ? "Tạm dừng" : "Phát", playPausePi).build());
            builder.addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_media_ff, "+10s", forwardPi).build());
            builder.addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel, "Tắt", stopPi).build());

            if (mediaSession != null) {
                builder.setStyle(new Notification.MediaStyle()
                        .setMediaSession(mediaSession.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
            }
        } else {
            builder.addAction(new Notification.Action.Builder(
                    android.R.drawable.ic_menu_close_clear_cancel, "Tắt chạy nền", stopPi).build());
        }

        return builder.build();
    }

    private PendingIntent servicePendingIntent(String action, int reqCode, int flags) {
        Intent i = new Intent(this, KeepAliveMediaService.class);
        i.setAction(action);
        return PendingIntent.getService(this, reqCode, i, flags);
    }

    @Override
    public void onDestroy() {
        running = false;
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {
        }
        try {
            if (mediaSession != null) {
                mediaSession.setActive(false);
                mediaSession.release();
            }
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
