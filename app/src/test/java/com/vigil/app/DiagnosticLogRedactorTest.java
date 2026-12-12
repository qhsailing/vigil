package com.vigil.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DiagnosticLogRedactorTest {

    @Test
    public void classifiesIpv4AndIpv6RangesAndRejectsMalformedCidrOrZones() {
        assertEquals(DiagnosticLogRedactor.IpCategory.FAKEIP_198_18,
                DiagnosticLogRedactor.classifyIpLiteral("198.18.0.1"));
        assertEquals(DiagnosticLogRedactor.IpCategory.FAKEIP_198_18,
                DiagnosticLogRedactor.classifyIpLiteral("/198.19.255.254/24"));
        assertEquals(DiagnosticLogRedactor.IpCategory.IPV4_PUBLIC,
                DiagnosticLogRedactor.classifyIpLiteral("198.20.0.1"));
        assertEquals(DiagnosticLogRedactor.IpCategory.CGNAT_100_64,
                DiagnosticLogRedactor.classifyIpLiteral("100.64.0.1"));
        assertEquals(DiagnosticLogRedactor.IpCategory.CGNAT_100_64,
                DiagnosticLogRedactor.classifyIpLiteral("100.127.255.1"));
        assertEquals(DiagnosticLogRedactor.IpCategory.PRIVATE_V4,
                DiagnosticLogRedactor.classifyIpLiteral("10.0.2.15/24"));
        assertEquals(DiagnosticLogRedactor.IpCategory.PRIVATE_V4,
                DiagnosticLogRedactor.classifyIpLiteral("172.16.5.9"));
        assertEquals(DiagnosticLogRedactor.IpCategory.PRIVATE_V4,
                DiagnosticLogRedactor.classifyIpLiteral("192.168.1.1"));
        assertEquals(DiagnosticLogRedactor.IpCategory.LOOPBACK,
                DiagnosticLogRedactor.classifyIpLiteral("127.0.0.1"));
        assertEquals(DiagnosticLogRedactor.IpCategory.LINK_LOCAL,
                DiagnosticLogRedactor.classifyIpLiteral("169.254.1.2"));
        assertEquals(DiagnosticLogRedactor.IpCategory.DOCUMENTATION_V4,
                DiagnosticLogRedactor.classifyIpLiteral("203.0.113.5"));
        assertEquals(DiagnosticLogRedactor.IpCategory.IPV4_PUBLIC,
                DiagnosticLogRedactor.classifyIpLiteral("142.250.199.188"));

        assertEquals(DiagnosticLogRedactor.IpCategory.LOOPBACK,
                DiagnosticLogRedactor.classifyIpLiteral("::1"));
        assertEquals(DiagnosticLogRedactor.IpCategory.LINK_LOCAL,
                DiagnosticLogRedactor.classifyIpLiteral("fe80::6d1a:cfa2:f60e:6305%wlan0"));
        assertEquals(DiagnosticLogRedactor.IpCategory.ULA_V6,
                DiagnosticLogRedactor.classifyIpLiteral("fc00::1"));
        assertEquals(DiagnosticLogRedactor.IpCategory.ULA_V6,
                DiagnosticLogRedactor.classifyIpLiteral("fd12:3456::1/64"));
        assertEquals(DiagnosticLogRedactor.IpCategory.ULA_V6,
                DiagnosticLogRedactor.classifyIpLiteral("/fec0::3"));
        assertEquals(DiagnosticLogRedactor.IpCategory.IPV6_PUBLIC,
                DiagnosticLogRedactor.classifyIpLiteral("2001:4860:4860::8888"));
        assertEquals(DiagnosticLogRedactor.IpCategory.FAKEIP_198_18,
                DiagnosticLogRedactor.classifyIpLiteral("::ffff:198.18.5.44"));

        // Reject invalid CIDR prefix lengths, IPv4 zone suffixes, bracketed IPv4, and unsafe IPv6 zones.
        assertEquals(DiagnosticLogRedactor.IpCategory.INVALID,
                DiagnosticLogRedactor.classifyIpLiteral("10.0.0.1/33"));
        assertEquals(DiagnosticLogRedactor.IpCategory.INVALID,
                DiagnosticLogRedactor.classifyIpLiteral("10.0.0.1/abc"));
        assertEquals(DiagnosticLogRedactor.IpCategory.INVALID,
                DiagnosticLogRedactor.classifyIpLiteral("10.0.0.1%eth0"));
        assertEquals(DiagnosticLogRedactor.IpCategory.INVALID,
                DiagnosticLogRedactor.classifyIpLiteral("[10.0.0.1]"));
        assertEquals(DiagnosticLogRedactor.IpCategory.INVALID,
                DiagnosticLogRedactor.classifyIpLiteral("fe80::1/129"));
        assertEquals(DiagnosticLogRedactor.IpCategory.INVALID,
                DiagnosticLogRedactor.classifyIpLiteral("fe80::1%bad zone"));
        assertEquals(DiagnosticLogRedactor.IpCategory.INVALID,
                DiagnosticLogRedactor.classifyIpLiteral("not-an-ip"));
    }

    @Test
    public void sanitizesEndpointPrivateDnsAndCategoryOnlyInstallSources() {
        assertEquals("mtalk.google.com (<fakeip_198_18>):5228",
                DiagnosticLogRedactor.sanitizeEndpoint("mtalk.google.com/198.18.5.44,port=5228"));
        assertEquals("alt3-mtalk.google.com (<ipv4_public>):443",
                DiagnosticLogRedactor.sanitizeEndpoint("alt3-mtalk.google.com/142.250.199.188,port=443"));
        assertEquals("none", DiagnosticLogRedactor.sanitizeEndpoint("null"));

        assertEquals("dns.google", DiagnosticLogRedactor.sanitizePrivateDnsHost("dns.google"));
        assertEquals("dns.alidns.com", DiagnosticLogRedactor.sanitizePrivateDnsHost("DNS.ALIDNS.COM"));
        assertEquals("<custom_dot_host>", DiagnosticLogRedactor.sanitizePrivateDnsHost("abc123.dns.nextdns.io"));

        // Install source must emit category enum only, never raw installer package names.
        assertEquals("PLAY_STORE", DiagnosticLogRedactor.classifyInstallSource("com.android.vending"));
        assertEquals("MI_MOVER_MIGRATION", DiagnosticLogRedactor.classifyInstallSource("com.miui.huanji"));
        assertTrue(DiagnosticLogRedactor.isMigrationInstallSource("com.miui.huanji"));
        assertEquals("THIRD_PARTY_STORE", DiagnosticLogRedactor.classifyInstallSource("org.fdroid.fdroid"));
        assertEquals("THIRD_PARTY_INSTALLER", DiagnosticLogRedactor.classifyInstallSource("com.secret.custom.store"));
        assertFalse(DiagnosticLogRedactor.classifyInstallSource("com.secret.custom.store").contains("com.secret"));
        assertFalse(DiagnosticLogRedactor.isMigrationInstallSource("com.android.vending"));
    }

    @Test
    public void globalRedactorStripsSensitiveIdentifiersMixedIpv6TrailingDotAndUnicodeEmails() {
        String hostile = "vigil_version: 1.4.3.1 (code=19, channel=stable)\n"
                + "rom: HyperOS 2.0.105.0.VNACNXM (family=hyperos_2)\n"
                + "app: version=4.12.0.1 at 19:08:04.395\n"
                + "DeviceID: 3838383958488994539\n"
                + "imsi=310260123456789\n"
                + "mail=alice.test+tag@gmail.com and ^nc_~_bob%40example.org_~_^i and 张三%40例子.中国 and user@münchen.de\n"
                + "SSID=\"MyHomeWiFi\" BSSID=aa:bb:cc:11:22:33 mac=02:15:b2:00:00:01\n"
                + "peer=142.250.199.188:5228 sentence_end=142.250.199.188.\n"
                + "mapped=::ffff:142.250.199.188:5228 and v6=2404:6800:4008:c06::bc\n"
                + "prefixed:2404:6800:4008:c06::bd trailing_colon=2404:6800:4008:c06::be: suffix=2404:6800:4008:c06::bf:apple\n"
                + "fullport=2001:4860:4860:0:0:0:0:8888:5228\n"
                + "extra_id=9876543210123456789\n";

        String redacted = DiagnosticLogRedactor.redactReport(hostile);

        assertTrue("4-part vigil_version must remain intact", redacted.contains("vigil_version: 1.4.3.1"));
        assertTrue("HyperOS version must remain intact", redacted.contains("HyperOS 2.0.105.0.VNACNXM"));
        assertTrue("App 4-part version must remain intact", redacted.contains("version=4.12.0.1"));
        assertTrue("Timestamp must remain intact", redacted.contains("19:08:04.395"));
        assertTrue("mail= key prefix must remain intact", redacted.contains("mail=<email>"));
        assertTrue("Gmail delimiter must remain intact", redacted.contains("^nc_~_<email>_~_^i"));

        assertFalse("DeviceID must not leak", redacted.contains("3838383958488994539"));
        assertFalse("IMSI must not leak", redacted.contains("310260123456789"));
        assertFalse("Email must not leak", redacted.contains("alice.test+tag@gmail.com"));
        assertFalse("Percent-encoded email must not leak", redacted.contains("bob%40example.org"));
        assertFalse("Unicode domain email must not leak", redacted.contains("张三"));
        assertFalse("Unicode domain must not leak", redacted.contains("例子.中国"));
        assertFalse("IDN email must not leak", redacted.contains("münchen.de"));
        assertFalse("SSID must not leak", redacted.contains("MyHomeWiFi"));
        assertFalse("MAC must not leak", redacted.contains("aa:bb:cc:11:22:33"));
        assertFalse("MAC 2 must not leak", redacted.contains("02:15:b2:00:00:01"));
        assertFalse("Public IPv4 must not leak", redacted.contains("142.250.199.188"));
        assertFalse("Mixed IPv4-mapped IPv6 prefix must not leak", redacted.contains("::ffff:"));
        assertFalse("Public IPv6 must not leak", redacted.contains("2404:6800:4008:c06"));
        assertFalse("Full IPv6 with port must not leak", redacted.contains("2001:4860:4860"));
        assertFalse("Long standalone ID must not leak", redacted.contains("9876543210123456789"));

        assertTrue(redacted.contains("sentence_end=<ipv4_public>."));
        assertTrue(redacted.contains("mapped=<ipv4_public>:5228"));
        assertTrue(redacted.contains("v6=<ipv6_public>"));
        assertTrue(redacted.contains("prefixed:<ipv6_public>"));
        assertTrue(redacted.contains("trailing_colon=<ipv6_public>:"));
        assertTrue(redacted.contains("suffix=<ipv6_public>:apple"));
        assertTrue(redacted.contains("fullport=<ipv6_public>:5228"));
        assertTrue(redacted.contains("<redacted_mac>"));
        assertTrue(redacted.contains("<redacted_ssid>"));
    }
}
