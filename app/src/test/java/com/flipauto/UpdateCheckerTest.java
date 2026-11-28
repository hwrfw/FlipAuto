package com.flipauto;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 发布信息解析与版本比较。 */
public class UpdateCheckerTest {
    private static final String RELEASE = "{"
        + "\"tag_name\":\"v6.1\","
        + "\"html_url\":\"https://github.com/hwrfw/FlipAuto/releases/tag/v6.1\","
        + "\"body\":\"## 更新内容\\n- 修复网速显示\\n- 新增[检查更新](https://example.com)\\n\","
        + "\"assets\":["
        + "{\"name\":\"notes.txt\",\"browser_download_url\":\"https://example.com/n.txt\",\"size\":10},"
        + "{\"name\":\"FlipAuto-6.1-release.apk\",\"browser_download_url\":\"https://example.com/a.apk\",\"size\":20300000}"
        + "]}";

    @Test public void parsesTagVersionAndNotes() {
        UpdateChecker.Release release = UpdateChecker.parse(RELEASE);
        assertEquals("v6.1", release.tag);
        assertEquals("6.1", release.version);
        assertTrue(release.notes.startsWith("## 更新内容"));
    }

    @Test public void picksApkAssetOnly() {
        UpdateChecker.Release release = UpdateChecker.parse(RELEASE);
        assertEquals("https://example.com/a.apk", release.apkUrl);
        assertEquals(20300000L, release.apkSize);
    }

    @Test public void fallsBackToReleasePageWithoutAsset() {
        UpdateChecker.Release release = UpdateChecker.parse(
            "{\"tag_name\":\"v6.2\",\"html_url\":\"https://github.com/hwrfw/FlipAuto/releases/tag/v6.2\"}");
        assertEquals("https://github.com/hwrfw/FlipAuto/releases/tag/v6.2", release.apkUrl);
        assertEquals(0L, release.apkSize);
    }

    @Test public void rejectsInvalidPayload() {
        assertNull(UpdateChecker.parse("not json"));
        assertNull(UpdateChecker.parse("{\"body\":\"没有版本号\"}"));
    }

    @Test public void trimsTagPrefixAndPrereleaseSuffix() {
        assertEquals("6.1", UpdateChecker.trimVersion("v6.1"));
        assertEquals("6.0.1", UpdateChecker.trimVersion("6.0.1-beta"));
        assertEquals("6.1", UpdateChecker.trimVersion("V6.1"));
        assertEquals("", UpdateChecker.trimVersion(null));
    }

    @Test public void comparesNumericSegments() {
        assertTrue(UpdateChecker.compare("6.1", "6.0") > 0);
        assertTrue(UpdateChecker.compare("6.0", "6.1") < 0);
        assertEquals(0, UpdateChecker.compare("6.0", "6.0.0"));
        assertTrue(UpdateChecker.compare("6.0.10", "6.0.9") > 0);
        assertTrue(UpdateChecker.compare("10.0", "9.9") > 0);
    }

    @Test public void releaseBeatsItsPrerelease() {
        assertTrue(UpdateChecker.compare("6.1", "6.1-beta") > 0);
        assertTrue(UpdateChecker.compare("6.1-beta", "6.1") < 0);
    }

    @Test public void detectsNewerOnlyWhenAhead() {
        assertTrue(UpdateChecker.isNewer("6.1", "6.0"));
        assertFalse(UpdateChecker.isNewer("6.0", "6.0"));
        assertFalse(UpdateChecker.isNewer("5.9", "6.0"));
    }

    @Test public void summarizesMarkdown() {
        String notes = UpdateChecker.summary("## 更新内容\n\n- 修复网速\n- 新增[检查更新](https://example.com)\n", 100);
        assertEquals("更新内容\n修复网速\n新增检查更新", notes);
    }

    @Test public void truncatesLongNotes() {
        String notes = UpdateChecker.summary("一".repeat(50), 10);
        assertEquals(10, notes.length());
        assertTrue(notes.endsWith("…"));
    }

    @Test public void formatsAssetSize() {
        assertEquals("19.4 MB", UpdateChecker.size(20300000));
        assertEquals("512 KB", UpdateChecker.size(524288));
        assertEquals("", UpdateChecker.size(0));
    }

    /** 真实 Atom 源的结构：feed 级 link 不带 tag，条目级 link 指向 releases/tag。 */
    private static final String FEED = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
        + "<feed xmlns=\"http://www.w3.org/2005/Atom\">\n"
        + "<link type=\"text/html\" rel=\"alternate\" href=\"https://github.com/hwrfw/FlipAuto/releases\"/>\n"
        + "<entry>\n"
        + "<id>tag:github.com,2008:Repository/1441005459/v6.2</id>\n"
        + "<link rel=\"alternate\" type=\"text/html\" href=\"https://github.com/hwrfw/FlipAuto/releases/tag/v6.2\"/>\n"
        + "<title>FlipAuto 6.2</title>\n"
        + "<content type=\"html\">&lt;h3&gt;修复&lt;/h3&gt;\n&lt;ul&gt;\n&lt;li&gt;更新检查改用备用通道&lt;/li&gt;\n&lt;/ul&gt;</content>\n"
        + "</entry>\n"
        + "<entry>\n"
        + "<link rel=\"alternate\" href=\"https://github.com/hwrfw/FlipAuto/releases/tag/v6.1\"/>\n"
        + "<title>FlipAuto 6.1</title>\n"
        + "</entry>\n"
        + "</feed>";

    @Test public void parsesLatestFeedEntry() {
        UpdateChecker.Release release = UpdateChecker.parseFeed(FEED);
        assertEquals("v6.2", release.tag);
        assertEquals("6.2", release.version);
        assertEquals("https://github.com/hwrfw/FlipAuto/releases/tag/v6.2", release.pageUrl);
    }

    @Test public void feedBuildsDownloadUrlFromNamingRule() {
        UpdateChecker.Release release = UpdateChecker.parseFeed(FEED);
        assertEquals("https://github.com/hwrfw/FlipAuto/releases/download/v6.2/FlipAuto-6.2-release.apk", release.apkUrl);
        assertEquals(0L, release.apkSize);
    }

    @Test public void feedContentBecomesPlainNotes() {
        UpdateChecker.Release release = UpdateChecker.parseFeed(FEED);
        assertEquals("修复\n更新检查改用备用通道", release.notes);
    }

    @Test public void rejectsFeedWithoutEntry() {
        assertNull(UpdateChecker.parseFeed("<feed></feed>"));
        assertNull(UpdateChecker.parseFeed("<entry><title>没有链接</title></entry>"));
        assertNull(UpdateChecker.parseFeed(null));
    }

    @Test public void extractsTagFromReleaseUrl() {
        assertEquals("v6.1", UpdateChecker.tagFromUrl("https://github.com/hwrfw/FlipAuto/releases/tag/v6.1"));
        assertEquals("v6.1", UpdateChecker.tagFromUrl("https://github.com/hwrfw/FlipAuto/releases/tag/v6.1?expanded=true"));
        assertNull(UpdateChecker.tagFromUrl("https://github.com/hwrfw/FlipAuto/releases"));
        assertNull(UpdateChecker.tagFromUrl(null));
    }

    @Test public void decodesEscapedHtml() {
        String text = UpdateChecker.html("&lt;p&gt;修复&lt;/p&gt;&lt;li&gt;问题&lt;/li&gt;");
        assertFalse(text.contains("<"));
        assertTrue(text.contains("修复"));
        assertTrue(text.contains("问题"));
        assertEquals("a & b", UpdateChecker.html("a &amp; b"));
    }
}
