package com.vigil.app;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class UpdateCheckerTest {
    @Test public void apiRevalidatesCachedReleaseAndComparesItAgainstCurrentVersion() throws Exception {
        String etag = "W/\"release-1\"";
        FakeConnection first = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 200,
                Collections.singletonMap("ETag", etag),
                "{\"tag_name\":\"v1.0.4\",\"body\":\"Release notes\"}");
        FakeConnection unchanged = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 304);
        UpdateChecker.ReleaseClient client = releaseClient(first, unchanged);

        UpdateChecker.Result update = client.checkLatest("1.0.3");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, update.status);
        assertNull(first.getRequestProperty("If-None-Match"));

        UpdateChecker.Result cached = client.checkLatest("1.0.4");
        assertEquals(UpdateChecker.Status.UP_TO_DATE, cached.status);
        assertEquals(etag, unchanged.getRequestProperty("If-None-Match"));
        assertEquals("Release notes", cached.release.notes);
        assertTrue(unchanged.disconnected);
    }

    @Test public void rateLimitedApiFallsBackToReleaseTagWithoutReadingHtml() throws Exception {
        for (int code : new int[]{403, 429}) {
            FakeConnection api = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, code);
            FakeConnection page = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                    Collections.singletonMap("Location", "/qhsailing/vigil/releases/tag/v1.0.4"),
                    null);

            UpdateChecker.Result result = releaseClient(api, page).checkLatest("1.0.3");

            assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, result.status);
            assertEquals("v1.0.4", result.release.tagName);
            assertEquals(UpdateChecker.RELEASES_URL + "/tag/v1.0.4", result.release.releaseUrl);
            assertNull(result.release.apkDownloadUrl);
            assertFalse(page.getInstanceFollowRedirects());
            assertNull(page.getRequestProperty("If-None-Match"));
            assertTrue(api.disconnected);
            assertTrue(page.disconnected);
        }
    }

    @Test public void failedFallbackDoesNotReportCachedVersionAsLatest() throws Exception {
        FakeConnection first = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 200,
                Collections.singletonMap("ETag", "\"old\""), "{\"tag_name\":\"v1.0.3\"}");
        FakeConnection api = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 403);
        FakeConnection page = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                Collections.singletonMap("Location", "https://example.org/qhsailing/vigil/releases/tag/v1.0.4"),
                null);
        UpdateChecker.ReleaseClient client = releaseClient(first, api, page);
        assertEquals(UpdateChecker.Status.UP_TO_DATE, client.checkLatest("1.0.3").status);

        UpdateChecker.Result result = client.checkLatest("1.0.3");
        assertEquals(UpdateChecker.Status.RATE_LIMITED, result.status);
        assertNull(result.release);
    }

    @Test public void apiRejectsUnsolicitedNotModifiedResponse() throws Exception {
        FakeConnection api = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 304);
        assertEquals(UpdateChecker.Status.ERROR, releaseClient(api).checkLatest("1.0.3").status);
    }

    @Test public void seededEtagCacheRevalidatesAcrossVersionUpgradesAndNotifiesObserver() throws Exception {
        String persistedEtag = "W/\"v140\"";
        UpdateChecker.ReleaseInfo persistedRelease = new UpdateChecker.ReleaseInfo(
                "v1.4.0", "Vigil v1.4.0", "Cached notes",
                "https://github.com/qhsailing/vigil/releases/tag/v1.4.0", null, -1L);
        FakeConnection notModifiedOld = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 304);
        FakeConnection notModifiedUpgraded = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 304);
        FakeConnection updated = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 200,
                Collections.singletonMap("ETag", "W/\"v150\""),
                "{\"tag_name\":\"v1.5.0\",\"body\":\"Fresh notes\"}");
        FakeConnection errorResp = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 500);
        FakeConnection afterError = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 304);

        UpdateChecker.ReleaseClient client = releaseClient(
                notModifiedOld, notModifiedUpgraded, updated, errorResp, afterError);
        final String[] observed = new String[3];
        client.setCacheObserver((url, etag, release) -> {
            observed[0] = url;
            observed[1] = etag;
            observed[2] = release == null ? null : release.tagName;
        });
        client.seedCache(UpdateChecker.LATEST_RELEASE_API, persistedEtag, persistedRelease);

        UpdateChecker.Result beforeUpgrade = client.checkLatest("1.3.0");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, beforeUpgrade.status);
        assertEquals(persistedEtag, notModifiedOld.getRequestProperty("If-None-Match"));
        assertEquals("Cached notes", beforeUpgrade.release.notes);

        // After upgrading to 1.4.0, a 304 with the same ETag evaluates to UP_TO_DATE.
        UpdateChecker.Result afterUpgrade = client.checkLatest("1.4.0");
        assertEquals(UpdateChecker.Status.UP_TO_DATE, afterUpgrade.status);
        assertEquals(persistedEtag, notModifiedUpgraded.getRequestProperty("If-None-Match"));

        // A 200 OK updates cache and notifies the persistence observer.
        UpdateChecker.Result newer = client.checkLatest("1.4.0");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, newer.status);
        assertEquals("v1.5.0", newer.release.tagName);
        assertEquals(UpdateChecker.LATEST_RELEASE_API, observed[0]);
        assertEquals("W/\"v150\"", observed[1]);
        assertEquals("v1.5.0", observed[2]);

        // Server error does not wipe the previously cached ETag/release.
        assertEquals(UpdateChecker.Status.ERROR, client.checkLatest("1.4.0").status);
        UpdateChecker.Result stillCached = client.checkLatest("1.5.0");
        assertEquals(UpdateChecker.Status.UP_TO_DATE, stillCached.status);
        assertEquals("W/\"v150\"", afterError.getRequestProperty("If-None-Match"));
    }

    @Test public void malformed200ResponsePreservesPreviouslyCachedEtagAndRelease() throws Exception {
        String validEtag = "W/\"v160\"";
        FakeConnection valid = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 200,
                Collections.singletonMap("ETag", validEtag),
                "{\"tag_name\":\"v1.6.0\",\"body\":\"Good notes\"}");
        FakeConnection malformed200 = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 200,
                Collections.singletonMap("ETag", "W/\"corrupt\""),
                "{not-valid-json");
        FakeConnection notModifiedAfterMalformed = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 304);

        UpdateChecker.ReleaseClient client = releaseClient(valid, malformed200, notModifiedAfterMalformed);
        final int[] observerCalls = {0};
        client.setCacheObserver((url, etag, release) -> observerCalls[0]++);

        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, client.checkLatest("1.3.0").status);
        assertEquals(1, observerCalls[0]);

        // Unparseable 200 OK must return ERROR without overwriting the valid ETag cache or notifying observer.
        assertEquals(UpdateChecker.Status.ERROR, client.checkLatest("1.3.0").status);
        assertEquals(1, observerCalls[0]);

        UpdateChecker.Result revalidated = client.checkLatest("1.3.0");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, revalidated.status);
        assertEquals("v1.6.0", revalidated.release.tagName);
        assertEquals("Good notes", revalidated.release.notes);
        assertEquals(validEtag, notModifiedAfterMalformed.getRequestProperty("If-None-Match"));
    }

    @Test public void versionComparisonFollowsSemVerAndIgnoresVPrefixAndBuildMetadata() {
        assertEquals(Integer.valueOf(0), UpdateChecker.compareVersions("3.8.1", "v3.8.1"));
        assertEquals(Integer.valueOf(0), UpdateChecker.compareVersions("V3.8.1+20261127", "3.8.1"));
        assertEquals(Integer.valueOf(0), UpdateChecker.compareVersions("3.8", "3.8.0"));
        assertEquals(Integer.valueOf(1), UpdateChecker.compareVersions("3.10.0", "3.9.0"));
        assertEquals(Integer.valueOf(-1), UpdateChecker.compareVersions("3.8.1", "v3.9.0"));
        assertEquals(Integer.valueOf(-1), UpdateChecker.compareVersions("3.9.0-beta.1", "3.9.0"));
        assertEquals(Integer.valueOf(1), UpdateChecker.compareVersions("3.9.0", "3.9.0-rc.1"));
        assertEquals(Integer.valueOf(-1), UpdateChecker.compareVersions("3.9.0-beta.2", "3.9.0-beta.10"));
        assertEquals(Integer.valueOf(-1), UpdateChecker.compareVersions("3.9.0-1", "3.9.0-alpha"));
        assertEquals(Integer.valueOf(-1), UpdateChecker.compareVersions("3.9.0-alpha", "3.9.0-alpha.1"));
        assertEquals(Integer.valueOf(1), UpdateChecker.compareVersions("3.9.0-beta.99999999999999999999", "3.9.0-beta.1"));
    }

    @Test public void invalidVersionsReturnNull() {
        String[] invalid = {null, "", "   ", "v", "3..1", "-1.0.0", "3.8.", "abc", "3.8.0-", "3.8.0-a..b", "9999999999999"};
        for (String version : invalid) {
            assertNull("Expected null parse for: " + version, UpdateChecker.parseVersion(version));
            assertNull("Expected null comparison for: " + version, UpdateChecker.compareVersions(version, "3.8.1"));
        }
    }

    @Test public void parseLatestReleaseDetectsUpdateAndPrefersExpectedSignedApk() {
        String json = "{"
                + "\"tag_name\": \"v3.9.0\","
                + "\"name\": \"Vigil v3.9.0\","
                + "\"draft\": false,"
                + "\"prerelease\": false,"
                + "\"html_url\": \"https://github.com/qhsailing/vigil/releases/tag/v3.9.0\","
                + "\"author\": {\"login\": \"qhsailing\", \"id\": 123},"
                + "\"body\": \"## \\u66f4\\u65b0\\u5185\\u5bb9\\r\\n- \\u65b0\\u589e\\u5173\\u4e8e\\u9875\\u9762\","
                + "\"assets\": ["
                + "  {\"name\": \"checksums.txt\", \"size\": 128, \"browser_download_url\": \"https://github.com/qhsailing/vigil/releases/download/v3.9.0/checksums.txt\"},"
                + "  {\"name\": \"other-debug.apk\", \"size\": 9999, \"browser_download_url\": \"https://github.com/qhsailing/vigil/releases/download/v3.9.0/other-debug.apk\"},"
                + "  {\"name\": \"Vigil.apk\", \"size\": 1820400, \"browser_download_url\": \"https://github.com/qhsailing/vigil/releases/download/v3.9.0/Vigil.apk\"}"
                + "]"
                + "}";

        UpdateChecker.Result result = UpdateChecker.parseLatestRelease(json, "3.8.1");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, result.status);
        assertNotNull(result.release);
        assertEquals("v3.9.0", result.release.tagName);
        assertEquals("Vigil v3.9.0", result.release.title);
        assertEquals("https://github.com/qhsailing/vigil/releases/tag/v3.9.0", result.release.releaseUrl);
        assertEquals("https://github.com/qhsailing/vigil/releases/download/v3.9.0/Vigil.apk",
                result.release.apkDownloadUrl);
        assertEquals(1820400L, result.release.apkSizeBytes);
        assertNull(result.release.apkSha256);
        assertEquals("## 更新内容\n- 新增关于页面", result.release.notes);
    }

    @Test public void parseLatestReleaseResolvesAssetDigestAndRejectsConflictingChecksums() {
        String digestA = "77906bda51cfa42ed60936ce964bf8933b13bf6b93f6ad4fb57639de08911e68";
        String digestB = "1111111111111111111111111111111111111111111111111111111111111111";

        String withAssetDigest = "{"
                + "\"tag_name\": \"v3.9.0\","
                + "\"html_url\": \"https://github.com/qhsailing/vigil/releases/tag/v3.9.0\","
                + "\"body\": \"Notes\\n" + digestA + "  Vigil.apk\","
                + "\"assets\": [{\"name\": \"Vigil.apk\", \"size\": 1820400, "
                + "\"digest\": \"sha256:" + digestA + "\", "
                + "\"browser_download_url\": \"https://github.com/qhsailing/vigil/releases/download/v3.9.0/Vigil.apk\"}]"
                + "}";
        UpdateChecker.Result matched = UpdateChecker.parseLatestRelease(withAssetDigest, "3.8.1");
        assertEquals(digestA, matched.release.apkSha256);
        assertTrue(UpdateInstaller.canDownloadInApp(matched.release));

        // Checksum past the 8,000-char display truncation limit is still parsed from raw body.
        StringBuilder longBody = new StringBuilder();
        for (int i = 0; i < 9000; i++) longBody.append('a');
        longBody.append("\\n").append(digestA).append("  Vigil.apk");
        String longNotesJson = "{"
                + "\"tag_name\": \"v3.9.0\","
                + "\"html_url\": \"https://github.com/qhsailing/vigil/releases/tag/v3.9.0\","
                + "\"body\": \"" + longBody + "\","
                + "\"assets\": [{\"name\": \"Vigil.apk\", \"size\": 1820400, "
                + "\"browser_download_url\": \"https://github.com/qhsailing/vigil/releases/download/v3.9.0/Vigil.apk\"}]"
                + "}";
        UpdateChecker.Result fromRawBody = UpdateChecker.parseLatestRelease(longNotesJson, "3.8.1");
        assertEquals(digestA, fromRawBody.release.apkSha256);

        // Conflicting asset digest vs body checksum disables in-app download.
        String conflictJson = "{"
                + "\"tag_name\": \"v3.9.0\","
                + "\"html_url\": \"https://github.com/qhsailing/vigil/releases/tag/v3.9.0\","
                + "\"body\": \"" + digestB + "  Vigil.apk\","
                + "\"assets\": [{\"name\": \"Vigil.apk\", \"size\": 1820400, "
                + "\"digest\": \"sha256:" + digestA + "\", "
                + "\"browser_download_url\": \"https://github.com/qhsailing/vigil/releases/download/v3.9.0/Vigil.apk\"}]"
                + "}";
        UpdateChecker.Result conflict = UpdateChecker.parseLatestRelease(conflictJson, "3.8.1");
        assertNull(conflict.release.apkSha256);
        assertFalse(UpdateInstaller.canDownloadInApp(conflict.release));
    }

    @Test public void parseLatestReleaseHandlesUpToDateAheadAndApkFallback() {
        String fallbackJson = "{"
                + "\"tag_name\": \"v3.8.1\","
                + "\"html_url\": \"https://github.com/qhsailing/vigil/releases/tag/v3.8.1\","
                + "\"assets\": [{\"name\": \"vigil-signed.apk\", \"size\": 1024, \"browser_download_url\": \"https://github.com/qhsailing/vigil/releases/download/v3.8.1/vigil-signed.apk\"}]"
                + "}";
        UpdateChecker.Result same = UpdateChecker.parseLatestRelease(fallbackJson, "3.8.1");
        assertEquals(UpdateChecker.Status.UP_TO_DATE, same.status);
        assertNotNull(same.release);
        assertEquals("https://github.com/qhsailing/vigil/releases/download/v3.8.1/vigil-signed.apk",
                same.release.apkDownloadUrl);

        String noApkJson = "{\"tag_name\": \"v3.8.0\", \"assets\": [{\"name\": \"notes.txt\", \"size\": 10, \"browser_download_url\": \"https://github.com/qhsailing/vigil/releases/download/v3.8.0/notes.txt\"}]}";
        UpdateChecker.Result ahead = UpdateChecker.parseLatestRelease(noApkJson, "3.8.1");
        assertEquals(UpdateChecker.Status.AHEAD_OF_LATEST, ahead.status);
        assertNotNull(ahead.release);
        assertNull(ahead.release.apkDownloadUrl);
        assertEquals(UpdateChecker.RELEASES_URL, ahead.release.releaseUrl);
    }

    @Test public void parseLatestReleaseRejectsDraftsPrereleasesUntrustedUrlsAndMalformedJson() {
        assertEquals(UpdateChecker.Status.ERROR, UpdateChecker.parseLatestRelease(
                "{\"tag_name\": \"v3.9.0\", \"draft\": true}", "3.8.1").status);
        assertEquals(UpdateChecker.Status.ERROR, UpdateChecker.parseLatestRelease(
                "{\"tag_name\": \"v3.9.0-rc.1\", \"prerelease\": true}", "3.8.1").status);

        String untrustedUrls = "{"
                + "\"tag_name\": \"v3.9.0\","
                + "\"html_url\": \"https://evil.example/phish\","
                + "\"assets\": [{\"name\": \"Vigil.apk\", \"size\": 500, \"browser_download_url\": \"https://evil.example/Vigil.apk\"}]"
                + "}";
        UpdateChecker.Result sanitized = UpdateChecker.parseLatestRelease(untrustedUrls, "3.8.1");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, sanitized.status);
        assertEquals(UpdateChecker.RELEASES_URL, sanitized.release.releaseUrl);
        assertNull(sanitized.release.apkDownloadUrl);

        assertEquals(UpdateChecker.Status.ERROR, UpdateChecker.parseLatestRelease(null, "3.8.1").status);
        assertEquals(UpdateChecker.Status.ERROR, UpdateChecker.parseLatestRelease("{bad", "3.8.1").status);
        assertEquals(UpdateChecker.Status.ERROR, UpdateChecker.parseLatestRelease("{\"tag_name\": \"v3.9.0\"} trailing", "3.8.1").status);

        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 40; i++) deep.append("{\"a\":");
        deep.append("1");
        for (int i = 0; i < 40; i++) deep.append("}");
        assertEquals(UpdateChecker.Status.ERROR, UpdateChecker.parseLatestRelease(deep.toString(), "3.8.1").status);

        StringBuilder oversized = new StringBuilder(UpdateChecker.MAX_RESPONSE_BYTES + 32);
        oversized.append("{\"tag_name\":\"v3.9.0\",\"body\":\"");
        for (int i = 0; i < UpdateChecker.MAX_RESPONSE_BYTES; i++) oversized.append('x');
        oversized.append("\"}");
        assertEquals(UpdateChecker.Status.ERROR, UpdateChecker.parseLatestRelease(oversized.toString(), "3.8.1").status);
    }

    @Test public void parseLatestReleaseTruncatesVeryLongReleaseNotes() {
        StringBuilder notes = new StringBuilder();
        for (int i = 0; i < UpdateChecker.MAX_NOTES_LENGTH + 50; i++) notes.append('a');
        String json = "{\"tag_name\": \"v3.9.0\", \"body\": \"" + notes + "\"}";
        UpdateChecker.Result result = UpdateChecker.parseLatestRelease(json, "3.8.1");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, result.status);
        assertTrue(result.release.notes.endsWith("…"));
        assertEquals(UpdateChecker.MAX_NOTES_LENGTH + 1, result.release.notes.length());
    }

    @Test public void urlChecksDocsRoutingAndEnvironmentSummaryBehaveSafely() {
        assertTrue(UpdateChecker.isSafeExternalHttpsUrl("https://github.com/qhsailing/vigil"));
        assertFalse(UpdateChecker.isSafeExternalHttpsUrl("http://github.com/qhsailing/vigil"));
        assertFalse(UpdateChecker.isSafeExternalHttpsUrl("javascript:alert(1)"));
        assertFalse(UpdateChecker.isSafeExternalHttpsUrl("https://user:pass@github.com/qhsailing/vigil"));
        assertFalse(UpdateChecker.isSafeExternalHttpsUrl("https://github.com/qhsailing/vigil bad"));

        assertTrue(UpdateChecker.isTrustedGitHubRepoUrl("https://github.com/qhsailing/vigil/releases"));
        assertFalse(UpdateChecker.isTrustedGitHubRepoUrl("https://github.com/other/repo"));
        assertFalse(UpdateChecker.isTrustedGitHubRepoUrl("https://github.com.evil.com/qhsailing/vigil"));

        assertEquals(UpdateChecker.DOCS_URL_ZH, UpdateChecker.docsUrlForLanguage("zh-CN"));
        assertEquals(UpdateChecker.DOCS_URL_ZH, UpdateChecker.docsUrlForLanguage("zh-TW"));
        assertEquals(UpdateChecker.DOCS_URL_ZH, UpdateChecker.docsUrlForLanguage("ZH"));
        assertEquals(UpdateChecker.DOCS_URL_EN, UpdateChecker.docsUrlForLanguage("en-US"));
        assertEquals(UpdateChecker.DOCS_URL_EN, UpdateChecker.docsUrlForLanguage(null));

        String xiaomi = UpdateChecker.buildEnvironmentSummary(
                "3.8.1", 52, "com.vigil.app", "17", 37,
                new HyperOsVersion.Info("HyperOS", "4.0.5.0.XOCCNXM.D02"),
                "Xiaomi", "Xiaomi 15", true, true);
        assertTrue(xiaomi.contains("App: Vigil 3.8.1 (52)"));
        assertTrue(xiaomi.contains("Package: com.vigil.app"));
        assertTrue(xiaomi.contains("Android: 17 (API 37)\nHyperOS: 4.0.5.0.XOCCNXM.D02\nDevice: Xiaomi 15"));
        assertFalse(xiaomi.contains("Xiaomi Xiaomi"));
        assertTrue(xiaomi.contains("Architecture: 64-bit"));
        assertTrue(xiaomi.contains("Direct diagnostic access: Ready"));

        String miui = UpdateChecker.buildEnvironmentSummary(
                "3.8.1", 52, "com.vigil.app", "13", 33,
                new HyperOsVersion.Info("MIUI", "V14.0.8.0.TMCCNXM"),
                "Xiaomi", "2211133C", true, false);
        assertTrue(miui.contains("Android: 13 (API 33)\nMIUI: V14.0.8.0.TMCCNXM\nDevice: Xiaomi 2211133C"));

        String pixel = UpdateChecker.buildEnvironmentSummary(
                "3.8.1", 52, "com.vigil.app", "15", 35, "Google", "Pixel 8", false, false);
        assertTrue(pixel.contains("Android: 15 (API 35)\nDevice: Google Pixel 8"));
        assertFalse(pixel.contains("HyperOS:"));
        assertFalse(pixel.contains("MIUI:"));
        assertFalse(pixel.contains("GMS unrestricted list:"));
        assertTrue(pixel.contains("Architecture: 32-bit"));
        assertTrue(pixel.contains("Direct diagnostic access: Not granted"));

        String withGuard = UpdateChecker.buildEnvironmentSummary(
                "3.8.1", 52, "com.vigil.app", "17", 37,
                new HyperOsVersion.Info("HyperOS", "4.0.5.0.XOCCNXM.D02"),
                "Xiaomi", "Xiaomi 15", true, true, "Listed");
        assertTrue(withGuard.contains("Direct diagnostic access: Ready\nGMS unrestricted list: Listed"));
    }

    private static UpdateChecker.ReleaseClient releaseClient(FakeConnection... responses) {
        ArrayDeque<FakeConnection> remaining = new ArrayDeque<>(Arrays.asList(responses));
        return new UpdateChecker.ReleaseClient(url -> {
            FakeConnection response = remaining.removeFirst();
            assertEquals(response.getURL().toExternalForm(), url.toExternalForm());
            return response;
        });
    }

    private static final class FakeConnection extends HttpURLConnection {
        private final Map<String, String> headers;
        private final String body;
        boolean disconnected;

        FakeConnection(String url, int status) throws MalformedURLException {
            this(url, status, Collections.emptyMap(), null);
        }

        FakeConnection(String url, int status, Map<String, String> headers, String body)
                throws MalformedURLException {
            super(new URL(url));
            responseCode = status;
            this.headers = headers;
            this.body = body;
        }

        @Override public int getResponseCode() { return responseCode; }
        @Override public String getHeaderField(String name) { return headers.get(name); }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }
        @Override public void connect() { }

        @Override public InputStream getInputStream() {
            assertNotNull("This response has no body to read", body);
            return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
        }
    }
}
