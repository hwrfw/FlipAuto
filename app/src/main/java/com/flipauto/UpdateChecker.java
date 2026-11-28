package com.flipauto;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 查询 GitHub 上的最新发布。
 *
 * <p>优先走 Releases 接口，能拿到安装包地址与大小；接口按 IP 限流（匿名每小时 60 次，
 * 共享出口很容易被他人用完），因此失败时改用发布页的 Atom 源。Atom 源与网页同域、
 * 不受接口配额限制，只有最近几条发布，正好够用。
 */
public final class UpdateChecker {
    /** 发布仓库，需与 README 与下载页一致。 */
    static final String REPO = "hwrfw/FlipAuto";
    static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    /** 发布页，找不到安装包资源时作为跳转目标。 */
    static final String PAGE = "https://github.com/" + REPO + "/releases/latest";
    /** 发布页的 Atom 源，作为接口限流时的备用通道。 */
    static final String FEED = "https://github.com/" + REPO + "/releases.atom";
    /** 响应体上限，正常发布信息只有几 KB，Atom 源也不到 100 KB。 */
    private static final int LIMIT = 1048576;
    private static final int TIMEOUT = 8000;
    /** 部分网络会拒绝非浏览器形态的请求，这里带上系统与应用标识。 */
    private static final String AGENT = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 FlipAuto";

    private UpdateChecker() { }

    /** 一次查询的结果：成功时 {@code release} 非空，失败时 {@code error} 非空。 */
    static final class Result {
        final Release release;
        final boolean newer;
        final String error;

        Result(Release release, boolean newer, String error) {
            this.release = release;
            this.newer = newer;
            this.error = error;
        }

        boolean ok() { return error == null; }
    }

    /** 发布信息。{@code apkSize} 为 0 表示来源不提供大小。 */
    static final class Release {
        final String tag;
        final String version;
        final String notes;
        final String pageUrl;
        final String apkUrl;
        final long apkSize;

        Release(String tag, String version, String notes, String pageUrl, String apkUrl, long apkSize) {
            this.tag = tag;
            this.version = version;
            this.notes = notes;
            this.pageUrl = pageUrl;
            this.apkUrl = apkUrl;
            this.apkSize = apkSize;
        }
    }

    /**
     * 查询最新发布并与当前版本比较。
     *
     * <p>会阻塞当前线程，调用方需放在工作线程执行。默认读取发布页的 Atom 源：它与网页
     * 同域，不占接口配额，不会因为共享出口被限流而报「请求过于频繁」。Atom 源读不到时
     * 才退回 Releases 接口，此时能额外拿到安装包大小。
     *
     * @param currentVersion 当前 versionName，例如 {@code 6.1}
     */
    static Result check(String currentVersion) {
        Result feed = viaFeed(currentVersion);
        if (feed.ok()) return feed;
        Result api = viaApi(currentVersion);
        return api.ok() ? api : feed;
    }

    /** 走 Releases 接口，信息最全。 */
    private static Result viaApi(String currentVersion) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(API).openConnection();
            connection.setConnectTimeout(TIMEOUT);
            connection.setReadTimeout(TIMEOUT);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("User-Agent", AGENT + "/" + currentVersion);
            int code = connection.getResponseCode();
            if (code == 404) return new Result(null, false, "仓库里还没有正式发布");
            if (code == 403 || code == 429) return new Result(null, false, "接口请求受限");
            if (code != 200) return new Result(null, false, "GitHub 返回 " + code);
            Release release = parse(read(connection.getInputStream()));
            if (release == null) return new Result(null, false, "发布信息格式异常");
            return new Result(release, isNewer(release.version, currentVersion), null);
        } catch (Exception e) {
            return new Result(null, false, describe(e));
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /** 走发布页的 Atom 源：只有版本号与说明，安装包地址按发布命名规则拼接。 */
    private static Result viaFeed(String currentVersion) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(FEED).openConnection();
            connection.setConnectTimeout(TIMEOUT);
            connection.setReadTimeout(TIMEOUT);
            connection.setRequestProperty("User-Agent", AGENT + "/" + currentVersion);
            connection.setRequestProperty("Accept", "application/atom+xml,application/xml;q=0.9,*/*;q=0.8");
            int code = connection.getResponseCode();
            if (code != 200) return new Result(null, false, "GitHub 返回 " + code);
            Release release = parseFeed(read(connection.getInputStream()));
            if (release == null) return new Result(null, false, "没有找到发布版本");
            return new Result(release, isNewer(release.version, currentVersion), null);
        } catch (Exception e) {
            return new Result(null, false, describe(e));
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String describe(Exception e) {
        if (e instanceof UnknownHostException) return "无法连接 GitHub，请检查网络";
        if (e instanceof java.net.SocketTimeoutException) return "连接超时，请稍后重试";
        if (e instanceof IOException) return "网络不可用";
        return "检查失败：" + e.getClass().getSimpleName();
    }

    private static String read(InputStream stream) throws IOException {
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            char[] buffer = new char[8192];
            int count;
            while ((count = reader.read(buffer)) > 0) {
                text.append(buffer, 0, count);
                if (text.length() > LIMIT) break;
            }
        }
        return text.toString();
    }

    /** 解析发布接口的响应；缺少版本号时返回 null。 */
    static Release parse(String json) {
        try {
            JSONObject root = new JSONObject(json);
            String tag = root.optString("tag_name", "").trim();
            if (tag.isEmpty()) return null;
            String page = root.optString("html_url", PAGE);
            String apk = null;
            long size = 0;
            JSONArray assets = root.optJSONArray("assets");
            for (int i = 0; assets != null && i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset == null) continue;
                String name = asset.optString("name", "");
                if (!name.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                apk = asset.optString("browser_download_url", null);
                size = asset.optLong("size", 0);
                break;
            }
            return new Release(tag, trimVersion(tag), root.optString("body", "").trim(), page, apk == null ? page : apk, size);
        } catch (JSONException e) {
            return null;
        }
    }

    /**
     * 解析发布页 Atom 源，取最新一条。
     *
     * <p>条目里的 {@code <content>} 是转义过的 HTML，转成纯文本后作为更新说明。
     */
    static Release parseFeed(String xml) {
        if (xml == null) return null;
        Matcher entry = Pattern.compile("<entry>(.*?)</entry>", Pattern.DOTALL).matcher(xml);
        if (!entry.find()) return null;
        String block = entry.group(1);
        Matcher link = Pattern.compile("href=\"([^\"]*/releases/tag/[^\"]+)\"").matcher(block);
        if (!link.find()) return null;
        String tag = tagFromUrl(link.group(1));
        if (tag == null) return null;
        String version = trimVersion(tag);
        if (version.isEmpty()) return null;
        String notes = summary(html(first(block, "<content[^>]*>(.*?)</content>")), 1200);
        String page = "https://github.com/" + REPO + "/releases/tag/" + tag;
        return new Release(tag, version, notes, page, apkUrl(tag, version), 0);
    }

    /** 从发布地址里取出 tag，例如 {@code .../releases/tag/v6.1} → {@code v6.1}。 */
    static String tagFromUrl(String url) {
        if (url == null) return null;
        int at = url.indexOf("/releases/tag/");
        if (at < 0) return null;
        String tag = url.substring(at + "/releases/tag/".length());
        int cut = tag.indexOf('?');
        if (cut >= 0) tag = tag.substring(0, cut);
        cut = tag.indexOf('#');
        if (cut >= 0) tag = tag.substring(0, cut);
        tag = tag.trim();
        return tag.isEmpty() ? null : tag;
    }

    /** 按发布命名规则拼接安装包地址，供 Atom 源使用。 */
    static String apkUrl(String tag, String version) {
        return "https://github.com/" + REPO + "/releases/download/" + tag + "/FlipAuto-" + version + "-release.apk";
    }

    private static String first(String source, String regex) {
        Matcher matcher = Pattern.compile(regex, Pattern.DOTALL).matcher(source);
        return matcher.find() ? matcher.group(1) : "";
    }

    /**
     * HTML 转纯文本：先还原实体，再把块级标签换成换行并去掉其余标签。
     *
     * <p>Atom 源里的正文是转义过的 HTML（{@code &lt;li&gt;}），必须先还原才能识别标签。
     */
    static String html(String source) {
        if (source == null) return "";
        String text = source.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&apos;", "'").replace("&nbsp;", " ");
        text = text.replaceAll("(?i)<br\\s*/?>", "\n")
            .replaceAll("(?i)</p>", "\n\n")
            .replaceAll("(?i)</li>", "\n")
            .replaceAll("<[^>]+>", "");
        return text.replace("&amp;", "&");
    }

    /** 去掉 {@code v} 前缀与预发布标记，只留版本数字，例如 {@code v6.1-beta} → {@code 6.1}。 */
    static String trimVersion(String tag) {
        if (tag == null) return "";
        String value = tag.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("v")) value = value.substring(1);
        int cut = value.indexOf('-');
        if (cut > 0) value = value.substring(0, cut);
        return value.trim();
    }

    /** 远端版本是否高于当前版本。 */
    static boolean isNewer(String remote, String current) {
        return compare(remote, current) > 0;
    }

    /**
     * 按数字段比较两个版本号。
     *
     * <p>缺省的段按 0 处理，因此 {@code 6.0} 与 {@code 6.0.0} 相等；数字段大于同位置的
     * 非数字段，使 {@code 6.1} 高于 {@code 6.1-beta}。
     */
    static int compare(String left, String right) {
        String[] a = segments(left), b = segments(right);
        int count = Math.max(a.length, b.length);
        for (int i = 0; i < count; i++) {
            String x = i < a.length ? a[i] : "0", y = i < b.length ? b[i] : "0";
            boolean xNumber = x.matches("\\d+"), yNumber = y.matches("\\d+");
            int result;
            if (xNumber && yNumber) result = Long.compare(Long.parseLong(x), Long.parseLong(y));
            else if (xNumber) result = 1;
            else if (yNumber) result = -1;
            else result = x.compareTo(y);
            if (result != 0) return result > 0 ? 1 : -1;
        }
        return 0;
    }

    private static String[] segments(String version) {
        if (version == null) return new String[0];
        String value = version.trim().toLowerCase(Locale.ROOT).replaceAll("^[^0-9a-z]+", "");
        if (value.isEmpty()) return new String[0];
        return value.split("[^0-9a-z]+");
    }

    /** 更新说明摘要：去掉空行与 Markdown 标记，超出长度截断。 */
    static String summary(String notes, int limit) {
        if (notes == null) return "";
        StringBuilder text = new StringBuilder();
        for (String line : notes.split("\\r?\\n")) {
            String value = line.replaceAll("^[#>*\\-+\\s]+", "").replaceAll("\\[(.*?)]\\(.*?\\)", "$1").trim();
            if (value.isEmpty()) continue;
            if (text.length() > 0) text.append('\n');
            text.append(value);
        }
        String result = text.toString();
        return result.length() <= limit ? result : result.substring(0, Math.max(0, limit - 1)).trim() + "…";
    }

    /** 安装包大小，用于在确认下载前提示。 */
    static String size(long bytes) {
        if (bytes <= 0) return "";
        if (bytes >= 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
        return Math.max(1, bytes / 1024) + " KB";
    }
}
