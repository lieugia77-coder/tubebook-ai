package com.tubebook.ai;

import android.net.Uri;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Network-level ad and tracker blocker used inside WebViewClient.shouldInterceptRequest().
 * Blocks YouTube and Facebook ad/telemetry domains without touching playback, captions, or feeds.
 */
public class AdBlockEngine {
    private static final Set<String> AD_HOSTS = new HashSet<>(Arrays.asList(
            "doubleclick.net",
            "googleads.g.doubleclick.net",
            "pubads.g.doubleclick.net",
            "securepubads.g.doubleclick.net",
            "static.doubleclick.net",
            "m.doubleclick.net",
            "ad.doubleclick.net",
            "googlesyndication.com",
            "pagead2.googlesyndication.com",
            "tpc.googlesyndication.com",
            "googleadservices.com",
            "www.googleadservices.com",
            "adservice.google.com",
            "adservice.google.com.vn",
            "google-analytics.com",
            "www.google-analytics.com",
            "ssl.google-analytics.com",
            "googletagmanager.com",
            "www.googletagmanager.com",
            "s0.2mdn.net",
            "an.facebook.com",
            "pixel.facebook.com",
            "ad.atdmt.com",
            "ads.facebook.com",
            "graph.instagram.com"
    ));

    private final AtomicInteger ytBlockedCount = new AtomicInteger(0);
    private final AtomicInteger fbBlockedCount = new AtomicInteger(0);

    public boolean shouldBlockYouTube(Uri uri) {
        if (uri == null) return false;
        String host = uri.getHost();
        if (host == null) return false;
        host = host.toLowerCase(Locale.US);

        if (isBlockedHost(host)) {
            ytBlockedCount.incrementAndGet();
            return true;
        }

        String path = uri.getPath();
        String query = uri.getQuery();
        if (path != null) {
            String lp = path.toLowerCase(Locale.US);
            // Never block captions, video playback, or core Innertube APIs
            if (lp.contains("/api/timedtext") || lp.contains("/videoplayback")) {
                return false;
            }
            if (lp.startsWith("/pagead/")
                    || lp.startsWith("/ptracking")
                    || lp.startsWith("/api/stats/ads")
                    || lp.startsWith("/get_midroll_info")
                    || lp.contains("/ad_data_204")
                    || lp.contains("doubleclick")) {
                ytBlockedCount.incrementAndGet();
                return true;
            }
        }
        if (query != null) {
            String lq = query.toLowerCase(Locale.US);
            if (lq.contains("adformat=") || lq.contains("ad_type=") || lq.contains("&ctier=l&")) {
                if (path == null || !path.contains("/videoplayback")) {
                    ytBlockedCount.incrementAndGet();
                    return true;
                }
            }
        }
        return false;
    }

    public boolean shouldBlockFacebook(Uri uri) {
        if (uri == null) return false;
        String host = uri.getHost();
        if (host == null) return false;
        host = host.toLowerCase(Locale.US);

        if (isBlockedHost(host)) {
            fbBlockedCount.incrementAndGet();
            return true;
        }

        String path = uri.getPath();
        if (path != null) {
            String lp = path.toLowerCase(Locale.US);
            if (lp.contains("/tr/")
                    || lp.startsWith("/ajax/bz")
                    || lp.contains("/logging_client_events")
                    || lp.contains("/signals/iwl")
                    || lp.contains("/adnw_request")) {
                fbBlockedCount.incrementAndGet();
                return true;
            }
        }
        return false;
    }

    private boolean isBlockedHost(String host) {
        if (AD_HOSTS.contains(host)) return true;
        int dot = host.indexOf('.');
        while (dot != -1) {
            String suffix = host.substring(dot + 1);
            if (AD_HOSTS.contains(suffix)) return true;
            dot = host.indexOf('.', dot + 1);
        }
        return false;
    }

    public WebResourceResponse createEmptyResponse() {
        return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
    }

    public int getYtBlockedCount() {
        return ytBlockedCount.get();
    }

    public int getFbBlockedCount() {
        return fbBlockedCount.get();
    }

    public void addYtDomBlocked(int delta) {
        if (delta > 0) ytBlockedCount.addAndGet(delta);
    }

    public void addFbDomBlocked(int delta) {
        if (delta > 0) fbBlockedCount.addAndGet(delta);
    }
}
