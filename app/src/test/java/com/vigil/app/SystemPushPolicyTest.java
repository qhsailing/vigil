package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class SystemPushPolicyTest {
    @Test public void evaluatesHealthyGmsAndAutoSyncPolicy() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.TRUE,
                "com.example.chat, " + SystemPushPolicy.GMS_PACKAGE + ", com.example.mail",
                Boolean.TRUE,
                Boolean.TRUE);

        assertEquals(Boolean.TRUE, policy.gmsAvailable());
        assertEquals(Boolean.TRUE, policy.gmsInSystemList());
        assertEquals(Boolean.TRUE, policy.gmsIgnoresDoze());
        assertEquals(Boolean.TRUE, policy.autoSyncEnabled());
        assertFalse(policy.gmsListNeedsAttention());
        assertFalse(policy.gmsDozeNeedsAttention());
        assertFalse(policy.autoSyncNeedsAttention());
    }

    @Test public void flagsMissingGmsListDozeExemptionAndDisabledAutoSync() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.TRUE,
                "com.example.chat, com.google.android.gms.fake",
                Boolean.FALSE,
                Boolean.FALSE);

        assertEquals(Boolean.TRUE, policy.gmsAvailable());
        assertEquals(Boolean.FALSE, policy.gmsInSystemList());
        assertEquals(Boolean.FALSE, policy.gmsIgnoresDoze());
        assertEquals(Boolean.FALSE, policy.autoSyncEnabled());
        assertTrue(policy.gmsListNeedsAttention());
        assertTrue(policy.gmsDozeNeedsAttention());
        assertTrue(policy.autoSyncNeedsAttention());
    }

    @Test public void emptyWhitelistStillFlagsMissingGmsWhenAvailable() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(Boolean.TRUE, " , ", Boolean.TRUE, Boolean.TRUE);

        assertEquals(Boolean.FALSE, policy.gmsInSystemList());
        assertTrue(policy.gmsListNeedsAttention());
        assertFalse(policy.gmsDozeNeedsAttention());
        assertFalse(policy.autoSyncNeedsAttention());
    }

    @Test public void nullWhitelistAndNullStatesStayUnknownWithoutAttention() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(Boolean.TRUE, null, null, null);

        assertEquals(Boolean.TRUE, policy.gmsAvailable());
        assertNull(policy.gmsInSystemList());
        assertNull(policy.gmsIgnoresDoze());
        assertNull(policy.autoSyncEnabled());
        assertFalse(policy.gmsListNeedsAttention());
        assertFalse(policy.gmsDozeNeedsAttention());
        assertFalse(policy.autoSyncNeedsAttention());
    }

    @Test public void disabledGmsClearsGmsSpecificChecksButPreservesAutoSync() {
        SystemPushPolicy disabledSync = SystemPushPolicy.evaluate(
                Boolean.FALSE, SystemPushPolicy.GMS_PACKAGE, Boolean.FALSE, Boolean.FALSE);

        assertEquals(Boolean.FALSE, disabledSync.gmsAvailable());
        assertNull(disabledSync.gmsInSystemList());
        assertNull(disabledSync.gmsIgnoresDoze());
        assertEquals(Boolean.FALSE, disabledSync.autoSyncEnabled());
        assertFalse(disabledSync.gmsListNeedsAttention());
        assertFalse(disabledSync.gmsDozeNeedsAttention());
        assertTrue(disabledSync.autoSyncNeedsAttention());

        SystemPushPolicy enabledSync = SystemPushPolicy.evaluate(
                Boolean.FALSE, "", Boolean.TRUE, Boolean.TRUE);
        assertNull(enabledSync.gmsInSystemList());
        assertNull(enabledSync.gmsIgnoresDoze());
        assertEquals(Boolean.TRUE, enabledSync.autoSyncEnabled());
        assertFalse(enabledSync.autoSyncNeedsAttention());
    }

    @Test public void unknownGmsAvailabilityClearsGmsSpecificChecks() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                null, "com.example.chat", Boolean.FALSE, Boolean.FALSE);

        assertNull(policy.gmsAvailable());
        assertNull(policy.gmsInSystemList());
        assertNull(policy.gmsIgnoresDoze());
        assertEquals(Boolean.FALSE, policy.autoSyncEnabled());
        assertFalse(policy.gmsListNeedsAttention());
        assertFalse(policy.gmsDozeNeedsAttention());
        assertTrue(policy.autoSyncNeedsAttention());
    }
}
