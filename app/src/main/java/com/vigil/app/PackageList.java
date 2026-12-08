package com.vigil.app;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;

/** Pure list operations shared by the ordinary and privileged processes. */
final class PackageList {
    static final int MAX_LIST_BYTES = 32768;

    record AppendResult(boolean changed, String value) { }

    private PackageList() {}

    static boolean validKey(String key) {
        return key != null && key.length() <= 128 && key.matches("[A-Za-z0-9_.]+");
    }

    static boolean validPackage(String name) {
        return name != null && name.length() <= 255
                && name.matches("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)+");
    }

    static LinkedHashSet<String> parse(String value) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (value != null) for (String part : value.split(",")) {
            String item = part.trim();
            if (!item.isEmpty()) result.add(item);
        }
        return result;
    }

    static boolean containsPackage(String raw, String targetPackage) {
        return validPackage(targetPackage) && parse(raw).contains(targetPackage);
    }

    /**
     * Appends {@code targetPackage} if absent while preserving existing entries, order, separator
     * style, and trailing-comma convention verbatim, rejecting control characters or oversized payloads.
     */
    static AppendResult appendIfAbsent(String currentRaw, String targetPackage) {
        if (!validPackage(targetPackage)) {
            throw new IllegalArgumentException("Invalid target package");
        }
        if (currentRaw != null) {
            if (currentRaw.getBytes(StandardCharsets.UTF_8).length > MAX_LIST_BYTES) {
                throw new IllegalArgumentException("Whitelist payload exceeds maximum byte length");
            }
            for (int i = 0; i < currentRaw.length(); i++) {
                char ch = currentRaw.charAt(i);
                if (ch == '\0' || ch == '\r' || ch == '\n' || (ch < 0x20 && ch != '\t')) {
                    throw new IllegalArgumentException("Whitelist contains control characters");
                }
            }
        }
        LinkedHashSet<String> items = parse(currentRaw);
        if (items.contains(targetPackage)) {
            return new AppendResult(false, currentRaw == null ? "" : currentRaw);
        }
        if (items.isEmpty()) {
            return new AppendResult(true, targetPackage);
        }
        // Preserve existing entries, trailing spaces/tabs, and separators verbatim; only append targetPackage at the end.
        boolean trailingComma = endsWithCommaIgnoringSpaces(currentRaw);
        boolean spacedSeparator = currentRaw.contains(", ");
        String result;
        if (trailingComma) {
            char last = currentRaw.charAt(currentRaw.length() - 1);
            boolean alreadyEndsWithSpace = last == ' ' || last == '\t';
            result = currentRaw + (!alreadyEndsWithSpace && spacedSeparator ? " " : "") + targetPackage + ",";
        } else {
            result = currentRaw + (spacedSeparator ? ", " : ",") + targetPackage;
        }
        if (result.getBytes(StandardCharsets.UTF_8).length > MAX_LIST_BYTES) {
            throw new IllegalArgumentException("Resulting whitelist exceeds maximum byte length");
        }
        return new AppendResult(true, result);
    }

    private static boolean endsWithCommaIgnoringSpaces(String text) {
        int i = text.length() - 1;
        while (i >= 0) {
            char ch = text.charAt(i);
            if (ch == ' ' || ch == '\t') {
                i--;
            } else {
                return ch == ',';
            }
        }
        return false;
    }

}
