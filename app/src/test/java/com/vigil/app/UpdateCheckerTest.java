package com.vigil.app;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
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

    @Test public void rateLimitedApiEnrichesUpdateFromExpandedAssetsAndAtomFeed() throws Exception {
        String digest = "5ff1bc29f2643d4f5223d6e414714e6b625ddd4a1500e471c2d49b208683fbd3";
        String assetsHtml = "<ul>"
                + "<li class=\"Box-row\">"
                + "<a href=\"/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk\">Vigil.apk</a>"
                + "<span class=\"Truncate-text\">sha256:" + digest + "</span>"
                + "<clipboard-copy value=\"sha256:" + digest + "\"></clipboard-copy>"
                + "</li>"
                + "<li class=\"Box-row\">"
                + "<a href=\"/qhsailing/vigil/archive/refs/tags/v1.4.0.zip\">Source code</a>"
                + "</li>"
                + "</ul>";
        String atomXml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<feed xmlns=\"http://www.w3.org/2005/Atom\">"
                + "<entry>"
                + "<id>tag:github.com,2008:Repository/1453695403/v1.4.0</id>"
                + "<link rel=\"alternate\" type=\"text/html\" href=\"https://github.com/qhsailing/vigil/releases/tag/v1.4.0\"/>"
                + "<title>Vigil v1.4.0</title>"
                + "<content type=\"html\">&lt;h2&gt;更新内容&lt;/h2&gt;\n"
                + "&lt;ul&gt;\n"
                + "&lt;li&gt;新增启动自动检查更新与更新红点提醒。&lt;/li&gt;\n"
                + "&lt;li&gt;支持 &lt;a href=&quot;https://github.com/qhsailing/vigil/releases&quot;&gt;GitHub Releases&lt;/a&gt;。&lt;/li&gt;\n"
                + "&lt;/ul&gt;\n"
                + "&lt;h2&gt;APK SHA-256&lt;/h2&gt;\n"
                + "&lt;div&gt;&lt;pre&gt;&lt;code&gt;" + digest + "  Vigil.apk\n&lt;/code&gt;&lt;/pre&gt;&lt;/div&gt;</content>"
                + "</entry>"
                + "</feed>";

        for (int code : new int[]{403, 429}) {
            FakeConnection api = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, code);
            FakeConnection page = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                    Collections.singletonMap("Location", "/qhsailing/vigil/releases/tag/v1.4.0"),
                    null);
            FakeConnection assets = new FakeConnection(
                    UpdateChecker.RELEASE_EXPANDED_ASSETS_PREFIX + "v1.4.0", 200,
                    Collections.emptyMap(), assetsHtml);
            FakeConnection atom = new FakeConnection(
                    UpdateChecker.RELEASES_ATOM_URL, 200,
                    Collections.emptyMap(), atomXml);

            UpdateChecker.Result result = releaseClient(api, page, assets, atom).checkLatest("1.3.0");

            assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, result.status);
            assertNotNull(result.release);
            assertEquals("v1.4.0", result.release.tagName);
            assertEquals("Vigil v1.4.0", result.release.title);
            assertEquals(UpdateChecker.RELEASES_URL + "/tag/v1.4.0", result.release.releaseUrl);
            assertEquals("https://github.com/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk",
                    result.release.apkDownloadUrl);
            assertEquals(-1L, result.release.apkSizeBytes);
            assertEquals(digest, result.release.apkSha256);
            assertTrue(result.release.fromFallbackPage);
            assertTrue("Rate-limited fallback must remain downloadable in-app",
                    UpdateInstaller.canDownloadInApp(result.release));
            assertTrue(result.release.notes.contains("## 更新内容"));
            assertTrue(result.release.notes.contains("- 新增启动自动检查更新与更新红点提醒。"));
            assertTrue(result.release.notes.contains("[GitHub Releases](https://github.com/qhsailing/vigil/releases)"));
            assertFalse(page.getInstanceFollowRedirects());
            assertNull(page.getRequestProperty("If-None-Match"));
            assertTrue(api.disconnected);
            assertTrue(page.disconnected);
            assertTrue(assets.disconnected);
            assertTrue(atom.disconnected);
        }
    }

    @Test public void rateLimitedFallbackSkipsEnrichmentWhenUpToDateAndHandlesDegradedEndpoints() throws Exception {
        // Already up to date -> only /releases/latest redirect is fetched; zero extra requests attempted.
        List<String> upToDateUrls = new ArrayList<>();
        FakeConnection apiUpToDate = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 403);
        FakeConnection pageUpToDate = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                Collections.singletonMap("Location", "/qhsailing/vigil/releases/tag/v1.4.0"),
                null);
        UpdateChecker.Result upToDate = releaseClient(upToDateUrls, apiUpToDate, pageUpToDate).checkLatest("1.4.0");
        assertEquals(UpdateChecker.Status.UP_TO_DATE, upToDate.status);
        assertEquals(Arrays.asList(UpdateChecker.LATEST_RELEASE_API, UpdateChecker.LATEST_RELEASE_PAGE),
                upToDateUrls);

        // Ahead of latest -> also skips enrichment completely.
        List<String> aheadUrls = new ArrayList<>();
        FakeConnection apiAhead = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 429);
        FakeConnection pageAhead = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                Collections.singletonMap("Location", "/qhsailing/vigil/releases/tag/v1.4.0"),
                null);
        UpdateChecker.Result ahead = releaseClient(aheadUrls, apiAhead, pageAhead).checkLatest("1.5.0");
        assertEquals(UpdateChecker.Status.AHEAD_OF_LATEST, ahead.status);
        assertEquals(Arrays.asList(UpdateChecker.LATEST_RELEASE_API, UpdateChecker.LATEST_RELEASE_PAGE),
                aheadUrls);

        // Both enrichment endpoints fail -> still reports UPDATE_AVAILABLE cleanly without APK URL.
        FakeConnection api = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 403);
        FakeConnection page = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                Collections.singletonMap("Location", "/qhsailing/vigil/releases/tag/v1.4.0"),
                null);
        FakeConnection assets500 = new FakeConnection(
                UpdateChecker.RELEASE_EXPANDED_ASSETS_PREFIX + "v1.4.0", 500);
        FakeConnection atom500 = new FakeConnection(UpdateChecker.RELEASES_ATOM_URL, 500);
        UpdateChecker.Result degraded = releaseClient(api, page, assets500, atom500).checkLatest("1.3.0");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, degraded.status);
        assertEquals("v1.4.0", degraded.release.tagName);
        assertNull(degraded.release.apkDownloadUrl);
        assertFalse(degraded.release.checksumConflict);
        assertFalse(UpdateInstaller.canDownloadInApp(degraded.release));

        // Only Atom feed succeeds (expanded_assets fails) -> changelog is shown without APK URL or conflict.
        FakeConnection apiAtomOnly = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 403);
        FakeConnection pageAtomOnly = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                Collections.singletonMap("Location", "/qhsailing/vigil/releases/tag/v1.4.0"),
                null);
        FakeConnection assetsDown = new FakeConnection(
                UpdateChecker.RELEASE_EXPANDED_ASSETS_PREFIX + "v1.4.0", 503);
        FakeConnection atomUp = new FakeConnection(
                UpdateChecker.RELEASES_ATOM_URL, 200,
                Collections.emptyMap(),
                "<feed><entry>"
                        + "<link rel=\"alternate\" href=\"https://github.com/qhsailing/vigil/releases/tag/v1.4.0\"/>"
                        + "<title>Vigil v1.4.0</title>"
                        + "<content type=\"html\">&lt;p&gt;Only notes available&lt;/p&gt;</content>"
                        + "</entry></feed>");
        UpdateChecker.Result atomOnly = releaseClient(apiAtomOnly, pageAtomOnly, assetsDown, atomUp)
                .checkLatest("1.3.0");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, atomOnly.status);
        assertEquals("Only notes available", atomOnly.release.notes);
        assertNull(atomOnly.release.apkDownloadUrl);
        assertFalse(atomOnly.release.checksumConflict);

        // Expanded assets digest succeeds even if releases.atom fails -> still downloadable in-app.
        String digest = "5ff1bc29f2643d4f5223d6e414714e6b625ddd4a1500e471c2d49b208683fbd3";
        FakeConnection api2 = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 429);
        FakeConnection page2 = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                Collections.singletonMap("Location", "/qhsailing/vigil/releases/tag/v1.4.0"),
                null);
        FakeConnection assetsOk = new FakeConnection(
                UpdateChecker.RELEASE_EXPANDED_ASSETS_PREFIX + "v1.4.0", 200,
                Collections.emptyMap(),
                "<li><a href=\"/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk\">Vigil.apk</a>"
                        + "<span>sha256:" + digest + "</span></li>");
        FakeConnection atomFail = new FakeConnection(UpdateChecker.RELEASES_ATOM_URL, 503);
        UpdateChecker.Result assetsOnly = releaseClient(api2, page2, assetsOk, atomFail).checkLatest("1.3.0");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, assetsOnly.status);
        assertEquals(digest, assetsOnly.release.apkSha256);
        assertFalse(assetsOnly.release.checksumConflict);
        assertTrue(UpdateInstaller.canDownloadInApp(assetsOnly.release));

        // Conflicting SHA-256 between expanded_assets and releases.atom must fail closed with checksumConflict=true.
        String otherDigest = "1111111111111111111111111111111111111111111111111111111111111111";
        FakeConnection api3 = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 403);
        FakeConnection page3 = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                Collections.singletonMap("Location", "/qhsailing/vigil/releases/tag/v1.4.0"),
                null);
        FakeConnection assetsA = new FakeConnection(
                UpdateChecker.RELEASE_EXPANDED_ASSETS_PREFIX + "v1.4.0", 200,
                Collections.emptyMap(),
                "<li><a href=\"/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk\">Vigil.apk</a>"
                        + "<span>sha256:" + digest + "</span></li>");
        FakeConnection atomB = new FakeConnection(
                UpdateChecker.RELEASES_ATOM_URL, 200,
                Collections.emptyMap(),
                "<feed><entry>"
                        + "<link rel=\"alternate\" href=\"https://github.com/qhsailing/vigil/releases/tag/v1.4.0\"/>"
                        + "<title>Vigil v1.4.0</title>"
                        + "<content type=\"html\">&lt;pre&gt;&lt;code&gt;" + otherDigest + "  Vigil.apk&lt;/code&gt;&lt;/pre&gt;</content>"
                        + "</entry></feed>");
        UpdateChecker.Result conflict = releaseClient(api3, page3, assetsA, atomB).checkLatest("1.3.0");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, conflict.status);
        assertNull("Conflicting asset and notes SHA-256 must disable in-app download",
                conflict.release.apkSha256);
        assertTrue(conflict.release.checksumConflict);
        assertFalse(UpdateInstaller.canDownloadInApp(conflict.release));

        // Row-level digest conflict inside expanded_assets must NOT be backfilled by Atom notes,
        // and must invalidate any previously cached ETag for the same tag so API 304 cannot resurrect it.
        FakeConnection apiSeed = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 200,
                Collections.singletonMap("ETag", "W/\"pre-conflict\""),
                "{\"tag_name\":\"v1.4.0\",\"assets\":[{\"name\":\"Vigil.apk\",\"size\":1024,"
                        + "\"digest\":\"sha256:" + digest + "\","
                        + "\"browser_download_url\":\"https://github.com/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk\"}]}");
        FakeConnection apiRowConflict = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 403);
        FakeConnection pageRowConflict = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                Collections.singletonMap("Location", "/qhsailing/vigil/releases/tag/v1.4.0"),
                null);
        FakeConnection assetsRowConflict = new FakeConnection(
                UpdateChecker.RELEASE_EXPANDED_ASSETS_PREFIX + "v1.4.0", 200,
                Collections.emptyMap(),
                "<li><a href=\"/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk\">Vigil.apk</a>"
                        + "<span>sha256:" + digest + "</span><span>sha256:" + otherDigest + "</span></li>");
        FakeConnection atomMatchesOne = new FakeConnection(
                UpdateChecker.RELEASES_ATOM_URL, 200,
                Collections.emptyMap(),
                "<feed><entry>"
                        + "<link rel=\"alternate\" href=\"https://github.com/qhsailing/vigil/releases/tag/v1.4.0\"/>"
                        + "<title>Vigil v1.4.0</title>"
                        + "<content type=\"html\">&lt;pre&gt;&lt;code&gt;" + digest + "  Vigil.apk&lt;/code&gt;&lt;/pre&gt;</content>"
                        + "</entry></feed>");
        FakeConnection apiAfterConflict = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 200,
                Collections.singletonMap("ETag", "W/\"post-conflict\""),
                "{\"tag_name\":\"v1.4.0\",\"body\":\"Refreshed\"}");
        UpdateChecker.ReleaseClient conflictClient = releaseClient(
                apiSeed, apiRowConflict, pageRowConflict, assetsRowConflict, atomMatchesOne, apiAfterConflict);
        assertTrue(UpdateInstaller.canDownloadInApp(conflictClient.checkLatest("1.3.0").release));
        UpdateChecker.Result rowConflictRes = conflictClient.checkLatest("1.3.0");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, rowConflictRes.status);
        assertNull(rowConflictRes.release.apkSha256);
        assertTrue(rowConflictRes.release.checksumConflict);
        assertFalse(UpdateInstaller.canDownloadInApp(rowConflictRes.release));
        conflictClient.checkLatest("1.3.0");
        assertNull("Pre-conflict ETag must be cleared before next API call",
                apiAfterConflict.getRequestProperty("If-None-Match"));

        // Redirecting expanded_assets or atom to another route (even in the same repo) must be rejected without following.
        List<String> redirectUrls = new ArrayList<>();
        FakeConnection api4 = new FakeConnection(UpdateChecker.LATEST_RELEASE_API, 403);
        FakeConnection page4 = new FakeConnection(UpdateChecker.LATEST_RELEASE_PAGE, 302,
                Collections.singletonMap("Location", "/qhsailing/vigil/releases/tag/v1.4.0"),
                null);
        FakeConnection assetsWrongPath = new FakeConnection(
                UpdateChecker.RELEASE_EXPANDED_ASSETS_PREFIX + "v1.4.0", 302,
                Collections.singletonMap("Location", "/qhsailing/vigil/issues"),
                null);
        FakeConnection atomWrongPath = new FakeConnection(
                UpdateChecker.RELEASES_ATOM_URL, 302,
                Collections.singletonMap("Location", "/qhsailing/vigil/releases"),
                null);
        UpdateChecker.Result rejected = releaseClient(
                redirectUrls, api4, page4, assetsWrongPath, atomWrongPath).checkLatest("1.3.0");
        assertEquals(UpdateChecker.Status.UPDATE_AVAILABLE, rejected.status);
        assertNull(rejected.release.apkDownloadUrl);
        assertEquals("", rejected.release.notes);
        assertEquals(Arrays.asList(
                UpdateChecker.LATEST_RELEASE_API,
                UpdateChecker.LATEST_RELEASE_PAGE,
                UpdateChecker.RELEASE_EXPANDED_ASSETS_PREFIX + "v1.4.0",
                UpdateChecker.RELEASES_ATOM_URL), redirectUrls);
    }

    @Test public void webFallbackParserIsolatesRowsRejectsMismatchedTagsAndConvertsHtmlCleanly() {
        String digestA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String digestB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

        // Prefers Vigil.apk over other APKs, ignores comment-wrapped entire <li> rows, ignores mismatched tags.
        String html = "<ul>"
                + "<!-- <li><a href=\"/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk\">commented out</a>"
                + "<span>sha256:" + digestA + "</span></li> -->"
                + "<li><a href=\"/qhsailing/vigil/releases/download/v1.3.0/Vigil.apk\">wrong tag</a>"
                + "<span>sha256:" + digestA + "</span></li>"
                + "<li><a href=\"https://evil.example/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk\">evil</a>"
                + "<span>sha256:" + digestA + "</span></li>"
                + "<li><a href=\"/qhsailing/vigil/releases/download/v1.4.0/other.apk\">other.apk</a>"
                + "<span>sha256:" + digestA + "</span></li>"
                + "<li><!-- sha256:" + digestA + " -->"
                + "<a href=\"/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk\">Vigil.apk</a>"
                + "<span>sha256:" + digestB + "</span></li>"
                + "</ul>";
        UpdateWebFallbackParser.ExpandedApkAsset parsed =
                UpdateWebFallbackParser.parseExpandedAssetsHtml(html, "v1.4.0");
        assertNotNull(parsed);
        assertEquals("Vigil.apk", parsed.name);
        assertEquals("https://github.com/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk", parsed.downloadUrl);
        assertEquals(digestB, parsed.sha256);
        assertFalse(parsed.digestConflict);

        // A <li> containing multiple links must not bind row digest to the APK.
        String multiLinkRow = "<li>"
                + "<a href=\"/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk\">Vigil.apk</a>"
                + "<a href=\"/qhsailing/vigil/releases/download/v1.4.0/other.zip\">other.zip</a>"
                + "<span>sha256:" + digestB + "</span></li>";
        UpdateWebFallbackParser.ExpandedApkAsset multiLinkParsed =
                UpdateWebFallbackParser.parseExpandedAssetsHtml(multiLinkRow, "v1.4.0");
        assertNotNull(multiLinkParsed);
        assertNull(multiLinkParsed.sha256);
        assertFalse(multiLinkParsed.digestConflict);

        // Two conflicting digests in the same <li> row must set digestConflict=true and null sha256.
        String conflictRow = "<li><a href=\"/qhsailing/vigil/releases/download/v1.4.0/Vigil.apk\">Vigil.apk</a>"
                + "<span>sha256:" + digestA + "</span><span>sha256:" + digestB + "</span></li>";
        UpdateWebFallbackParser.ExpandedApkAsset conflictParsed =
                UpdateWebFallbackParser.parseExpandedAssetsHtml(conflictRow, "v1.4.0");
        assertNotNull(conflictParsed);
        assertNull(conflictParsed.sha256);
        assertTrue(conflictParsed.digestConflict);

        // Atom parser requires a DIRECT-child canonical alternate release link (id-only, commented,
        // or links nested inside XHTML <content> must all be ignored).
        String idOnlyAtom = "<feed><entry>"
                + "<id>tag:github.com,2008:Repository/1453695403/v1.4.0</id>"
                + "<!-- <link rel=\"alternate\" href=\"https://github.com/qhsailing/vigil/releases/tag/v1.4.0\"/> -->"
                + "<title>No link</title><content type=\"xhtml\"><div>"
                + "<link rel=\"alternate\" href=\"https://github.com/qhsailing/vigil/releases/tag/v1.4.0\"/>"
                + "<p>Spoofed</p></div></content>"
                + "</entry></feed>";
        assertNull(UpdateWebFallbackParser.parseReleaseAtomFeed(idOnlyAtom, "v1.4.0"));

        String atom = "<feed>"
                + "<entry><link rel=\"alternate\" href=\"https://github.com/qhsailing/vigil/releases/tag/v1.4.0-rc.1\"/>"
                + "<title>RC</title><content type=\"html\">&lt;p&gt;RC notes&lt;/p&gt;</content></entry>"
                + "<entry><link rel=\"alternate\" href=\"https://github.com/qhsailing/vigil/releases/tag/v1.4.0\"/>"
                + "<title>Vigil &amp; Co v1.4.0</title>"
                + "<content type=\"html\">&lt;script&gt;&lt;/style&gt;alert(1)&lt;/script&gt;"
                + "&lt;h2&gt;Updates&lt;/h2&gt;&lt;ul&gt;&lt;li&gt;&lt;p&gt;Escaped &amp;amp;lt;tag&amp;amp;gt; and &lt;code&gt;ETag&lt;/code&gt;&lt;/p&gt;&lt;/li&gt;&lt;/ul&gt;"
                + "&lt;pre&gt;&lt;code&gt;" + digestB + "  Vigil.apk\n&lt;/code&gt;&lt;/pre&gt;</content></entry>"
                + "</feed>";
        UpdateWebFallbackParser.AtomReleaseEntry entry =
                UpdateWebFallbackParser.parseReleaseAtomFeed(atom, "v1.4.0");
        assertNotNull(entry);
        assertEquals("Vigil & Co v1.4.0", entry.title);
        assertFalse(entry.rawMarkdownNotes.contains("alert(1)"));
        assertTrue(entry.rawMarkdownNotes.contains("## Updates"));
        assertTrue(entry.rawMarkdownNotes.contains("- Escaped &lt;tag&gt; and `ETag`"));
        assertEquals(digestB, UpdateInstaller.extractExpectedSha256(entry.rawMarkdownNotes, "Vigil.apk"));
        assertFalse(ReleaseNotesMarkdown.parse(entry.rawMarkdownNotes).isEmpty());

        String xhtmlAtom = "<feed><entry>"
                + "<link rel=\"alternate\" href=\"https://github.com/qhsailing/vigil/releases/tag/v1.4.0\"/>"
                + "<title>Vigil v1.4.0</title>"
                + "<content type=\"xhtml\"><div><p>Literal &lt;script&gt; text</p></div></content>"
                + "</entry></feed>";
        UpdateWebFallbackParser.AtomReleaseEntry xhtmlEntry =
                UpdateWebFallbackParser.parseReleaseAtomFeed(xhtmlAtom, "v1.4.0");
        assertNotNull(xhtmlEntry);
        assertEquals("Literal <script> text", xhtmlEntry.rawMarkdownNotes);

        // Entity decoder stays linear even on large inputs full of '&' without semicolons.
        StringBuilder amps = new StringBuilder(32768);
        for (int i = 0; i < 32768; i++) amps.append('&');
        assertEquals(32768, UpdateWebFallbackParser.decodeHtmlEntities(amps.toString()).length());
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
        return releaseClient(null, responses);
    }

    private static UpdateChecker.ReleaseClient releaseClient(List<String> requestedUrls,
            FakeConnection... responses) {
        ArrayDeque<FakeConnection> remaining = new ArrayDeque<>(Arrays.asList(responses));
        return new UpdateChecker.ReleaseClient(url -> {
            if (requestedUrls != null) {
                requestedUrls.add(url.toExternalForm());
            }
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
