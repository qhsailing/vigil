package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class PackageListTest {
    @Test public void parsePreservesOrderAndDeduplicates() {
        assertEquals(java.util.Arrays.asList("com.a","com.b"),new java.util.ArrayList<>(PackageList.parse(" com.a,com.b,com.a ")));
    }
    @Test public void emptyAndMissingListsHaveNoMembers() {
        assertTrue(PackageList.parse(null).isEmpty());assertTrue(PackageList.parse(" , ").isEmpty());
    }
    @Test public void similarlyNamedPackagesRemainDistinct() {
        assertFalse(PackageList.parse("com.google.android.gms.fake").contains("com.google.android.gms"));
    }

    @Test public void rejectsCommandAndListInjection() {
        for (String key : new String[]{"", "--user", "bad key", "x;reboot", "x\ny", "../system"}) {
            assertFalse(key, PackageList.validKey(key));
        }
        for (String pkg : new String[]{"", "com.a,com.b", "com.a;reboot", "com.a\n", "--help", "com..app"}) {
            assertFalse(pkg, PackageList.validPackage(pkg));
        }
        assertTrue(PackageList.validKey("MILLET_NO_RESTRICT_APP"));
        assertTrue(PackageList.validPackage("com.example_app.client2"));
    }

    @Test public void appendIfAbsentHandlesNullEmptyAndWhitespace() {
        for (String raw : new String[]{null, "", "   ", " , ", " , , "}) {
            PackageList.AppendResult result = PackageList.appendIfAbsent(raw, SystemPushPolicy.GMS_PACKAGE);
            assertTrue("Expected change for: " + raw, result.changed());
            assertEquals(SystemPushPolicy.GMS_PACKAGE, result.value());
        }
    }

    @Test public void appendIfAbsentPreservesRawEntriesAndTrailingCommaStyleVerbatim() {
        PackageList.AppendResult spaced = PackageList.appendIfAbsent(
                "com.a, com.b, com.a", SystemPushPolicy.GMS_PACKAGE);
        assertTrue(spaced.changed());
        assertEquals("com.a, com.b, com.a, com.google.android.gms", spaced.value());

        PackageList.AppendResult trailing = PackageList.appendIfAbsent(
                "com.a,com.b,com.a,", SystemPushPolicy.GMS_PACKAGE);
        assertTrue(trailing.changed());
        assertEquals("com.a,com.b,com.a,com.google.android.gms,", trailing.value());

        PackageList.AppendResult single = PackageList.appendIfAbsent(
                "com.example.app", SystemPushPolicy.GMS_PACKAGE);
        assertTrue(single.changed());
        assertEquals("com.example.app,com.google.android.gms", single.value());

        PackageList.AppendResult trailingSpaceComma = PackageList.appendIfAbsent(
                "com.a, com.b, ", SystemPushPolicy.GMS_PACKAGE);
        assertTrue(trailingSpaceComma.changed());
        assertEquals("com.a, com.b, com.google.android.gms,", trailingSpaceComma.value());

        PackageList.AppendResult trailingSpaceEntry = PackageList.appendIfAbsent(
                "com.a,com.b ", SystemPushPolicy.GMS_PACKAGE);
        assertTrue(trailingSpaceEntry.changed());
        assertEquals("com.a,com.b ,com.google.android.gms", trailingSpaceEntry.value());

        PackageList.AppendResult trailingTabEntry = PackageList.appendIfAbsent(
                "com.a\t", SystemPushPolicy.GMS_PACKAGE);
        assertTrue(trailingTabEntry.changed());
        assertEquals("com.a\t,com.google.android.gms", trailingTabEntry.value());
    }

    @Test public void appendIfAbsentNoOpsWhenExactGmsPresentButAppendsWhenOnlyPrefixMatches() {
        String exact = "com.a, com.google.android.gms, com.b";
        PackageList.AppendResult unchanged = PackageList.appendIfAbsent(exact, SystemPushPolicy.GMS_PACKAGE);
        assertFalse(unchanged.changed());
        assertEquals(exact, unchanged.value());

        PackageList.AppendResult prefixOnly = PackageList.appendIfAbsent(
                "com.google.android.gms.persistent", SystemPushPolicy.GMS_PACKAGE);
        assertTrue(prefixOnly.changed());
        assertEquals("com.google.android.gms.persistent,com.google.android.gms", prefixOnly.value());
        assertTrue(PackageList.containsPackage(prefixOnly.value(), SystemPushPolicy.GMS_PACKAGE));
    }

    @Test public void appendIfAbsentRejectsControlCharactersAndOversizedPayloads() {
        for (String bad : new String[]{
                "com.a\ncom.b", "com.a\rcom.b", "com.a\r", "com.a\0com.b", "\u0007com.a",
                "com.a\u007fcom.b", "com.a\u0080com.b", "com.a\u009fcom.b"}) {
            try {
                PackageList.appendIfAbsent(bad, SystemPushPolicy.GMS_PACKAGE);
                fail("Expected IllegalArgumentException for control chars");
            } catch (IllegalArgumentException expected) { }
        }
        StringBuilder oversized = new StringBuilder(PackageList.MAX_LIST_BYTES + 64);
        while (oversized.length() <= PackageList.MAX_LIST_BYTES) {
            oversized.append("com.example.a,");
        }
        try {
            PackageList.appendIfAbsent(oversized.toString(), SystemPushPolicy.GMS_PACKAGE);
            fail("Expected IllegalArgumentException for oversized payload");
        } catch (IllegalArgumentException expected) { }
    }

}
