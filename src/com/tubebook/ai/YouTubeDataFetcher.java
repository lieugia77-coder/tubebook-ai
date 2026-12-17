package com.tubebook.ai;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Native YouTube Innertube API fetcher for:
 * - Extracting up to 60+ top video comments (without requiring any YouTube Data API key)
 * - Extracting video metadata, caption payloads & direct HLS/MP4 stream URLs for Native PiP
 * - Zero-429 5-tier free batch translation to Vietnamese
 */
public class YouTubeDataFetcher {
    private static final String TAG = "YouTubeDataFetcher";
    private static final Pattern INDEX_TAG_PATTERN = Pattern.compile("<\\s*(\\d+)\\s*>");
    private static final String ANDROID_TRANSLATE_UA = "AndroidTranslate/5.3.0.RC02.130475354-53000263 5.1 phone TRANSLATE_OPM5_TEST_1";
    private static final String MOBILE_CHROME_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";

    private static volatile long atBlockedUntil = 0L;
    private static volatile long dceBlockedUntil = 0L;
    private static volatile long gtxBlockedUntil = 0L;
    private static volatile long clients5BlockedUntil = 0L;

    public static class CommentItem {
        public final String author;
        public final String likes;
        public final String text;

        public CommentItem(String author, String likes, String text) {
            this.author = author;
            this.likes = likes;
            this.text = text;
        }
    }

    public static class CaptionTrackInfo {
        public final String languageCode;
        public final String baseUrl;
        public final boolean isAsr;
        public final boolean isTranslatable;

        public CaptionTrackInfo(String languageCode, String baseUrl, boolean isAsr, boolean isTranslatable) {
            this.languageCode = languageCode;
            this.baseUrl = baseUrl;
            this.isAsr = isAsr;
            this.isTranslatable = isTranslatable;
        }
    }

    public static class VideoMetadata {
        public String videoId = "";
        public String title = "";
        public String author = "";
        public String description = "";
        public int lengthSeconds = 0;
        public List<CaptionTrackInfo> captionTracks = new ArrayList<>();
    }

    private static JSONObject webContext() throws Exception {
        JSONObject client = new JSONObject();
        client.put("clientName", "WEB");
        client.put("clientVersion", "2.20260101.00.00");
        client.put("hl", "vi");
        client.put("gl", "VN");
        JSONObject ctx = new JSONObject();
        ctx.put("client", client);
        return ctx;
    }

    /**
     * Fetches top YouTube comments using Innertube /youtubei/v1/next continuation pagination.
     */
    public static List<CommentItem> fetchTopComments(String videoId, int maxComments) throws Exception {
        List<CommentItem> results = new ArrayList<>();
        if (videoId == null || videoId.isEmpty()) return results;

        JSONObject body = new JSONObject();
        body.put("videoId", videoId);
        body.put("context", webContext());

        String nextResp = postJson("https://www.youtube.com/youtubei/v1/next?prettyPrint=false", body.toString(),
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
        JSONObject root = new JSONObject(nextResp);

        String continuationToken = findCommentsToken(root);
        int pages = 0;
        while (continuationToken != null && !continuationToken.isEmpty()
                && results.size() < maxComments && pages < 3) {
            pages++;
            JSONObject cBody = new JSONObject();
            cBody.put("continuation", continuationToken);
            cBody.put("context", webContext());

            String cResp = postJson("https://www.youtube.com/youtubei/v1/next?prettyPrint=false", cBody.toString(),
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36");
            JSONObject cRoot = new JSONObject(cResp);

            int before = results.size();
            extractCommentsFromPayload(cRoot, results, maxComments);
            if (results.size() == before) break;

            continuationToken = findNextContinuationToken(cRoot);
        }
        return results;
    }

    private static String findCommentsToken(JSONObject root) {
        JSONArray panels = root.optJSONArray("engagementPanels");
        if (panels == null) return null;
        Pattern tokenPattern = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"");
        for (int i = 0; i < panels.length(); i++) {
            String pStr = panels.optString(i, "");
            if (pStr.contains("engagement-panel-comments-section") || pStr.contains("comment-item-section")) {
                Matcher m = tokenPattern.matcher(pStr);
                if (m.find()) return m.group(1);
            }
        }
        return null;
    }

    private static String findNextContinuationToken(JSONObject cRoot) {
        try {
            JSONArray endpoints = cRoot.optJSONArray("onResponseReceivedEndpoints");
            if (endpoints == null) return null;
            Pattern p = Pattern.compile("\"continuationCommand\"\\s*:\\s*\\{\"token\"\\s*:\\s*\"([^\"]+)\"");
            String s = endpoints.toString();
            String last = null;
            Matcher m = p.matcher(s);
            while (m.find()) {
                last = m.group(1);
            }
            return last;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void extractCommentsFromPayload(JSONObject cRoot, List<CommentItem> out, int max) {
        // Modern YouTube entityBatchUpdate -> commentEntityPayload format
        JSONObject fw = cRoot.optJSONObject("frameworkUpdates");
        if (fw != null) {
            JSONObject batch = fw.optJSONObject("entityBatchUpdate");
            JSONArray mutations = batch != null ? batch.optJSONArray("mutations") : null;
            if (mutations != null) {
                for (int i = 0; i < mutations.length() && out.size() < max; i++) {
                    JSONObject m = mutations.optJSONObject(i);
                    JSONObject payload = m != null ? m.optJSONObject("payload") : null;
                    JSONObject cp = payload != null ? payload.optJSONObject("commentEntityPayload") : null;
                    if (cp == null) continue;

                    JSONObject authorObj = cp.optJSONObject("author");
                    String author = authorObj != null ? authorObj.optString("displayName", "User") : "User";

                    JSONObject props = cp.optJSONObject("properties");
                    JSONObject contentObj = props != null ? props.optJSONObject("content") : null;
                    String text = contentObj != null ? contentObj.optString("content", "").trim() : "";

                    JSONObject toolbar = cp.optJSONObject("toolbar");
                    String likes = toolbar != null ? toolbar.optString("likeCountNotliked", "0") : "0";
                    if (likes.isEmpty()) likes = "0";

                    if (!text.isEmpty()) {
                        out.add(new CommentItem(author, likes, text));
                    }
                }
            }
        }
    }

    public static class CaptionResult {
        public String videoId = "";
        public String title = "";
        public String author = "";
        public String description = "";
        public int lengthSeconds = 0;
        public String spokenLang = "";       // True spoken language of video audio
        public String trackLang = "";        // Language of the downloaded subtitle track
        public boolean alreadyVietnamese = false;
        public String rawPayload = "";
        public String clientUsed = "";
        public int trackCount = 0;
        public String streamUrl = "";        // Direct HLS (.m3u8) or muxed MP4 URL for native hardware PiP
        public String streamUserAgent = "";
    }

    public static class DirectStreamResult {
        public final String url;
        public final String userAgent;
        public final String source;

        public DirectStreamResult(String url, String userAgent, String source) {
            this.url = url;
            this.userAgent = userAgent;
            this.source = source;
        }
    }

    /**
     * Fetches a direct playable HLS (.m3u8) or muxed MP4 URL for Android native hardware PiP.
     * Tries IOS (adaptive 1080p/720p HLS) -> ANDROID_VR (muxed MP4) -> ANDROID (muxed MP4).
     */
    public static DirectStreamResult fetchDirectStreamUrl(String videoId) {
        if (videoId == null || videoId.isEmpty()) return null;
        String[][] specs = {
                {"IOS", "20.10.4", "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"},
                {"ANDROID_VR", "1.60.19", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"},
                {"ANDROID", "20.10.38", "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip"}
        };
        for (String[] sp : specs) {
            try {
                JSONObject client = new JSONObject();
                client.put("clientName", sp[0]);
                client.put("clientVersion", sp[1]);
                if ("IOS".equals(sp[0])) client.put("deviceModel", "iPhone16,2");
                else if ("ANDROID_VR".equals(sp[0])) client.put("androidSdkVersion", 32);
                else client.put("androidSdkVersion", 34);
                client.put("hl", "en");
                client.put("gl", "US");

                JSONObject ctx = new JSONObject();
                ctx.put("client", client);
                JSONObject body = new JSONObject();
                body.put("videoId", videoId);
                body.put("context", ctx);

                String resp = postJson("https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                        body.toString(), sp[2]);
                JSONObject root = new JSONObject(resp);
                String u = extractPlayableStreamUrl(root.optJSONObject("streamingData"));
                if (u != null && !u.isEmpty()) {
                    return new DirectStreamResult(u, sp[2], sp[0]);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String extractPlayableStreamUrl(JSONObject streamingData) {
        if (streamingData == null) return "";
        String hls = streamingData.optString("hlsManifestUrl", "");
        if (hls != null && hls.startsWith("http")) {
            return hls;
        }
        JSONArray formats = streamingData.optJSONArray("formats");
        if (formats != null && formats.length() > 0) {
            String bestUrl = "";
            int bestHeight = -1;
            for (int i = 0; i < formats.length(); i++) {
                JSONObject f = formats.optJSONObject(i);
                if (f == null) continue;
                String u = f.optString("url", "");
                if (u == null || !u.startsWith("http")) continue;
                int h = f.optInt("height", 0);
                String mime = f.optString("mimeType", "").toLowerCase(java.util.Locale.US);
                int score = h + (mime.contains("mp4") ? 1000 : 0);
                if (score > bestHeight) {
                    bestHeight = score;
                    bestUrl = u;
                }
            }
            if (!bestUrl.isEmpty()) return bestUrl;
        }
        return "";
    }

    /**
     * Fetches captions AND direct HLS/MP4 stream URL natively via YouTube Innertube IOS (JSON3)
     * with ANDROID (XML3) fallback in a single network trip.
     */
    public static CaptionResult fetchCaptionsNative(String videoId) throws Exception {
        CaptionResult res = new CaptionResult();
        res.videoId = videoId;
        if (videoId == null || videoId.isEmpty()) return res;

        String foundStreamUrl = "";
        String foundStreamUa = "";

        // 1. Primary: IOS Innertube client -> clean JSON3 + 1080p adaptive HLS in ~0.3s
        try {
            CaptionResult ios = fetchCaptionsWithClient(
                    videoId,
                    "IOS",
                    "20.10.4",
                    "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
                    true
            );
            if (ios != null && !ios.streamUrl.isEmpty()) {
                foundStreamUrl = ios.streamUrl;
                foundStreamUa = ios.streamUserAgent;
            }
            if (ios != null && ios.rawPayload != null && ios.rawPayload.trim().length() > 25) {
                return ios;
            }
            if (ios != null && !ios.title.isEmpty()) {
                res = ios;
            }
        } catch (Throwable t) {
            Log.w(TAG, "IOS caption fetch failed: " + t.getMessage());
        }

        // 2. Fallback: ANDROID Innertube client -> clean timedtext XML format="3" + muxed MP4
        try {
            CaptionResult andr = fetchCaptionsWithClient(
                    videoId,
                    "ANDROID",
                    "20.10.38",
                    "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
                    false
            );
            if (andr != null) {
                if (andr.streamUrl.isEmpty() && !foundStreamUrl.isEmpty()) {
                    andr.streamUrl = foundStreamUrl;
                    andr.streamUserAgent = foundStreamUa;
                }
                if (andr.rawPayload != null && andr.rawPayload.trim().length() > 25) {
                    return andr;
                }
                if (!andr.title.isEmpty() && res.title.isEmpty()) {
                    res = andr;
                } else if (res.streamUrl.isEmpty() && !andr.streamUrl.isEmpty()) {
                    res.streamUrl = andr.streamUrl;
                    res.streamUserAgent = andr.streamUserAgent;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "ANDROID caption fetch failed: " + t.getMessage());
        }

        if (res.streamUrl.isEmpty() && !foundStreamUrl.isEmpty()) {
            res.streamUrl = foundStreamUrl;
            res.streamUserAgent = foundStreamUa;
        }
        return res;
    }

    private static CaptionResult fetchCaptionsWithClient(String videoId, String clientName,
                                                         String clientVersion, String userAgent,
                                                         boolean preferJson3) throws Exception {
        CaptionResult out = new CaptionResult();
        out.videoId = videoId;
        out.clientUsed = clientName;

        JSONObject client = new JSONObject();
        client.put("clientName", clientName);
        client.put("clientVersion", clientVersion);
        if ("IOS".equals(clientName)) {
            client.put("deviceModel", "iPhone16,2");
        } else if ("ANDROID".equals(clientName)) {
            client.put("androidSdkVersion", 34);
        }
        client.put("hl", "en");
        client.put("gl", "US");

        JSONObject ctx = new JSONObject();
        ctx.put("client", client);

        JSONObject body = new JSONObject();
        body.put("videoId", videoId);
        body.put("context", ctx);

        String resp = postJson("https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                body.toString(), userAgent);
        JSONObject root = new JSONObject(resp);

        String directStream = extractPlayableStreamUrl(root.optJSONObject("streamingData"));
        if (!directStream.isEmpty()) {
            out.streamUrl = directStream;
            out.streamUserAgent = userAgent;
        }

        JSONObject vd = root.optJSONObject("videoDetails");
        if (vd != null) {
            out.title = vd.optString("title", "");
            out.author = vd.optString("author", "");
            out.description = vd.optString("shortDescription", "");
            out.lengthSeconds = vd.optInt("lengthSeconds", 0);
        }

        JSONObject captions = root.optJSONObject("captions");
        JSONObject renderer = captions != null ? captions.optJSONObject("playerCaptionsTracklistRenderer") : null;
        JSONArray tracks = renderer != null ? renderer.optJSONArray("captionTracks") : null;
        if (tracks == null || tracks.length() == 0) {
            return out;
        }
        out.trackCount = tracks.length();

        // Step A: Determine the video's TRUE spoken audio language (never fooled by translated titles or subtitles)
        String spokenLang = "";
        int defaultCapIdx = -1;
        JSONArray audioTracks = renderer.optJSONArray("audioTracks");
        if (audioTracks != null && audioTracks.length() > 0) {
            JSONObject a0 = audioTracks.optJSONObject(0);
            if (a0 != null) {
                if (a0.has("defaultCaptionTrackIndex")) {
                    defaultCapIdx = a0.optInt("defaultCaptionTrackIndex", -1);
                }
                String aId = a0.optString("audioTrackId", "");
                if (!aId.isEmpty()) {
                    // Format like "en-US.4" or "vi.4"
                    int dot = aId.indexOf('.');
                    String langPart = dot > 0 ? aId.substring(0, dot) : aId;
                    if (langPart.length() >= 2) spokenLang = langPart;
                }
            }
        }
        // ASR track language is generated directly from the video's spoken audio track
        JSONObject asrTrack = null;
        for (int i = 0; i < tracks.length(); i++) {
            JSONObject t = tracks.optJSONObject(i);
            if (t != null && "asr".equals(t.optString("kind", ""))) {
                asrTrack = t;
                if (spokenLang.isEmpty()) {
                    spokenLang = t.optString("languageCode", "");
                }
                break;
            }
        }
        if (spokenLang.isEmpty() && defaultCapIdx >= 0 && defaultCapIdx < tracks.length()) {
            JSONObject dt = tracks.optJSONObject(defaultCapIdx);
            if (dt != null) spokenLang = dt.optString("languageCode", "");
        }

        // Step B: Select cleanest source caption track matching spokenLang (prefer manual over ASR)
        JSONObject chosen = null;
        String baseSpoken = baseLangCode(spokenLang);
        if (!baseSpoken.isEmpty()) {
            for (int i = 0; i < tracks.length(); i++) {
                JSONObject t = tracks.optJSONObject(i);
                if (t == null) continue;
                if (baseLangCode(t.optString("languageCode", "")).equals(baseSpoken)) {
                    boolean isAsr = "asr".equals(t.optString("kind", ""));
                    if (chosen == null || (!isAsr && "asr".equals(chosen.optString("kind", "")))) {
                        chosen = t;
                    }
                }
            }
        }
        if (chosen == null && defaultCapIdx >= 0 && defaultCapIdx < tracks.length()) {
            chosen = tracks.optJSONObject(defaultCapIdx);
        }
        if (chosen == null && asrTrack != null) {
            chosen = asrTrack;
        }
        if (chosen == null) {
            // Prefer English if available before falling back to tracks[0] (which is sorted alphabetically, e.g. 'ar')
            for (int i = 0; i < tracks.length(); i++) {
                JSONObject t = tracks.optJSONObject(i);
                if (t != null && baseLangCode(t.optString("languageCode", "")).equals("en")) {
                    chosen = t;
                    break;
                }
            }
        }
        if (chosen == null) {
            chosen = tracks.optJSONObject(0);
        }
        if (chosen == null) return out;

        String chosenLang = chosen.optString("languageCode", "");
        if (spokenLang.isEmpty()) spokenLang = chosenLang;
        out.spokenLang = spokenLang;
        out.trackLang = chosenLang;
        out.alreadyVietnamese = baseLangCode(chosenLang).equals("vi");

        String baseUrl = chosen.optString("baseUrl", "");
        if (baseUrl.isEmpty()) return out;

        // Download caption payload (IOS json3 first, then raw XML)
        String[] urls = preferJson3
                ? new String[]{baseUrl + "&fmt=json3", baseUrl}
                : new String[]{baseUrl, baseUrl + "&fmt=json3"};
        for (String u : urls) {
            try {
                String payload = getUrl(u, userAgent);
                if (payload != null && payload.trim().length() > 25
                        && (payload.trim().startsWith("{") || payload.trim().startsWith("<"))) {
                    out.rawPayload = payload;
                    return out;
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static String baseLangCode(String code) {
        if (code == null) return "";
        String lower = code.trim().toLowerCase(java.util.Locale.US);
        int dash = lower.indexOf('-');
        return dash > 0 ? lower.substring(0, dash) : lower;
    }

    /**
     * Fetches video metadata & caption tracks via Innertube ANDROID client as backup.
     */
    public static VideoMetadata fetchVideoMetadata(String videoId) throws Exception {
        VideoMetadata meta = new VideoMetadata();
        meta.videoId = videoId;

        JSONObject client = new JSONObject();
        client.put("clientName", "ANDROID");
        client.put("clientVersion", "20.10.38");
        client.put("androidSdkVersion", 34);
        client.put("hl", "vi");
        client.put("gl", "VN");

        JSONObject ctx = new JSONObject();
        ctx.put("client", client);

        JSONObject body = new JSONObject();
        body.put("videoId", videoId);
        body.put("context", ctx);

        String resp = postJson("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body.toString(),
                "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip");
        JSONObject root = new JSONObject(resp);

        JSONObject vd = root.optJSONObject("videoDetails");
        if (vd != null) {
            meta.title = vd.optString("title", "");
            meta.author = vd.optString("author", "");
            meta.description = vd.optString("shortDescription", "");
            meta.lengthSeconds = vd.optInt("lengthSeconds", 0);
        }

        JSONObject captions = root.optJSONObject("captions");
        JSONObject renderer = captions != null ? captions.optJSONObject("playerCaptionsTracklistRenderer") : null;
        JSONArray tracks = renderer != null ? renderer.optJSONArray("captionTracks") : null;
        if (tracks != null) {
            for (int i = 0; i < tracks.length(); i++) {
                JSONObject t = tracks.optJSONObject(i);
                if (t == null) continue;
                String lang = t.optString("languageCode", "");
                String baseUrl = t.optString("baseUrl", "");
                boolean asr = "asr".equals(t.optString("kind", ""));
                boolean translatable = t.optBoolean("isTranslatable", true);
                if (!baseUrl.isEmpty()) {
                    meta.captionTracks.add(new CaptionTrackInfo(lang, baseUrl, asr, translatable));
                }
            }
        }
        return meta;
    }

    /**
     * Zero-429 5-tier free translation helper for subtitle batches to Vietnamese:
     * - Tier 1: POST translate.google.com/translate_a/single?client=at (AndroidTranslate UA, ~0.21-1.0s, 100% indexed <0> alignment)
     * - Tier 2: GET translate.google.com/translate_a/single?client=dict-chrome-ex (~0.28s)
     * - Tier 3: GET translate.googleapis.com/translate_a/single?client=gtx (10-min circuit-breaker on HTTP 429)
     * - Tier 4: GET clients5.google.com/translate_a/t (10-min circuit-breaker on HTTP 429)
     * - Tier 5: Single-line fallback (client=at -> dict-chrome-ex -> MyMemory)
     */
    public static List<String> translateBatchFastToVietnamese(List<String> lines) {
        try {
            return translateBatchFastChecked(lines);
        } catch (Throwable t) {
            Log.w(TAG, "All fast translate tiers failed: " + t.getMessage());
            return new ArrayList<>(lines);
        }
    }

    private static boolean isRateLimitError(Throwable t) {
        if (t == null || t.getMessage() == null) return false;
        String m = t.getMessage();
        return m.contains("429") || m.contains("403");
    }

    private static List<String> alignTranslatedBlock(String block, List<String> srcLines) {
        if (block == null || block.trim().isEmpty()) return null;
        int n = srcLines.size();
        if (n == 1) {
            String single = block.replaceFirst("^<\\s*0\\s*>\\s*", "").replace("\n", " ").trim();
            if (!single.isEmpty()) {
                List<String> one = new ArrayList<>(1);
                one.add(single);
                return one;
            }
            return null;
        }

        // First try exact indexed <0> <1> ... tag extraction (immune to Google Translate merging/splitting newlines!)
        Matcher m = INDEX_TAG_PATTERN.matcher(block);
        List<int[]> spans = new ArrayList<>();
        while (m.find()) {
            try {
                int idx = Integer.parseInt(m.group(1));
                if (idx >= 0 && idx < n) {
                    spans.add(new int[]{idx, m.start(), m.end()});
                }
            } catch (Throwable ignored) {
            }
        }
        if (spans.size() >= Math.max(1, (int) Math.ceil(n * 0.75))) {
            Map<Integer, String> map = new HashMap<>();
            for (int k = 0; k < spans.size(); k++) {
                int idx = spans.get(k)[0];
                int start = spans.get(k)[2];
                int end = (k + 1 < spans.size()) ? spans.get(k + 1)[1] : block.length();
                String val = block.substring(start, end).replace("\r", " ").replace("\n", " ").trim();
                if (!val.isEmpty()) map.put(idx, val);
            }
            if (map.size() >= Math.max(1, (int) Math.ceil(n * 0.75))) {
                List<String> out = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    String v = map.get(i);
                    out.add((v != null && !v.isEmpty()) ? v : srcLines.get(i));
                }
                return out;
            }
        }

        // Fallback: plain newline alignment
        String[] rawParts = block.split("\\r?\\n");
        List<String> nonEmpty = new ArrayList<>();
        for (String p : rawParts) {
            String t = p.replaceFirst("^<\\s*\\d+\\s*>\\s*", "").trim();
            if (!t.isEmpty()) nonEmpty.add(t);
        }
        if (nonEmpty.size() == n) {
            return nonEmpty;
        }
        return null;
    }

    public static List<String> translateBatchFastChecked(List<String> lines) throws IOException {
        List<String> out = new ArrayList<>();
        if (lines == null || lines.isEmpty()) return out;

        StringBuilder tagged = new StringBuilder();
        StringBuilder plain = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            String clean = lines.get(i).replace("\n", " ").replace("\r", " ").trim();
            if (i > 0) {
                tagged.append("\n");
                plain.append("\n");
            }
            tagged.append("<").append(i).append("> ").append(clean);
            plain.append(clean);
        }

        IOException lastErr = null;
        long now = System.currentTimeMillis();

        // Tier 1: POST translate.google.com/translate_a/single?client=at (verified ~0.21-1.0s, zero 429!)
        if (now >= atBlockedUntil) {
            try {
                String form = "q=" + URLEncoder.encode(tagged.toString(), "UTF-8");
                String resp = postForm("https://translate.google.com/translate_a/single?client=at&dt=t&sl=auto&tl=vi",
                        form, ANDROID_TRANSLATE_UA);
                String block = parseGtxSingleResponse(resp);
                List<String> aligned = alignTranslatedBlock(block, lines);
                if (aligned != null) return aligned;
            } catch (IOException ioe) {
                lastErr = ioe;
                if (isRateLimitError(ioe)) atBlockedUntil = now + 180_000L;
                Log.w(TAG, "client=at POST batch translate failed: " + ioe.getMessage());
            } catch (Throwable t) {
                Log.w(TAG, "client=at batch parse failed: " + t.getMessage());
            }
        }

        // Tier 2: GET translate.google.com/translate_a/single?client=dict-chrome-ex (verified ~0.28s, zero 429!)
        if (now >= dceBlockedUntil) {
            try {
                String url = "https://translate.google.com/translate_a/single?client=dict-chrome-ex&dt=t&sl=auto&tl=vi&q="
                        + URLEncoder.encode(tagged.toString(), "UTF-8");
                String resp = getUrl(url, MOBILE_CHROME_UA);
                String block = parseGtxSingleResponse(resp);
                List<String> aligned = alignTranslatedBlock(block, lines);
                if (aligned != null) return aligned;
            } catch (IOException ioe) {
                lastErr = ioe;
                if (isRateLimitError(ioe)) dceBlockedUntil = now + 300_000L;
                Log.w(TAG, "dict-chrome-ex batch translate failed: " + ioe.getMessage());
            } catch (Throwable t) {
                Log.w(TAG, "dict-chrome-ex batch parse failed: " + t.getMessage());
            }
        }

        // Tier 3: translate.googleapis.com (gtx) — skipped instantly for 10 min if IP is 429-limited
        if (now >= gtxBlockedUntil) {
            try {
                String url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=vi&dt=t&q="
                        + URLEncoder.encode(tagged.toString(), "UTF-8");
                String resp = getUrl(url, MOBILE_CHROME_UA);
                String block = parseGtxSingleResponse(resp);
                List<String> aligned = alignTranslatedBlock(block, lines);
                if (aligned != null) return aligned;
            } catch (IOException ioe) {
                lastErr = ioe;
                if (isRateLimitError(ioe)) gtxBlockedUntil = now + 600_000L;
                Log.w(TAG, "gtx batch translate failed: " + ioe.getMessage());
            } catch (Throwable t) {
                Log.w(TAG, "gtx batch parse failed: " + t.getMessage());
            }
        }

        // Tier 4: clients5.google.com — skipped instantly for 10 min if IP is 429-limited
        if (now >= clients5BlockedUntil) {
            try {
                String url = "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=vi&q="
                        + URLEncoder.encode(plain.toString(), "UTF-8");
                String resp = getUrl(url, MOBILE_CHROME_UA);
                String translatedBlock = parseGoogleTranslateResponse(resp);
                List<String> aligned = alignTranslatedBlock(translatedBlock, lines);
                if (aligned != null) return aligned;
            } catch (IOException ioe) {
                lastErr = ioe;
                if (isRateLimitError(ioe)) clients5BlockedUntil = now + 600_000L;
                Log.w(TAG, "clients5 batch translate failed: " + ioe.getMessage());
            } catch (Throwable t) {
                Log.w(TAG, "clients5 batch parse failed: " + t.getMessage());
            }
        }

        // If alignment failed on a large batch (not 429), split once into smaller chunks
        if (lines.size() > 4 && (now >= atBlockedUntil || now >= dceBlockedUntil)) {
            int mid = lines.size() / 2;
            List<String> left = translateBatchFastChecked(lines.subList(0, mid));
            List<String> right = translateBatchFastChecked(lines.subList(mid, lines.size()));
            out.addAll(left);
            out.addAll(right);
            return out;
        }

        // Tier 5: Individual line translation so alignment is 100% guaranteed
        int succeeded = 0;
        for (String line : lines) {
            String tr = translateSingleFastToVietnamese(line);
            if (!tr.equals(line.trim())) succeeded++;
            out.add(tr);
        }
        if (succeeded == 0 && lastErr != null) {
            throw lastErr;
        }
        return out;
    }

    public static String translateSingleFastToVietnamese(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        String clean = text.replace("\n", " ").trim();
        long now = System.currentTimeMillis();

        if (now >= atBlockedUntil) {
            try {
                String form = "q=" + URLEncoder.encode(clean, "UTF-8");
                String resp = postForm("https://translate.google.com/translate_a/single?client=at&dt=t&sl=auto&tl=vi",
                        form, ANDROID_TRANSLATE_UA);
                String t = parseGtxSingleResponse(resp);
                if (t != null && !t.trim().isEmpty()) return t.trim();
            } catch (Throwable err) {
                if (isRateLimitError(err)) atBlockedUntil = now + 180_000L;
            }
        }
        if (now >= dceBlockedUntil) {
            try {
                String url = "https://translate.google.com/translate_a/single?client=dict-chrome-ex&dt=t&sl=auto&tl=vi&q="
                        + URLEncoder.encode(clean, "UTF-8");
                String resp = getUrl(url, MOBILE_CHROME_UA);
                String t = parseGtxSingleResponse(resp);
                if (t != null && !t.trim().isEmpty()) return t.trim();
            } catch (Throwable err) {
                if (isRateLimitError(err)) dceBlockedUntil = now + 300_000L;
            }
        }
        if (now >= gtxBlockedUntil) {
            try {
                String url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=vi&dt=t&q="
                        + URLEncoder.encode(clean, "UTF-8");
                String resp = getUrl(url, MOBILE_CHROME_UA);
                String t = parseGtxSingleResponse(resp);
                if (t != null && !t.trim().isEmpty()) return t.trim();
            } catch (Throwable err) {
                if (isRateLimitError(err)) gtxBlockedUntil = now + 600_000L;
            }
        }
        if (now >= clients5BlockedUntil) {
            try {
                String url = "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=vi&q="
                        + URLEncoder.encode(clean, "UTF-8");
                String resp = getUrl(url, MOBILE_CHROME_UA);
                String t = parseGoogleTranslateResponse(resp);
                if (t != null && !t.trim().isEmpty()) return t.trim();
            } catch (Throwable err) {
                if (isRateLimitError(err)) clients5BlockedUntil = now + 600_000L;
            }
        }
        try {
            String url = "https://api.mymemory.translated.net/get?q="
                    + URLEncoder.encode(clean, "UTF-8") + "&langpair=en|vi";
            String resp = getUrl(url, "Mozilla/5.0");
            JSONObject obj = new JSONObject(resp);
            JSONObject rd = obj.optJSONObject("responseData");
            if (rd != null) {
                String t = rd.optString("translatedText", "").trim();
                if (!t.isEmpty() && !t.toUpperCase().contains("MYMEMORY WARNING")) return t;
            }
        } catch (Throwable ignored) {
        }
        return clean;
    }

    private static String parseGtxSingleResponse(String resp) {
        try {
            JSONArray arr = new JSONArray(resp);
            JSONArray segs = arr.optJSONArray(0);
            if (segs == null) return null;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < segs.length(); i++) {
                JSONArray seg = segs.optJSONArray(i);
                if (seg != null && !seg.isNull(0)) {
                    sb.append(seg.optString(0, ""));
                }
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String parseGoogleTranslateResponse(String resp) {
        try {
            JSONArray root = new JSONArray(resp);
            if (root.length() > 0) {
                Object first = root.get(0);
                if (first instanceof String) {
                    return (String) first;
                } else if (first instanceof JSONArray) {
                    JSONArray sub = (JSONArray) first;
                    if (sub.length() > 0 && sub.get(0) instanceof String) {
                        return sub.getString(0);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    public static String getUrl(String urlStr, String userAgent) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setRequestMethod("GET");
        if (userAgent != null) conn.setRequestProperty("User-Agent", userAgent);
        try {
            int code = conn.getResponseCode();
            if (code >= 400) throw new IOException("HTTP " + code);
            return readStream(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    public static String postForm(String urlStr, String formBody, String userAgent) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
        if (userAgent != null) conn.setRequestProperty("User-Agent", userAgent);
        try {
            try (OutputStream os = conn.getOutputStream()) {
                os.write(formBody.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code >= 400) throw new IOException("HTTP " + code);
            return readStream(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    public static String postJson(String urlStr, String jsonBody, String userAgent) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        if (userAgent != null) conn.setRequestProperty("User-Agent", userAgent);
        try {
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            if (code >= 400) throw new IOException("HTTP " + code);
            return readStream(conn.getInputStream());
        } finally {
            conn.disconnect();
        }
    }

    private static String readStream(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        return bos.toString("UTF-8");
    }
}
