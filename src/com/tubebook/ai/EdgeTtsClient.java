package com.tubebook.ai;

import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Pure Java Microsoft Edge Neural TTS WebSocket client implementing the current
 * Sec-MS-GEC v2 DRM token algorithm (CS64 + adjusted SHA-256) with automatic
 * HTTP Date clock-skew recovery, plus a Google Translate TTS HTTP fallback.
 */
public class EdgeTtsClient {
    private static final String TAG = "EdgeTtsClient";

    private static final String HOST = "speech.platform.bing.com";
    private static final int PORT = 443;
    private static final String TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4";
    private static final String CHROMIUM_FULL_VERSION = "143.0.3650.75";
    private static final String CHROMIUM_MAJOR_VERSION = "143";
    private static final String SEC_MS_GEC_VERSION = "2-" + CHROMIUM_FULL_VERSION;
    private static final double WIN_EPOCH = 11644473600.0;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static volatile double clockSkewSeconds = 0.0;

    // --- Sec-MS-GEC v2 cryptographic constants (from upstream edge-tts drm.py) ---
    private static final int[] SHA256_INITIAL = {
            0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A,
            0x510E527F, 0x9B05688C, 0x1F83D9AB, 0x5BE0CD19
    };
    private static final int[] SHA256_STATE = {
            0xFD9FBEA2, 0x91243CE7, 0xBE499094, 0xCD2E1E0A,
            0x6C006F49, 0x04BD35AB, 0xFEB0A7E4, 0x03EFFBD2
    };
    private static final int[] SHA256_SCHEDULE = {
            0xEB24BF9E, 0x1558691F, 0xA0C09EE2, 0x0CFA32BA,
            0xA622EE8C, 0xD1DD9491, 0xC0DD25A0, 0xF9E70AB6,
            0xF0C31573, 0x7058CE4E, 0x7188E606, 0x00E5AB33,
            0xD258B060, 0x72766564
    };
    private static final int[] SHA256_ROUND_CONSTANTS = {
            0x428A2F98, 0x71374491, 0xB5C0FBCF, 0xE9B5DBA5, 0x3956C25B, 0x59F111F1, 0x923F82A4, 0xAB1C5ED5,
            0xD807AA98, 0x12835B01, 0x243185BE, 0x550C7DC3, 0x72BE5D74, 0x80DEB1FE, 0x9BDC06A7, 0xC19BF174,
            0xE49B69C1, 0xEFBE4786, 0x0FC19DC6, 0x240CA1CC, 0x2DE92C6F, 0x4A7484AA, 0x5CB0A9DC, 0x76F988DA,
            0x983E5152, 0xA831C66D, 0xB00327C8, 0xBF597FC7, 0xC6E00BF3, 0xD5A79147, 0x06CA6351, 0x14292967,
            0x27B70A85, 0x2E1B2138, 0x4D2C6DFC, 0x53380D13, 0x650A7354, 0x766A0ABB, 0x81C2C92E, 0x92722C85,
            0xA2BFE8A1, 0xA81A664B, 0xC24B8B70, 0xC76C51A3, 0xD192E819, 0xD6990624, 0xF40E3585, 0x106AA070,
            0x19A4C116, 0x1E376C08, 0x2748774C, 0x34B0BCB5, 0x391C0CB3, 0x4ED8AA4A, 0x5B9CCA4F, 0x682E6FF3,
            0x748F82EE, 0x78A5636F, 0x84C87814, 0x8CC70208, 0x90BEFFFA, 0xA4506CEB, 0xBEF9A3F7, 0xC67178F2
    };
    private static final int SHA256_ADJUSTMENT = 0xC9DC06A7;
    private static final int SHA256_SIGMA0_ADJ = 0x059C0B80;
    private static final int SHA256_SIGMA1_ADJ = 0x000B92C0;

    private static final int[][] CS64_COEFFS = {
            {0xE82E91B1, 0xB32700D0}, {0x44DE24C6, 0x88DFF51D},
            {0x3BEB65BC, 0x29514038}, {0xC89C5933, 0xB328CBDF},
            {0x8D1EC211, 0xD405B4D5}, {0x314EF5D5, 0x26E55F3C},
            {0xE92491B1, 0x607801C6}, {0xF0A5B9D5, 0x82B2C1FB},
            {0x06064CF3, 0xFA51A3DA}, {0xDA79FA60, 0x207CC464},
            {0xBED20560, 0x3C3C74F3}, {0x89F9C9F8, 0xD2D14B61},
            {0x35FA38C6, 0xBB04A2C1}, {0xCB49E3C6, 0xC5626167}
    };
    private static final int CS64_FACTOR = 0x82893933;
    private static final int CS64_ADJ0 = 0xF2F90B1A;
    private static final int CS64_ADJ1 = 0x0B1A0000;

    public static String generateSecMsGecV2(double unixSeconds) {
        double ticks = unixSeconds + WIN_EPOCH;
        ticks -= (ticks % 300.0);
        ticks *= 1e7;
        String input = String.format(Locale.US, "%.0f%s", ticks, TRUSTED_CLIENT_TOKEN);
        byte[] data = input.getBytes(StandardCharsets.US_ASCII);
        byte[] sha256 = customSha256Digest(data);
        int[] cs64 = cs64Digest(data, sha256);

        byte[] csBytes = new byte[8];
        putIntLE(csBytes, 0, cs64[0]);
        putIntLE(csBytes, 4, cs64[1]);
        return bytesToHexUpper(csBytes) + "-" + bytesToHexUpper(sha256);
    }

    public static String generateSecMsGecV2Now() {
        double now = (System.currentTimeMillis() / 1000.0) + clockSkewSeconds;
        return generateSecMsGecV2(now);
    }

    private static int rol16(int v) {
        return Integer.rotateLeft(v, 16);
    }

    private static int sigma0(int v) {
        return Integer.rotateRight(v, 7) ^ Integer.rotateRight(v, 18) ^ (v >>> 3);
    }

    private static int sigma1(int v) {
        return Integer.rotateRight(v, 17) ^ Integer.rotateRight(v, 19) ^ (v >>> 10);
    }

    private static void expandSchedule(int[] w, int firstWord) {
        for (int i = firstWord; i < 64; i++) {
            w[i] = sigma1(w[i - 2]) + w[i - 7] + sigma0(w[i - 15]) + w[i - 16];
        }
    }

    private static int[] sha256Rounds(int[] state, int[] w, int firstRound) {
        int a = state[0], b = state[1], c = state[2], d = state[3];
        int e = state[4], f = state[5], g = state[6], h = state[7];
        for (int i = firstRound; i < 64; i++) {
            int k = (firstRound == 14 && i == 14) ? SHA256_ADJUSTMENT : SHA256_ROUND_CONSTANTS[i];
            int s1 = Integer.rotateRight(e, 6) ^ Integer.rotateRight(e, 11) ^ Integer.rotateRight(e, 25);
            int ch = g ^ (e & (f ^ g));
            int t1 = h + s1 + ch + k + w[i];
            int s0 = Integer.rotateRight(a, 2) ^ Integer.rotateRight(a, 13) ^ Integer.rotateRight(a, 22);
            int maj = (a & b) | (c & (a | b));
            int t2 = s0 + maj;
            h = g;
            g = f;
            f = e;
            e = d + t1;
            d = c;
            c = b;
            b = a;
            a = t1 + t2;
        }
        return new int[]{a, b, c, d, e, f, g, h};
    }

    private static byte[] customSha256Digest(byte[] data) {
        int[] words = new int[64];
        words[14] = ((data[0] & 0xFF) << 16) | ((data[1] & 0xFF) << 8) | (data[2] & 0xFF);
        words[15] = ((data[3] & 0xFF) << 24) | ((data[4] & 0xFF) << 16)
                | ((data[5] & 0xFF) << 8) | (data[6] & 0xFF);
        for (int i = 16; i < 30; i++) {
            int val = SHA256_SCHEDULE[i - 16];
            if (i - 2 >= 14) {
                int s1 = sigma1(words[i - 2]);
                val += (i == 16) ? (s1 ^ SHA256_SIGMA1_ADJ) : s1;
            }
            if (i - 7 >= 14) {
                val += words[i - 7];
            }
            if (i - 15 >= 14) {
                int s0 = sigma0(words[i - 15]);
                val += (i == 29) ? (s0 ^ SHA256_SIGMA0_ADJ) : s0;
            }
            words[i] = val;
        }
        words[30] = sigma1(words[28]) + words[23] + sigma0(words[15]) + words[14]
                + SHA256_ADJUSTMENT - SHA256_ROUND_CONSTANTS[14];
        expandSchedule(words, 31);
        int[] working = sha256Rounds(SHA256_STATE, words, 14);
        int[] state = new int[8];
        for (int i = 0; i < 8; i++) {
            state[i] = SHA256_INITIAL[i] + working[i];
        }

        int totalLen = 57 + data.length;
        int tailLen = data.length - 7;
        int padZeros = Math.floorMod(55 - totalLen, 64);
        byte[] padded = new byte[tailLen + 1 + padZeros + 8];
        System.arraycopy(data, 7, padded, 0, tailLen);
        padded[tailLen] = (byte) 0x80;
        long bitLen = totalLen * 8L;
        int bitPos = padded.length - 8;
        for (int i = 7; i >= 0; i--) {
            padded[bitPos + i] = (byte) (bitLen & 0xFF);
            bitLen >>>= 8;
        }

        int[] blockWords = new int[64];
        for (int offset = 0; offset < padded.length; offset += 64) {
            for (int i = 0; i < 16; i++) {
                int p = offset + i * 4;
                blockWords[i] = ((padded[p] & 0xFF) << 24)
                        | ((padded[p + 1] & 0xFF) << 16)
                        | ((padded[p + 2] & 0xFF) << 8)
                        | (padded[p + 3] & 0xFF);
            }
            expandSchedule(blockWords, 16);
            int[] wk = sha256Rounds(state, blockWords, 0);
            for (int i = 0; i < 8; i++) {
                state[i] += wk[i];
            }
        }

        byte[] out = new byte[32];
        for (int i = 0; i < 8; i++) {
            out[i * 4] = (byte) (state[i] >>> 24);
            out[i * 4 + 1] = (byte) (state[i] >>> 16);
            out[i * 4 + 2] = (byte) (state[i] >>> 8);
            out[i * 4 + 3] = (byte) state[i];
        }
        return out;
    }

    private static int[] cs64Digest(byte[] data, byte[] digest) {
        int keyA = getIntLE(digest, 0) | 1;
        int keyB = getIntLE(digest, 4) | 1;
        int factor0 = keyA * CS64_FACTOR;
        int factor1 = keyB * CS64_FACTOR;

        // Prepend 0x00 to data, pad to multiple of 4 bytes, unpack LE ints, pad to even count
        int rawLen = 1 + data.length;
        int pad = (4 - (rawLen % 4)) % 4;
        byte[] prefixed = new byte[rawLen + pad];
        System.arraycopy(data, 0, prefixed, 1, data.length);
        int wordCount = prefixed.length / 4;
        if (wordCount % 2 != 0) wordCount++;

        int totalTerms = CS64_COEFFS.length + wordCount;
        int[] terms = new int[totalTerms];
        int[] offsets = new int[totalTerms];
        for (int i = 0; i < CS64_COEFFS.length; i++) {
            terms[i] = CS64_COEFFS[i][0] * ((i % 2 == 0) ? factor0 : factor1);
            offsets[i] = CS64_COEFFS[i][1];
        }

        for (int i = 0; i < wordCount; i++) {
            int word = (i * 4 < prefixed.length) ? getIntLE(prefixed, i * 4) : 0;
            int term = word * ((i % 2 == 0) ? keyA : keyB);
            int offset = rol16(word) * ((i % 2 == 0) ? 0xEF0569FB : 0xC31713DB);
            if (i == 0) {
                term += CS64_ADJ0 * factor0;
                offset += CS64_ADJ1;
            }
            terms[CS64_COEFFS.length + i] = term;
            offsets[CS64_COEFFS.length + i] = offset;
        }

        int swapAcc = 0, swapLast = 0, state = 0, acc = 0;
        for (int i = 0; i < totalTerms; i += 2) {
            int x = terms[i];
            int y = terms[i + 1];

            int t = rol16(offsets[i] + x);
            int q = t * 0x76F50F34;
            swapAcc += (rol16(q) * 0xC3EFEA97) + q;

            t = rol16(offsets[i + 1] + y);
            q = t * 0x1881CE3C;
            swapLast = (rol16(q) * 0x35BD1EC9) + q;
            swapAcc += swapLast;

            state = state * keyA + x;
            state = rol16(state) * 0xCF98B111;
            state = rol16(state) * 0x87085B9F;
            state = rol16(state) * 0x12CEB96D;
            state = rol16(state) * 0x257E1D83;
            acc += state;

            t = state * keyB + y;
            t = rol16(t) * 0xA27416F5;
            t = rol16(t) * 0xD38396FF;
            state = rol16(rol16(t) * 0x7C932B89) * 0xBFA49F69;
            acc += state;
        }
        return new int[]{swapLast ^ state, swapAcc ^ acc};
    }

    /**
     * Synthesizes Vietnamese speech MP3 audio using Microsoft Edge Neural TTS (HoaiMy / NamMinh).
     * Automatically retries once if Microsoft returns 403 with clock skew in Date header.
     */
    public static byte[] synthesizeEdgeMp3(String text, String shortVoiceName, float rateMultiplier) throws IOException {
        return synthesizeEdgeMp3(text, shortVoiceName, rateMultiplier, 4500, 7500);
    }

    public static byte[] synthesizeEdgeMp3(String text, String shortVoiceName, float rateMultiplier,
                                           int connectTimeoutMs, int readTimeoutMs) throws IOException {
        try {
            return doEdgeSynthesize(text, shortVoiceName, rateMultiplier, connectTimeoutMs, readTimeoutMs);
        } catch (ClockSkewException cse) {
            clockSkewSeconds += cse.skewDelta;
            Log.w(TAG, "Adjusted Edge TTS clock skew by " + cse.skewDelta + "s, retrying...");
            return doEdgeSynthesize(text, shortVoiceName, rateMultiplier, connectTimeoutMs, readTimeoutMs);
        }
    }

    private static byte[] doEdgeSynthesize(String text, String shortVoiceName, float rateMultiplier,
                                           int connectTimeoutMs, int readTimeoutMs) throws IOException {
        String clean = sanitizeText(text);
        if (clean.isEmpty()) return new byte[0];

        String fullVoice = formatEdgeVoice(shortVoiceName);
        int ratePct = Math.round((rateMultiplier - 1.0f) * 100.0f);
        ratePct = Math.max(-50, Math.min(100, ratePct));
        String rateStr = (ratePct >= 0 ? "+" : "") + ratePct + "%";

        String connId = UUID.randomUUID().toString().replace("-", "");
        String muid = UUID.randomUUID().toString().replace("-", "").toUpperCase(Locale.US);
        String gec = generateSecMsGecV2Now();

        String path = "/consumer/speech/synthesize/readaloud/edge/v1"
                + "?TrustedClientToken=" + TRUSTED_CLIENT_TOKEN
                + "&ConnectionId=" + connId
                + "&Sec-MS-GEC=" + gec
                + "&Sec-MS-GEC-Version=" + SEC_MS_GEC_VERSION;

        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket socket = null;
        try {
            socket = (SSLSocket) factory.createSocket();
            socket.connect(new InetSocketAddress(HOST, PORT), Math.max(2000, connectTimeoutMs));
            socket.setSoTimeout(Math.max(3000, readTimeoutMs));
            socket.startHandshake();

            OutputStream out = socket.getOutputStream();
            InputStream in = socket.getInputStream();

            byte[] keyBytes = new byte[16];
            RANDOM.nextBytes(keyBytes);
            String wsKey = Base64.encodeToString(keyBytes, Base64.NO_WRAP);

            String handshake = "GET " + path + " HTTP/1.1\r\n"
                    + "Host: " + HOST + "\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + wsKey + "\r\n"
                    + "Sec-WebSocket-Version: 13\r\n"
                    + "Pragma: no-cache\r\n"
                    + "Cache-Control: no-cache\r\n"
                    + "Origin: chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold\r\n"
                    + "User-Agent: Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/" + CHROMIUM_MAJOR_VERSION + ".0.0.0 Safari/537.36 "
                    + "Edg/" + CHROMIUM_MAJOR_VERSION + ".0.0.0\r\n"
                    + "Accept-Language: en-US,en;q=0.9\r\n"
                    + "Cookie: muid=" + muid + ";\r\n"
                    + "\r\n";
            out.write(handshake.getBytes(StandardCharsets.UTF_8));
            out.flush();

            String responseHeader = readHttpHeaders(in);
            if (!responseHeader.startsWith("HTTP/1.1 101")) {
                if (responseHeader.contains("403")) {
                    double delta = parseSkewFromHeaders(responseHeader);
                    if (Math.abs(delta) > 30.0) {
                        throw new ClockSkewException(delta);
                    }
                }
                throw new IOException("Edge TTS handshake rejected: " + firstLine(responseHeader));
            }

            String timestamp = jsUtcDateString();
            String configMsg = "X-Timestamp:" + timestamp + "\r\n"
                    + "Content-Type:application/json; charset=utf-8\r\n"
                    + "Path:speech.config\r\n\r\n"
                    + "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{"
                    + "\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\""
                    + "},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n";
            sendWsTextFrame(out, configMsg);

            String reqId = UUID.randomUUID().toString().replace("-", "");
            String ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>"
                    + "<voice name='" + fullVoice + "'>"
                    + "<prosody pitch='+0Hz' rate='" + rateStr + "' volume='+0%'>"
                    + escapeXml(clean)
                    + "</prosody></voice></speak>";
            String ssmlMsg = "X-RequestId:" + reqId + "\r\n"
                    + "Content-Type:application/ssml+xml\r\n"
                    + "X-Timestamp:" + timestamp + "Z\r\n"
                    + "Path:ssml\r\n\r\n"
                    + ssml;
            sendWsTextFrame(out, ssmlMsg);

            ByteArrayOutputStream audioOut = new ByteArrayOutputStream(16384);
            while (true) {
                int b0 = in.read();
                int b1 = in.read();
                if (b0 == -1 || b1 == -1) break;

                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long payloadLen = b1 & 0x7F;
                if (payloadLen == 126) {
                    payloadLen = ((in.read() & 0xFF) << 8) | (in.read() & 0xFF);
                } else if (payloadLen == 127) {
                    payloadLen = 0;
                    for (int i = 0; i < 8; i++) {
                        payloadLen = (payloadLen << 8) | (in.read() & 0xFF);
                    }
                }
                byte[] maskKey = null;
                if (masked) {
                    maskKey = readExact(in, 4);
                }
                byte[] payload = readExact(in, (int) payloadLen);
                if (masked && maskKey != null) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= maskKey[i % 4];
                    }
                }

                if (opcode == 0x1) { // Text
                    String msg = new String(payload, StandardCharsets.UTF_8);
                    if (msg.contains("Path:turn.end")) {
                        break;
                    }
                } else if (opcode == 0x2) { // Binary audio frame
                    if (payload.length >= 2) {
                        int hdrLen = ((payload[0] & 0xFF) << 8) | (payload[1] & 0xFF);
                        int audioStart = 2 + hdrLen;
                        if (audioStart < payload.length) {
                            String hdrStr = new String(payload, 2, hdrLen, StandardCharsets.UTF_8);
                            if (hdrStr.contains("Path:audio") && hdrStr.contains("audio/mpeg")) {
                                audioOut.write(payload, audioStart, payload.length - audioStart);
                            }
                        }
                    }
                } else if (opcode == 0x8) { // Close
                    break;
                } else if (opcode == 0x9) { // Ping -> Pong
                    sendWsPong(out, payload);
                }
            }

            byte[] result = audioOut.toByteArray();
            if (result.length < 128) {
                throw new IOException("Edge TTS returned empty audio");
            }
            return result;
        } finally {
            if (socket != null) {
                try {
                    socket.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /**
     * Ultra-fast (~0.3s) free Vietnamese MP3 synthesis via Google Translate TTS.
     * Automatically splits long sentences (>170 chars) into clean chunks and concatenates MP3 frames.
     */
    public static byte[] synthesizeGoogleTtsMp3(String text) throws IOException {
        String clean = sanitizeText(text);
        if (clean.isEmpty()) return new byte[0];

        if (clean.length() <= 175) {
            return fetchSingleGoogleTtsChunk(clean);
        }

        ByteArrayOutputStream combined = new ByteArrayOutputStream(32768);
        int start = 0;
        while (start < clean.length()) {
            int end = Math.min(start + 170, clean.length());
            if (end < clean.length()) {
                int split = -1;
                for (int i = end; i > start + 40; i--) {
                    char ch = clean.charAt(i);
                    if (ch == '.' || ch == '!' || ch == '?' || ch == ',' || ch == ';' || ch == ':') {
                        split = i + 1;
                        break;
                    }
                }
                if (split < 0) {
                    int sp = clean.lastIndexOf(' ', end);
                    if (sp > start + 30) split = sp;
                }
                if (split > start) end = split;
            }
            String part = clean.substring(start, end).trim();
            if (!part.isEmpty()) {
                byte[] chunkMp3 = fetchSingleGoogleTtsChunk(part);
                combined.write(chunkMp3);
            }
            start = end;
        }
        byte[] all = combined.toByteArray();
        if (all.length < 128) throw new IOException("Empty chunked Google TTS audio");
        return all;
    }

    private static byte[] fetchSingleGoogleTtsChunk(String chunk) throws IOException {
        String encoded = URLEncoder.encode(chunk, "UTF-8");
        String[] urls = {
                "https://translate.google.com/translate_tts?ie=UTF-8&tl=vi&client=dict-chrome-ex&q=" + encoded,
                "https://translate.google.com/translate_tts?ie=UTF-8&tl=vi&client=tw-ob&q=" + encoded,
                "https://translate.googleapis.com/translate_tts?ie=UTF-8&tl=vi&client=gtx&q=" + encoded
        };
        IOException lastErr = null;
        for (String urlStr : urls) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(urlStr).openConnection();
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(6000);
                conn.setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36");
                conn.setRequestProperty("Referer", "https://translate.google.com/");
                int code = conn.getResponseCode();
                if (code != 200) {
                    lastErr = new IOException("Google TTS HTTP " + code);
                    continue;
                }
                InputStream in = conn.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream(16384);
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                byte[] mp3 = bos.toByteArray();
                if (mp3.length >= 128) {
                    return mp3;
                }
                lastErr = new IOException("Empty Google TTS audio");
            } catch (IOException ioe) {
                lastErr = ioe;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw (lastErr != null) ? lastErr : new IOException("All Google TTS endpoints failed");
    }

    private static String formatEdgeVoice(String shortVoice) {
        if (shortVoice == null || shortVoice.isEmpty()) {
            return "Microsoft Server Speech Text to Speech Voice (vi-VN, HoaiMyNeural)";
        }
        if (shortVoice.startsWith("Microsoft Server Speech")) {
            return shortVoice;
        }
        if (shortVoice.contains("NamMinh")) {
            return "Microsoft Server Speech Text to Speech Voice (vi-VN, NamMinhNeural)";
        }
        return "Microsoft Server Speech Text to Speech Voice (vi-VN, HoaiMyNeural)";
    }

    private static void sendWsTextFrame(OutputStream out, String text) throws IOException {
        sendWsFrame(out, 0x81, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendWsPong(OutputStream out, byte[] payload) throws IOException {
        sendWsFrame(out, 0x8A, payload);
    }

    private static void sendWsFrame(OutputStream out, int firstByte, byte[] payload) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
        frame.write(firstByte);
        int len = payload.length;
        if (len < 126) {
            frame.write(0x80 | len);
        } else if (len < 65536) {
            frame.write(0x80 | 126);
            frame.write((len >>> 8) & 0xFF);
            frame.write(len & 0xFF);
        } else {
            frame.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) {
                frame.write((int) (((long) len >>> (i * 8)) & 0xFF));
            }
        }
        byte[] mask = new byte[4];
        RANDOM.nextBytes(mask);
        frame.write(mask);
        for (int i = 0; i < len; i++) {
            frame.write(payload[i] ^ mask[i % 4]);
        }
        out.write(frame.toByteArray());
        out.flush();
    }

    private static String readHttpHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(512);
        int state = 0;
        while (true) {
            int b = in.read();
            if (b == -1) throw new EOFException("EOF reading HTTP handshake");
            bos.write(b);
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') state++;
            else state = 0;
            if (state == 4) break;
            if (bos.size() > 16384) throw new IOException("HTTP headers too large");
        }
        return bos.toString("UTF-8");
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r == -1) throw new EOFException("Unexpected EOF in WebSocket frame");
            off += r;
        }
        return buf;
    }

    private static double parseSkewFromHeaders(String headers) {
        try {
            for (String line : headers.split("\r\n")) {
                if (line.toLowerCase(Locale.US).startsWith("date:")) {
                    String dateStr = line.substring(5).trim();
                    SimpleDateFormat sdf = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US);
                    Date d = sdf.parse(dateStr);
                    if (d != null) {
                        double serverSec = d.getTime() / 1000.0;
                        double localSec = (System.currentTimeMillis() / 1000.0) + clockSkewSeconds;
                        return serverSec - localSec;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return 0.0;
    }

    private static String jsUtcDateString() {
        SimpleDateFormat sdf = new SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date());
    }

    private static String sanitizeText(String text) {
        if (text == null) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch >= 0x20 || ch == '\n' || ch == '\t') {
                sb.append(ch);
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private static String firstLine(String s) {
        int idx = s.indexOf('\r');
        return idx > 0 ? s.substring(0, idx) : s;
    }

    private static int getIntLE(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }

    private static void putIntLE(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >>> 8) & 0xFF);
        b[off + 2] = (byte) ((v >>> 16) & 0xFF);
        b[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    private static String bytesToHexUpper(byte[] bytes) {
        char[] hex = "0123456789ABCDEF".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    private static class ClockSkewException extends IOException {
        final double skewDelta;
        ClockSkewException(double delta) {
            super("Clock skew detected");
            this.skewDelta = delta;
        }
    }
}
