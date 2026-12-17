package com.tubebook.ai;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Self-contained GitHub Releases Auto-Updater for TubeBook AI:
 * - Checks https://api.github.com/repos/<owner>/<repo>/releases/latest
 * - Compares semantic versions cleanly (e.g. v1.2.7 > 1.2.6)
 * - Downloads TubeBookAI.apk in-app with live progress bar & ZIP header integrity check
 * - Triggers Android PackageInstaller via ApkFileProvider (keeps YouTube/Facebook logins intact)
 */
public class AppUpdateChecker {
    private static final long AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L; // 6 hours
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static class ReleaseInfo {
        public final String tagName;
        public final String releaseTitle;
        public final String changelog;
        public final String htmlUrl;
        public final String apkDownloadUrl;
        public final long apkSizeBytes;

        public ReleaseInfo(String tagName, String releaseTitle, String changelog,
                           String htmlUrl, String apkDownloadUrl, long apkSizeBytes) {
            this.tagName = tagName;
            this.releaseTitle = releaseTitle;
            this.changelog = changelog;
            this.htmlUrl = htmlUrl;
            this.apkDownloadUrl = apkDownloadUrl;
            this.apkSizeBytes = apkSizeBytes;
        }
    }

    public static String getInstalledVersionName(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return (pi.versionName != null && !pi.versionName.isEmpty()) ? pi.versionName : "1.0.0";
        } catch (Throwable ignored) {
            return "1.0.0";
        }
    }

    /**
     * Checks GitHub Releases for a newer version of TubeBook AI.
     * @param manual true when user explicitly clicked "Kiểm tra cập nhật" (shows feedback even if up-to-date/404);
     *               false for silent startup check (throttled to once every 6 hours).
     */
    public static void checkForUpdates(final Activity activity, final SettingsManager settings, final boolean manual) {
        if (activity == null || activity.isFinishing() || settings == null) return;
        if (!manual) {
            if (!settings.isAutoCheckUpdateEnabled()) return;
            long last = settings.getLastUpdateCheckMs();
            if (System.currentTimeMillis() - last < AUTO_CHECK_INTERVAL_MS) return;
        }

        final String repo = sanitizeRepo(settings.getGithubRepo());
        if (repo.isEmpty()) {
            if (manual) {
                Toast.makeText(activity, "Chưa cấu hình repo GitHub (dạng username/repo)", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        final String currentVer = getInstalledVersionName(activity);
        if (manual) {
            Toast.makeText(activity, "Đang kiểm tra bản mới trên " + repo + "...", Toast.LENGTH_SHORT).show();
        }

        EXECUTOR.execute(() -> {
            try {
                ReleaseInfo info = fetchLatestRelease(repo);
                settings.setLastUpdateCheckMs(System.currentTimeMillis());

                if (info == null) {
                    if (manual) {
                        MAIN.post(() -> Toast.makeText(activity,
                                "Chưa có bản phát hành (Release) nào trên " + repo, Toast.LENGTH_LONG).show());
                    }
                    return;
                }

                if (isVersionNewer(info.tagName, currentVer)) {
                    MAIN.post(() -> {
                        if (!activity.isFinishing()) {
                            showUpdateDialog(activity, currentVer, repo, info);
                        }
                    });
                } else if (manual) {
                    MAIN.post(() -> Toast.makeText(activity,
                            "Bạn đang dùng phiên bản mới nhất (v" + currentVer + ")", Toast.LENGTH_SHORT).show());
                }
            } catch (IOException ioe) {
                if (manual) {
                    String msg = (ioe.getMessage() != null && ioe.getMessage().contains("404"))
                            ? ("Chưa tìm thấy Release trên GitHub (" + repo + "). Hãy tạo Release & tải APK lên trước.")
                            : ("Không kiểm tra được cập nhật: " + ioe.getMessage());
                    MAIN.post(() -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show());
                }
            } catch (Throwable t) {
                if (manual) {
                    MAIN.post(() -> Toast.makeText(activity,
                            "Lỗi kiểm tra cập nhật: " + t.getMessage(), Toast.LENGTH_SHORT).show());
                }
            }
        });
    }

    private static String sanitizeRepo(String raw) {
        if (raw == null) return "";
        String r = raw.trim();
        if (r.startsWith("https://github.com/")) r = r.substring("https://github.com/".length());
        if (r.startsWith("http://github.com/")) r = r.substring("http://github.com/".length());
        if (r.endsWith(".git")) r = r.substring(0, r.length() - 4);
        if (r.endsWith("/")) r = r.substring(0, r.length() - 1);
        int slash = r.indexOf('/');
        if (slash <= 0 || slash >= r.length() - 1) return "";
        return r;
    }

    private static ReleaseInfo fetchLatestRelease(String repo) throws Exception {
        String apiUrl = "https://api.github.com/repos/" + repo + "/releases/latest";
        HttpURLConnection conn = (HttpURLConnection) new URL(apiUrl).openConnection();
        conn.setConnectTimeout(9000);
        conn.setReadTimeout(12000);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        conn.setRequestProperty("User-Agent", "TubeBookAI-Android-Updater");
        try {
            int code = conn.getResponseCode();
            if (code == 403 || code == 429 || code >= 500) {
                // Shared mobile/ISP IP often hits GitHub's 60 req/hr unauthenticated API limit.
                // Seamlessly fall back to github.com /releases/latest redirect (zero API quota!).
                return fetchLatestReleaseViaWebRedirect(repo);
            }
            if (code == 404) throw new IOException("HTTP 404");
            if (code >= 400) throw new IOException("HTTP " + code);
            String json = readAll(conn.getInputStream());
            JSONObject obj = new JSONObject(json);
            String tag = obj.optString("tag_name", "").trim();
            if (tag.isEmpty()) return null;
            String name = obj.optString("name", tag).trim();
            String body = obj.optString("body", "").trim();
            String htmlUrl = obj.optString("html_url", "https://github.com/" + repo + "/releases/latest");

            String apkUrl = "";
            long apkSize = 0L;
            JSONArray assets = obj.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.optJSONObject(i);
                    if (a == null) continue;
                    String aname = a.optString("name", "").toLowerCase(Locale.US);
                    String dl = a.optString("browser_download_url", "");
                    if (aname.endsWith(".apk") && dl.startsWith("http")) {
                        apkUrl = dl;
                        apkSize = a.optLong("size", 0L);
                        if (aname.contains("tubebook")) break;
                    }
                }
            }
            return new ReleaseInfo(tag, name, body, htmlUrl, apkUrl, apkSize);
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Zero-rate-limit fallback via github.com/{repo}/releases/latest 302 redirect.
     * Works reliably on Vietnamese mobile CGNAT IPs even when api.github.com returns HTTP 403.
     */
    private static ReleaseInfo fetchLatestReleaseViaWebRedirect(String repo) throws Exception {
        String webUrl = "https://github.com/" + repo + "/releases/latest";
        HttpURLConnection conn = (HttpURLConnection) new URL(webUrl).openConnection();
        conn.setConnectTimeout(9000);
        conn.setReadTimeout(12000);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) TubeBookAI-Updater");
        String location;
        int code;
        try {
            code = conn.getResponseCode();
            location = conn.getHeaderField("Location");
        } finally {
            conn.disconnect();
        }
        if (code == 404) throw new IOException("HTTP 404");
        if (code == 200) return null; // Repo exists but has no published releases yet
        if ((code != 301 && code != 302 && code != 303 && code != 307 && code != 308) || location == null) {
            throw new IOException("HTTP " + code);
        }
        int tagIdx = location.indexOf("/releases/tag/");
        if (tagIdx < 0) return null; // Redirected to /releases (no release published yet)
        String rawTag = location.substring(tagIdx + "/releases/tag/".length());
        int q = rawTag.indexOf('?');
        if (q >= 0) rawTag = rawTag.substring(0, q);
        int h = rawTag.indexOf('#');
        if (h >= 0) rawTag = rawTag.substring(0, h);
        while (rawTag.endsWith("/")) rawTag = rawTag.substring(0, rawTag.length() - 1);
        if (rawTag.isEmpty()) return null;

        String decodedTag = java.net.URLDecoder.decode(rawTag, "UTF-8");
        String htmlUrl = location.startsWith("http") ? location : ("https://github.com" + location);
        String apkUrl = findApkAssetFromExpandedHtml(repo, rawTag);
        if (apkUrl.isEmpty()) {
            apkUrl = "https://github.com/" + repo + "/releases/download/" + rawTag + "/TubeBookAI.apk";
        }
        return new ReleaseInfo(
                decodedTag,
                "TubeBook AI " + decodedTag,
                "Phát hiện phiên bản mới " + decodedTag + " trên GitHub Releases (" + repo + ").",
                htmlUrl,
                apkUrl,
                0L
        );
    }

    private static String findApkAssetFromExpandedHtml(String repo, String rawTag) {
        HttpURLConnection conn = null;
        try {
            String url = "https://github.com/" + repo + "/releases/expanded_assets/" + rawTag;
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) TubeBookAI-Updater");
            if (conn.getResponseCode() != 200) return "";
            String html = readAll(conn.getInputStream());
            java.util.regex.Pattern p = java.util.regex.Pattern.compile("href=\"(/[^\"\\s]+/releases/download/[^\"\\s]+\\.apk)\"", java.util.regex.Pattern.CASE_INSENSITIVE);
            java.util.regex.Matcher m = p.matcher(html);
            String best = "";
            while (m.find()) {
                String path = m.group(1);
                if (path == null) continue;
                String full = "https://github.com" + path;
                best = full;
                if (path.toLowerCase(Locale.US).contains("tubebook")) return full;
            }
            return best;
        } catch (Throwable ignored) {
            return "";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static boolean isVersionNewer(String remoteTag, String localVer) {
        int[] r = parseSemver(remoteTag);
        int[] l = parseSemver(localVer);
        for (int i = 0; i < 3; i++) {
            if (r[i] > l[i]) return true;
            if (r[i] < l[i]) return false;
        }
        return false;
    }

    private static int[] parseSemver(String raw) {
        int[] out = new int[]{0, 0, 0};
        if (raw == null) return out;
        String s = raw.trim().toLowerCase(Locale.US);
        if (s.startsWith("v")) s = s.substring(1);
        int dash = s.indexOf('-');
        if (dash > 0) s = s.substring(0, dash);
        String[] parts = s.split("\\.");
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            try {
                String digits = parts[i].replaceAll("[^0-9]", "");
                if (!digits.isEmpty()) out[i] = Integer.parseInt(digits);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static void showUpdateDialog(final Activity activity, final String currentVer,
                                         final String repo, final ReleaseInfo info) {
        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(activity, 16), dp(activity, 16), dp(activity, 16), dp(activity, 14));
        root.setBackground(roundBg(activity, 0xFF12151C, 0xFF283040, dp(activity, 14)));

        TextView title = new TextView(activity);
        title.setText("Có bản cập nhật mới");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        String sizeStr = info.apkSizeBytes > 0
                ? String.format(Locale.US, "  ·  %.2f MB", info.apkSizeBytes / (1024.0 * 1024.0))
                : "";
        TextView sub = new TextView(activity);
        String cleanTag = info.tagName.startsWith("v") ? info.tagName : ("v" + info.tagName);
        sub.setText("v" + currentVer + "  →  " + cleanTag + sizeStr + "\n" + repo);
        sub.setTextColor(0xFF9CA3AF);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        sub.setPadding(0, dp(activity, 4), 0, dp(activity, 10));
        root.addView(sub);

        if (info.changelog != null && !info.changelog.isEmpty()) {
            ScrollView sv = new ScrollView(activity);
            LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 140));
            svLp.bottomMargin = dp(activity, 10);
            sv.setLayoutParams(svLp);
            sv.setBackground(roundBg(activity, 0xFF0C0E13, 0xFF222834, dp(activity, 10)));
            sv.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8));

            TextView notes = new TextView(activity);
            notes.setText(info.changelog);
            notes.setTextColor(0xFFD4D8E1);
            notes.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            sv.addView(notes);
            root.addView(sv);
        }

        // Progress UI (hidden until user taps Update)
        final TextView tvProgress = new TextView(activity);
        tvProgress.setTextColor(0xFF9CA3AF);
        tvProgress.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        tvProgress.setVisibility(View.GONE);
        root.addView(tvProgress);

        final ProgressBar pb = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 8));
        pbLp.topMargin = dp(activity, 4);
        pbLp.bottomMargin = dp(activity, 10);
        pb.setLayoutParams(pbLp);
        root.addView(pb);

        // Action Buttons
        LinearLayout btnRow = new LinearLayout(activity);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);

        TextView btnLater = makeBtn(activity, "Để sau", 0xFF1A1E26, 0xFF9CA3AF);
        btnLater.setOnClickListener(v -> dialog.dismiss());

        TextView btnGithub = makeBtn(activity, "GitHub", 0xFF1A1E26, 0xFFD4D8E1);
        btnGithub.setOnClickListener(v -> {
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl)));
            } catch (Throwable ignored) {
            }
        });

        final TextView btnUpdate = makeBtn(activity, "Cập nhật ngay", 0xFF283040, 0xFFFFFFFF);
        final boolean[] downloading = new boolean[]{false};
        btnUpdate.setOnClickListener(v -> {
            if (downloading[0]) return;
            if (info.apkDownloadUrl == null || info.apkDownloadUrl.isEmpty()) {
                try {
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl)));
                } catch (Throwable ignored) {
                }
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && !activity.getPackageManager().canRequestPackageInstalls()) {
                Toast.makeText(activity,
                        "Hãy bật 'Cho phép cài đặt ứng dụng từ nguồn này' rồi bấm Cập nhật lại",
                        Toast.LENGTH_LONG).show();
                try {
                    Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + activity.getPackageName()));
                    activity.startActivity(perm);
                } catch (Throwable ignored) {
                }
                return;
            }

            downloading[0] = true;
            btnUpdate.setText("Đang tải...");
            tvProgress.setVisibility(View.VISIBLE);
            tvProgress.setText("Đang kết nối tới GitHub Releases...");
            pb.setVisibility(View.VISIBLE);
            pb.setIndeterminate(true);

            downloadAndInstallApk(activity, info.apkDownloadUrl, info.apkSizeBytes, new DownloadCallback() {
                @Override
                public void onProgress(long downloaded, long total) {
                    MAIN.post(() -> {
                        if (total > 0) {
                            pb.setIndeterminate(false);
                            int pct = (int) Math.min(100, (downloaded * 100L) / total);
                            pb.setProgress(pct);
                            tvProgress.setText(String.format(Locale.US, "Đang tải: %d%% (%.2f / %.2f MB)",
                                    pct, downloaded / 1048576.0, total / 1048576.0));
                        } else {
                            tvProgress.setText(String.format(Locale.US, "Đang tải: %.2f MB...",
                                    downloaded / 1048576.0));
                        }
                    });
                }

                @Override
                public void onReadyToInstall(File apkFile) {
                    MAIN.post(() -> {
                        downloading[0] = false;
                        tvProgress.setText("Tải hoàn tất. Đang mở trình cài đặt...");
                        dialog.dismiss();
                        launchApkInstaller(activity);
                    });
                }

                @Override
                public void onError(String message) {
                    MAIN.post(() -> {
                        downloading[0] = false;
                        btnUpdate.setText("Thử lại");
                        pb.setVisibility(View.GONE);
                        tvProgress.setText("Lỗi tải: " + message);
                    });
                }
            });
        });

        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(dp(activity, 8), 1);
        btnRow.addView(btnLater);
        btnRow.addView(new View(activity), new LinearLayout.LayoutParams(dp(activity, 6), 1));
        btnRow.addView(btnGithub);
        btnRow.addView(new View(activity), sp);
        btnRow.addView(btnUpdate);
        root.addView(btnRow);

        dialog.setContentView(root);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawableResource(android.R.color.transparent);
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.90f);
            lp.gravity = Gravity.CENTER;
            win.setAttributes(lp);
        }
        dialog.show();
    }

    private interface DownloadCallback {
        void onProgress(long downloaded, long total);
        void onReadyToInstall(File apkFile);
        void onError(String message);
    }

    private static void downloadAndInstallApk(final Context context, final String downloadUrl,
                                              final long expectedSize, final DownloadCallback cb) {
        EXECUTOR.execute(() -> {
            File outFile = ApkFileProvider.getUpdateApkFile(context);
            File tmpFile = new File(outFile.getParentFile(), "TubeBookAI-update.tmp");
            HttpURLConnection conn = null;
            try {
                String currentUrl = downloadUrl;
                for (int hops = 0; hops < 6; hops++) {
                    conn = (HttpURLConnection) new URL(currentUrl).openConnection();
                    conn.setConnectTimeout(12000);
                    conn.setReadTimeout(25000);
                    conn.setInstanceFollowRedirects(true);
                    conn.setRequestProperty("User-Agent", "TubeBookAI-Android-Updater");
                    int code = conn.getResponseCode();
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        String loc = conn.getHeaderField("Location");
                        conn.disconnect();
                        if (loc == null || loc.isEmpty()) throw new IOException("Redirect trống");
                        currentUrl = loc;
                        continue;
                    }
                    if (code >= 400) throw new IOException("HTTP " + code);
                    break;
                }
                if (conn == null) throw new IOException("Không mở được kết nối");

                long total = conn.getContentLengthLong();
                if (total <= 0) total = expectedSize;

                try (InputStream in = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(tmpFile)) {
                    byte[] buf = new byte[16384];
                    long downloaded = 0L;
                    long lastEmit = 0L;
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        fos.write(buf, 0, n);
                        downloaded += n;
                        long now = System.currentTimeMillis();
                        if (now - lastEmit > 120 || (total > 0 && downloaded >= total)) {
                            lastEmit = now;
                            cb.onProgress(downloaded, total);
                        }
                    }
                }

                // Basic APK integrity check (must be a valid ZIP archive starting with 'P','K')
                if (!isValidApkZip(tmpFile)) {
                    tmpFile.delete();
                    throw new IOException("File APK tải về không hợp lệ");
                }
                if (outFile.exists()) outFile.delete();
                if (!tmpFile.renameTo(outFile)) {
                    throw new IOException("Không lưu được file cập nhật");
                }
                cb.onReadyToInstall(outFile);
            } catch (Throwable t) {
                if (tmpFile.exists()) tmpFile.delete();
                cb.onError(t.getMessage() != null ? t.getMessage() : "Lỗi mạng");
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    private static boolean isValidApkZip(File f) {
        if (f == null || !f.exists() || f.length() < 16_384) return false;
        try (FileInputStream fis = new FileInputStream(f)) {
            int b0 = fis.read();
            int b1 = fis.read();
            return b0 == 0x50 && b1 == 0x4B; // 'P', 'K'
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void launchApkInstaller(Activity activity) {
        try {
            Uri apkUri = ApkFileProvider.getUpdateApkUri();
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Throwable t) {
            Toast.makeText(activity, "Không mở được trình cài đặt APK: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        return bos.toString("UTF-8");
    }

    private static TextView makeBtn(Context ctx, String text, int bg, int fg) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));
        tv.setBackground(roundBg(ctx, bg, 0xFF333C4D, dp(ctx, 9)));
        return tv;
    }

    private static GradientDrawable roundBg(Context ctx, int fill, int stroke, int r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(r);
        d.setStroke(dp(ctx, 1), stroke);
        return d;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
