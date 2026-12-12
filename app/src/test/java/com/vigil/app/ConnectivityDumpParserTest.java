package com.vigil.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import org.junit.Test;

public class ConnectivityDumpParserTest {

    @Test
    public void parsesNetworksAndVpnUidRangesDropsSsidMacAndStopsAtBoundary() throws IOException {
        String dump = "NetworkProviders for:\n"
                + "  4: VpnNetworkProvider:0\n"
                + "Active default network: 102\n"
                + "Current Networks:\n"
                + "  NetworkAgentInfo{network{102} handle{1} ni{WIFI CONNECTED extra: \"SecretSSID\"} "
                + "Score(Policies : TRANSPORT_PRIMARY&IS_UNMETERED&IS_VALIDATED ; KeepConnected : 0) "
                + "lp{{InterfaceName: wlan0 LinkAddresses: [ fe80::6d1a:cfa2:f60e:6305/64,10.0.2.16/24 ] "
                + "DnsAddresses: [ /fec0::3,/10.0.2.3 ] Domains: null MTU: 1500 "
                + "Routes: [ ::/0 -> fe80::2 wlan0 mtu 0,0.0.0.0/0 -> 10.0.2.2 wlan0 mtu 0 ]}} "
                + "nc{[ Transports: WIFI Capabilities: NOT_METERED&INTERNET&VALIDATED&NOT_VPN "
                + "Specifier: <WifiNetworkAgentSpecifier [SSID=\"AndroidWifi\", BSSID=02:15:b2:00:00:01]> "
                + "TransportInfo: <SSID: \"AndroidWifi\", MAC: 02:15:b2:00:00:00> UnderlyingNetworks: Null]}}\n"
                + "  NetworkAgentInfo{network{105} handle{2} ni{VPN CONNECTED extra: } "
                + "Score(Policies : IS_UNMETERED&IS_VALIDATED ; KeepConnected : 0) "
                + "lp{{InterfaceName: tun0 LinkAddresses: [ 172.19.0.1/30 ] DnsAddresses: [ /198.18.0.2 ] "
                + "MTU: 9000 Routes: [ 0.0.0.0/0 -> 0.0.0.0 tun0 mtu 9000 ]}} "
                + "nc{[ Transports: VPN Capabilities: NOT_METERED&INTERNET&VALIDATED "
                + "OwnerUid: 10310 Uids: <{0-10227, 10229-99999}> UnderlyingNetworks: [102]]}}\n"
                + "  NetworkAgentInfo{network{109} handle{3} ni{VPN SUSPENDED extra: } "
                + "Score(Policies : IS_UNMETERED ; KeepConnected : 0) "
                + "lp{{InterfaceName: tun1 LinkAddresses: [ 172.20.0.1/30 ] DnsAddresses: [ /10.0.0.2 ] "
                + "MTU: 1500 Routes: [ 0.0.0.0/0 -> 0.0.0.0 tun1 mtu 1500 ]}} "
                + "nc{[ Transports: VPN Capabilities: NOT_METERED&INTERNET "
                + "OwnerUid: 1010310 Uids: <{1000000-1099999}> UnderlyingNetworks: [102]]}}\n"
                + "  NetworkAgentInfo{network{110} handle{4} ni{VPN CONNECTED extra: } "
                + "Score(Policies : IS_UNMETERED ; KeepConnected : 0) "
                + "lp{{InterfaceName: tun2 LinkAddresses: [ 172.21.0.1/30 ] DnsAddresses: [ /10.0.0.3 ] "
                + "MTU: 1500 Routes: [ 0.0.0.0/0 -> 0.0.0.0 tun2 mtu 1500 ]}} "
                + "nc{[ Transports: VPN Capabilities: NOT_METERED&INTERNET "
                + "OwnerUid: 10311 Uid: 10183 UnderlyingNetworks: [102]]}}\n"
                + "  NetworkAgentInfo{network{111} handle{5} ni{VPN CONNECTED extra: } "
                + "Score(Policies : IS_UNMETERED ; KeepConnected : 0) "
                + "lp{{InterfaceName: tun3 LinkAddresses: [ 172.22.0.1/30 ] DnsAddresses: [ /10.0.0.4 ] "
                + "MTU: 1500 Routes: [ 0.0.0.0/0 -> 0.0.0.0 tun3 mtu 1500 ]}} "
                + "nc{[ Transports: VPN Capabilities: NOT_METERED&INTERNET UnderlyingNetworks: [102]]}}\n"
                + "    Requests: REQUEST:1\n"
                + "      NetworkRequest [ LISTEN id=9, RequestorPkg: com.unwatched.secret ]\n"
                + "Status for known UIDs:\n"
                + "  UID=10228 blocked=0\n";

        ConnectivityDumpParser.ParseOutcome outcome =
                ConnectivityDumpParser.parseWithBoundary(new StringReader(dump));
        assertNotNull(outcome);
        assertTrue("Parser must stop at next top-level heading", outcome.stoppedAtBoundary());
        ConnectivityDumpParser.Report report = outcome.report();
        assertEquals(Integer.valueOf(102), report.activeDefaultNetId());
        assertEquals(5, report.networks().size());

        ConnectivityDumpParser.NetworkSummary wifi = report.networks().get(0);
        assertEquals(102, wifi.netId());
        assertTrue(wifi.validated());
        assertFalse(wifi.metered());
        assertFalse(wifi.suspended());
        assertTrue(wifi.defaultIpv4Route());
        assertTrue(wifi.defaultIpv6Route());
        assertTrue(wifi.dnsTypes().contains(DiagnosticLogRedactor.IpCategory.ULA_V6));
        assertTrue(wifi.dnsTypes().contains(DiagnosticLogRedactor.IpCategory.PRIVATE_V4));

        ConnectivityDumpParser.NetworkSummary vpnUser0 = report.networks().get(1);
        assertTrue(vpnUser0.isVpn());
        assertEquals(Integer.valueOf(10310), vpnUser0.ownerUid());
        assertEquals(Boolean.TRUE, vpnUser0.appliesToUser(0));
        assertEquals(Boolean.FALSE, vpnUser0.appliesToUser(10));
        assertEquals(Boolean.FALSE, vpnUser0.coversUid(10228));
        assertEquals(Boolean.TRUE, vpnUser0.coversUid(10183));
        assertTrue(vpnUser0.dnsTypes().contains(DiagnosticLogRedactor.IpCategory.FAKEIP_198_18));
        assertEquals(1, vpnUser0.underlyingNetIds().size());
        assertEquals(Integer.valueOf(102), vpnUser0.underlyingNetIds().get(0));

        ConnectivityDumpParser.NetworkSummary vpnWorkProfile = report.networks().get(2);
        assertTrue(vpnWorkProfile.isVpn());
        assertTrue("ni{VPN SUSPENDED} must set suspended=true", vpnWorkProfile.suspended());
        assertEquals("Work-profile VPN must not match user 0", Boolean.FALSE, vpnWorkProfile.appliesToUser(0));
        assertEquals("Work-profile VPN must match user 10", Boolean.TRUE, vpnWorkProfile.appliesToUser(10));

        ConnectivityDumpParser.NetworkSummary singleUidVpn = report.networks().get(3);
        assertTrue(singleUidVpn.isVpn());
        assertEquals("Single-UID VPN must normalize Uid: 10183 into a single range", 1, singleUidVpn.vpnUidRanges().size());
        assertEquals(Boolean.TRUE, singleUidVpn.coversUid(10183));
        assertEquals("Single-UID VPN must flag GMS UID 10228 as excluded", Boolean.FALSE, singleUidVpn.coversUid(10228));
        assertEquals(Boolean.TRUE, singleUidVpn.appliesToUser(0));

        ConnectivityDumpParser.NetworkSummary unattributedVpn = report.networks().get(4);
        assertTrue(unattributedVpn.isVpn());
        assertEquals("VPN without OwnerUid or Uids must keep appliesToUser unknown (null)",
                null, unattributedVpn.appliesToUser(0));
    }
}
