package com.vigil.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import javax.net.ssl.SSLSocketFactory;
import org.junit.Test;
import static org.junit.Assert.*;

public class AnalyticsUnitTest {

    @Test
    public void endpointNormalizationAndPublicTokenGate() {
        assertEquals("https://eu.i.posthog.com/batch/",
                AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com"));
        assertEquals("https://eu.i.posthog.com/batch/",
                AnalyticsConfig.normalizeBatchEndpoint("https://EU.I.POSTHOG.COM/"));
        assertEquals("https://eu.i.posthog.com/batch/",
                AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com/batch"));
        assertEquals("https://t.example.com/v1/batch",
                AnalyticsConfig.normalizeBatchEndpoint("https://t.example.com:443/v1/batch"));

        assertNull(AnalyticsConfig.normalizeBatchEndpoint(null));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint(""));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("http://eu.i.posthog.com/batch/"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com:8443/batch/"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://user@eu.i.posthog.com/batch/"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com/batch/?a=1"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com/batch/#frag"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com/batch/\n"));
        assertNull(AnalyticsConfig.normalizeBatchEndpoint("https://eu.i.posthog.com/batch/\r"));

        // Only public phc_ write tokens are accepted; private phx_ keys and short/malformed tokens are rejected.
        assertEquals("phc_validKey_123", AnalyticsConfig.sanitizeApiKey("  phc_validKey_123 "));
        assertNull(AnalyticsConfig.sanitizeApiKey(""));
        assertNull(AnalyticsConfig.sanitizeApiKey("phc_123"));
        assertNull(AnalyticsConfig.sanitizeApiKey("phx_personal_secret_token"));
        assertNull(AnalyticsConfig.sanitizeApiKey("arbitrary_non_phc_key"));
        assertNull(AnalyticsConfig.sanitizeApiKey("phc_bad space"));
        assertNull(AnalyticsConfig.sanitizeApiKey("phc_bad\nline"));
        assertNull(AnalyticsConfig.sanitizeApiKey("phc_" + "a".repeat(AnalyticsConfig.MAX_API_KEY_LENGTH)));

        assertTrue(AnalyticsConfig.isConfigured("https://eu.i.posthog.com", "phc_abc12345"));
        assertFalse(AnalyticsConfig.isConfigured("http://eu.i.posthog.com", "phc_abc12345"));
        assertFalse(AnalyticsConfig.isConfigured("https://eu.i.posthog.com", "phx_secret12345"));
        assertFalse(AnalyticsConfig.isConfigured("https://eu.i.posthog.com", ""));

        assertEquals("v1.5.0-rc.1", AnalyticsConfig.sanitizeVersionTag("v1.5.0-rc.1"));
        assertNull(AnalyticsConfig.sanitizeVersionTag("v1.5.0 bad tag"));
        assertNull(AnalyticsConfig.sanitizeVersionTag("v1.5.0\ninjected"));

        assertEquals("debug", AnalyticsConfig.resolveChannel("stable", "1.4.1", true));
        assertEquals("preview", AnalyticsConfig.resolveChannel("preview", "1.4.1", false));
        assertEquals("prerelease", AnalyticsConfig.resolveChannel("", "1.5.0-rc.1", false));
        assertEquals("connected", AnalyticsRuntime.sanitizeTileFcmState("CONNECTED"));
        assertEquals("disconnected", AnalyticsRuntime.sanitizeTileFcmState("disconnected"));
        assertEquals("unknown", AnalyticsRuntime.sanitizeTileFcmState("unknown"));
        assertEquals("na", AnalyticsRuntime.sanitizeTileFcmState("na"));
        assertEquals("unknown", AnalyticsRuntime.sanitizeTileFcmState("arbitrary_external_text"));
        assertEquals("unknown", AnalyticsRuntime.sanitizeTileFcmState(null));
    }

    @Test
    public void romLocaleAndPackageSanitizersNormalizeValues() {
        assertEquals("hyperos_2",
                AnalyticsConfig.classifyRomFamily(new HyperOsVersion.Info("HyperOS", "2.0.105.0.VNACNXM")));
        assertEquals("hyperos_4",
                AnalyticsConfig.classifyRomFamily(new HyperOsVersion.Info("HyperOS", "OS4.0.1.0.WNACNXM")));
        assertEquals("hyperos_1",
                AnalyticsConfig.classifyRomFamily(new HyperOsVersion.Info("HyperOS", "V816.0.5.0.UMNMIXM")));
        assertEquals("hyperos_other",
                AnalyticsConfig.classifyRomFamily(new HyperOsVersion.Info("HyperOS", "unknown")));
        assertEquals("miui",
                AnalyticsConfig.classifyRomFamily(new HyperOsVersion.Info("MIUI", "V14.0.9.0")));
        assertEquals("other", AnalyticsConfig.classifyRomFamily(null));

        assertEquals("zh-CN", AnalyticsConfig.classifyLocale(Locale.SIMPLIFIED_CHINESE));
        assertEquals("zh-TW", AnalyticsConfig.classifyLocale(Locale.TRADITIONAL_CHINESE));
        assertEquals("zh-TW", AnalyticsConfig.classifyLocale(Locale.forLanguageTag("zh-HK")));
        assertEquals("zh-CN", AnalyticsConfig.classifyLocale(Locale.forLanguageTag("zh-Hans-SG")));
        assertEquals("en", AnalyticsConfig.classifyLocale(Locale.US));
        assertEquals("other", AnalyticsConfig.classifyLocale(Locale.JAPANESE));

        assertEquals("org.telegram.messenger",
                AnalyticsConfig.sanitizePackageName("org.telegram.messenger"));
        assertNull(AnalyticsConfig.sanitizePackageName("notapackage"));
        assertNull(AnalyticsConfig.sanitizePackageName("com.bad/pkg"));
        assertNull(AnalyticsConfig.sanitizePackageName("com.bad pkg"));
    }

    @Test
    public void deviceModelRomVersionAndRegionResolutionCoversAllXiaomiAndAospCases() {
        // Device model sanitization, C0/C1 control-char collapsing, and surrogate-safe 64-char truncation.
        assertEquals("24031PN0DC", AnalyticsConfig.sanitizeDeviceModel("  24031PN0DC\n "));
        assertEquals("Pixel 8 Pro", AnalyticsConfig.sanitizeDeviceModel("Pixel\t8\r\n\u0085\u009B  Pro"));
        assertEquals("unknown", AnalyticsConfig.sanitizeDeviceModel(null));
        assertEquals("unknown", AnalyticsConfig.sanitizeDeviceModel("   "));
        assertEquals("unknown", AnalyticsConfig.sanitizeDeviceModel("UNKNOWN"));
        String longModel = "M".repeat(90);
        assertEquals(AnalyticsConfig.MAX_DEVICE_MODEL_LENGTH,
                AnalyticsConfig.sanitizeDeviceModel(longModel).length());
        String surrogateBoundary = "A".repeat(AnalyticsConfig.MAX_DEVICE_MODEL_LENGTH - 1) + "\uD83D\uDE00";
        String truncatedModel = AnalyticsConfig.sanitizeDeviceModel(surrogateBoundary);
        assertEquals(AnalyticsConfig.MAX_DEVICE_MODEL_LENGTH - 1, truncatedModel.length());
        assertFalse(Character.isHighSurrogate(truncatedModel.charAt(truncatedModel.length() - 1)));

        // ROM version resolution priorities and eng.* redaction (including Build.DISPLAY fallbacks).
        HyperOsVersion.Info hyper4 = new HyperOsVersion.Info("HyperOS", "4.0.5.0.XOCCNXM.D02");
        assertEquals("4.0.5.0.XOCCNXM.D02",
                AnalyticsConfig.resolveRomVersion(hyper4, "OS4.0.5.0.XOCCNXM.D02", "disp"));
        HyperOsVersion.Info coarseHyper = new HyperOsVersion.Info("HyperOS", "2.0");
        assertEquals("2.0.105.0.VNACNXM",
                AnalyticsConfig.resolveRomVersion(coarseHyper, "OS2.0.105.0.VNACNXM", "disp"));
        assertEquals("2.0",
                AnalyticsConfig.resolveRomVersion(coarseHyper, "", "disp"));
        assertEquals("AP3A.241005.015",
                AnalyticsConfig.resolveRomVersion(null, "AP3A.241005.015", "fallback"));
        assertEquals("BP2A.250605.031",
                AnalyticsConfig.resolveRomVersion(null, "", "BP2A.250605.031"));
        assertEquals("eng",
                AnalyticsConfig.resolveRomVersion(null, "eng.alice.20261125.120000", "disp"));
        assertEquals("eng",
                AnalyticsConfig.resolveRomVersion(new HyperOsVersion.Info("HyperOS", "ENG.dev.2026"), "", ""));
        assertEquals("eng",
                AnalyticsConfig.resolveRomVersion(
                        null, "unknown", "aosp-userdebug 16 BP2A eng.alice.20261125.120000 test-keys"));
        assertEquals("eng",
                AnalyticsConfig.resolveRomVersion(
                        null, "unknown", "Build:eng.example.20261211.090000"));
        assertEquals("eng",
                AnalyticsConfig.resolveRomVersion(
                        null, "unknown", "aosp\u00A0eng.example.20261211.090000"));
        assertEquals("eng",
                AnalyticsConfig.resolveRomVersion(
                        null, "unknown", "16.eng.bob.2026"));
        assertEquals("eng",
                AnalyticsConfig.resolveRomVersion(
                        new HyperOsVersion.Info("HyperOS", "unknown"),
                        "",
                        "hyperos-userdebug " + "x".repeat(70) + " eng.bob.20261211.090000 test-keys"));
        assertEquals(AnalyticsConfig.MAX_ROM_VERSION_LENGTH,
                AnalyticsConfig.resolveRomVersion(null, "1.2.3." + "A".repeat(80), "").length());

        // 7-letter HyperOS/MIUI firmware region extraction (strict firmware sources only).
        assertEquals("cn", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.105.0.VNACNXM"),
                "2.0.105.0.VNACNXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("cn", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.10.0.VOACNXM"),
                "2.0.10.0.VOACNXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("cn", AnalyticsConfig.resolveRomRegion(
                hyper4, "4.0.5.0.XOCCNXM.D02", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("cn", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.200.5.VNACNXM.BETA"),
                "2.0.200.5.VNACNXM.BETA", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("mi", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.105.0.VNAMIXM"),
                "2.0.105.0.VNAMIXM", null, null, "sg", "Xiaomi", "Xiaomi"));
        assertEquals("eu", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.105.0.VNAEUXM"),
                "2.0.105.0.VNAEUXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("eu", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.10.0.VNAEUVF"),
                "2.0.10.0.VNAEUVF", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("in", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.10.0.VNAINXM"),
                "2.0.10.0.VNAINXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("tw", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.10.0.VNATWXM"),
                "2.0.10.0.VNATWXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("ru", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.10.0.VNARUXM"),
                "2.0.10.0.VNARUXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("id", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.10.0.VNAIDXM"),
                "2.0.10.0.VNAIDXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("tr", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.10.0.VNATRXM"),
                "2.0.10.0.VNATRXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("jp", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.10.0.VNAJPXM"),
                "2.0.10.0.VNAJPXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("jp", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.10.0.VNAJPKS"),
                "2.0.10.0.VNAJPKS", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("kr", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.10.0.VNAKRXM"),
                "2.0.10.0.VNAKRXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("mi", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "V816.0.5.0.UMNMIXM"),
                "V816.0.5.0.UMNMIXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("cn", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("MIUI", "V14.0.8.0.TMCCNXM"),
                "V14.0.8.0.TMCCNXM", null, null, null, "Xiaomi", "Redmi"));

        // DEV and unprefixed BETA builds fall back to ro.miui.build.region / "dev".
        HyperOsVersion.Info devBuild = new HyperOsVersion.Info("HyperOS", "1.0.23.11.19.DEV");
        assertEquals("cn", AnalyticsConfig.resolveRomRegion(
                devBuild, "1.0.23.11.19.DEV", null, null, "cn", "Xiaomi", "Xiaomi"));
        assertEquals("eu", AnalyticsConfig.resolveRomRegion(
                devBuild, "1.0.23.11.19.DEV", null, null, "eea", "Xiaomi", "Xiaomi"));
        assertEquals("mi", AnalyticsConfig.resolveRomRegion(
                devBuild, "1.0.23.11.19.DEV", null, null, "global", "Xiaomi", "Xiaomi"));
        assertEquals("dev", AnalyticsConfig.resolveRomRegion(
                devBuild, "1.0.23.11.19.DEV", null, null, null, "Xiaomi", "Xiaomi"));

        HyperOsVersion.Info unprefixedBeta = HyperOsVersion.resolve(
                null, null, null, null, "1.0.23.11.19.BETA", "Xiaomi", "Xiaomi");
        assertNotNull("Unprefixed Xiaomi BETA incremental must resolve as HyperOS", unprefixedBeta);
        assertEquals("HyperOS", unprefixedBeta.label);
        assertEquals("dev", AnalyticsConfig.resolveRomRegion(
                unprefixedBeta, unprefixedBeta.version, null, "1.0.23.11.19.BETA", null, "Xiaomi", "Xiaomi"));

        // English 7-letter words must never be misclassified as Xiaomi region codes.
        assertEquals("unknown", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "1.0.0.RELEASE"),
                "1.0.0.RELEASE", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("unknown", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "1.0.0.UNKNOWN"),
                "1.0.0.UNKNOWN", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("unknown", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "1.0.0.NIGHTLY"),
                "1.0.0.NIGHTLY", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("cn", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.0.ROAMING"),
                "2.0.0.ROAMING", null, null, "cn", "Xiaomi", "Xiaomi"));
        assertEquals("eu", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.0.TESTROM"),
                "2.0.0.TESTROM", null, null, "eea", "Xiaomi", "Xiaomi"));
        assertEquals("unknown", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.OS0.V0.VNACNXM"),
                "2.OS0.V0.VNACNXM", null, null, null, "Xiaomi", "Xiaomi"));
        assertEquals("unknown", AnalyticsConfig.resolveRomRegion(
                new HyperOsVersion.Info("HyperOS", "2.0.0.VNAZZXM"),
                "2.0.0.VNAZZXM", null, null, null, "Xiaomi", "Xiaomi"));

        // Non-Xiaomi / AOSP devices return "na".
        assertEquals("na", AnalyticsConfig.resolveRomRegion(
                null, "AP3A.241005.015", null, "AP3A.241005.015", "cn", "Google", "google"));
        assertEquals("na", AnalyticsConfig.resolveRomRegion(
                null, "S928BXXU1AXB5", null, "S928BXXU1AXB5", null, "samsung", "samsung"));
    }

    @Test
    public void searchAndDisconnectGuidanceBucketersNeverLeakRawText() {
        assertEquals("0", AnalyticsConfig.bucketSearchQueryLength(0));
        assertEquals("1", AnalyticsConfig.bucketSearchQueryLength(1));
        assertEquals("2_3", AnalyticsConfig.bucketSearchQueryLength(2));
        assertEquals("2_3", AnalyticsConfig.bucketSearchQueryLength(3));
        assertEquals("4_8", AnalyticsConfig.bucketSearchQueryLength(4));
        assertEquals("4_8", AnalyticsConfig.bucketSearchQueryLength(8));
        assertEquals("9_plus", AnalyticsConfig.bucketSearchQueryLength(9));

        assertEquals("0", AnalyticsConfig.bucketSearchResultCount(-1));
        assertEquals("0", AnalyticsConfig.bucketSearchResultCount(0));
        assertEquals("1_5", AnalyticsConfig.bucketSearchResultCount(1));
        assertEquals("1_5", AnalyticsConfig.bucketSearchResultCount(5));
        assertEquals("6_20", AnalyticsConfig.bucketSearchResultCount(6));
        assertEquals("6_20", AnalyticsConfig.bucketSearchResultCount(20));
        assertEquals("21_plus", AnalyticsConfig.bucketSearchResultCount(21));

        assertEquals("hidden", AnalyticsConfig.classifyDisconnectGuidance(null));
        assertEquals("hidden", AnalyticsConfig.classifyDisconnectGuidance(DisconnectGuidancePolicy.Kind.HIDDEN));
        assertEquals("heartbeat_timeout",
                AnalyticsConfig.classifyDisconnectGuidance(DisconnectGuidancePolicy.Kind.HEARTBEAT_TIMEOUT));
        assertEquals("unknown_error",
                AnalyticsConfig.classifyDisconnectGuidance(DisconnectGuidancePolicy.Kind.UNKNOWN_ERROR));
    }

    @Test
    public void unlinkedSerializerStructurallyStripsAndRejectsDeviceModelRomVersionAndRegion() {
        Map<String, Object> tainted = new LinkedHashMap<>();
        tainted.put("package_name", "org.telegram.messenger");
        tainted.put("rom_family", "hyperos_2");
        tainted.put("device_model", "24031PN0DC");
        tainted.put("rom_version", "2.0.105.0.VNACNXM");
        tainted.put("rom_region", "cn");
        tainted.put("android_api", 35);
        tainted.put("locale", "zh-CN");
        tainted.put("theme_mode", "dark");
        tainted.put("app_version_code", 18);
        tainted.put("channel", "stable");
        tainted.put("$lib_version", "1.4.2");
        tainted.put("install_id", "should-never-appear");
        tainted.put("$device_model", "alias-model");
        tainted.put("distinct_id", "alias-distinct-id");

        Map<String, Object> sanitized = AnalyticsJson.sanitizeProperties(tainted, true);
        assertEquals("org.telegram.messenger", sanitized.get("package_name"));
        assertEquals("hyperos_2", sanitized.get("rom_family"));
        for (String forbidden : AnalyticsJson.UNLINKED_FORBIDDEN_KEYS) {
            assertFalse("Unlinked sanitizer must strip " + forbidden, sanitized.containsKey(forbidden));
        }
        assertFalse("Unlinked allowlist must strip aliases like $device_model",
                sanitized.containsKey("$device_model"));
        assertFalse("Unlinked allowlist must strip aliases like distinct_id",
                sanitized.containsKey("distinct_id"));

        // Regular sanitizer must enforce strict allowlist, blocking package aliases (appId, $bundle_id, etc.).
        Map<String, Object> regularAlias = new LinkedHashMap<>();
        regularAlias.put("app_id", "org.telegram.messenger");
        regularAlias.put("appId", "org.telegram.messenger");
        regularAlias.put("$bundle_id", "org.telegram.messenger");
        regularAlias.put("application_id", "org.telegram.messenger");
        regularAlias.put("bundle_id", "org.telegram.messenger");
        regularAlias.put("pkg_name", "org.telegram.messenger");
        regularAlias.put("tab", "apps");
        Map<String, Object> regularClean = AnalyticsJson.sanitizeProperties(regularAlias, false);
        assertEquals("apps", regularClean.get("tab"));
        assertFalse(regularClean.containsKey("app_id"));
        assertFalse(regularClean.containsKey("appId"));
        assertFalse(regularClean.containsKey("$bundle_id"));
        assertFalse(regularClean.containsKey("application_id"));
        assertFalse(regularClean.containsKey("bundle_id"));
        assertFalse(regularClean.containsKey("pkg_name"));

        // Direct construction bypassing sanitizeProperties with appId / $bundle_id must also be rejected.
        Map<String, Object> bypassedRegular = new LinkedHashMap<>(regularClean);
        bypassedRegular.put("appId", "org.telegram.messenger");
        assertTrue(AnalyticsJson.encodeBatchPayload("phc_key_1234", Collections.singletonList(
                new AnalyticsJson.EventRecord(
                        "tab_view", "11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222",
                        "2026-12-11T12:34:56Z", bypassedRegular, false, 1L, 0)))
                .endsWith("\"batch\":[]}"));
        Map<String, Object> bypassedBundle = new LinkedHashMap<>(regularClean);
        bypassedBundle.put("$bundle_id", "org.telegram.messenger");
        assertTrue(AnalyticsJson.encodeBatchPayload("phc_key_1234", Collections.singletonList(
                new AnalyticsJson.EventRecord(
                        "tab_view", "11111111-1111-4111-8111-111111111111", "22222222-2222-4222-8222-222222222222",
                        "2026-12-11T12:34:56Z", bypassedBundle, false, 1L, 0)))
                .endsWith("\"batch\":[]}"));

        // Even if someone bypasses sanitizeProperties and forces alias keys, non-UUIDv4 distinct_id,
        // arbitrary rom_family, invalid UTC day timestamps, or control-char keys into an EventRecord,
        // encodeBatchPayload must refuse to serialize those records.
        Map<String, Object> unlinkedAliasBypass = new LinkedHashMap<>(sanitized);
        unlinkedAliasBypass.put("$device_model", "24031PN0DC");
        AnalyticsJson.EventRecord aliasRecord = new AnalyticsJson.EventRecord(
                AnalyticsJson.EVENT_WATCHED_APP_SIGNAL,
                "11111111-1111-4111-8111-111111111111",
                "22222222-2222-4222-8222-222222222222",
                "2026-12-11T00:00:00Z",
                unlinkedAliasBypass,
                true,
                1L,
                0);
        assertTrue(AnalyticsJson.encodeBatchPayload("phc_key_1234", Collections.singletonList(aliasRecord))
                .endsWith("\"batch\":[]}"));

        AnalyticsJson.EventRecord nonUuidUnlinked = new AnalyticsJson.EventRecord(
                AnalyticsJson.EVENT_WATCHED_APP_SIGNAL,
                "not-a-uuidv4",
                "22222222-2222-4222-8222-222222222222",
                "2026-12-11T00:00:00Z",
                sanitized,
                true,
                1L,
                0);
        assertTrue(AnalyticsJson.encodeBatchPayload("phc_key_1234", Collections.singletonList(nonUuidUnlinked))
                .endsWith("\"batch\":[]}"));

        Map<String, Object> badRomFamilyProps = new LinkedHashMap<>(sanitized);
        badRomFamilyProps.put("rom_family", "2.0.105.0.VNACNXM");
        assertFalse("Arbitrary rom_family must be stripped from unlinked signals",
                AnalyticsJson.sanitizeProperties(badRomFamilyProps, true).containsKey("rom_family"));
        AnalyticsJson.EventRecord badRomFamilyRecord = new AnalyticsJson.EventRecord(
                AnalyticsJson.EVENT_WATCHED_APP_SIGNAL,
                "11111111-1111-4111-8111-111111111111",
                "22222222-2222-4222-8222-222222222222",
                "2026-12-11T00:00:00Z",
                badRomFamilyProps,
                true,
                1L,
                0);
        assertTrue(AnalyticsJson.encodeBatchPayload("phc_key_1234", Collections.singletonList(badRomFamilyRecord))
                .endsWith("\"batch\":[]}"));

        for (String badTs : new String[]{"2026-12-11T12:34:56Z", "2026-99-99T00:00:00Z", "fooT00:00:00Z"}) {
            AnalyticsJson.EventRecord badTimestampRecord = new AnalyticsJson.EventRecord(
                    AnalyticsJson.EVENT_WATCHED_APP_SIGNAL,
                    "11111111-1111-4111-8111-111111111111",
                    "22222222-2222-4222-8222-222222222222",
                    badTs,
                    sanitized,
                    true,
                    1L,
                    0);
            assertTrue("Invalid UTC day timestamp must be rejected: " + badTs,
                    AnalyticsJson.encodeBatchPayload("phc_key_1234", Collections.singletonList(badTimestampRecord))
                            .endsWith("\"batch\":[]}"));
        }

        Map<String, Object> badKeyProps = new LinkedHashMap<>(regularClean);
        badKeyProps.put("bad\nkey", "v");
        AnalyticsJson.EventRecord badKeyRecord = new AnalyticsJson.EventRecord(
                "tab_view",
                "11111111-1111-4111-8111-111111111111",
                "22222222-2222-4222-8222-222222222222",
                "2026-12-11T12:34:56Z",
                badKeyProps,
                false,
                1L,
                0);
        assertTrue(AnalyticsJson.encodeBatchPayload("phc_key_1234", Collections.singletonList(badKeyRecord))
                .endsWith("\"batch\":[]}"));
    }

    @Test
    public void bucketingAndDisconnectReasonPrivacy() {
        assertEquals("unavailable", AnalyticsConfig.bucketCount24h(null));
        assertEquals("0", AnalyticsConfig.bucketCount24h(0));
        assertEquals("1_2", AnalyticsConfig.bucketCount24h(2));
        assertEquals("3_5", AnalyticsConfig.bucketCount24h(5));
        assertEquals("6_15", AnalyticsConfig.bucketCount24h(15));
        assertEquals("16_plus", AnalyticsConfig.bucketCount24h(16));

        assertEquals("unavailable", AnalyticsConfig.bucketLatencySec24h(null));
        assertEquals("0s", AnalyticsConfig.bucketLatencySec24h(0));
        assertEquals("1_60s", AnalyticsConfig.bucketLatencySec24h(60));
        assertEquals("1_5m", AnalyticsConfig.bucketLatencySec24h(300));
        assertEquals("5_30m", AnalyticsConfig.bucketLatencySec24h(1800));
        assertEquals("30m_plus", AnalyticsConfig.bucketLatencySec24h(1801));

        assertEquals("0", AnalyticsConfig.bucketWatchedCount(0));
        assertEquals("1_3", AnalyticsConfig.bucketWatchedCount(3));
        assertEquals("4_8", AnalyticsConfig.bucketWatchedCount(8));
        assertEquals("9_15", AnalyticsConfig.bucketWatchedCount(15));
        assertEquals("16_plus", AnalyticsConfig.bucketWatchedCount(16));

        assertEquals("unknown", AnalyticsConfig.bucketAttentionCount(-1));
        assertEquals("0", AnalyticsConfig.bucketAttentionCount(0));
        assertEquals("1", AnalyticsConfig.bucketAttentionCount(1));
        assertEquals("2_3", AnalyticsConfig.bucketAttentionCount(3));
        assertEquals("4_plus", AnalyticsConfig.bucketAttentionCount(4));

        assertEquals("unavailable", AnalyticsConfig.classifyDeepDoze(false,
                new DeviceIdleParser.DeepDozeInfo(30_000L, 0L, 0L, 0L)));
        assertEquals("shortened_under_1m", AnalyticsConfig.classifyDeepDoze(true,
                new DeviceIdleParser.DeepDozeInfo(50_000L, 0L, 0L, 0L)));
        assertEquals("shortened_1_5m", AnalyticsConfig.classifyDeepDoze(true,
                new DeviceIdleParser.DeepDozeInfo(120_000L, 0L, 0L, 0L)));
        assertEquals("normal", AnalyticsConfig.classifyDeepDoze(true,
                new DeviceIdleParser.DeepDozeInfo(1_800_000L, 0L, 0L, 0L)));

        assertEquals("none", AnalyticsConfig.classifyDisconnectReason(0, "IO_FIN"));
        assertEquals("connection_closed", AnalyticsConfig.classifyDisconnectReason(2, "IO_FIN"));
        assertEquals("other", AnalyticsConfig.classifyDisconnectReason(2, "RAW_SECRET_HOSTNAME_FAILURE"));
    }

    @Test
    public void jsonSerializerEnforcesPrivacyIsolationDayTimestampsAndSamples() {
        assertEquals("2026-01-01T00:00:00Z", AnalyticsJson.formatIsoUtcDay(1767276789000L));

        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("$process_person_profile", Boolean.TRUE);
        raw.put("$ip", "1.2.3.4");
        raw.put("package_name", "org.telegram.messenger");
        raw.put("long_dump", "x".repeat(AnalyticsJson.MAX_STRING_VALUE_LENGTH + 1));
        raw.put("control_chars", "bad\nvalue");
        raw.put("tab", "connection");
        raw.put("device_model", "a\"b\\c");

        Map<String, Object> regular = AnalyticsJson.sanitizeProperties(raw, false);
        assertEquals(Boolean.FALSE, regular.get("$process_person_profile"));
        assertEquals("0.0.0.0", regular.get("$ip"));
        assertFalse("Regular events must drop package_name", regular.containsKey("package_name"));
        assertFalse("Overlong strings must be dropped", regular.containsKey("long_dump"));
        assertFalse("Control characters must be dropped", regular.containsKey("control_chars"));
        assertEquals("connection", regular.get("tab"));

        Map<String, Object> unlinked = AnalyticsJson.sanitizeProperties(raw, true);
        assertEquals("org.telegram.messenger", unlinked.get("package_name"));
        assertEquals(Boolean.FALSE, unlinked.get("$process_person_profile"));
        assertEquals("0.0.0.0", unlinked.get("$ip"));

        AnalyticsJson.EventRecord regRec = new AnalyticsJson.EventRecord(
                "tab_view", "11111111-1111-4111-8111-111111111111", "evt-uuid-1", "2026-01-01T00:00:00Z", regular, false, 1L, 0);
        AnalyticsJson.EventRecord unlinkedRec = new AnalyticsJson.EventRecord(
                "watched_app_signal", "22222222-2222-4222-8222-222222222222", "evt-uuid-2", "2026-01-01T00:00:00Z", unlinked, true, 1L, 0);

        // Serializer must refuse to mix unlinked signals into a multi-event batch.
        String mixedBatch = AnalyticsJson.encodeBatchPayload("phc_key_1234", Arrays.asList(regRec, unlinkedRec));
        assertTrue(mixedBatch.contains("\"uuid\":\"evt-uuid-1\""));
        assertTrue(mixedBatch.contains("a\\\"b\\\\c"));
        assertFalse(mixedBatch.contains("watched_app_signal"));
        assertFalse(mixedBatch.contains("org.telegram.messenger"));

        // Single-element unlinked batch encodes cleanly.
        String singleUnlinked = AnalyticsJson.encodeBatchPayload("phc_key_1234", Collections.singletonList(unlinkedRec));
        assertTrue(singleUnlinked.contains("\"event\":\"watched_app_signal\""));
        assertTrue(singleUnlinked.contains("\"uuid\":\"evt-uuid-2\""));
        assertTrue(singleUnlinked.contains("org.telegram.messenger"));
    }

    @Test
    public void transportOverridesUserAgentDisablesRedirectsAndClassifiesHttpCodes() throws Exception {
        FakeHttpURLConnection okConn = new FakeHttpURLConnection(new URL("https://eu.i.posthog.com/batch/"), 200);
        AnalyticsTransport okTransport = new AnalyticsTransport(url -> okConn);
        AnalyticsTransport.SendOutcome ok = okTransport.sendBatch(
                "https://eu.i.posthog.com/batch/", "{\"batch\":[]}", "1.4.1");
        assertEquals(AnalyticsTransport.SendOutcome.SUCCESS, ok);
        assertEquals("POST", okConn.getRequestMethod());
        assertFalse(okConn.getInstanceFollowRedirects());
        assertEquals("Vigil/1.4.1", okConn.headers.get("User-Agent"));
        assertFalse(okConn.headers.get("User-Agent").contains("Dalvik"));
        assertTrue(okConn.disconnected);
        assertEquals("{\"batch\":[]}", okConn.writtenBody());

        assertEquals(AnalyticsTransport.SendOutcome.PERMANENT_FAILURE,
                new AnalyticsTransport(url -> new FakeHttpURLConnection(url, 302))
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));
        assertEquals(AnalyticsTransport.SendOutcome.PERMANENT_FAILURE,
                new AnalyticsTransport(url -> new FakeHttpURLConnection(url, 400))
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));
        assertEquals(AnalyticsTransport.SendOutcome.PERMANENT_FAILURE,
                new AnalyticsTransport(url -> new FakeHttpURLConnection(url, 401))
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));
        assertEquals(AnalyticsTransport.SendOutcome.TRANSIENT_FAILURE,
                new AnalyticsTransport(url -> new FakeHttpURLConnection(url, 429))
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));
        assertEquals(AnalyticsTransport.SendOutcome.TRANSIENT_FAILURE,
                new AnalyticsTransport(url -> new FakeHttpURLConnection(url, 503))
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));
        assertEquals(AnalyticsTransport.SendOutcome.TRANSIENT_FAILURE,
                new AnalyticsTransport(url -> { throw new IOException("timeout"); })
                        .sendBatch("https://eu.i.posthog.com/batch/", "{}", "1.4.1"));

        // Cancelling before connection registration must abort without writing any request bytes.
        AnalyticsTransport.CancelHandle preCancelHandle = new AnalyticsTransport.CancelHandle();
        FakeHttpURLConnection abortedConn = new FakeHttpURLConnection(
                new URL("https://eu.i.posthog.com/batch/"), 200);
        AnalyticsTransport preCancelTransport = new AnalyticsTransport(url -> {
            preCancelHandle.cancel();
            return abortedConn;
        });
        assertEquals(AnalyticsTransport.SendOutcome.ABORTED_BEFORE_WRITE,
                preCancelTransport.sendBatch(
                        "https://eu.i.posthog.com/batch/", "{\"batch\":[1]}", "1.4.1",
                        preCancelHandle, () -> true));
        assertTrue("Cancelled connection must be disconnected", abortedConn.disconnected);
        assertEquals("Aborted request must write 0 bytes", "", abortedConn.writtenBody());

        // Cancelling AFTER payload bytes were written returns ABORTED_AFTER_WRITE so runtime keeps stagger.
        AnalyticsTransport.CancelHandle postWriteHandle = new AnalyticsTransport.CancelHandle();
        FakeHttpURLConnection postWriteConn = new FakeHttpURLConnection(
                new URL("https://eu.i.posthog.com/batch/"), 200) {
            @Override public int getResponseCode() {
                postWriteHandle.cancel();
                throw new RuntimeException("socket closed");
            }
        };
        assertEquals(AnalyticsTransport.SendOutcome.ABORTED_AFTER_WRITE,
                new AnalyticsTransport(url -> postWriteConn).sendBatch(
                        "https://eu.i.posthog.com/batch/", "{\"batch\":[1]}", "1.4.1",
                        postWriteHandle, () -> true));
        assertEquals("{\"batch\":[1]}", postWriteConn.writtenBody());

        // CancellableSSLSocketFactory must block socket creation once cancelled and close tracked sockets on cancel.
        AnalyticsTransport.CancelHandle socketHandle = new AnalyticsTransport.CancelHandle();
        final Socket trackedSocket = new Socket();
        SSLSocketFactory stubFactory = new SSLSocketFactory() {
            @Override public String[] getDefaultCipherSuites() { return new String[0]; }
            @Override public String[] getSupportedCipherSuites() { return new String[0]; }
            @Override public Socket createSocket(Socket s, String host, int port, boolean autoClose) { return trackedSocket; }
            @Override public Socket createSocket(String host, int port) { return trackedSocket; }
            @Override public Socket createSocket(String host, int port, InetAddress localHost, int localPort) { return trackedSocket; }
            @Override public Socket createSocket(InetAddress host, int port) { return trackedSocket; }
            @Override public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) { return trackedSocket; }
        };
        AnalyticsTransport.CancellableSSLSocketFactory cancellableFactory =
                new AnalyticsTransport.CancellableSSLSocketFactory(stubFactory, socketHandle, () -> true);
        assertSame(trackedSocket, cancellableFactory.createSocket("eu.i.posthog.com", 443));
        assertFalse(trackedSocket.isClosed());
        socketHandle.cancel();
        assertTrue("CancelHandle.cancel() must close active tracked socket", trackedSocket.isClosed());
        try {
            cancellableFactory.createSocket("eu.i.posthog.com", 443);
            fail("Cancelled SSLSocketFactory must refuse new sockets");
        } catch (IOException expected) {
            assertEquals("aborted", expected.getMessage());
        }
    }

    private static class FakeHttpURLConnection extends HttpURLConnection {
        final int statusCode;
        final Map<String, String> headers = new LinkedHashMap<>();
        final ByteArrayOutputStream output = new ByteArrayOutputStream();
        boolean disconnected;

        FakeHttpURLConnection(URL u, int statusCode) {
            super(u);
            this.statusCode = statusCode;
        }

        @Override public void connect() { }
        @Override public void disconnect() { disconnected = true; }
        @Override public boolean usingProxy() { return false; }

        @Override public void setRequestProperty(String key, String value) {
            headers.put(key, value);
        }

        @Override public OutputStream getOutputStream() {
            return output;
        }

        @Override public int getResponseCode() {
            return statusCode;
        }

        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream("{\"status\":1}".getBytes(StandardCharsets.UTF_8));
        }

        @Override public InputStream getErrorStream() {
            return new ByteArrayInputStream("error".getBytes(StandardCharsets.UTF_8));
        }

        String writtenBody() {
            return output.toString(StandardCharsets.UTF_8);
        }
    }
}
