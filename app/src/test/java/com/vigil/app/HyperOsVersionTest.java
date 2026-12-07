package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class HyperOsVersionTest {
    @Test public void resolvesHyperOs4WithSuffixAndStripsLeadingOsPrefix() {
        HyperOsVersion.Info prefixed = HyperOsVersion.resolve(
                "OS4.0.5.0.XOCCNXM.D02", "OS4.0", "4", "V816",
                "OS4.0.5.0.XOCCNXM.D02", "Xiaomi", "Xiaomi");
        assertNotNull(prefixed);
        assertEquals("HyperOS", prefixed.label);
        assertEquals("4.0.5.0.XOCCNXM.D02", prefixed.version);
        assertEquals("HyperOS: 4.0.5.0.XOCCNXM.D02", prefixed.formatLine());

        HyperOsVersion.Info unprefixed = HyperOsVersion.resolve(
                "4.0.5.0.XOCCNXM.D02", "OS4.0", "4", "V816",
                "4.0.5.0.XOCCNXM.D02", "Xiaomi", "Xiaomi");
        assertNotNull(unprefixed);
        assertEquals("HyperOS: 4.0.5.0.XOCCNXM.D02", unprefixed.formatLine());
    }

    @Test public void prefersMoreSpecificBuildIncrementalSuffixWhenMatchingMiOsBase() {
        HyperOsVersion.Info info = HyperOsVersion.resolve(
                "OS4.0.5.0.XOCCNXM", "OS4.0", "4", "V816",
                "OS4.0.5.0.XOCCNXM.D02", "Xiaomi", "Xiaomi");
        assertNotNull(info);
        assertEquals("HyperOS: 4.0.5.0.XOCCNXM.D02", info.formatLine());
    }

    @Test public void ignoresLegacyV816BuildIncrementalWhenMiOsIncrementalIsPresent() {
        HyperOsVersion.Info hyperOs1 = HyperOsVersion.resolve(
                "OS1.0.12.0.UNCCNXM", "OS1.0", "1", "V816",
                "V816.0.12.0.UNCCNXM", "Xiaomi", "Xiaomi");
        assertNotNull(hyperOs1);
        assertEquals("HyperOS: 1.0.12.0.UNCCNXM", hyperOs1.formatLine());

        HyperOsVersion.Info devBuild = HyperOsVersion.resolve(
                "OS1.0.23.11.19.DEV", "OS1.0", "1", "V816",
                "V816.0.23.11.19.DEV", "Xiaomi", "Redmi");
        assertNotNull(devBuild);
        assertEquals("HyperOS: 1.0.23.11.19.DEV", devBuild.formatLine());

        HyperOsVersion.Info hyperOs3 = HyperOsVersion.resolve(
                "OS3.0.303.0.WOJMIXM", "OS3.0", "3", "V816",
                "OS3.0.303.0.WOJMIXM", "Xiaomi", "POCO");
        assertNotNull(hyperOs3);
        assertEquals("HyperOS: 3.0.303.0.WOJMIXM", hyperOs3.formatLine());
    }

    @Test public void fallsBackToBuildIncrementalOrVersionNameWhenMiOsIncrementalMissing() {
        HyperOsVersion.Info fromBuild = HyperOsVersion.resolve(
                null, "OS4.0", "4", "V816",
                "4.0.5.0.XOCCNXM.D02", "Xiaomi", "Xiaomi");
        assertNotNull(fromBuild);
        assertEquals("HyperOS: 4.0.5.0.XOCCNXM.D02", fromBuild.formatLine());

        HyperOsVersion.Info fromName = HyperOsVersion.resolve(
                "", "OS2.0", "2", "V816",
                "V816.0.10.0.VOCCNXM", "Xiaomi", "Xiaomi");
        assertNotNull(fromName);
        assertEquals("HyperOS: 2.0", fromName.formatLine());

        HyperOsVersion.Info fromCodeOnly = HyperOsVersion.resolve(
                null, null, "4", null,
                "16571990", "Xiaomi", "Xiaomi");
        assertNotNull(fromCodeOnly);
        assertEquals("HyperOS: 4", fromCodeOnly.formatLine());
    }

    @Test public void fallsBackToPublicBuildIncrementalWhenSystemPropertiesUnavailable() {
        HyperOsVersion.Info prefixed = HyperOsVersion.resolve(
                null, null, null, null,
                "OS4.0.5.0.XOCCNXM.D02", "Xiaomi", "Xiaomi");
        assertNotNull(prefixed);
        assertEquals("HyperOS: 4.0.5.0.XOCCNXM.D02", prefixed.formatLine());

        HyperOsVersion.Info unprefixedXiaomi = HyperOsVersion.resolve(
                null, null, null, null,
                "4.0.5.0.XOCCNXM.D02", "Xiaomi", "Xiaomi");
        assertNotNull(unprefixedXiaomi);
        assertEquals("HyperOS: 4.0.5.0.XOCCNXM.D02", unprefixedXiaomi.formatLine());

        HyperOsVersion.Info unprefixedNonXiaomi = HyperOsVersion.resolve(
                null, null, null, null,
                "4.0.5.0.XOCCNXM.D02", "Google", "google");
        assertNull(unprefixedNonXiaomi);
    }

    @Test public void handlesV816AndLegacyMiuiDistinctly() {
        HyperOsVersion.Info v816Only = HyperOsVersion.resolve(
                null, null, null, "V816",
                "V816.0.5.0.UNCCNXM", "Xiaomi", "Xiaomi");
        assertNotNull(v816Only);
        assertEquals("HyperOS: V816.0.5.0.UNCCNXM", v816Only.formatLine());

        HyperOsVersion.Info miui14 = HyperOsVersion.resolve(
                null, null, null, "V140",
                "V14.0.8.0.TMCCNXM", "Xiaomi", "Xiaomi");
        assertNotNull(miui14);
        assertEquals("MIUI: V14.0.8.0.TMCCNXM", miui14.formatLine());

        HyperOsVersion.Info miuiNameOnly = HyperOsVersion.resolve(
                null, null, null, "V140",
                "", "Xiaomi", "Xiaomi");
        assertNotNull(miuiNameOnly);
        assertEquals("MIUI: V140", miuiNameOnly.formatLine());
    }

    @Test public void returnsNullForNonHyperOsAndSanitizesWhitespace() {
        assertNull(HyperOsVersion.resolve(
                null, null, null, null, "16571990", "Google", "google"));
        assertNull(HyperOsVersion.resolve(
                "", "", "", "", "S928BXXU1AXB5", "samsung", "samsung"));
        assertNull(HyperOsVersion.resolve(
                null, null, null, null, "eng.root.20261125", "Xiaomi", "Xiaomi"));

        HyperOsVersion.Info sanitized = HyperOsVersion.resolve(
                "  OS4.0.5.0.XOCCNXM.D02 \n ", null, null, null,
                null, "Xiaomi", "Xiaomi");
        assertNotNull(sanitized);
        assertEquals("4.0.5.0.XOCCNXM.D02", sanitized.version);
        assertFalse(sanitized.formatLine().contains("\n"));

        HyperOsVersion.Info literalOs = HyperOsVersion.resolve(
                "OS", null, null, null, null, "Xiaomi", "Xiaomi");
        assertNotNull(literalOs);
        assertEquals("OS", literalOs.version);
    }
}
