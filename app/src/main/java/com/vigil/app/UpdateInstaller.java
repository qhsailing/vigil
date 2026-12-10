package com.vigil.app;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.provider.Settings;
import androidx.core.content.FileProvider;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.URISyntaxException;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * In-app foreground APK downloader, mandatory SHA-256 and package-signature verifier,
 * and explicit system-installer launcher.
 */
final class UpdateInstaller {
    static final String APK_MIME_TYPE = "application/vnd.android.package-archive";
    static final String UPDATES_CACHE_SUBDIR = "updates";
    static final String FILE_PROVIDER_SUFFIX = ".fileprovider";
    static final long MAX_APK_BYTES = 50L * 1024L * 1024L;
    static final int MAX_REDIRECTS = 5;
    private static final int CONNECT_TIMEOUT_MS = 15000;
    private static final int READ_TIMEOUT_MS = 30000;
    private static final int BUFFER_BYTES = 8192;
    private static final long PROGRESS_STEP_BYTES = 65536L;
    private static final long PROGRESS_STEP_MS = 80L;
    private static final long STALE_APK_AGE_MS = 30L * 60L * 1000L;
    private static final Pattern HEX_SHA256 = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern RELEASE_TAG_SEGMENT = Pattern.compile("^[0-9A-Za-z._+-]+$");
    private static final Pattern APK_FILENAME_SEGMENT = Pattern.compile("^[0-9A-Za-z._-]+\\.[aA][pP][kK]$");
    private static final Pattern SHA256_SUM_LINE = Pattern.compile(
            "^\\s*([0-9a-fA-F]{64})\\s+\\*?([^\\s`\"'()]+)\\s*$");
    private static final Pattern SHA256_LABELED_LINE = Pattern.compile(
            "^\\s*([^\\s:`\"'()]+)\\s*[:=]\\s*([0-9a-fA-F]{64})\\s*$");
    private static final List<String> PREFERRED_SYSTEM_INSTALLERS = Arrays.asList(
            "com.google.android.packageinstaller",
            "com.android.packageinstaller",
            "com.miui.packageinstaller",
            "com.samsung.android.packageinstaller"
    );
    private static final AtomicLong ATTEMPT_SEQUENCE = new AtomicLong(1L);
    private static final Set<String> PROTECTED_FILES = ConcurrentHashMap.newKeySet();
    private static final DownloadClient DEFAULT_CLIENT =
            new DownloadClient(url -> (HttpURLConnection) url.openConnection());

    enum DownloadStatus {
        SUCCESS,
        CANCELLED,
        OFFLINE,
        DOWNLOAD_FAILED,
        VERIFY_FAILED
    }

    static final class DownloadResult {
        final DownloadStatus status;
        final File apkFile;
        final String sha256;
        final long bytesDownloaded;

        DownloadResult(DownloadStatus status, File apkFile, String sha256, long bytesDownloaded) {
            this.status = status;
            this.apkFile = apkFile;
            this.sha256 = sha256;
            this.bytesDownloaded = bytesDownloaded;
        }

        static DownloadResult success(File apkFile, String sha256, long bytesDownloaded) {
            return new DownloadResult(DownloadStatus.SUCCESS, apkFile, sha256, bytesDownloaded);
        }

        static DownloadResult failure(DownloadStatus status) {
            return new DownloadResult(status, null, null, 0L);
        }
    }

    interface ProgressListener {
        void onProgress(long downloadedBytes, long totalBytes);
        default void onVerifying() { }
    }

    static final class InstallerCandidate {
        final String packageName;
        final String className;
        final boolean systemApp;
        final boolean exported;
        final boolean canInstallPackages;

        InstallerCandidate(String packageName, String className, boolean systemApp,
                boolean exported, boolean canInstallPackages) {
            this.packageName = packageName;
            this.className = className;
            this.systemApp = systemApp;
            this.exported = exported;
            this.canInstallPackages = canInstallPackages;
        }
    }

    static final class CancelHandle {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private HttpURLConnection activeConnection;

        boolean isCancelled() {
            return cancelled.get() || Thread.currentThread().isInterrupted();
        }

        synchronized boolean attach(HttpURLConnection connection) {
            if (cancelled.get() || Thread.currentThread().isInterrupted()) {
                if (connection != null) {
                    try {
                        connection.disconnect();
                    } catch (RuntimeException ignored) { }
                }
                return false;
            }
            activeConnection = connection;
            return true;
        }

        synchronized void detach(HttpURLConnection connection) {
            if (activeConnection == connection) {
                activeConnection = null;
            }
        }

        void cancel() {
            cancelled.set(true);
            HttpURLConnection connection;
            synchronized (this) {
                connection = activeConnection;
            }
            if (connection != null) {
                try {
                    connection.disconnect();
                } catch (RuntimeException ignored) { }
            }
        }
    }

    static final class DownloadClient {
        private final UpdateChecker.ConnectionFactory connections;

        DownloadClient(UpdateChecker.ConnectionFactory connections) {
            this.connections = connections;
        }

        DownloadResult download(String downloadUrl, File destinationDir, String tagName,
                String expectedSha256, long expectedSizeHint, String userAgent,
                ProgressListener listener, CancelHandle cancelHandle) {
            CancelHandle cancel = cancelHandle != null ? cancelHandle : new CancelHandle();
            if (cancel.isCancelled()) {
                return DownloadResult.failure(DownloadStatus.CANCELLED);
            }
            if (!isValidSha256Hex(expectedSha256)) {
                return DownloadResult.failure(DownloadStatus.VERIFY_FAILED);
            }
            if (!isTrustedReleaseDownloadUrl(downloadUrl) || destinationDir == null) {
                return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
            }
            if (!destinationDir.exists() && !destinationDir.mkdirs() && !destinationDir.isDirectory()) {
                return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
            }

            URL currentUrl;
            try {
                currentUrl = new URL(downloadUrl);
            } catch (MalformedURLException e) {
                return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
            }

            String uniquePrefix = uniqueAttemptBaseName(tagName);
            File tempFile = new File(destinationDir, uniquePrefix + ".part");
            File finalFile = new File(destinationDir, uniquePrefix + ".apk");
            PROTECTED_FILES.add(tempFile.getName());
            PROTECTED_FILES.add(finalFile.getName());
            boolean moved = false;
            try {
                for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
                    if (cancel.isCancelled()) {
                        return DownloadResult.failure(DownloadStatus.CANCELLED);
                    }
                    if (!isAllowedDownloadHop(currentUrl, hop)) {
                        return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                    }
                    HttpURLConnection connection = null;
                    try {
                        connection = connections.open(currentUrl);
                        if (!cancel.attach(connection)) {
                            return DownloadResult.failure(DownloadStatus.CANCELLED);
                        }
                        configureConnection(connection, userAgent);
                        if (cancel.isCancelled()) {
                            return DownloadResult.failure(DownloadStatus.CANCELLED);
                        }

                        int code = connection.getResponseCode();
                        if (cancel.isCancelled()) {
                            return DownloadResult.failure(DownloadStatus.CANCELLED);
                        }
                        if (UpdateHttp.isRedirectStatus(code)) {
                            String location = connection.getHeaderField("Location");
                            if (location == null || location.trim().isEmpty() || hop == MAX_REDIRECTS) {
                                return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                            }
                            currentUrl = new URL(currentUrl, location.trim());
                            continue;
                        }
                        if (code != HttpURLConnection.HTTP_OK) {
                            return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                        }

                        long contentLength = connection.getContentLengthLong();
                        if (contentLength > MAX_APK_BYTES) {
                            return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                        }
                        if (expectedSizeHint > MAX_APK_BYTES) {
                            return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                        }
                        if (contentLength > 0L && expectedSizeHint > 0L && contentLength != expectedSizeHint) {
                            return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                        }
                        long totalBytes = contentLength > 0L
                                ? contentLength
                                : (expectedSizeHint > 0L ? expectedSizeHint : -1L);

                        MessageDigest digest;
                        try {
                            digest = MessageDigest.getInstance("SHA-256");
                        } catch (NoSuchAlgorithmException e) {
                            return DownloadResult.failure(DownloadStatus.VERIFY_FAILED);
                        }

                        long downloaded = 0L;
                        long lastReportedBytes = 0L;
                        long lastReportedMs = 0L;
                        if (listener != null) {
                            listener.onProgress(0L, totalBytes);
                        }
                        try (InputStream in = connection.getInputStream();
                             FileOutputStream out = new FileOutputStream(tempFile)) {
                            byte[] buffer = new byte[BUFFER_BYTES];
                            int read;
                            while ((read = in.read(buffer)) != -1) {
                                if (cancel.isCancelled()) {
                                    return DownloadResult.failure(DownloadStatus.CANCELLED);
                                }
                                downloaded += read;
                                if (downloaded > MAX_APK_BYTES) {
                                    return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                                }
                                out.write(buffer, 0, read);
                                digest.update(buffer, 0, read);
                                if (listener != null) {
                                    long now = System.currentTimeMillis();
                                    if (downloaded - lastReportedBytes >= PROGRESS_STEP_BYTES
                                            || now - lastReportedMs >= PROGRESS_STEP_MS) {
                                        lastReportedBytes = downloaded;
                                        lastReportedMs = now;
                                        listener.onProgress(downloaded, totalBytes);
                                    }
                                }
                            }
                            out.getFD().sync();
                        }

                        if (cancel.isCancelled()) {
                            return DownloadResult.failure(DownloadStatus.CANCELLED);
                        }
                        if (downloaded <= 0L) {
                            return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                        }
                        if (contentLength > 0L && downloaded != contentLength) {
                            return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                        }
                        if (contentLength <= 0L && expectedSizeHint > 0L && downloaded != expectedSizeHint) {
                            return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                        }
                        if (listener != null) {
                            listener.onProgress(downloaded, totalBytes > 0L ? Math.max(totalBytes, downloaded) : downloaded);
                        }

                        String actualSha256 = toHexLower(digest.digest());
                        if (!expectedSha256.trim().equalsIgnoreCase(actualSha256)) {
                            return DownloadResult.failure(DownloadStatus.VERIFY_FAILED);
                        }

                        if (!tempFile.renameTo(finalFile)) {
                            return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                        }
                        moved = true;
                        cleanupStaleUpdates(destinationDir, System.currentTimeMillis());
                        return DownloadResult.success(finalFile, actualSha256, downloaded);
                    } catch (IOException | RuntimeException e) {
                        if (cancel.isCancelled()) {
                            return DownloadResult.failure(DownloadStatus.CANCELLED);
                        }
                        return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
                    } finally {
                        cancel.detach(connection);
                        if (connection != null) {
                            try {
                                connection.disconnect();
                            } catch (RuntimeException ignored) { }
                        }
                    }
                }
                return DownloadResult.failure(DownloadStatus.DOWNLOAD_FAILED);
            } finally {
                PROTECTED_FILES.remove(tempFile.getName());
                if (!moved) {
                    PROTECTED_FILES.remove(finalFile.getName());
                    if (tempFile.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        tempFile.delete();
                    }
                    if (finalFile.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        finalFile.delete();
                    }
                }
            }
        }
    }

    private UpdateInstaller() { }

    static File updatesDir(Context context) {
        return new File(context.getCacheDir(), UPDATES_CACHE_SUBDIR);
    }

    static boolean canDownloadInApp(UpdateChecker.ReleaseInfo release) {
        return release != null
                && !release.checksumConflict
                && isTrustedReleaseDownloadUrl(release.apkDownloadUrl)
                && isValidSha256Hex(release.apkSha256);
    }

    static void protectFile(File file) {
        if (file != null) {
            PROTECTED_FILES.add(file.getName());
        }
    }

    static void markHandedOffToInstaller(File file) {
        if (file == null) return;
        PROTECTED_FILES.remove(file.getName());
        if (file.isFile()) {
            // Reset mtime to handoff time so the system installer gets a full grace window before stale cleanup.
            //noinspection ResultOfMethodCallIgnored
            file.setLastModified(System.currentTimeMillis());
        }
    }

    static void releaseAndDeleteFile(File file) {
        if (file == null) return;
        PROTECTED_FILES.remove(file.getName());
        if (file.isFile()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    static DownloadResult downloadAndVerify(Context context, UpdateChecker.ReleaseInfo release,
            ProgressListener listener, CancelHandle cancelHandle) {
        if (context == null || !canDownloadInApp(release)) {
            return DownloadResult.failure(DownloadStatus.VERIFY_FAILED);
        }
        if (cancelHandle != null && cancelHandle.isCancelled()) {
            return DownloadResult.failure(DownloadStatus.CANCELLED);
        }
        if (!NetworkProbe.online(context)) {
            return DownloadResult.failure(DownloadStatus.OFFLINE);
        }
        String userAgent = "Vigil/" + BuildConfig.VERSION_NAME + " (Android)";
        DownloadResult download = DEFAULT_CLIENT.download(
                release.apkDownloadUrl,
                updatesDir(context),
                release.tagName,
                release.apkSha256,
                release.apkSizeBytes,
                userAgent,
                listener,
                cancelHandle);
        if (download.status != DownloadStatus.SUCCESS || download.apkFile == null) {
            return download;
        }
        if (cancelHandle != null && cancelHandle.isCancelled()) {
            releaseAndDeleteFile(download.apkFile);
            return DownloadResult.failure(DownloadStatus.CANCELLED);
        }
        if (listener != null) {
            listener.onVerifying();
        }
        if (!verifyDownloadedApk(context, download.apkFile, release.apkSha256)) {
            releaseAndDeleteFile(download.apkFile);
            return DownloadResult.failure(DownloadStatus.VERIFY_FAILED);
        }
        return download;
    }

    static boolean verifyDownloadedApk(Context context, File apkFile, String expectedSha256) {
        if (context == null || apkFile == null || !apkFile.isFile()) return false;
        if (Thread.currentThread().isInterrupted()) return false;
        if (!isValidSha256Hex(expectedSha256)) return false;
        if (!verifyFileSha256(apkFile, expectedSha256)) return false;
        if (Thread.currentThread().isInterrupted()) return false;
        return verifyApkPackageMetadata(context, apkFile);
    }

    static boolean verifyApkPackageMetadata(Context context, File apkFile) {
        if (context == null || apkFile == null || !apkFile.isFile()) return false;
        PackageManager pm = context.getPackageManager();
        if (pm == null) return false;
        try {
            PackageInfo installed = getInstalledPackageInfoWithSigners(pm, context.getPackageName());
            PackageInfo archive = getArchivePackageInfoWithSigners(pm, apkFile.getAbsolutePath());
            if (installed == null || archive == null) return false;
            return isValidUpdateMetadata(
                    context.getPackageName(),
                    installed.getLongVersionCode(),
                    extractSignerSha256Set(installed),
                    archive.packageName,
                    archive.getLongVersionCode(),
                    extractSignerSha256Set(archive));
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return false;
        }
    }

    static boolean verifyFileSha256(File file, String expectedSha256) {
        if (file == null || !file.isFile() || !isValidSha256Hex(expectedSha256)) return false;
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            return false;
        }
        long total = 0L;
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[BUFFER_BYTES];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) return false;
                total += read;
                if (total > MAX_APK_BYTES) return false;
                digest.update(buffer, 0, read);
            }
        } catch (IOException e) {
            return false;
        }
        if (total <= 0L || Thread.currentThread().isInterrupted()) return false;
        return expectedSha256.trim().equalsIgnoreCase(toHexLower(digest.digest()));
    }

    static boolean isValidUpdateMetadata(String expectedPackage, long currentVersionCode,
            Set<String> currentSignerDigests, String archivePackage, long archiveVersionCode,
            Set<String> archiveSignerDigests) {
        if (expectedPackage == null || expectedPackage.isEmpty()) return false;
        if (!expectedPackage.equals(archivePackage)) return false;
        if (archiveVersionCode <= currentVersionCode) return false;
        if (currentSignerDigests == null || currentSignerDigests.isEmpty()) return false;
        if (archiveSignerDigests == null || archiveSignerDigests.isEmpty()) return false;
        return currentSignerDigests.equals(archiveSignerDigests);
    }

    static boolean canRequestPackageInstalls(Context context) {
        if (context == null) return false;
        PackageManager pm = context.getPackageManager();
        if (pm == null) return false;
        try {
            return pm.canRequestPackageInstalls();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static Intent buildUnknownSourcesSettingsIntent(Context context) {
        if (context == null) return null;
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + context.getPackageName()));
    }

    static Intent resolveSystemInstallerIntent(Context context, File apkFile) {
        if (context == null || apkFile == null || !apkFile.isFile()) return null;
        PackageManager pm = context.getPackageManager();
        if (pm == null) return null;
        Uri contentUri = FileProvider.getUriForFile(
                context,
                context.getPackageName() + FILE_PROVIDER_SUFFIX,
                apkFile);
        Intent baseIntent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(contentUri, APK_MIME_TYPE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        List<ResolveInfo> resolved = queryInstallerActivities(pm, baseIntent, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved == null || resolved.isEmpty()) {
            resolved = queryInstallerActivities(pm, baseIntent, 0);
        }
        if (resolved == null || resolved.isEmpty()) return null;

        List<InstallerCandidate> candidates = new ArrayList<>();
        for (ResolveInfo info : resolved) {
            if (info == null || info.activityInfo == null || info.activityInfo.applicationInfo == null) continue;
            ActivityInfo activityInfo = info.activityInfo;
            boolean isSystem = (activityInfo.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            boolean canInstall = pm.checkPermission(Manifest.permission.INSTALL_PACKAGES, activityInfo.packageName)
                    == PackageManager.PERMISSION_GRANTED;
            candidates.add(new InstallerCandidate(
                    activityInfo.packageName, activityInfo.name, isSystem, activityInfo.exported, canInstall));
        }
        InstallerCandidate chosen = selectSystemInstaller(candidates);
        if (chosen == null) return null;

        return baseIntent.setComponent(new ComponentName(chosen.packageName, chosen.className));
    }

    static InstallerCandidate selectSystemInstaller(List<InstallerCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return null;
        InstallerCandidate fallback = null;
        for (String preferredPkg : PREFERRED_SYSTEM_INSTALLERS) {
            for (InstallerCandidate candidate : candidates) {
                if (isEligibleSystemInstaller(candidate) && preferredPkg.equals(candidate.packageName)) {
                    return candidate;
                }
            }
        }
        for (InstallerCandidate candidate : candidates) {
            if (isEligibleSystemInstaller(candidate)) {
                fallback = candidate;
                break;
            }
        }
        return fallback;
    }

    private static boolean isEligibleSystemInstaller(InstallerCandidate candidate) {
        return candidate != null
                && candidate.systemApp
                && candidate.exported
                && candidate.canInstallPackages
                && candidate.packageName != null && !candidate.packageName.isEmpty()
                && candidate.className != null && !candidate.className.isEmpty();
    }

    private static List<ResolveInfo> queryInstallerActivities(PackageManager pm, Intent intent, int flags) {
        return pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(flags));
    }

    static void cleanupStaleUpdates(File dir, long nowMs) {
        if (dir == null || !dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child == null || !child.isFile()) continue;
            String name = child.getName();
            if (PROTECTED_FILES.contains(name)) continue;
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".part")) {
                //noinspection ResultOfMethodCallIgnored
                child.delete();
            } else if (lower.endsWith(".apk")) {
                long age = nowMs - child.lastModified();
                if (age < 0L || age >= STALE_APK_AGE_MS) {
                    //noinspection ResultOfMethodCallIgnored
                    child.delete();
                }
            }
        }
    }

    static boolean isTrustedReleaseDownloadUrl(String url) {
        return extractApkFileNameFromDownloadUrl(url) != null;
    }

    static String extractApkFileNameFromDownloadUrl(String url) {
        if (!UpdateChecker.isTrustedGitHubRepoUrl(url)) return null;
        String lowerRaw = url.toLowerCase(Locale.ROOT);
        if (lowerRaw.contains("%2f") || lowerRaw.contains("%5c") || lowerRaw.contains("\\")) {
            return null;
        }
        try {
            URL parsed = new URL(url);
            if (parsed.getQuery() != null || parsed.getRef() != null) return null;
            String path = parsed.toURI().getRawPath();
            if (path == null || path.contains("..")) return null;
            String[] segments = path.split("/", -1);
            // Expected exact segments: "", "qhsailing", "vigil", "releases", "download", "<tag>", "<file.apk>"
            if (segments.length != 7) return null;
            if (!"".equals(segments[0])
                    || !"qhsailing".equals(segments[1])
                    || !"vigil".equals(segments[2])
                    || !"releases".equals(segments[3])
                    || !"download".equals(segments[4])) {
                return null;
            }
            String tag = segments[5];
            String fileName = segments[6];
            if (!RELEASE_TAG_SEGMENT.matcher(tag).matches() || ".".equals(tag) || "..".equals(tag)) {
                return null;
            }
            return APK_FILENAME_SEGMENT.matcher(fileName).matches() ? fileName : null;
        } catch (MalformedURLException | URISyntaxException e) {
            return null;
        }
    }

    static boolean isAllowedDownloadHop(URL url, int hop) {
        if (url == null || !"https".equalsIgnoreCase(url.getProtocol())) return false;
        int port = url.getPort();
        if (port != -1 && port != 443) return false;
        if (url.getUserInfo() != null) return false;
        if (hop == 0) {
            return isTrustedReleaseDownloadUrl(url.toExternalForm());
        }
        String host = url.getHost();
        if (host == null) return false;
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if ("github.com".equals(lowerHost)) {
            return isTrustedReleaseDownloadUrl(url.toExternalForm());
        }
        return "release-assets.githubusercontent.com".equals(lowerHost)
                || "objects.githubusercontent.com".equals(lowerHost)
                || "github-releases.githubusercontent.com".equals(lowerHost);
    }

    static boolean isValidSha256Hex(String value) {
        return value != null && HEX_SHA256.matcher(value.trim()).matches();
    }

    static String parseAssetSha256Digest(String rawDigest) {
        if (rawDigest == null) return null;
        String trimmed = rawDigest.trim();
        if (trimmed.length() == 71 && trimmed.regionMatches(true, 0, "sha256:", 0, 7)) {
            String hex = trimmed.substring(7);
            if (HEX_SHA256.matcher(hex).matches()) {
                return hex.toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    static final class Sha256Resolution {
        final String sha256;
        final boolean conflict;

        Sha256Resolution(String sha256, boolean conflict) {
            this.sha256 = sha256;
            this.conflict = conflict;
        }
    }

    static String resolveReleaseApkSha256(String assetDigest, String rawReleaseBody, String assetName) {
        return resolveReleaseApkSha256Detailed(assetDigest, false, rawReleaseBody, assetName).sha256;
    }

    static Sha256Resolution resolveReleaseApkSha256Detailed(String assetDigest, boolean assetDigestConflict,
            String rawReleaseBody, String assetName) {
        if (assetDigestConflict) {
            return new Sha256Resolution(null, true);
        }
        String normalizedAsset = isValidSha256Hex(assetDigest) ? assetDigest.trim().toLowerCase(Locale.ROOT) : null;
        BodyDigestResult bodyResult = extractBodySha256(rawReleaseBody, assetName);
        if (bodyResult.conflict) {
            return new Sha256Resolution(null, true);
        }
        if (normalizedAsset != null) {
            if (bodyResult.hash != null && !normalizedAsset.equals(bodyResult.hash)) {
                return new Sha256Resolution(null, true);
            }
            return new Sha256Resolution(normalizedAsset, false);
        }
        return new Sha256Resolution(bodyResult.hash, false);
    }

    private static final class BodyDigestResult {
        final String hash;
        final boolean conflict;

        BodyDigestResult(String hash, boolean conflict) {
            this.hash = hash;
            this.conflict = conflict;
        }
    }

    static String extractExpectedSha256(String releaseNotes, String assetName) {
        BodyDigestResult result = extractBodySha256(releaseNotes, assetName);
        return result.conflict ? null : result.hash;
    }

    private static BodyDigestResult extractBodySha256(String releaseNotes, String assetName) {
        if (releaseNotes == null || releaseNotes.isEmpty()) {
            return new BodyDigestResult(null, false);
        }
        String target = (assetName == null || assetName.trim().isEmpty())
                ? UpdateChecker.EXPECTED_APK_NAME : assetName.trim();
        String found = null;
        String[] lines = releaseNotes.split("\r?\n");
        for (String line : lines) {
            String candidateHash = null;
            String candidateName = null;
            Matcher sum = SHA256_SUM_LINE.matcher(line);
            if (sum.matches()) {
                candidateHash = sum.group(1);
                candidateName = sum.group(2);
            } else {
                Matcher labeled = SHA256_LABELED_LINE.matcher(line);
                if (labeled.matches()) {
                    candidateName = labeled.group(1);
                    candidateHash = labeled.group(2);
                }
            }
            if (candidateHash != null && candidateName != null && matchesExactAssetName(candidateName, target)) {
                String normalized = candidateHash.toLowerCase(Locale.ROOT);
                if (found == null) {
                    found = normalized;
                } else if (!found.equals(normalized)) {
                    return new BodyDigestResult(null, true);
                }
            }
        }
        return new BodyDigestResult(found, false);
    }

    private static boolean matchesExactAssetName(String candidate, String target) {
        String normalized = candidate;
        if (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        if (normalized.contains("/") || normalized.contains("\\")) {
            return false;
        }
        return target.equals(normalized);
    }

    static String safeApkTagSuffix(String tagName) {
        StringBuilder clean = new StringBuilder();
        if (tagName != null) {
            for (int i = 0; i < tagName.length() && clean.length() < 48; i++) {
                char ch = tagName.charAt(i);
                if ((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'z')
                        || (ch >= 'A' && ch <= 'Z') || ch == '.' || ch == '-' || ch == '_') {
                    clean.append(ch);
                }
            }
        }
        String suffix = clean.toString();
        while (suffix.startsWith(".")) {
            suffix = suffix.substring(1);
        }
        return suffix.isEmpty() ? "update" : suffix;
    }

    static String uniqueAttemptBaseName(String tagName) {
        return "Vigil-" + safeApkTagSuffix(tagName) + "-" + System.currentTimeMillis()
                + "-" + ATTEMPT_SEQUENCE.getAndIncrement();
    }

    static PackageInfo getInstalledPackageInfoWithSigners(PackageManager pm, String packageName)
            throws PackageManager.NameNotFoundException {
        return pm.getPackageInfo(packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES));
    }

    @SuppressWarnings("deprecation")
    static PackageInfo getArchivePackageInfoWithSigners(PackageManager pm, String archivePath) {
        // Android 13 requires GET_SIGNATURES alongside GET_SIGNING_CERTIFICATES
        // for PackageManager.getPackageArchiveInfo() to collect archive certificates.
        return pm.getPackageArchiveInfo(archivePath, PackageManager.PackageInfoFlags.of(
                PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_SIGNATURES));
    }

    static Set<String> extractSignerSha256Set(PackageInfo info) {
        if (info == null) return Collections.emptySet();
        SigningInfo signingInfo = info.signingInfo;
        Signature[] signatures = signingInfo == null ? null : signingInfo.getApkContentsSigners();
        if (signatures == null || signatures.length == 0) {
            return Collections.emptySet();
        }
        byte[][] rawCerts = new byte[signatures.length][];
        for (int i = 0; i < signatures.length; i++) {
            rawCerts[i] = signatures[i] == null ? null : signatures[i].toByteArray();
        }
        return sha256DigestsOfCertificates(rawCerts);
    }

    static Set<String> sha256DigestsOfCertificates(byte[][] certificates) {
        if (certificates == null || certificates.length == 0) return Collections.emptySet();
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            return Collections.emptySet();
        }
        Set<String> result = new HashSet<>();
        for (byte[] cert : certificates) {
            if (cert == null || cert.length == 0) continue;
            digest.reset();
            result.add(toHexLower(digest.digest(cert)));
        }
        return result;
    }

    private static void configureConnection(HttpURLConnection connection, String userAgent)
            throws IOException {
        UpdateHttp.configureGetConnection(connection, userAgent, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS);
        connection.setRequestProperty("Accept", "application/octet-stream");
        connection.setRequestProperty("Accept-Encoding", "identity");
    }

    private static String toHexLower(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xFF;
            out[i * 2] = hex[value >>> 4];
            out[i * 2 + 1] = hex[value & 0x0F];
        }
        return new String(out);
    }
}
