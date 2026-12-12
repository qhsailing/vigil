package com.vigil.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.StringReader;
import java.util.Arrays;
import java.util.HashSet;
import org.junit.Test;

public class NetPolicyDumpParserTest {

    @Test
    public void parsesGlobalFlagsNullableUidStatusAndExplicitFalseAllowlist() throws IOException {
        String dump = "System ready: true\n"
                + "Restrict background: true\n"
                + "Restrict power: false\n"
                + "Device idle: false\n"
                + "Restricted networking mode: false\n"
                + "Low Power Standby mode: false\n"
                + "Metered ifaces: {eth0, rmnet_data0}\n"
                + "Network policies:\n"
                + "  NetworkPolicy{matchSubscriberIds=[310260999888777]}\n"
                + "Active subscriptions:\n"
                + "  1=310260999888777\n"
                + "Policy for UIDs:\n"
                + "  UID=10228 policy=4 (ALLOW_METERED_BACKGROUND)\n"
                + "  UID=10999 policy=1 (REJECT_METERED_BACKGROUND)\n"
                + "Default restrict background whitelist:\n"
                + "  UID=10228: true\n"
                + "  UID=10294: true\n"
                + "Default restrict background whitelist revoked by users:\n"
                + "  UID=10294: true\n"
                + "Restrict background whitelist:\n"
                + "  UID=10183: false\n"
                + "Power save whitelist (except idle) app ids:\n"
                + "  UID=10228: true\n"
                + "Power save whitelist app ids:\n"
                + "  UID=10228: true\n"
                + "Status for all known UIDs:\n"
                + "  UID=10228 state={procState=BFGS,seq=1,cap=LCMN} blocked_state={blocked=APP_BACKGROUND,allowed=POWER_SAVE_ALLOWLIST,effective=NONE}\n"
                + "  UID=10183 state=null blocked_state={blocked=RESTRICT_BACKGROUND,allowed=NONE,effective=RESTRICT_BACKGROUND}\n"
                + "  UID=10294 state={procState=CACHED,seq=3,cap=NONE} blocked_state=null\n"
                + "Stats:\n"
                + "  2026-12-12T19:00:00 - 10228:BTOP\n";

        NetPolicyDumpParser.ParseOutcome outcome = NetPolicyDumpParser.parseWithBoundary(
                new StringReader(dump), new HashSet<>(Arrays.asList(10228, 10183, 10294)));
        assertNotNull(outcome);
        assertTrue(outcome.stoppedAtBoundary());
        NetPolicyDumpParser.Report r = outcome.report();
        assertEquals(Boolean.TRUE, r.restrictBackground());
        assertTrue(r.meteredIfaces().contains("rmnet_data0"));
        assertFalse(r.uidPolicies().containsKey(10999));

        NetPolicyDumpParser.UidPolicyInfo gms = r.uidPolicies().get(10228);
        assertNotNull(gms);
        assertEquals(4, gms.policyFlags());
        assertEquals("ALLOW_METERED_BACKGROUND", gms.policyLabel());
        assertTrue(gms.restrictBgAllowlist());
        assertTrue(gms.powerSaveAllowlist());
        assertTrue(gms.powerSaveExceptIdleAllowlist());
        assertEquals("BFGS", gms.procState());
        assertEquals("NONE", gms.effectiveBlock());

        NetPolicyDumpParser.UidPolicyInfo gm = r.uidPolicies().get(10183);
        assertNotNull(gm);
        assertFalse("Explicit UID=10183: false must not set restrictBgAllowlist=true", gm.restrictBgAllowlist());
        assertNull("state=null must leave procState null", gm.procState());
        assertEquals("RESTRICT_BACKGROUND", gm.effectiveBlock());

        NetPolicyDumpParser.UidPolicyInfo tg = r.uidPolicies().get(10294);
        assertNotNull(tg);
        assertFalse("UID revoked by user in default restrict bg allowlist must resolve to false",
                tg.restrictBgAllowlist());
        assertEquals("CACHED", tg.procState());
        assertNull("blocked_state=null must leave effectiveBlock null", tg.effectiveBlock());

        assertFalse(r.toString().contains("310260999888777"));
    }
}
