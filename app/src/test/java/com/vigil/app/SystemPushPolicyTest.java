package com.vigil.app;

import org.junit.Test;
import static org.junit.Assert.*;

public class SystemPushPolicyTest {
    @Test public void healthyStateNeedsNoAttentionOrNote() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.TRUE,
                "com.example.a, " + SystemPushPolicy.GMS_PACKAGE + ", com.example.b",
                Boolean.TRUE,
                Boolean.TRUE);
        assertEquals(Boolean.TRUE, policy.gmsAvailable());
        assertEquals(Boolean.TRUE, policy.gmsInSystemList());
        assertEquals(Boolean.TRUE, policy.gmsIgnoresDoze());
        assertEquals(Boolean.TRUE, policy.autoSyncEnabled());
        assertFalse(policy.shouldShowGmsListNote());
        assertFalse(policy.autoSyncNeedsAttention());
    }

    @Test public void gmsMissingFromSystemListShowsNeutralNoteOnly() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.TRUE,
                "com.example.a,com.google.android.gms.fake",
                Boolean.TRUE,
                Boolean.TRUE);
        assertEquals(Boolean.TRUE, policy.gmsAvailable());
        assertEquals(Boolean.FALSE, policy.gmsInSystemList());
        assertTrue(policy.shouldShowGmsListNote());
        assertFalse(policy.autoSyncNeedsAttention());
    }

    @Test public void emptyWhitelistMarksGmsAsNotListed() {
        SystemPushPolicy empty = SystemPushPolicy.evaluate(Boolean.TRUE, "", Boolean.TRUE, Boolean.TRUE);
        SystemPushPolicy blank = SystemPushPolicy.evaluate(Boolean.TRUE, " ,  ", Boolean.TRUE, Boolean.TRUE);
        assertEquals(Boolean.FALSE, empty.gmsInSystemList());
        assertTrue(empty.shouldShowGmsListNote());
        assertEquals(Boolean.FALSE, blank.gmsInSystemList());
        assertTrue(blank.shouldShowGmsListNote());
    }

    @Test public void disabledAutoSyncNeedsAttentionWhileGmsDozeStaysInformational() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.TRUE,
                SystemPushPolicy.GMS_PACKAGE,
                Boolean.FALSE,
                Boolean.FALSE);
        assertEquals(Boolean.TRUE, policy.gmsInSystemList());
        assertEquals(Boolean.FALSE, policy.gmsIgnoresDoze());
        assertEquals(Boolean.FALSE, policy.autoSyncEnabled());
        assertFalse(policy.shouldShowGmsListNote());
        assertTrue(policy.autoSyncNeedsAttention());
    }

    @Test public void nullWhitelistLeavesMembershipUnknownWithoutNote() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(Boolean.TRUE, null, Boolean.TRUE, Boolean.TRUE);
        assertEquals(Boolean.TRUE, policy.gmsAvailable());
        assertNull(policy.gmsInSystemList());
        assertFalse(policy.shouldShowGmsListNote());
        assertFalse(policy.autoSyncNeedsAttention());
    }

    @Test public void disabledGmsClearsGmsSpecificFieldsWhilePreservingAutoSync() {
        SystemPushPolicy policy = SystemPushPolicy.evaluate(
                Boolean.FALSE,
                SystemPushPolicy.GMS_PACKAGE,
                Boolean.FALSE,
                Boolean.FALSE);
        assertEquals(Boolean.FALSE, policy.gmsAvailable());
        assertNull(policy.gmsInSystemList());
        assertNull(policy.gmsIgnoresDoze());
        assertEquals(Boolean.FALSE, policy.autoSyncEnabled());
        assertFalse(policy.shouldShowGmsListNote());
        assertTrue(policy.autoSyncNeedsAttention());
    }

    @Test public void unknownGmsAndUnknownSignalsStayNeutral() {
        SystemPushPolicy unknownGms = SystemPushPolicy.evaluate(
                null,
                "com.example.a",
                Boolean.FALSE,
                Boolean.TRUE);
        assertNull(unknownGms.gmsAvailable());
        assertNull(unknownGms.gmsInSystemList());
        assertNull(unknownGms.gmsIgnoresDoze());
        assertEquals(Boolean.TRUE, unknownGms.autoSyncEnabled());
        assertFalse(unknownGms.shouldShowGmsListNote());
        assertFalse(unknownGms.autoSyncNeedsAttention());

        SystemPushPolicy allUnknown = SystemPushPolicy.evaluate(Boolean.TRUE, null, null, null);
        assertNull(allUnknown.gmsInSystemList());
        assertNull(allUnknown.gmsIgnoresDoze());
        assertNull(allUnknown.autoSyncEnabled());
        assertFalse(allUnknown.shouldShowGmsListNote());
        assertFalse(allUnknown.autoSyncNeedsAttention());
    }
}
