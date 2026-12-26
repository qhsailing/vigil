package com.vigil.app;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInfo;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PushDashboardTest {
 final Instrumentation in = InstrumentationRegistry.getInstrumentation();
 final Context c = in.getTargetContext();
 MainActivity activity;
 @Before public void setup() {
  GmsFreezeGuard.hyperOsOverrideForTest = Boolean.FALSE;
  DiagnosticPreferences.prefs(c).edit().clear().commit();
  in.runOnMainSync(() -> {
   ShizukuBridge.endGrantSession();
   PushRuntime.setMonitoringEnabledForTest(c, false);
  });
  activity = (MainActivity)in.startActivitySync(new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
  awaitApps(activity);
 }
 @After public void close() {
  in.runOnMainSync(() -> {
   activity.finish();
   ShizukuBridge.endGrantSession();
   PushRuntime.resetMonitoringForTest(c);
  });
  GmsFreezeGuard.hyperOsOverrideForTest = null;
  DiagnosticPreferences.prefs(c).edit().clear().commit();
 }
 @Test public void appStartsWithoutAuthorizationAndNoForegroundServicePermission() throws Exception {
  assertFalse(ShizukuBridge.isGrantSessionActive());
  PackageInfo info = c.getPackageManager().getPackageInfo(
      c.getPackageName(), android.content.pm.PackageManager.PackageInfoFlags.of(android.content.pm.PackageManager.GET_PERMISSIONS));
  for (String permission : info.requestedPermissions) assertFalse(permission.startsWith("android.permission.FOREGROUND_SERVICE"));
  in.runOnMainSync(() -> {
   assertEquals(R.id.nav_connection, activity.currentTab());
   assertTrue(activity.ui(R.id.connectionScroll).isShown());
   assertNull(activity.ui(R.id.pageApps));
   assertNull(activity.ui(R.id.settingsScroll));
   activity.selectTab(R.id.nav_settings);
   assertNull(activity.ui(R.id.pageApps));
   assertEquals(0, c.getResources().getIdentifier("observeSwitch", "id", c.getPackageName()));
   assertTrue(activity.ui(R.id.shizukuGrantBtn).isShown());
   assertTrue(activity.ui(R.id.adbGrantBtn).isShown());
   assertTrue(activity.ui(R.id.addTileBtn).isShown());
   assertTrue(activity.ui(R.id.appearanceGroup).isShown());
   assertTrue(activity.ui(R.id.aboutCard).isShown());
   View settings = activity.ui(R.id.settingsScroll);
   activity.selectTab(R.id.nav_apps);
   assertTrue(activity.ui(R.id.chooseAppsBtn).isShown());
   activity.selectTab(R.id.nav_settings);
   assertSame(settings, activity.ui(R.id.settingsScroll));
  });
 }
 @Test public void pushSnapshotChangesShareOneQueuedNotification() throws InterruptedException {
  Handler main = new Handler(Looper.getMainLooper());
  AtomicInteger callbacks = new AtomicInteger();
  AtomicInteger firstBurstCallbacks = new AtomicInteger();
  CountDownLatch finished = new CountDownLatch(1);
  Runnable listener = callbacks::incrementAndGet;
  try {
   in.runOnMainSync(() -> {
    PushRuntime.add(listener);
    for (int i = 0; i < 20; i++) PushRuntime.signal();
    main.post(() -> {
     firstBurstCallbacks.set(callbacks.get());
     PushRuntime.signal();
     main.post(() -> {
      PushRuntime.remove(listener);
      finished.countDown();
     });
    });
   });
   assertTrue(finished.await(5, TimeUnit.SECONDS));
   assertEquals(1, firstBurstCallbacks.get());
   assertEquals(2, callbacks.get());
  } finally {
   PushRuntime.remove(listener);
  }
 }
 @Test public void quickSettingsTileStatusFollowsSystemResultsAndRemoval() {
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_settings);
   MainActivity.onTileAddResult(c, StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS);
  });
  awaitTileFeedback(R.string.tile_add_in_progress);
  in.runOnMainSync(() -> {
   MainActivity.onTileAddResult(c, StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED);
   assertTrue(activity.ui(R.id.addTileBtn).isShown());
   assertEquals(View.GONE, activity.ui(R.id.tileAddedStatus).getVisibility());
  });
  awaitTileFeedback(R.string.tile_add_failed);
  in.runOnMainSync(() -> {
   TextView status = activity.ui(R.id.tileAddedStatus);
   MainActivity.onTileAddResult(c, StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED);
   assertTrue(DiagnosticPreferences.isQuickSettingsTileAdded(c));
   assertEquals(View.GONE, activity.ui(R.id.addTileBtn).getVisibility());
   assertTrue(status.isShown());
   assertFalse(status.isClickable());
   assertEquals(c.getString(R.string.tile_added_to_quick_settings), status.getText().toString());
  });
  awaitTileFeedback(R.string.tile_added_to_quick_settings);
  in.runOnMainSync(() -> {
   DiagnosticPreferences.setQuickSettingsTileAdded(c, false);
   assertTrue(activity.ui(R.id.addTileBtn).isShown());
   assertEquals(View.GONE, activity.ui(R.id.tileAddedStatus).getVisibility());
  });
 }
 @Test public void tileAddFeedbackSurvivesReplacingTheActivity() {
  in.runOnMainSync(() -> {
   activity.finish();
   MainActivity.onTileAddResult(c, StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED);
  });
  activity = (MainActivity) in.startActivitySync(new Intent(c, MainActivity.class)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_settings);
   assertTrue(activity.ui(R.id.tileAddedStatus).isShown());
   assertEquals(View.GONE, activity.ui(R.id.addTileBtn).getVisibility());
  });
  awaitTileFeedback(R.string.tile_added_to_quick_settings);
 }
 private void awaitTileFeedback(int resourceId) {
  String expected = c.getString(resourceId);
  VigilToast.Tone expectedTone = resourceId == R.string.tile_added_to_quick_settings
          ? VigilToast.Tone.SUCCESS
          : resourceId == R.string.tile_add_in_progress
                  ? VigilToast.Tone.INFO
                  : VigilToast.Tone.WARNING;
  AtomicReference<String> actual = new AtomicReference<>();
  AtomicReference<VigilToast.Tone> actualTone = new AtomicReference<>();
  AtomicReference<Boolean> cardShown = new AtomicReference<>(false);
  long deadline = android.os.SystemClock.elapsedRealtime() + 5000L;
  do {
   in.runOnMainSync(() -> {
    TextView feedback = activity.ui(R.id.vigilToastMessage);
    View card = activity.ui(R.id.vigilToastCard);
    VigilToast active = VigilToast.activeFor(activity);
    actual.set(feedback == null ? null : feedback.getText().toString());
    actualTone.set(active == null ? null : active.getTone());
    cardShown.set(card != null && card.isShown());
   });
   if (expected.equals(actual.get()) && expectedTone == actualTone.get() && Boolean.TRUE.equals(cardShown.get())) {
    return;
   }
   android.os.SystemClock.sleep(20L);
  } while (android.os.SystemClock.elapsedRealtime() < deadline);
  assertEquals(expected, actual.get());
  assertEquals(expectedTone, actualTone.get());
  assertTrue("Expected top toast card to be shown", Boolean.TRUE.equals(cardShown.get()));
 }
 @Test public void completedAndInterruptedGrantSessionStayInMemoryWithoutTouchingPreferences() {
  Set<String> chosen = new HashSet<>(Arrays.asList("com.example.chat"));
  DiagnosticPreferences.selected(c, chosen);
  try {
   ShizukuBridge.beginGrantSession();
   assertTrue(ShizukuBridge.isGrantSessionActive());
   assertFalse(DiagnosticPreferences.prefs(c).contains("enhanced"));
   assertFalse(DiagnosticPreferences.prefs(c).contains("shizuku_temporary_setup"));
   ShizukuBridge.endGrantSession();
   assertFalse(ShizukuBridge.isGrantSessionActive());
   assertEquals(chosen, DiagnosticPreferences.selected(c));
  } finally {
   ShizukuBridge.endGrantSession();
  }
 }
 @Test public void reachableNetworkNeverClaimsDiagnosticsConnected() {
  PushRuntime.setProbeStateForTest(NetworkProbe.State.REACHABLE);
  in.runOnMainSync(() -> {
   activity.renderConnection();
   assertEquals(c.getString(R.string.connection_unknown), ((TextView)activity.ui(R.id.statusHeadline)).getText().toString());
   String networkStatus = ((TextView)activity.ui(R.id.envNetworkStatus)).getText().toString();
   assertEquals(c.getString(R.string.network_reachable), networkStatus);
   assertFalse("Network status must not prepend checking text",
       networkStatus.contains(c.getString(R.string.checking)));
   assertEquals(View.VISIBLE, activity.ui(R.id.toolbarRefreshBtn).getVisibility());
   assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
  });
 }
 @Test public void normalAppIdentityCannotGrantItsOwnProtectedPermissions() {
  assertTrue(android.os.Process.myUid() >= 10000);
  assertFalse(DirectGmsAccess.isReady(c));
  try {
   new SettingsUserService().grantDiagnosticAccess();
   fail("An ordinary application process must not grant protected permissions");
  } catch (SecurityException expected) { }
  assertFalse(DirectGmsAccess.isReady(c));
 }
 @Test public void adbGrantDialogDisplaysAndCopiesCurrentUserCommands() {
  String expected = DiagnosticGrantTarget.adbGrantCommands(
      DiagnosticGrantTarget.userForUid(android.os.Process.myUid()));
  String sentinel = "vigil-adb-sentinel-" + android.os.SystemClock.elapsedRealtime();
  in.runOnMainSync(() -> activity.selectTab(R.id.nav_settings));
  awaitViewShown(activity, R.id.adbGrantBtn);
  in.runOnMainSync(() -> {
   ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
   assertNotNull(clipboard);
   clipboard.setPrimaryClip(ClipData.newPlainText("sentinel", sentinel));
   TextView adbBtn = activity.ui(R.id.adbGrantBtn);
   assertTrue(adbBtn.isShown());
   assertEquals(c.getString(R.string.adb_grant_title), adbBtn.getText().toString());
   adbBtn.performClick();
   assertNotNull(activity.activeAdbGrantDialog);
   assertTrue(activity.activeAdbGrantDialog.isShowing());
   TextView commandsView = activity.activeAdbGrantDialog.findViewById(R.id.adbGrantCommands);
   assertNotNull(commandsView);
   assertEquals(expected, commandsView.getText().toString());
   Button copyButton = activity.activeAdbGrantDialog.getButton(DialogInterface.BUTTON_POSITIVE);
   assertNotNull(copyButton);
   copyButton.performClick();
  });
  AtomicReference<String> copied = new AtomicReference<>();
  AtomicReference<Boolean> dialogCleared = new AtomicReference<>(false);
  long deadline = android.os.SystemClock.elapsedRealtime() + 5000L;
  do {
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    dialogCleared.set(activity.activeAdbGrantDialog == null);
    if (activity.hasWindowFocus()) {
     ClipboardManager clipboard = activity.getSystemService(ClipboardManager.class);
     ClipData clip = clipboard == null ? null : clipboard.getPrimaryClip();
     if (clip != null && clip.getItemCount() > 0 && clip.getItemAt(0).getText() != null) {
      copied.set(clip.getItemAt(0).getText().toString());
     }
    }
   });
   if (Boolean.TRUE.equals(dialogCleared.get()) && expected.equals(copied.get())) break;
   android.os.SystemClock.sleep(50L);
  } while (android.os.SystemClock.elapsedRealtime() < deadline);
  assertTrue("ADB grant dialog reference should clear on dismiss", Boolean.TRUE.equals(dialogCleared.get()));
  assertEquals(expected, copied.get());
  in.runOnMainSync(() -> {
   VigilToast active = VigilToast.activeFor(activity);
   assertNotNull("Expected top toast confirmation after copying ADB command", active);
   assertEquals(VigilToast.Tone.SUCCESS, active.getTone());
   assertEquals(c.getString(R.string.adb_grant_copied),
           ((TextView) active.getView().findViewById(R.id.vigilToastMessage)).getText().toString());
  });
 }
 @Test public void shizukuGrantGuidesToAdbWhenShizukuIsNotInstalled() throws Exception {
  assertTrue("Package check must detect an actually installed package",
      ShizukuBridge.isPackageInstalled(c, c.getPackageName()));
  assertFalse("Package check must reject an absent package",
      ShizukuBridge.isPackageInstalled(c, "com.vigil.app.nonexistent"));
  assertFalse("Test device must not have Shizuku installed", ShizukuBridge.isInstalled(c));
  Field installedField = MainActivity.class.getDeclaredField("shizukuInstalled");
  Field binderAliveField = ShizukuBridge.class.getDeclaredField("binderAlive");
  installedField.setAccessible(true);
  binderAliveField.setAccessible(true);
  boolean binderBefore = binderAliveField.getBoolean(null);
  in.runOnMainSync(() -> activity.selectTab(R.id.nav_settings));
  awaitViewShown(activity, R.id.shizukuGrantBtn);
  List<Intent> viewed = new ArrayList<>();
  Instrumentation.ActivityMonitor viewMonitor = new Instrumentation.ActivityMonitor() {
   @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
    if (Intent.ACTION_VIEW.equals(intent.getAction())) {
     viewed.add(new Intent(intent));
     return new Instrumentation.ActivityResult(0, null);
    }
    return null;
   }
  };
  in.addMonitor(viewMonitor);
  try {
   android.os.LocaleList locales = activity.getResources().getConfiguration().getLocales();
   String expectedDownloadUrl = DiagnosticGrantTarget.shizukuDownloadUrl(
       locales.isEmpty() ? Locale.getDefault() : locales.get(0));
   in.runOnMainSync(() -> {
    assertEquals(c.getString(R.string.direct_grant_missing_no_shizuku),
        ((TextView) activity.ui(R.id.directGrantText)).getText().toString());
    activity.ui(R.id.shizukuGrantBtn).performClick();
    assertFalse(ShizukuBridge.isGrantSessionActive());
    assertNotNull(activity.activeShizukuMissingDialog);
    assertTrue(activity.activeShizukuMissingDialog.isShowing());
    TextView messageView = activity.activeShizukuMissingDialog.findViewById(android.R.id.message);
    assertNotNull(messageView);
    assertEquals(c.getString(R.string.shizuku_not_installed_message), messageView.getText().toString());
    Button getShizukuButton = activity.activeShizukuMissingDialog.getButton(DialogInterface.BUTTON_NEUTRAL);
    assertNotNull(getShizukuButton);
    assertEquals(c.getString(R.string.shizuku_get_action), getShizukuButton.getText().toString());
    getShizukuButton.performClick();
   });
   in.waitForIdleSync();
   assertEquals("Neutral action should launch Shizuku download page once", 1, viewed.size());
   assertEquals(expectedDownloadUrl, viewed.get(0).getDataString());
   assertTrue(viewed.get(0).hasCategory(Intent.CATEGORY_BROWSABLE));
   in.runOnMainSync(() -> {
    assertNull("Missing-Shizuku dialog reference should clear after opening download page",
        activity.activeShizukuMissingDialog);
    activity.ui(R.id.shizukuGrantBtn).performClick();
    assertNotNull(activity.activeShizukuMissingDialog);
    assertTrue(activity.activeShizukuMissingDialog.isShowing());
    Button adbButton = activity.activeShizukuMissingDialog.getButton(DialogInterface.BUTTON_POSITIVE);
    assertNotNull(adbButton);
    assertEquals(c.getString(R.string.adb_grant_title), adbButton.getText().toString());
    adbButton.performClick();
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertNull("Missing-Shizuku dialog reference should clear on transition", activity.activeShizukuMissingDialog);
    assertNotNull("Positive action should open ADB grant dialog", activity.activeAdbGrantDialog);
    assertTrue(activity.activeAdbGrantDialog.isShowing());
    activity.activeAdbGrantDialog.dismiss();
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertNull(activity.activeAdbGrantDialog);
    activity.showShizukuNotInstalledDialog();
    assertNotNull(activity.activeShizukuMissingDialog);
    assertTrue(activity.activeShizukuMissingDialog.isShowing());
    ShizukuBridge.onBinderReceived();
   });
   long binderDeadline = android.os.SystemClock.elapsedRealtime() + 5000L;
   AtomicReference<Boolean> dialogDismissedByListener = new AtomicReference<>(false);
   AtomicReference<String> grantTextAfterBinder = new AtomicReference<>("");
   do {
    in.waitForIdleSync();
    in.runOnMainSync(() -> {
     dialogDismissedByListener.set(activity.activeShizukuMissingDialog == null);
     grantTextAfterBinder.set(((TextView) activity.ui(R.id.directGrantText)).getText().toString());
    });
    if (Boolean.TRUE.equals(dialogDismissedByListener.get())
        && c.getString(R.string.direct_grant_missing).equals(grantTextAfterBinder.get())) break;
    android.os.SystemClock.sleep(20L);
   } while (android.os.SystemClock.elapsedRealtime() < binderDeadline);
   assertTrue("Stale missing-Shizuku dialog should dismiss via Shizuku binder listener",
       Boolean.TRUE.equals(dialogDismissedByListener.get()));
   assertEquals(c.getString(R.string.direct_grant_missing), grantTextAfterBinder.get());
   in.runOnMainSync(() -> {
    ShizukuBridge.onBinderDead();
    try {
     installedField.setBoolean(activity, true);
    } catch (IllegalAccessException e) {
     throw new AssertionError(e);
    }
    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0));
    assertEquals(c.getString(R.string.direct_grant_missing),
        ((TextView) activity.ui(R.id.directGrantText)).getText().toString());
   });
  } finally {
   in.removeMonitor(viewMonitor);
   in.runOnMainSync(() -> {
    if (activity.activeShizukuMissingDialog != null) activity.activeShizukuMissingDialog.dismiss();
    if (activity.activeAdbGrantDialog != null) activity.activeAdbGrantDialog.dismiss();
    try {
     installedField.setBoolean(activity, false);
     binderAliveField.setBoolean(null, binderBefore);
    } catch (IllegalAccessException ignored) { }
   });
   in.waitForIdleSync();
  }
 }
 @Test public void returningFromDiagnosticsIgnoresOldPendingRecordAndShowsNoDialog() {
  DiagnosticPreferences.prefs(c).edit().putBoolean("awaiting_report",true).putString("report","connected").commit();
  for(int repeat=0;repeat<2;repeat++) {
   in.runOnMainSync(() -> { in.callActivityOnPause(activity); in.callActivityOnResume(activity); });
   in.waitForIdleSync();android.os.SystemClock.sleep(200);
   in.runOnMainSync(() -> {
    assertTrue("Returning to diagnostics must leave the dashboard focused, without a confirmation dialog",activity.hasWindowFocus());
    assertEquals(c.getString(R.string.connection_unknown),((TextView)activity.ui(R.id.statusHeadline)).getText().toString());
   });
  }
 }
 @Test public void chosenAppsPersistIndependentlyOfShizuku() {
  DiagnosticPreferences.selected(c, new HashSet<>(Arrays.asList("com.example.chat")));
  Set<String> copy = DiagnosticPreferences.selected(c); copy.add("com.example.other");
  assertEquals(Collections.singleton("com.example.chat"), DiagnosticPreferences.selected(c));
  assertFalse(ShizukuBridge.isGrantSessionActive());
 }
 @Test public void repeatedHeartbeatRequestsAreRateLimited() {
  assertTrue(DiagnosticPreferences.requestAllowed(c)); assertFalse(DiagnosticPreferences.requestAllowed(c));
 }
 @Test public void deniedHeartbeatDoesNotSkipOtherRecoveryRequests() {
  List<String> actions=new ArrayList<>();
  ContextWrapper context=new ContextWrapper(c) {
   @Override public void sendBroadcast(Intent intent) {
    actions.add(intent.getPackage()+":"+intent.getAction());
    if(intent.getAction().endsWith("GTALK_HEARTBEAT")) throw new SecurityException("blocked");
   }
  };
  FcmReconnect.requestHeartbeat(context);
  assertEquals(5,actions.size());
  assertTrue(actions.contains("com.google.android.gms:com.google.android.intent.action.MCS_HEARTBEAT"));
  assertTrue(actions.contains("com.google.android.gsf:com.google.android.intent.action.MCS_HEARTBEAT"));
 }
 @Test public void replacedNetworkListenersCannotPublishOldEvents() throws Exception {
  for(int i=0;i<200 && PushRuntime.busy();i++) android.os.SystemClock.sleep(100);
  assertFalse("Previous network checks must settle before replacing the callback",PushRuntime.busy());
  in.waitForIdleSync();
  AtomicReference<android.net.ConnectivityManager.NetworkCallback> old=new AtomicReference<>();
  in.runOnMainSync(() -> {
   PushRuntime.setMonitoringEnabledForTest(c, true);
   try { Field f=PushRuntime.class.getDeclaredField("callback");f.setAccessible(true);old.set((android.net.ConnectivityManager.NetworkCallback)f.get(null)); }
   catch(Exception e) { throw new AssertionError(e); }
   PushRuntime.setMonitoringEnabledForTest(c, false);
   PushRuntime.setProbeStateForTest(NetworkProbe.State.REACHABLE);
   old.get().onLost(null);old.get().onCapabilitiesChanged(null,null);
  });
  in.waitForIdleSync();
  assertEquals(NetworkProbe.State.REACHABLE, PushRuntime.probeSnapshot.state());
 }
 @Test public void replacedSyncListenersCannotTriggerRefresh() throws Exception {
  awaitApps(activity);
  in.waitForIdleSync();
  AtomicReference<android.content.SyncStatusObserver> old = new AtomicReference<>();
  java.util.concurrent.atomic.AtomicInteger revAfterDisable = new java.util.concurrent.atomic.AtomicInteger();
  in.runOnMainSync(() -> {
   PushRuntime.setMonitoringEnabledForTest(c, true);
   try {
    Field f = PushRuntime.class.getDeclaredField("syncCallback");
    f.setAccessible(true);
    old.set((android.content.SyncStatusObserver) f.get(null));
   } catch (Exception e) { throw new AssertionError(e); }
   assertNotNull("Expected active sync observer while monitoring is enabled", old.get());
   // Queue a main-thread refresh callback before unregistering the observer.
   old.get().onStatusChanged(ContentResolver.SYNC_OBSERVER_TYPE_SETTINGS);
   PushRuntime.setMonitoringEnabledForTest(c, false);
   revAfterDisable.set(PushRuntime.requestedPolicyRevisionForTest());
  });
  in.waitForIdleSync();
  assertEquals("Queued callback from replaced sync listener must not trigger refresh",
      revAfterDisable.get(), PushRuntime.requestedPolicyRevisionForTest());
  in.runOnMainSync(() -> old.get().onStatusChanged(ContentResolver.SYNC_OBSERVER_TYPE_SETTINGS));
  in.waitForIdleSync();
  assertEquals("Subsequent callback from replaced sync listener must not trigger refresh",
      revAfterDisable.get(), PushRuntime.requestedPolicyRevisionForTest());
 }
 @Test public void systemPolicyCardDisplaysNeutralGmsListNoteAndHighlightsDozeOrSyncIssues() {
  List<Intent> opened = new ArrayList<>();
  Instrumentation.ActivityMonitor syncMonitor = new Instrumentation.ActivityMonitor() {
   @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
    if (android.provider.Settings.ACTION_SYNC_SETTINGS.equals(intent.getAction())) {
     opened.add(new Intent(intent));
     return new Instrumentation.ActivityResult(0, null);
    }
    return null;
   }
  };
  in.addMonitor(syncMonitor);
  try {
   in.runOnMainSync(() -> {
    activity.selectTab(R.id.nav_connection);
    assertTrue(activity.ui(R.id.environmentCard).isShown());
    activity.setEnvironmentExpanded(false);
    TextView badge = activity.ui(R.id.envStatusBadge);
    TextView summary = activity.ui(R.id.envSummaryText);
    View items = activity.ui(R.id.envItemsContainer);
    View rowAutoSync = activity.ui(R.id.envRowAutoSync);
    TextView autoSyncStatus = activity.ui(R.id.envAutoSyncStatus);
    View rowGms = activity.ui(R.id.envRowGms);
    TextView gmsStatus = activity.ui(R.id.envGmsStatus);
    View rowKeepAlive = activity.ui(R.id.envRowGmsKeepAlive);
    TextView keepAliveStatus = activity.ui(R.id.envGmsKeepAliveStatus);
    View rowDeepDoze = activity.ui(R.id.envRowDeepDoze);
    View actionsRow = activity.ui(R.id.envActionsRow);
    View syncBtn = activity.ui(R.id.syncSettingsBtn);
    int emphasisColor = com.google.android.material.color.MaterialColors.getColor(
        autoSyncStatus, androidx.appcompat.R.attr.colorError);
    int bodyColor = com.google.android.material.color.MaterialColors.getColor(
        autoSyncStatus, com.google.android.material.R.attr.colorOnSurfaceVariant);

    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE), false);
    assertEquals(c.getString(R.string.env_badge_normal), badge.getText().toString());
    assertEquals(View.VISIBLE, summary.getVisibility());
    assertEquals(c.getString(R.string.env_summary_healthy_basic), summary.getText().toString());
    assertEquals(View.GONE, items.getVisibility());
    assertEquals(View.GONE, actionsRow.getVisibility());

    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, null, null), false, false, true);
    assertEquals(c.getString(R.string.checking), badge.getText().toString());
    assertEquals(View.GONE, items.getVisibility());
    assertEquals(View.GONE, actionsRow.getVisibility());

    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, null, null), false, false, false);
    assertEquals(c.getString(R.string.env_badge_incomplete), badge.getText().toString());
    assertEquals(c.getString(R.string.env_summary_incomplete), summary.getText().toString());
    assertEquals(View.GONE, items.getVisibility());
    assertEquals(View.GONE, actionsRow.getVisibility());

    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.FALSE, Boolean.FALSE), false);
    assertEquals(c.getString(R.string.env_badge_attention_many, 2), badge.getText().toString());
    assertEquals(View.GONE, summary.getVisibility());
    assertEquals(View.VISIBLE, items.getVisibility());
    assertEquals(View.VISIBLE, rowAutoSync.getVisibility());
    assertEquals(c.getString(R.string.env_autosync_disabled), autoSyncStatus.getText().toString());
    assertEquals(emphasisColor, autoSyncStatus.getCurrentTextColor());
    assertEquals(View.VISIBLE, rowKeepAlive.getVisibility());
    assertEquals(c.getString(R.string.gms_doze_restricted_anomaly), keepAliveStatus.getText().toString());
    assertEquals(emphasisColor, keepAliveStatus.getCurrentTextColor());
    assertEquals(View.GONE, rowDeepDoze.getVisibility());
    assertEquals(View.VISIBLE, actionsRow.getVisibility());

    // Only GMS Doze anomaly (auto-sync enabled) shows GMS battery button while keeping Sync settings hidden.
    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.FALSE, Boolean.TRUE), false);
    assertEquals(c.getString(R.string.env_badge_attention_one), badge.getText().toString());
    assertEquals(View.VISIBLE, rowKeepAlive.getVisibility());
    assertEquals(View.GONE, rowAutoSync.getVisibility());
    assertEquals(View.VISIBLE, actionsRow.getVisibility());
    assertEquals(View.GONE, syncBtn.getVisibility());
    assertEquals(View.VISIBLE, activity.ui(R.id.envKeepAliveActionBtn).getVisibility());
    LinearLayout itemsLayout = (LinearLayout) items;
    assertEquals(itemsLayout.indexOfChild(rowKeepAlive) + 1, itemsLayout.indexOfChild(actionsRow));
    assertTrue(itemsLayout.indexOfChild(actionsRow) < itemsLayout.indexOfChild(activity.ui(R.id.envFoldedDivider)));

    // Disabled GMS hides keep-alive row and surfaces GMS missing + auto-sync disabled.
    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.FALSE, Boolean.FALSE, Boolean.FALSE), false);
    assertEquals(c.getString(R.string.env_badge_attention_many, 2), badge.getText().toString());
    assertEquals(View.VISIBLE, rowGms.getVisibility());
    assertEquals(c.getString(R.string.env_gms_missing), gmsStatus.getText().toString());
    assertEquals(View.VISIBLE, rowAutoSync.getVisibility());
    assertEquals(View.GONE, rowKeepAlive.getVisibility());
    assertEquals("", keepAliveStatus.getText().toString());
    assertEquals(View.VISIBLE, actionsRow.getVisibility());
    assertTrue(syncBtn.isShown());
    syncBtn.performClick();

    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE), false);
    assertEquals(View.GONE, items.getVisibility());
    assertEquals(View.GONE, actionsRow.getVisibility());
    assertEquals(bodyColor, autoSyncStatus.getCurrentTextColor());
   });
   in.waitForIdleSync();
   assertEquals(1, opened.size());
   assertEquals(android.provider.Settings.ACTION_SYNC_SETTINGS, opened.get(0).getAction());
  } finally {
   in.removeMonitor(syncMonitor);
   in.runOnMainSync(() -> {
    activity.setEnvironmentExpanded(false);
    activity.renderConnection();
   });
  }
 }
 @Test public void connectionCardRendersAndClearsOptionalFcmStabilityTelemetry() {
  String previousMonitorError = PushRuntime.monitorError;
  try {
   in.runOnMainSync(() -> {
    PushRuntime.monitorError = null;
    activity.selectTab(R.id.nav_connection);
    View statusDot = activity.ui(R.id.statusIndicatorDot);
    TextView headline = activity.ui(R.id.statusHeadline);
    TextView source = activity.ui(R.id.connectionSource);
    View stabilityCard = activity.ui(R.id.stabilityCard);
    TextView stability = activity.ui(R.id.stabilityText);
    TextView dropsVal = activity.ui(R.id.stabilityDropsValue);
    TextView delayVal = activity.ui(R.id.stabilityDelayValue);
    View reasonDivider = activity.ui(R.id.stabilityReasonDivider);
    TextView reasonText = activity.ui(R.id.stabilityReasonText);
    TextView guidanceText = activity.ui(R.id.stabilityGuidanceText);
    TextView evidence = activity.ui(R.id.evidenceText);
    long checkedAt = 1_700_000_000_000L;
    String expectedChecked = c.getString(
        R.string.enhanced_checked_at,
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
            .format(new Date(checkedAt)));
    long now = android.os.SystemClock.elapsedRealtime();
    int expectedGap12Px = (int) (12 * activity.getResources().getDisplayMetrics().density + 0.5f);
    int expectedGap6Px = (int) (6 * activity.getResources().getDisplayMetrics().density + 0.5f);

    String subMinute = c.getString(R.string.duration_seconds, 45);
    String closedReason = c.getString(R.string.fcm_error_connection_closed);
    GmsConnectionState.Stability shortLatency = new GmsConnectionState.Stability("0:12:00", 2, 45, "IO_FIN");
    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, checkedAt, now, shortLatency));
    assertNotNull(statusDot.getBackgroundTintList());
    assertEquals(View.VISIBLE, source.getVisibility());
    assertEquals(expectedChecked + "\n" + c.getString(R.string.fcm_session_uptime, "0:12:00"),
        source.getText().toString());
    assertEquals(View.VISIBLE, stabilityCard.getVisibility());
    assertEquals(c.getString(R.string.fcm_stability_24h_title), stability.getText().toString());
    assertEquals(c.getString(R.string.fcm_stability_drops_value, 2), dropsVal.getText().toString());
    assertEquals(subMinute, delayVal.getText().toString());
    assertEquals(View.VISIBLE, reasonDivider.getVisibility());
    assertEquals(View.VISIBLE, reasonText.getVisibility());
    assertEquals(c.getString(R.string.fcm_stability_main_reason, closedReason), reasonText.getText().toString());
    assertEquals(View.VISIBLE, guidanceText.getVisibility());
    assertEquals(c.getString(R.string.fcm_guidance_connection_closed), guidanceText.getText().toString());
    assertEquals(expectedGap12Px, ((android.view.ViewGroup.MarginLayoutParams) stabilityCard.getLayoutParams()).topMargin);
    assertEquals(View.GONE, evidence.getVisibility());
    assertEquals("", evidence.getText().toString());

    String minSec = c.getString(R.string.duration_minutes_seconds, 18, 7);
    String heartbeatReason = c.getString(R.string.fcm_error_heartbeat_timeout);
    GmsConnectionState.Stability withError = new GmsConnectionState.Stability("1:08:52", 16, 1087, "HEARTBEAT_ACK_TIMEOUT");
    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, checkedAt, now, withError));
    assertEquals(c.getString(R.string.gms_connected), headline.getText().toString());
    assertEquals(expectedChecked + "\n" + c.getString(R.string.fcm_session_uptime, "1:08:52"),
        source.getText().toString());
    assertEquals(View.GONE, evidence.getVisibility());
    assertEquals("", evidence.getText().toString());
    assertEquals(View.VISIBLE, stabilityCard.getVisibility());
    assertEquals(c.getString(R.string.fcm_stability_drops_value, 16), dropsVal.getText().toString());
    assertEquals(minSec, delayVal.getText().toString());
    assertEquals(c.getString(R.string.fcm_stability_main_reason, heartbeatReason), reasonText.getText().toString());
    assertEquals(View.VISIBLE, guidanceText.getVisibility());
    assertEquals(c.getString(R.string.fcm_guidance_heartbeat_timeout), guidanceText.getText().toString());

    String multiHour = c.getString(R.string.duration_hours_minutes, 10, 49);
    GmsConnectionState.Stability largeLatency = new GmsConnectionState.Stability("24:15", 180, 38955, "CUSTOM_GMS_CODE");
    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, checkedAt, now, largeLatency));
    assertEquals(expectedChecked + "\n" + c.getString(R.string.fcm_session_uptime, "24:15"),
        source.getText().toString());
    assertEquals(c.getString(R.string.fcm_stability_drops_value, 180), dropsVal.getText().toString());
    assertEquals(multiHour, delayVal.getText().toString());
    assertEquals(c.getString(R.string.fcm_stability_main_reason, "CUSTOM_GMS_CODE"), reasonText.getText().toString());
    assertEquals(View.VISIBLE, guidanceText.getVisibility());
    assertEquals(c.getString(R.string.fcm_guidance_unknown_error), guidanceText.getText().toString());

    String zeroDropDelay = c.getString(R.string.duration_minutes_seconds, 27, 41);
    GmsConnectionState.Stability zeroDropStats = new GmsConnectionState.Stability("2:10:18", 0, 1661, null);
    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, checkedAt, now, zeroDropStats));
    assertEquals(expectedChecked + "\n" + c.getString(R.string.fcm_session_uptime, "2:10:18"),
        source.getText().toString());
    assertEquals(View.VISIBLE, stabilityCard.getVisibility());
    assertEquals(c.getString(R.string.fcm_stability_drops_value, 0), dropsVal.getText().toString());
    assertEquals(zeroDropDelay, delayVal.getText().toString());
    assertEquals(View.GONE, reasonDivider.getVisibility());
    assertEquals(View.GONE, reasonText.getVisibility());
    assertEquals("", reasonText.getText().toString());
    assertEquals(View.GONE, guidanceText.getVisibility());
    assertEquals("", guidanceText.getText().toString());
    assertEquals(View.GONE, evidence.getVisibility());

    GmsConnectionState.Stability uptimeOnly = new GmsConnectionState.Stability("0:45:00", null, null, null);
    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, checkedAt, now, uptimeOnly));
    assertEquals(expectedChecked + "\n" + c.getString(R.string.fcm_session_uptime, "0:45:00"),
        source.getText().toString());
    assertEquals(View.GONE, stabilityCard.getVisibility());
    assertEquals("", stability.getText().toString());
    assertEquals(View.GONE, guidanceText.getVisibility());
    assertEquals("", guidanceText.getText().toString());
    assertEquals(View.GONE, evidence.getVisibility());

    String twoMinutes = c.getString(R.string.duration_minutes, 2);
    GmsConnectionState.Stability disconnectedStats = new GmsConnectionState.Stability("1:08:52", 3, 120, null);
    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.DISCONNECTED, checkedAt, now, disconnectedStats));
    assertEquals(c.getString(R.string.gms_disconnected), headline.getText().toString());
    assertEquals(expectedChecked, source.getText().toString());
    assertEquals(View.VISIBLE, stabilityCard.getVisibility());
    assertEquals(c.getString(R.string.fcm_stability_drops_value, 3), dropsVal.getText().toString());
    assertEquals(twoMinutes, delayVal.getText().toString());
    assertEquals(View.GONE, reasonText.getVisibility());
    assertEquals(View.GONE, guidanceText.getVisibility());
    assertEquals("", guidanceText.getText().toString());
    assertEquals(View.GONE, evidence.getVisibility());

    PushRuntime.monitorError = "observer-unavailable";
    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, checkedAt, now, zeroDropStats));
    assertEquals(View.VISIBLE, evidence.getVisibility());
    assertEquals(c.getString(R.string.diagnostic_observer_unavailable), evidence.getText().toString());
    assertEquals(expectedGap12Px, ((android.view.ViewGroup.MarginLayoutParams) evidence.getLayoutParams()).topMargin);
    PushRuntime.monitorError = null;

    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, checkedAt, now,
        GmsConnectionState.Stability.NONE));
    assertEquals(expectedChecked, source.getText().toString());
    assertEquals(View.GONE, stabilityCard.getVisibility());
    assertEquals("", stability.getText().toString());
    assertEquals("", dropsVal.getText().toString());
    assertEquals("", delayVal.getText().toString());
    assertEquals("", guidanceText.getText().toString());
    assertEquals(View.GONE, evidence.getVisibility());

    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, checkedAt, now - 15000, withError));
    assertEquals(c.getString(R.string.connection_unknown), headline.getText().toString());
    assertEquals(expectedChecked, source.getText().toString());
    assertEquals(View.GONE, stabilityCard.getVisibility());
    assertEquals("", stability.getText().toString());
    assertEquals("", guidanceText.getText().toString());
    assertEquals(View.VISIBLE, evidence.getVisibility());
    assertEquals(c.getString(R.string.gms_state_stale), evidence.getText().toString());
    assertEquals(expectedGap6Px, ((android.view.ViewGroup.MarginLayoutParams) evidence.getLayoutParams()).topMargin);

    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CHECKING, 0L, 0L, GmsConnectionState.Stability.NONE));
    assertEquals(c.getString(R.string.connection_unknown), headline.getText().toString());
    assertEquals(View.GONE, source.getVisibility());
    assertEquals(View.GONE, stabilityCard.getVisibility());
    assertEquals("", guidanceText.getText().toString());
    assertEquals(View.VISIBLE, evidence.getVisibility());
    assertEquals(c.getString(R.string.enhanced_checking), evidence.getText().toString());
    assertEquals(expectedGap6Px, ((android.view.ViewGroup.MarginLayoutParams) evidence.getLayoutParams()).topMargin);

    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.CONNECTED, checkedAt, now, withError));
    assertEquals(c.getString(R.string.connection_unknown), headline.getText().toString());
    assertEquals(c.getString(R.string.connection_access_hint), source.getText().toString());
    assertEquals(View.GONE, stabilityCard.getVisibility());
    assertEquals("", stability.getText().toString());
    assertEquals("", dropsVal.getText().toString());
    assertEquals("", delayVal.getText().toString());
    assertEquals("", reasonText.getText().toString());
    assertEquals("", guidanceText.getText().toString());
    assertEquals(View.GONE, guidanceText.getVisibility());
    assertEquals(View.GONE, evidence.getVisibility());
   });
  } finally {
   in.runOnMainSync(() -> {
    PushRuntime.monitorError = previousMonitorError;
    activity.renderConnection();
   });
  }
 }
 @Test public void systemPolicyCardRendersSystemAnomaliesAndClearsPrivilegedSignalsOnRevocation() throws Exception {
  awaitApps(activity);
  PushRuntime.PolicySnapshot previousSnapshot = PushRuntime.policySnapshot;
  Field rowsField = MainActivity.class.getDeclaredField("rows");
  rowsField.setAccessible(true);
  AtomicReference<List<AppDiagnostics>> previousRows = new AtomicReference<>();
  try {
   in.runOnMainSync(() -> {
    try {
     @SuppressWarnings("unchecked")
     List<AppDiagnostics> existing = (List<AppDiagnostics>) rowsField.get(activity);
     previousRows.set(new ArrayList<>(existing));
    } catch (IllegalAccessException e) {
     throw new AssertionError(e);
    }
    activity.selectTab(R.id.nav_connection);
    activity.setEnvironmentExpanded(false);
    View items = activity.ui(R.id.envItemsContainer);
    TextView summary = activity.ui(R.id.envSummaryText);
    View rowGms = activity.ui(R.id.envRowGms);
    View rowKeepAlive = activity.ui(R.id.envRowGmsKeepAlive);
    TextView keepAliveStatus = activity.ui(R.id.envGmsKeepAliveStatus);
    View rowDeepDoze = activity.ui(R.id.envRowDeepDoze);
    TextView deepDozeStatus = activity.ui(R.id.envDeepDozeStatus);
    TextView badge = activity.ui(R.id.envStatusBadge);
    int emphasisColor = com.google.android.material.color.MaterialColors.getColor(
        keepAliveStatus, androidx.appcompat.R.attr.colorError);
    int bodyColor = com.google.android.material.color.MaterialColors.getColor(
        keepAliveStatus, com.google.android.material.R.attr.colorOnSurfaceVariant);
    int secondaryContainer = com.google.android.material.color.MaterialColors.getColor(
        badge, com.google.android.material.R.attr.colorSecondaryContainer);

    GreezerParser.Report activeFreezer = new GreezerParser.Report(12, 1_093_338L, true);
    DeviceIdleParser.DeepDozeInfo hyperOsDoze = new DeviceIdleParser.DeepDozeInfo(
        15_000L, 15_000L, 5_000L, 15_000L);
    SystemPushPolicy dualAdvisory = SystemPushPolicy.evaluate(
        Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, activeFreezer, hyperOsDoze);

    // Non-root unfixable freezer + shortened Deep Doze surface as calm advisory while collapsed.
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, dualAdvisory, true, false, false);
    assertEquals(c.getString(R.string.env_badge_advisory_many, 2), badge.getText().toString());
    assertEquals(secondaryContainer, badge.getBackgroundTintList().getDefaultColor());
    assertEquals(View.VISIBLE, summary.getVisibility());
    assertEquals(c.getString(R.string.env_summary_advisory), summary.getText().toString());
    assertEquals(View.GONE, items.getVisibility());
    assertEquals(View.GONE, activity.ui(R.id.envActionsRow).getVisibility());

    // Expanding shows both advisory observations in calm body color with Doze exemption clearly preserved.
    activity.setEnvironmentExpanded(true);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, dualAdvisory, true, false, false);
    assertEquals(View.VISIBLE, items.getVisibility());
    assertEquals(View.VISIBLE, rowKeepAlive.getVisibility());
    assertEquals(c.getString(R.string.env_gms_keepalive_ok_doze) + "\n"
        + c.getString(R.string.gms_freezer_anomaly_max_net, 12,
            c.getString(R.string.duration_minutes_seconds, 18, 13)),
        keepAliveStatus.getText().toString());
    assertEquals(bodyColor, keepAliveStatus.getCurrentTextColor());
    assertEquals(View.VISIBLE, rowDeepDoze.getVisibility());
    assertEquals(c.getString(R.string.deep_doze_shortened_anomaly, c.getString(R.string.duration_seconds, 50)),
        deepDozeStatus.getText().toString());
    assertEquals(bodyColor, deepDozeStatus.getCurrentTextColor());

    // Manual foreground re-check invalidates caches; carried-forward signals stay rendered while expanded.
    SystemPushPolicy.DiagnosticSignals revalidating = dualAdvisory.resolveSignalsForRefresh(
        true, true, Boolean.TRUE, 10123, 10123, null, false, null, false);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, SystemPushPolicy.evaluate(
        Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, revalidating.gmsFreezer(), revalidating.deepDoze()),
        true, false, false);
    assertEquals(View.VISIBLE, rowKeepAlive.getVisibility());
    assertEquals(View.VISIBLE, rowDeepDoze.getVisibility());

    // Combined Doze + Freezer anomaly is actionable: pins on top while collapsed with red badge and battery button.
    activity.setEnvironmentExpanded(false);
    SystemPushPolicy combinedKeepAlive = SystemPushPolicy.evaluate(
        Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, activeFreezer, null);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, combinedKeepAlive, true, false, false);
    assertEquals(c.getString(R.string.env_badge_attention_one), badge.getText().toString());
    assertEquals(View.VISIBLE, items.getVisibility());
    assertEquals(View.VISIBLE, rowKeepAlive.getVisibility());
    assertEquals(emphasisColor, keepAliveStatus.getCurrentTextColor());
    assertEquals(View.VISIBLE, activity.ui(R.id.envKeepAliveActionBtn).getVisibility());
    assertEquals(c.getString(R.string.gms_doze_restricted_anomaly) + "\n"
        + c.getString(R.string.gms_freezer_anomaly_max_net, 12,
            c.getString(R.string.duration_minutes_seconds, 18, 13)),
        keepAliveStatus.getText().toString());

    GreezerParser.Report zeroFreezer = new GreezerParser.Report(0, null, false);
    DeviceIdleParser.DeepDozeInfo aospDoze = new DeviceIdleParser.DeepDozeInfo(
        1_800_000L, 240_000L, 30_000L, 1_800_000L);
    SystemPushPolicy healthyPolicy = SystemPushPolicy.evaluate(
        Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreezer, aospDoze);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, true, false, false);
    assertEquals(c.getString(R.string.env_badge_normal), badge.getText().toString());
    assertEquals(View.GONE, items.getVisibility());
    assertEquals(c.getString(R.string.env_gms_keepalive_ok_full), keepAliveStatus.getText().toString());
    assertEquals(c.getString(R.string.env_deep_doze_ok, c.getString(R.string.duration_hours_minutes, 1, 4)),
        deepDozeStatus.getText().toString());

    // Freezer count-only with unknown Deep Doze shows incomplete + advisory summary when collapsed.
    SystemPushPolicy countOnlyPolicy = SystemPushPolicy.evaluate(
        Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, new GreezerParser.Report(1, null, false), null);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, countOnlyPolicy, true, false, false);
    assertEquals(c.getString(R.string.env_badge_incomplete), badge.getText().toString());
    assertEquals(c.getString(R.string.env_summary_incomplete_advisory), summary.getText().toString());
    assertEquals(View.GONE, items.getVisibility());
    assertEquals(c.getString(R.string.env_gms_keepalive_ok_doze) + "\n" + c.getString(R.string.gms_freezer_anomaly, 1),
        keepAliveStatus.getText().toString());
    assertEquals(bodyColor, keepAliveStatus.getCurrentTextColor());

    // Unknown GMS Doze exemption with observed freezes surfaces both unknown Doze and freeze count.
    SystemPushPolicy unknownDozeFreezerPolicy = SystemPushPolicy.evaluate(
        Boolean.TRUE, null, Boolean.TRUE, new GreezerParser.Report(1, null, false), aospDoze);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, unknownDozeFreezerPolicy, true, false, false);
    assertEquals(c.getString(R.string.env_badge_incomplete), badge.getText().toString());
    assertEquals(c.getString(R.string.env_summary_incomplete_advisory), summary.getText().toString());
    assertEquals(c.getString(R.string.env_gms_keepalive_doze_unknown) + "\n"
        + c.getString(R.string.gms_freezer_anomaly, 1),
        keepAliveStatus.getText().toString());
    assertEquals(bodyColor, keepAliveStatus.getCurrentTextColor());

    // Disabled GMS pins GMS row as actionable anomaly while advisory Deep Doze stays hidden until expanded.
    SystemPushPolicy noGmsAggressiveDoze = SystemPushPolicy.evaluate(
        Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, activeFreezer, hyperOsDoze);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, noGmsAggressiveDoze, true, false, false);
    assertEquals(c.getString(R.string.env_badge_attention_one), badge.getText().toString());
    assertEquals(View.VISIBLE, rowGms.getVisibility());
    assertEquals(View.VISIBLE, activity.ui(R.id.envGmsActionBtn).getVisibility());
    assertEquals(View.GONE, rowKeepAlive.getVisibility());
    assertEquals(View.GONE, rowDeepDoze.getVisibility());
    activity.setEnvironmentExpanded(true);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, noGmsAggressiveDoze, true, false, false);
    assertEquals(View.VISIBLE, rowDeepDoze.getVisibility());
    assertEquals(c.getString(R.string.deep_doze_shortened_anomaly, c.getString(R.string.duration_seconds, 50)),
        deepDozeStatus.getText().toString());
    activity.setEnvironmentExpanded(false);

    assertFalse(DirectGmsAccess.isReady(c));
    PushRuntime.setProbeStateForTest(NetworkProbe.State.REACHABLE);
    activity.renderConnection(new PushRuntime.PolicySnapshot(
        new PushRuntime.AppPolicy(null, null), dualAdvisory, 1));
    assertEquals(View.GONE, items.getVisibility());
    assertEquals(c.getString(R.string.env_gms_keepalive_ungranted), keepAliveStatus.getText().toString());
    assertEquals(c.getString(R.string.env_requires_access), deepDozeStatus.getText().toString());

    FcmAppScanner.AppEntry dumpEntry = new FcmAppScanner.AppEntry("com.example.locked.dump", "Dump App", true);
    FcmAppScanner.AppEntry directEntry = new FcmAppScanner.AppEntry("com.example.locked.direct", "Direct App", true);
    AppDiagnostics dumpRow = new AppDiagnostics(
        c, dumpEntry, null, Collections.singleton(dumpEntry.packageName), true);
    AppDiagnostics directRow = new AppDiagnostics(
        c, directEntry, null, Collections.singleton(directEntry.packageName), false);
    assertEquals(Boolean.TRUE, dumpRow.lockedInRecents);
    assertTrue(dumpRow.lockedFromDump);
    assertEquals(Boolean.TRUE, directRow.lockedInRecents);
    assertFalse(directRow.lockedFromDump);
    try {
     rowsField.set(activity, new ArrayList<>(Arrays.asList(dumpRow, directRow)));
    } catch (IllegalAccessException e) {
     throw new AssertionError(e);
    }
    activity.showApp(dumpRow);
    assertNotNull(activity.activeAppSheet);
    assertTrue(activity.activeAppSheet.isShowing());
    TextView detailLocked = activity.activeAppSheet.findViewById(R.id.detailLocked);
    assertEquals(c.getString(R.string.recents_lock_label, c.getString(R.string.recents_locked)),
        detailLocked.getText().toString());

    SystemPushPolicy restrictedAndDumped = SystemPushPolicy.evaluate(
        Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, activeFreezer, hyperOsDoze);
    PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
        new PushRuntime.AppPolicy(null, Collections.singleton("com.example.locked.dump"), true),
        restrictedAndDumped, 2);
    assertTrue(PushRuntime.policySnapshot.systemPolicy().hasDiagnosticDumpSignals());
    assertTrue(PushRuntime.policySnapshot.appPolicy().lockedAppsFromDump());

    activity.renderConnection();
    assertFalse("Unauthorized renderConnection must strip privileged signals from live runtime snapshot",
        PushRuntime.policySnapshot.systemPolicy().hasDiagnosticDumpSignals());
    assertFalse("Unauthorized renderConnection must strip DUMP-sourced lockedApps",
        PushRuntime.policySnapshot.appPolicy().lockedAppsFromDump());
    assertNull(PushRuntime.policySnapshot.appPolicy().lockedApps());
    assertNull(PushRuntime.policySnapshot.systemPolicy().gmsFreezer());
    assertNull(PushRuntime.policySnapshot.systemPolicy().deepDoze());
    try {
     @SuppressWarnings("unchecked")
     List<AppDiagnostics> strippedRows = (List<AppDiagnostics>) rowsField.get(activity);
     assertNull("DUMP-sourced row lock state must clear immediately without waiting for rescan",
         strippedRows.get(0).lockedInRecents);
     assertFalse(strippedRows.get(0).lockedFromDump);
     assertEquals("Direct unprivileged row lock state must stay intact",
         Boolean.TRUE, strippedRows.get(1).lockedInRecents);
    } catch (IllegalAccessException e) {
     throw new AssertionError(e);
    }
    assertEquals(c.getString(R.string.recents_lock_label, c.getString(R.string.unknown_state)),
        detailLocked.getText().toString());
    activity.activeAppSheet.dismiss();
    assertEquals(View.VISIBLE, items.getVisibility());
    assertEquals(View.VISIBLE, rowKeepAlive.getVisibility());
    assertEquals(c.getString(R.string.gms_doze_restricted_anomaly), keepAliveStatus.getText().toString());
    assertEquals(View.GONE, rowDeepDoze.getVisibility());
    assertEquals(c.getString(R.string.env_requires_access), deepDozeStatus.getText().toString());

    Set<String> directLocked = Collections.singleton("com.example.locked.direct");
    PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
        new PushRuntime.AppPolicy(null, directLocked, false), dualAdvisory, 3);
    activity.refreshDiagnosticGrantState();
    assertFalse("refreshDiagnosticGrantState without grant must clear privileged snapshot fields",
        PushRuntime.policySnapshot.systemPolicy().hasDiagnosticDumpSignals());
    assertEquals("Direct unprivileged lockedApps must survive diagnostic grant revocation",
        directLocked, PushRuntime.policySnapshot.appPolicy().lockedApps());
    assertFalse(PushRuntime.policySnapshot.appPolicy().lockedAppsFromDump());
    assertNull(PushRuntime.policySnapshot.systemPolicy().gmsFreezer());
    assertNull(PushRuntime.policySnapshot.systemPolicy().deepDoze());
    assertEquals(View.GONE, items.getVisibility());
    assertEquals(View.GONE, rowDeepDoze.getVisibility());
   });
  } finally {
   PushRuntime.policySnapshot = previousSnapshot;
   in.runOnMainSync(() -> {
    if (activity.activeAppSheet != null && activity.activeAppSheet.isShowing()) {
     activity.activeAppSheet.dismiss();
    }
    if (previousRows.get() != null) {
     try {
      rowsField.set(activity, previousRows.get());
     } catch (IllegalAccessException e) {
      throw new AssertionError(e);
     }
    }
    activity.setEnvironmentExpanded(false);
    activity.renderApps();
    activity.renderConnection();
   });
  }
 }
 @Test public void liveSystemPolicyRefreshMatchesPlatformEnvironment() {
  int targetRevision = PushRuntime.refresh(c);
  long deadline = android.os.SystemClock.elapsedRealtime() + 10_000L;
  while (PushRuntime.policySnapshot.revision() < targetRevision
      && android.os.SystemClock.elapsedRealtime() < deadline) {
   android.os.SystemClock.sleep(25L);
  }
  assertTrue("Expected live policy snapshot revision to reach " + targetRevision,
      PushRuntime.policySnapshot.revision() >= targetRevision);
  in.waitForIdleSync();
  boolean expectedGmsEnabled;
  try {
   expectedGmsEnabled = c.getPackageManager().getApplicationInfo(
       SystemPushPolicy.GMS_PACKAGE,
       android.content.pm.PackageManager.ApplicationInfoFlags.of(0)).enabled;
  } catch (android.content.pm.PackageManager.NameNotFoundException absent) {
   expectedGmsEnabled = false;
  }
  final boolean gmsEnabled = expectedGmsEnabled;
  android.os.PowerManager power = c.getSystemService(android.os.PowerManager.class);
  final boolean expectedGmsDozeAnomaly = gmsEnabled && power != null
      && !power.isIgnoringBatteryOptimizations(SystemPushPolicy.GMS_PACKAGE);
  boolean expectedAutoSync = ContentResolver.getMasterSyncAutomatically();
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_connection);
   activity.setEnvironmentExpanded(false);
   activity.renderConnection();
   TextView autoSyncStatus = activity.ui(R.id.envAutoSyncStatus);
   TextView gmsStatus = activity.ui(R.id.envGmsStatus);
   View rowKeepAlive = activity.ui(R.id.envRowGmsKeepAlive);
   View rowDeepDoze = activity.ui(R.id.envRowDeepDoze);
   TextView deepDozeStatus = activity.ui(R.id.envDeepDozeStatus);
   assertEquals(c.getString(expectedAutoSync ? R.string.enabled_state : R.string.env_autosync_disabled),
       autoSyncStatus.getText().toString());
   assertEquals(c.getString(gmsEnabled ? R.string.env_gms_enabled : R.string.env_gms_missing),
       gmsStatus.getText().toString());
   assertFalse(DirectGmsAccess.isReady(c));
   assertEquals(c.getString(R.string.env_requires_access), deepDozeStatus.getText().toString());
   if (activity.ui(R.id.envItemsContainer).getVisibility() == View.VISIBLE) {
    assertEquals(View.GONE, rowDeepDoze.getVisibility());
    assertEquals(expectedGmsDozeAnomaly ? View.VISIBLE : View.GONE, rowKeepAlive.getVisibility());
   } else {
    assertFalse(expectedGmsDozeAnomaly);
   }
  });
 }
 @Test public void environmentCardRenders24hFreezerVariantsAndGuardsSameRevisionDialogClicks() {
  EnhancedRuntime.periodicRefreshPausedForTest = true;
  java.util.concurrent.atomic.AtomicBoolean simulatedAccess = new java.util.concurrent.atomic.AtomicBoolean(false);
  PushRuntime.PolicySnapshot previousSnapshot = PushRuntime.policySnapshot;
  try {
   awaitEnvironmentIdle();
   GreezerParser.Report maxAndNet = new GreezerParser.Report(7, 125_000L, true);
   GreezerParser.Report maxNoNet = new GreezerParser.Report(3, 60_000L, false);
   GreezerParser.Report countAndNet = new GreezerParser.Report(2, null, true);
   GreezerParser.Report countOnly = new GreezerParser.Report(1, null, false);
   GreezerParser.Report zeroFreezer = new GreezerParser.Report(0, null, false);
   DeviceIdleParser.DeepDozeInfo aospDoze = new DeviceIdleParser.DeepDozeInfo(
       1_800_000L, 240_000L, 30_000L, 1_800_000L);
   in.runOnMainSync(() -> {
    activity.envAccessChecker = simulatedAccess::get;
    activity.selectTab(R.id.nav_connection);
    activity.setEnvironmentExpanded(true);
    TextView badge = activity.ui(R.id.envStatusBadge);
    View rowKeepAlive = activity.ui(R.id.envRowGmsKeepAlive);
    TextView keepAliveStatus = activity.ui(R.id.envGmsKeepAliveStatus);
    View keepAliveBtn = activity.ui(R.id.envKeepAliveActionBtn);
    int bodyColor = com.google.android.material.color.MaterialColors.getColor(
        keepAliveStatus, com.google.android.material.R.attr.colorOnSurfaceVariant);

    // 1. All four 24h freezer detail variants render cleanly under calm advisory tone.
    simulatedAccess.set(true);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, maxAndNet, aospDoze),
        true, false, false);
    assertEquals(c.getString(R.string.env_badge_advisory_one), badge.getText().toString());
    assertEquals(bodyColor, keepAliveStatus.getCurrentTextColor());
    assertEquals(View.GONE, keepAliveBtn.getVisibility());
    assertEquals(c.getString(R.string.env_gms_keepalive_ok_doze) + "\n"
        + c.getString(R.string.gms_freezer_anomaly_max_net, 7,
            c.getString(R.string.duration_minutes_seconds, 2, 5)),
        keepAliveStatus.getText().toString());

    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, maxNoNet, aospDoze),
        true, false, false);
    assertEquals(c.getString(R.string.env_gms_keepalive_ok_doze) + "\n"
        + c.getString(R.string.gms_freezer_anomaly_max, 3, c.getString(R.string.duration_minutes, 1)),
        keepAliveStatus.getText().toString());

    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, countAndNet, aospDoze),
        true, false, false);
    assertEquals(c.getString(R.string.env_gms_keepalive_ok_doze) + "\n"
        + c.getString(R.string.gms_freezer_anomaly_net, 2),
        keepAliveStatus.getText().toString());

    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, countOnly, aospDoze),
        true, false, false);
    assertEquals(c.getString(R.string.env_gms_keepalive_ok_doze) + "\n"
        + c.getString(R.string.gms_freezer_anomaly, 1),
        keepAliveStatus.getText().toString());

    // 2. Zero 24h freezes converges to healthy OK_FULL with 24h copy.
    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreezer, aospDoze),
        true, false, false);
    assertEquals(c.getString(R.string.env_badge_normal), badge.getText().toString());
    assertEquals(c.getString(R.string.env_gms_keepalive_ok_full), keepAliveStatus.getText().toString());

    // 3. Clicking advisory freezer row shows explanation dialog and dismisses when freezes clear.
    SystemPushPolicy activePolicy = SystemPushPolicy.evaluate(
        Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, maxAndNet, aospDoze);
    PushRuntime.setProbeStateForTest(NetworkProbe.State.REACHABLE);
    PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
        new PushRuntime.AppPolicy(null, null), activePolicy, 77);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, activePolicy, true, false, false);
    rowKeepAlive.performClick();
    assertNotNull("Expected GMS freezer explanation dialog", activity.activeEnvInfoDialog);
    assertTrue(activity.activeEnvInfoDialog.isShowing());
    TextView dialogMsg = activity.activeEnvInfoDialog.findViewById(android.R.id.message);
    assertEquals(c.getString(R.string.env_gms_freezer_dialog_body), dialogMsg.getText().toString());

    // Same-revision background snapshot clearing freezes must invalidate queued dialog action.
    SystemPushPolicy clearedPolicy = SystemPushPolicy.evaluate(
        Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, zeroFreezer, aospDoze);
    try {
     Field revField = MainActivity.class.getDeclaredField("lastEnvPolicyRevision");
     revField.setAccessible(true);
     revField.setInt(activity, 77);
     java.lang.reflect.Method validMethod = MainActivity.class.getDeclaredMethod(
         "isEnvDialogActionStillValid", EnvironmentUiModel.ActionKind.class);
     validMethod.setAccessible(true);
     assertTrue((Boolean) validMethod.invoke(activity, EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG));
     PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
         new PushRuntime.AppPolicy(null, null), clearedPolicy, 77);
     assertFalse("Same-revision snapshot clearing freezes must invalidate dialog action",
         (Boolean) validMethod.invoke(activity, EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG));
    } catch (ReflectiveOperationException e) {
     throw new AssertionError(e);
    }

    activity.renderEnvironment(NetworkProbe.State.REACHABLE, clearedPolicy, true, false, false);
    assertNull("Clearing 24h freezes must dismiss stale freezer dialog", activity.activeEnvInfoDialog);
   });
  } finally {
   EnhancedRuntime.periodicRefreshPausedForTest = false;
   PushRuntime.policySnapshot = previousSnapshot;
   in.runOnMainSync(() -> {
    activity.envAccessChecker = () -> DirectGmsAccess.isReady(activity);
    activity.setEnvironmentExpanded(false);
    activity.selectTab(R.id.nav_connection);
    activity.renderConnection();
   });
  }
 }
 @Test public void resumingActivityRescansAppsEvenWhenSystemListsStayUnchanged() throws Exception {
  awaitApps(activity);
  Field workerField = PushRuntime.class.getDeclaredField("SETTINGS_WORKER");
  workerField.setAccessible(true);
  ExecutorService settingsWorker = (ExecutorService) workerField.get(null);
  Field appsLoadedField = MainActivity.class.getDeclaredField("appsLoaded");
  Field rowsField = MainActivity.class.getDeclaredField("rows");
  Field awaitingField = MainActivity.class.getDeclaredField("awaitingAppPolicy");
  appsLoadedField.setAccessible(true);
  rowsField.setAccessible(true);
  awaitingField.setAccessible(true);

  CountDownLatch workerBlocked = new CountDownLatch(1);
  CountDownLatch releaseWorker = new CountDownLatch(1);
  CountDownLatch workerExited = new CountDownLatch(1);
  AtomicReference<PushRuntime.AppPolicy> policyBefore = new AtomicReference<>();
  AtomicReference<Integer> rowCountBefore = new AtomicReference<>(0);
  try {
   settingsWorker.execute(() -> {
    workerBlocked.countDown();
    try {
     releaseWorker.await();
    } catch (InterruptedException e) {
     Thread.currentThread().interrupt();
    } finally {
     workerExited.countDown();
    }
   });
   assertTrue("Settings worker should block before resuming", workerBlocked.await(10, TimeUnit.SECONDS));

   in.runOnMainSync(() -> {
    try {
     policyBefore.set(PushRuntime.policySnapshot.appPolicy());
     rowCountBefore.set(((List<?>) rowsField.get(activity)).size());
     appsLoadedField.setBoolean(activity, false);
     rowsField.set(activity, Collections.emptyList());
     in.callActivityOnPause(activity);
     in.callActivityOnResume(activity);
     assertTrue("Resuming should wait for its target policy revision", awaitingField.getBoolean(activity));
     // Interleave an unrelated signal before the target policy revision finishes.
     PushRuntime.signal();
    } catch (IllegalAccessException e) { throw new AssertionError(e); }
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    try {
     assertTrue("Interleaved signal must not clear awaitingAppPolicy before target revision",
         awaitingField.getBoolean(activity));
     assertFalse("Apps must not rescan before target policy revision arrives",
         appsLoadedField.getBoolean(activity));
    } catch (IllegalAccessException e) { throw new AssertionError(e); }
   });

   releaseWorker.countDown();
   assertTrue("Blocked worker task should exit cleanly", workerExited.await(10, TimeUnit.SECONDS));
   awaitApps(activity);
   in.waitForIdleSync();

   in.runOnMainSync(() -> {
    try {
     assertEquals("System lists stayed unchanged during resume",
         policyBefore.get(), PushRuntime.policySnapshot.appPolicy());
     assertFalse(awaitingField.getBoolean(activity));
     assertTrue("Apps should rescan on resume even with unchanged system lists",
         appsLoadedField.getBoolean(activity));
     assertEquals("Rescan should restore scanned app count",
         rowCountBefore.get().intValue(), ((List<?>) rowsField.get(activity)).size());
    } catch (IllegalAccessException e) { throw new AssertionError(e); }
   });
  } finally {
   releaseWorker.countDown();
   workerExited.await(10, TimeUnit.SECONDS);
  }
 }
 @Test public void appDetailsSheetDisplaysNeutralBatteryRowsAndAlwaysVisiblePolicyHint() {
  in.runOnMainSync(() -> {
   try {
    FcmAppScanner.AppEntry app = new FcmAppScanner.AppEntry("com.example.mail", "Mail App", true);
    Boolean[][] pairs = {
        { Boolean.FALSE, Boolean.FALSE },
        { Boolean.TRUE, Boolean.TRUE },
        { null, null },
        { Boolean.FALSE, Boolean.TRUE }
    };
    for (Boolean[] pair : pairs) {
     Boolean listed = pair[0];
     Boolean exempt = pair[1];
     AppDiagnostics row = new AppDiagnostics(
         app, AutostartStatusReader.Status.ENABLED, listed,
         Boolean.TRUE, exempt, Boolean.FALSE, Boolean.FALSE, false);
     assertFalse("Battery list / Doze states must not mark app as needing attention", row.needsAttention());

     activity.showApp(row);
     assertNotNull(activity.activeAppSheet);
     assertTrue(activity.activeAppSheet.isShowing());
     View detailRoot = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
     TextView detailAutostart = detailRoot.findViewById(R.id.detailAutostart);
     TextView detailStopped = detailRoot.findViewById(R.id.detailStopped);
     TextView detailLocked = detailRoot.findViewById(R.id.detailLocked);
     TextView detailList = detailRoot.findViewById(R.id.detailList);
     TextView detailDoze = detailRoot.findViewById(R.id.detailDoze);
     TextView detailDozeHint = detailRoot.findViewById(R.id.detailDozeHint);
     assertTrue(detailDoze.getParent() instanceof android.view.ViewGroup);
     android.view.ViewGroup backgroundContainer = (android.view.ViewGroup) detailDoze.getParent();
     assertSame(backgroundContainer, detailAutostart.getParent());
     assertSame(backgroundContainer, detailStopped.getParent());
     assertSame(backgroundContainer, detailLocked.getParent());
     assertSame(backgroundContainer, detailList.getParent());
     assertSame(backgroundContainer, detailDozeHint.getParent());
     int autostartIndex = backgroundContainer.indexOfChild(detailAutostart);
     assertEquals(autostartIndex + 1, backgroundContainer.indexOfChild(detailStopped));
     View detailStoppedOpenAppBtn = detailRoot.findViewById(R.id.detailStoppedOpenAppBtn);
     assertNotNull(detailStoppedOpenAppBtn);
     assertSame(backgroundContainer, detailStoppedOpenAppBtn.getParent());
     assertEquals(autostartIndex + 2, backgroundContainer.indexOfChild(detailStoppedOpenAppBtn));
     assertEquals(View.GONE, detailStoppedOpenAppBtn.getVisibility());
     assertEquals(autostartIndex + 3, backgroundContainer.indexOfChild(detailLocked));
     assertEquals(autostartIndex + 4, backgroundContainer.indexOfChild(detailList));
     assertEquals(autostartIndex + 5, backgroundContainer.indexOfChild(detailDoze));
     assertEquals(autostartIndex + 6, backgroundContainer.indexOfChild(detailDozeHint));
     assertEquals(backgroundContainer.getChildCount() - 1, backgroundContainer.indexOfChild(detailDozeHint));

     int titleColor = com.google.android.material.color.MaterialColors.getColor(
         detailDoze, com.google.android.material.R.attr.colorOnSurface);
     int errorColor = com.google.android.material.color.MaterialColors.getColor(
         detailDoze, androidx.appcompat.R.attr.colorError);
     int expectedListState = listed == null ? R.string.unknown_state : listed ? R.string.listed : R.string.not_listed;
     int expectedDozeState = exempt == null ? R.string.unknown_state : exempt ? R.string.enabled_state : R.string.disabled_state;
     assertEquals(c.getString(R.string.list_label, c.getString(expectedListState)),
         detailList.getText().toString());
     assertEquals(titleColor, detailList.getCurrentTextColor());
     assertNotEquals(errorColor, detailList.getCurrentTextColor());
     assertEquals(c.getString(R.string.doze_label, c.getString(expectedDozeState)),
         detailDoze.getText().toString());
     assertEquals(titleColor, detailDoze.getCurrentTextColor());
     assertNotEquals(errorColor, detailDoze.getCurrentTextColor());
     assertEquals(View.VISIBLE, detailDozeHint.getVisibility());
     assertEquals(c.getString(R.string.battery_policy_hint), detailDozeHint.getText().toString());
     activity.activeAppSheet.dismiss();
    }
   } catch (Exception e) { throw new AssertionError(e); }
  });
 }
 @Test public void backgroundNetworkChangesDeferProbeUntilForegroundOrLoss() {
  for(int i=0;i<200 && PushRuntime.busy();i++) android.os.SystemClock.sleep(100);
  assertFalse("Previous network checks must settle before testing background deferral", PushRuntime.busy());
  Runnable tileListener = () -> {};
  try {
   in.runOnMainSync(() -> {
    in.callActivityOnPause(activity);
    in.callActivityOnStop(activity);
    PushRuntime.add(tileListener);
    PushRuntime.setProbeStateForTest(NetworkProbe.State.REACHABLE);
    PushRuntime.handleNetworkCapabilitiesChangedForTest(c);
    assertEquals(NetworkProbe.State.NOT_CHECKED, PushRuntime.probeSnapshot.state());
    assertTrue("Background network change should defer probing until foreground", PushRuntime.hasPendingNetworkProbeForTest());
    assertFalse("Background or tile-only state must not launch a network probe", PushRuntime.busy());
    PushRuntime.handleNetworkLostForTest(c);
    assertEquals(NetworkProbe.State.OFFLINE, PushRuntime.probeSnapshot.state());
    assertFalse("Network loss should clear any pending network probe", PushRuntime.hasPendingNetworkProbeForTest());
    PushRuntime.handleNetworkCapabilitiesChangedForTest(c);
    assertTrue(PushRuntime.hasPendingNetworkProbeForTest());
    in.callActivityOnStart(activity);
    in.callActivityOnResume(activity);
    assertFalse("Returning to foreground should consume the deferred network probe", PushRuntime.hasPendingNetworkProbeForTest());
   });
   for(int i=0;i<200 && PushRuntime.busy();i++) android.os.SystemClock.sleep(100);
   assertFalse("Foreground deferred network probe should settle cleanly", PushRuntime.busy());
  } finally {
   PushRuntime.remove(tileListener);
  }
 }
 @Test public void lateHelperCallbackCannotAttachAfterEnhancedChecksAreDisabled() {
  try {
   in.runOnMainSync(() -> {
    ShizukuBridge.deliverServiceConnectedForTest(0L, new android.os.Binder());
    assertFalse(ShizukuBridge.isGrantSessionActive());
    assertFalse(ShizukuBridge.isReady());

    long sessionA = ShizukuBridge.beginGrantSession();
    long sessionB = ShizukuBridge.beginGrantSession();
    assertNotEquals(sessionA, sessionB);
    assertFalse(ShizukuBridge.isGrantSessionActive(sessionA));
    assertTrue(ShizukuBridge.isGrantSessionActive(sessionB));

    // Late callback or teardown from session A must never hijack or close session B.
    ShizukuBridge.deliverServiceConnectedForTest(sessionA, new android.os.Binder());
    ShizukuBridge.endGrantSession(sessionA);
    assertTrue(ShizukuBridge.isGrantSessionActive(sessionB));
    assertFalse(ShizukuBridge.isReady(sessionB));

    ShizukuBridge.endGrantSession(sessionB);
    assertFalse(ShizukuBridge.isGrantSessionActive());
   });
  } finally {
   in.runOnMainSync(ShizukuBridge::endGrantSession);
  }
 }
 @Test public void stoppingActivityReleasesUnconfirmedShizukuSessionAndRepeatedSavedStateUnparcelsCleanly() throws Exception {
  Field ownedSession = MainActivity.class.getDeclaredField("ownedGrantSessionId");
  ownedSession.setAccessible(true);
  try {
   in.runOnMainSync(() -> {
    long sid = ShizukuBridge.beginGrantSession();
    try {
     ownedSession.setLong(activity, sid);
    } catch (IllegalAccessException e) { throw new AssertionError(e); }
    assertTrue(ShizukuBridge.isGrantSessionActive(sid));
    in.callActivityOnPause(activity);
    in.callActivityOnStop(activity);
    assertFalse("Leaving the activity must release an unconfirmed grant session",
        ShizukuBridge.isGrantSessionActive());
    in.callActivityOnStart(activity);
    in.callActivityOnResume(activity);

    // Regression check for Android 13 CREATOR cache: two consecutive Parcel round-trips via BundleCompat.
    activity.selectTab(R.id.nav_apps);
    androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
    android.os.Parcelable saved = recycler.getLayoutManager().onSaveInstanceState();
    assertNotNull(saved);
    for (int round = 0; round < 2; round++) {
     android.os.Bundle src = new android.os.Bundle();
     src.putParcelable("list_state", saved);
     android.os.Parcel parcel = android.os.Parcel.obtain();
     try {
      src.writeToParcel(parcel, 0);
      parcel.setDataPosition(0);
      android.os.Bundle copy = parcel.readBundle(MainActivity.class.getClassLoader());
      assertNotNull(copy);
      android.os.Parcelable restored = androidx.core.os.BundleCompat.getParcelable(
          copy, "list_state", android.os.Parcelable.class);
      assertNotNull(restored);
     } finally {
      parcel.recycle();
     }
    }
   });
  } finally {
   in.runOnMainSync(ShizukuBridge::endGrantSession);
  }
 }
 @Test public void finishingActivityWithBusyScannerReleasesConfirmedGrantSession() throws Exception {
  Field worker = MainActivity.class.getDeclaredField("worker");
  Field ownedSession = MainActivity.class.getDeclaredField("ownedGrantSessionId");
  Method confirmGrant = MainActivity.class.getDeclaredMethod("grantWithShizuku");
  worker.setAccessible(true);
  ownedSession.setAccessible(true);
  confirmGrant.setAccessible(true);
  ExecutorService scanner = (ExecutorService) worker.get(activity);
  CountDownLatch scanStarted = new CountDownLatch(1);
  CountDownLatch releaseScan = new CountDownLatch(1);
  try {
   scanner.execute(() -> {
    scanStarted.countDown();
    try {
     releaseScan.await();
    } catch (InterruptedException e) {
     Thread.currentThread().interrupt();
    }
   });
   assertTrue("The scan executor must be occupied", scanStarted.await(10, TimeUnit.SECONDS));
   in.runOnMainSync(() -> {
    try {
     ownedSession.setLong(activity, ShizukuBridge.beginGrantSession());
     // The helper is unavailable. Even a failed confirmation must release the session.
     confirmGrant.invoke(activity);
     assertTrue(ShizukuBridge.isGrantInFlight());
     activity.finish();
    } catch (ReflectiveOperationException e) {
     throw new AssertionError(e);
    }
   });
   long deadline = android.os.SystemClock.uptimeMillis() + 10_000L;
   while ((!scanner.isShutdown() || ShizukuBridge.isGrantSessionActive())
       && android.os.SystemClock.uptimeMillis() < deadline) {
    android.os.SystemClock.sleep(25L);
   }
   in.runOnMainSync(() -> {
    assertTrue("The activity must shut down its scan executor", scanner.isShutdown());
    assertFalse("The confirmed grant must release its session", ShizukuBridge.isGrantSessionActive());
    assertFalse(ShizukuBridge.isGrantInFlight());
   });
  } finally {
   releaseScan.countDown();
  }
 }
 @Test public void recoveryLaunchIsConsumedImmediatelyWithoutWaitingForAnObserver() {
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_settings);
   Intent intent=new Intent(c,MainActivity.class).putExtra("request_recovery",true);
   in.callActivityOnNewIntent(activity,intent);
   assertFalse(activity.getIntent().hasExtra("request_recovery"));
   assertEquals(R.id.nav_settings, activity.currentTab());
  });
 }
 @Test public void appProcessRuns64BitWhenRequested() {
  if (Boolean.parseBoolean(InstrumentationRegistry.getArguments().getString("require64Bit", "false"))) assertTrue(android.os.Process.is64Bit());
 }
 @Test public void diagnosticsPinnedAndActualClickTargetsGms() throws Exception {
  AtomicReference<Intent> opened = new AtomicReference<>();
  Instrumentation.ActivityMonitor monitor = new Instrumentation.ActivityMonitor() {
   @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
    if (intent.getComponent() != null && "com.google.android.gms".equals(intent.getComponent().getPackageName())) {
     opened.set(intent); return new Instrumentation.ActivityResult(0, null);
    } return null;
   }
  };
  in.addMonitor(monitor);
  try {
   in.runOnMainSync(() -> {
    assertEquals(R.id.nav_connection, activity.currentTab());
    assertTrue(activity.ui(R.id.diagBtn).isShown());
    assertTrue(activity.ui(R.id.diagBtn).getGlobalVisibleRect(new Rect()));
    activity.selectTab(R.id.nav_apps);
    assertFalse(activity.ui(R.id.diagBtn).isShown());
    activity.selectTab(R.id.nav_settings);
    assertFalse(activity.ui(R.id.diagBtn).isShown());
    activity.selectTab(R.id.nav_connection);
    assertTrue(activity.ui(R.id.diagBtn).isShown());
    activity.ui(R.id.diagBtn).performClick();
   });
   assertNotNull(opened.get()); assertEquals("com.google.android.gms.gcm.GcmDiagnostics", opened.get().getComponent().getClassName());
   assertFalse(DiagnosticPreferences.prefs(c).contains("awaiting_report"));
  } finally { in.removeMonitor(monitor); }
 }
 @Test public void systemPublishesTheNativeDiagnosticsShortcut() {
  android.content.pm.ShortcutInfo shortcut=diagnosticsShortcut();
  assertTrue(shortcut.isEnabled());assertTrue(shortcut.isDeclaredInManifest());
  assertEquals(c.getString(R.string.shortcut_fcm_diagnostics),shortcut.getShortLabel().toString());
  Intent intent=shortcut.getIntent();assertNotNull(intent);
  assertEquals(new ComponentName(c,MainActivity.class),intent.getComponent());
  assertTrue(intent.getBooleanExtra("open_diagnostics",false));
  assertFalse(intent.getBooleanExtra("request_recovery",false));
 }
 @Test public void diagnosticsShortcutOpensGmsOnColdLaunch() {
  checkShortcutRoute(true);
 }
 @Test public void diagnosticsShortcutOpensGmsWhenActivityIsAlreadyOpen() {
  checkShortcutRoute(false);
 }
 private android.content.pm.ShortcutInfo diagnosticsShortcut() {
  for(android.content.pm.ShortcutInfo shortcut:c.getSystemService(android.content.pm.ShortcutManager.class).getManifestShortcuts()) {
   if("fcm_diagnostics".equals(shortcut.getId())) return shortcut;
  }
  throw new AssertionError("FCM diagnostics must be registered as a native manifest shortcut");
 }
 private void checkShortcutRoute(boolean cold) {
  List<Intent> opened=new ArrayList<>();
  Instrumentation.ActivityMonitor monitor=new Instrumentation.ActivityMonitor() {
   @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
    if(intent.getComponent()!=null && "com.google.android.gms".equals(intent.getComponent().getPackageName())) {
     opened.add(new Intent(intent));return new Instrumentation.ActivityResult(0,null);
    }return null;
   }
  };
  Intent intent=new Intent(diagnosticsShortcut().getIntent());
  in.addMonitor(monitor);
  try {
   if(cold) {
    in.runOnMainSync(activity::finish);
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TASK);
    activity=(MainActivity)in.startActivitySync(intent);
   } else in.runOnMainSync(() -> {
    activity.selectTab(R.id.nav_settings);
    in.callActivityOnNewIntent(activity,intent);
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> assertEquals(R.id.nav_connection, activity.currentTab()));
   assertEquals(1,opened.size());
   assertEquals("com.google.android.gms.gcm.GcmDiagnostics",opened.get(0).getComponent().getClassName());
   assertFalse(activity.getIntent().hasExtra("open_diagnostics"));
   assertFalse(DiagnosticPreferences.prefs(c).contains("awaiting_report"));
   assertEquals(0,DiagnosticPreferences.prefs(c).getLong("request_time",0));
   in.runOnMainSync(() -> in.callActivityOnNewIntent(activity,new Intent(activity.getIntent())));
   in.waitForIdleSync();assertEquals("Consumed shortcut must not reopen diagnostics",1,opened.size());
  } finally { in.removeMonitor(monitor); }
 }
 @Test public void disabledAppsSortBeforeEnabledAndCountsUseRenderedList() {
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_apps);
   showExamples(activity);
   AppListAdapter adapter = activity.appAdapter;
   assertEquals(4, adapter.getItemCount());
   AppListAdapter.Holder holder = adapter.createViewHolder(activity.ui(R.id.scroll), 0);
   adapter.bindViewHolder(holder, 0);
   assertEquals("app:com.example.disabled", holder.itemView.getTag());
   assertEquals(com.google.android.material.color.MaterialColors.getColor(holder.title, androidx.appcompat.R.attr.colorError), holder.title.getCurrentTextColor());
   adapter.bindViewHolder(holder, 3);
   assertEquals("app:com.example.enabled", holder.itemView.getTag());
   assertEquals(com.google.android.material.color.MaterialColors.getColor(holder.title, com.google.android.material.R.attr.colorOnSurface), holder.title.getCurrentTextColor());
   assertEquals(c.getString(R.string.apps_counts, 4, 3, 4, 1, 1, 1, 1), ((TextView)activity.ui(R.id.fcmAppsStatusText)).getText().toString());
  });
 }
 @Test public void largeListRecyclesViewsInsteadOfCreatingEveryRow() throws Exception {
  List<AppDiagnostics> examples = new ArrayList<>(); Set<String> chosen = new HashSet<>();
  for (int i = 0; i < 300; i++) {
   FcmAppScanner.AppEntry app = new FcmAppScanner.AppEntry("com.example.list"+i, String.format(java.util.Locale.ROOT,"Example %03d",i));
   examples.add(new AppDiagnostics(c, app, null)); chosen.add(app.packageName);
  }
  DiagnosticPreferences.selected(c, chosen);
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_apps);
   try { Field f=MainActivity.class.getDeclaredField("rows"); f.setAccessible(true); f.set(activity, examples); }
   catch (Exception e) { throw new AssertionError(e); }
   activity.renderApps();
   androidx.recyclerview.widget.RecyclerView list = activity.ui(R.id.scroll);
   assertSame(activity.appAdapter, list.getAdapter());
   list.scrollToPosition(150);
  });
  android.os.SystemClock.sleep(400); in.waitForIdleSync();
  in.runOnMainSync(() -> {
   androidx.recyclerview.widget.RecyclerView list = activity.ui(R.id.scroll);
   assertEquals(300, activity.appAdapter.getItemCount());
   assertTrue("Only visible rows should exist", list.getChildCount() < 20);
   assertNotNull("The middle of the list must be visible", list.findViewHolderForAdapterPosition(150));
  });
 }
 @Test public void recreationPreservesListModeExpansionAndScroll() throws Exception {
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_apps);
   activity.ui(R.id.showAllBtn).performClick();
  });
  awaitApps(activity);
  in.waitForIdleSync();
  in.runOnMainSync(() -> {
   int target = Math.max(0, activity.appAdapter.getItemCount() - 1);
   ((androidx.recyclerview.widget.LinearLayoutManager)
           ((androidx.recyclerview.widget.RecyclerView)activity.ui(R.id.scroll)).getLayoutManager())
           .scrollToPositionWithOffset(target, -60);
  });
  in.waitForIdleSync();
  java.util.concurrent.atomic.AtomicInteger savedPosition = new java.util.concurrent.atomic.AtomicInteger();
  java.util.concurrent.atomic.AtomicInteger savedOffset = new java.util.concurrent.atomic.AtomicInteger();
  in.runOnMainSync(() -> {
   androidx.recyclerview.widget.LinearLayoutManager layout = (androidx.recyclerview.widget.LinearLayoutManager)
           ((androidx.recyclerview.widget.RecyclerView)activity.ui(R.id.scroll)).getLayoutManager();
   int position = layout.findFirstVisibleItemPosition();
   assertTrue("Apps list should contain at least one visible item", position >= 0);
   savedPosition.set(position); savedOffset.set(layout.getDecoratedTop(layout.findViewByPosition(position)));
   activity.selectTab(R.id.nav_settings);
  });
  in.waitForIdleSync();
  Instrumentation.ActivityMonitor monitor = in.addMonitor(MainActivity.class.getName(), null, false);
  try {
   in.runOnMainSync(activity::recreate);
   Activity replacement = in.waitForMonitorWithTimeout(monitor, 10000);
   assertNotNull("Recreated activity did not resume", replacement);
   assertNotSame(activity, replacement);
   activity = (MainActivity) replacement;
   awaitApps(activity);
   android.os.SystemClock.sleep(400);
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertEquals(R.id.nav_settings, activity.currentTab());
    activity.selectTab(R.id.nav_apps);
   });
   android.os.SystemClock.sleep(300);
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertEquals(c.getString(R.string.watched_apps), ((TextView)activity.ui(R.id.showAllBtn)).getText().toString());
    androidx.recyclerview.widget.LinearLayoutManager layout = (androidx.recyclerview.widget.LinearLayoutManager)
            ((androidx.recyclerview.widget.RecyclerView)activity.ui(R.id.scroll)).getLayoutManager();
    int position = layout.findFirstVisibleItemPosition();
    assertEquals("Visible item survives asynchronous loading", savedPosition.get(), position);
    assertEquals("Offset survives asynchronous loading", savedOffset.get(), layout.getDecoratedTop(layout.findViewByPosition(position)));
   });
  } finally { in.removeMonitor(monitor); }
 }
 @Test public void authorizedButSystemRestrictedNeverReportsMissingGrant() throws Exception {
  String previousError = PushRuntime.monitorError;
  in.runOnMainSync(() -> {
   PushRuntime.monitorError = null;
   try {
    long checkedAt = 1234567890000L;
    String expectedChecked = c.getString(
        R.string.enhanced_checked_at,
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
            .format(new Date(checkedAt)));
    activity.renderEnhanced(new EnhancedStatus.Snapshot(EnhancedStatus.Access.READY,
        EnhancedStatus.Result.SYSTEM_RESTRICTED, checkedAt));
    TextView evidence = activity.ui(R.id.evidenceText);
    TextView source = activity.ui(R.id.connectionSource);
    assertEquals(c.getString(R.string.connection_unknown), ((TextView)activity.ui(R.id.statusHeadline)).getText().toString());
    assertEquals(View.VISIBLE, source.getVisibility());
    assertEquals(expectedChecked, source.getText().toString());
    assertNotEquals(c.getString(R.string.connection_access_hint), source.getText().toString());
    assertEquals(View.VISIBLE, evidence.getVisibility());
    assertEquals(c.getString(R.string.enhanced_restricted), evidence.getText().toString());
   } finally {
    PushRuntime.monitorError = previousError;
   }
  });
 }
 @Test public void directEvidenceDoesNotClaimShizukuIsRunning() {
  String previousError = PushRuntime.monitorError;
  in.runOnMainSync(() -> {
   PushRuntime.monitorError = null;
   try {
    long now = android.os.SystemClock.elapsedRealtime();
    long checkedAt = 1_700_000_000_000L;
    String expectedChecked = c.getString(
        R.string.enhanced_checked_at,
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
            .format(new Date(checkedAt)));
    activity.renderEnhanced(new EnhancedStatus.Snapshot(EnhancedStatus.Access.READY,
        EnhancedStatus.Result.CONNECTED, checkedAt, now));
    assertEquals(c.getString(R.string.gms_connected), ((TextView)activity.ui(R.id.statusHeadline)).getText().toString());
    TextView source = activity.ui(R.id.connectionSource);
    TextView evidence = activity.ui(R.id.evidenceText);
    assertEquals(View.VISIBLE, source.getVisibility());
    assertEquals(expectedChecked, source.getText().toString());
    assertFalse(source.getText().toString().toLowerCase(Locale.ROOT).contains("shizuku"));
    assertEquals(View.GONE, evidence.getVisibility());
    assertEquals("", evidence.getText().toString());
   } finally {
    PushRuntime.monitorError = previousError;
   }
  });
 }
 @Test public void openingTilePreservesInFlightShizukuSetup() {
  in.runOnMainSync(() -> {
   assertFalse(DirectGmsAccess.isReady(c));
   activity.selectTab(R.id.nav_settings);
   ShizukuBridge.beginGrantSession();
   Object tileSurface = new Object();
   try {
    GuardTileService.startDiagnostics(c, tileSurface);
    assertTrue(ShizukuBridge.isGrantSessionActive());
   } finally {
    EnhancedRuntime.stopRefreshing(tileSurface);
    ShizukuBridge.endGrantSession();
   }
  });
 }
 @Test public void authorizedConnectingHelperDoesNotAskForGrantAgain() throws Exception {
  Field binding = ShizukuBridge.class.getDeclaredField("binding");
  binding.setAccessible(true);
  boolean before = binding.getBoolean(null);
  try {
   in.runOnMainSync(() -> {
    activity.selectTab(R.id.nav_settings);
    ShizukuBridge.beginGrantSession();
    try {
     binding.setBoolean(null, true);
    } catch (IllegalAccessException e) { throw new AssertionError(e); }
    activity.renderEnhanced(new EnhancedStatus.Snapshot(EnhancedStatus.Access.NOT_GRANTED,
        EnhancedStatus.Result.NOT_CHECKED, 0));
    assertFalse(activity.ui(R.id.shizukuGrantBtn).isEnabled());
    assertFalse(activity.ui(R.id.adbGrantBtn).isEnabled());
    assertEquals(c.getString(R.string.shizuku_connecting), ((TextView)activity.ui(R.id.shizukuGrantBtn)).getText().toString());
    // A completed/expired bind must restore a usable grant action.
    try { binding.setBoolean(null, false); } catch (IllegalAccessException e) { throw new AssertionError(e); }
    activity.renderEnhanced(new EnhancedStatus.Snapshot(EnhancedStatus.Access.NOT_GRANTED,
        EnhancedStatus.Result.NOT_CHECKED, 0));
    assertTrue(activity.ui(R.id.shizukuGrantBtn).isEnabled());
    assertTrue(activity.ui(R.id.adbGrantBtn).isEnabled());
    assertEquals(c.getString(R.string.shizuku_grant_title), ((TextView)activity.ui(R.id.shizukuGrantBtn)).getText().toString());
   });
  } finally {
   in.runOnMainSync(() -> {
    try {
     binding.setBoolean(null, before);
    } catch (IllegalAccessException e) { throw new AssertionError(e); }
    ShizukuBridge.endGrantSession();
   });
  }
 }
 @Test public void lostGrantHidesFormerConnectionEvidence() {
  in.runOnMainSync(() -> {
   String previousError = PushRuntime.monitorError;
   PushRuntime.monitorError = null;
   try {
    long now = android.os.SystemClock.elapsedRealtime();
    activity.renderEnhanced(new EnhancedStatus.Snapshot(EnhancedStatus.Access.READY,
        EnhancedStatus.Result.CONNECTED, 1234567890000L, now));
    activity.renderEnhanced(new EnhancedStatus.Snapshot(EnhancedStatus.Access.NOT_GRANTED,
        EnhancedStatus.Result.CONNECTED, 1234567890000L, now));
    assertEquals(c.getString(R.string.connection_unknown), ((TextView)activity.ui(R.id.statusHeadline)).getText().toString());
    TextView source = activity.ui(R.id.connectionSource);
    TextView evidence = activity.ui(R.id.evidenceText);
    assertEquals(View.VISIBLE, source.getVisibility());
    assertEquals(c.getString(R.string.connection_access_hint), source.getText().toString());
    assertEquals(View.GONE, evidence.getVisibility());
    assertFalse(evidence.getText().toString().contains(c.getString(R.string.gms_connected)));
   } finally {
    PushRuntime.monitorError = previousError;
   }
  });
 }
 @Test public void freshGmsConnectionLightsTileAndUpdatesDashboard() {
  in.runOnMainSync(() -> {
   long now=android.os.SystemClock.elapsedRealtime();
   EnhancedStatus.Snapshot state=new EnhancedStatus.Snapshot(EnhancedStatus.Access.READY,EnhancedStatus.Result.CONNECTED,System.currentTimeMillis(),now);
   android.service.quicksettings.Tile tile=emptyPlatformTile();
   GuardTileService.applyState(c,tile,state,now);
   assertEquals(android.service.quicksettings.Tile.STATE_ACTIVE,tile.getState());
   assertEquals(c.getString(R.string.tile_connected),tile.getLabel());
   activity.renderEnhanced(state);
   assertEquals(c.getString(R.string.gms_connected),((TextView)activity.ui(R.id.statusHeadline)).getText().toString());
  });
 }
 @Test public void explicitDisconnectAndUnknownHaveDifferentTileLabels() {
  in.runOnMainSync(() -> {
   long now=android.os.SystemClock.elapsedRealtime();
   android.service.quicksettings.Tile tile=emptyPlatformTile();
   GuardTileService.applyState(c,tile,new EnhancedStatus.Snapshot(EnhancedStatus.Access.READY,EnhancedStatus.Result.DISCONNECTED,42,now),now);
   assertEquals(android.service.quicksettings.Tile.STATE_INACTIVE,tile.getState());
   assertEquals(c.getString(R.string.tile_disconnected),tile.getLabel());
   GuardTileService.applyState(c,tile,new EnhancedStatus.Snapshot(EnhancedStatus.Access.READY,EnhancedStatus.Result.SYSTEM_RESTRICTED,42,now),now);
   assertEquals(c.getString(R.string.tile_unknown),tile.getLabel());
   assertNotEquals(c.getString(R.string.tile_disconnected),tile.getLabel());
  });
 }
 @Test public void staleUnknownAndLostGrantCannotLightTile() {
  in.runOnMainSync(() -> {
   long now=android.os.SystemClock.elapsedRealtime();
   android.service.quicksettings.Tile tile=emptyPlatformTile();
   EnhancedStatus.Snapshot[] invalid={
    new EnhancedStatus.Snapshot(EnhancedStatus.Access.READY,EnhancedStatus.Result.CONNECTED,42,now-15000),
    new EnhancedStatus.Snapshot(EnhancedStatus.Access.NOT_GRANTED,EnhancedStatus.Result.CONNECTED,42,now),
    new EnhancedStatus.Snapshot(EnhancedStatus.Access.READY,EnhancedStatus.Result.NO_DATA,42,now)};
   for(EnhancedStatus.Snapshot state:invalid) {
    GuardTileService.applyState(c,tile,state,now);
    assertNotEquals(android.service.quicksettings.Tile.STATE_ACTIVE,tile.getState());
    assertEquals(c.getString(R.string.tile_unknown),tile.getLabel());
    activity.renderEnhanced(state);
    assertEquals(c.getString(R.string.connection_unknown),((TextView)activity.ui(R.id.statusHeadline)).getText().toString());
   }
  });
 }
 @Test public void appPickerFiltersByQueryAndFcmAndSavesSelection() {
  List<FcmAppScanner.AppEntry> installed = FcmAppScanner.scanAll(c);
  assertFalse("Expected at least one installed app for picker test", installed.isEmpty());
  final String realPkg = installed.get(0).packageName;

  Instrumentation.ActivityMonitor monitor = in.addMonitor(ChooseAppsActivity.class.getName(), null, false);
  ChooseAppsActivity picker = null;
  try {
   in.runOnMainSync(() -> {
    activity.selectTab(R.id.nav_apps);
    DiagnosticPreferences.selected(c, Collections.emptySet());
    activity.renderApps();
    assertEquals(0, activity.appAdapter.getItemCount());
    assertNull(((BottomNavigationView)activity.ui(R.id.bottomNav)).getBadge(R.id.nav_apps));
    activity.ui(R.id.chooseAppsBtn).performClick();
   });
   Activity launched = in.waitForMonitorWithTimeout(monitor, 10000);
   assertTrue("Expected ChooseAppsActivity to open", launched instanceof ChooseAppsActivity);
   picker = (ChooseAppsActivity) launched;
   awaitPickerCatalog(picker);

   // Part 1: Deterministic filtering and mounted-row click on injected sample catalog.
   final ChooseAppsActivity firstPicker = picker;
   List<FcmAppScanner.AppEntry> sampleCatalog = Arrays.asList(
       new FcmAppScanner.AppEntry("com.example.disabled", "Example disabled", true),
       new FcmAppScanner.AppEntry("com.example.partial", "Example partial", true),
       new FcmAppScanner.AppEntry("com.example.unknown", "Example unknown", false),
       new FcmAppScanner.AppEntry("com.example.enabled", "Example enabled", true));

   in.runOnMainSync(() -> firstPicker.setCatalogForTest(sampleCatalog));
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = firstPicker.ui(R.id.pickerRecycler);
    com.google.android.material.chip.ChipGroup filters = firstPicker.ui(R.id.pickerFilterGroup);
    EditText search = firstPicker.ui(R.id.pickerSearchInput);
    View root = firstPicker.ui(R.id.chooseAppsRoot);
    assertTrue("Full-screen picker list should have non-zero height", recycler.getHeight() > 0);
    assertEquals("Full-screen picker list should span screen width", root.getWidth(), recycler.getWidth());

    AppPickerAdapter pickerAdapter = firstPicker.adapter;
    assertEquals(4, pickerAdapter.getItemCount());
    filters.check(R.id.filterFcmChip);
    assertEquals(3, pickerAdapter.getItemCount());
    search.setText("disabled");
    assertEquals(1, pickerAdapter.getItemCount());
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = firstPicker.ui(R.id.pickerRecycler);
    androidx.recyclerview.widget.RecyclerView.ViewHolder mounted = recycler.findViewHolderForAdapterPosition(0);
    assertNotNull("Expected mounted picker row", mounted);
    mounted.itemView.performClick();
    assertEquals(Collections.singleton("com.example.disabled"), DiagnosticPreferences.selected(c));
    firstPicker.finish();
   });
   picker = null;
   in.waitForIdleSync();
   awaitViewShown(activity, R.id.pageApps);
   awaitApps(activity);

   // Part 2: Real catalog end-to-end toggle, SELECTED_ONLY pinned undo across recreate, and home sync.
   Instrumentation.ActivityMonitor secondMonitor = in.addMonitor(ChooseAppsActivity.class.getName(), null, false);
   try {
    in.runOnMainSync(() -> {
     DiagnosticPreferences.selected(c, Collections.emptySet());
     activity.renderApps();
     assertEquals(0, activity.appAdapter.getItemCount());
     activity.ui(R.id.chooseAppsBtn).performClick();
    });
    Activity realLaunched = in.waitForMonitorWithTimeout(secondMonitor, 10000);
    assertTrue("Expected ChooseAppsActivity to reopen", realLaunched instanceof ChooseAppsActivity);
    picker = (ChooseAppsActivity) realLaunched;
   } finally {
    in.removeMonitor(secondMonitor);
   }
   awaitPickerCatalog(picker);

   final ChooseAppsActivity livePicker = picker;
   in.runOnMainSync(() -> {
    EditText search = livePicker.ui(R.id.pickerSearchInput);
    search.setText(realPkg);
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = livePicker.ui(R.id.pickerRecycler);
    View mountedRow = recycler.findViewWithTag("picker:" + realPkg);
    assertNotNull("Expected mounted row for real installed app", mountedRow);
    mountedRow.performClick();
    assertEquals(Collections.singleton(realPkg), DiagnosticPreferences.selected(c));

    com.google.android.material.chip.ChipGroup filters = livePicker.ui(R.id.pickerFilterGroup);
    filters.check(R.id.filterSelectedChip);
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = livePicker.ui(R.id.pickerRecycler);
    assertEquals(1, livePicker.adapter.getItemCount());
    androidx.recyclerview.widget.RecyclerView.ViewHolder mounted = recycler.findViewHolderForAdapterPosition(0);
    assertNotNull(mounted);
    // Uncheck the sole watched app: persisted immediately, yet row stays pinned for instant undo.
    mounted.itemView.performClick();
    assertTrue(DiagnosticPreferences.selected(c).isEmpty());
    assertEquals(1, livePicker.adapter.getItemCount());
   });

   Instrumentation.ActivityMonitor recreateMonitor = in.addMonitor(ChooseAppsActivity.class.getName(), null, false);
   try {
    in.runOnMainSync(livePicker::recreate);
    Activity recreated = in.waitForMonitorWithTimeout(recreateMonitor, 10000);
    assertTrue("Recreated ChooseAppsActivity did not resume", recreated instanceof ChooseAppsActivity);
    assertNotSame(livePicker, recreated);
    picker = (ChooseAppsActivity) recreated;
    awaitPickerCatalog(picker);
   } finally {
    in.removeMonitor(recreateMonitor);
   }

   final ChooseAppsActivity restoredPicker = picker;
   in.runOnMainSync(() -> {
    com.google.android.material.chip.ChipGroup filters = restoredPicker.ui(R.id.pickerFilterGroup);
    EditText search = restoredPicker.ui(R.id.pickerSearchInput);
    assertEquals(R.id.filterSelectedChip, filters.getCheckedChipId());
    assertEquals(realPkg, search.getText().toString());
    assertEquals("Unchecked pinned row should survive recreation", 1, restoredPicker.adapter.getItemCount());

    androidx.recyclerview.widget.RecyclerView recycler = restoredPicker.ui(R.id.pickerRecycler);
    androidx.recyclerview.widget.RecyclerView.ViewHolder mounted = recycler.findViewHolderForAdapterPosition(0);
    assertNotNull(mounted);
    mounted.itemView.performClick();
    assertEquals(Collections.singleton(realPkg), DiagnosticPreferences.selected(c));

    com.google.android.material.appbar.MaterialToolbar toolbar = restoredPicker.ui(R.id.pickerToolbar);
    ArrayList<View> navButtons = new ArrayList<>();
    toolbar.findViewsWithText(navButtons,
        c.getString(R.string.about_navigate_up),
        View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
    assertFalse("Toolbar navigation button must exist", navButtons.isEmpty());
    navButtons.get(0).performClick();
    assertTrue("Toolbar back should finish ChooseAppsActivity", restoredPicker.isFinishing());
   });
   picker = null;
   in.waitForIdleSync();
   awaitViewShown(activity, R.id.pageApps);
   awaitApps(activity);

   // Assert MainActivity synced the watched list and summary naturally on resume without test overrides.
   in.runOnMainSync(() -> {
    assertEquals(Collections.singleton(realPkg), DiagnosticPreferences.selected(c));
    assertEquals(1, activity.appAdapter.getItemCount());
    assertEquals(realPkg, activity.appAdapter.row(0).app.packageName);
    String expectedSummary = activity.appAdapter.row(0).needsAttention()
        ? c.getString(R.string.watched_summary_join,
            c.getString(R.string.watched_count_label, 1),
            c.getString(R.string.watched_attention_one))
        : c.getString(R.string.watched_summary_no_issues, 1);
    assertEquals(expectedSummary,
        ((TextView) activity.ui(R.id.appsSummaryBody)).getText().toString());
   });
  } finally {
   in.removeMonitor(monitor);
   if (picker != null) {
    final ChooseAppsActivity toClose = picker;
    in.runOnMainSync(() -> {
     if (!toClose.isFinishing() && !toClose.isDestroyed()) toClose.finish();
    });
    in.waitForIdleSync();
   }
  }
 }

 static void awaitPickerCatalog(ChooseAppsActivity picker) {
  Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
  final boolean[] state = {false, false};
  long deadline = android.os.SystemClock.elapsedRealtime() + 20_000L;
  while (android.os.SystemClock.elapsedRealtime() < deadline) {
   instrumentation.runOnMainSync(() -> {
    state[0] = picker.isCatalogLoaded();
    state[1] = picker.isFinishing() || picker.isDestroyed();
   });
   if (state[1]) {
    throw new AssertionError("ChooseAppsActivity finished before loading catalog");
   }
   if (state[0]) {
    instrumentation.waitForIdleSync();
    return;
   }
   android.os.SystemClock.sleep(50);
  }
  throw new AssertionError("ChooseAppsActivity did not finish loading catalog");
 }
 static void awaitViewShown(Activity target, int viewId) {
  Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
  final boolean[] state = {false, false};
  long deadline = android.os.SystemClock.elapsedRealtime() + 10_000L;
  while (android.os.SystemClock.elapsedRealtime() < deadline) {
   instrumentation.runOnMainSync(() -> {
    state[1] = target.isFinishing() || target.isDestroyed();
    if (state[1]) {
     state[0] = false;
     return;
    }
    boolean resumed = !(target instanceof androidx.lifecycle.LifecycleOwner)
        || ((androidx.lifecycle.LifecycleOwner) target).getLifecycle().getCurrentState()
            .isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED);
    View view = target.findViewById(viewId);
    state[0] = resumed && target.hasWindowFocus()
        && view != null && view.isShown() && view.getWidth() > 0 && view.getHeight() > 0;
   });
   if (state[1]) {
    throw new AssertionError(target.getClass().getSimpleName() + " finished before view became shown");
   }
   if (state[0]) {
    instrumentation.waitForIdleSync();
    return;
   }
   android.os.SystemClock.sleep(50);
  }
  throw new AssertionError("View did not become shown and focused in " + target.getClass().getSimpleName());
 }
 @Test public void appDetailsSheetTogglesWatchedSelection() {
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_apps);
   showExamples(activity);
   assertEquals(4, activity.appAdapter.getItemCount());
   BottomNavigationView nav = activity.ui(R.id.bottomNav);
   BadgeDrawable initialBadge = nav.getBadge(R.id.nav_apps);
   assertNotNull(initialBadge);
   assertTrue(initialBadge.isVisible());
   assertFalse(initialBadge.hasNumber());
   assertEquals(c.getString(R.string.watched_attention_count, 2), String.valueOf(initialBadge.getContentDescription()));
   activity.showApp(activity.appAdapter.row(0));
   assertNotNull(activity.activeAppSheet);
   assertTrue(activity.activeAppSheet.isShowing());
   TextView watchBtn = activity.activeAppSheet.findViewById(R.id.detailWatchBtn);
   assertEquals(c.getString(R.string.unwatch_this_app), watchBtn.getText().toString());
   watchBtn.performClick();
   assertFalse(DiagnosticPreferences.selected(c).contains("com.example.disabled"));
   assertEquals(c.getString(R.string.watch_this_app), watchBtn.getText().toString());
   assertEquals(3, activity.appAdapter.getItemCount());
   BadgeDrawable oneBadge = nav.getBadge(R.id.nav_apps);
   assertNotNull(oneBadge);
   assertTrue(oneBadge.isVisible());
   assertFalse(oneBadge.hasNumber());
   assertEquals(c.getString(R.string.watched_attention_one), String.valueOf(oneBadge.getContentDescription()));
   watchBtn.performClick();
   assertTrue(DiagnosticPreferences.selected(c).contains("com.example.disabled"));
   assertEquals(4, activity.appAdapter.getItemCount());
   BadgeDrawable restoredBadge = nav.getBadge(R.id.nav_apps);
   assertNotNull(restoredBadge);
   assertTrue(restoredBadge.isVisible());
   assertFalse(restoredBadge.hasNumber());
   assertEquals(c.getString(R.string.watched_attention_count, 2), String.valueOf(restoredBadge.getContentDescription()));
   activity.activeAppSheet.dismiss();
  });
 }
 @Test public void bottomNavigationSwitchesPagesAndSummaryCardRoutesAndUpdatesBadge() {
  Instrumentation.ActivityMonitor pickerMonitor = in.addMonitor(ChooseAppsActivity.class.getName(), null, false);
  ChooseAppsActivity openedPicker = null;
  try {
   in.runOnMainSync(() -> {
    BottomNavigationView nav = activity.ui(R.id.bottomNav);
    assertEquals(R.id.nav_connection, activity.currentTab());
    assertTrue(activity.ui(R.id.connectionScroll).isShown());
    assertNull(activity.ui(R.id.pageApps));
    assertNull(activity.ui(R.id.settingsScroll));
    assertNull(nav.getBadge(R.id.nav_apps));
    activity.ui(R.id.appsSummaryCard).performClick();
   });
   Activity launched = in.waitForMonitorWithTimeout(pickerMonitor, 10000);
   assertTrue("Expected empty watched summary card to open ChooseAppsActivity",
       launched instanceof ChooseAppsActivity);
   openedPicker = (ChooseAppsActivity) launched;
   in.waitForIdleSync();
   final ChooseAppsActivity toFinish = openedPicker;
   in.runOnMainSync(toFinish::finish);
   openedPicker = null;
   in.waitForIdleSync();
   awaitViewShown(activity, R.id.connectionScroll);
   awaitApps(activity);

   in.runOnMainSync(() -> {
    BottomNavigationView nav = activity.ui(R.id.bottomNav);
    showExamples(activity);
    BadgeDrawable badge = nav.getBadge(R.id.nav_apps);
    assertNotNull(badge);
    assertTrue(badge.isVisible());
    assertFalse(badge.hasNumber());
    TextView summaryBody = activity.ui(R.id.appsSummaryBody);
    String expectedAttention = c.getString(R.string.watched_attention_count, 2);
    assertEquals(expectedAttention, String.valueOf(badge.getContentDescription()));
    String expectedSummary = c.getString(R.string.watched_summary_join,
        c.getString(R.string.watched_count_label, 4), expectedAttention);
    assertEquals(expectedSummary, summaryBody.getText().toString());
    assertTrue(summaryBody.getText() instanceof android.text.Spanned);
    android.text.Spanned spanned = (android.text.Spanned) summaryBody.getText();
    android.text.style.ForegroundColorSpan[] spans = spanned.getSpans(
        0, spanned.length(), android.text.style.ForegroundColorSpan.class);
    assertEquals(1, spans.length);
    assertEquals(com.google.android.material.color.MaterialColors.getColor(
        summaryBody, androidx.appcompat.R.attr.colorError), spans[0].getForegroundColor());

    activity.ui(R.id.appsSummaryCard).performClick();
    assertEquals(R.id.nav_apps, activity.currentTab());
    assertTrue(activity.ui(R.id.pageApps).isShown());
    assertFalse(activity.ui(R.id.connectionScroll).isShown());

    nav.setSelectedItemId(R.id.nav_settings);
    assertEquals(R.id.nav_settings, activity.currentTab());
    assertTrue(activity.ui(R.id.settingsScroll).isShown());
    assertFalse(activity.ui(R.id.pageApps).isShown());

    DiagnosticPreferences.selected(c, Collections.emptySet());
    activity.renderApps();
    assertNull(nav.getBadge(R.id.nav_apps));
    assertEquals(c.getString(R.string.no_chosen), summaryBody.getText().toString());
    if (summaryBody.getText() instanceof android.text.Spanned) {
     assertEquals(0, ((android.text.Spanned) summaryBody.getText()).getSpans(
         0, summaryBody.getText().length(), android.text.style.ForegroundColorSpan.class).length);
    }
   });
  } finally {
   in.removeMonitor(pickerMonitor);
   if (openedPicker != null) {
    final ChooseAppsActivity lingering = openedPicker;
    in.runOnMainSync(() -> {
     if (!lingering.isFinishing() && !lingering.isDestroyed()) lingering.finish();
    });
    in.waitForIdleSync();
   }
  }
 }
 @Test public void oneTimeShizukuSetupCleansUpWhenPermissionRequestIsDismissed() throws Exception {
  Field requesting = ShizukuBridge.class.getDeclaredField("requestingPermission");
  Field awaiting = MainActivity.class.getDeclaredField("awaitingShizukuConsent");
  requesting.setAccessible(true); awaiting.setAccessible(true);
  try {
   in.runOnMainSync(() -> {
    try {
     activity.selectTab(R.id.nav_settings);
     ShizukuBridge.beginGrantSession();
     awaiting.setBoolean(activity, true);
     requesting.setBoolean(null, true);
     activity.renderEnhanced(new EnhancedStatus.Snapshot(
         EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0));
     assertFalse(activity.ui(R.id.shizukuGrantBtn).isEnabled());
     assertFalse(activity.ui(R.id.adbGrantBtn).isEnabled());
     assertEquals(c.getString(R.string.shizuku_connecting),
         ((TextView) activity.ui(R.id.shizukuGrantBtn)).getText().toString());
     ShizukuBridge.clearStalePermissionRequest();
     activity.renderConnection();
     assertFalse(ShizukuBridge.isRequestingPermission());
     assertFalse(ShizukuBridge.isGrantSessionActive());
     assertTrue(activity.ui(R.id.shizukuGrantBtn).isEnabled());
     assertTrue(activity.ui(R.id.adbGrantBtn).isEnabled());
     assertEquals(c.getString(R.string.shizuku_grant_title),
         ((TextView) activity.ui(R.id.shizukuGrantBtn)).getText().toString());
    } catch (IllegalAccessException e) { throw new AssertionError(e); }
   });
  } finally {
   in.runOnMainSync(() -> {
    try {
     requesting.setBoolean(null, false);
     awaiting.setBoolean(activity, false);
    } catch (IllegalAccessException e) { throw new AssertionError(e); }
    ShizukuBridge.endGrantSession();
   });
  }
 }
 @Test public void tileSubtitlesDistinguishShizukuAndRefreshStates() {
  in.runOnMainSync(() -> {
   long now = android.os.SystemClock.elapsedRealtime();
   android.service.quicksettings.Tile tile = emptyPlatformTile();
   GuardTileService.applyState(c, tile, new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0), now);
   assertEquals(c.getString(R.string.tile_requires_access), tile.getSubtitle().toString());
   GuardTileService.applyState(c, tile, new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.CHECKING, 0, now), now);
   assertEquals(c.getString(R.string.checking), tile.getSubtitle().toString());
   GuardTileService.applyState(c, tile, new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.NO_DATA, 42, now), now);
   assertEquals(c.getString(R.string.tile_unknown_note), tile.getSubtitle().toString());
   GuardTileService.applyState(c, tile, new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, 42, now), now);
   assertEquals(c.getString(R.string.tile_recent_check), tile.getSubtitle().toString());
   assertEquals(c.getString(R.string.gms_connected), tile.getStateDescription().toString());
   GuardTileService.applyState(c, tile, new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, 42, now - 15000), now);
   assertEquals(c.getString(R.string.tile_stale), tile.getSubtitle().toString());
  });
 }

 @Test public void tileSurfacesHyperOsUnlistedAlertOnlyOnLiveVerdictsWithoutBreakingCoreLabels() {
  Boolean originalHyperOs = GmsFreezeGuard.hyperOsOverrideForTest;
  Boolean originalGmsAvail = GmsFreezeGuard.gmsAvailableOverrideForTest;
  Boolean originalGmsListed = GmsFreezeGuard.gmsListedOverrideForTest;
  try {
   in.runOnMainSync(() -> {
    long now = android.os.SystemClock.elapsedRealtime();
    android.service.quicksettings.Tile tile = emptyPlatformTile();
    GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
    GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.FALSE;

    // 1. Live CONNECTED verdict on unlisted HyperOS keeps active state + FCM · Connected label,
    //    and surfaces tile_gms_unlisted in subtitle and accessibility descriptions.
    EnhancedStatus.Snapshot connected = new EnhancedStatus.Snapshot(
            EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, 42, now);
    GuardTileService.applyState(c, tile, connected, now);
    assertEquals(android.service.quicksettings.Tile.STATE_ACTIVE, tile.getState());
    assertEquals(c.getString(R.string.tile_connected), tile.getLabel().toString());
    assertEquals(c.getString(R.string.tile_gms_unlisted), tile.getSubtitle().toString());
    String expectedConnectedDesc = c.getString(R.string.watched_summary_join,
            c.getString(R.string.gms_connected), c.getString(R.string.tile_gms_unlisted));
    assertEquals(expectedConnectedDesc, tile.getContentDescription().toString());
    assertEquals(expectedConnectedDesc, tile.getStateDescription().toString());

    // 2. Live DISCONNECTED verdict also surfaces tile_gms_unlisted without changing label/state.
    EnhancedStatus.Snapshot disconnected = new EnhancedStatus.Snapshot(
            EnhancedStatus.Access.READY, EnhancedStatus.Result.DISCONNECTED, 42, now);
    GuardTileService.applyState(c, tile, disconnected, now);
    assertEquals(android.service.quicksettings.Tile.STATE_INACTIVE, tile.getState());
    assertEquals(c.getString(R.string.tile_disconnected), tile.getLabel().toString());
    assertEquals(c.getString(R.string.tile_gms_unlisted), tile.getSubtitle().toString());

    // 3. Non-verdict states never mask grant/checking/stale/unknown guidance.
    GuardTileService.applyState(c, tile, new EnhancedStatus.Snapshot(
            EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0), now);
    assertEquals(c.getString(R.string.tile_requires_access), tile.getSubtitle().toString());
    GuardTileService.applyState(c, tile, new EnhancedStatus.Snapshot(
            EnhancedStatus.Access.READY, EnhancedStatus.Result.CHECKING, 0, now), now);
    assertEquals(c.getString(R.string.checking), tile.getSubtitle().toString());
    GuardTileService.applyState(c, tile, new EnhancedStatus.Snapshot(
            EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, 42, now - 15_000), now);
    assertEquals(c.getString(R.string.tile_stale), tile.getSubtitle().toString());
    GuardTileService.applyState(c, tile, new EnhancedStatus.Snapshot(
            EnhancedStatus.Access.READY, EnhancedStatus.Result.NO_DATA, 42, now), now);
    assertEquals(c.getString(R.string.tile_unknown_note), tile.getSubtitle().toString());

    // 4. Restoring Play services to the list (or running on non-HyperOS) restores default subtitle & description.
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.TRUE;
    GuardTileService.applyState(c, tile, connected, now);
    assertEquals(c.getString(R.string.tile_recent_check), tile.getSubtitle().toString());
    assertEquals(c.getString(R.string.gms_connected), tile.getContentDescription().toString());

    GmsFreezeGuard.hyperOsOverrideForTest = Boolean.FALSE;
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.FALSE;
    GuardTileService.applyState(c, tile, connected, now);
    assertEquals(c.getString(R.string.tile_recent_check), tile.getSubtitle().toString());
    assertEquals(c.getString(R.string.gms_connected), tile.getContentDescription().toString());
   });
  } finally {
   GmsFreezeGuard.hyperOsOverrideForTest = originalHyperOs;
   GmsFreezeGuard.gmsAvailableOverrideForTest = originalGmsAvail;
   GmsFreezeGuard.gmsListedOverrideForTest = originalGmsListed;
  }
 }
 @Test public void unrestrictedBatteryListExclusionStaysNeutralAcrossListSummaryBadgeAndSorting() {
  in.runOnMainSync(() -> {
   try {
    Field rowsField = MainActivity.class.getDeclaredField("rows");
    rowsField.setAccessible(true);
    Field showAllField = MainActivity.class.getDeclaredField("showAll");
    showAllField.setAccessible(true);
    Field appsLoadedField = MainActivity.class.getDeclaredField("appsLoaded");
    appsLoadedField.setAccessible(true);

    FcmAppScanner.AppEntry mailApp = new FcmAppScanner.AppEntry("com.example.mail", "Mail", true);
    FcmAppScanner.AppEntry proxyApp = new FcmAppScanner.AppEntry("com.example.proxy", "Proxy", false);
    FcmAppScanner.AppEntry extraApp = new FcmAppScanner.AppEntry("com.example.extra", "Extra", true);
    AppDiagnostics mailRow = new AppDiagnostics(
        mailApp, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
        Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
    AppDiagnostics proxyRow = new AppDiagnostics(
        proxyApp, AutostartStatusReader.Status.UNKNOWN, Boolean.FALSE,
        Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
    AppDiagnostics extraRow = new AppDiagnostics(
        extraApp, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
        Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);

    Set<String> watched = new HashSet<>(Arrays.asList(mailApp.packageName, proxyApp.packageName));
    DiagnosticPreferences.selected(c, watched);
    appsLoadedField.setBoolean(activity, true);
    showAllField.setBoolean(activity, false);
    rowsField.set(activity, Arrays.asList(mailRow, proxyRow, extraRow));
    activity.selectTab(R.id.nav_apps);
    activity.renderApps();

    BottomNavigationView nav = activity.ui(R.id.bottomNav);
    assertNull("Unlisted apps alone must not show bottom-nav attention badge", nav.getBadge(R.id.nav_apps));
    TextView summaryBody = activity.ui(R.id.appsSummaryBody);
    assertEquals(c.getString(R.string.watched_summary_no_issues, 2), summaryBody.getText().toString());
    if (summaryBody.getText() instanceof android.text.Spanned spanned) {
     assertEquals(0, spanned.getSpans(0, spanned.length(), android.text.style.ForegroundColorSpan.class).length);
    }

    AppListAdapter adapter = activity.appAdapter;
    assertEquals(2, adapter.getItemCount());
    AppListAdapter.Holder holder = adapter.createViewHolder(activity.ui(R.id.scroll), 0);
    int onSurface = com.google.android.material.color.MaterialColors.getColor(
        holder.title, com.google.android.material.R.attr.colorOnSurface);
    int onVariant = com.google.android.material.color.MaterialColors.getColor(
        holder.list, com.google.android.material.R.attr.colorOnSurfaceVariant);
    int errorColor = com.google.android.material.color.MaterialColors.getColor(
        holder.list, androidx.appcompat.R.attr.colorError);

    // proxyRow (UNKNOWN -> bucket 3) sorts before mailRow (ENABLED -> bucket 4); neither is red.
    adapter.bindViewHolder(holder, 0);
    assertEquals("app:com.example.proxy", holder.itemView.getTag());
    assertEquals(onSurface, holder.title.getCurrentTextColor());
    assertEquals(onVariant, holder.list.getCurrentTextColor());
    assertNotEquals(errorColor, holder.list.getCurrentTextColor());
    assertEquals(c.getString(R.string.list_label, c.getString(R.string.not_listed)), holder.list.getText().toString());
    assertEquals(View.VISIBLE, holder.badge.getVisibility());
    assertEquals(c.getString(R.string.badge_watched), holder.badge.getText().toString());

    adapter.bindViewHolder(holder, 1);
    assertEquals("app:com.example.mail", holder.itemView.getTag());
    assertEquals(onSurface, holder.title.getCurrentTextColor());
    assertEquals(onVariant, holder.list.getCurrentTextColor());
    assertEquals(View.VISIBLE, holder.badge.getVisibility());
    assertEquals(c.getString(R.string.badge_watched), holder.badge.getText().toString());

    // In showAll mode, watched neutral rows precede unwatched rows, and unwatched inSystemList=false hides the badge.
    showAllField.setBoolean(activity, true);
    activity.renderApps();
    assertEquals(3, adapter.getItemCount());
    assertEquals("com.example.proxy", adapter.row(0).app.packageName);
    assertEquals("com.example.mail", adapter.row(1).app.packageName);
    adapter.bindViewHolder(holder, 2);
    assertEquals("app:com.example.extra", holder.itemView.getTag());
    assertEquals(View.GONE, holder.badge.getVisibility());
    assertEquals(onVariant, holder.list.getCurrentTextColor());

    // DiffUtil refreshes when ONLY inSystemList flips FALSE -> TRUE (keeping ignoresDoze unchanged).
    showAllField.setBoolean(activity, false);
    activity.renderApps();
    List<int[]> changedRanges = new ArrayList<>();
    androidx.recyclerview.widget.RecyclerView.AdapterDataObserver observer =
        new androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
         @Override public void onItemRangeChanged(int positionStart, int itemCount, Object payload) {
          changedRanges.add(new int[] { positionStart, itemCount });
         }
         @Override public void onItemRangeChanged(int positionStart, int itemCount) {
          changedRanges.add(new int[] { positionStart, itemCount });
         }
        };
    adapter.registerAdapterDataObserver(observer);
    try {
     AppDiagnostics mailListed = new AppDiagnostics(
         mailApp, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
         Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
     rowsField.set(activity, Arrays.asList(mailListed, proxyRow, extraRow));
     activity.renderApps();
    } finally {
     adapter.unregisterAdapterDataObserver(observer);
    }
    assertEquals("DiffUtil must dispatch exactly one change for the Mail row", 1, changedRanges.size());
    assertEquals("Changed position must be Mail row index", 1, changedRanges.get(0)[0]);
    assertEquals("Changed item count must be 1", 1, changedRanges.get(0)[1]);
    adapter.bindViewHolder(holder, 1);
    assertEquals("app:com.example.mail", holder.itemView.getTag());
    assertEquals(c.getString(R.string.list_label, c.getString(R.string.listed)), holder.list.getText().toString());

    // Mixing real attention items counts only real issues and preserves strict priority sorting.
    FcmAppScanner.AppEntry disabledApp = new FcmAppScanner.AppEntry("com.example.zdisabled", "Z Disabled", true);
    FcmAppScanner.AppEntry partialApp = new FcmAppScanner.AppEntry("com.example.zpartial", "Z Partial", true);
    FcmAppScanner.AppEntry deniedApp = new FcmAppScanner.AppEntry("com.example.adenied", "A Denied", true);
    FcmAppScanner.AppEntry stoppedApp = new FcmAppScanner.AppEntry("com.example.bstopped", "B Stopped", true);
    AppDiagnostics disabledRow = new AppDiagnostics(
        disabledApp, AutostartStatusReader.Status.DISABLED, Boolean.TRUE,
        Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, false);
    AppDiagnostics partialRow = new AppDiagnostics(
        partialApp, AutostartStatusReader.Status.PARTIAL, Boolean.TRUE,
        Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, false);
    AppDiagnostics deniedRow = new AppDiagnostics(
        deniedApp, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
        Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, false);
    AppDiagnostics stoppedRow = new AppDiagnostics(
        stoppedApp, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
        Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, false);

    Set<String> mixedWatched = new HashSet<>(Arrays.asList(
        mailApp.packageName, proxyApp.packageName,
        disabledApp.packageName, partialApp.packageName,
        deniedApp.packageName, stoppedApp.packageName));
    DiagnosticPreferences.selected(c, mixedWatched);
    rowsField.set(activity, Arrays.asList(mailRow, stoppedRow, proxyRow, deniedRow, partialRow, disabledRow));
    activity.renderApps();

    assertEquals(6, adapter.getItemCount());
    assertEquals("com.example.bstopped", adapter.row(0).app.packageName);
    assertEquals("com.example.adenied", adapter.row(1).app.packageName);
    assertEquals("com.example.zdisabled", adapter.row(2).app.packageName);
    assertEquals("com.example.zpartial", adapter.row(3).app.packageName);
    assertEquals("com.example.proxy", adapter.row(4).app.packageName);
    assertEquals("com.example.mail", adapter.row(5).app.packageName);
    BadgeDrawable mixedBadge = nav.getBadge(R.id.nav_apps);
    assertNotNull(mixedBadge);
    assertTrue(mixedBadge.isVisible());
    assertFalse(mixedBadge.hasNumber());
    assertEquals(c.getString(R.string.watched_attention_count, 4), String.valueOf(mixedBadge.getContentDescription()));
   } catch (Exception e) { throw new AssertionError(e); }
  });
 }
 @Test public void recentsLockStateDisplaysNeutrallyWithoutAffectingAttentionOrOrder() {
  in.runOnMainSync(() -> {
   try {
    activity.selectTab(R.id.nav_apps);
    FcmAppScanner.AppEntry alpha = new FcmAppScanner.AppEntry("com.example.alpha", "Alpha", true);
    FcmAppScanner.AppEntry beta = new FcmAppScanner.AppEntry("com.example.beta", "Beta", true);
    FcmAppScanner.AppEntry gamma = new FcmAppScanner.AppEntry("com.example.gamma", "Gamma", true);
    Set<String> whitelist = new HashSet<>(Arrays.asList(alpha.packageName, beta.packageName, gamma.packageName));
    AppDiagnostics lockedRow = healthyRow(activity, alpha, whitelist, Collections.singleton(alpha.packageName));
    AppDiagnostics unlockedRow = healthyRow(activity, beta, whitelist, Collections.emptySet());
    AppDiagnostics unknownRow = healthyRow(activity, gamma, whitelist, null);
    assertEquals(Boolean.TRUE, lockedRow.lockedInRecents);
    assertEquals(Boolean.FALSE, unlockedRow.lockedInRecents);
    assertNull(unknownRow.lockedInRecents);
    assertFalse(lockedRow.needsAttention());
    assertFalse(unlockedRow.needsAttention());
    assertFalse(unknownRow.needsAttention());

    DiagnosticPreferences.selected(c, whitelist);
    List<AppDiagnostics> input = Arrays.asList(unknownRow, unlockedRow, lockedRow);
    Field rowsField = MainActivity.class.getDeclaredField("rows");
    rowsField.setAccessible(true);
    rowsField.set(activity, input);
    activity.renderApps();

    BottomNavigationView nav = activity.ui(R.id.bottomNav);
    assertNull(nav.getBadge(R.id.nav_apps));
    AppListAdapter adapter = activity.appAdapter;
    assertEquals(3, adapter.getItemCount());
    AppListAdapter.Holder holder = adapter.createViewHolder(activity.ui(R.id.scroll), 0);
    int onSurface = com.google.android.material.color.MaterialColors.getColor(
        holder.title, com.google.android.material.R.attr.colorOnSurface);
    int onVariant = com.google.android.material.color.MaterialColors.getColor(
        holder.locked, com.google.android.material.R.attr.colorOnSurfaceVariant);

    adapter.bindViewHolder(holder, 0);
    assertEquals("app:com.example.alpha", holder.itemView.getTag());
    assertEquals(c.getString(R.string.recents_lock_label, c.getString(R.string.recents_locked)),
        holder.locked.getText().toString());
    assertEquals(onVariant, holder.locked.getCurrentTextColor());
    assertEquals(onSurface, holder.title.getCurrentTextColor());

    adapter.bindViewHolder(holder, 1);
    assertEquals("app:com.example.beta", holder.itemView.getTag());
    assertEquals(c.getString(R.string.recents_lock_label, c.getString(R.string.recents_not_locked)),
        holder.locked.getText().toString());
    assertEquals(onVariant, holder.locked.getCurrentTextColor());
    assertEquals(onSurface, holder.title.getCurrentTextColor());

    adapter.bindViewHolder(holder, 2);
    assertEquals("app:com.example.gamma", holder.itemView.getTag());
    assertEquals(c.getString(R.string.recents_lock_label, c.getString(R.string.unknown_state)),
        holder.locked.getText().toString());
    assertEquals(onVariant, holder.locked.getCurrentTextColor());
    assertEquals(onSurface, holder.title.getCurrentTextColor());
   } catch (Exception e) { throw new AssertionError(e); }
  });
 }
 @Test public void openAppDetailsSheetUpdatesRecentsLockLiveAndShowsFallbackHelpDialog() {
  in.runOnMainSync(() -> {
   try {
    activity.selectTab(R.id.nav_apps);
    FcmAppScanner.AppEntry app = new FcmAppScanner.AppEntry("com.example.live", "Live App", true);
    Set<String> whitelist = Collections.singleton(app.packageName);
    AppDiagnostics initial = healthyRow(activity, app, whitelist, Collections.emptySet());
    DiagnosticPreferences.selected(c, whitelist);
    Field appsField = MainActivity.class.getDeclaredField("apps");
    appsField.setAccessible(true);
    appsField.set(activity, Collections.singletonList(app));
    Field rowsField = MainActivity.class.getDeclaredField("rows");
    rowsField.setAccessible(true);
    rowsField.set(activity, Collections.singletonList(initial));
    activity.renderApps();

    activity.showApp(activity.appAdapter.row(0));
    assertNotNull(activity.activeAppSheet);
    assertTrue(activity.activeAppSheet.isShowing());
    TextView detailLocked = activity.activeAppSheet.findViewById(R.id.detailLocked);
    assertEquals(c.getString(R.string.recents_lock_label, c.getString(R.string.recents_not_locked)),
        detailLocked.getText().toString());
    assertEquals(com.google.android.material.color.MaterialColors.getColor(
        detailLocked, com.google.android.material.R.attr.colorOnSurface), detailLocked.getCurrentTextColor());

    AppDiagnostics updated = healthyRow(activity, app, whitelist, Collections.singleton(app.packageName));
    rowsField.set(activity, Collections.singletonList(updated));
    activity.renderApps();
    assertTrue(activity.activeAppSheet.isShowing());
    assertEquals(c.getString(R.string.recents_lock_label, c.getString(R.string.recents_locked)),
        detailLocked.getText().toString());

    activity.activeAppSheet.findViewById(R.id.detailLockHelpBtn).performClick();
    assertNotNull(activity.activeLockHelpDialog);
    assertTrue(activity.activeLockHelpDialog.isShowing());
    TextView message = activity.activeLockHelpDialog.findViewById(android.R.id.message);
    assertNotNull(message);
    assertEquals(c.getString(R.string.lock_help), message.getText().toString());
    activity.activeLockHelpDialog.dismiss();
    activity.activeAppSheet.dismiss();
   } catch (Exception e) { throw new AssertionError(e); }
  });
 }
 @Test public void uiHierarchyUsesConsistentButtonsAndOmitsRemovedClutterEntries() {
  in.runOnMainSync(() -> {
   try {
    String pkg = c.getPackageName();
    assertEquals(0, c.getResources().getIdentifier("networkSettingsBtn", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("checkBtn", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("networkCheckingText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("directGrantBtn", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("detailListNote", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("detailBackgroundNote", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("advancedToggle", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("advancedContent", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("shizukuAdvancedContent", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("enhancedSwitch", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("helperText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("permissionBtn", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("runtimeInfoText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("currentValueText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("observeSwitch", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("gmsListText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("gmsProcListText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("gmsListHint", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("deepDozeDivider", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("deepDozeHint", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("networkActionsRow", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("networkText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("systemPolicyCard", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("autoSyncText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("systemPolicyDivider", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("gmsDozeText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("gmsFreezerText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("deepDozeText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("appsSummaryAttention", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("appsSummaryActionText", "id", pkg));
    assertEquals(0, c.getResources().getIdentifier("settings_title", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("check_now", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("observe_events", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("appearance_title_v3", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("helper_evidence", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("direct_evidence", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("last_check", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("network_label", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_present", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_missing", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("system_policy_title", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("auto_sync_label", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("fcm_stability_24h", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("fcm_stability_24h_error", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("view_watched_apps", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("watched_health_counts", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_doze_label", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_list_label", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_proc_whitelist_label", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_proc_main_included", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_proc_legacy_only", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_freezer_none", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_freezer_count", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_freezer_count_max", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_list_stock_hint", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_proc_legacy_hint", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("gms_freezer_active_hint", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("deep_doze_standard", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("deep_doze_shortened", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("deep_doze_shortened_hint", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("env_action_open_apps_tab", "string", pkg));
    assertEquals(0, c.getResources().getIdentifier("doze_normal_priority_hint", "string", pkg));

    LinearLayout cardsContainer = activity.ui(R.id.connectionCardsContainer);
    assertEquals(3, cardsContainer.getChildCount());
    assertSame(activity.ui(R.id.connectionHeroCard), cardsContainer.getChildAt(0));
    assertSame(activity.ui(R.id.environmentCard), cardsContainer.getChildAt(1));
    assertSame(activity.ui(R.id.appsSummaryCard), cardsContainer.getChildAt(2));

    TextView source = activity.ui(R.id.connectionSource);
    assertEquals(View.VISIBLE, source.getVisibility());
    assertEquals(c.getString(R.string.connection_access_hint), source.getText().toString());
    View refreshBtn = activity.ui(R.id.toolbarRefreshBtn);
    int expectedTouchPx = Math.round(48f * activity.getResources().getDisplayMetrics().density);
    assertEquals(View.VISIBLE, refreshBtn.getVisibility());
    assertEquals(expectedTouchPx, refreshBtn.getWidth());
    assertEquals(expectedTouchPx, refreshBtn.getHeight());
    assertEquals(c.getString(R.string.refresh_connection), String.valueOf(refreshBtn.getContentDescription()));
    View diagBtn = activity.ui(R.id.diagBtn);
    View reconnectBtn = activity.ui(R.id.reconnectBtn);
    assertSame(diagBtn.getParent(), reconnectBtn.getParent());
    android.view.ViewGroup heroInner = (android.view.ViewGroup) diagBtn.getParent();
    assertEquals(heroInner.indexOfChild(diagBtn) + 1, heroInner.indexOfChild(reconnectBtn));

    activity.selectTab(R.id.nav_settings);
    Set<String> settingsTexts = collectTexts(activity.ui(R.id.settingsScroll));
    assertTrue(settingsTexts.contains(c.getString(R.string.settings_access_title)));
    assertTrue(settingsTexts.contains(c.getString(R.string.settings_tile_title)));
    assertTrue(settingsTexts.contains(c.getString(R.string.appearance_title)));
    assertTrue(settingsTexts.contains(c.getString(R.string.about_title)));
    assertTrue(activity.ui(R.id.aboutCard).isClickable());

    activity.selectTab(R.id.nav_apps);
    Set<String> appsTexts = collectTexts(activity.ui(R.id.pageApps));
    assertTrue(appsTexts.contains(c.getString(R.string.apps_controls_title)));

    FcmAppScanner.AppEntry app = new FcmAppScanner.AppEntry("com.example.stoppednull", "Stopped Unknown", true);
    AppDiagnostics unknownStoppedRow = healthyRow(activity, app, Collections.singleton(app.packageName), Collections.emptySet());
    Field stoppedField = AppDiagnostics.class.getDeclaredField("stopped");
    stoppedField.setAccessible(true);
    stoppedField.set(unknownStoppedRow, null);

    activity.showApp(unknownStoppedRow);
    assertNotNull(activity.activeAppSheet);
    assertTrue(activity.activeAppSheet.isShowing());
    View detailRoot = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    assertNotNull(detailRoot);
    Set<String> detailTexts = collectTexts(detailRoot);
    assertTrue(detailTexts.contains(c.getString(R.string.detail_push_title)));
    assertTrue(detailTexts.contains(c.getString(R.string.detail_background_title)));
    assertTrue(detailTexts.contains(c.getString(R.string.detail_settings_title)));
    TextView detailStopped = detailRoot.findViewById(R.id.detailStopped);
    assertEquals(c.getString(R.string.stopped_unknown), detailStopped.getText().toString());
    View settingsBtn = detailRoot.findViewById(R.id.detailOpenSettingsBtn);
    assertTrue(settingsBtn.getParent() instanceof ActionRowLayout);
    assertSame(settingsBtn.getParent(), detailRoot.findViewById(R.id.detailOpenNotificationsBtn).getParent());
    assertSame(settingsBtn.getParent(), detailRoot.findViewById(R.id.detailOpenBatteryBtn).getParent());
    assertSame(settingsBtn.getParent(), detailRoot.findViewById(R.id.detailLockHelpBtn).getParent());
    activity.activeAppSheet.dismiss();
   } catch (Exception e) { throw new AssertionError(e); }
  });
 }
 @Test public void prunesUninstalledWatchedPackagesDuringScanAndSyncsHomeSummary() {
  List<FcmAppScanner.AppEntry> installed = FcmAppScanner.scanAll(c);
  assertFalse("Expected at least one installed app for prune test", installed.isEmpty());
  final String realPkg = installed.get(0).packageName;
  final String ghostPkg = "com.vigil.test.uninstalled.pkg";

  DiagnosticPreferences.selected(c, new HashSet<>(Arrays.asList(realPkg, ghostPkg)));
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_apps);
   activity.ui(R.id.scanFcmAppsBtn).performClick();
  });
  awaitApps(activity);
  in.waitForIdleSync();
  in.runOnMainSync(() -> {
   assertEquals(Collections.singleton(realPkg), DiagnosticPreferences.selected(c));
   assertEquals(1, activity.appAdapter.getItemCount());
   assertEquals(realPkg, activity.appAdapter.row(0).app.packageName);
   String expectedSummary = activity.appAdapter.row(0).needsAttention()
       ? c.getString(R.string.watched_summary_join,
           c.getString(R.string.watched_count_label, 1),
           c.getString(R.string.watched_attention_one))
       : c.getString(R.string.watched_summary_no_issues, 1);
   assertEquals(expectedSummary,
       ((TextView) activity.ui(R.id.appsSummaryBody)).getText().toString());
  });

  DiagnosticPreferences.selected(c, Collections.singleton(ghostPkg));
  in.runOnMainSync(() -> {
   activity.renderApps();
   assertEquals(c.getString(R.string.watched_summary_partial, 1, 0),
       ((TextView) activity.ui(R.id.appsSummaryBody)).getText().toString());
   activity.ui(R.id.scanFcmAppsBtn).performClick();
  });
  awaitApps(activity);
  in.waitForIdleSync();
  in.runOnMainSync(() -> {
   assertTrue(DiagnosticPreferences.selected(c).isEmpty());
   assertEquals(0, activity.appAdapter.getItemCount());
   assertEquals(c.getString(R.string.no_chosen),
       ((TextView) activity.ui(R.id.appsSummaryBody)).getText().toString());
  });

  // Clicking "Unwatch" after a concurrent prune must stay idempotent and never re-add the package.
  in.runOnMainSync(() -> {
   DiagnosticPreferences.selected(c, Collections.singleton(realPkg));
   activity.renderApps();
  });
  awaitApps(activity);
  in.waitForIdleSync();
  in.runOnMainSync(() -> {
   assertEquals(1, activity.appAdapter.getItemCount());
   activity.showApp(activity.appAdapter.row(0));
   assertNotNull(activity.activeAppSheet);
   assertTrue(activity.activeAppSheet.isShowing());
   DiagnosticPreferences.removeSelected(c, Collections.singleton(realPkg));
   View watchBtn = activity.activeAppSheet.findViewById(R.id.detailWatchBtn);
   assertEquals(c.getString(R.string.unwatch_this_app), ((TextView) watchBtn).getText().toString());
   watchBtn.performClick();
   assertFalse(DiagnosticPreferences.selected(c).contains(realPkg));
   activity.activeAppSheet.dismiss();
  });
 }
 @Test public void pickerPrunesUninstalledWatchedPackagesAndAtomicTogglePreservesCleanSet() {
  List<FcmAppScanner.AppEntry> installed = FcmAppScanner.scanAll(c);
  assertFalse("Expected at least one installed app for picker prune test", installed.isEmpty());
  final String realPkg = installed.get(0).packageName;
  final String ghostPkg = "com.vigil.test.uninstalled.picker";

  Instrumentation.ActivityMonitor monitor = in.addMonitor(ChooseAppsActivity.class.getName(), null, false);
  ChooseAppsActivity picker = null;
  try {
   DiagnosticPreferences.selected(c, new HashSet<>(Arrays.asList(realPkg, ghostPkg)));
   in.runOnMainSync(() -> {
    activity.selectTab(R.id.nav_apps);
    activity.ui(R.id.chooseAppsBtn).performClick();
   });
   Activity launched = in.waitForMonitorWithTimeout(monitor, 10000);
   assertTrue("Expected ChooseAppsActivity to open", launched instanceof ChooseAppsActivity);
   picker = (ChooseAppsActivity) launched;
   awaitPickerCatalog(picker);

   final ChooseAppsActivity livePicker = picker;
   in.runOnMainSync(() -> {
    assertEquals(Collections.singleton(realPkg), DiagnosticPreferences.selected(c));
    com.google.android.material.chip.Chip selectedChip = livePicker.ui(R.id.filterSelectedChip);
    assertEquals(c.getString(R.string.filter_selected, 1), selectedChip.getText().toString());
    EditText search = livePicker.ui(R.id.pickerSearchInput);
    search.setText(realPkg);
   });
   awaitPickerRowMounted(livePicker, "picker:" + realPkg);
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = livePicker.ui(R.id.pickerRecycler);
    View mountedRow = recycler.findViewWithTag("picker:" + realPkg);
    assertNotNull("Expected mounted row for real installed app", mountedRow);
    mountedRow.performClick();
    assertTrue(DiagnosticPreferences.selected(c).isEmpty());
   });
   awaitPickerRowMounted(livePicker, "picker:" + realPkg);
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = livePicker.ui(R.id.pickerRecycler);
    View mountedRow = recycler.findViewWithTag("picker:" + realPkg);
    assertNotNull("Expected mounted row to remain available for undo", mountedRow);
    mountedRow.performClick();
    assertEquals(Collections.singleton(realPkg), DiagnosticPreferences.selected(c));
   });
  } finally {
   in.removeMonitor(monitor);
   if (picker != null) {
    final ChooseAppsActivity toClose = picker;
    in.runOnMainSync(() -> {
     if (!toClose.isFinishing() && !toClose.isDestroyed()) toClose.finish();
    });
    in.waitForIdleSync();
   }
  }
 }
 @Test public void toolbarRefreshButtonFollowsSelectedTabCoalescesRapidClicksAndReportsOutcome() throws Exception {
  awaitProbeIdle();
  java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
  CountDownLatch firstStarted = new CountDownLatch(1);
  CountDownLatch releaseFirst = new CountDownLatch(1);
  CountDownLatch secondStarted = new CountDownLatch(1);
  CountDownLatch releaseSecond = new CountDownLatch(1);
  AtomicReference<NetworkProbe.State> subsequentState = new AtomicReference<>(NetworkProbe.State.UNREACHABLE);
  PushRuntime.probeRunnerForTest = ctx -> {
   int call = calls.incrementAndGet();
   if (call == 1) {
    firstStarted.countDown();
    try { releaseFirst.await(10, TimeUnit.SECONDS); }
    catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    return NetworkProbe.State.REACHABLE;
   }
   if (call == 2) {
    secondStarted.countDown();
    try { releaseSecond.await(10, TimeUnit.SECONDS); }
    catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    return NetworkProbe.State.OFFLINE;
   }
   return subsequentState.get();
  };
  try {
   final int[] toolbarHeightBefore = new int[1];
   in.runOnMainSync(() -> {
    activity.refreshStatusDurationOverrideMs = 800L;
    activity.renderConnection();
    assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
    assertEquals(androidx.core.view.ViewCompat.ACCESSIBILITY_LIVE_REGION_NONE,
        androidx.core.view.ViewCompat.getAccessibilityLiveRegion(activity.ui(R.id.toolbarRefreshStatus)));
    toolbarHeightBefore[0] = activity.ui(R.id.toolbarContainer).getHeight();
    assertTrue(toolbarHeightBefore[0] > 0);
    activity.ui(R.id.toolbarRefreshBtn).performClick();
   });
   assertTrue("First manual probe must start", firstStarted.await(5, TimeUnit.SECONDS));
   in.runOnMainSync(() -> {
    View refreshBtn = activity.ui(R.id.toolbarRefreshBtn);
    assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
    assertEquals(toolbarHeightBefore[0], activity.ui(R.id.toolbarContainer).getHeight());
    assertEquals("Button container itself must never rotate", 0f, refreshBtn.getRotation(), 0.001f);
    assertEquals(c.getString(R.string.checking),
        String.valueOf(androidx.core.view.ViewCompat.getStateDescription(refreshBtn)));
    // Second rapid click coalesces while the first probe is still running.
    refreshBtn.performClick();
   });
   releaseFirst.countDown();
   assertTrue("Coalesced second probe must start", secondStarted.await(5, TimeUnit.SECONDS));
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertTrue("Runtime must remain busy across coalesced retries", PushRuntime.busy());
    assertEquals("Superseded first probe must not flash status early",
        View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
    assertEquals(toolbarHeightBefore[0], activity.ui(R.id.toolbarContainer).getHeight());
   });
   releaseSecond.countDown();
   awaitToolbarRefreshStatus(View.VISIBLE, c.getString(R.string.refresh_succeeded));
   in.runOnMainSync(() -> {
    TextView statusView = activity.ui(R.id.toolbarRefreshStatus);
    assertEquals(androidx.core.view.ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE,
        androidx.core.view.ViewCompat.getAccessibilityLiveRegion(statusView));
    assertEquals(com.google.android.material.color.MaterialColors.getColor(
        statusView, com.google.android.material.R.attr.colorOnSurfaceVariant),
        statusView.getCurrentTextColor());
    assertEquals(toolbarHeightBefore[0], activity.ui(R.id.toolbarContainer).getHeight());
    assertNull("Manual toolbar refresh must not show a top toast",
        activity.ui(R.id.vigilToastCard));
    assertNull("Manual toolbar refresh must not leave an active VigilToast",
        VigilToast.activeFor(activity));
   });
   awaitToolbarRefreshStatus(View.GONE, null);
   in.runOnMainSync(() -> {
    assertEquals(toolbarHeightBefore[0], activity.ui(R.id.toolbarContainer).getHeight());
    assertEquals(androidx.core.view.ViewCompat.ACCESSIBILITY_LIVE_REGION_NONE,
        androidx.core.view.ViewCompat.getAccessibilityLiveRegion(activity.ui(R.id.toolbarRefreshStatus)));
   });

   // UNREACHABLE is a definitive probe outcome -> refresh_succeeded.
   subsequentState.set(NetworkProbe.State.UNREACHABLE);
   in.runOnMainSync(() -> activity.ui(R.id.toolbarRefreshBtn).performClick());
   awaitToolbarRefreshStatus(View.VISIBLE, c.getString(R.string.refresh_succeeded));
   in.runOnMainSync(() -> {
    TextView statusView = activity.ui(R.id.toolbarRefreshStatus);
    assertEquals(com.google.android.material.color.MaterialColors.getColor(
        statusView, com.google.android.material.R.attr.colorOnSurfaceVariant),
        statusView.getCurrentTextColor());
   });
   awaitToolbarRefreshStatus(View.GONE, null);

   // UNAVAILABLE (timeout/interruption) -> refresh_failed in colorError.
   subsequentState.set(NetworkProbe.State.UNAVAILABLE);
   in.runOnMainSync(() -> activity.ui(R.id.toolbarRefreshBtn).performClick());
   awaitToolbarRefreshStatus(View.VISIBLE, c.getString(R.string.refresh_failed));
   in.runOnMainSync(() -> {
    TextView statusView = activity.ui(R.id.toolbarRefreshStatus);
    assertEquals(com.google.android.material.color.MaterialColors.getColor(
        statusView, androidx.appcompat.R.attr.colorError),
        statusView.getCurrentTextColor());
    assertNull("Refresh failure must stay inline without a top toast",
        activity.ui(R.id.vigilToastCard));
    assertNull("Refresh failure must not leave an active VigilToast",
        VigilToast.activeFor(activity));
   });
   awaitToolbarRefreshStatus(View.GONE, null);

   in.runOnMainSync(() -> {
    activity.selectTab(R.id.nav_apps);
    assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshBtn).getVisibility());
    activity.selectTab(R.id.nav_settings);
    assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshBtn).getVisibility());
    activity.selectTab(R.id.nav_connection);
    assertEquals(View.VISIBLE, activity.ui(R.id.toolbarRefreshBtn).getVisibility());
    assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
   });
  } finally {
   releaseFirst.countDown();
   releaseSecond.countDown();
   awaitProbeIdle();
   PushRuntime.probeRunnerForTest = null;
   in.runOnMainSync(() -> activity.refreshStatusDurationOverrideMs = -1L);
  }
 }
 @Test public void toolbarRefreshCleansUpOnTabSwitchPauseAndDisabledAnimators() throws Exception {
  awaitProbeIdle();
  boolean onEmulator = "1".equals(readShellCommand("getprop ro.kernel.qemu").trim());
  String originalAnimatorScale = onEmulator
      ? readShellCommand("settings get global animator_duration_scale").trim() : null;
  CountDownLatch tabProbeStarted = new CountDownLatch(1);
  CountDownLatch releaseTabProbe = new CountDownLatch(1);
  CountDownLatch pauseProbeStarted = new CountDownLatch(1);
  CountDownLatch releasePauseProbe = new CountDownLatch(1);
  CountDownLatch spinProbeStarted = new CountDownLatch(1);
  CountDownLatch releaseSpinProbe = new CountDownLatch(1);
  CountDownLatch settleProbeStarted = new CountDownLatch(1);
  CountDownLatch releaseSettleProbe = new CountDownLatch(1);
  CountDownLatch noAnimProbeStarted = new CountDownLatch(1);
  CountDownLatch releaseNoAnimProbe = new CountDownLatch(1);
  try {
   try {
    // 1. Switching away to Apps tab cancels active refresh feedback; late probe completion must not pop status.
    PushRuntime.probeRunnerForTest = ctx -> {
     tabProbeStarted.countDown();
     try { releaseTabProbe.await(10, TimeUnit.SECONDS); }
     catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
     return NetworkProbe.State.REACHABLE;
    };
    in.runOnMainSync(() -> activity.ui(R.id.toolbarRefreshBtn).performClick());
    assertTrue(tabProbeStarted.await(5, TimeUnit.SECONDS));
    in.runOnMainSync(() -> {
     activity.selectTab(R.id.nav_apps);
     View refreshBtn = activity.ui(R.id.toolbarRefreshBtn);
     assertEquals(View.GONE, refreshBtn.getVisibility());
     assertEquals(0f, refreshBtn.getRotation(), 0.001f);
     assertEquals(0f, activity.toolbarRefreshIconRotationDegrees(), 0.001f);
     assertNull(androidx.core.view.ViewCompat.getStateDescription(refreshBtn));
     assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
    });
    releaseTabProbe.countDown();
    awaitProbeIdle();
    in.waitForIdleSync();
    in.runOnMainSync(() -> {
     activity.selectTab(R.id.nav_connection);
     assertEquals(View.VISIBLE, activity.ui(R.id.toolbarRefreshBtn).getVisibility());
     assertEquals(0f, activity.ui(R.id.toolbarRefreshBtn).getRotation(), 0.001f);
     assertEquals(0f, activity.toolbarRefreshIconRotationDegrees(), 0.001f);
     assertEquals("Late probe completion after tab switch must not show status",
         View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
    });

    // 2. Switching to Settings while status text is visible clears it immediately.
    PushRuntime.probeRunnerForTest = ctx -> NetworkProbe.State.REACHABLE;
    in.runOnMainSync(() -> {
     activity.refreshStatusDurationOverrideMs = 5000L;
     activity.ui(R.id.toolbarRefreshBtn).performClick();
    });
    awaitToolbarRefreshStatus(View.VISIBLE, c.getString(R.string.refresh_succeeded));
    in.runOnMainSync(() -> {
     activity.selectTab(R.id.nav_settings);
     assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshBtn).getVisibility());
     assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
     activity.selectTab(R.id.nav_connection);
     assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
    });

    // 3. onPause cancels active refresh, ignores late completion, and ignores clicks delivered while paused.
    java.util.concurrent.atomic.AtomicInteger pauseProbeCalls = new java.util.concurrent.atomic.AtomicInteger();
    PushRuntime.probeRunnerForTest = ctx -> {
     if (pauseProbeCalls.incrementAndGet() == 1) {
      pauseProbeStarted.countDown();
      try { releasePauseProbe.await(10, TimeUnit.SECONDS); }
      catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
     }
     return NetworkProbe.State.REACHABLE;
    };
    in.runOnMainSync(() -> activity.ui(R.id.toolbarRefreshBtn).performClick());
    assertTrue(pauseProbeStarted.await(5, TimeUnit.SECONDS));
    in.runOnMainSync(() -> {
     in.callActivityOnPause(activity);
     assertEquals(0f, activity.ui(R.id.toolbarRefreshBtn).getRotation(), 0.001f);
     assertEquals(0f, activity.toolbarRefreshIconRotationDegrees(), 0.001f);
     assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
    });
    releasePauseProbe.countDown();
    awaitProbeIdle();
    in.runOnMainSync(() -> {
     // A queued tap delivered after onPause must not restart refresh or animation.
     activity.ui(R.id.toolbarRefreshBtn).performClick();
     assertFalse("Paused click must not launch a probe", PushRuntime.busy());
     assertEquals(1, pauseProbeCalls.get());
     assertEquals(0f, activity.toolbarRefreshIconRotationDegrees(), 0.001f);
     assertNull(androidx.core.view.ViewCompat.getStateDescription(activity.ui(R.id.toolbarRefreshBtn)));
     assertEquals(View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
     in.callActivityOnResume(activity);
    });
    in.waitForIdleSync();
    in.runOnMainSync(() -> {
     assertEquals(0f, activity.ui(R.id.toolbarRefreshBtn).getRotation(), 0.001f);
     assertEquals(0f, activity.toolbarRefreshIconRotationDegrees(), 0.001f);
     assertEquals("Late probe completion after onPause must not show status",
         View.GONE, activity.ui(R.id.toolbarRefreshStatus).getVisibility());
    });

    if (onEmulator) {
     // 4a. With animators enabled: only the icon drawable rotates (button stays at 0f),
     // and disabling animators mid-spin immediately resets the icon angle to 0f.
     readShellCommand("settings put global animator_duration_scale 1");
     awaitAnimatorsEnabled(true);
     PushRuntime.probeRunnerForTest = ctx -> {
      spinProbeStarted.countDown();
      try { releaseSpinProbe.await(10, TimeUnit.SECONDS); }
      catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
      return NetworkProbe.State.REACHABLE;
     };
     in.runOnMainSync(() -> {
      activity.refreshStatusDurationOverrideMs = 800L;
      activity.ui(R.id.toolbarRefreshBtn).performClick();
     });
     assertTrue(spinProbeStarted.await(5, TimeUnit.SECONDS));
     awaitIconRotationNonZero();
     in.runOnMainSync(() -> assertEquals("Button container must not rotate during icon spin",
         0f, activity.ui(R.id.toolbarRefreshBtn).getRotation(), 0.001f));
     readShellCommand("settings put global animator_duration_scale 0");
     awaitAnimatorsEnabled(false);
     awaitIconRotationZero();
     releaseSpinProbe.countDown();
     awaitToolbarRefreshStatus(View.VISIBLE, c.getString(R.string.refresh_succeeded));
     awaitToolbarRefreshStatus(View.GONE, null);

     // 4b. With animators enabled, completing a spin smoothly settles the icon back to 0f.
     readShellCommand("settings put global animator_duration_scale 1");
     awaitAnimatorsEnabled(true);
     PushRuntime.probeRunnerForTest = ctx -> {
      settleProbeStarted.countDown();
      try { releaseSettleProbe.await(10, TimeUnit.SECONDS); }
      catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
      return NetworkProbe.State.REACHABLE;
     };
     in.runOnMainSync(() -> activity.ui(R.id.toolbarRefreshBtn).performClick());
     assertTrue(settleProbeStarted.await(5, TimeUnit.SECONDS));
     awaitIconRotationNonZero();
     releaseSettleProbe.countDown();
     awaitToolbarRefreshStatus(View.VISIBLE, c.getString(R.string.refresh_succeeded));
     awaitIconRotationZero();
     awaitToolbarRefreshStatus(View.GONE, null);

     // 4b2. Instant offline completion (< 1 VSync frame) still plays one clean 360deg turn and settles at 0f.
     PushRuntime.probeRunnerForTest = ctx -> NetworkProbe.State.OFFLINE;
     in.runOnMainSync(() -> {
      activity.refreshStatusDurationOverrideMs = 800L;
      activity.ui(R.id.toolbarRefreshBtn).performClick();
     });
     awaitIconRotationNonZero();
     awaitToolbarRefreshStatus(View.VISIBLE, c.getString(R.string.refresh_succeeded));
     awaitIconRotationZero();
     awaitToolbarRefreshStatus(View.GONE, null);

     // 4c. animator_duration_scale = 0 keeps rotation at 0f and never blocks waitForIdleSync().
     readShellCommand("settings put global animator_duration_scale 0");
     awaitAnimatorsEnabled(false);
     PushRuntime.probeRunnerForTest = ctx -> {
      noAnimProbeStarted.countDown();
      try { releaseNoAnimProbe.await(10, TimeUnit.SECONDS); }
      catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
      return NetworkProbe.State.REACHABLE;
     };
     in.runOnMainSync(() -> {
      activity.refreshStatusDurationOverrideMs = 800L;
      activity.ui(R.id.toolbarRefreshBtn).performClick();
     });
     assertTrue(noAnimProbeStarted.await(5, TimeUnit.SECONDS));
     in.waitForIdleSync();
     in.runOnMainSync(() -> {
      View refreshBtn = activity.ui(R.id.toolbarRefreshBtn);
      assertEquals(0f, refreshBtn.getRotation(), 0.001f);
      assertEquals(0f, activity.toolbarRefreshIconRotationDegrees(), 0.001f);
      assertEquals(c.getString(R.string.checking),
          String.valueOf(androidx.core.view.ViewCompat.getStateDescription(refreshBtn)));
     });
     releaseNoAnimProbe.countDown();
     awaitToolbarRefreshStatus(View.VISIBLE, c.getString(R.string.refresh_succeeded));
     in.runOnMainSync(() -> {
      View refreshBtn = activity.ui(R.id.toolbarRefreshBtn);
      assertEquals(0f, refreshBtn.getRotation(), 0.001f);
      assertEquals(0f, activity.toolbarRefreshIconRotationDegrees(), 0.001f);
      assertNull(androidx.core.view.ViewCompat.getStateDescription(refreshBtn));
     });
    }
   } finally {
    releaseTabProbe.countDown();
    releasePauseProbe.countDown();
    releaseSpinProbe.countDown();
    releaseSettleProbe.countDown();
    releaseNoAnimProbe.countDown();
    awaitProbeIdle();
    PushRuntime.probeRunnerForTest = null;
    in.runOnMainSync(() -> activity.refreshStatusDurationOverrideMs = -1L);
   }
  } finally {
   if (onEmulator) {
    if (originalAnimatorScale == null || originalAnimatorScale.isEmpty() || "null".equals(originalAnimatorScale)) {
     readShellCommand("settings put global animator_duration_scale 1");
     awaitAnimatorsEnabled(true);
     readShellCommand("settings delete global animator_duration_scale");
    } else {
     readShellCommand("settings put global animator_duration_scale " + originalAnimatorScale);
     boolean expectedEnabled = true;
     try { expectedEnabled = Float.parseFloat(originalAnimatorScale) > 0f; }
     catch (NumberFormatException ignored) { }
     awaitAnimatorsEnabled(expectedEnabled);
    }
   }
  }
 }
 @Test public void toolbarRefreshAndNetworkInvalidationStayAtomicAcrossConcurrentRaces() throws Exception {
  awaitProbeIdle();
  awaitEnhancedIdle();
  CountDownLatch slowProbeStarted1 = new CountDownLatch(1);
  CountDownLatch releaseSlowProbe1 = new CountDownLatch(1);
  CountDownLatch lossProbeStarted = new CountDownLatch(1);
  CountDownLatch releaseLossProbe = new CountDownLatch(1);
  CountDownLatch lossEnhancedStarted = new CountDownLatch(1);
  CountDownLatch releaseLossEnhanced = new CountDownLatch(1);
  CountDownLatch capProbeStarted = new CountDownLatch(1);
  CountDownLatch releaseCapProbe = new CountDownLatch(1);
  CountDownLatch capEnhancedStarted = new CountDownLatch(1);
  CountDownLatch releaseCapEnhanced = new CountDownLatch(1);
  CountDownLatch recreateEnhancedStarted = new CountDownLatch(1);
  CountDownLatch releaseRecreateEnhanced = new CountDownLatch(1);
  try {
   EnhancedRuntime.periodicRefreshPausedForTest = true;
   EnhancedRuntime.accessReadyForTest = Boolean.TRUE;
   awaitEnhancedIdle();

   // 1. Manual FCM TIMEOUT -> subsequent auto-check COMPLETES with CONNECTED -> slow probe returns REACHABLE.
   // Explicit ticket completion must remain bound to TIMEOUT so toolbar still reports refresh_failed when GMS is available.
   java.util.concurrent.atomic.AtomicInteger enhancedCalls1 = new java.util.concurrent.atomic.AtomicInteger();
   EnhancedRuntime.queryRunnerForTest = () -> {
    int n = enhancedCalls1.incrementAndGet();
    if (n == 1) {
     return new GmsConnectionState.QueryResult(EnhancedStatus.Result.TIMEOUT, GmsConnectionState.Stability.NONE);
    }
    return new GmsConnectionState.QueryResult(EnhancedStatus.Result.CONNECTED, GmsConnectionState.Stability.NONE);
   };
   PushRuntime.probeRunnerForTest = ctx -> {
    slowProbeStarted1.countDown();
    try { releaseSlowProbe1.await(10, TimeUnit.SECONDS); }
    catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    return NetworkProbe.State.REACHABLE;
   };
   in.runOnMainSync(() -> {
    activity.refreshStatusDurationOverrideMs = 1500L;
    activity.ui(R.id.toolbarRefreshBtn).performClick();
   });
   assertTrue(slowProbeStarted1.await(5, TimeUnit.SECONDS));
   awaitEnhancedCompletionResult(EnhancedStatus.Result.TIMEOUT);
   // Run an automatic refresh to FULL COMPLETION (CONNECTED) before releasing the manual network probe.
   int autoSeq = EnhancedRuntime.triggerRefreshForTest(c);
   awaitEnhancedCompletionSequence(autoSeq);
   assertEquals(EnhancedStatus.Result.CONNECTED, EnhancedRuntime.completion().result());
   assertEquals("Explicit manual completion must stay bound to TIMEOUT despite later CONNECTED auto-refresh",
       EnhancedStatus.Result.TIMEOUT, EnhancedRuntime.explicitCompletion().result());
   releaseSlowProbe1.countDown();
   boolean gmsPresent = Boolean.TRUE.equals(PushRuntime.policySnapshot.systemPolicy().gmsAvailable());
   String expectedOutcome1 = c.getString(gmsPresent ? R.string.refresh_failed : R.string.refresh_succeeded);
   awaitToolbarRefreshStatus(View.VISIBLE, expectedOutcome1);
   if (gmsPresent) {
    in.runOnMainSync(() -> {
     TextView statusView = activity.ui(R.id.toolbarRefreshStatus);
     assertEquals(com.google.android.material.color.MaterialColors.getColor(
         statusView, androidx.appcompat.R.attr.colorError), statusView.getCurrentTextColor());
    });
   } else {
    EnhancedRuntime.Completion comp = EnhancedRuntime.explicitCompletion();
    assertFalse(ConnectionUiPolicy.isManualRefreshSuccessful(
        NetworkProbe.State.REACHABLE, comp.access(), comp.result(), Boolean.TRUE));
   }
   awaitProbeIdle();
   awaitEnhancedIdle();
   in.runOnMainSync(() -> {
    activity.selectTab(R.id.nav_apps);
    activity.selectTab(R.id.nav_connection);
   });

   // 2. Rapid double-click queues a second probe while probe 1 and FCM are in-flight, then network is lost.
   // applyNetworkLost must cancel the queued second probe so it never runs and cannot overwrite OFFLINE.
   java.util.concurrent.atomic.AtomicInteger lossProbeCalls = new java.util.concurrent.atomic.AtomicInteger();
   PushRuntime.probeRunnerForTest = ctx -> {
    if (lossProbeCalls.incrementAndGet() == 1) {
     lossProbeStarted.countDown();
     try { releaseLossProbe.await(10, TimeUnit.SECONDS); }
     catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
    return NetworkProbe.State.UNAVAILABLE;
   };
   java.util.concurrent.atomic.AtomicInteger lossEnhancedCalls = new java.util.concurrent.atomic.AtomicInteger();
   EnhancedRuntime.queryRunnerForTest = () -> {
    if (lossEnhancedCalls.incrementAndGet() == 1) {
     lossEnhancedStarted.countDown();
     try { releaseLossEnhanced.await(10, TimeUnit.SECONDS); }
     catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
    return new GmsConnectionState.QueryResult(EnhancedStatus.Result.DISCONNECTED, GmsConnectionState.Stability.NONE);
   };
   in.runOnMainSync(() -> {
    activity.refreshStatusDurationOverrideMs = 1500L;
    activity.ui(R.id.toolbarRefreshBtn).performClick();
   });
   assertTrue(lossProbeStarted.await(5, TimeUnit.SECONDS));
   assertTrue(lossEnhancedStarted.await(5, TimeUnit.SECONDS));
   // Queue a second manual click while probe 1 is still running, then drop the network.
   in.runOnMainSync(() -> {
    activity.ui(R.id.toolbarRefreshBtn).performClick();
    PushRuntime.handleNetworkLostForTest(c);
   });
   releaseLossProbe.countDown();
   releaseLossEnhanced.countDown();
   awaitToolbarRefreshStatus(View.VISIBLE, c.getString(R.string.refresh_succeeded));
   awaitProbeIdle();
   awaitEnhancedIdle();
   assertEquals("Queued probe settled by network loss must not execute after OFFLINE",
       1, lossProbeCalls.get());
   assertEquals(NetworkProbe.State.OFFLINE, PushRuntime.probeSnapshot.state());
   in.runOnMainSync(() -> assertEquals(c.getString(R.string.network_offline),
       ((TextView) activity.ui(R.id.envNetworkStatus)).getText().toString()));

   // 3. While BOTH EnhancedRuntime and PushRuntime probe are busy on a fresh CONNECTED verdict,
   // network capabilities change must immediately clear CONNECTED and zero checkedAt without waiting for workers.
   EnhancedRuntime.queryRunnerForTest = () ->
       new GmsConnectionState.QueryResult(EnhancedStatus.Result.CONNECTED, GmsConnectionState.Stability.NONE);
   int connectedSeq = EnhancedRuntime.triggerRefreshForTest(c);
   awaitEnhancedCompletionSequence(connectedSeq);
   in.waitForIdleSync();
   in.runOnMainSync(() -> assertEquals(c.getString(R.string.gms_connected),
       ((TextView) activity.ui(R.id.statusHeadline)).getText().toString()));
   java.util.concurrent.atomic.AtomicInteger capEnhancedCalls = new java.util.concurrent.atomic.AtomicInteger();
   EnhancedRuntime.queryRunnerForTest = () -> {
    if (capEnhancedCalls.incrementAndGet() == 1) {
     capEnhancedStarted.countDown();
     try { releaseCapEnhanced.await(10, TimeUnit.SECONDS); }
     catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
    return new GmsConnectionState.QueryResult(EnhancedStatus.Result.CONNECTED, GmsConnectionState.Stability.NONE);
   };
   java.util.concurrent.atomic.AtomicInteger capProbeCalls = new java.util.concurrent.atomic.AtomicInteger();
   PushRuntime.probeRunnerForTest = ctx -> {
    if (capProbeCalls.incrementAndGet() == 1) {
     capProbeStarted.countDown();
     try { releaseCapProbe.await(10, TimeUnit.SECONDS); }
     catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }
    return NetworkProbe.State.REACHABLE;
   };
   in.runOnMainSync(() -> PushRuntime.check(c, false));
   assertTrue(capProbeStarted.await(5, TimeUnit.SECONDS));
   assertTrue(capEnhancedStarted.await(5, TimeUnit.SECONDS));
   in.runOnMainSync(() -> PushRuntime.handleNetworkCapabilitiesChangedForTest(c));
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertEquals("Capabilities change must clear stale CONNECTED immediately even when both workers are busy",
        c.getString(R.string.connection_unknown),
        ((TextView) activity.ui(R.id.statusHeadline)).getText().toString());
    assertEquals("Network switch must reset checkedAt so old timestamp is not paired with NOT_CHECKED",
        0L, PushRuntime.probeSnapshot.checkedAt());
    assertEquals(NetworkProbe.State.NOT_CHECKED, PushRuntime.probeSnapshot.state());
    assertEquals(c.getString(R.string.checking),
        ((TextView) activity.ui(R.id.envNetworkStatus)).getText().toString());
   });
   releaseCapProbe.countDown();
   releaseCapEnhanced.countDown();
   awaitProbeIdle();
   awaitEnhancedIdle();

   // 4. Activity recreation preserves reconnectRowVisible across CHECKING without hiding the button.
   EnhancedRuntime.queryRunnerForTest = () ->
       new GmsConnectionState.QueryResult(EnhancedStatus.Result.DISCONNECTED, GmsConnectionState.Stability.NONE);
   int disconnectedSeq = EnhancedRuntime.triggerRefreshForTest(c);
   awaitEnhancedCompletionSequence(disconnectedSeq);
   in.waitForIdleSync();
   in.runOnMainSync(() -> assertEquals(View.VISIBLE, activity.ui(R.id.reconnectBtn).getVisibility()));
   EnhancedRuntime.queryRunnerForTest = () -> {
    recreateEnhancedStarted.countDown();
    try { releaseRecreateEnhanced.await(10, TimeUnit.SECONDS); }
    catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    return new GmsConnectionState.QueryResult(EnhancedStatus.Result.DISCONNECTED, GmsConnectionState.Stability.NONE);
   };
   in.runOnMainSync(() -> EnhancedRuntime.invalidate(c));
   assertTrue(recreateEnhancedStarted.await(5, TimeUnit.SECONDS));
   Instrumentation.ActivityMonitor recreateMonitor = in.addMonitor(MainActivity.class.getName(), null, false);
   try {
    in.runOnMainSync(activity::recreate);
    Activity recreated = in.waitForMonitorWithTimeout(recreateMonitor, 10000);
    assertTrue("Expected recreated MainActivity", recreated instanceof MainActivity);
    activity = (MainActivity) recreated;
    in.waitForIdleSync();
    in.runOnMainSync(() -> assertEquals(
        "Recreated activity must preserve reconnect button visibility during CHECKING",
        View.VISIBLE, activity.ui(R.id.reconnectBtn).getVisibility()));
   } finally {
    in.removeMonitor(recreateMonitor);
   }
  } finally {
   releaseSlowProbe1.countDown();
   releaseLossProbe.countDown();
   releaseLossEnhanced.countDown();
   releaseCapProbe.countDown();
   releaseCapEnhanced.countDown();
   releaseRecreateEnhanced.countDown();
   awaitProbeIdle();
   awaitEnhancedIdle();
   PushRuntime.probeRunnerForTest = null;
   EnhancedRuntime.resetForTest();
   in.runOnMainSync(() -> activity.refreshStatusDurationOverrideMs = -1L);
  }
 }
 @Test public void reconnectActionHidesOnlyWhenConnectedAndAvoidsTransientCheckingFlicker() {
  long requestTime = 1_700_000_000_000L;
  DiagnosticPreferences.prefs(c).edit().putLong("request_time", requestTime).commit();
  in.runOnMainSync(() -> {
   TextView reconnectBtn = activity.ui(R.id.reconnectBtn);
   TextView lastReconnect = activity.ui(R.id.lastReconnectText);
   assertEquals(c.getString(R.string.request_reconnect), reconnectBtn.getText().toString());
   String expectedRequestLine = c.getString(R.string.request_time,
       java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
           .format(new Date(requestTime)));

   long nowWall = System.currentTimeMillis();
   long nowElapsed = android.os.SystemClock.elapsedRealtime();

   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0, 0));
   assertEquals(View.VISIBLE, reconnectBtn.getVisibility());
   assertEquals(View.VISIBLE, lastReconnect.getVisibility());
   assertEquals(expectedRequestLine, lastReconnect.getText().toString());

   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, nowWall, nowElapsed));
   assertEquals(View.GONE, reconnectBtn.getVisibility());
   assertEquals(View.GONE, lastReconnect.getVisibility());

   // CONNECTED -> CHECKING must keep Try reconnect hidden without flashing.
   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.CHECKING, 0, 0));
   assertEquals(View.GONE, reconnectBtn.getVisibility());
   assertEquals(View.GONE, lastReconnect.getVisibility());

   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.DISCONNECTED, nowWall, nowElapsed));
   assertEquals(View.VISIBLE, reconnectBtn.getVisibility());
   assertEquals(View.VISIBLE, lastReconnect.getVisibility());
   assertEquals(expectedRequestLine, lastReconnect.getText().toString());

   // DISCONNECTED -> CHECKING must keep Try reconnect visible without flickering.
   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.CHECKING, 0, 0));
   assertEquals(View.VISIBLE, reconnectBtn.getVisibility());
   assertEquals(View.VISIBLE, lastReconnect.getVisibility());

   // Back to fresh CONNECTED -> hidden again.
   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, nowWall, nowElapsed));
   assertEquals(View.GONE, reconnectBtn.getVisibility());
   assertEquals(View.GONE, lastReconnect.getVisibility());

   // Expired STALE verdict (15s monotonic window) -> visible.
   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, nowWall - 20_000L, nowElapsed - 15_000L));
   assertEquals(View.VISIBLE, reconnectBtn.getVisibility());

   // Fresh CONNECTED then SYSTEM_RESTRICTED -> visible.
   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, nowWall, nowElapsed));
   assertEquals(View.GONE, reconnectBtn.getVisibility());
   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.SYSTEM_RESTRICTED, nowWall, nowElapsed));
   assertEquals(View.VISIBLE, reconnectBtn.getVisibility());

   // Fresh CONNECTED then settled NOT_CHECKED (while resumed) -> visible.
   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, nowWall, nowElapsed));
   assertEquals(View.GONE, reconnectBtn.getVisibility());
   activity.renderEnhanced(new EnhancedStatus.Snapshot(
       EnhancedStatus.Access.READY, EnhancedStatus.Result.NOT_CHECKED, 0, 0));
   assertEquals(View.VISIBLE, reconnectBtn.getVisibility());
  });
 }
 @Test public void environmentCardProgressiveDisclosurePreservesExpansionAcrossRecreateAndAdaptsCompactStats() {
  EnhancedRuntime.periodicRefreshPausedForTest = true;
  try {
   awaitEnvironmentIdle();
   boolean gmsInstalled = HyperOsSettings.isPackageInstalled(c, SystemPushPolicy.GMS_PACKAGE);
   SystemPushPolicy healthyPolicy = SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE);
   SystemPushPolicy noGmsPolicy = SystemPushPolicy.evaluate(Boolean.FALSE, Boolean.FALSE, Boolean.TRUE);
   in.runOnMainSync(() -> {
    activity.selectTab(R.id.nav_connection);
    activity.setEnvironmentExpanded(false);
    assertFalse("envHeaderRow must stay non-clickable to preserve heading semantics",
        activity.ui(R.id.envHeaderRow).isClickable());

    activity.renderEnvironment(NetworkProbe.State.NOT_CHECKED, healthyPolicy, false, true, false);
    assertEquals(c.getString(R.string.checking), ((TextView) activity.ui(R.id.envStatusBadge)).getText().toString());
    assertEquals(View.GONE, activity.ui(R.id.envItemsContainer).getVisibility());

    activity.renderEnvironment(NetworkProbe.State.NOT_CHECKED, healthyPolicy, false, false, false);
    assertEquals(c.getString(R.string.env_badge_incomplete), ((TextView) activity.ui(R.id.envStatusBadge)).getText().toString());
    assertEquals(c.getString(R.string.env_summary_incomplete), ((TextView) activity.ui(R.id.envSummaryText)).getText().toString());
    assertEquals(View.GONE, activity.ui(R.id.envItemsContainer).getVisibility());

    activity.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, false, false, false);
    View expandRow = activity.ui(R.id.envExpandRow);
    int minTouchPx = Math.round(48f * activity.getResources().getDisplayMetrics().density);
    assertTrue("Expand row must meet 48dp minimum touch height", expandRow.getHeight() >= minTouchPx);
    androidx.core.view.accessibility.AccessibilityNodeInfoCompat info =
        androidx.core.view.accessibility.AccessibilityNodeInfoCompat.obtain();
    androidx.core.view.ViewCompat.onInitializeAccessibilityNodeInfo(expandRow, info);
    assertEquals(android.widget.Button.class.getName(), info.getClassName());
    assertEquals(c.getString(R.string.env_state_collapsed),
        androidx.core.view.ViewCompat.getStateDescription(expandRow));
    assertEquals(c.getString(R.string.env_expand_details, 5),
        ((TextView) activity.ui(R.id.envExpandText)).getText().toString());
    assertEquals(0f, activity.ui(R.id.envExpandChevron).getRotation(), 0.01f);

    expandRow.performClick();
    assertEquals(View.VISIBLE, activity.ui(R.id.envItemsContainer).getVisibility());
    assertEquals(c.getString(R.string.env_collapse_details),
        ((TextView) activity.ui(R.id.envExpandText)).getText().toString());
    assertEquals(c.getString(R.string.env_state_expanded),
        androidx.core.view.ViewCompat.getStateDescription(expandRow));
    assertEquals(180f, activity.ui(R.id.envExpandChevron).getRotation(), 0.01f);

    // Without GMS (e.g. aosp_atd), the 4 general rows are shown and keep-alive stays hidden.
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, noGmsPolicy, false, false, false);
    assertEquals(View.VISIBLE, activity.ui(R.id.envActionsRow).getVisibility());
    assertEquals(View.GONE, activity.ui(R.id.envRowGmsKeepAlive).getVisibility());
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    int[] generalRowIds = {
        R.id.envRowNetwork,
        R.id.envRowGms,
        R.id.envRowAutoSync,
        R.id.envRowDeepDoze
    };
    for (int rowId : generalRowIds) {
     assertTrue("General environment row must be shown even without GMS", activity.ui(rowId).isShown());
    }
    assertFalse("GMS keep-alive row must stay hidden when GMS is unavailable",
        activity.ui(R.id.envRowGmsKeepAlive).isShown());

    // With GMS available, all 5 rows are shown and contextual action buttons stay hidden.
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, healthyPolicy, false, false, false);
    assertEquals(View.GONE, activity.ui(R.id.envActionsRow).getVisibility());
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    int minTouchPx = Math.round(48f * activity.getResources().getDisplayMetrics().density);
    int[] envRowIds = {
        R.id.envRowNetwork,
        R.id.envRowGms,
        R.id.envRowAutoSync,
        R.id.envRowGmsKeepAlive,
        R.id.envRowDeepDoze
    };
    for (int rowId : envRowIds) {
     View row = activity.ui(rowId);
     assertTrue("Environment row must be visible and clickable", row.isShown() && row.isClickable());
     assertTrue("Environment row must meet 48dp minimum touch height", row.getHeight() >= minTouchPx);
     androidx.core.view.accessibility.AccessibilityNodeInfoCompat rowInfo =
         androidx.core.view.accessibility.AccessibilityNodeInfoCompat.obtain();
     androidx.core.view.ViewCompat.onInitializeAccessibilityNodeInfo(row, rowInfo);
     assertEquals(android.widget.Button.class.getName(), rowInfo.getClassName());
    }
    assertEquals(c.getString(R.string.env_a11y_open_network_settings),
        clickActionLabel(activity.ui(R.id.envRowNetwork)));
    assertEquals(c.getString(gmsInstalled ? R.string.env_a11y_open_gms_settings : R.string.env_a11y_open_sync_settings),
        clickActionLabel(activity.ui(R.id.envRowGms)));
    assertEquals(c.getString(R.string.env_a11y_open_sync_settings),
        clickActionLabel(activity.ui(R.id.envRowAutoSync)));
    assertEquals(c.getString(gmsInstalled ? R.string.env_a11y_open_gms_battery : R.string.env_a11y_open_sync_settings),
        clickActionLabel(activity.ui(R.id.envRowGmsKeepAlive)));
    assertEquals(c.getString(R.string.env_a11y_open_settings_tab),
        clickActionLabel(activity.ui(R.id.envRowDeepDoze)));

    // Verify dynamic VPN and explanation-dialog TalkBack ACTION_CLICK labels too.
    SystemPushPolicy advisoryPolicy = SystemPushPolicy.evaluate(
        Boolean.TRUE, Boolean.TRUE, Boolean.TRUE,
        new GreezerParser.Report(2, 30_000L, false),
        new DeviceIdleParser.DeepDozeInfo(15_000L, 15_000L, 5_000L, 15_000L));
    activity.renderEnvironment(NetworkProbe.State.UNREACHABLE, advisoryPolicy, true, false, false);
    assertEquals(c.getString(R.string.env_a11y_open_vpn_settings),
        clickActionLabel(activity.ui(R.id.envRowNetwork)));
    assertEquals(c.getString(R.string.env_action_view_details),
        clickActionLabel(activity.ui(R.id.envRowGmsKeepAlive)));
    assertEquals(c.getString(R.string.env_action_view_details),
        clickActionLabel(activity.ui(R.id.envRowDeepDoze)));

    // Visible 24h stability panel adapts across live onConfigurationChanged transitions.
    long nowWall = System.currentTimeMillis();
    long nowElapsed = android.os.SystemClock.elapsedRealtime();
    GmsConnectionState.Stability sampleStability = new GmsConnectionState.Stability(
        "2:10:18", 2, 1661, "CONNECTION_CLOSED");
    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, nowWall, nowElapsed, sampleStability));
    assertEquals(View.VISIBLE, activity.ui(R.id.stabilityCard).getVisibility());
    assertEquals(c.getString(R.string.fcm_stability_drops_value, 2),
        ((TextView) activity.ui(R.id.stabilityDropsValue)).getText().toString());
    assertEquals(c.getString(R.string.duration_minutes_seconds, 27, 41),
        ((TextView) activity.ui(R.id.stabilityDelayValue)).getText().toString());
    assertEquals(View.VISIBLE, activity.ui(R.id.stabilityReasonText).getVisibility());

    LinearLayout metricsRow = activity.ui(R.id.stabilityMetricsRow);
    android.content.res.Configuration compactLarge = new android.content.res.Configuration(
        activity.getResources().getConfiguration());
    compactLarge.screenWidthDp = 320;
    compactLarge.fontScale = 1.3f;
    activity.onConfigurationChanged(compactLarge);
    assertEquals(LinearLayout.VERTICAL, metricsRow.getOrientation());

    android.content.res.Configuration landscape = new android.content.res.Configuration(compactLarge);
    landscape.screenWidthDp = 700;
    landscape.fontScale = 1.0f;
    activity.onConfigurationChanged(landscape);
    assertEquals(LinearLayout.HORIZONTAL, metricsRow.getOrientation());

    // Restore activity configuration orientation for subsequent recreation checks.
    activity.onConfigurationChanged(new android.content.res.Configuration(activity.getResources().getConfiguration()));
   });

   Instrumentation.ActivityMonitor recreateMonitor = in.addMonitor(MainActivity.class.getName(), null, false);
   try {
    in.runOnMainSync(activity::recreate);
    Activity recreated = in.waitForMonitorWithTimeout(recreateMonitor, 10000);
    assertTrue("Expected recreated MainActivity", recreated instanceof MainActivity);
    activity = (MainActivity) recreated;
    in.waitForIdleSync();
    in.runOnMainSync(() -> {
     assertEquals(View.VISIBLE, activity.ui(R.id.envItemsContainer).getVisibility());
     assertEquals(c.getString(R.string.env_collapse_details),
         ((TextView) activity.ui(R.id.envExpandText)).getText().toString());
     assertEquals(c.getString(R.string.env_state_expanded),
         androidx.core.view.ViewCompat.getStateDescription(activity.ui(R.id.envExpandRow)));
     assertEquals(180f, activity.ui(R.id.envExpandChevron).getRotation(), 0.01f);
    });
   } finally {
    in.removeMonitor(recreateMonitor);
   }
  } finally {
   EnhancedRuntime.periodicRefreshPausedForTest = false;
  }
 }
 @Test public void environmentCardRowsAndContextualButtonsRouteToSettingsTabsAndDialogs() {
  List<Intent> opened = new ArrayList<>();
  Instrumentation.ActivityMonitor settingsMonitor = new Instrumentation.ActivityMonitor() {
   @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
    String action = intent.getAction();
    boolean standardSettings = android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY.equals(action)
        || android.provider.Settings.ACTION_WIRELESS_SETTINGS.equals(action)
        || android.provider.Settings.ACTION_WIFI_SETTINGS.equals(action)
        || android.provider.Settings.ACTION_VPN_SETTINGS.equals(action)
        || android.provider.Settings.ACTION_SYNC_SETTINGS.equals(action)
        || android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(action);
    boolean resolvableMiuiPage = intent.getComponent() != null
        && "com.miui.securitycenter".equals(intent.getComponent().getPackageName())
        && c.getPackageManager().resolveActivity(
            intent, android.content.pm.PackageManager.ResolveInfoFlags.of(0)) != null;
    if (standardSettings || resolvableMiuiPage) {
     opened.add(new Intent(intent));
     return new Instrumentation.ActivityResult(0, null);
    }
    return null;
   }
  };
  in.addMonitor(settingsMonitor);
  EnhancedRuntime.periodicRefreshPausedForTest = true;
  java.util.concurrent.atomic.AtomicBoolean simulatedAccess = new java.util.concurrent.atomic.AtomicBoolean(false);
  PushRuntime.PolicySnapshot previousSnapshot = PushRuntime.policySnapshot;
  try {
   awaitEnvironmentIdle();
   boolean gmsInstalled = HyperOsSettings.isPackageInstalled(c, SystemPushPolicy.GMS_PACKAGE);
   GreezerParser.Report freezes = new GreezerParser.Report(3, 60_000L, false);
   DeviceIdleParser.DeepDozeInfo shortDoze = new DeviceIdleParser.DeepDozeInfo(
       15_000L, 15_000L, 5_000L, 15_000L);
   DeviceIdleParser.DeepDozeInfo normalDoze = new DeviceIdleParser.DeepDozeInfo(
       1_800_000L, 240_000L, 30_000L, 1_800_000L);
   SystemPushPolicy advisoryPolicy = SystemPushPolicy.evaluate(
       Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, freezes, shortDoze);
   SystemPushPolicy normalDozePolicy = SystemPushPolicy.evaluate(
       Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, new GreezerParser.Report(0, null, false), normalDoze);
   in.runOnMainSync(() -> {
    activity.envAccessChecker = simulatedAccess::get;
    activity.selectTab(R.id.nav_connection);
    activity.setEnvironmentExpanded(false);

    // 1. OFFLINE pins network row + Network settings button -> ACTION_INTERNET_CONNECTIVITY.
    activity.renderEnvironment(NetworkProbe.State.OFFLINE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE), false, false, false);
    TextView netBtn = activity.ui(R.id.envNetworkActionBtn);
    assertEquals(View.VISIBLE, netBtn.getVisibility());
    assertEquals(c.getString(R.string.env_action_network_settings), netBtn.getText().toString());
    activity.ui(R.id.envRowNetwork).performClick();
    netBtn.performClick();
    assertEquals("Step 1 (OFFLINE) should launch 2 intents", 2, opened.size());

    // 2. UNREACHABLE switches button label to VPN settings -> ACTION_VPN_SETTINGS.
    activity.renderEnvironment(NetworkProbe.State.UNREACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE), false, false, false);
    assertEquals(c.getString(R.string.env_action_vpn_settings), netBtn.getText().toString());
    activity.ui(R.id.envRowNetwork).performClick();
    netBtn.performClick();
    assertEquals("Step 2 (UNREACHABLE) should reach 4 intents", 4, opened.size());

    // 3a. GMS missing alone shows honest button label matching actual target (Play services vs Sync).
    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.FALSE, Boolean.FALSE, Boolean.TRUE), false, false, false);
    TextView gmsBtn = activity.ui(R.id.envGmsActionBtn);
    assertEquals(View.VISIBLE, gmsBtn.getVisibility());
    assertEquals(c.getString(gmsInstalled ? R.string.env_action_gms_settings : R.string.open_sync_settings),
        gmsBtn.getText().toString());
    assertEquals(View.GONE, activity.ui(R.id.syncSettingsBtn).getVisibility());
    activity.ui(R.id.envRowGms).performClick();
    gmsBtn.performClick();
    assertEquals("Step 3a (GMS missing) should reach 6 intents", 6, opened.size());

    // 3b. GMS missing + Auto-sync disabled avoids duplicate Sync buttons when GMS package is absent.
    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.FALSE, Boolean.FALSE, Boolean.FALSE), false, false, false);
    assertEquals(gmsInstalled ? View.VISIBLE : View.GONE, gmsBtn.getVisibility());
    assertEquals(View.VISIBLE, activity.ui(R.id.syncSettingsBtn).getVisibility());
    activity.ui(R.id.envRowAutoSync).performClick();
    activity.ui(R.id.syncSettingsBtn).performClick();
    assertEquals("Step 3b (Auto-sync disabled) should reach 8 intents", 8, opened.size());

    // 4. GMS Doze restricted -> GMS battery settings row + button.
    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.FALSE, Boolean.TRUE), false, false, false);
    assertEquals(View.VISIBLE, activity.ui(R.id.envKeepAliveActionBtn).getVisibility());
    activity.ui(R.id.envRowGmsKeepAlive).performClick();
    activity.ui(R.id.envKeepAliveActionBtn).performClick();
    assertEquals("Step 4 (GMS Doze restricted) should reach 10 intents", 10, opened.size());

    // 5. Ungranted Deep Doze row navigates directly to Settings tab.
    activity.setEnvironmentExpanded(true);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE,
        SystemPushPolicy.evaluate(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE), false, false, false);
    activity.ui(R.id.envRowDeepDoze).performClick();
    assertEquals(R.id.nav_settings, activity.currentTab());
    activity.selectTab(R.id.nav_connection);
   });
   // Drain pause/resume and refresh callbacks queued by steps 1-5 before opening synthetic granted dialogs.
   awaitEnvironmentIdle();
   in.runOnMainSync(() -> {
    // 6a. Granted FREEZER_ONLY opens Play services freeze dialog; Close button dismisses without launching settings;
    // revoking access also dismisses it.
    simulatedAccess.set(true);
    activity.setEnvironmentExpanded(true);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, true, false, false);
    activity.ui(R.id.envRowGmsKeepAlive).performClick();
    assertNotNull("Expected GMS freezer explanation dialog", activity.activeEnvInfoDialog);
    assertTrue(activity.activeEnvInfoDialog.isShowing());
    TextView freezerMsg = activity.activeEnvInfoDialog.findViewById(android.R.id.message);
    assertEquals(c.getString(R.string.env_gms_freezer_dialog_body), freezerMsg.getText().toString());
    android.widget.Button freezerClose =
        activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE);
    assertNotNull(freezerClose);
    assertEquals(View.VISIBLE, freezerClose.getVisibility());
    assertEquals(c.getString(R.string.about_close_action), freezerClose.getText().toString());
    freezerClose.performClick();
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertNull("GMS freezer Close button must dismiss dialog", activity.activeEnvInfoDialog);
    assertEquals("GMS freezer Close button must not launch settings", 10, opened.size());

    activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, true, false, false);
    activity.ui(R.id.envRowGmsKeepAlive).performClick();
    assertNotNull("Expected GMS freezer explanation dialog", activity.activeEnvInfoDialog);
    // Revoking diagnostic access immediately dismisses stale privileged explanation dialog.
    simulatedAccess.set(false);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, false, false, false);
    assertNull("Revoking diagnostic access must dismiss GMS freezer dialog", activity.activeEnvInfoDialog);

    // 6b-1. Queued positive click must NOT launch settings if access is revoked and rendered before handler runs.
    simulatedAccess.set(true);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, true, false, false);
    activity.ui(R.id.envRowGmsKeepAlive).performClick();
    assertNotNull(activity.activeEnvInfoDialog);
    activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
    simulatedAccess.set(false);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, false, false, false);
    assertNull("Revoking access before callback runs must dismiss dialog", activity.activeEnvInfoDialog);
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertEquals("Queued positive callback after revocation must not launch settings", 10, opened.size());

    // 6b-2. Live revocation WITHOUT prior UI re-render must still block queued positive callback.
    simulatedAccess.set(true);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, true, false, false);
    activity.ui(R.id.envRowGmsKeepAlive).performClick();
    assertNotNull(activity.activeEnvInfoDialog);
    activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
    simulatedAccess.set(false);
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertNull(activity.activeEnvInfoDialog);
    assertEquals("Queued positive callback must re-check live access even before UI refreshes", 10, opened.size());

    // 6c. Normal FREEZER_ONLY positive click opens Play services battery settings.
    simulatedAccess.set(true);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, true, false, false);
    activity.ui(R.id.envRowGmsKeepAlive).performClick();
    assertNotNull(activity.activeEnvInfoDialog);
    activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertNull(activity.activeEnvInfoDialog);
    assertEquals("Step 6c (GMS freezer dialog positive button) should reach 11 intents", 11, opened.size());
    // 7a. Normal Deep Doze uses neutral single-button close explanation; state change to SHORTENED dismisses it.
    activity.selectTab(R.id.nav_connection);
    activity.setEnvironmentExpanded(true);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, normalDozePolicy, true, false, false);
    activity.ui(R.id.envRowDeepDoze).performClick();
    assertNotNull("Expected neutral Deep Doze info dialog", activity.activeEnvInfoDialog);
    TextView infoDozeMsg = activity.activeEnvInfoDialog.findViewById(android.R.id.message);
    assertEquals(c.getString(R.string.env_deep_doze_info_dialog_body), infoDozeMsg.getText().toString());
    android.widget.Button normalPositive =
        activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
    android.widget.Button normalNegative =
        activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE);
    android.widget.Button normalNeutral =
        activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
    assertNotNull(normalPositive);
    assertEquals(View.VISIBLE, normalPositive.getVisibility());
    assertEquals(c.getString(R.string.about_close_action), normalPositive.getText().toString());
    assertTrue("Deep Doze info dialog should not show a negative button",
        normalNegative == null || normalNegative.getVisibility() != View.VISIBLE);
    assertTrue("Deep Doze info dialog should not show a neutral button",
        normalNeutral == null || normalNeutral.getVisibility() != View.VISIBLE);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, true, false, false);
    assertNull("Deep Doze state change must dismiss dialog with outdated body", activity.activeEnvInfoDialog);

    // 7b. SHORTENED Deep Doze uses single-button close dialog and dismisses on access revocation.
    activity.ui(R.id.envRowDeepDoze).performClick();
    assertNotNull("Expected SHORTENED Deep Doze dialog", activity.activeEnvInfoDialog);
    TextView dozeMsg = activity.activeEnvInfoDialog.findViewById(android.R.id.message);
    assertEquals(c.getString(R.string.env_deep_doze_dialog_body), dozeMsg.getText().toString());
    android.widget.Button shortenedPositive =
        activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
    android.widget.Button shortenedNegative =
        activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE);
    android.widget.Button shortenedNeutral =
        activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
    assertNotNull(shortenedPositive);
    assertEquals(View.VISIBLE, shortenedPositive.getVisibility());
    assertEquals(c.getString(R.string.about_close_action), shortenedPositive.getText().toString());
    assertTrue("SHORTENED Deep Doze dialog should not show a negative button",
        shortenedNegative == null || shortenedNegative.getVisibility() != View.VISIBLE);
    assertTrue("SHORTENED Deep Doze dialog should not show a neutral button",
        shortenedNeutral == null || shortenedNeutral.getVisibility() != View.VISIBLE);
    simulatedAccess.set(false);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, false, false, false);
    assertNull("Revoking diagnostic access must dismiss Deep Doze dialog", activity.activeEnvInfoDialog);

    // 7c. Tapping Close dismisses the dialog and stays on the Connection tab without launching settings.
    simulatedAccess.set(true);
    activity.renderEnvironment(NetworkProbe.State.REACHABLE, advisoryPolicy, true, false, false);
    activity.ui(R.id.envRowDeepDoze).performClick();
    assertNotNull(activity.activeEnvInfoDialog);
    activity.activeEnvInfoDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertNull(activity.activeEnvInfoDialog);
    assertEquals("Step 7c should keep total settings intents at 11", 11, opened.size());
    assertEquals("Closing Deep Doze dialog must keep user on Connection tab",
        R.id.nav_connection, activity.currentTab());
   });

   assertEquals(11, opened.size());
   assertEquals(android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY, opened.get(0).getAction());
   assertEquals(android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY, opened.get(1).getAction());
   assertEquals(android.provider.Settings.ACTION_VPN_SETTINGS, opened.get(2).getAction());
   assertEquals(android.provider.Settings.ACTION_VPN_SETTINGS, opened.get(3).getAction());
   int[] gmsIntentIndices = { 4, 5, 8, 9, 10 };
   for (int idx : gmsIntentIndices) {
    Intent launched = opened.get(idx);
    if (gmsInstalled) {
     if (launched.getComponent() != null) {
      assertEquals("com.miui.securitycenter", launched.getComponent().getPackageName());
      assertEquals(SystemPushPolicy.GMS_PACKAGE, launched.getStringExtra("package_name"));
     } else {
      assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launched.getAction());
      assertEquals("package:" + SystemPushPolicy.GMS_PACKAGE, launched.getDataString());
     }
    } else {
     assertEquals(android.provider.Settings.ACTION_SYNC_SETTINGS, launched.getAction());
    }
   }
   assertEquals(android.provider.Settings.ACTION_SYNC_SETTINGS, opened.get(6).getAction());
   assertEquals(android.provider.Settings.ACTION_SYNC_SETTINGS, opened.get(7).getAction());
  } finally {
   EnhancedRuntime.periodicRefreshPausedForTest = false;
   PushRuntime.policySnapshot = previousSnapshot;
   in.removeMonitor(settingsMonitor);
   in.runOnMainSync(() -> {
    activity.envAccessChecker = () -> DirectGmsAccess.isReady(activity);
    activity.setEnvironmentExpanded(false);
    activity.selectTab(R.id.nav_connection);
   });
  }
 }
 private static CharSequence clickActionLabel(View view) {
  androidx.core.view.accessibility.AccessibilityNodeInfoCompat info =
      androidx.core.view.accessibility.AccessibilityNodeInfoCompat.obtain();
  androidx.core.view.ViewCompat.onInitializeAccessibilityNodeInfo(view, info);
  for (androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat a
      : info.getActionList()) {
   if (a.getId() == androidx.core.view.accessibility.AccessibilityNodeInfoCompat.ACTION_CLICK) {
    return a.getLabel();
   }
  }
  return null;
 }
 private void awaitEnvironmentIdle() {
  awaitProbeIdle();
  awaitEnhancedIdle();
  long deadline = android.os.SystemClock.elapsedRealtime() + 10_000L;
  while (PushRuntime.isDiagnosticsBusy() && android.os.SystemClock.elapsedRealtime() < deadline) {
   android.os.SystemClock.sleep(20L);
  }
  assertFalse("PushRuntime diagnostics did not become idle", PushRuntime.isDiagnosticsBusy());
  in.waitForIdleSync();
 }
 private void awaitProbeIdle() {
  PushRuntime.awaitProbeWorkerIdleForTest();
  long deadline = android.os.SystemClock.elapsedRealtime() + 10_000L;
  while (PushRuntime.busy() && android.os.SystemClock.elapsedRealtime() < deadline) {
   android.os.SystemClock.sleep(20L);
  }
  assertFalse("PushRuntime probe did not become idle", PushRuntime.busy());
 }
 private void awaitEnhancedIdle() {
  EnhancedRuntime.awaitWorkerIdleForTest();
  long deadline = android.os.SystemClock.elapsedRealtime() + 10_000L;
  while (EnhancedRuntime.isBusyForTest() && android.os.SystemClock.elapsedRealtime() < deadline) {
   android.os.SystemClock.sleep(20L);
  }
  assertFalse("EnhancedRuntime did not become idle", EnhancedRuntime.isBusyForTest());
 }
 private void awaitEnhancedCompletionSequence(int minSeq) {
  long deadline = android.os.SystemClock.elapsedRealtime() + 6_000L;
  while (EnhancedRuntime.completion().sequence() < minSeq
      && android.os.SystemClock.elapsedRealtime() < deadline) {
   android.os.SystemClock.sleep(20L);
  }
  assertTrue("EnhancedRuntime did not reach sequence " + minSeq,
      EnhancedRuntime.completion().sequence() >= minSeq);
  awaitEnhancedIdle();
 }
 private void awaitEnhancedCompletionResult(EnhancedStatus.Result expected) {
  long deadline = android.os.SystemClock.elapsedRealtime() + 6_000L;
  while (EnhancedRuntime.explicitCompletion().result() != expected
      && android.os.SystemClock.elapsedRealtime() < deadline) {
   android.os.SystemClock.sleep(20L);
  }
  assertEquals(expected, EnhancedRuntime.explicitCompletion().result());
  awaitEnhancedIdle();
 }
 private void awaitAnimatorsEnabled(boolean expected) {
  long deadline = android.os.SystemClock.elapsedRealtime() + 3000L;
  while (android.animation.ValueAnimator.areAnimatorsEnabled() != expected
      && android.os.SystemClock.elapsedRealtime() < deadline) {
   android.os.SystemClock.sleep(25L);
  }
  assertEquals("Unexpected ValueAnimator.areAnimatorsEnabled()", expected,
      android.animation.ValueAnimator.areAnimatorsEnabled());
 }
 private void awaitIconRotationNonZero() {
  final float[] angle = {0f};
  long deadline = android.os.SystemClock.elapsedRealtime() + 3000L;
  while (android.os.SystemClock.elapsedRealtime() < deadline) {
   in.runOnMainSync(() -> angle[0] = activity.toolbarRefreshIconRotationDegrees());
   if (angle[0] > 1f) return;
   android.os.SystemClock.sleep(20L);
  }
  assertTrue("Expected refresh icon drawable to spin beyond 0deg, got " + angle[0], angle[0] > 1f);
 }
 private void awaitIconRotationZero() {
  final float[] angle = {-1f};
  long deadline = android.os.SystemClock.elapsedRealtime() + 3000L;
  while (android.os.SystemClock.elapsedRealtime() < deadline) {
   in.runOnMainSync(() -> angle[0] = activity.toolbarRefreshIconRotationDegrees());
   if (Math.abs(angle[0]) < 0.001f) return;
   android.os.SystemClock.sleep(20L);
  }
  assertEquals("Expected refresh icon rotation to settle back to 0f", 0f, angle[0], 0.001f);
 }
 private void awaitToolbarRefreshStatus(int expectedVisibility, String expectedText) {
  final int[] vis = {-1};
  final AtomicReference<String> text = new AtomicReference<>();
  long deadline = android.os.SystemClock.elapsedRealtime() + 6_000L;
  while (android.os.SystemClock.elapsedRealtime() < deadline) {
   in.runOnMainSync(() -> {
    TextView statusView = activity.ui(R.id.toolbarRefreshStatus);
    vis[0] = statusView.getVisibility();
    text.set(statusView.getText().toString());
   });
   if (vis[0] == expectedVisibility && (expectedText == null || expectedText.equals(text.get()))) {
    return;
   }
   android.os.SystemClock.sleep(20L);
  }
  assertEquals("Unexpected toolbarRefreshStatus visibility", expectedVisibility, vis[0]);
  if (expectedText != null) {
   assertEquals("Unexpected toolbarRefreshStatus text", expectedText, text.get());
  }
 }
 private String readShellCommand(String command) throws Exception {
  try (android.os.ParcelFileDescriptor pfd = in.getUiAutomation().executeShellCommand(command);
       java.io.InputStream input = new android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd);
       java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
   byte[] buffer = new byte[1024];
   int count;
   while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
   return output.toString("UTF-8");
  }
 }
 static void awaitPickerRowMounted(ChooseAppsActivity picker, String tag) {
  Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
  final boolean[] state = {false, false};
  long deadline = android.os.SystemClock.elapsedRealtime() + 10_000L;
  while (android.os.SystemClock.elapsedRealtime() < deadline) {
   instrumentation.runOnMainSync(() -> {
    state[1] = picker.isFinishing() || picker.isDestroyed();
    if (state[1]) {
     state[0] = false;
     return;
    }
    androidx.recyclerview.widget.RecyclerView recycler = picker.ui(R.id.pickerRecycler);
    View row = recycler == null ? null : recycler.findViewWithTag(tag);
    state[0] = row != null && row.isShown() && row.getWidth() > 0 && row.getHeight() > 0;
   });
   if (state[1]) throw new AssertionError("ChooseAppsActivity finished before row mounted: " + tag);
   if (state[0]) {
    instrumentation.waitForIdleSync();
    return;
   }
   android.os.SystemClock.sleep(50);
  }
  throw new AssertionError("Picker row did not mount: " + tag);
 }
 private static Set<String> collectTexts(View root) {
  Set<String> texts = new HashSet<>();
  if (root instanceof TextView) {
   CharSequence text = ((TextView) root).getText();
   if (text != null) texts.add(text.toString());
  }
  if (root instanceof android.view.ViewGroup) {
   android.view.ViewGroup group = (android.view.ViewGroup) root;
   for (int i = 0; i < group.getChildCount(); i++) {
    texts.addAll(collectTexts(group.getChildAt(i)));
   }
  }
  return texts;
 }
 private static AppDiagnostics healthyRow(Context context, FcmAppScanner.AppEntry app,
     Set<String> whitelist, Set<String> lockedApps) throws Exception {
  AppDiagnostics row = new AppDiagnostics(context, app, whitelist, lockedApps);
  Field autostart = AppDiagnostics.class.getDeclaredField("autostart");
  autostart.setAccessible(true);
  autostart.set(row, AutostartStatusReader.Status.ENABLED);
  Field permission = AppDiagnostics.class.getDeclaredField("notificationPermission");
  permission.setAccessible(true);
  permission.set(row, Boolean.TRUE);
  Field stopped = AppDiagnostics.class.getDeclaredField("stopped");
  stopped.setAccessible(true);
  stopped.set(row, Boolean.FALSE);
  return row;
 }
 // Tile has no public SDK constructor. Build an empty Android 17 Parcelable fixture.
 static android.service.quicksettings.Tile emptyPlatformTile() {
  android.os.Parcel parcel=android.os.Parcel.obtain();
  try {
   parcel.writeByte((byte)0); // no icon
   parcel.writeByte((byte)0); // no click PendingIntent
   parcel.writeInt(android.service.quicksettings.Tile.STATE_INACTIVE);
   for(int i=0;i<5;i++) android.text.TextUtils.writeToParcel(null,parcel,0);
   parcel.setDataPosition(0);
   return android.service.quicksettings.Tile.CREATOR.createFromParcel(parcel);
  } finally { parcel.recycle(); }
 }
 static void awaitApps(MainActivity a) {
  try {
   Field awaiting = MainActivity.class.getDeclaredField("awaitingAppPolicy");
   Field scanning = MainActivity.class.getDeclaredField("scanning");
   awaiting.setAccessible(true);
   scanning.setAccessible(true);
   AtomicReference<Boolean> idle = new AtomicReference<>(false);
   AtomicReference<Boolean> destroyed = new AtomicReference<>(false);
   Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
   long deadline = android.os.SystemClock.elapsedRealtime() + 20_000L;
   while (android.os.SystemClock.elapsedRealtime() < deadline) {
    instrumentation.runOnMainSync(() -> {
     destroyed.set(a.isFinishing() || a.isDestroyed());
     try { idle.set(!awaiting.getBoolean(a) && !scanning.getBoolean(a)); }
     catch (IllegalAccessException e) { throw new AssertionError(e); }
    });
    if (destroyed.get()) throw new AssertionError("MainActivity finished before app scan completed");
    if (idle.get()) return;
    android.os.SystemClock.sleep(50);
   }
  } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
  throw new AssertionError("App scan did not complete");
 }
 static void showExamples(MainActivity a) {
  try {
   List<AppDiagnostics> examples = new ArrayList<>(); List<FcmAppScanner.AppEntry> apps = new ArrayList<>(); Set<String> chosen = new HashSet<>();
   String[] labels={"disabled","partial","unknown","enabled"};
   AutostartStatusReader.Status[] states={AutostartStatusReader.Status.DISABLED,AutostartStatusReader.Status.PARTIAL,AutostartStatusReader.Status.UNKNOWN,AutostartStatusReader.Status.ENABLED};
   for(int i=0;i<4;i++) {
    FcmAppScanner.AppEntry app=new FcmAppScanner.AppEntry("com.example."+labels[i],"Example "+labels[i],i!=2);
    AppDiagnostics row=new AppDiagnostics(a,app,Collections.emptySet());
    Field field=AppDiagnostics.class.getDeclaredField("autostart");field.setAccessible(true);field.set(row,states[i]);
    field=AppDiagnostics.class.getDeclaredField("inSystemList");field.setAccessible(true);field.set(row,i==3?Boolean.TRUE:null);
    field=AppDiagnostics.class.getDeclaredField("notificationPermission");field.setAccessible(true);field.set(row,null);
    apps.add(app);examples.add(row);chosen.add(app.packageName);
   }
   DiagnosticPreferences.selected(a,chosen);
   Field f=MainActivity.class.getDeclaredField("apps");f.setAccessible(true);f.set(a,apps);
   f=MainActivity.class.getDeclaredField("rows");f.setAccessible(true);f.set(a,examples);
   a.renderApps();
  } catch(Exception e) { throw new AssertionError(e); }
 }

 @Test public void appDetailsSheetRendersHyperOsRuntimeEvidenceScenariosAndClearsImmediatelyOnRevocation() {
  Boolean originalHyperOs = GmsFreezeGuard.hyperOsOverrideForTest;
  PushRuntime.PolicySnapshot originalPolicy = PushRuntime.policySnapshot;
  java.util.function.BooleanSupplier originalAccessChecker = activity.envAccessChecker;
  MainActivity.AppLauncher originalLauncher = activity.appLauncher;
  final String pkg = "com.example.evidence.app";
  final int uid = 10320;
  FcmAppScanner.AppEntry fcmEntry = new FcmAppScanner.AppEntry(pkg, "Evidence App", true);
  java.util.concurrent.atomic.AtomicInteger queryCount = new java.util.concurrent.atomic.AtomicInteger();
  try {
   // Move to Apps tab so Connection tab's 5s periodic refresh is inactive while counting queries.
   in.runOnMainSync(() -> ((BottomNavigationView) activity.ui(R.id.bottomNav)).setSelectedItemId(R.id.nav_apps));
   in.waitForIdleSync();

   // Default non-HyperOS / unauthorized: evidence card stays GONE.
   in.runOnMainSync(() -> {
    GmsFreezeGuard.hyperOsOverrideForTest = false;
    activity.envAccessChecker = () -> false;
    AppDiagnostics row = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
            Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
    activity.showApp(row);
    View root = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    assertEquals(View.GONE, root.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    activity.activeAppSheet.dismiss();
   });

   // Configure HyperOS + authorized + frozen UID 10320 + unacknowledged FCM broadcast for pkg.
   EnhancedRuntime.periodicRefreshPausedForTest = true;
   EnhancedRuntime.accessReadyForTest = true;
   EnhancedRuntime.queryRunnerForTest = () -> {
    queryCount.incrementAndGet();
    return new GmsConnectionState.QueryResult(
            EnhancedStatus.Result.CONNECTED,
            GmsConnectionState.Stability.NONE,
            Collections.singleton(pkg));
   };
   int seq1 = EnhancedRuntime.request(c, true);
   waitForExplicitEnhancedCompletion(seq1);
   int queriesAfterSeed = queryCount.get();

   long nowElapsed = android.os.SystemClock.elapsedRealtime();
   long currentGen = SystemPushDiagnostics.currentGeneration();
   SystemPushPolicy frozenSysPolicy = SystemPushPolicy.evaluate(
           Boolean.TRUE,
           Boolean.TRUE,
           Boolean.TRUE,
           new GreezerParser.Report(1, 10_000L, false, Collections.singleton(uid)),
           null);
   PushRuntime.PolicySnapshot expiredFreezeSnapshot = new PushRuntime.PolicySnapshot(
           new PushRuntime.AppPolicy(pkg, null),
           frozenSysPolicy,
           originalPolicy.revision() + 1,
           Math.max(1L, nowElapsed - SystemPushDiagnostics.GREEZER_CACHE_TTL_MS - 500L),
           currentGen);
   PushRuntime.PolicySnapshot wrongGenFreezeSnapshot = new PushRuntime.PolicySnapshot(
           new PushRuntime.AppPolicy(pkg, null),
           frozenSysPolicy,
           originalPolicy.revision() + 2,
           nowElapsed,
           currentGen + 1);
   PushRuntime.PolicySnapshot listedFrozenSnapshot = new PushRuntime.PolicySnapshot(
           new PushRuntime.AppPolicy(pkg, null),
           frozenSysPolicy,
           originalPolicy.revision() + 3,
           nowElapsed,
           currentGen);

   // Stale (>10s) or generation-mismatched freeze snapshot must never display as currently frozen.
   in.runOnMainSync(() -> {
    GmsFreezeGuard.hyperOsOverrideForTest = true;
    activity.envAccessChecker = () -> true;
    AppDiagnostics listedFrozen = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
            Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false);
    PushRuntime.policySnapshot = expiredFreezeSnapshot;
    activity.showApp(listedFrozen);
    assertEquals(View.GONE, activity.activeAppSheet.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    activity.activeAppSheet.dismiss();

    PushRuntime.policySnapshot = wrongGenFreezeSnapshot;
    activity.showApp(listedFrozen);
    assertEquals(View.GONE, activity.activeAppSheet.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    activity.activeAppSheet.dismiss();
   });

   // Scenario A: unlaunchable app hides the Open app button; launchable app shows it,
   // and launch failures (ActivityNotFoundException / SecurityException) show visible feedback inside the sheet.
   in.runOnMainSync(() -> {
    PushRuntime.policySnapshot = listedFrozenSnapshot;
    AppDiagnostics listedFrozen = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
            Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false);
    assertFalse(listedFrozen.needsAttention());
    activity.appLauncher = new MainActivity.AppLauncher() {
     @Override public boolean canLaunch(Context ctx, String p) { return false; }
     @Override public boolean launch(Context ctx, String p) { return false; }
    };
    activity.showApp(listedFrozen);
    View root = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    assertEquals(View.VISIBLE, root.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    assertEquals(c.getString(R.string.detail_evidence_listed_frozen_title),
            ((TextView) root.findViewById(R.id.detailRuntimeEvidenceTitle)).getText().toString());
    assertEquals(c.getString(R.string.detail_evidence_listed_frozen_body),
            ((TextView) root.findViewById(R.id.detailRuntimeEvidenceBody)).getText().toString());
    assertEquals(View.GONE, root.findViewById(R.id.detailRuntimeEvidenceActionBtn).getVisibility());
    activity.activeAppSheet.dismiss();

    // Launchable app whose startActivity throws ActivityNotFoundException then SecurityException:
    // HyperOsSettings.openTargetApplication catches both and the sheet shows visible feedback inside its window.
   });
   RuntimeException[] launchFailures = {
           new ActivityNotFoundException("missing"),
           new SecurityException("denied")
   };
   for (RuntimeException failure : launchFailures) {
    in.runOnMainSync(() -> {
     Context throwingCtx = new ContextWrapper(c) {
      @Override public void startActivity(Intent intent) { throw failure; }
     };
     activity.appLauncher = new MainActivity.AppLauncher() {
      @Override public boolean canLaunch(Context ctx, String p) {
       return HyperOsSettings.createLaunchApplicationIntent(c, c.getPackageName()) != null;
      }
      @Override public boolean launch(Context ctx, String p) {
       return HyperOsSettings.openTargetApplication(throwingCtx, c.getPackageName());
      }
     };
     AppDiagnostics listedFrozen = new AppDiagnostics(
             fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
             Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false);
     activity.showApp(listedFrozen);
     View sheetRoot = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
     View openBtn = sheetRoot.findViewById(R.id.detailRuntimeEvidenceActionBtn);
     assertEquals(View.VISIBLE, openBtn.getVisibility());
     openBtn.performClick();
    });
    waitUntilCondition(() -> {
     if (activity.activeAppSheet == null || activity.activeAppSheet.getWindow() == null) return false;
     VigilToast sheetToast = VigilToast.activeFor(activity.activeAppSheet);
     View sheetDecor = activity.activeAppSheet.getWindow().getDecorView();
     TextView toastText = sheetDecor.findViewById(R.id.vigilToastMessage);
     return sheetToast != null
             && sheetToast.getTone() == VigilToast.Tone.ERROR
             && toastText != null
             && toastText.isShown()
             && c.getString(R.string.detail_evidence_open_app_failed).equals(toastText.getText().toString());
    }, 3000L);
    in.runOnMainSync(() -> activity.activeAppSheet.dismiss());
   }

   // Opening app details or refreshing apps must not trigger extra GMS dumpsys reads.
   in.runOnMainSync(() -> {
    activity.ui(R.id.scanFcmAppsBtn).performClick();
   });
   awaitApps(activity);
   in.waitForIdleSync();
   assertEquals("App details and app scan must not add extra GMS dumpsys reads",
           queriesAfterSeed, queryCount.get());

   // Policy list becoming unknown (whitelist == null) hides Scenario A and its button immediately via stateListener
   // without waiting for a full app rescan.
   in.runOnMainSync(() -> {
    activity.appLauncher = new MainActivity.AppLauncher() {
     @Override public boolean canLaunch(Context ctx, String p) { return true; }
     @Override public boolean launch(Context ctx, String p) { return false; }
    };
    long freshNow = android.os.SystemClock.elapsedRealtime();
    PushRuntime.PolicySnapshot freshListed = new PushRuntime.PolicySnapshot(
            new PushRuntime.AppPolicy(pkg, null),
            frozenSysPolicy,
            listedFrozenSnapshot.revision() + 1,
            freshNow,
            SystemPushDiagnostics.currentGeneration());
    PushRuntime.policySnapshot = freshListed;
    AppDiagnostics listedFrozen = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
            Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false);
    activity.showApp(listedFrozen);
    View root = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    assertEquals(View.VISIBLE, root.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    assertEquals(View.VISIBLE, root.findViewById(R.id.detailRuntimeEvidenceActionBtn).getVisibility());

    PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
            new PushRuntime.AppPolicy(null, null),
            frozenSysPolicy,
            freshListed.revision() + 1,
            freshNow,
            SystemPushDiagnostics.currentGeneration());
    PushRuntime.signal();
   });
   waitUntilCondition(() -> activity.activeAppSheet != null
           && activity.activeAppSheet.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility() == View.GONE, 3000L);
   in.runOnMainSync(() -> {
    View root = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    assertEquals(View.GONE, root.findViewById(R.id.detailRuntimeEvidenceActionBtn).getVisibility());
    assertEquals(c.getString(R.string.list_label, c.getString(R.string.unknown_state)),
            ((TextView) root.findViewById(R.id.detailList)).getText().toString());
    activity.activeAppSheet.dismiss();

    // Opening from a stale adapter-bound row reference when rows holds a newer instance for the
    // same package and the live policy whitelist has turned null must still resolve Unknown and hide Scenario A.
    AppDiagnostics scannedNewRow = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
            Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false);
    AppDiagnostics staleBoundRow = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
            Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false);
    try {
     Field rowsField = MainActivity.class.getDeclaredField("rows");
     rowsField.setAccessible(true);
     rowsField.set(activity, new ArrayList<>(Collections.singletonList(scannedNewRow)));
    } catch (ReflectiveOperationException e) {
     throw new AssertionError(e);
    }
    PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
            new PushRuntime.AppPolicy(null, null),
            frozenSysPolicy,
            listedFrozenSnapshot.revision() + 2,
            android.os.SystemClock.elapsedRealtime(),
            SystemPushDiagnostics.currentGeneration());
    activity.showApp(staleBoundRow);
    View staleOpenRoot = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    assertEquals(View.GONE, staleOpenRoot.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    assertEquals(View.GONE, staleOpenRoot.findViewById(R.id.detailRuntimeEvidenceActionBtn).getVisibility());
    assertEquals(c.getString(R.string.list_label, c.getString(R.string.unknown_state)),
            ((TextView) staleOpenRoot.findViewById(R.id.detailList)).getText().toString());
    activity.activeAppSheet.dismiss();
   });

   // Staying on the sheet automatically hides an expiring freeze snapshot on its monotonic deadline without new dumpsys.
   in.runOnMainSync(() -> {
    long soonExpireMeasured = android.os.SystemClock.elapsedRealtime()
            - (SystemPushDiagnostics.GREEZER_CACHE_TTL_MS - 180L);
    PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
            new PushRuntime.AppPolicy(pkg, null),
            frozenSysPolicy,
            listedFrozenSnapshot.revision() + 3,
            soonExpireMeasured,
            SystemPushDiagnostics.currentGeneration());
    AppDiagnostics listedFrozen = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
            Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false);
    activity.showApp(listedFrozen);
    assertEquals(View.VISIBLE, activity.activeAppSheet.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
   });
   waitUntilCondition(() -> activity.activeAppSheet != null
           && activity.activeAppSheet.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility() == View.GONE, 3000L);
   in.runOnMainSync(() -> {
    View root = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    assertEquals("", ((TextView) root.findViewById(R.id.detailRuntimeEvidenceTitle)).getText().toString());
    assertEquals("", ((TextView) root.findViewById(R.id.detailRuntimeEvidenceBody)).getText().toString());
    activity.activeAppSheet.dismiss();
   });

   // Scenario B1 (unlisted + frozen + unacked), then revocation via GuardApplication AppOps callback clears automatically.
   in.runOnMainSync(() -> {
    long freshNow = android.os.SystemClock.elapsedRealtime();
    PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
            new PushRuntime.AppPolicy("", null),
            frozenSysPolicy,
            listedFrozenSnapshot.revision() + 4,
            freshNow,
            SystemPushDiagnostics.currentGeneration());
    AppDiagnostics unlisted = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
            Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
    activity.showApp(unlisted);
    View root = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    assertEquals(View.VISIBLE, root.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    assertEquals(c.getString(R.string.detail_evidence_unlisted_both_title),
            ((TextView) root.findViewById(R.id.detailRuntimeEvidenceTitle)).getText().toString());
    assertEquals(c.getString(R.string.detail_evidence_unlisted_both_body),
            ((TextView) root.findViewById(R.id.detailRuntimeEvidenceBody)).getText().toString());
    assertEquals(View.GONE, root.findViewById(R.id.detailRuntimeEvidenceActionBtn).getVisibility());

    // Simulate real AppOps revocation path via GuardApplication.onUsageAccessModeChanged.
    EnhancedRuntime.accessReadyForTest = false;
    activity.envAccessChecker = () -> false;
    GuardApplication.onUsageAccessModeChanged(c);
   });
   waitUntilCondition(() -> activity.activeAppSheet != null
           && activity.activeAppSheet.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility() == View.GONE, 3000L);
   in.runOnMainSync(() -> {
    View root = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    assertEquals("", ((TextView) root.findViewById(R.id.detailRuntimeEvidenceTitle)).getText().toString());
    assertEquals("", ((TextView) root.findViewById(R.id.detailRuntimeEvidenceBody)).getText().toString());
    activity.activeAppSheet.dismiss();
   });

   // Re-grant and verify B3 (unacked only) + automatic clear after subsequent successful broadcast
   // + frozen-only unlisted app (e.g., Gmail) stays hidden + force-stopped stays hidden + watch toggle before appsLoaded.
   EnhancedRuntime.accessReadyForTest = true;
   int seq2 = EnhancedRuntime.request(c, true);
   waitForExplicitEnhancedCompletion(seq2);

   in.runOnMainSync(() -> {
    activity.envAccessChecker = () -> true;
    SystemPushPolicy unfrozenSysPolicy = SystemPushPolicy.evaluate(
            Boolean.TRUE, Boolean.TRUE, Boolean.TRUE,
            new GreezerParser.Report(0, null, false, Collections.emptySet()), null);
    PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
            new PushRuntime.AppPolicy("", null),
            unfrozenSysPolicy,
            listedFrozenSnapshot.revision() + 5,
            android.os.SystemClock.elapsedRealtime(),
            SystemPushDiagnostics.currentGeneration());
    AppDiagnostics unlisted = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
            Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
    activity.showApp(unlisted);
    View b3Root = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    assertEquals(View.VISIBLE, b3Root.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    assertEquals(c.getString(R.string.detail_evidence_unlisted_unacked_title),
            ((TextView) b3Root.findViewById(R.id.detailRuntimeEvidenceTitle)).getText().toString());
    assertEquals(c.getString(R.string.detail_evidence_unlisted_unacked_body),
            ((TextView) b3Root.findViewById(R.id.detailRuntimeEvidenceBody)).getText().toString());
   });

   // Subsequent successful broadcast clears B3 automatically via PushRuntime.signal().
   EnhancedRuntime.queryRunnerForTest = () -> new GmsConnectionState.QueryResult(
           EnhancedStatus.Result.CONNECTED,
           GmsConnectionState.Stability.NONE,
           Collections.emptySet());
   int seq3 = EnhancedRuntime.request(c, true);
   waitForExplicitEnhancedCompletion(seq3);
   waitUntilCondition(() -> activity.activeAppSheet != null
           && activity.activeAppSheet.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility() == View.GONE, 3000L);

   in.runOnMainSync(() -> {
    activity.activeAppSheet.dismiss();

    // Unlisted app that is merely frozen with no unacknowledged FCM broadcast (e.g., Gmail) stays hidden.
    PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
            new PushRuntime.AppPolicy("", null),
            frozenSysPolicy,
            listedFrozenSnapshot.revision() + 6,
            android.os.SystemClock.elapsedRealtime(),
            SystemPushDiagnostics.currentGeneration());
    AppDiagnostics unlistedFrozenOnly = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
            Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
    activity.showApp(unlistedFrozenOnly);
    assertEquals(View.GONE, activity.activeAppSheet.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    activity.activeAppSheet.dismiss();

    // Force-stopped app suppresses runtime evidence card even if listed and frozen.
    AppDiagnostics stoppedRow = new AppDiagnostics(
            fcmEntry, uid, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
            Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, false);
    activity.showApp(stoppedRow);
    assertEquals(View.GONE, activity.activeAppSheet.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    activity.activeAppSheet.dismiss();

    // Toggling Watch before initial app scan finishes still rebinds detailWatchBtn cleanly.
    try {
     Field loadedField = MainActivity.class.getDeclaredField("appsLoaded");
     loadedField.setAccessible(true);
     loadedField.setBoolean(activity, false);
     Field rowsField = MainActivity.class.getDeclaredField("rows");
     rowsField.setAccessible(true);
     rowsField.set(activity, Collections.emptyList());
    } catch (ReflectiveOperationException e) {
     throw new AssertionError(e);
    }
    activity.showApp(unlistedFrozenOnly);
    Button watchBtn = activity.activeAppSheet.findViewById(R.id.detailWatchBtn);
    assertEquals(c.getString(R.string.watch_this_app), watchBtn.getText().toString());
    watchBtn.performClick();
    assertEquals(c.getString(R.string.unwatch_this_app), watchBtn.getText().toString());
    assertTrue(DiagnosticPreferences.selected(c).contains(pkg));
    activity.activeAppSheet.dismiss();
   });
  } finally {
   in.runOnMainSync(() -> {
    if (activity.activeAppSheet != null && activity.activeAppSheet.isShowing()) {
     activity.activeAppSheet.dismiss();
    }
    GmsFreezeGuard.hyperOsOverrideForTest = originalHyperOs;
    PushRuntime.policySnapshot = originalPolicy;
    activity.envAccessChecker = originalAccessChecker;
    activity.appLauncher = originalLauncher;
    EnhancedRuntime.resetForTest();
   });
  }
 }

 private void waitForExplicitEnhancedCompletion(int targetSeq) {
  long deadline = android.os.SystemClock.elapsedRealtime() + 5000L;
  while (android.os.SystemClock.elapsedRealtime() < deadline) {
   if (EnhancedRuntime.explicitCompletion().sequence() >= targetSeq) {
    in.waitForIdleSync();
    return;
   }
   android.os.SystemClock.sleep(20);
  }
  fail("Timed out waiting for EnhancedRuntime explicit completion >= " + targetSeq
          + " (actual=" + EnhancedRuntime.explicitCompletion().sequence() + ")");
 }

 private void waitUntilCondition(java.util.function.BooleanSupplier condition, long timeoutMs) {
  long deadline = android.os.SystemClock.elapsedRealtime() + timeoutMs;
  while (android.os.SystemClock.elapsedRealtime() < deadline) {
   boolean[] matched = { false };
   in.runOnMainSync(() -> matched[0] = condition.getAsBoolean());
   if (matched[0]) return;
   android.os.SystemClock.sleep(25);
  }
  fail("Condition not satisfied within " + timeoutMs + "ms");
 }

 @Test public void appDetailsRuntimeEvidenceCardDoesNotClipOrEllipsizeAcrossLocalesOnCompactLargeFontScreen() {
  Locale[] locales = { Locale.US, Locale.SIMPLIFIED_CHINESE, Locale.TRADITIONAL_CHINESE };
  int[][] scenarios = {
          { R.string.detail_evidence_listed_frozen_title, R.string.detail_evidence_listed_frozen_body, View.VISIBLE },
          { R.string.detail_evidence_unlisted_both_title, R.string.detail_evidence_unlisted_both_body, View.GONE },
          { R.string.detail_evidence_unlisted_unacked_title, R.string.detail_evidence_unlisted_unacked_body, View.GONE }
  };
  for (Locale locale : locales) {
   android.content.res.Configuration config = new android.content.res.Configuration(c.getResources().getConfiguration());
   config.setLocale(locale);
   config.screenWidthDp = 320;
   config.smallestScreenWidthDp = 320;
   config.fontScale = 1.3f;
   Context compact = c.createConfigurationContext(config);
   compact.setTheme(R.style.AppTheme);
   int widthPx = Math.round(320 * compact.getResources().getDisplayMetrics().density);

   View root = android.view.LayoutInflater.from(compact).inflate(R.layout.bottom_sheet_app_details, null);
   View card = root.findViewById(R.id.detailRuntimeEvidenceCard);
   TextView title = root.findViewById(R.id.detailRuntimeEvidenceTitle);
   TextView body = root.findViewById(R.id.detailRuntimeEvidenceBody);
   Button actionBtn = root.findViewById(R.id.detailRuntimeEvidenceActionBtn);
   TextView policyHint = root.findViewById(R.id.detailDozeHint);

   for (int[] scenario : scenarios) {
    card.setVisibility(View.VISIBLE);
    title.setText(scenario[0]);
    body.setText(scenario[1]);
    actionBtn.setVisibility(scenario[2]);
    root.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    root.layout(0, 0, widthPx, root.getMeasuredHeight());

    assertTrue("Card width overflow for " + locale, card.getMeasuredWidth() <= widthPx);
    assertNoEllipsisCompact(locale, title);
    assertNoEllipsisCompact(locale, body);
    assertNoEllipsisCompact(locale, policyHint);
    if (scenario[2] == View.VISIBLE) {
     assertNoEllipsisCompact(locale, actionBtn);
    }
   }
  }
 }

 private static void assertNoEllipsisCompact(Locale locale, TextView view) {
  assertNotNull("Expected measured layout for " + locale, view.getLayout());
  assertTrue("Expected non-empty text for " + locale, view.getText().length() > 0);
  int lines = view.getLayout().getLineCount();
  assertTrue("Expected at least one line for " + locale, lines > 0);
  for (int i = 0; i < lines; i++) {
   assertEquals("Unexpected ellipsis in " + locale + " line " + i + ": " + view.getText(),
           0, view.getLayout().getEllipsisCount(i));
  }
 }

 @Test public void stabilityGuidanceCoversAllDisconnectReasonsWithoutAlteringCardCount() {
  Object[][] cases = {
      { "IO_FIN", R.string.fcm_guidance_connection_closed },
      { "ECONNRESET", R.string.fcm_guidance_connection_reset },
      { "IO_CONNECT", R.string.fcm_guidance_connect_failed },
      { "HEARTBEAT_ACK_TIMEOUT", R.string.fcm_guidance_heartbeat_timeout },
      { "CONNECTION_REFUSED_REMOTELY", R.string.fcm_guidance_connection_refused },
      { "SOCKET_TIMEOUT", R.string.fcm_guidance_network_timeout },
      { "NETWORK_LOST", R.string.fcm_guidance_network_unavailable },
      { "SSL_HANDSHAKE", R.string.fcm_guidance_tls_failed },
      { "DNS_FAILURE", R.string.fcm_guidance_dns_failed },
      { "AUTH_FAILED", R.string.fcm_guidance_auth_failed },
      { "IO_ERROR", R.string.fcm_guidance_io_interrupted },
      { "CUSTOM_GMS_CODE", R.string.fcm_guidance_unknown_error }
  };
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_connection);
   android.view.ViewGroup cardsContainer = activity.ui(R.id.connectionCardsContainer);
   assertEquals(3, cardsContainer.getChildCount());
   TextView guidanceText = activity.ui(R.id.stabilityGuidanceText);
   long nowWall = System.currentTimeMillis();
   long nowElapsed = android.os.SystemClock.elapsedRealtime();
   for (Object[] testCase : cases) {
    String rawCode = (String) testCase[0];
    int expectedGuidanceRes = (Integer) testCase[1];
    GmsConnectionState.Stability stability = new GmsConnectionState.Stability("1:15:00", 3, 95, rawCode);
    activity.renderEnhanced(new EnhancedStatus.Snapshot(
        EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, nowWall, nowElapsed, stability));
    assertEquals(View.VISIBLE, guidanceText.getVisibility());
    assertEquals(c.getString(expectedGuidanceRes), guidanceText.getText().toString());
    assertTrue(guidanceText.getText().length() > 0);
    assertEquals(3, cardsContainer.getChildCount());
   }
   activity.renderConnection();
  });

  // Compact 320dp + 1.3x font scale layout check across all 3 locales for disconnect guidance text.
  Locale[] locales = { Locale.US, Locale.SIMPLIFIED_CHINESE, Locale.TRADITIONAL_CHINESE };
  for (Locale locale : locales) {
   android.content.res.Configuration config = new android.content.res.Configuration(c.getResources().getConfiguration());
   config.setLocale(locale);
   config.screenWidthDp = 320;
   config.smallestScreenWidthDp = 320;
   config.fontScale = 1.3f;
   Context compact = c.createConfigurationContext(config);
   compact.setTheme(R.style.AppTheme);
   int widthPx = Math.round(320 * compact.getResources().getDisplayMetrics().density);

   View root = android.view.LayoutInflater.from(compact).inflate(R.layout.tab_connection, null);
   View stabilityCard = root.findViewById(R.id.stabilityCard);
   View reasonDivider = root.findViewById(R.id.stabilityReasonDivider);
   TextView reasonText = root.findViewById(R.id.stabilityReasonText);
   TextView guidanceView = root.findViewById(R.id.stabilityGuidanceText);
   stabilityCard.setVisibility(View.VISIBLE);
   reasonDivider.setVisibility(View.VISIBLE);
   reasonText.setVisibility(View.VISIBLE);
   guidanceView.setVisibility(View.VISIBLE);
   reasonText.setText(compact.getString(R.string.fcm_stability_main_reason,
       compact.getString(R.string.fcm_error_connection_reset)));
   for (Object[] testCase : cases) {
    guidanceView.setText((Integer) testCase[1]);
    root.measure(
        View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    root.layout(0, 0, widthPx, root.getMeasuredHeight());
    assertTrue("Stability card width overflow for " + locale, stabilityCard.getMeasuredWidth() <= widthPx);
    assertNoEllipsisCompact(locale, reasonText);
    assertNoEllipsisCompact(locale, guidanceView);
   }
  }
 }

 @Test public void appsAttentionFilterCombinesWithShowAllEmptyStatesSortingAndRecreation() throws Exception {
  in.runOnMainSync(() -> {
   try {
    Field rowsField = MainActivity.class.getDeclaredField("rows");
    rowsField.setAccessible(true);
    Field appsLoadedField = MainActivity.class.getDeclaredField("appsLoaded");
    appsLoadedField.setAccessible(true);

    FcmAppScanner.AppEntry wMultiApp = new FcmAppScanner.AppEntry("com.example.wmulti", "Zeta Multi", true);
    FcmAppScanner.AppEntry wPartialApp = new FcmAppScanner.AppEntry("com.example.wpartial", "Alpha Partial", false);
    FcmAppScanner.AppEntry wHealthyApp = new FcmAppScanner.AppEntry("com.example.whealthy", "Beta Healthy", true);
    FcmAppScanner.AppEntry uMultiApp = new FcmAppScanner.AppEntry("com.example.umulti", "AAA Unwatched", true);
    FcmAppScanner.AppEntry uHealthyApp = new FcmAppScanner.AppEntry("com.example.uhealthy", "AAB Healthy", true);

    AppDiagnostics wMulti = new AppDiagnostics(
        wMultiApp, AutostartStatusReader.Status.DISABLED, Boolean.TRUE,
        Boolean.FALSE, Boolean.TRUE, Boolean.TRUE, Boolean.TRUE, false);
    AppDiagnostics wPartial = new AppDiagnostics(
        wPartialApp, AutostartStatusReader.Status.PARTIAL, Boolean.FALSE,
        Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
    AppDiagnostics wHealthy = new AppDiagnostics(
        wHealthyApp, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
        Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
    AppDiagnostics uMulti = new AppDiagnostics(
        uMultiApp, AutostartStatusReader.Status.DISABLED, Boolean.FALSE,
        Boolean.FALSE, Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, false);
    AppDiagnostics uHealthy = new AppDiagnostics(
        uHealthyApp, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
        Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);

    Set<String> watched = new HashSet<>(Arrays.asList(
        wMultiApp.packageName, wPartialApp.packageName, wHealthyApp.packageName));
    DiagnosticPreferences.selected(c, watched);
    appsLoadedField.setBoolean(activity, true);
    rowsField.set(activity, Arrays.asList(uHealthy, wHealthy, uMulti, wPartial, wMulti));
    activity.selectTab(R.id.nav_apps);
    activity.renderApps();

    com.google.android.material.button.MaterialButton attentionBtn = activity.ui(R.id.attentionFilterBtn);
    com.google.android.material.button.MaterialButton showAllBtn = activity.ui(R.id.showAllBtn);
    TextView countsText = activity.ui(R.id.fcmAppsStatusText);
    TextView emptyText = activity.ui(R.id.noChosenText);
    AppListAdapter adapter = activity.appAdapter;

    // 1) Default: watched + unfiltered
    assertTrue(attentionBtn.isCheckable());
    assertFalse(attentionBtn.isChecked());
    assertNull(attentionBtn.getIcon());
    assertEquals(c.getString(R.string.all_apps), showAllBtn.getText().toString());
    assertEquals(3, adapter.getItemCount());
    assertEquals("com.example.wmulti", adapter.row(0).app.packageName);
    assertEquals("com.example.wpartial", adapter.row(1).app.packageName);
    assertEquals("com.example.whealthy", adapter.row(2).app.packageName);
    assertEquals(c.getString(R.string.apps_counts, 5, 4, 3, 1, 1, 1, 0), countsText.getText().toString());
    assertEquals(View.GONE, emptyText.getVisibility());

    // 2) Watched + attentionOnly: strictly matches watched attention count and excludes unlisted healthy app
    attentionBtn.performClick();
    assertTrue(attentionBtn.isChecked());
    assertNotNull("Checked filter button must show leading check icon", attentionBtn.getIcon());
    int expectedActiveBg = com.google.android.material.color.MaterialColors.getColor(
        attentionBtn, com.google.android.material.R.attr.colorSecondaryContainer);
    assertNotNull(attentionBtn.getBackgroundTintList());
    assertEquals(expectedActiveBg, attentionBtn.getBackgroundTintList().getColorForState(
        attentionBtn.getDrawableState(), 0));
    assertEquals(2, adapter.getItemCount());
    assertEquals("com.example.wmulti", adapter.row(0).app.packageName);
    assertEquals("com.example.wpartial", adapter.row(1).app.packageName);
    assertEquals(c.getString(R.string.apps_counts_attention_filtered, 2, 5, 4, 3, 0, 1, 1, 0),
        countsText.getText().toString());
    BottomNavigationView nav = activity.ui(R.id.bottomNav);
    BadgeDrawable badge = nav.getBadge(R.id.nav_apps);
    assertNotNull(badge);
    assertEquals(c.getString(R.string.watched_attention_count, 2), String.valueOf(badge.getContentDescription()));

    // 3) All + attentionOnly: watched attention items precede unwatched even with equal severity
    showAllBtn.performClick();
    assertEquals(c.getString(R.string.watched_apps), showAllBtn.getText().toString());
    assertEquals(3, adapter.getItemCount());
    assertEquals("com.example.wmulti", adapter.row(0).app.packageName);
    assertEquals("com.example.wpartial", adapter.row(1).app.packageName);
    assertEquals("com.example.umulti", adapter.row(2).app.packageName);
    assertEquals(c.getString(R.string.apps_counts_attention_filtered, 3, 5, 4, 3, 0, 2, 1, 0),
        countsText.getText().toString());

    // 4) All + unfiltered: attention group then neutral group, watched first within each
    attentionBtn.performClick();
    assertFalse(attentionBtn.isChecked());
    assertNull(attentionBtn.getIcon());
    assertEquals(5, adapter.getItemCount());
    assertEquals("com.example.wmulti", adapter.row(0).app.packageName);
    assertEquals("com.example.wpartial", adapter.row(1).app.packageName);
    assertEquals("com.example.umulti", adapter.row(2).app.packageName);
    assertEquals("com.example.whealthy", adapter.row(3).app.packageName);
    assertEquals("com.example.uhealthy", adapter.row(4).app.packageName);

    // 5) Empty states: all_apps_no_attention, apps_empty, watched_apps_no_attention, no_chosen
    rowsField.set(activity, Arrays.asList(wHealthy, uHealthy));
    attentionBtn.performClick(); // showAll=true, attentionOnly=true
    assertEquals(0, adapter.getItemCount());
    assertEquals(View.VISIBLE, emptyText.getVisibility());
    assertEquals(c.getString(R.string.all_apps_no_attention), emptyText.getText().toString());

    rowsField.set(activity, Collections.emptyList());
    activity.renderApps();
    assertEquals(View.VISIBLE, emptyText.getVisibility());
    assertEquals(c.getString(R.string.apps_empty), emptyText.getText().toString());

    rowsField.set(activity, Arrays.asList(wHealthy, uHealthy));
    showAllBtn.performClick(); // showAll=false, attentionOnly=true
    assertEquals(0, adapter.getItemCount());
    assertEquals(View.VISIBLE, emptyText.getVisibility());
    assertEquals(c.getString(R.string.watched_apps_no_attention), emptyText.getText().toString());

    DiagnosticPreferences.selected(c, Collections.emptySet());
    activity.renderApps();
    assertEquals(View.VISIBLE, emptyText.getVisibility());
    assertEquals(c.getString(R.string.no_chosen), emptyText.getText().toString());

    // 6) Deterministic 30-row synthetic catalog: verify scroll away from top, same-frame reset safety,
    // and unconditional scroll state save/restore under attentionOnly=true.
    List<AppDiagnostics> manyAttention = new ArrayList<>();
    for (int i = 0; i < 30; i++) {
     FcmAppScanner.AppEntry entry = new FcmAppScanner.AppEntry(
         String.format(Locale.ROOT, "com.example.att%02d", i),
         String.format(Locale.ROOT, "Attention %02d", i), true);
     manyAttention.add(new AppDiagnostics(
         entry, AutostartStatusReader.Status.DISABLED, Boolean.TRUE,
         Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false));
    }
    showAllBtn.performClick(); // showAll=true, attentionOnly=true
    rowsField.set(activity, manyAttention);
    activity.renderApps();
   } catch (Exception e) { throw new AssertionError(e); }
  });
  in.waitForIdleSync();

  java.util.concurrent.atomic.AtomicInteger savedPosition = new java.util.concurrent.atomic.AtomicInteger();
  java.util.concurrent.atomic.AtomicInteger savedOffset = new java.util.concurrent.atomic.AtomicInteger();
  AtomicReference<android.os.Bundle> savedWithScroll = new AtomicReference<>();
  in.runOnMainSync(() -> {
   androidx.recyclerview.widget.LinearLayoutManager layout = (androidx.recyclerview.widget.LinearLayoutManager)
       ((androidx.recyclerview.widget.RecyclerView) activity.ui(R.id.scroll)).getLayoutManager();
   layout.scrollToPositionWithOffset(20, -40);
  });
  in.waitForIdleSync();
  in.runOnMainSync(() -> {
   androidx.recyclerview.widget.LinearLayoutManager layout = (androidx.recyclerview.widget.LinearLayoutManager)
       ((androidx.recyclerview.widget.RecyclerView) activity.ui(R.id.scroll)).getLayoutManager();
   int pos = layout.findFirstVisibleItemPosition();
   assertTrue("Expected deterministic list to scroll away from top; pos=" + pos, pos >= 10);
   View anchor = layout.findViewByPosition(pos);
   assertNotNull(anchor);
   savedPosition.set(pos);
   savedOffset.set(layout.getDecoratedTop(anchor));

   android.os.Bundle bundle = new android.os.Bundle();
   activity.onSaveInstanceState(bundle);
   assertTrue(bundle.getBoolean("show_all"));
   assertTrue(bundle.getBoolean("attention_only"));
   assertTrue("Scrolled list state must be saved", bundle.containsKey("list_state"));
   savedWithScroll.set(bundle);

   // Same-frame filter click before layout pass must NOT persist stale pre-toggle scroll anchor.
   activity.ui(R.id.attentionFilterBtn).performClick();
   android.os.Bundle sameFrame = new android.os.Bundle();
   activity.onSaveInstanceState(sameFrame);
   assertFalse(sameFrame.getBoolean("attention_only"));
   assertFalse("Same-frame save after filter toggle must drop stale scroll anchor",
       sameFrame.containsKey("list_state"));
   // Re-enable attention filter for recreation check.
   activity.ui(R.id.attentionFilterBtn).performClick();
  });
  in.waitForIdleSync();

  Instrumentation.ActivityMonitor monitor = in.addMonitor(MainActivity.class.getName(), null, false);
  try {
   in.runOnMainSync(activity::recreate);
   Activity replacement = in.waitForMonitorWithTimeout(monitor, 10000);
   assertTrue("Expected recreated MainActivity", replacement instanceof MainActivity);
   activity = (MainActivity) replacement;
   awaitApps(activity);
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    try {
     com.google.android.material.button.MaterialButton attentionBtn = activity.ui(R.id.attentionFilterBtn);
     com.google.android.material.button.MaterialButton showAllBtn = activity.ui(R.id.showAllBtn);
     assertEquals(R.id.nav_apps, activity.currentTab());
     assertEquals(c.getString(R.string.watched_apps), showAllBtn.getText().toString());
     assertTrue(attentionBtn.isChecked());
     assertNotNull(attentionBtn.getIcon());
     int expectedActiveBg = com.google.android.material.color.MaterialColors.getColor(
         attentionBtn, com.google.android.material.R.attr.colorSecondaryContainer);
     assertEquals(expectedActiveBg, attentionBtn.getBackgroundTintList().getColorForState(
         attentionBtn.getDrawableState(), 0));

     // Deterministically restore the saved 30-row list state on the recreated activity.
     List<AppDiagnostics> manyAttention = new ArrayList<>();
     for (int i = 0; i < 30; i++) {
      FcmAppScanner.AppEntry entry = new FcmAppScanner.AppEntry(
          String.format(Locale.ROOT, "com.example.att%02d", i),
          String.format(Locale.ROOT, "Attention %02d", i), true);
      manyAttention.add(new AppDiagnostics(
          entry, AutostartStatusReader.Status.DISABLED, Boolean.TRUE,
          Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false));
     }
     Field rowsField = MainActivity.class.getDeclaredField("rows");
     rowsField.setAccessible(true);
     Field appsLoadedField = MainActivity.class.getDeclaredField("appsLoaded");
     appsLoadedField.setAccessible(true);
     Field restoredField = MainActivity.class.getDeclaredField("restoredListState");
     restoredField.setAccessible(true);
     restoredField.set(activity, androidx.core.os.BundleCompat.getParcelable(
         savedWithScroll.get(), "list_state", android.os.Parcelable.class));
     appsLoadedField.setBoolean(activity, true);
     rowsField.set(activity, manyAttention);
     activity.renderApps();
    } catch (Exception e) { throw new AssertionError(e); }
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.LinearLayoutManager layout = (androidx.recyclerview.widget.LinearLayoutManager)
        ((androidx.recyclerview.widget.RecyclerView) activity.ui(R.id.scroll)).getLayoutManager();
    int pos = layout.findFirstVisibleItemPosition();
    View anchor = layout.findViewByPosition(pos);
    assertNotNull("Expected restored visible anchor view", anchor);
    assertEquals("Visible item must match saved anchor", savedPosition.get(), pos);
    assertEquals("Offset must match saved anchor", savedOffset.get(), layout.getDecoratedTop(anchor));
   });
  } finally {
   in.removeMonitor(monitor);
  }
 }

 @Test public void appsListRowsRenderCalmRuntimeEvidenceBadgesExpireAndClearOnRevocation() throws Exception {
  Boolean originalHyperOs = GmsFreezeGuard.hyperOsOverrideForTest;
  PushRuntime.PolicySnapshot originalPolicy = PushRuntime.policySnapshot;
  java.util.function.BooleanSupplier originalAccessChecker = activity.envAccessChecker;
  int userId = android.os.Process.myUid() / 100000;
  String originalUsageModeRaw = readShellCommand(
          "cmd appops get --user " + userId + " " + c.getPackageName() + " GET_USAGE_STATS")
          .toLowerCase(java.util.Locale.ROOT);
  String originalUsageMode = originalUsageModeRaw.contains("allow") ? "allow"
          : originalUsageModeRaw.contains("ignore") ? "ignore"
          : originalUsageModeRaw.contains("deny") ? "deny" : "default";
  final String pkgListedFrozen = "com.example.badge.listed";
  final String pkgBoth = "com.example.badge.both";
  final String pkgUnacked = "com.example.badge.unacked";
  final String pkgClean = "com.example.badge.clean";
  final int uidListed = 10410;
  final int uidBoth = 10411;
  final int uidUnacked = 10412;
  final int uidClean = 10413;
  try {
   readShellCommand("cmd appops set --user " + userId + " " + c.getPackageName() + " GET_USAGE_STATS allow");
   in.waitForIdleSync();

   EnhancedRuntime.periodicRefreshPausedForTest = true;
   EnhancedRuntime.accessReadyForTest = true;
   EnhancedRuntime.queryRunnerForTest = () -> new GmsConnectionState.QueryResult(
           EnhancedStatus.Result.CONNECTED,
           GmsConnectionState.Stability.NONE,
           new HashSet<>(Arrays.asList(pkgBoth, pkgUnacked)));
   int seq = EnhancedRuntime.request(c, true);
   waitForExplicitEnhancedCompletion(seq);

   Set<Integer> frozenUids = new HashSet<>(Arrays.asList(uidListed, uidBoth));
   long now = android.os.SystemClock.elapsedRealtime();
   long gen = SystemPushDiagnostics.currentGeneration();
   SystemPushPolicy freezePolicy = SystemPushPolicy.evaluate(
           Boolean.TRUE,
           Boolean.TRUE,
           Boolean.TRUE,
           new GreezerParser.Report(2, 6_000L, false, frozenUids),
           null);
   PushRuntime.PolicySnapshot freshSnap = new PushRuntime.PolicySnapshot(
           originalPolicy.appPolicy(),
           freezePolicy,
           originalPolicy.revision() + 1,
           now,
           gen);

   List<AppDiagnostics> customRows = Arrays.asList(
           // Needs attention (autostart DISABLED, stopped FALSE) + UNLISTED_FROZEN_AND_FCM_UNACKED -> both badges coexist.
           new AppDiagnostics(
                   new FcmAppScanner.AppEntry(pkgBoth, "Both Evidence App", true),
                   uidBoth, AutostartStatusReader.Status.DISABLED, Boolean.FALSE,
                   Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false),
           // Healthy watched + LISTED_STILL_FROZEN -> Watched + Still frozen badges, must NOT trigger needsAttention.
           new AppDiagnostics(
                   new FcmAppScanner.AppEntry(pkgListedFrozen, "Listed Frozen App", true),
                   uidListed, AutostartStatusReader.Status.ENABLED, Boolean.TRUE,
                   Boolean.TRUE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, false),
           // Healthy watched + UNLISTED_FCM_UNACKED_ONLY -> Watched + FCM unacknowledged badge.
           new AppDiagnostics(
                   new FcmAppScanner.AppEntry(pkgUnacked, "Unacked Only App", true),
                   uidUnacked, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
                   Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false),
           // Healthy watched with no evidence -> evidence badge GONE.
           new AppDiagnostics(
                   new FcmAppScanner.AppEntry(pkgClean, "Clean App", true),
                   uidClean, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
                   Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false)
   );
   DiagnosticPreferences.selected(c, new HashSet<>(Arrays.asList(
           pkgBoth, pkgListedFrozen, pkgUnacked, pkgClean)));

   in.runOnMainSync(() -> {
    GmsFreezeGuard.hyperOsOverrideForTest = true;
    activity.envAccessChecker = () -> true;
    PushRuntime.policySnapshot = freshSnap;
    activity.selectTab(R.id.nav_apps);
    try {
     Field rowsField = MainActivity.class.getDeclaredField("rows");
     rowsField.setAccessible(true);
     rowsField.set(activity, customRows);
     Field loadedField = MainActivity.class.getDeclaredField("appsLoaded");
     loadedField.setAccessible(true);
     loadedField.setBoolean(activity, true);
    } catch (Exception e) { throw new AssertionError(e); }
    activity.renderApps();
   });
   in.waitForIdleSync();

   in.runOnMainSync(() -> {
    // Only pkgBoth has needsAttention()==true; calm evidence must never inflate watched attention count.
    assertEquals(
            c.getString(R.string.watched_summary_join,
                    c.getString(R.string.watched_count_label, 4),
                    c.getString(R.string.watched_attention_one)),
            ((TextView) activity.ui(R.id.appsSummaryBody)).getText().toString());
   });

   scrollAndMountAppRow(pkgBoth);
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
    int expectedCalmBg = com.google.android.material.color.MaterialColors.getColor(
            recycler, com.google.android.material.R.attr.colorTertiaryContainer);
    int watchedBg = com.google.android.material.color.MaterialColors.getColor(
            recycler, com.google.android.material.R.attr.colorSecondaryContainer);
    int errorBg = com.google.android.material.color.MaterialColors.getColor(
            recycler, com.google.android.material.R.attr.colorErrorContainer);

    View bothRow = recycler.findViewWithTag("app:" + pkgBoth);
    assertNotNull(bothRow);
    TextView bothPrimary = bothRow.findViewById(R.id.appAttentionBadge);
    TextView bothEvidence = bothRow.findViewById(R.id.appEvidenceBadge);
    assertEquals(View.VISIBLE, bothPrimary.getVisibility());
    assertEquals(c.getString(R.string.badge_needs_attention), bothPrimary.getText().toString());
    assertEquals(View.VISIBLE, bothEvidence.getVisibility());
    assertEquals(c.getString(R.string.badge_evidence_frozen_fcm_pending), bothEvidence.getText().toString());
    assertEquals(expectedCalmBg, bothEvidence.getBackgroundTintList().getDefaultColor());
    assertNotEquals(errorBg, bothEvidence.getBackgroundTintList().getDefaultColor());
    assertNotEquals(watchedBg, bothEvidence.getBackgroundTintList().getDefaultColor());
    assertTrue("Badge row must use ActionRowLayout for narrow-screen wrapping",
            bothRow.findViewById(R.id.appBadgeRow) instanceof ActionRowLayout);
    if (bothEvidence.getLayout() != null) {
     for (int line = 0; line < bothEvidence.getLayout().getLineCount(); line++) {
      assertEquals(0, bothEvidence.getLayout().getEllipsisCount(line));
     }
    }
   });

   scrollAndMountAppRow(pkgListedFrozen);
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
    View listedRow = recycler.findViewWithTag("app:" + pkgListedFrozen);
    assertNotNull(listedRow);
    TextView listedPrimary = listedRow.findViewById(R.id.appAttentionBadge);
    TextView listedEvidence = listedRow.findViewById(R.id.appEvidenceBadge);
    assertEquals(c.getString(R.string.badge_watched), listedPrimary.getText().toString());
    assertEquals(View.VISIBLE, listedEvidence.getVisibility());
    assertEquals(c.getString(R.string.badge_evidence_frozen), listedEvidence.getText().toString());
   });

   scrollAndMountAppRow(pkgUnacked);
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
    View unackedRow = recycler.findViewWithTag("app:" + pkgUnacked);
    assertNotNull(unackedRow);
    TextView unackedEvidence = unackedRow.findViewById(R.id.appEvidenceBadge);
    assertEquals(View.VISIBLE, unackedEvidence.getVisibility());
    assertEquals(c.getString(R.string.badge_evidence_fcm_pending), unackedEvidence.getText().toString());
   });

   scrollAndMountAppRow(pkgClean);
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
    View cleanRow = recycler.findViewWithTag("app:" + pkgClean);
    assertNotNull(cleanRow);
    assertEquals(View.GONE, cleanRow.findViewById(R.id.appEvidenceBadge).getVisibility());

    // Simulate freeze snapshot close to TTL expiry: list badge for pkgListedFrozen expires automatically on Apps tab.
    long soonMeasured = Math.max(1L, android.os.SystemClock.elapsedRealtime()
            - SystemPushDiagnostics.GREEZER_CACHE_TTL_MS + 250L);
    PushRuntime.policySnapshot = new PushRuntime.PolicySnapshot(
            freshSnap.appPolicy(),
            freezePolicy,
            freshSnap.revision() + 1,
            soonMeasured,
            gen);
    activity.renderConnection();
   });
   scrollAndMountAppRow(pkgListedFrozen);
   waitUntilCondition(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
    View listedRow = recycler.findViewWithTag("app:" + pkgListedFrozen);
    return listedRow != null
            && listedRow.findViewById(R.id.appEvidenceBadge).getVisibility() == View.GONE;
   }, 3000L);
   scrollAndMountAppRow(pkgBoth);
   waitUntilCondition(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
    View bothRow = recycler.findViewWithTag("app:" + pkgBoth);
    return bothRow != null
            && c.getString(R.string.badge_evidence_fcm_pending)
                    .equals(((TextView) bothRow.findViewById(R.id.appEvidenceBadge)).getText().toString());
   }, 3000L);

   // Revoking GET_USAGE_STATS via real AppOps while staying on Apps tab foreground immediately clears
   // remaining broadcast evidence badges without any manual renderConnection() call.
   in.runOnMainSync(() -> {
    assertEquals(R.id.nav_apps, activity.currentTab());
    EnhancedRuntime.accessReadyForTest = false;
    activity.envAccessChecker = () -> false;
   });
   readShellCommand("cmd appops set --user " + userId + " " + c.getPackageName() + " GET_USAGE_STATS ignore");
   waitUntilCondition(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
    View bothRow = recycler.findViewWithTag("app:" + pkgBoth);
    return bothRow != null
            && bothRow.findViewById(R.id.appEvidenceBadge).getVisibility() == View.GONE;
   }, 3000L);
   for (String pkg : new String[]{pkgBoth, pkgListedFrozen, pkgUnacked, pkgClean}) {
    scrollAndMountAppRow(pkg);
    in.runOnMainSync(() -> {
     androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
     View rowView = recycler.findViewWithTag("app:" + pkg);
     assertNotNull(rowView);
     assertEquals(View.GONE, rowView.findViewById(R.id.appEvidenceBadge).getVisibility());
    });
   }
  } finally {
   try {
    readShellCommand("cmd appops set --user " + userId + " " + c.getPackageName() + " GET_USAGE_STATS " + originalUsageMode);
   } catch (Exception ignored) { }
   GmsFreezeGuard.hyperOsOverrideForTest = originalHyperOs;
   PushRuntime.policySnapshot = originalPolicy;
   in.runOnMainSync(() -> activity.envAccessChecker = originalAccessChecker);
   EnhancedRuntime.resetForTest();
  }
 }

 private void scrollAndMountAppRow(String pkg) {
  final String tag = "app:" + pkg;
  final int[] count = {0};
  in.runOnMainSync(() -> count[0] = activity.appAdapter.getItemCount());
  for (int pos = 0; pos < count[0]; pos++) {
   final int target = pos;
   final boolean[] found = {false};
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
    if (recycler.findViewWithTag(tag) != null) {
     found[0] = true;
    } else {
     recycler.scrollToPosition(target);
    }
   });
   if (found[0]) return;
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    androidx.recyclerview.widget.RecyclerView recycler = activity.ui(R.id.scroll);
    found[0] = recycler.findViewWithTag(tag) != null;
   });
   if (found[0]) return;
  }
  throw new AssertionError("App row did not mount: " + tag);
 }

 @Test public void forceStoppedAppDetailsSheetExposesOpenAppActionAndHidesWhenNonLaunchableOrRunning() {
  MainActivity.AppLauncher originalLauncher = activity.appLauncher;
  FcmAppScanner.AppEntry entry = new FcmAppScanner.AppEntry("com.example.stopped.app", "Stopped App", true);
  try {
   java.util.concurrent.atomic.AtomicInteger launchCalls = new java.util.concurrent.atomic.AtomicInteger();
   java.util.concurrent.atomic.AtomicBoolean canLaunchFlag = new java.util.concurrent.atomic.AtomicBoolean(true);
   java.util.concurrent.atomic.AtomicBoolean launchSucceeds = new java.util.concurrent.atomic.AtomicBoolean(true);
   in.runOnMainSync(() -> {
    activity.appLauncher = new MainActivity.AppLauncher() {
     @Override public boolean canLaunch(Context ctx, String packageName) { return canLaunchFlag.get(); }
     @Override public boolean launch(Context ctx, String packageName) {
      launchCalls.incrementAndGet();
      return launchSucceeds.get();
     }
    };

    // 1) Force-stopped + launchable -> button visible, click launches target app.
    AppDiagnostics stoppedRow = new AppDiagnostics(
            entry, 10501, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
            Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, false);
    activity.showApp(stoppedRow);
    View root = activity.activeAppSheet.findViewById(R.id.detailContentRoot);
    TextView openBtn = root.findViewById(R.id.detailStoppedOpenAppBtn);
    assertEquals(View.VISIBLE, openBtn.getVisibility());
    assertEquals(c.getString(R.string.detail_evidence_open_app), openBtn.getText().toString());
    assertEquals(View.GONE, root.findViewById(R.id.detailRuntimeEvidenceCard).getVisibility());
    openBtn.performClick();
    assertEquals(1, launchCalls.get());

    // 2) Launch failure displays in-sheet error top toast without crashing.
    launchSucceeds.set(false);
    openBtn.performClick();
    assertEquals(2, launchCalls.get());
   });
   waitUntilCondition(() -> {
    if (activity.activeAppSheet == null || activity.activeAppSheet.getWindow() == null) return false;
    VigilToast sheetToast = VigilToast.activeFor(activity.activeAppSheet);
    TextView toastText = activity.activeAppSheet.getWindow().getDecorView()
            .findViewById(R.id.vigilToastMessage);
    return sheetToast != null
            && sheetToast.getTone() == VigilToast.Tone.ERROR
            && toastText != null
            && c.getString(R.string.detail_evidence_open_app_failed).equals(toastText.getText().toString());
   }, 3000L);

   in.runOnMainSync(() -> {
    activity.activeAppSheet.dismiss();

    // 3) Force-stopped + non-launchable -> button hidden.
    canLaunchFlag.set(false);
    AppDiagnostics stoppedNonLaunchable = new AppDiagnostics(
            entry, 10501, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
            Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, false);
    activity.showApp(stoppedNonLaunchable);
    assertEquals(View.GONE,
            activity.activeAppSheet.findViewById(R.id.detailStoppedOpenAppBtn).getVisibility());
    activity.activeAppSheet.dismiss();

    // 4) Running (stopped == FALSE) or unknown (stopped == null) -> button hidden even when launchable.
    canLaunchFlag.set(true);
    for (Boolean stoppedState : new Boolean[]{Boolean.FALSE, null}) {
     AppDiagnostics row = new AppDiagnostics(
             entry, 10501, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
             Boolean.TRUE, Boolean.FALSE, stoppedState, Boolean.FALSE, false);
     activity.showApp(row);
     assertEquals(View.GONE,
             activity.activeAppSheet.findViewById(R.id.detailStoppedOpenAppBtn).getVisibility());
     activity.activeAppSheet.dismiss();
    }
   });
  } finally {
   in.runOnMainSync(() -> {
    activity.appLauncher = originalLauncher;
    if (activity.activeAppSheet != null && activity.activeAppSheet.isShowing()) {
     activity.activeAppSheet.dismiss();
    }
   });
  }
 }

 @Test public void returningFromBatterySettingsAlertsWhenHyperOsGmsDropsFromUnrestrictedList() {
  Boolean originalHyperOs = GmsFreezeGuard.hyperOsOverrideForTest;
  Boolean originalGmsAvail = GmsFreezeGuard.gmsAvailableOverrideForTest;
  Boolean originalGmsListed = GmsFreezeGuard.gmsListedOverrideForTest;
  MainActivity.BatterySettingsLauncher originalBatteryLauncher = activity.batterySettingsLauncher;
  java.util.function.Supplier<Boolean> originalListedReader = activity.gmsListedReader;
  java.util.function.Supplier<Boolean> originalAvailableReader = activity.gmsAvailableReader;
  FcmAppScanner.AppEntry entry = new FcmAppScanner.AppEntry("com.example.battery.app", "Battery App", true);
  AppDiagnostics sampleRow = new AppDiagnostics(
          entry, 10502, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
          Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
  try {
   java.util.concurrent.atomic.AtomicReference<Boolean> listedState = new java.util.concurrent.atomic.AtomicReference<>(Boolean.TRUE);
   java.util.concurrent.atomic.AtomicBoolean openSucceeds = new java.util.concurrent.atomic.AtomicBoolean(true);
   in.runOnMainSync(() -> {
    GmsFreezeGuard.hyperOsOverrideForTest = true;
    GmsFreezeGuard.gmsAvailableOverrideForTest = true;
    activity.gmsAvailableReader = () -> Boolean.TRUE;
    activity.gmsListedReader = listedState::get;
    activity.batterySettingsLauncher = (ctx, pkg) -> openSucceeds.get();
    activity.selectTab(R.id.nav_apps);

    // 1) Happy path: GMS was listed -> open battery settings -> pause -> GMS drops -> resume -> bottom toast inside sheet -> Review.
    GmsFreezeGuard.gmsListedOverrideForTest = true;
    activity.showApp(sampleRow);
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    in.callActivityOnPause(activity);
    listedState.set(Boolean.FALSE);
    GmsFreezeGuard.gmsListedOverrideForTest = false;
    in.callActivityOnResume(activity);

    assertNotNull("Expected post-battery GMS reset bottom toast", activity.activePostBatteryGmsToast);
    assertTrue(activity.activePostBatteryGmsToast.isShowing());
    assertTrue(activity.activePostBatteryGmsToast.isHostedInDialog());
    assertEquals(VigilToast.Tone.WARNING, activity.activePostBatteryGmsToast.getTone());
    assertEquals(8_000, activity.activePostBatteryGmsToast.getDurationMs());
    TextView toastText = activity.activePostBatteryGmsToast.getView().findViewById(R.id.vigilToastMessage);
    TextView toastAction = activity.activePostBatteryGmsToast.getView().findViewById(R.id.vigilToastAction);
    assertTrue("Bottom toast text must allow at least 5 lines on compact/large-font screens",
            toastText.getMaxLines() >= 5);
    assertEquals(c.getString(R.string.gms_guard_reset_alert_message), toastText.getText().toString());
    assertEquals(c.getString(R.string.gms_guard_reset_alert_action), toastAction.getText().toString());
    toastAction.performClick();
    assertFalse("Sheet must dismiss when jumping to Settings",
            activity.activeAppSheet != null && activity.activeAppSheet.isShowing());
    assertEquals(R.id.nav_settings, activity.currentTab());
    assertEquals(View.VISIBLE, activity.ui(R.id.gmsGuardCard).getVisibility());

    // 2) Single-shot consumption: another pause/resume without re-arming must not alert again.
    in.callActivityOnPause(activity);
    in.callActivityOnResume(activity);
    assertNull("Alert must not repeat after being consumed", activity.activePostBatteryGmsToast);

    // 3) No false alarm when GMS was already unlisted before opening battery settings.
    activity.selectTab(R.id.nav_apps);
    listedState.set(Boolean.FALSE);
    activity.showApp(sampleRow);
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    in.callActivityOnPause(activity);
    in.callActivityOnResume(activity);
    assertNull("Must not alert when GMS was already unlisted", activity.activePostBatteryGmsToast);

    // 4) Transient null read on return does not false-alarm, and catches definitive FALSE within retry window.
    listedState.set(Boolean.TRUE);
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    in.callActivityOnPause(activity);
    listedState.set(null);
    in.callActivityOnResume(activity);
    assertNull("Must not alert when list read returns null", activity.activePostBatteryGmsToast);
    listedState.set(Boolean.FALSE);
    activity.renderConnection();
    assertNotNull("Expected alert once list read settles to FALSE within retry window",
            activity.activePostBatteryGmsToast);
    assertTrue(activity.activePostBatteryGmsToast.isShowing());

    // 4b) Dismissing the detail sheet while a sticky a11y alert (Integer.MAX_VALUE) is active migrates cleanly.
    activity.activePostBatteryGmsToast.dismissImmediate();
    activity.activePostBatteryGmsToast = null;
    VigilToast.recommendedTimeoutOverrideMsForTest = Integer.MAX_VALUE;
    listedState.set(Boolean.TRUE);
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    in.callActivityOnPause(activity);
    listedState.set(Boolean.FALSE);
    in.callActivityOnResume(activity);
    assertNotNull(activity.activePostBatteryGmsToast);
    assertTrue("Sticky a11y toast must disable auto-timeout before migration",
            activity.activePostBatteryGmsToast.isNoAutoTimeout());
    activity.activeAppSheet.dismiss();
   });
   waitUntilCondition(() -> activity.activeAppSheet == null
           && activity.activePostBatteryGmsToast != null
           && activity.activePostBatteryGmsToast.isShowing()
           && !activity.activePostBatteryGmsToast.isHostedInDialog(), 3000L);
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    VigilToast.recommendedTimeoutOverrideMsForTest = null;
    assertTrue("Migrated sticky a11y toast must preserve noAutoTimeout",
            activity.activePostBatteryGmsToast.isNoAutoTimeout());
    assertEquals(Long.MAX_VALUE, activity.activePostBatteryGmsToast.getRemainingDurationMs());
    View migratedCard = activity.ui(R.id.vigilToastCard);
    View bottomNav = activity.ui(R.id.bottomNav);
    assertNotNull("Migrated bottom toast must attach to Activity window", migratedCard);
    assertTrue(migratedCard.isShown());
    int[] cardPos = new int[2];
    int[] navPos = new int[2];
    migratedCard.getLocationInWindow(cardPos);
    bottomNav.getLocationInWindow(navPos);
    assertTrue("Migrated bottom toast must sit above bottomNav",
            cardPos[1] + migratedCard.getHeight() <= navPos[1]);
    assertTrue("Migrated bottom toast must stay in lower half of screen",
            cardPos[1] > activity.getWindow().getDecorView().getHeight() / 2);
    activity.activePostBatteryGmsToast.dismissImmediate();
    activity.activePostBatteryGmsToast = null;

    // 4c) Multi-window focus loss/gain without onPause triggers the alert too, and replacing Sheet A with Sheet B
    //     must clear Sheet A's migration state so closing Sheet B never resurrects Sheet A's alert.
    listedState.set(Boolean.TRUE);
    activity.showApp(sampleRow);
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    activity.onWindowFocusChanged(false);
    listedState.set(Boolean.FALSE);
    activity.onWindowFocusChanged(true);
    assertNotNull("Expected alert on multi-window focus return", activity.activePostBatteryGmsToast);
    assertTrue(activity.activePostBatteryGmsToast.isHostedInDialog());
    activity.showApp(sampleRow);
    activity.activeAppSheet.dismiss();
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertNull("Closing replacement Sheet B must not resurrect Sheet A's post-battery alert",
            activity.activePostBatteryGmsToast);
    assertNull("No migrated alert overlay should remain after replacing Sheet A with Sheet B",
            VigilToast.activeFor(activity));

    // 5) No false alarm on non-HyperOS devices.
    GmsFreezeGuard.hyperOsOverrideForTest = false;
    listedState.set(Boolean.TRUE);
    activity.showApp(sampleRow);
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    in.callActivityOnPause(activity);
    listedState.set(Boolean.FALSE);
    in.callActivityOnResume(activity);
    assertNull("Must not alert on non-HyperOS devices", activity.activePostBatteryGmsToast);
    activity.activeAppSheet.dismiss();
   });

   // 6) Armed state survives Activity recreation (onSaveInstanceState -> recreate) and shows Activity-hosted bottom toast.
   in.runOnMainSync(() -> {
    GmsFreezeGuard.hyperOsOverrideForTest = true;
    GmsFreezeGuard.gmsListedOverrideForTest = true;
    listedState.set(Boolean.TRUE);
    activity.selectTab(R.id.nav_apps);
    activity.showApp(sampleRow);
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    in.callActivityOnPause(activity);
    GmsFreezeGuard.gmsListedOverrideForTest = false;
   });
   Instrumentation.ActivityMonitor monitor = in.addMonitor(MainActivity.class.getName(), null, false);
   try {
    in.runOnMainSync(activity::recreate);
    Activity replacement = in.waitForMonitorWithTimeout(monitor, 10000);
    assertTrue("Expected recreated MainActivity", replacement instanceof MainActivity);
    activity = (MainActivity) replacement;
    in.waitForIdleSync();
    in.runOnMainSync(() -> {
     assertNotNull("Recreated activity must still show bottom reset alert",
             activity.activePostBatteryGmsToast);
     assertTrue(activity.activePostBatteryGmsToast.isShowing());
     assertFalse(activity.activePostBatteryGmsToast.isHostedInDialog());
     activity.activePostBatteryGmsToast.dismissImmediate();
    });
   } finally {
    in.removeMonitor(monitor);
   }
  } finally {
   VigilToast.recommendedTimeoutOverrideMsForTest = null;
   GmsFreezeGuard.hyperOsOverrideForTest = originalHyperOs;
   GmsFreezeGuard.gmsAvailableOverrideForTest = originalGmsAvail;
   GmsFreezeGuard.gmsListedOverrideForTest = originalGmsListed;
   in.runOnMainSync(() -> {
    activity.batterySettingsLauncher = originalBatteryLauncher;
    activity.gmsListedReader = originalListedReader;
    activity.gmsAvailableReader = originalAvailableReader;
    if (activity.activeAppSheet != null && activity.activeAppSheet.isShowing()) {
     activity.activeAppSheet.dismiss();
    }
    if (activity.activePostBatteryGmsToast != null) {
     activity.activePostBatteryGmsToast.dismissImmediate();
     activity.activePostBatteryGmsToast = null;
    }
   });
  }
 }

 @Test public void postBatteryGmsResetToastOffersInPlaceQuickAddWhenShizukuRunningAndDismissesWhenListed() {
  Boolean originalHyperOs = GmsFreezeGuard.hyperOsOverrideForTest;
  Boolean originalGmsAvail = GmsFreezeGuard.gmsAvailableOverrideForTest;
  Boolean originalGmsListed = GmsFreezeGuard.gmsListedOverrideForTest;
  GmsFreezeGuard.RpcRunner originalRpcRunner = GmsFreezeGuard.rpcRunnerForTest;
  Boolean originalInstalled = ShizukuBridge.installedOverrideForTest;
  Boolean originalRunning = ShizukuBridge.runningOverrideForTest;
  Boolean originalAuthorized = ShizukuBridge.authorizedOverrideForTest;
  MainActivity.BatterySettingsLauncher originalBatteryLauncher = activity.batterySettingsLauncher;
  java.util.function.Supplier<Boolean> originalListedReader = activity.gmsListedReader;
  java.util.function.Supplier<Boolean> originalAvailableReader = activity.gmsAvailableReader;
  FcmAppScanner.AppEntry entry = new FcmAppScanner.AppEntry("com.example.battery.quick", "Quick Battery App", true);
  AppDiagnostics sampleRow = new AppDiagnostics(
          entry, 10503, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
          Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
  java.util.concurrent.atomic.AtomicInteger rpcCalls = new java.util.concurrent.atomic.AtomicInteger();
  java.util.concurrent.atomic.AtomicReference<Boolean> listedState =
          new java.util.concurrent.atomic.AtomicReference<>(Boolean.TRUE);
  try {
   GmsFreezeGuard.rpcRunnerForTest = timeoutMs -> {
    rpcCalls.incrementAndGet();
    listedState.set(Boolean.TRUE);
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.TRUE;
    return new ShizukuBridge.GuardRpcResult(ShizukuBridge.GuardRpcStatus.APPLIED, false);
   };
   in.runOnMainSync(() -> {
    GmsFreezeGuard.hyperOsOverrideForTest = Boolean.TRUE;
    GmsFreezeGuard.gmsAvailableOverrideForTest = Boolean.TRUE;
    ShizukuBridge.installedOverrideForTest = Boolean.TRUE;
    ShizukuBridge.runningOverrideForTest = Boolean.TRUE;
    ShizukuBridge.authorizedOverrideForTest = Boolean.TRUE;
    activity.gmsAvailableReader = () -> Boolean.TRUE;
    activity.gmsListedReader = listedState::get;
    activity.batterySettingsLauncher = (ctx, pkg) -> true;
    activity.selectTab(R.id.nav_apps);

    // 1) Shizuku running: post-battery reset toast exposes quick action and confirms in place on Apps tab.
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.TRUE;
    activity.showApp(sampleRow);
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    in.callActivityOnPause(activity);
    listedState.set(Boolean.FALSE);
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.FALSE;
    in.callActivityOnResume(activity);

    assertNotNull("Expected post-battery GMS reset toast", activity.activePostBatteryGmsToast);
    assertTrue(activity.activePostBatteryGmsToast.isShowing());
    TextView toastAction = activity.activePostBatteryGmsToast.getView().findViewById(R.id.vigilToastAction);
    assertEquals(c.getString(R.string.gms_guard_reset_alert_quick_action), toastAction.getText().toString());
    toastAction.performClick();

    assertFalse("Sheet must dismiss before showing quick-add consent dialog",
            activity.activeAppSheet != null && activity.activeAppSheet.isShowing());
    assertEquals("Quick add from post-battery toast must stay on Apps tab", R.id.nav_apps, activity.currentTab());
    assertNotNull("Expected in-place consent dialog", activity.activeGmsGuardConsentDialog);
    assertTrue(activity.activeGmsGuardConsentDialog.isShowing());
    activity.activeGmsGuardConsentDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
   });
   in.waitForIdleSync();
   GmsFreezeGuard.awaitWorkerIdleForTest();
   assertEquals(1, rpcCalls.get());
   in.runOnMainSync(() -> {
    assertEquals(R.id.nav_apps, activity.currentTab());

    // 2) Live Shizuku status change updates toast button label & action dynamically (split-screen start/stop).
    ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
    listedState.set(Boolean.TRUE);
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.TRUE;
    activity.showApp(sampleRow);
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    in.callActivityOnPause(activity);
    listedState.set(Boolean.FALSE);
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.FALSE;
    in.callActivityOnResume(activity);
    assertNotNull(activity.activePostBatteryGmsToast);
    TextView dynamicAction = activity.activePostBatteryGmsToast.getView().findViewById(R.id.vigilToastAction);
    assertEquals(c.getString(R.string.gms_guard_reset_alert_action), dynamicAction.getText().toString());
    assertTrue(dynamicAction.isEnabled());

    // Shizuku starts while toast is visible -> button upgrades to Add now and opens in-place consent.
    ShizukuBridge.runningOverrideForTest = Boolean.TRUE;
    activity.renderConnection();
    assertEquals(c.getString(R.string.gms_guard_reset_alert_quick_action), dynamicAction.getText().toString());
    assertTrue(dynamicAction.isEnabled());
    dynamicAction.performClick();
    assertEquals(R.id.nav_apps, activity.currentTab());
    assertNotNull(activity.activeGmsGuardConsentDialog);
    // If Shizuku stops before consent confirmation, fallback keeps Open Settings and navigates to Settings card.
    ShizukuBridge.installedOverrideForTest = Boolean.TRUE;
    ShizukuBridge.runningOverrideForTest = Boolean.FALSE;
    activity.activeGmsGuardConsentDialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertNotNull("Expected Shizuku stopped fallback dialog", activity.activeGmsGuardShizukuDialog);
    Button postBatteryFallbackBtn = activity.activeGmsGuardShizukuDialog.getButton(android.content.DialogInterface.BUTTON_NEUTRAL);
    assertEquals(View.VISIBLE, postBatteryFallbackBtn.getVisibility());
    assertEquals(c.getString(R.string.gms_guard_action_open_settings), postBatteryFallbackBtn.getText().toString());
    postBatteryFallbackBtn.performClick();
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertEquals(R.id.nav_settings, activity.currentTab());
    activity.selectTab(R.id.nav_apps);
    ShizukuBridge.runningOverrideForTest = Boolean.TRUE;

    // 3) Stale post-battery toast dismisses automatically once Play services becomes listed again,
    //    and a queued sheet-dismiss migration never resurrects it after GMS recovers.
    listedState.set(Boolean.TRUE);
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.TRUE;
    activity.showApp(sampleRow);
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    in.callActivityOnPause(activity);
    listedState.set(Boolean.FALSE);
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.FALSE;
    in.callActivityOnResume(activity);
    assertNotNull(activity.activePostBatteryGmsToast);
    assertTrue(activity.activePostBatteryGmsToast.isShowing());

    listedState.set(Boolean.TRUE);
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.TRUE;
    activity.renderConnection();
    assertNull("Post-battery reset toast must dismiss once GMS is listed again",
            activity.activePostBatteryGmsToast);

    // Trigger again, dismiss sheet to enqueue migration, then recover GMS before posted runnable runs.
    listedState.set(Boolean.TRUE);
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.TRUE;
    activity.activeAppSheet.findViewById(R.id.detailOpenBatteryBtn).performClick();
    in.callActivityOnPause(activity);
    listedState.set(Boolean.FALSE);
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.FALSE;
    in.callActivityOnResume(activity);
    assertNotNull(activity.activePostBatteryGmsToast);
    activity.activeAppSheet.dismiss();
    listedState.set(Boolean.TRUE);
    GmsFreezeGuard.gmsListedOverrideForTest = Boolean.TRUE;
    activity.renderConnection();
   });
   in.waitForIdleSync();
   in.runOnMainSync(() -> {
    assertNull("Queued sheet-dismiss migration must not resurrect toast after GMS recovers",
            activity.activePostBatteryGmsToast);
   });
  } finally {
   GmsFreezeGuard.awaitWorkerIdleForTest();
   GmsFreezeGuard.hyperOsOverrideForTest = originalHyperOs;
   GmsFreezeGuard.gmsAvailableOverrideForTest = originalGmsAvail;
   GmsFreezeGuard.gmsListedOverrideForTest = originalGmsListed;
   GmsFreezeGuard.rpcRunnerForTest = originalRpcRunner;
   ShizukuBridge.installedOverrideForTest = originalInstalled;
   ShizukuBridge.runningOverrideForTest = originalRunning;
   ShizukuBridge.authorizedOverrideForTest = originalAuthorized;
   in.runOnMainSync(() -> {
    activity.batterySettingsLauncher = originalBatteryLauncher;
    activity.gmsListedReader = originalListedReader;
    activity.gmsAvailableReader = originalAvailableReader;
    if (activity.activeGmsGuardConsentDialog != null && activity.activeGmsGuardConsentDialog.isShowing()) {
     activity.activeGmsGuardConsentDialog.dismiss();
    }
    if (activity.activeGmsGuardShizukuDialog != null && activity.activeGmsGuardShizukuDialog.isShowing()) {
     activity.activeGmsGuardShizukuDialog.dismiss();
    }
    if (activity.activeAppSheet != null && activity.activeAppSheet.isShowing()) {
     activity.activeAppSheet.dismiss();
    }
    if (activity.activePostBatteryGmsToast != null) {
     activity.activePostBatteryGmsToast.dismissImmediate();
     activity.activePostBatteryGmsToast = null;
    }
   });
  }
 }

 @Test public void lazyAppRefreshScansOnlyWatchedScopeByDefaultAndUpgradesCleanlyToShowAll() throws Exception {
  // Verify exact full-catalog count preservation deterministically (independent of stripped ATD preinstalls).
  FcmAppScanner.AppEntry syntheticWatched = new FcmAppScanner.AppEntry("com.example.lazy.one", "Lazy One", true);
  FcmAppScanner.AppEntry syntheticOther = new FcmAppScanner.AppEntry("com.example.lazy.two", "Lazy Two", true);
  AppDiagnostics syntheticRow = new AppDiagnostics(
          syntheticWatched, 10601, AutostartStatusReader.Status.ENABLED, Boolean.FALSE,
          Boolean.TRUE, Boolean.FALSE, Boolean.FALSE, Boolean.FALSE, false);
  AppsTabPolicy.Evaluation syntheticEval = AppsTabPolicy.evaluate(
          Arrays.asList(syntheticWatched, syntheticOther),
          Collections.singletonList(syntheticRow),
          Collections.singleton(syntheticWatched.packageName),
          false,
          false,
          true);
  assertEquals(2, syntheticEval.scannedCount());
  assertEquals(2, syntheticEval.fcmCount());
  assertEquals(1, syntheticEval.watchedInCatalogCount());
  assertEquals(1, syntheticEval.visibleRows().size());

  List<FcmAppScanner.AppEntry> fullCatalog = FcmAppScanner.scanAll(c);
  if (fullCatalog.isEmpty()) return;
  String watchedPkg = fullCatalog.get(0).packageName;
  int expectedFcmCount = AppPickerFilter.countFcm(fullCatalog);

  DiagnosticPreferences.selected(c, Collections.singleton(watchedPkg));
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_apps);
   activity.ui(R.id.scanFcmAppsBtn).performClick();
  });
  awaitApps(activity);
  in.waitForIdleSync();

  final AppDiagnostics[] watchedRowRef = {null};
  in.runOnMainSync(() -> {
   try {
    Field rowsField = MainActivity.class.getDeclaredField("rows");
    rowsField.setAccessible(true);
    @SuppressWarnings("unchecked")
    List<AppDiagnostics> scannedRows = (List<AppDiagnostics>) rowsField.get(activity);
    assertEquals("Default watched scope should only build AppDiagnostics for watched packages",
            1, scannedRows.size());
    AppDiagnostics watchedRow = scannedRows.get(0);
    watchedRowRef[0] = watchedRow;
    assertEquals(1, activity.appAdapter.getItemCount());
    int en = watchedRow.autostart == AutostartStatusReader.Status.ENABLED ? 1 : 0;
    int dis = watchedRow.autostart == AutostartStatusReader.Status.DISABLED ? 1 : 0;
    int par = watchedRow.autostart == AutostartStatusReader.Status.PARTIAL ? 1 : 0;
    int unk = (en + dis + par) == 0 ? 1 : 0;
    assertEquals(
            c.getString(R.string.apps_counts, fullCatalog.size(), expectedFcmCount, 1, en, dis, par, unk),
            ((TextView) activity.ui(R.id.fcmAppsStatusText)).getText().toString());
   } catch (Exception e) { throw new AssertionError(e); }
  });

  // Unwatching an app while its detail sheet is open and rescanning in watched-only scope must keep the sheet open.
  in.runOnMainSync(() -> {
   activity.showApp(watchedRowRef[0]);
   assertNotNull(activity.activeAppSheet);
   activity.activeAppSheet.findViewById(R.id.detailWatchBtn).performClick();
   activity.ui(R.id.scanFcmAppsBtn).performClick();
  });
  awaitApps(activity);
  in.waitForIdleSync();
  in.runOnMainSync(() -> {
   assertTrue("Still-installed unwatched app sheet must stay open after watched-only rescan",
           activity.activeAppSheet != null && activity.activeAppSheet.isShowing());
   activity.activeAppSheet.dismiss();

   // With 0 watched apps, switching to Show all shows Checking... while upgrading to full catalog.
   activity.ui(R.id.showAllBtn).performClick();
   assertEquals(c.getString(R.string.checking),
           ((TextView) activity.ui(R.id.fcmAppsStatusText)).getText().toString());
  });
  awaitApps(activity);
  in.waitForIdleSync();

  in.runOnMainSync(() -> {
   try {
    Field rowsField = MainActivity.class.getDeclaredField("rows");
    rowsField.setAccessible(true);
    List<?> fullRows = (List<?>) rowsField.get(activity);
    assertEquals("Show all must upgrade to full catalog diagnostics", fullCatalog.size(), fullRows.size());
    assertEquals(fullCatalog.size(), activity.appAdapter.getItemCount());
   } catch (Exception e) { throw new AssertionError(e); }
  });
 }

 @Test public void ungrantedHeroConnectionSourceNavigatesToDiagnosticAccessSettingsAndBecomesInertWhenReady() {
  in.runOnMainSync(() -> {
   activity.selectTab(R.id.nav_connection);
   activity.renderEnhanced(new EnhancedStatus.Snapshot(
           EnhancedStatus.Access.NOT_GRANTED, EnhancedStatus.Result.NOT_CHECKED, 0));
  });
  in.waitForIdleSync();

  in.runOnMainSync(() -> {
   TextView source = activity.ui(R.id.connectionSource);
   assertEquals(View.VISIBLE, source.getVisibility());
   // Preserve the exact Android 17 smoke-contract text.
   assertEquals(c.getString(R.string.connection_access_hint), source.getText().toString());
   assertTrue("Ungranted connectionSource must be clickable", source.isClickable());
   assertTrue("Ungranted connectionSource must be focusable", source.isFocusable());
   int minTouchPx = Math.round(48f * activity.getResources().getDisplayMetrics().density);
   assertTrue("Ungranted connectionSource must meet 48dp touch height", source.getHeight() >= minTouchPx);
   assertNotNull("Ungranted connectionSource should show end chevron",
           source.getCompoundDrawablesRelative()[2]);
   androidx.core.view.accessibility.AccessibilityNodeInfoCompat nodeInfo =
           androidx.core.view.accessibility.AccessibilityNodeInfoCompat.obtain();
   try {
    androidx.core.view.ViewCompat.onInitializeAccessibilityNodeInfo(source, nodeInfo);
    assertEquals(android.widget.Button.class.getName(), nodeInfo.getClassName().toString());
   } finally {
    nodeInfo.recycle();
   }

   // Tap connectionSource to verify navigation lands on Diagnostic access card in Settings.
   source.performClick();
   assertEquals(R.id.nav_settings, activity.currentTab());
   assertEquals(View.VISIBLE, activity.ui(R.id.settingsAccessCard).getVisibility());

   // Verify ADB grant dialog renders single-line command cleanly without embedded newlines.
   activity.ui(R.id.adbGrantBtn).performClick();
   assertNotNull(activity.activeAdbGrantDialog);
   TextView adbCommands = activity.activeAdbGrantDialog.findViewById(R.id.adbGrantCommands);
   assertNotNull(adbCommands);
   String displayed = adbCommands.getText().toString();
   assertFalse("Displayed ADB command must be single-line", displayed.contains("\n") || displayed.contains("\r"));
   assertEquals(DiagnosticGrantTarget.adbGrantCommands(android.os.Process.myUid() / 100000), displayed);
   activity.activeAdbGrantDialog.dismiss();

   // Once diagnostic access is READY, connectionSource resets cleanly to inert static text.
   activity.selectTab(R.id.nav_connection);
   long now = android.os.SystemClock.elapsedRealtime();
   activity.renderEnhanced(new EnhancedStatus.Snapshot(
           EnhancedStatus.Access.READY, EnhancedStatus.Result.CONNECTED, System.currentTimeMillis(), now));
   assertFalse("Ready connectionSource must not be clickable", source.isClickable());
   assertFalse("Ready connectionSource must not be focusable", source.isFocusable());
   assertNull("Ready connectionSource must clear end chevron", source.getCompoundDrawablesRelative()[2]);
   assertNull("Ready connectionSource must clear clickable background", source.getBackground());
  });
 }
}
