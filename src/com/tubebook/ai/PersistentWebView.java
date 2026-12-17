package com.tubebook.ai;

import android.content.Context;
import android.os.Build;
import android.util.AttributeSet;
import android.view.View;
import android.webkit.WebView;

/**
 * Custom WebView engineered for two critical requirements:
 * 1) YouTube background playback (screen off, minimized app, or switched to Facebook tab):
 *    Overrides onWindowVisibilityChanged so Chromium never pauses HTML5 video decoding or JS timers.
 * 2) Facebook overnight persistence (zero auto-reload):
 *    Sets RENDERER_PRIORITY_IMPORTANT with waivedWhenNotVisible = false (API 26+) so Android's
 *    ActivityManager and LMK do not demote or kill the WebView renderer process in the background.
 */
public class PersistentWebView extends WebView {
    private boolean keepRunningInBackground = true;

    public PersistentWebView(Context context) {
        super(context);
        initPersistence();
    }

    public PersistentWebView(Context context, AttributeSet attrs) {
        super(context, attrs);
        initPersistence();
    }

    public PersistentWebView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        initPersistence();
    }

    private void initPersistence() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                // Critical: waivedWhenNotVisible = false keeps the Chromium renderer process
                // at IMPORTANT priority even when the screen is off overnight!
                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
            } catch (Throwable ignored) {
            }
        }
    }

    public void setKeepRunningInBackground(boolean keepRunning) {
        this.keepRunningInBackground = keepRunning;
    }

    public boolean isKeepRunningInBackground() {
        return this.keepRunningInBackground;
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        if (keepRunningInBackground && visibility != View.VISIBLE) {
            // Keep Chromium thinking the window is still visible so audio/video playback
            // continues with screen off and Facebook does not trigger visibility suspension.
            super.onWindowVisibilityChanged(View.VISIBLE);
        } else {
            super.onWindowVisibilityChanged(visibility);
        }
    }

    @Override
    protected void onVisibilityChanged(View changedView, int visibility) {
        if (keepRunningInBackground && visibility != View.VISIBLE) {
            super.onVisibilityChanged(changedView, View.VISIBLE);
        } else {
            super.onVisibilityChanged(changedView, visibility);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        if (keepRunningInBackground && !hasWindowFocus) {
            // Prevent WebView from dispatching aggressive blur/pause transitions
            super.onWindowFocusChanged(true);
        } else {
            super.onWindowFocusChanged(hasWindowFocus);
        }
    }
}
