package com.vigil.app;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Foreground GitHub Releases update checker (launch auto-check and manual check),
 * version comparator, bounded JSON parser, and diagnostic environment formatter.
 */
final class UpdateChecker {
    static final String REPO_URL = "https://github.com/qhsailing/vigil";
    static final String RELEASES_URL = "https://github.com/qhsailing/vigil/releases";
    static final String ISSUES_URL = "https://github.com/qhsailing/vigil/issues";
    static final String DOCS_URL_EN = "https://github.com/qhsailing/vigil/blob/main/README.md";
    static final String DOCS_URL_ZH = "https://github.com/qhsailing/vigil/blob/main/README.zh-CN.md";
    static final String UPSTREAM_URL = "https://github.com/ReedGAOOO/FCMGuard-HyperOS";
    static final String LATEST_RELEASE_API = "https://api.github.com/repos/qhsailing/vigil/releases/latest";
    static final String LATEST_RELEASE_PAGE = RELEASES_URL + "/latest";
    static final String RELEASE_EXPANDED_ASSETS_PREFIX = RELEASES_URL + "/expanded_assets/";
    static final String RELEASES_ATOM_URL = RELEASES_URL + ".atom";
    static final String EXPECTED_APK_NAME = "Vigil.apk";
    static final int MAX_RESPONSE_BYTES = 262144;
    static final int MAX_NOTES_LENGTH = 8000;
    static final int MAX_REDIRECTS = 3;
    private static final int MAX_JSON_DEPTH = 32;
    private static final int CONNECT_TIMEOUT_MS = 8000;
    private static final int READ_TIMEOUT_MS = 8000;
    private static final String RELEASE_TAG_PATH = "/qhsailing/vigil/releases/tag/";
    private static final ReleaseClient RELEASE_CLIENT =
            new ReleaseClient(url -> (HttpURLConnection) url.openConnection());

    enum Status {
        UPDATE_AVAILABLE,
        UP_TO_DATE,
        AHEAD_OF_LATEST,
        OFFLINE,
        RATE_LIMITED,
        ERROR
    }

    static final class ReleaseInfo {
        final String tagName;
        final String title;
        final String notes;
        final String releaseUrl;
        final String apkDownloadUrl;
        final long apkSizeBytes;
        final String apkSha256;
        final boolean fromFallbackPage;
        final boolean checksumConflict;

        ReleaseInfo(String tagName, String title, String notes, String releaseUrl,
                String apkDownloadUrl, long apkSizeBytes) {
            this(tagName, title, notes, releaseUrl, apkDownloadUrl, apkSizeBytes, null, false, false);
        }

        ReleaseInfo(String tagName, String title, String notes, String releaseUrl,
                String apkDownloadUrl, long apkSizeBytes, String apkSha256) {
            this(tagName, title, notes, releaseUrl, apkDownloadUrl, apkSizeBytes, apkSha256, false, false);
        }

        ReleaseInfo(String tagName, String title, String notes, String releaseUrl,
                String apkDownloadUrl, long apkSizeBytes, String apkSha256, boolean fromFallbackPage) {
            this(tagName, title, notes, releaseUrl, apkDownloadUrl, apkSizeBytes, apkSha256,
                    fromFallbackPage, false);
        }

        ReleaseInfo(String tagName, String title, String notes, String releaseUrl,
                String apkDownloadUrl, long apkSizeBytes, String apkSha256,
                boolean fromFallbackPage, boolean checksumConflict) {
            this.tagName = tagName;
            this.title = title;
            this.notes = notes;
            this.releaseUrl = releaseUrl;
            this.apkDownloadUrl = apkDownloadUrl;
            this.apkSizeBytes = apkSizeBytes;
            this.apkSha256 = apkSha256;
            this.fromFallbackPage = fromFallbackPage;
            this.checksumConflict = checksumConflict;
        }
    }

    static final class Result {
        final Status status;
        final ReleaseInfo release;

        Result(Status status, ReleaseInfo release) {
            this.status = status;
            this.release = release;
        }

        static Result offline() {
            return new Result(Status.OFFLINE, null);
        }

        static Result rateLimited() {
            return new Result(Status.RATE_LIMITED, null);
        }

        static Result error() {
            return new Result(Status.ERROR, null);
        }
    }

    static final class ParsedVersion {
        final int[] core;
        final String[] preRelease;

        ParsedVersion(int[] core, String[] preRelease) {
            this.core = core;
            this.preRelease = preRelease;
        }
    }

    private UpdateChecker() { }

    static Result checkLatest(Context context, String currentVersion) {
        if (context == null || currentVersion == null || currentVersion.trim().isEmpty()) {
            return Result.error();
        }
        if (!NetworkProbe.online(context)) {
            return Result.offline();
        }
        return RELEASE_CLIENT.checkLatest(currentVersion);
    }

    static void configurePersistentCache(String url, String etag, ReleaseInfo release,
            ReleaseClient.CacheObserver observer) {
        RELEASE_CLIENT.setCacheObserver(observer);
        if (url != null && etag != null && release != null) {
            RELEASE_CLIENT.seedCache(url, etag, release);
        }
    }

    static void clearClientCacheForTest() {
        RELEASE_CLIENT.clearCacheForTest();
    }

    interface ConnectionFactory {
        HttpURLConnection open(URL url) throws IOException;
    }

    static final class ReleaseClient {
        interface CacheObserver {
            void onCacheUpdated(String url, String etag, ReleaseInfo release);
        }

        private final ConnectionFactory connections;
        private String cachedUrl;
        private String cachedEtag;
        private ReleaseInfo cachedRelease;
        private CacheObserver cacheObserver;

        ReleaseClient(ConnectionFactory connections) {
            this.connections = connections;
        }

        synchronized void setCacheObserver(CacheObserver observer) {
            this.cacheObserver = observer;
        }

        synchronized void seedCache(String url, String etag, ReleaseInfo release) {
            if (url == null || url.trim().isEmpty() || etag == null || etag.trim().isEmpty() || release == null) {
                return;
            }
            if (cachedEtag == null && cachedRelease == null) {
                cachedUrl = url.trim();
                cachedEtag = etag.trim();
                cachedRelease = release;
            }
        }

        synchronized void clearCacheForTest() {
            cachedUrl = null;
            cachedEtag = null;
            cachedRelease = null;
            cacheObserver = null;
        }

        synchronized Result checkLatest(String currentVersion) {
            String userAgent = buildUserAgent(currentVersion);
            Result result = checkApi(userAgent, currentVersion);
            if (result.status != Status.RATE_LIMITED) {
                return result;
            }
            Result fallback = checkReleasePage(userAgent, currentVersion);
            return fallback.status == Status.ERROR ? result : fallback;
        }

        private Result checkApi(String userAgent, String currentVersion) {
            URL currentUrl;
            try {
                currentUrl = new URL(LATEST_RELEASE_API);
            } catch (MalformedURLException e) {
                return Result.error();
            }
            for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
                if (!isAllowedApiUrl(currentUrl)) {
                    return Result.error();
                }
                HttpURLConnection connection = null;
                try {
                    connection = connections.open(currentUrl);
                    configureConnection(connection, userAgent);
                    connection.setRequestProperty("Accept", "application/vnd.github+json");
                    connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
                    String requestUrl = currentUrl.toExternalForm();
                    boolean revalidate = cachedEtag != null && cachedRelease != null && requestUrl.equals(cachedUrl);
                    if (revalidate) {
                        connection.setRequestProperty("If-None-Match", cachedEtag);
                    }

                    int code = connection.getResponseCode();
                    if (UpdateHttp.isRedirectStatus(code)) {
                        String location = connection.getHeaderField("Location");
                        if (location == null || location.trim().isEmpty() || redirect == MAX_REDIRECTS) {
                            return Result.error();
                        }
                        currentUrl = new URL(currentUrl, location.trim());
                        continue;
                    }
                    if (code == 403 || code == 429) {
                        return Result.rateLimited();
                    }
                    if (code == HttpURLConnection.HTTP_NOT_MODIFIED && revalidate) {
                        return compareRelease(cachedRelease, currentVersion);
                    }
                    if (code != HttpURLConnection.HTTP_OK
                            || connection.getContentLengthLong() > MAX_RESPONSE_BYTES) {
                        return Result.error();
                    }
                    String body = readBoundedUtf8(connection.getInputStream(), MAX_RESPONSE_BYTES);
                    Result result = parseLatestRelease(body, currentVersion);
                    if (result.release != null) {
                        String etag = asNonEmptyString(connection.getHeaderField("ETag"));
                        cachedUrl = requestUrl;
                        cachedRelease = result.release;
                        cachedEtag = etag;
                        CacheObserver observer = cacheObserver;
                        if (observer != null) {
                            try {
                                observer.onCacheUpdated(cachedUrl, cachedEtag, cachedRelease);
                            } catch (RuntimeException ignored) { }
                        }
                    }
                    return result;
                } catch (IOException | RuntimeException e) {
                    return Result.error();
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
            return Result.error();
        }

        private Result checkReleasePage(String userAgent, String currentVersion) {
            String tagName;
            String releaseUrl;
            HttpURLConnection connection = null;
            try {
                URL latestPage = new URL(LATEST_RELEASE_PAGE);
                connection = connections.open(latestPage);
                configureConnection(connection, userAgent);
                if (!UpdateHttp.isRedirectStatus(connection.getResponseCode())) {
                    return Result.error();
                }
                String location = asNonEmptyString(connection.getHeaderField("Location"));
                if (location == null) {
                    return Result.error();
                }
                URL releasePage = new URL(latestPage, location);
                releaseUrl = releasePage.toExternalForm();
                String path = releasePage.toURI().getPath();
                if (!isTrustedGitHubRepoUrl(releaseUrl) || releasePage.getQuery() != null
                        || releasePage.getRef() != null || !path.startsWith(RELEASE_TAG_PATH)) {
                    return Result.error();
                }
                tagName = path.substring(RELEASE_TAG_PATH.length());
                if (!tagName.matches("[0-9A-Za-z.+-]+") || tagName.contains("..")) {
                    return Result.error();
                }
            } catch (IOException | URISyntaxException | RuntimeException e) {
                return Result.error();
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }

            Integer comparison = compareVersions(tagName, currentVersion);
            if (comparison == null) {
                return Result.error();
            }
            if (comparison <= 0) {
                return compareRelease(
                        new ReleaseInfo(tagName, tagName, "", releaseUrl, null, -1L, null, true),
                        currentVersion);
            }

            // Enrich rate-limited updates from rate-limit-free GitHub web endpoints so changelog
            // notes and verified in-app APK downloads still work behind shared VPN/proxy IPs.
            String expectedAssetsPath = "/qhsailing/vigil/releases/expanded_assets/" + tagName;
            String assetsHtml = fetchTrustedGitHubText(
                    RELEASE_EXPANDED_ASSETS_PREFIX + tagName, expectedAssetsPath, userAgent, "text/html");
            UpdateWebFallbackParser.ExpandedApkAsset asset =
                    UpdateWebFallbackParser.parseExpandedAssetsHtml(assetsHtml, tagName);

            String atomXml = fetchTrustedGitHubText(
                    RELEASES_ATOM_URL, "/qhsailing/vigil/releases.atom",
                    userAgent, "application/atom+xml, application/xml");
            UpdateWebFallbackParser.AtomReleaseEntry atomEntry =
                    UpdateWebFallbackParser.parseReleaseAtomFeed(atomXml, tagName);

            String title = (atomEntry != null && atomEntry.title != null && !atomEntry.title.isEmpty())
                    ? atomEntry.title : tagName;
            String rawBody = atomEntry != null ? atomEntry.rawMarkdownNotes : null;
            String notes = sanitizeNotes(rawBody);
            String apkDownloadUrl = asset != null ? asset.downloadUrl : null;
            UpdateInstaller.Sha256Resolution sha256Resolution = asset == null
                    ? new UpdateInstaller.Sha256Resolution(null, false)
                    : UpdateInstaller.resolveReleaseApkSha256Detailed(
                            asset.sha256, asset.digestConflict, rawBody, asset.name);
            if (sha256Resolution.conflict && cachedRelease != null
                    && tagName.equals(cachedRelease.tagName)) {
                // Invalidate pre-conflict ETag cache so a later API 304 cannot resurrect it.
                cachedUrl = null;
                cachedEtag = null;
                cachedRelease = null;
                CacheObserver observer = cacheObserver;
                if (observer != null) {
                    try {
                        observer.onCacheUpdated(null, null, null);
                    } catch (RuntimeException ignored) { }
                }
            }
            return compareRelease(
                    new ReleaseInfo(tagName, title, notes, releaseUrl, apkDownloadUrl, -1L,
                            sha256Resolution.sha256, true, sha256Resolution.conflict),
                    currentVersion);
        }

        private String fetchTrustedGitHubText(String initialUrl, String expectedExactPath,
                String userAgent, String acceptHeader) {
            URL currentUrl;
            try {
                currentUrl = new URL(initialUrl);
            } catch (MalformedURLException e) {
                return null;
            }
            for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
                if (!isAllowedExactGitHubPath(currentUrl, expectedExactPath)) {
                    return null;
                }
                HttpURLConnection connection = null;
                try {
                    connection = connections.open(currentUrl);
                    configureConnection(connection, userAgent);
                    if (acceptHeader != null) {
                        connection.setRequestProperty("Accept", acceptHeader);
                    }
                    int code = connection.getResponseCode();
                    if (UpdateHttp.isRedirectStatus(code)) {
                        String location = asNonEmptyString(connection.getHeaderField("Location"));
                        if (location == null || redirect == MAX_REDIRECTS) {
                            return null;
                        }
                        currentUrl = new URL(currentUrl, location);
                        continue;
                    }
                    if (code != HttpURLConnection.HTTP_OK
                            || connection.getContentLengthLong() > MAX_RESPONSE_BYTES) {
                        return null;
                    }
                    return readBoundedUtf8(connection.getInputStream(), MAX_RESPONSE_BYTES);
                } catch (IOException | RuntimeException e) {
                    return null;
                } finally {
                    if (connection != null) {
                        connection.disconnect();
                    }
                }
            }
            return null;
        }

        private static boolean isAllowedExactGitHubPath(URL url, String expectedExactPath) {
            if (url == null || expectedExactPath == null) return false;
            if (!isTrustedGitHubRepoUrl(url.toExternalForm())) return false;
            if (url.getQuery() != null || url.getRef() != null) return false;
            try {
                return expectedExactPath.equals(url.toURI().getRawPath());
            } catch (URISyntaxException e) {
                return false;
            }
        }
    }

    private static void configureConnection(HttpURLConnection connection, String userAgent)
            throws IOException {
        UpdateHttp.configureGetConnection(connection, userAgent, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
    }

    static Result parseLatestRelease(String rawJson, String currentVersion) {
        if (rawJson == null || currentVersion == null || rawJson.length() > MAX_RESPONSE_BYTES) {
            return Result.error();
        }
        Object parsed = JsonParser.parse(rawJson);
        if (!(parsed instanceof Map<?, ?>)) {
            return Result.error();
        }
        Map<?, ?> root = (Map<?, ?>) parsed;
        if (Boolean.TRUE.equals(root.get("draft")) || Boolean.TRUE.equals(root.get("prerelease"))) {
            return Result.error();
        }
        String tagName = asNonEmptyString(root.get("tag_name"));
        if (tagName == null) {
            return Result.error();
        }
        String title = asNonEmptyString(root.get("name"));
        if (title == null) {
            title = tagName;
        }
        String releaseUrl = asNonEmptyString(root.get("html_url"));
        if (!isTrustedGitHubRepoUrl(releaseUrl)) {
            releaseUrl = RELEASES_URL;
        }
        String rawBody = asString(root.get("body"));
        String notes = sanitizeNotes(rawBody);

        String apkName = null;
        String apkDownloadUrl = null;
        long apkSizeBytes = -1L;
        String apkAssetDigest = null;
        Object assetsObj = root.get("assets");
        if (assetsObj instanceof List<?>) {
            String fallbackName = null;
            String fallbackUrl = null;
            long fallbackSize = -1L;
            String fallbackDigest = null;
            for (Object item : (List<?>) assetsObj) {
                if (!(item instanceof Map<?, ?>)) continue;
                Map<?, ?> asset = (Map<?, ?>) item;
                String name = asNonEmptyString(asset.get("name"));
                String downloadUrl = asNonEmptyString(asset.get("browser_download_url"));
                if (name == null || !isTrustedGitHubRepoUrl(downloadUrl)) continue;
                long size = asNonNegativeLong(asset.get("size"));
                String digest = UpdateInstaller.parseAssetSha256Digest(asNonEmptyString(asset.get("digest")));
                if (EXPECTED_APK_NAME.equalsIgnoreCase(name)) {
                    apkName = name;
                    apkDownloadUrl = downloadUrl;
                    apkSizeBytes = size;
                    apkAssetDigest = digest;
                    break;
                }
                if (fallbackUrl == null && name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    fallbackName = name;
                    fallbackUrl = downloadUrl;
                    fallbackSize = size;
                    fallbackDigest = digest;
                }
            }
            if (apkDownloadUrl == null && fallbackUrl != null) {
                apkName = fallbackName;
                apkDownloadUrl = fallbackUrl;
                apkSizeBytes = fallbackSize;
                apkAssetDigest = fallbackDigest;
            }
        }

        UpdateInstaller.Sha256Resolution sha256Resolution = apkDownloadUrl == null
                ? new UpdateInstaller.Sha256Resolution(null, false)
                : UpdateInstaller.resolveReleaseApkSha256Detailed(apkAssetDigest, false, rawBody, apkName);
        ReleaseInfo info = new ReleaseInfo(tagName, title, notes, releaseUrl, apkDownloadUrl,
                apkSizeBytes, sha256Resolution.sha256, false, sha256Resolution.conflict);
        return compareRelease(info, currentVersion);
    }

    private static Result compareRelease(ReleaseInfo info, String currentVersion) {
        Integer comparison = compareVersions(info.tagName, currentVersion);
        if (comparison == null) return Result.error();
        if (comparison > 0) return new Result(Status.UPDATE_AVAILABLE, info);
        if (comparison < 0) return new Result(Status.AHEAD_OF_LATEST, info);
        return new Result(Status.UP_TO_DATE, info);
    }

    static ParsedVersion parseVersion(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        int plus = s.indexOf('+');
        if (plus >= 0) {
            s = s.substring(0, plus);
        }
        if (s.isEmpty()) return null;

        int dash = s.indexOf('-');
        String corePart = dash >= 0 ? s.substring(0, dash) : s;
        String prePart = dash >= 0 ? s.substring(dash + 1) : null;
        if (corePart.isEmpty() || corePart.startsWith(".") || corePart.endsWith(".")) {
            return null;
        }
        String[] rawCore = corePart.split("\\.", -1);
        int[] core = new int[rawCore.length];
        for (int i = 0; i < rawCore.length; i++) {
            String segment = rawCore[i];
            if (!isAsciiDigits(segment)) return null;
            try {
                core[i] = Integer.parseInt(segment);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        String[] preRelease = null;
        if (prePart != null) {
            if (prePart.isEmpty() || prePart.startsWith(".") || prePart.endsWith(".")) {
                return null;
            }
            preRelease = prePart.split("\\.", -1);
            for (String segment : preRelease) {
                if (segment.isEmpty()) return null;
                for (int i = 0; i < segment.length(); i++) {
                    char ch = segment.charAt(i);
                    if (ch <= ' ' || ch >= 0x7F) return null;
                }
            }
        }
        return new ParsedVersion(core, preRelease);
    }

    static Integer compareVersions(String left, String right) {
        ParsedVersion a = parseVersion(left);
        ParsedVersion b = parseVersion(right);
        if (a == null || b == null) return null;

        int maxCore = Math.max(a.core.length, b.core.length);
        for (int i = 0; i < maxCore; i++) {
            int av = i < a.core.length ? a.core[i] : 0;
            int bv = i < b.core.length ? b.core[i] : 0;
            if (av != bv) {
                return Integer.compare(av, bv);
            }
        }

        if (a.preRelease == null && b.preRelease == null) return 0;
        if (a.preRelease == null) return 1;
        if (b.preRelease == null) return -1;

        int common = Math.min(a.preRelease.length, b.preRelease.length);
        for (int i = 0; i < common; i++) {
            String pa = a.preRelease[i];
            String pb = b.preRelease[i];
            if (pa.equals(pb)) continue;
            boolean numA = isAsciiDigits(pa);
            boolean numB = isAsciiDigits(pb);
            if (numA && numB) {
                int cmp = compareDecimalStrings(pa, pb);
                if (cmp != 0) return cmp;
            } else if (numA != numB) {
                return numA ? -1 : 1;
            } else {
                int cmp = pa.compareTo(pb);
                if (cmp != 0) return cmp < 0 ? -1 : 1;
            }
        }
        return Integer.compare(a.preRelease.length, b.preRelease.length);
    }

    static boolean isSafeExternalHttpsUrl(String url) {
        if (url == null || !url.startsWith("https://")) return false;
        for (int i = 0; i < url.length(); i++) {
            char ch = url.charAt(i);
            if (ch <= ' ' || ch == 0x7F) return false;
        }
        try {
            URL parsed = new URL(url);
            return "https".equalsIgnoreCase(parsed.getProtocol())
                    && parsed.getHost() != null
                    && !parsed.getHost().isEmpty()
                    && parsed.getUserInfo() == null;
        } catch (MalformedURLException e) {
            return false;
        }
    }

    static boolean isTrustedGitHubRepoUrl(String url) {
        if (!isSafeExternalHttpsUrl(url)) return false;
        try {
            URL parsed = new URL(url);
            if (!"github.com".equalsIgnoreCase(parsed.getHost())) return false;
            int port = parsed.getPort();
            if (port != -1 && port != 443) return false;
            String path = parsed.getPath();
            return "/qhsailing/vigil".equals(path)
                    || (path != null && path.startsWith("/qhsailing/vigil/"));
        } catch (MalformedURLException e) {
            return false;
        }
    }

    static String docsUrlForLanguage(String languageTag) {
        if (languageTag != null && languageTag.toLowerCase(Locale.ROOT).startsWith("zh")) {
            return DOCS_URL_ZH;
        }
        return DOCS_URL_EN;
    }

    static String buildEnvironmentSummary(String versionName, int versionCode, String packageName,
            String androidRelease, int sdkInt, String manufacturer, String model,
            boolean is64Bit, boolean directAccessReady) {
        return buildEnvironmentSummary(versionName, versionCode, packageName,
                androidRelease, sdkInt, null, manufacturer, model, is64Bit, directAccessReady);
    }

    static String buildEnvironmentSummary(String versionName, int versionCode, String packageName,
            String androidRelease, int sdkInt, HyperOsVersion.Info osInfo,
            String manufacturer, String model, boolean is64Bit, boolean directAccessReady) {
        return buildEnvironmentSummary(versionName, versionCode, packageName,
                androidRelease, sdkInt, osInfo, manufacturer, model, is64Bit, directAccessReady, null);
    }

    static String buildEnvironmentSummary(String versionName, int versionCode, String packageName,
            String androidRelease, int sdkInt, HyperOsVersion.Info osInfo,
            String manufacturer, String model, boolean is64Bit, boolean directAccessReady,
            String gmsFreezeGuardSummary) {
        String safeVersion = nonEmptyOrFallback(versionName, "unknown");
        String safePackage = nonEmptyOrFallback(packageName, "com.vigil.app");
        String safeAndroid = nonEmptyOrFallback(androidRelease, "unknown");
        String device = formatDeviceName(manufacturer, model);
        StringBuilder summary = new StringBuilder();
        summary.append("App: Vigil ").append(safeVersion).append(" (").append(versionCode).append(")\n")
                .append("Package: ").append(safePackage).append('\n')
                .append("Android: ").append(safeAndroid).append(" (API ").append(sdkInt).append(")\n");
        if (osInfo != null) {
            String osLine = osInfo.formatLine();
            if (osLine != null && !osLine.trim().isEmpty()) {
                summary.append(osLine).append('\n');
            }
        }
        summary.append("Device: ").append(device).append('\n')
                .append("Architecture: ").append(is64Bit ? "64-bit" : "32-bit").append('\n')
                .append("Direct diagnostic access: ").append(directAccessReady ? "Ready" : "Not granted");
        if (gmsFreezeGuardSummary != null && !gmsFreezeGuardSummary.trim().isEmpty()) {
            summary.append('\n').append("GMS unrestricted list: ").append(gmsFreezeGuardSummary.trim());
        }
        return summary.toString();
    }

    private static String formatDeviceName(String manufacturer, String model) {
        String cleanMaker = manufacturer == null ? "" : manufacturer.trim();
        String cleanModel = model == null ? "" : model.trim();
        if (cleanMaker.isEmpty() && cleanModel.isEmpty()) return "Unknown";
        if (cleanMaker.isEmpty()) return cleanModel;
        if (cleanModel.isEmpty()) return cleanMaker;
        if (cleanModel.toLowerCase(Locale.ROOT).startsWith(cleanMaker.toLowerCase(Locale.ROOT))) {
            return cleanModel;
        }
        return cleanMaker + " " + cleanModel;
    }

    private static String nonEmptyOrFallback(String value, String fallback) {
        if (value == null) return fallback;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? fallback : trimmed;
    }

    private static boolean isAllowedApiUrl(URL url) {
        if (url == null || !"https".equalsIgnoreCase(url.getProtocol()) || url.getUserInfo() != null) {
            return false;
        }
        int port = url.getPort();
        if (port != -1 && port != 443) return false;
        String host = url.getHost();
        if (host == null) return false;
        String lowerHost = host.toLowerCase(Locale.ROOT);
        String path = url.getPath();
        if ("api.github.com".equals(lowerHost)) {
            return path != null && (path.startsWith("/repos/qhsailing/vigil/releases")
                    || path.startsWith("/repositories/"));
        }
        if ("github.com".equals(lowerHost)) {
            return path != null && path.startsWith("/qhsailing/vigil/");
        }
        return false;
    }

    private static String buildUserAgent(String currentVersion) {
        StringBuilder clean = new StringBuilder();
        if (currentVersion != null) {
            for (int i = 0; i < currentVersion.length() && clean.length() < 32; i++) {
                char ch = currentVersion.charAt(i);
                if (ch > ' ' && ch < 0x7F) clean.append(ch);
            }
        }
        String ver = clean.length() == 0 ? "unknown" : clean.toString();
        return "Vigil/" + ver + " (+" + REPO_URL + ")";
    }

    private static String readBoundedUtf8(InputStream input, int maxBytes) throws IOException {
        if (input == null) return null;
        try (InputStream stream = input) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int total = 0;
            int count;
            while ((count = stream.read(chunk)) != -1) {
                total += count;
                if (total > maxBytes) {
                    return null;
                }
                buffer.write(chunk, 0, count);
            }
            return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String sanitizeNotes(String raw) {
        if (raw == null) return "";
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (normalized.length() > MAX_NOTES_LENGTH) {
            return normalized.substring(0, MAX_NOTES_LENGTH).trim() + "…";
        }
        return normalized;
    }

    private static String asString(Object value) {
        return value instanceof String ? (String) value : null;
    }

    private static String asNonEmptyString(Object value) {
        if (!(value instanceof String)) return null;
        String trimmed = ((String) value).trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static long asNonNegativeLong(Object value) {
        if (value instanceof Number) {
            long val = ((Number) value).longValue();
            return val >= 0L ? val : -1L;
        }
        return -1L;
    }

    private static boolean isAsciiDigits(String text) {
        if (text == null || text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch < '0' || ch > '9') return false;
        }
        return true;
    }

    private static int compareDecimalStrings(String a, String b) {
        String sa = stripLeadingZeros(a);
        String sb = stripLeadingZeros(b);
        if (sa.length() != sb.length()) {
            return sa.length() < sb.length() ? -1 : 1;
        }
        int cmp = sa.compareTo(sb);
        return cmp == 0 ? 0 : (cmp < 0 ? -1 : 1);
    }

    private static String stripLeadingZeros(String digits) {
        int index = 0;
        int last = digits.length() - 1;
        while (index < last && digits.charAt(index) == '0') {
            index++;
        }
        return digits.substring(index);
    }

    /** Bounded, dependency-free JSON parser supporting RFC 8259 values. */
    private static final class JsonParser extends JsonScanner {
        private static final class InvalidJsonException extends Exception {
            private static final long serialVersionUID = 1L;
        }

        private JsonParser(String input) {
            super(input);
        }

        static Object parse(String raw) {
            if (raw == null) return null;
            JsonParser parser = new JsonParser(raw);
            try {
                parser.skipWhitespace();
                Object value = parser.readValue(0);
                parser.skipWhitespace();
                return parser.pos == parser.length ? value : null;
            } catch (InvalidJsonException e) {
                return null;
            }
        }

        private Object readValue(int depth) throws InvalidJsonException {
            skipWhitespace();
            if (pos >= length) throw new InvalidJsonException();
            char ch = input.charAt(pos);
            switch (ch) {
                case '{': return readObject(depth + 1);
                case '[': return readArray(depth + 1);
                case '"': return readRequiredString();
                case 't': return readLiteral("true", Boolean.TRUE);
                case 'f': return readLiteral("false", Boolean.FALSE);
                case 'n': return readLiteral("null", null);
                default:
                    if (ch == '-' || (ch >= '0' && ch <= '9')) {
                        return readNumber();
                    }
                    throw new InvalidJsonException();
            }
        }

        private Map<String, Object> readObject(int depth) throws InvalidJsonException {
            if (depth > MAX_JSON_DEPTH) throw new InvalidJsonException();
            pos++; // consume '{'
            skipWhitespace();
            Map<String, Object> map = new LinkedHashMap<>();
            if (consume('}')) return Collections.unmodifiableMap(map);
            while (true) {
                skipWhitespace();
                if (pos >= length || input.charAt(pos) != '"') throw new InvalidJsonException();
                String key = readRequiredString();
                skipWhitespace();
                if (!consume(':')) throw new InvalidJsonException();
                Object value = readValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (consume(',')) continue;
                if (consume('}')) return Collections.unmodifiableMap(map);
                throw new InvalidJsonException();
            }
        }

        private List<Object> readArray(int depth) throws InvalidJsonException {
            if (depth > MAX_JSON_DEPTH) throw new InvalidJsonException();
            pos++; // consume '['
            skipWhitespace();
            List<Object> list = new ArrayList<>();
            if (consume(']')) return Collections.unmodifiableList(list);
            while (true) {
                list.add(readValue(depth));
                skipWhitespace();
                if (consume(',')) continue;
                if (consume(']')) return Collections.unmodifiableList(list);
                throw new InvalidJsonException();
            }
        }

        private String readRequiredString() throws InvalidJsonException {
            String value = readString();
            if (value == null) throw new InvalidJsonException();
            return value;
        }

        private Object readLiteral(String literal, Object value) throws InvalidJsonException {
            if (!input.startsWith(literal, pos)) throw new InvalidJsonException();
            pos += literal.length();
            return value;
        }

        private Number readNumber() throws InvalidJsonException {
            int start = pos;
            if (consume('-')) {
                if (pos >= length) throw new InvalidJsonException();
            }
            char first = input.charAt(pos);
            if (first < '0' || first > '9') throw new InvalidJsonException();
            if (first == '0') {
                pos++;
                if (pos < length && isDigit(input.charAt(pos))) throw new InvalidJsonException();
            } else {
                while (pos < length && isDigit(input.charAt(pos))) pos++;
            }
            boolean isFloat = false;
            if (consume('.')) {
                isFloat = true;
                if (pos >= length || !isDigit(input.charAt(pos))) throw new InvalidJsonException();
                while (pos < length && isDigit(input.charAt(pos))) pos++;
            }
            if (pos < length && (input.charAt(pos) == 'e' || input.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (pos < length && (input.charAt(pos) == '+' || input.charAt(pos) == '-')) pos++;
                if (pos >= length || !isDigit(input.charAt(pos))) throw new InvalidJsonException();
                while (pos < length && isDigit(input.charAt(pos))) pos++;
            }
            String token = input.substring(start, pos);
            try {
                if (!isFloat) {
                    return Long.parseLong(token);
                }
                return Double.parseDouble(token);
            } catch (NumberFormatException e) {
                try {
                    return Double.parseDouble(token);
                } catch (NumberFormatException ignored) {
                    throw new InvalidJsonException();
                }
            }
        }

    }
}
