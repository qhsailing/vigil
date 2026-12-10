package com.vigil.app;

import android.annotation.SuppressLint;
import android.os.Build;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Strictly read-only, zero-permission HyperOS / MIUI version resolver for diagnostic summaries.
 */
final class HyperOsVersion {
    static final String PROP_MI_OS_INCREMENTAL = "ro.mi.os.version.incremental";
    static final String PROP_MI_OS_NAME = "ro.mi.os.version.name";
    static final String PROP_MI_OS_CODE = "ro.mi.os.version.code";
    static final String PROP_MIUI_VERSION_NAME = "ro.miui.ui.version.name";
    static final String PROP_MIUI_BUILD_REGION = "ro.miui.build.region";

    private static final Pattern PREFIXED_HYPEROS_INCREMENTAL =
            Pattern.compile("(?i)^OS\\d+\\.\\d+\\.\\S+$");
    private static final Pattern UNPREFIXED_HYPEROS_INCREMENTAL =
            Pattern.compile("^\\d+\\.\\d+\\.\\d+\\.\\d+\\.[A-Z][A-Z0-9]{4,}(?:\\.[A-Z0-9]+)*$");
    private static final Pattern UNPREFIXED_HYPEROS_DEV_INCREMENTAL =
            Pattern.compile("(?i)^\\d+\\.\\d+\\.\\d+\\.\\d+(?:\\.\\d+)?\\.(?:DEV|BETA)$");
    private static final Pattern V816_INCREMENTAL =
            Pattern.compile("(?i)^V816\\.\\S+$");

    private static final Method SYSTEM_PROPERTIES_GET = findSystemPropertiesGet();

    static final class Info {
        final String label;
        final String version;

        Info(String label, String version) {
            this.label = label;
            this.version = version;
        }

        String formatLine() {
            return label + ": " + version;
        }
    }

    private HyperOsVersion() { }

    static Info readCurrent() {
        return resolve(
                readSystemProperty(PROP_MI_OS_INCREMENTAL),
                readSystemProperty(PROP_MI_OS_NAME),
                readSystemProperty(PROP_MI_OS_CODE),
                readSystemProperty(PROP_MIUI_VERSION_NAME),
                Build.VERSION.INCREMENTAL,
                Build.MANUFACTURER,
                Build.BRAND);
    }

    static Info resolve(String miOsIncremental, String miOsName, String miOsCode,
            String miuiVersionName, String buildIncremental, String manufacturer, String brand) {
        String cleanMiOsIncremental = sanitize(miOsIncremental);
        String cleanMiOsName = sanitize(miOsName);
        String cleanMiOsCode = sanitize(miOsCode);
        String cleanMiuiName = sanitize(miuiVersionName);
        String cleanBuildIncremental = sanitize(buildIncremental);

        if (cleanMiOsIncremental != null) {
            String normalizedMiOs = stripHyperOsPrefix(cleanMiOsIncremental);
            String normalizedBuild = stripHyperOsPrefix(cleanBuildIncremental);
            if (normalizedBuild != null && normalizedBuild.startsWith(normalizedMiOs + ".")) {
                return new Info("HyperOS", normalizedBuild);
            }
            return new Info("HyperOS", normalizedMiOs);
        }

        if (cleanMiOsName != null || cleanMiOsCode != null) {
            String normalizedName = stripHyperOsPrefix(cleanMiOsName);
            if (cleanBuildIncremental != null) {
                String normalizedBuild = stripHyperOsPrefix(cleanBuildIncremental);
                if (looksLikePrefixedHyperOsIncremental(cleanBuildIncremental)
                        || (normalizedName != null && normalizedBuild.startsWith(normalizedName + "."))
                        || looksLikeUnprefixedHyperOsIncremental(cleanBuildIncremental)) {
                    return new Info("HyperOS", normalizedBuild);
                }
            }
            if (normalizedName != null) {
                return new Info("HyperOS", normalizedName);
            }
            if (cleanBuildIncremental != null && V816_INCREMENTAL.matcher(cleanBuildIncremental).matches()) {
                return new Info("HyperOS", cleanBuildIncremental);
            }
            return new Info("HyperOS", cleanMiOsCode);
        }

        if (looksLikePrefixedHyperOsIncremental(cleanBuildIncremental)) {
            return new Info("HyperOS", stripHyperOsPrefix(cleanBuildIncremental));
        }
        if (isXiaomiDevice(manufacturer, brand)
                && looksLikeUnprefixedHyperOsIncremental(cleanBuildIncremental)) {
            return new Info("HyperOS", cleanBuildIncremental);
        }

        if (cleanMiuiName != null) {
            if ("V816".equalsIgnoreCase(cleanMiuiName)) {
                return new Info("HyperOS", cleanBuildIncremental != null
                        ? stripHyperOsPrefix(cleanBuildIncremental) : cleanMiuiName);
            }
            return new Info("MIUI", cleanBuildIncremental != null ? cleanBuildIncremental : cleanMiuiName);
        }

        return null;
    }

    static String readSystemProperty(String key) {
        if (key == null || key.isEmpty() || SYSTEM_PROPERTIES_GET == null) {
            return null;
        }
        try {
            Object raw = SYSTEM_PROPERTIES_GET.getParameterCount() == 2
                    ? SYSTEM_PROPERTIES_GET.invoke(null, key, "")
                    : SYSTEM_PROPERTIES_GET.invoke(null, key);
            return raw instanceof String ? sanitize((String) raw) : null;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return null;
        }
    }

    static String stripOsPrefix(String value) {
        return stripHyperOsPrefix(value);
    }

    static boolean isXiaomiDeviceBrand(String manufacturer, String brand) {
        return isXiaomiDevice(manufacturer, brand);
    }

    private static String stripHyperOsPrefix(String value) {
        String clean = sanitize(value);
        if (clean == null) return null;
        if (clean.length() > 2
                && (clean.startsWith("OS") || clean.startsWith("os")
                        || clean.startsWith("Os") || clean.startsWith("oS"))
                && clean.charAt(2) >= '0' && clean.charAt(2) <= '9') {
            return clean.substring(2);
        }
        return clean;
    }

    private static boolean looksLikePrefixedHyperOsIncremental(String value) {
        return value != null && PREFIXED_HYPEROS_INCREMENTAL.matcher(value).matches();
    }

    private static boolean looksLikeUnprefixedHyperOsIncremental(String value) {
        return value != null && (UNPREFIXED_HYPEROS_INCREMENTAL.matcher(value).matches()
                || UNPREFIXED_HYPEROS_DEV_INCREMENTAL.matcher(value).matches());
    }

    private static boolean isXiaomiDevice(String manufacturer, String brand) {
        return isXiaomiName(manufacturer) || isXiaomiName(brand);
    }

    private static boolean isXiaomiName(String name) {
        String clean = sanitize(name);
        if (clean == null) return false;
        String lower = clean.toLowerCase(Locale.ROOT);
        return "xiaomi".equals(lower) || "redmi".equals(lower) || "poco".equals(lower);
    }

    private static String sanitize(String raw) {
        if (raw == null) return null;
        String singleLine = raw.replace('\r', ' ').replace('\n', ' ').trim();
        return singleLine.isEmpty() ? null : singleLine;
    }

    @SuppressLint("PrivateApi")
    private static Method findSystemPropertiesGet() {
        try {
            Class<?> cls = Class.forName("android.os.SystemProperties");
            try {
                return cls.getMethod("get", String.class, String.class);
            } catch (NoSuchMethodException ignored) {
                return cls.getMethod("get", String.class);
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return null;
        }
    }
}
