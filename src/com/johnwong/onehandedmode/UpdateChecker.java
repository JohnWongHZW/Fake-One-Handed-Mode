package com.johnwong.onehandedmode;

import android.os.Handler;
import android.os.Looper;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Lightweight, zero-dependency, user-initiated GitHub Releases update checker.
 * Only performs a single HTTPS GET request when the user explicitly clicks "Check for Updates".
 */
final class UpdateChecker {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 8000;

    static final class Result {
        final boolean ok;
        final boolean hasUpdate;
        final boolean noReleaseYet;
        final String latestVersion;
        final String title;
        final String notes;
        final String releaseUrl;
        final String apkUrl;
        final String apkName;
        final String error;

        Result(boolean ok, boolean hasUpdate, boolean noReleaseYet,
               String latestVersion, String title, String notes,
               String releaseUrl, String apkUrl, String apkName, String error) {
            this.ok = ok;
            this.hasUpdate = hasUpdate;
            this.noReleaseYet = noReleaseYet;
            this.latestVersion = latestVersion;
            this.title = title;
            this.notes = notes;
            this.releaseUrl = releaseUrl;
            this.apkUrl = apkUrl;
            this.apkName = apkName;
            this.error = error;
        }
    }

    interface Callback {
        void onResult(Result result);
    }

    private UpdateChecker() {}

    static void checkLatest(Callback callback) {
        Thread worker = new Thread(() -> {
            Result res = fetchLatest();
            MAIN.post(() -> callback.onResult(res));
        }, "OneHanded-UpdateCheck");
        worker.setDaemon(true);
        worker.start();
    }

    private static Result fetchLatest() {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(Protocol.RELEASES_API_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("User-Agent", "Fake-One-Handed-Mode/" + Protocol.VERSION_NAME);

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                return new Result(true, false, true, Protocol.VERSION_NAME, "", "",
                        Protocol.RELEASES_PAGE_URL, "", "", "");
            }
            if (code == HttpURLConnection.HTTP_FORBIDDEN) {
                return fail("GitHub API 请求受限（可能触发频率限制），可直接前往 Releases 页面查看。");
            }
            if (code < 200 || code >= 300) {
                return fail("GitHub 返回异常状态码：HTTP " + code);
            }

            String raw = readAll(conn.getInputStream());
            JSONObject obj = new JSONObject(raw);
            String tag = obj.optString("tag_name", "").trim();
            String name = obj.optString("name", "").trim();
            String body = obj.optString("body", "").trim();
            String htmlUrl = obj.optString("html_url", Protocol.RELEASES_PAGE_URL).trim();
            if (htmlUrl.isEmpty()) htmlUrl = Protocol.RELEASES_PAGE_URL;

            String latestVer = Protocol.normalizeVersion(tag.isEmpty() ? name : tag);
            if (latestVer.isEmpty()) {
                return fail("未能在 GitHub Release 中解析到版本号。");
            }

            String apkUrl = "";
            String apkName = "";
            JSONArray assets = obj.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) continue;
                    String aName = asset.optString("name", "");
                    String aUrl = asset.optString("browser_download_url", "");
                    if (aName.toLowerCase().endsWith(".apk") && !aUrl.isEmpty()) {
                        apkName = aName;
                        apkUrl = aUrl;
                        break;
                    }
                }
            }

            boolean hasUpdate = Protocol.compareVersions(latestVer, Protocol.VERSION_NAME) > 0;
            return new Result(true, hasUpdate, false, latestVer,
                    name.isEmpty() ? ("v" + latestVer) : name,
                    body, htmlUrl, apkUrl, apkName, "");
        } catch (Throwable t) {
            return fail("连接 GitHub 失败（" + Diagnostics.concise(t) + "），可尝试代理或直接打开 Releases 页面查看。");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static Result fail(String msg) {
        return new Result(false, false, false, "", "", "", Protocol.RELEASES_PAGE_URL, "", "", msg);
    }

    private static String readAll(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[2048];
            int n;
            while ((n = br.read(buf)) != -1) {
                sb.append(buf, 0, n);
            }
        }
        return sb.toString();
    }
}
