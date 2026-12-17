package com.tubebook.ai;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Streaming SSE client for DeepSeek API (OpenAI-compatible /chat/completions).
 * Powers:
 * 1) YouTube video summarization with clickable [MM:SS] timestamps.
 * 2) YouTube comment sentiment & consensus synthesis.
 * 3) Interactive Q&A chat about the currently playing video.
 * 4) High-quality natural Vietnamese dubbing subtitle translation.
 */
public class DeepSeekClient {
    public interface StreamCallback {
        void onDelta(String token);
        void onComplete(String fullText);
        void onError(String errorMessage);
    }

    private final SettingsManager settings;

    public DeepSeekClient(SettingsManager settings) {
        this.settings = settings;
    }

    public boolean hasApiKey() {
        return !settings.getDeepSeekApiKey().isEmpty();
    }

    public void streamVideoSummary(String title, String author, String durationStr,
                                   String transcriptWithTimestamps, AtomicBoolean cancelled,
                                   StreamCallback cb) {
        String systemPrompt = "Bạn là trợ lý AI tóm tắt video YouTube chuyên nghiệp bằng tiếng Việt. "
                + "Hãy trình bày súc tích, dễ đọc trên điện thoại theo cấu trúc:\n"
                + "1. **Tóm tắt nhanh (TL;DR)**: 2-3 câu cốt lõi nhất.\n"
                + "2. **Nội dung chính theo mốc thời gian**: Liệt kê các ý chính kèm mốc thời gian chính xác dạng [MM:SS] (ví dụ [01:45]).\n"
                + "3. **Điểm nổi bật & Kết luận**: Những kiến thức/góc nhìn giá trị nhất.\n"
                + "Luôn giữ định dạng mốc thời gian trong ngoặc vuông [MM:SS] để người dùng bấm tua trực tiếp.";

        String budgeted = budgetText(transcriptWithTimestamps, 28000);
        String userPrompt = "Tiêu đề video: " + safe(title)
                + "\nKênh: " + safe(author)
                + "\nThời lượng: " + safe(durationStr)
                + "\n\nNội dung phụ đề / transcript:\n" + budgeted;

        JSONArray msgs = new JSONArray();
        try {
            msgs.put(msg("system", systemPrompt));
            msgs.put(msg("user", userPrompt));
        } catch (Exception ignored) {
        }
        streamChat(msgs, cancelled, cb);
    }

    public void streamCommentSynthesis(String title, List<YouTubeDataFetcher.CommentItem> comments,
                                       AtomicBoolean cancelled, StreamCallback cb) {
        String systemPrompt = "Bạn là chuyên gia phân tích phản hồi cộng đồng YouTube bằng tiếng Việt. "
                + "Từ danh sách bình luận được cung cấp (có thể gồm nhiều ngôn ngữ), hãy tổng hợp súc tích:\n"
                + "1. **Bức tranh cảm xúc chung**: Tỉ lệ ước lượng tích cực / trung lập / tranh cãi và lý do.\n"
                + "2. **Ý kiến đồng thuận chính**: Những điều nhiều người xem nhất trí hoặc khen ngợi.\n"
                + "3. **Phản biện, góp ý & thông tin bổ sung**: Những điểm người xem sửa lỗi, cảnh báo hoặc bổ sung kiến thức giá trị.\n"
                + "4. **Bình luận nổi bật nhất**: Trích dẫn 3-5 bình luận hay/đáng chú ý nhất (dịch mượt sang tiếng Việt nếu là tiếng nước ngoài).";

        StringBuilder sb = new StringBuilder();
        sb.append("Video: ").append(safe(title)).append("\n\n");
        sb.append("Danh sách ").append(comments.size()).append(" bình luận hàng đầu:\n");
        for (int i = 0; i < comments.size(); i++) {
            YouTubeDataFetcher.CommentItem c = comments.get(i);
            sb.append(i + 1).append(". [").append(c.author).append(" | 👍 ").append(c.likes).append("]: ")
                    .append(c.text.replace("\n", " ")).append("\n");
            if (sb.length() > 24000) break;
        }

        JSONArray msgs = new JSONArray();
        try {
            msgs.put(msg("system", systemPrompt));
            msgs.put(msg("user", sb.toString()));
        } catch (Exception ignored) {
        }
        streamChat(msgs, cancelled, cb);
    }

    public void streamFollowUpQuestion(String title, String transcript, String summarySoFar,
                                       String question, AtomicBoolean cancelled, StreamCallback cb) {
        String systemPrompt = "Bạn là trợ lý DeepSeek trả lời câu hỏi về video YouTube đang xem bằng tiếng Việt. "
                + "Trả lời thẳng vào vấn đề, chính xác dựa trên nội dung video. Nếu liên quan đến mốc thời gian, hãy ghi dạng [MM:SS].";

        StringBuilder ctx = new StringBuilder();
        ctx.append("Tiêu đề video: ").append(safe(title)).append("\n");
        if (summarySoFar != null && !summarySoFar.isEmpty()) {
            ctx.append("Tóm tắt trước đó:\n").append(budgetText(summarySoFar, 4000)).append("\n\n");
        }
        if (transcript != null && !transcript.isEmpty()) {
            ctx.append("Transcript video:\n").append(budgetText(transcript, 20000)).append("\n\n");
        }
        ctx.append("Câu hỏi của người dùng: ").append(question);

        JSONArray msgs = new JSONArray();
        try {
            msgs.put(msg("system", systemPrompt));
            msgs.put(msg("user", ctx.toString()));
        } catch (Exception ignored) {
        }
        streamChat(msgs, cancelled, cb);
    }

    /**
     * Translates a batch of foreign subtitle segments into natural Vietnamese dubbing lines.
     */
    public List<String> translateSubtitlesForDubbing(List<String> lines) {
        List<String> fallback = new ArrayList<>(lines);
        if (!hasApiKey() || lines.isEmpty()) return fallback;

        StringBuilder input = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            input.append(i + 1).append("|").append(lines.get(i).replace("\n", " ")).append("\n");
        }

        String sys = "Bạn là biên dịch viên thuyết minh video tiếng Việt tự nhiên, ngắn gọn dễ đọc to. "
                + "Dịch chính xác từng dòng theo đúng định dạng 'SỐ|Nội dung tiếng Việt'. "
                + "Không thêm giải thích, giữ đúng số lượng dòng và số thứ tự.";

        HttpURLConnection conn = null;
        try {
            JSONArray msgs = new JSONArray();
            msgs.put(msg("system", sys));
            msgs.put(msg("user", input.toString()));

            JSONObject payload = new JSONObject();
            payload.put("model", "deepseek-chat");
            payload.put("messages", msgs);
            payload.put("temperature", 0.3);
            payload.put("stream", false);

            conn = openConnection(payload.toString());
            int code = conn.getResponseCode();
            if (code >= 400) return fallback;

            String resp = readAll(conn.getInputStream());
            JSONObject root = new JSONObject(resp);
            String content = root.getJSONArray("choices").getJSONObject(0)
                    .getJSONObject("message").getString("content");

            String[] outLines = new String[lines.size()];
            for (String rawLine : content.split("\\n")) {
                int bar = rawLine.indexOf('|');
                if (bar > 0) {
                    try {
                        int idx = Integer.parseInt(rawLine.substring(0, bar).trim()) - 1;
                        if (idx >= 0 && idx < outLines.length) {
                            outLines[idx] = rawLine.substring(bar + 1).trim();
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
            List<String> result = new ArrayList<>(lines.size());
            for (int i = 0; i < lines.size(); i++) {
                result.add((outLines[i] != null && !outLines[i].isEmpty()) ? outLines[i] : lines.get(i));
            }
            return result;
        } catch (Throwable ignored) {
            return fallback;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public String testApiKeySync() {
        if (!hasApiKey()) return "Chưa nhập DeepSeek API Key.";
        HttpURLConnection conn = null;
        try {
            JSONArray msgs = new JSONArray();
            msgs.put(msg("user", "Trả lời ngắn 1 câu: Xin chào từ DeepSeek!"));
            JSONObject payload = new JSONObject();
            payload.put("model", settings.getDeepSeekModel());
            payload.put("messages", msgs);
            payload.put("max_tokens", 32);
            payload.put("stream", false);

            conn = openConnection(payload.toString());
            int code = conn.getResponseCode();
            if (code == 200) {
                String resp = readAll(conn.getInputStream());
                JSONObject root = new JSONObject(resp);
                String reply = root.getJSONArray("choices").getJSONObject(0)
                        .getJSONObject("message").optString("content", "OK");
                return "Kết nối thành công! (" + settings.getDeepSeekModel() + "): " + reply.trim();
            } else {
                String err = readAll(conn.getErrorStream());
                return "Lỗi HTTP " + code + ": " + trimError(err);
            }
        } catch (Throwable t) {
            return "Lỗi kết nối: " + t.getMessage();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void streamChat(JSONArray messages, AtomicBoolean cancelled, StreamCallback cb) {
        if (!hasApiKey()) {
            cb.onError("Bạn chưa cấu hình DeepSeek API Key.\nHãy nhấn biểu tượng ⚙️ Cài đặt để nhập API Key (lấy tại platform.deepseek.com).");
            return;
        }
        HttpURLConnection conn = null;
        try {
            JSONObject payload = new JSONObject();
            payload.put("model", settings.getDeepSeekModel());
            payload.put("messages", messages);
            payload.put("temperature", 0.5);
            payload.put("stream", true);

            conn = openConnection(payload.toString());
            int code = conn.getResponseCode();
            if (code >= 400) {
                String err = readAll(conn.getErrorStream());
                cb.onError("DeepSeek API trả về lỗi HTTP " + code + ":\n" + trimError(err));
                return;
            }

            StringBuilder full = new StringBuilder();
            boolean showedThinkingHeader = false;
            boolean finishedThinking = false;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (cancelled != null && cancelled.get()) {
                        return;
                    }
                    if (!line.startsWith("data:")) continue;
                    String data = line.substring(5).trim();
                    if ("[DONE]".equals(data)) break;
                    if (data.isEmpty()) continue;

                    try {
                        JSONObject chunk = new JSONObject(data);
                        JSONArray choices = chunk.optJSONArray("choices");
                        if (choices == null || choices.length() == 0) continue;
                        JSONObject delta = choices.getJSONObject(0).optJSONObject("delta");
                        if (delta == null) continue;

                        // Handle DeepSeek-R1 reasoning_content gracefully
                        String reasoning = delta.optString("reasoning_content", "");
                        if (!reasoning.isEmpty() && !showedThinkingHeader) {
                            showedThinkingHeader = true;
                            cb.onDelta("🧠 Đang suy luận (DeepSeek Reasoner)...\n\n");
                        }

                        String content = delta.optString("content", "");
                        if (!content.isEmpty()) {
                            if (showedThinkingHeader && !finishedThinking) {
                                finishedThinking = true;
                                cb.onDelta("\n--- Kết quả ---\n");
                            }
                            full.append(content);
                            cb.onDelta(content);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            cb.onComplete(full.toString());
        } catch (Throwable t) {
            if (cancelled == null || !cancelled.get()) {
                cb.onError("Không thể kết nối DeepSeek API: " + t.getMessage());
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private HttpURLConnection openConnection(String jsonBody) throws Exception {
        String endpoint = settings.getDeepSeekBaseUrl() + "/chat/completions";
        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(90000);
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Bearer " + settings.getDeepSeekApiKey());
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Accept", "text/event-stream");
        try (OutputStream os = conn.getOutputStream()) {
            os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
        }
        return conn;
    }

    private static JSONObject msg(String role, String content) throws Exception {
        JSONObject o = new JSONObject();
        o.put("role", role);
        o.put("content", content);
        return o;
    }

    private static String budgetText(String text, int maxChars) {
        if (text == null) return "";
        if (text.length() <= maxChars) return text;
        // Sample evenly from start, middle, and end so long videos stay fully represented
        int part = maxChars / 3;
        return text.substring(0, part)
                + "\n... [lược bớt đoạn giữa] ...\n"
                + text.substring(text.length() / 2 - part / 2, text.length() / 2 + part / 2)
                + "\n... [lược bớt] ...\n"
                + text.substring(text.length() - part);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static String readAll(InputStream in) {
        if (in == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l).append('\n');
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String trimError(String err) {
        if (err == null) return "";
        return err.length() > 300 ? err.substring(0, 300) + "..." : err;
    }
}
