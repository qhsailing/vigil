package com.vigil.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.AppOpsManager;
import android.app.StatusBarManager;
import android.content.*;
import android.content.pm.*;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.*;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.*;
import android.view.accessibility.AccessibilityManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.widget.*;
import androidx.appcompat.app.*;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.core.os.BundleCompat;
import androidx.core.view.*;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.*;
import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.*;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.lang.ref.WeakReference;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Permission-free checks first; optional app-owned diagnostic reads are explicitly attributed. */
public class MainActivity extends AppCompatActivity {
    private static final String STATE_SELECTED_TAB = "selected_tab";
    private static final String STATE_APPS_TAB_INFLATED = "apps_tab_inflated";
    private static final String STATE_SETTINGS_TAB_INFLATED = "settings_tab_inflated";
    private static final String STATE_RECONNECT_ROW_VISIBLE = "reconnect_row_visible";
    private static final String STATE_ENV_EXPANDED = "env_expanded";
    private static final String STATE_GUARD_PERM_REQUEST_ID = "guard_perm_request_id";
    private static final String STATE_ATTENTION_ONLY = "attention_only";
    private static final String STATE_ARMED_BATTERY_GMS_WATCH = "armed_battery_gms_watch";
    private static final String STATE_PAUSED_AFTER_BATTERY_GMS_WATCH = "paused_after_battery_gms_watch";
    private static final String TAB_CONNECTION = "connection";
    private static final String TAB_APPS = "apps";
    private static final String TAB_SETTINGS = "settings";
    static final long DEFAULT_REFRESH_SUCCESS_DURATION_MS = 2000L;
    static final long DEFAULT_REFRESH_FAILURE_DURATION_MS = 3500L;
    private static final long REFRESH_SPIN_DURATION_MS = 750L;
    private static final long REFRESH_SETTLE_MAX_DURATION_MS = 650L;
    private static final long REFRESH_SINGLE_TURN_DURATION_MS = 500L;
    private static final int POST_BATTERY_TOAST_DURATION_MS = VigilToast.DURATION_LONG_MS;
    private static final long POST_BATTERY_UNKNOWN_RETRY_WINDOW_MS = 5_000L;
    private static final long POST_BATTERY_MIGRATE_MIN_REMAINING_MS = 1_500L;
    // The system can return a tile result after the activity that requested it is gone.
    private static WeakReference<MainActivity> tileFeedbackActivity = new WeakReference<>(null);
    private static int pendingTileFeedback;
    private static GmsFreezeGuard.Outcome pendingGmsGuardOutcome;
    private static GmsGuardDialogOrigin pendingGmsGuardOrigin = GmsGuardDialogOrigin.SETTINGS;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private List<FcmAppScanner.AppEntry> apps = new ArrayList<>();
    private List<AppDiagnostics> rows = new ArrayList<>();
    private List<AppDiagnostics> lastScannedRowsRef = Collections.emptyList();
    private boolean rowsCoverAllCatalog;
    private boolean forceFullScanNext;
    private boolean pendingScrollToTopOnFullUpgrade;
    private boolean lastRenderAppsEffectiveLoaded;
    private List<AppDiagnostics> lastVisibleAppRows = Collections.emptyList();
    private Set<String> lastVisibleChosen = Collections.emptySet();
    private Map<String, AppDetailEvidenceUiModel.Kind> lastSubmittedListEvidence = Collections.emptyMap();
    private boolean showAll;
    private boolean attentionOnly;
    private boolean appsLoaded;
    private int scrollToTopToken;
    private boolean pendingScrollToTop;
    private int selectedTabId = R.id.nav_connection;
    private boolean syncingBottomNav;
    private Parcelable restoredListState;
    private View appsTab;
    private View settingsTab;
    private RecyclerView list;
    AppListAdapter appAdapter;
    AlertDialog shizukuConsentDialog;
    AlertDialog activeShizukuMissingDialog;
    AlertDialog activeAdbGrantDialog;
    AlertDialog activeLockHelpDialog;
    AlertDialog activeGmsGuardConsentDialog;
    AlertDialog activeGmsGuardShizukuDialog;
    AlertDialog activeGmsGuardAdbDialog;
    AlertDialog activeUpdateDialog;
    AlertDialog activeDownloadDialog;
    AlertDialog activeInstallPermissionDialog;
    AlertDialog activeDownloadErrorDialog;
    AlertDialog activeInstallErrorDialog;
    private String pendingLaunchEntry = "launcher";
    private boolean pendingLaunchExternal;
    private boolean pendingLaunchAppOpenRecord = true;
    AboutActivity.UpdateDownloader updateDownloaderForTest;
    AboutActivity.UpdateVerifier updateVerifierForTest;
    AboutActivity.InstallerIntentResolver installerIntentResolverForTest;
    private UpdateFlowController updateFlow;
    private enum GmsGuardDialogOrigin {
        SETTINGS(false, null, null),
        ENVIRONMENT(true, "environment", "env_shortcut"),
        POST_BATTERY_SNACKBAR(true, "post_battery_snackbar", "post_battery_gms_alert");

        final boolean offerSettingsShortcut;
        final String analyticsSurface;
        final String tabAnalyticsSource;

        GmsGuardDialogOrigin(boolean offerSettingsShortcut, String analyticsSurface, String tabAnalyticsSource) {
            this.offerSettingsShortcut = offerSettingsShortcut;
            this.analyticsSurface = analyticsSurface;
            this.tabAnalyticsSource = tabAnalyticsSource;
        }
    }

    private int activeGmsGuardShizukuDialogKind;
    private GmsGuardDialogOrigin activeGmsGuardFlowOrigin = GmsGuardDialogOrigin.SETTINGS;
    interface AppLauncher {
        boolean canLaunch(Context context, String packageName);
        boolean launch(Context context, String packageName);
    }
    AppLauncher appLauncher = new AppLauncher() {
        @Override public boolean canLaunch(Context context, String packageName) {
            return HyperOsSettings.createLaunchApplicationIntent(context, packageName) != null;
        }
        @Override public boolean launch(Context context, String packageName) {
            return HyperOsSettings.openTargetApplication(context, packageName);
        }
    };
    interface BatterySettingsLauncher {
        boolean open(Context context, String packageName);
    }
    BatterySettingsLauncher batterySettingsLauncher = HyperOsSettings::openBatterySettings;
    Supplier<Boolean> gmsListedReader = () -> GmsFreezeGuard.readGmsListed(this);
    Supplier<Boolean> gmsAvailableReader = () -> GmsFreezeGuard.readGmsAvailableState(this);
    private boolean armedBatteryGmsWatch;
    private boolean pausedAfterBatteryGmsWatch;
    private long postBatteryRetryUntilElapsed;
    private long postBatteryToastRemainingMs;
    private boolean postBatteryToastNoAutoTimeout;
    private long postBatteryToastGeneration;
    private BottomSheetDialog postBatteryToastSheet;
    private boolean postBatteryToastActionConsumed;
    VigilToast activePostBatteryGmsToast;
    BottomSheetDialog activeAppSheet;
    private String activeSheetPackage;
    private AppDiagnostics activeSheetRow;
    private boolean activeSheetFromScannedRows;
    private boolean activeSheetInitiallyWatched;
    private EnhancedStatus.Snapshot lastRenderedEnhancedStatus;
    private boolean guidancePreDrawScheduled;
    private PushRuntime.AppPolicy rowsAppPolicy;
    private PushRuntime.AppPolicy activeSheetBaselineAppPolicy;
    private boolean shizukuInstalled;
    private volatile boolean scanning;
    private boolean scanPending;
    private boolean grantingDiagnosticAccess;
    private boolean awaitingShizukuConsent;
    private long ownedGrantSessionId;
    private long ownedGuardPermissionRequestId;
    private boolean resumed;
    private boolean awaitingRecreate;
    DiagnosticLogExportController logExport;
    private boolean envExpanded;
    private EnvironmentUiModel.Evaluation lastEnvEval;
    private GmsFreezeGuardUiModel.QuickActionEvaluation lastEnvGuardQuickAction =
            new GmsFreezeGuardUiModel.QuickActionEvaluation(
                    GmsFreezeGuardUiModel.QuickActionMode.OPEN_SETTINGS, true);
    private NetworkProbe.State lastEnvProbeState = NetworkProbe.State.NOT_CHECKED;
    private SystemPushPolicy lastEnvPolicy;
    private boolean lastEnvNetworkBusy;
    private boolean lastEnvDiagnosticsBusy;
    private int lastEnvPolicyRevision = -1;
    private boolean lastGmsPackageInstalled;
    java.util.function.BooleanSupplier envAccessChecker = () -> DirectGmsAccess.isReady(this);
    AlertDialog activeEnvInfoDialog;
    private EnvironmentUiModel.ActionKind activeEnvDialogAction;
    private int activeEnvDialogBodyRes;
    private int activeEnvDialogPositiveRes;
    private long activeEnvDialogGeneration;
    private Boolean lastStabilityStacked;
    private Boolean lastConnectionSourceClickable;
    private boolean watchingUsageStatsOp;
    long refreshStatusDurationOverrideMs = -1L;
    private PushRuntime.RefreshTicket activeManualRefreshTicket;
    private ValueAnimator refreshSpinAnimator;
    private ValueAnimator refreshSettleAnimator;
    private float refreshIconRotationDegrees;
    private boolean refreshSpinMoved;
    private boolean reconnectRowVisible;
    private final Runnable stalePermissionCheck = ShizukuBridge::clearStalePermissionRequest;
    private final Runnable staleGuardPermissionCheck = () -> {
        long requestId = ownedGuardPermissionRequestId;
        if (requestId != 0L) {
            ShizukuBridge.clearStaleGuardPermissionRequest(requestId);
        }
    };
    private final Runnable gmsGuardListener = () -> {
        if (!isDestroyed()) renderConnection();
    };
    private final UpdateRuntime.Listener updateListener = availableUpdate -> {
        if (isDestroyed()) return;
        renderUpdateIndicators();
        maybePresentPendingAutoUpdatePrompt();
    };
    private final Runnable hideRefreshStatusRunnable = () -> {
        if (isDestroyed()) return;
        hideToolbarRefreshStatusView();
    };
    private record ListEvidenceState(
            Map<String, AppDetailEvidenceUiModel.Kind> byPackage,
            long earliestExpiryElapsed,
            long nowElapsed) {
        static final ListEvidenceState EMPTY = new ListEvidenceState(Collections.emptyMap(), 0L, 0L);
    }
    private final Runnable detailEvidenceExpiryRunnable = () -> {
        if (isDestroyed()) return;
        refreshActiveAppSheetIfShowing();
    };
    private final Runnable listEvidenceExpiryRunnable = () -> {
        if (isFinishing() || isDestroyed() || !resumed || selectedTabId != R.id.nav_apps) return;
        syncVisibleAppsEvidence(PushRuntime.policySnapshot);
    };
    private final Runnable postBatteryRetryExpiryRunnable = this::clearPostBatteryGmsWatch;
    private final Runnable diagnosticSnapshotFallbackRunnable = () -> {
        if (isDestroyed() || !resumed) return;
        maybeRecordDiagnosticSnapshot(true);
    };
    private PushRuntime.AppPolicy observedAppPolicy = PushRuntime.policySnapshot.appPolicy();
    private volatile boolean awaitingAppPolicy;
    private volatile int targetPolicyRevision;
    private final Object connectionSurface = new Object();
    private final Handler connectionHandler = new Handler(Looper.getMainLooper());
    private final Runnable stateListener = () -> {
        if (isDestroyed()) return;
        PushRuntime.PolicySnapshot snapshot = PushRuntime.policySnapshot;
        renderConnection(snapshot);
        PushRuntime.PolicySnapshot current = PushRuntime.policySnapshot;
        PushRuntime.AppPolicy policy = current.appPolicy();
        boolean reachedTarget = current.revision() >= targetPolicyRevision;
        boolean rescan = (awaitingAppPolicy && reachedTarget) || !policy.equals(observedAppPolicy);
        observedAppPolicy = policy;
        if (reachedTarget) awaitingAppPolicy = false;
        if (rescan) refreshApps();
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener tileSettingsListener = (preferences, key) -> {
        if (!isDestroyed() && (key == null || DiagnosticPreferences.QUICK_SETTINGS_TILE_ADDED.equals(key))) {
            renderTileSettings();
        }
    };
    private boolean shizukuPackageReceiverRegistered;
    private final BroadcastReceiver shizukuPackageReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (isDestroyed()) return;
            shizukuInstalled = ShizukuBridge.isInstalled(MainActivity.this);
            renderConnection();
        }
    };
    private final AppOpsManager.OnOpChangedListener usageStatsOpListener = (op, packageName) -> {
        if (packageName == null || getPackageName().equals(packageName)) {
            connectionHandler.post(this::onForegroundUsageStatsOpChanged);
        }
    };

    <T extends View> T ui(int id) {
        return findViewById(id);
    }

    int currentTab() {
        return selectedTabId;
    }

    void selectTab(int itemId) {
        selectTab(itemId, null);
    }

    private void selectTab(int itemId, String analyticsSource) {
        int normalized = normalizeTabId(itemId);
        selectedTabId = normalized;
        applyTabVisibility(normalized);
        BottomNavigationView nav = ui(R.id.bottomNav);
        if (nav != null && nav.getSelectedItemId() != normalized) {
            syncingBottomNav = true;
            try {
                nav.setSelectedItemId(normalized);
            } finally {
                syncingBottomNav = false;
            }
        }
        if (analyticsSource != null) {
            AnalyticsRuntime.recordTabView(this, tabKey(normalized), analyticsSource);
        }
    }

    private int normalizeTabId(int itemId) {
        if (itemId == R.id.nav_apps || itemId == R.id.nav_settings) return itemId;
        return R.id.nav_connection;
    }

    private String tabKey(int itemId) {
        if (itemId == R.id.nav_apps) return TAB_APPS;
        if (itemId == R.id.nav_settings) return TAB_SETTINGS;
        return TAB_CONNECTION;
    }

    private int tabIdFromKey(String key) {
        if (TAB_APPS.equals(key)) return R.id.nav_apps;
        if (TAB_SETTINGS.equals(key)) return R.id.nav_settings;
        return R.id.nav_connection;
    }

    private void applyTabVisibility(int tabId) {
        boolean onConnection = tabId == R.id.nav_connection;
        boolean onApps = tabId == R.id.nav_apps;
        boolean onSettings = tabId == R.id.nav_settings;
        boolean firstAppsVisit = onApps && appsTab == null;
        if (firstAppsVisit) inflateAppsTab();
        if (onSettings && settingsTab == null) inflateSettingsTab();
        ui(R.id.connectionScroll).setVisibility(onConnection ? View.VISIBLE : View.GONE);
        if (appsTab != null) appsTab.setVisibility(onApps ? View.VISIBLE : View.GONE);
        if (settingsTab != null) settingsTab.setVisibility(onSettings ? View.VISIBLE : View.GONE);
        View refreshBtn = ui(R.id.toolbarRefreshBtn);
        if (refreshBtn != null) {
            refreshBtn.setVisibility(onConnection ? View.VISIBLE : View.GONE);
        }
        if (!onConnection) {
            clearToolbarRefreshUiState();
        }
        updateConnectionRefresh();
        if (onApps) {
            if (firstAppsVisit) {
                renderApps();
            } else {
                maybeRestoreListState();
                syncVisibleAppsEvidence(PushRuntime.policySnapshot);
            }
        } else {
            cancelListEvidenceExpiry();
            if (onSettings && resumed) refreshDiagnosticGrantState();
            else if (onConnection && resumed) {
                scheduleDisconnectGuidanceVisibilityCheck();
            }
        }
    }

    private void updateConnectionRefresh() {
        if (resumed && selectedTabId == R.id.nav_connection) {
            EnhancedRuntime.startRefreshing(this, connectionSurface);
        } else {
            EnhancedRuntime.stopRefreshing(connectionSurface);
        }
    }

    private void scrollTabToTop(int tabId) {
        if (tabId == R.id.nav_apps) {
            AppBarLayout controlsBar = ui(R.id.appsControlsBar);
            if (controlsBar != null) controlsBar.setExpanded(true, true);
            list.scrollToPosition(0);
        } else if (tabId == R.id.nav_settings) {
            ((NestedScrollView) ui(R.id.settingsScroll)).scrollTo(0, 0);
            refreshDiagnosticGrantState();
        } else {
            ((NestedScrollView) ui(R.id.connectionScroll)).scrollTo(0, 0);
        }
    }

    private void maybeRestoreListState() {
        if (restoredListState == null || selectedTabId != R.id.nav_apps) return;
        if (!appsLoaded && rows.isEmpty()) return;
        if (appAdapter.getItemCount() == 0) {
            restoredListState = null;
            return;
        }
        list.getLayoutManager().onRestoreInstanceState(restoredListState);
        restoredListState = null;
    }

    @Override public void onCreate(Bundle state) {
        String mode = ThemeHelper.getMode(this);
        getDelegate().setLocalNightMode(ThemeHelper.MODE_DARK.equals(mode) ? AppCompatDelegate.MODE_NIGHT_YES :
                ThemeHelper.MODE_LIGHT.equals(mode) ? AppCompatDelegate.MODE_NIGHT_NO : AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);
        updateFlow = new UpdateFlowController(this, new UpdateFlowController.Host() {
            @Override
            public void showMessage(String msg, VigilToast.Tone tone) {
                MainActivity.this.message(msg, tone);
            }

            @Override
            public void openExternalUrl(String url) {
                MainActivity.this.openExternalUrl(url);
            }

            @Override
            public AboutActivity.UpdateDownloader downloader() {
                return updateDownloaderForTest != null
                        ? updateDownloaderForTest : UpdateInstaller::downloadAndVerify;
            }

            @Override
            public AboutActivity.UpdateVerifier verifier() {
                return updateVerifierForTest != null
                        ? updateVerifierForTest : UpdateInstaller::verifyDownloadedApk;
            }

            @Override
            public AboutActivity.InstallerIntentResolver installerResolver() {
                return installerIntentResolverForTest != null
                        ? installerIntentResolverForTest : UpdateInstaller::resolveSystemInstallerIntent;
            }

            @Override
            public void onDialogsChanged(UpdateFlowController controller) {
                syncUpdateFlowDialogs(controller);
            }

            @Override
            public String analyticsSurface() {
                return "main";
            }

            @Override
            public boolean isInternalRecreateInProgress() {
                return awaitingRecreate;
            }
        });
        updateFlow.onCreate(state);
        if (state != null) {
            if (state.containsKey(STATE_SELECTED_TAB)) {
                selectedTabId = tabIdFromKey(state.getString(STATE_SELECTED_TAB));
                restoredListState = BundleCompat.getParcelable(state, "list_state", Parcelable.class);
            }
            showAll = state.getBoolean("show_all", false);
            attentionOnly = state.getBoolean(STATE_ATTENTION_ONLY, false);
            reconnectRowVisible = state.getBoolean(STATE_RECONNECT_ROW_VISIBLE, false);
            envExpanded = state.getBoolean(STATE_ENV_EXPANDED, false);
            armedBatteryGmsWatch = state.getBoolean(STATE_ARMED_BATTERY_GMS_WATCH, false);
            pausedAfterBatteryGmsWatch = state.getBoolean(STATE_PAUSED_AFTER_BATTERY_GMS_WATCH, false);
            long savedGuardRequestId = state.getLong(STATE_GUARD_PERM_REQUEST_ID, 0L);
            if (savedGuardRequestId != 0L && ShizukuBridge.isRequestingGuardPermission(savedGuardRequestId)) {
                ownedGuardPermissionRequestId = savedGuardRequestId;
            }
        }
        BottomNavigationView bottomNav = ui(R.id.bottomNav);
        bottomNav.setOnItemSelectedListener(item -> {
            if (syncingBottomNav) return true;
            int next = normalizeTabId(item.getItemId());
            if (next == selectedTabId) return true;
            selectedTabId = next;
            applyTabVisibility(next);
            AnalyticsRuntime.recordTabView(this, tabKey(next), "bottom_nav");
            return true;
        });
        bottomNav.setOnItemReselectedListener(item -> scrollTabToTop(item.getItemId()));
        View toolbarContainer = ui(R.id.toolbarContainer);
        View pageContainer = ui(R.id.pageContainer);
        ViewCompat.setOnApplyWindowInsetsListener(toolbarContainer, (v, insets) -> {
            androidx.core.graphics.Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(safe.left, safe.top, safe.right, 0);
            return insets;
        });
        ViewCompat.setOnApplyWindowInsetsListener(pageContainer, (v, insets) -> {
            androidx.core.graphics.Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(safe.left, 0, safe.right, 0);
            return insets;
        });
        final int navLeft = bottomNav.getPaddingLeft();
        final int navTop = bottomNav.getPaddingTop();
        final int navRight = bottomNav.getPaddingRight();
        final int navBottom = bottomNav.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(bottomNav, (v, insets) -> {
            androidx.core.graphics.Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            androidx.core.graphics.Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            v.setPadding(navLeft + safe.left, navTop, navRight + safe.right, navBottom + Math.max(safe.bottom, ime.bottom));
            return insets;
        });
        ui(R.id.diagBtn).setOnClickListener(v -> openDiagnostics("connection_hero"));
        NestedScrollView connectionScroll = ui(R.id.connectionScroll);
        if (connectionScroll != null) {
            connectionScroll.setOnScrollChangeListener(
                    (NestedScrollView.OnScrollChangeListener) (v, scrollX, scrollY, oldScrollX, oldScrollY) ->
                            maybeRecordDisconnectGuidanceView(lastRenderedEnhancedStatus != null
                                    ? lastRenderedEnhancedStatus : EnhancedRuntime.snapshot(this)));
        }
        ui(R.id.appsSummaryCard).setOnClickListener(v -> {
            if (DiagnosticPreferences.selected(this).isEmpty()) chooseApps();
            else selectTab(R.id.nav_apps, "watched_summary");
        });
        ui(R.id.toolbarRefreshBtn).setOnClickListener(v -> triggerManualToolbarRefresh());
        ui(R.id.reconnectBtn).setOnClickListener(v -> {
            recordReconnectAnalytics("connection_card");
            check(true);
        });
        ui(R.id.envNetworkActionBtn).setOnClickListener(v -> handleEnvironmentAction(
                lastEnvEval != null ? lastEnvEval.networkAction() : EnvironmentUiModel.ActionKind.OPEN_WIRELESS_SETTINGS));
        ui(R.id.envGmsActionBtn).setOnClickListener(v -> handleEnvironmentAction(
                lastEnvEval != null ? lastEnvEval.gmsAction() : EnvironmentUiModel.ActionKind.OPEN_GMS_APP_SETTINGS));
        ui(R.id.syncSettingsBtn).setOnClickListener(v -> handleEnvironmentAction(
                lastEnvEval != null ? lastEnvEval.autoSyncAction() : EnvironmentUiModel.ActionKind.OPEN_SYNC_SETTINGS));
        ui(R.id.envKeepAliveActionBtn).setOnClickListener(v -> handleKeepAliveEnvironmentClick());
        ui(R.id.envGmsGuardActionBtn).setOnClickListener(v -> handleGmsGuardButtonClick());

        bindEnvRowInteraction(ui(R.id.envRowNetwork),
                () -> lastEnvEval != null ? lastEnvEval.networkAction() : EnvironmentUiModel.ActionKind.OPEN_WIRELESS_SETTINGS);
        bindEnvRowInteraction(ui(R.id.envRowGms),
                () -> lastEnvEval != null ? lastEnvEval.gmsAction() : EnvironmentUiModel.ActionKind.OPEN_GMS_APP_SETTINGS);
        bindEnvRowInteraction(ui(R.id.envRowAutoSync),
                () -> lastEnvEval != null ? lastEnvEval.autoSyncAction() : EnvironmentUiModel.ActionKind.OPEN_SYNC_SETTINGS);
        bindEnvRowInteraction(ui(R.id.envRowGmsKeepAlive),
                () -> lastEnvEval != null
                        ? lastEnvEval.keepAliveAction()
                        : defaultKeepAliveFallbackAction(),
                this::handleKeepAliveEnvironmentClick,
                () -> {
                    EnvironmentUiModel.ActionKind action = lastEnvEval != null
                            ? lastEnvEval.keepAliveAction()
                            : defaultKeepAliveFallbackAction();
                    if (action == EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS
                            && lastEnvEval != null
                            && lastEnvEval.needsGmsGuardAttention()) {
                        if (!lastEnvGuardQuickAction.enabled()) {
                            return 0;
                        }
                        return gmsGuardQuickActionLabelRes(lastEnvGuardQuickAction.mode());
                    }
                    return envActionLabelRes(action, lastGmsPackageInstalled);
                },
                () -> {
                    EnvironmentUiModel.ActionKind action = lastEnvEval != null
                            ? lastEnvEval.keepAliveAction()
                            : defaultKeepAliveFallbackAction();
                    if (action == EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS
                            && lastEnvEval != null
                            && lastEnvEval.needsGmsGuardAttention()
                            && !lastEnvGuardQuickAction.enabled()) {
                        return gmsGuardQuickActionBlockedStateRes(lastEnvGuardQuickAction.mode());
                    }
                    return 0;
                });
        bindEnvRowInteraction(ui(R.id.envRowDeepDoze),
                () -> lastEnvEval != null ? lastEnvEval.deepDozeAction() : EnvironmentUiModel.ActionKind.OPEN_SETTINGS_TAB);

        View envExpandRow = ui(R.id.envExpandRow);
        envExpandRow.setOnClickListener(v -> {
            envExpanded = !envExpanded;
            renderConnection();
        });
        ViewCompat.setAccessibilityDelegate(envExpandRow, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
            }
        });
        logExport = new DiagnosticLogExportController(this, new DiagnosticLogExportController.Host() {
            @Override
            public AnalyticsRuntime.ExportLogSurface analyticsSurface() {
                return AnalyticsRuntime.ExportLogSurface.SETTINGS;
            }

            @Override
            public void showMessage(String msg, VigilToast.Tone tone) {
                message(msg, tone);
            }

            @Override
            public void setExportBusy(boolean busy) {
                MaterialButton btn = ui(R.id.settingsExportLogBtn);
                if (btn != null) {
                    btn.setEnabled(!busy);
                }
            }
        });
        // Restore the hierarchy of visited tabs before Android restores their view state.
        if (state != null) {
            if (state.getBoolean(STATE_APPS_TAB_INFLATED)) inflateAppsTab();
            if (state.getBoolean(STATE_SETTINGS_TAB_INFLATED)) inflateSettingsTab();
        }
        PushRuntime.start(this);
        selectTab(selectedTabId);
        renderWatchedSummary();
        handleLaunchActions();
    }

    private void inflateAppsTab() {
        appsTab = this.<ViewStub>ui(R.id.appsTabStub).inflate();
        list = ui(R.id.scroll);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setSaveEnabled(false); // Restore after asynchronous app discovery, not against an empty adapter.
        list.setItemAnimator(null);
        list.addItemDecoration(edgeSpacingDecoration(0, dp(10)));
        appAdapter = new AppListAdapter(this);
        list.setAdapter(appAdapter);
        ui(R.id.chooseAppsBtn).setOnClickListener(v -> chooseApps());
        ui(R.id.scanFcmAppsBtn).setOnClickListener(v -> {
            FcmAppScanner.invalidate();
            SettingsGuard.invalidateLockedAppsCache();
            SystemPushDiagnostics.invalidateCache();
            syncVisibleAppsEvidence(PushRuntime.policySnapshot);
            requestAppRefresh();
        });
        ui(R.id.showAllBtn).setOnClickListener(v -> {
            showAll = !showAll;
            restoredListState = null;
            renderApps();
            resetAppsListScrollToTop();
            AnalyticsRuntime.recordAppFilterAction(
                    this,
                    "apps_tab",
                    "toggle_scope",
                    showAll ? "all" : "watched",
                    attentionOnly,
                    null,
                    null,
                    null,
                    null,
                    lastRenderAppsEffectiveLoaded ? AnalyticsConfig.bucketSearchResultCount(appAdapter.getItemCount()) : null);
        });
        ui(R.id.attentionFilterBtn).setOnClickListener(v -> {
            attentionOnly = !attentionOnly;
            restoredListState = null;
            renderApps();
            resetAppsListScrollToTop();
            AnalyticsRuntime.recordAppFilterAction(
                    this,
                    "apps_tab",
                    "toggle_attention_only",
                    showAll ? "all" : "watched",
                    attentionOnly,
                    null,
                    null,
                    null,
                    null,
                    lastRenderAppsEffectiveLoaded ? AnalyticsConfig.bucketSearchResultCount(appAdapter.getItemCount()) : null);
        });
        syncAppsControlButtons();
    }

    private void inflateSettingsTab() {
        settingsTab = this.<ViewStub>ui(R.id.settingsTabStub).inflate();
        String mode = ThemeHelper.getMode(this);
        ui(R.id.addTileBtn).setOnClickListener(v -> addTile());
        ui(R.id.shizukuGrantBtn).setOnClickListener(v -> showShizukuGrant());
        ui(R.id.adbGrantBtn).setOnClickListener(v -> showAdbGrantDialog());
        ui(R.id.gmsGuardAddBtn).setOnClickListener(v -> onGmsGuardAddClicked(GmsGuardDialogOrigin.SETTINGS));
        ui(R.id.gmsGuardAdbBtn).setOnClickListener(v -> showGmsGuardAdbDialog());
        RadioGroup appearance = ui(R.id.appearanceGroup);
        appearance.check(ThemeHelper.MODE_DARK.equals(mode) ? R.id.themeDark : ThemeHelper.MODE_LIGHT.equals(mode) ? R.id.themeLight : R.id.themeSystem);
        appearance.setOnCheckedChangeListener((v, id) -> {
            String next = id == R.id.themeDark ? ThemeHelper.MODE_DARK : id == R.id.themeLight ? ThemeHelper.MODE_LIGHT : ThemeHelper.MODE_SYSTEM;
            if (!next.equals(ThemeHelper.getMode(this))) {
                ThemeHelper.setMode(this, next);
                recreate();
            }
        });
        ((TextView) ui(R.id.aboutVersionSummary)).setText(
                getString(R.string.about_entry_summary, getString(R.string.app_name), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        ui(R.id.settingsExportLogBtn).setOnClickListener(v -> logExport.startExport());
        ui(R.id.aboutCard).setOnClickListener(v -> startActivity(new Intent(this, AboutActivity.class)));
        renderTileSettings();
    }

    private void handleLaunchActions() {
        Intent launchIntent = getIntent();
        if (launchIntent == null) return;
        if (BuildConfig.DEBUG && launchIntent.hasExtra(GmsFreezeGuard.EXTRA_DEBUG_SIMULATE_HYPEROS)) {
            boolean simulate = launchIntent.getBooleanExtra(GmsFreezeGuard.EXTRA_DEBUG_SIMULATE_HYPEROS, false);
            launchIntent.removeExtra(GmsFreezeGuard.EXTRA_DEBUG_SIMULATE_HYPEROS);
            GmsFreezeGuard.setDebugSimulateHyperOs(simulate);
            renderConnection();
        }
        if (BuildConfig.DEBUG && launchIntent.hasExtra(UpdateRuntime.EXTRA_DEBUG_SIMULATE_UPDATE)) {
            boolean simulate = launchIntent.getBooleanExtra(UpdateRuntime.EXTRA_DEBUG_SIMULATE_UPDATE, false);
            launchIntent.removeExtra(UpdateRuntime.EXTRA_DEBUG_SIMULATE_UPDATE);
            UpdateRuntime.setDebugSimulateUpdate(this, simulate);
            renderUpdateIndicators();
        }
        boolean openDiagnostics = launchIntent.getBooleanExtra("open_diagnostics", false);
        boolean requestRecovery = launchIntent.getBooleanExtra("request_recovery", false);
        boolean fromQsTile = launchIntent.getBooleanExtra("from_qs_tile", false);
        String tileFcmState = launchIntent.getStringExtra("tile_fcm_state");
        if (fromQsTile) {
            launchIntent.removeExtra("from_qs_tile");
            launchIntent.removeExtra("tile_fcm_state");
            if (!GuardTileService.wasTileClickRecordedRecently()) {
                AnalyticsRuntime.recordTileAction(
                        this,
                        "tile_click",
                        AnalyticsRuntime.sanitizeTileFcmState(tileFcmState),
                        false);
            }
        }
        boolean suppressAutoPrompt = launchIntent.getBooleanExtra(
                UpdateRuntime.EXTRA_SUPPRESS_AUTO_UPDATE_PROMPT, false);
        if (suppressAutoPrompt) {
            launchIntent.removeExtra(UpdateRuntime.EXTRA_SUPPRESS_AUTO_UPDATE_PROMPT);
        }
        boolean tilePreferences = android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES
                .equals(launchIntent.getAction());
        boolean suppressedLaunch = openDiagnostics || requestRecovery || suppressAutoPrompt || tilePreferences;
        if (requestRecovery) {
            pendingLaunchEntry = "qs_tile_click";
            pendingLaunchExternal = true;
            pendingLaunchAppOpenRecord = true;
        } else if (openDiagnostics) {
            pendingLaunchEntry = "launcher_shortcut";
            pendingLaunchExternal = true;
            pendingLaunchAppOpenRecord = true;
        } else if (tilePreferences) {
            pendingLaunchEntry = "qs_tile_prefs";
            pendingLaunchExternal = true;
            pendingLaunchAppOpenRecord = true;
        } else {
            pendingLaunchEntry = Intent.ACTION_MAIN.equals(launchIntent.getAction()) ? "launcher" : "other";
            pendingLaunchExternal = false;
            pendingLaunchAppOpenRecord = true;
        }
        if (suppressedLaunch) {
            UpdateRuntime.suppressAutoPromptForNextOrCurrentSession();
            if (updateFlow != null) {
                updateFlow.dismissAutoUpdateDialogIfShowing();
            }
        }
        if (requestRecovery) {
            launchIntent.removeExtra("request_recovery");
            recordReconnectAnalytics("qs_tile");
            PushRuntime.check(this, true);
        }
        if (openDiagnostics) {
            launchIntent.removeExtra("open_diagnostics");
            final String diagSurface = requestRecovery ? "qs_tile" : "launcher_shortcut";
            selectTab(R.id.nav_connection);
            scrollTabToTop(R.id.nav_connection);
            ui(R.id.root).post(() -> openDiagnostics(diagSurface));
        }
    }
    @Override public void recreate() {
        awaitingRecreate = true;
        UpdateRuntime.notifyInternalRecreate();
        super.recreate();
    }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); handleLaunchActions(); }
    @Override protected void onStart() {
        super.onStart();
        PushRuntime.addForeground(this, stateListener);
        GmsFreezeGuard.addListener(gmsGuardListener);
        UpdateRuntime.addListener(updateListener);
        DiagnosticPreferences.prefs(this).registerOnSharedPreferenceChangeListener(tileSettingsListener);
        registerShizukuPackageReceiver();
        renderTileSettings();
        renderUpdateIndicators();
    }
    @Override protected void onStop() {
        unregisterShizukuPackageReceiver();
        DiagnosticPreferences.prefs(this).unregisterOnSharedPreferenceChangeListener(tileSettingsListener);
        UpdateRuntime.removeListener(updateListener);
        GmsFreezeGuard.removeListener(gmsGuardListener);
        PushRuntime.remove(stateListener);
        if (logExport != null) {
            logExport.onStop();
        }
        updateFlow.onStop();
        if (!isChangingConfigurations() && !grantingDiagnosticAccess && !ShizukuBridge.isRequestingPermission()) {
            dismissShizukuConsentDialog();
            finishShizukuSetup();
        }
        super.onStop();
    }
    private void registerShizukuPackageReceiver() {
        if (shizukuPackageReceiverRegistered) return;
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addDataScheme("package");
        filter.addDataSchemeSpecificPart(ShizukuBridge.MANAGER_PACKAGE, PatternMatcher.PATTERN_LITERAL);
        try {
            registerReceiver(shizukuPackageReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            shizukuPackageReceiverRegistered = true;
        } catch (RuntimeException ignored) { }
    }
    private void unregisterShizukuPackageReceiver() {
        if (!shizukuPackageReceiverRegistered) return;
        shizukuPackageReceiverRegistered = false;
        try {
            unregisterReceiver(shizukuPackageReceiver);
        } catch (IllegalArgumentException ignored) { }
    }
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        tileFeedbackActivity = new WeakReference<>(this);
        showPendingTileFeedback();
        showPendingGmsGuardFeedback();
        WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        bars.setAppearanceLightStatusBars(!ThemeHelper.isDark(this)); bars.setAppearanceLightNavigationBars(!ThemeHelper.isDark(this));
        SettingsGuard.invalidateLockedAppsCache();
        if (!DirectGmsAccess.isReady(this)) clearPrivilegedRowSignals();
        if (appsLoaded || !rows.isEmpty()) renderApps();
        requestAppRefresh();
        if (ownedGrantSessionId != 0L && ShizukuBridge.isGrantSessionActive(ownedGrantSessionId)) {
            ShizukuBridge.connect(ownedGrantSessionId);
        }
        shizukuInstalled = ShizukuBridge.isInstalled(this);
        if (ShizukuBridge.isRequestingPermission()) {
            connectionHandler.removeCallbacks(stalePermissionCheck);
            connectionHandler.postDelayed(stalePermissionCheck, 1500L);
        }
        if (ownedGuardPermissionRequestId != 0L
                && ShizukuBridge.isRequestingGuardPermission(ownedGuardPermissionRequestId)) {
            connectionHandler.removeCallbacks(staleGuardPermissionCheck);
            connectionHandler.postDelayed(staleGuardPermissionCheck, 1500L);
        } else {
            ownedGuardPermissionRequestId = 0L;
        }
        updateConnectionRefresh();
        registerUsageStatsOpWatcher();
        renderConnection();
        maybeCheckPostBatteryGmsGuardReset();
        recordPendingAppOpenIfNeeded();
        AnalyticsRuntime.recordTabView(this, tabKey(selectedTabId), "initial");
        scheduleDiagnosticSnapshotFallbackIfNeeded();
        renderUpdateIndicators();
        updateFlow.onResume();
        if (logExport != null) {
            logExport.onResume();
        }
        maybePresentPendingAutoUpdatePrompt();
    }
    @Override protected void onPause() {
        resumed = false;
        unregisterUsageStatsOpWatcher();
        if (postBatteryRetryUntilElapsed > 0L) {
            clearPostBatteryGmsWatch();
        } else if (armedBatteryGmsWatch && !isChangingConfigurations()) {
            pausedAfterBatteryGmsWatch = true;
        }
        if (logExport != null) {
            logExport.onPause();
        }
        updateFlow.onPause();
        if (tileFeedbackActivity.get() == this) tileFeedbackActivity.clear();
        connectionHandler.removeCallbacks(stalePermissionCheck);
        connectionHandler.removeCallbacks(staleGuardPermissionCheck);
        connectionHandler.removeCallbacks(diagnosticSnapshotFallbackRunnable);
        cancelDetailEvidenceExpiry();
        cancelListEvidenceExpiry();
        clearToolbarRefreshUiState();
        updateConnectionRefresh();
        super.onPause();
    }
    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        handlePostBatteryWindowFocusChange(hasFocus);
    }
    private void handlePostBatteryWindowFocusChange(boolean hasFocus) {
        if (!hasFocus) {
            if (armedBatteryGmsWatch && postBatteryRetryUntilElapsed == 0L && !isChangingConfigurations()) {
                pausedAfterBatteryGmsWatch = true;
            }
        } else if (resumed) {
            maybeCheckPostBatteryGmsGuardReset();
        }
    }
    private void registerUsageStatsOpWatcher() {
        if (watchingUsageStatsOp) return;
        try {
            AppOpsManager ops = getSystemService(AppOpsManager.class);
            if (ops != null) {
                ops.startWatchingMode(AppOpsManager.OPSTR_GET_USAGE_STATS, getPackageName(), usageStatsOpListener);
                watchingUsageStatsOp = true;
            }
        } catch (RuntimeException ignored) { }
    }
    private void unregisterUsageStatsOpWatcher() {
        if (!watchingUsageStatsOp) return;
        watchingUsageStatsOp = false;
        try {
            AppOpsManager ops = getSystemService(AppOpsManager.class);
            if (ops != null) {
                ops.stopWatchingMode(usageStatsOpListener);
            }
        } catch (RuntimeException ignored) { }
    }
    private void onForegroundUsageStatsOpChanged() {
        if (isFinishing() || isDestroyed() || !resumed) return;
        if (!DirectGmsAccess.isReady(this) || !envAccessChecker.getAsBoolean()) {
            PushRuntime.clearPrivilegedPolicySignals();
            EnhancedRuntime.invalidate(this);
            clearPrivilegedRowSignals();
            syncVisibleAppsEvidence(PushRuntime.policySnapshot);
            renderConnection();
        }
    }
    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        lastStabilityStacked = null;
        adaptStabilityGridLayout(newConfig.screenWidthDp, newConfig.fontScale);
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString(STATE_SELECTED_TAB, tabKey(selectedTabId));
        state.putBoolean(STATE_APPS_TAB_INFLATED, appsTab != null);
        state.putBoolean(STATE_SETTINGS_TAB_INFLATED, settingsTab != null);
        state.putBoolean("show_all", showAll);
        state.putBoolean(STATE_ATTENTION_ONLY, attentionOnly);
        state.putBoolean(STATE_RECONNECT_ROW_VISIBLE, reconnectRowVisible);
        state.putBoolean(STATE_ENV_EXPANDED, envExpanded);
        state.putLong(STATE_GUARD_PERM_REQUEST_ID, ownedGuardPermissionRequestId);
        state.putBoolean(STATE_ARMED_BATTERY_GMS_WATCH, armedBatteryGmsWatch);
        state.putBoolean(STATE_PAUSED_AFTER_BATTERY_GMS_WATCH, pausedAfterBatteryGmsWatch);
        if (pendingScrollToTop) {
            state.remove("list_state");
        } else if (restoredListState != null) {
            state.putParcelable("list_state", restoredListState);
        } else if (list != null) {
            state.putParcelable("list_state", list.getLayoutManager().onSaveInstanceState());
        }
        updateFlow.onSaveInstanceState(state);
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy() {
        UpdateRuntime.removeListener(updateListener);
        if (logExport != null) {
            logExport.onDestroy();
        }
        if (updateFlow != null) {
            updateFlow.onDestroy();
        }
        dismissShizukuConsentDialog();
        if (activeShizukuMissingDialog != null) {
            activeShizukuMissingDialog.setOnDismissListener(null);
            activeShizukuMissingDialog.dismiss();
            activeShizukuMissingDialog = null;
        }
        if (activeAdbGrantDialog != null) {
            activeAdbGrantDialog.setOnDismissListener(null);
            activeAdbGrantDialog.dismiss();
            activeAdbGrantDialog = null;
        }
        if (activeLockHelpDialog != null) {
            activeLockHelpDialog.setOnDismissListener(null);
            activeLockHelpDialog.dismiss();
            activeLockHelpDialog = null;
        }
        if (activeGmsGuardConsentDialog != null) {
            activeGmsGuardConsentDialog.setOnDismissListener(null);
            activeGmsGuardConsentDialog.dismiss();
            activeGmsGuardConsentDialog = null;
        }
        if (activeGmsGuardShizukuDialog != null) {
            activeGmsGuardShizukuDialog.setOnDismissListener(null);
            activeGmsGuardShizukuDialog.dismiss();
            activeGmsGuardShizukuDialog = null;
            activeGmsGuardShizukuDialogKind = 0;
        }
        if (activeGmsGuardAdbDialog != null) {
            activeGmsGuardAdbDialog.setOnDismissListener(null);
            activeGmsGuardAdbDialog.dismiss();
            activeGmsGuardAdbDialog = null;
        }
        if (isFinishing() && ownedGuardPermissionRequestId != 0L) {
            ShizukuBridge.cancelGuardPermissionRequest(ownedGuardPermissionRequestId);
            ownedGuardPermissionRequestId = 0L;
        }
        dismissEnvInfoDialog();
        if (activeAppSheet != null) {
            VigilToast.dismissFor(activeAppSheet);
            activeAppSheet.setOnDismissListener(null);
            activeAppSheet.dismiss();
            activeAppSheet = null;
            activeSheetPackage = null;
            activeSheetRow = null;
            activeSheetFromScannedRows = false;
            activeSheetBaselineAppPolicy = null;
        }
        unregisterUsageStatsOpWatcher();
        clearPostBatteryGmsWatch();
        cancelDetailEvidenceExpiry();
        cancelListEvidenceExpiry();
        postBatteryToastSheet = null;
        postBatteryToastRemainingMs = 0L;
        postBatteryToastNoAutoTimeout = false;
        if (activePostBatteryGmsToast != null) {
            activePostBatteryGmsToast.dismissImmediate();
            activePostBatteryGmsToast = null;
        }
        VigilToast.dismissFor(this);
        finishShizukuSetup();
        clearToolbarRefreshUiState();
        connectionHandler.removeCallbacks(stalePermissionCheck);
        connectionHandler.removeCallbacks(staleGuardPermissionCheck);
        connectionHandler.removeCallbacks(diagnosticSnapshotFallbackRunnable);
        EnhancedRuntime.stopRefreshing(connectionSurface);
        GmsFreezeGuard.removeListener(gmsGuardListener);
        PushRuntime.remove(stateListener); worker.shutdownNow(); super.onDestroy();
    }
    private void openShizuku() {
        boolean wasInstalled = shizukuInstalled;
        shizukuInstalled = ShizukuBridge.isInstalled(this);
        if (!shizukuInstalled) {
            if (wasInstalled) renderConnection();
            showShizukuNotInstalledDialog();
            return;
        }
        if (!wasInstalled) renderConnection();
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage(ShizukuBridge.MANAGER_PACKAGE);
            if (intent != null) {
                startActivity(intent);
                UpdateRuntime.notifyOutboundNavigation();
                return;
            }
        } catch (RuntimeException ignored) { }
        message(getString(R.string.shizuku_open_failed), VigilToast.Tone.WARNING);
    }
    private void check(boolean recovery) {
        PushRuntime.check(this, recovery);
        renderConnection();
    }

    float toolbarRefreshIconRotationDegrees() {
        return refreshIconRotationDegrees;
    }

    private void setRefreshIconRotation(float degrees) {
        float normalized = normalizeAngle(degrees);
        refreshIconRotationDegrees = normalized;
        MaterialButton btn = ui(R.id.toolbarRefreshBtn);
        if (btn != null) {
            Drawable icon = btn.getIcon();
            if (icon != null) {
                int level = Math.min(10000, Math.max(0, Math.round((normalized / 360f) * 10000f)));
                icon.mutate().setLevel(level);
            }
        }
    }

    private void hideToolbarRefreshStatusView() {
        TextView statusView = ui(R.id.toolbarRefreshStatus);
        if (statusView != null) {
            ViewCompat.setAccessibilityLiveRegion(statusView, ViewCompat.ACCESSIBILITY_LIVE_REGION_NONE);
            statusView.setText("");
            statusView.setVisibility(View.GONE);
        }
    }

    private long refreshStatusTimeoutMs(boolean success) {
        if (refreshStatusDurationOverrideMs >= 0L) {
            return refreshStatusDurationOverrideMs;
        }
        int baseMs = (int) (success ? DEFAULT_REFRESH_SUCCESS_DURATION_MS : DEFAULT_REFRESH_FAILURE_DURATION_MS);
        AccessibilityManager am = getSystemService(AccessibilityManager.class);
        if (am != null) {
            return Math.max(baseMs, am.getRecommendedTimeoutMillis(baseMs, AccessibilityManager.FLAG_CONTENT_TEXT));
        }
        return baseMs;
    }

    private void triggerManualToolbarRefresh() {
        if (!resumed || isFinishing() || isDestroyed() || selectedTabId != R.id.nav_connection) return;
        connectionHandler.removeCallbacks(hideRefreshStatusRunnable);
        hideToolbarRefreshStatusView();
        activeManualRefreshTicket = PushRuntime.checkWithTicket(this, false);
        startRefreshSpinAnimation();
        renderConnection();
    }

    private void startRefreshSpinAnimation() {
        MaterialButton btn = ui(R.id.toolbarRefreshBtn);
        if (btn == null) return;
        ViewCompat.setStateDescription(btn, getString(R.string.checking));
        cancelRefreshSettleAnimator(false);
        if (!ValueAnimator.areAnimatorsEnabled()) {
            cancelRefreshSpinAnimator(true);
            return;
        }
        if (refreshSpinAnimator != null && refreshSpinAnimator.isRunning()) {
            return;
        }
        float startAngle = normalizeAngle(refreshIconRotationDegrees);
        refreshSpinMoved = false;
        ValueAnimator animator = ValueAnimator.ofFloat(startAngle, startAngle + 360f);
        animator.setDuration(REFRESH_SPIN_DURATION_MS);
        animator.setInterpolator(new LinearInterpolator());
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setRepeatMode(ValueAnimator.RESTART);
        animator.addUpdateListener(anim -> {
            if (!ValueAnimator.areAnimatorsEnabled()) {
                cancelRefreshSpinAnimator(true);
                return;
            }
            float value = (Float) anim.getAnimatedValue();
            if (Math.abs(value - startAngle) > 1f) {
                refreshSpinMoved = true;
            }
            setRefreshIconRotation(value);
        });
        refreshSpinAnimator = animator;
        animator.start();
    }

    private void settleRefreshSpinAnimation() {
        MaterialButton btn = ui(R.id.toolbarRefreshBtn);
        if (btn == null) return;
        ViewCompat.setStateDescription(btn, null);
        cancelRefreshSpinAnimator(false);
        cancelRefreshSettleAnimator(false);
        if (!ValueAnimator.areAnimatorsEnabled()) {
            refreshSpinMoved = false;
            setRefreshIconRotation(0f);
            return;
        }
        float current = normalizeAngle(refreshIconRotationDegrees);
        boolean completedBeforeFirstFrame = !refreshSpinMoved && (current <= 1f || current >= 359f);
        refreshSpinMoved = false;
        if (!completedBeforeFirstFrame && (current <= 1f || current >= 359f)) {
            setRefreshIconRotation(0f);
            return;
        }
        float startAngle = completedBeforeFirstFrame ? 0f : current;
        float remaining = 360f - startAngle;
        long duration;
        Interpolator interpolator;
        if (completedBeforeFirstFrame) {
            // Instant/offline checks can finish before the first VSync tick; still play one clean turn.
            duration = REFRESH_SINGLE_TURN_DURATION_MS;
            interpolator = new AccelerateDecelerateInterpolator();
        } else {
            float spinVelocityDegPerMs = 360f / REFRESH_SPIN_DURATION_MS;
            // DecelerateInterpolator(f) starts with derivative 2 * f. Choose duration and factor jointly
            // so the initial settle angular velocity matches spinVelocityDegPerMs exactly without speeding up.
            float linearDurationMs = remaining / spinVelocityDegPerMs;
            float defaultDecelDurationMs = 2f * linearDurationMs;
            if (defaultDecelDurationMs <= REFRESH_SETTLE_MAX_DURATION_MS) {
                duration = Math.max(80L, Math.round(defaultDecelDurationMs));
            } else {
                duration = Math.max(REFRESH_SETTLE_MAX_DURATION_MS, Math.round(linearDurationMs));
            }
            float decelFactor = Math.max(0.5f, (spinVelocityDegPerMs * duration) / (2f * remaining));
            interpolator = new DecelerateInterpolator(decelFactor);
        }
        ValueAnimator settle = ValueAnimator.ofFloat(startAngle, 360f);
        settle.setDuration(duration);
        settle.setInterpolator(interpolator);
        settle.addUpdateListener(anim -> {
            if (!ValueAnimator.areAnimatorsEnabled()) {
                cancelRefreshSettleAnimator(true);
                return;
            }
            setRefreshIconRotation((Float) anim.getAnimatedValue());
        });
        settle.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                setRefreshIconRotation(0f);
                if (refreshSettleAnimator == animation) refreshSettleAnimator = null;
            }
            @Override public void onAnimationCancel(Animator animation) {
                setRefreshIconRotation(0f);
                if (refreshSettleAnimator == animation) refreshSettleAnimator = null;
            }
        });
        refreshSettleAnimator = settle;
        settle.start();
    }

    private void cancelRefreshSpinAnimator(boolean resetRotation) {
        if (refreshSpinAnimator != null) {
            ValueAnimator anim = refreshSpinAnimator;
            refreshSpinAnimator = null;
            anim.removeAllUpdateListeners();
            anim.removeAllListeners();
            anim.cancel();
        }
        if (resetRotation) {
            setRefreshIconRotation(0f);
        }
    }

    private void cancelRefreshSettleAnimator(boolean resetRotation) {
        if (refreshSettleAnimator != null) {
            ValueAnimator anim = refreshSettleAnimator;
            refreshSettleAnimator = null;
            anim.removeAllUpdateListeners();
            anim.removeAllListeners();
            anim.cancel();
        }
        if (resetRotation) {
            setRefreshIconRotation(0f);
        }
    }

    private void clearToolbarRefreshUiState() {
        activeManualRefreshTicket = null;
        refreshSpinMoved = false;
        connectionHandler.removeCallbacks(hideRefreshStatusRunnable);
        cancelRefreshSpinAnimator(false);
        cancelRefreshSettleAnimator(false);
        setRefreshIconRotation(0f);
        View btn = ui(R.id.toolbarRefreshBtn);
        if (btn != null) {
            ViewCompat.setStateDescription(btn, null);
        }
        hideToolbarRefreshStatusView();
    }

    private void maybeCompleteManualToolbarRefresh(
            PushRuntime.PolicySnapshot snapshot,
            PushRuntime.ProbeSnapshot probe,
            EnhancedStatus.Snapshot enhanced) {
        PushRuntime.RefreshTicket ticket = activeManualRefreshTicket;
        if (ticket == null) return;
        if (!resumed || selectedTabId != R.id.nav_connection || isFinishing() || isDestroyed()) {
            clearToolbarRefreshUiState();
            return;
        }
        EnhancedRuntime.Completion enhancedCompletion = EnhancedRuntime.explicitCompletion();
        int requiredEnhancedSeq = Math.max(ticket.enhancedSequence(), EnhancedRuntime.validFromSequence());
        if (snapshot.revision() < ticket.policyRevision()
                || probe.sequence() < ticket.probeSequence()
                || probe.networkRevision() != PushRuntime.currentNetworkRevision()
                || probe.state() == NetworkProbe.State.NOT_CHECKED
                || enhancedCompletion.sequence() < requiredEnhancedSeq) {
            return;
        }
        activeManualRefreshTicket = null;
        settleRefreshSpinAnimation();
        EnhancedStatus.Access effectiveEnhancedAccess = enhanced.access == EnhancedStatus.Access.READY
                ? enhancedCompletion.access()
                : EnhancedStatus.Access.NOT_GRANTED;
        EnhancedStatus.Result effectiveEnhancedResult = effectiveEnhancedAccess == EnhancedStatus.Access.READY
                ? enhancedCompletion.result()
                : EnhancedStatus.Result.NOT_CHECKED;
        boolean success = ConnectionUiPolicy.isManualRefreshSuccessful(
                probe.state(),
                effectiveEnhancedAccess,
                effectiveEnhancedResult,
                snapshot.systemPolicy().gmsAvailable());
        TextView statusView = ui(R.id.toolbarRefreshStatus);
        if (statusView != null) {
            ViewCompat.setAccessibilityLiveRegion(statusView, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE);
            statusView.setText(success ? R.string.refresh_succeeded : R.string.refresh_failed);
            statusView.setTextColor(MaterialColors.getColor(statusView,
                    success ? com.google.android.material.R.attr.colorOnSurfaceVariant
                            : androidx.appcompat.R.attr.colorError));
            statusView.setVisibility(View.VISIBLE);
            connectionHandler.removeCallbacks(hideRefreshStatusRunnable);
            connectionHandler.postDelayed(hideRefreshStatusRunnable, refreshStatusTimeoutMs(success));
        }
    }

    private static float normalizeAngle(float angle) {
        float mod = angle % 360f;
        return mod < 0f ? mod + 360f : mod;
    }

    private String time(long date) { return date <= 0 ? getString(R.string.network_none) : DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(new Date(date)); }
    private void set(int id, String value) { ((TextView) ui(id)).setText(value); }
    void renderConnection() {
        renderConnection(PushRuntime.policySnapshot);
    }
    void renderConnection(PushRuntime.PolicySnapshot snapshot) {
        PushRuntime.ProbeSnapshot probe = PushRuntime.probeSnapshot;
        boolean ownAccess = DirectGmsAccess.isReady(this);
        boolean envAccess = envAccessChecker.getAsBoolean();
        if (!ownAccess) {
            if (!envAccess && (PushRuntime.policySnapshot.systemPolicy().hasDiagnosticDumpSignals()
                    || PushRuntime.policySnapshot.appPolicy().lockedAppsFromDump())) {
                PushRuntime.clearPrivilegedPolicySignals();
            }
            clearPrivilegedRowSignals();
        }
        SystemPushPolicy policy = envAccess
                ? snapshot.systemPolicy()
                : snapshot.systemPolicy().withoutDiagnosticDumpSignals();
        policy = applyGmsAvailableTestOverride(policy);
        boolean romSupported = GmsFreezeGuard.isHyperOsDevice();
        Boolean liveGmsAvailable = romSupported ? GmsFreezeGuard.readGmsAvailableState(this) : null;
        policy = reconcileHyperOsGmsAvailability(policy, romSupported, liveGmsAvailable);
        boolean gmsReady = Boolean.TRUE.equals(policy.gmsAvailable());
        Boolean gmsListed = romSupported && gmsReady
                ? GmsFreezeGuard.readGmsListed(this)
                : null;
        renderEnvironment(
                probe.state(),
                policy,
                envAccess,
                PushRuntime.busy(),
                PushRuntime.isDiagnosticsBusy(),
                romSupported,
                gmsListed);
        lastEnvPolicyRevision = snapshot.revision();
        EnhancedStatus.Snapshot enhanced = EnhancedRuntime.snapshot(this);
        renderEnhanced(enhanced);
        renderGmsGuardSettings(romSupported, gmsReady, gmsListed);
        if (postBatteryRetryUntilElapsed > 0L && resumed) {
            maybeCheckPostBatteryGmsGuardReset();
        }
        maybeCompleteManualToolbarRefresh(snapshot, probe, enhanced);
        PushRuntime.PolicySnapshot effectiveSnapshot = envAccess ? snapshot : PushRuntime.policySnapshot;
        refreshActiveAppSheetIfShowing(ownAccess ? snapshot : PushRuntime.policySnapshot);
        syncVisibleAppsEvidence(effectiveSnapshot);
        continuePendingShizukuGrant();
        maybeRecordDiagnosticSnapshot(false);
    }

    static boolean shouldStackStabilityMetrics(int screenWidthDp, float fontScale) {
        float effectiveWidthDp = screenWidthDp / Math.max(1f, fontScale);
        return effectiveWidthDp < 300f;
    }

    void adaptStabilityGridLayout() {
        Configuration config = getResources().getConfiguration();
        adaptStabilityGridLayout(config.screenWidthDp, config.fontScale);
    }

    void adaptStabilityGridLayout(int screenWidthDp, float fontScale) {
        LinearLayout metricsRow = ui(R.id.stabilityMetricsRow);
        if (metricsRow == null) return;
        boolean stacked = shouldStackStabilityMetrics(screenWidthDp, fontScale);
        if (lastStabilityStacked != null && lastStabilityStacked == stacked) return;
        lastStabilityStacked = stacked;

        View dropsCol = ui(R.id.stabilityDropsCol);
        View delayCol = ui(R.id.stabilityDelayCol);
        View divider = ui(R.id.stabilityMetricsDivider);

        metricsRow.setOrientation(stacked ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams colParamsA = stacked
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams colParamsB = stacked
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f)
                : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dropsCol.setLayoutParams(colParamsA);
        delayCol.setLayoutParams(colParamsB);

        LinearLayout.LayoutParams divParams = stacked
                ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
                : new LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT);
        if (stacked) {
            divParams.setMarginStart(0);
            divParams.setMarginEnd(0);
            divParams.topMargin = dp(8);
            divParams.bottomMargin = dp(8);
        } else {
            divParams.setMarginStart(dp(12));
            divParams.setMarginEnd(dp(12));
            divParams.topMargin = 0;
            divParams.bottomMargin = 0;
        }
        divider.setLayoutParams(divParams);
    }

    void setEnvironmentExpanded(boolean expanded) {
        if (envExpanded != expanded) {
            envExpanded = expanded;
            renderConnection();
        }
    }

    private int statusOkColor() {
        return MaterialColors.harmonizeWithPrimary(this, getColor(R.color.md_status_ok));
    }

    private int statusOkContainerColor() {
        return MaterialColors.harmonizeWithPrimary(this, getColor(R.color.md_status_ok_container));
    }

    private int onStatusOkContainerColor() {
        return MaterialColors.harmonizeWithPrimary(this, getColor(R.color.md_on_status_ok_container));
    }

    private int toneDotColor(View anchor, EnvironmentUiModel.Tone tone) {
        if (tone == EnvironmentUiModel.Tone.OK) return statusOkColor();
        if (tone == EnvironmentUiModel.Tone.ADVISORY) {
            return MaterialColors.getColor(anchor, androidx.appcompat.R.attr.colorPrimary);
        }
        if (tone == EnvironmentUiModel.Tone.ANOMALY) {
            return MaterialColors.getColor(anchor, androidx.appcompat.R.attr.colorError);
        }
        return MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorOutline);
    }

    private void bindEnvRowInteraction(View row, Supplier<EnvironmentUiModel.ActionKind> actionSupplier) {
        bindEnvRowInteraction(row, actionSupplier, () -> handleEnvironmentAction(actionSupplier.get()),
                () -> envActionLabelRes(actionSupplier.get(), lastGmsPackageInstalled),
                () -> 0);
    }

    private void bindEnvRowInteraction(
            View row,
            Supplier<EnvironmentUiModel.ActionKind> actionSupplier,
            Runnable onClick,
            java.util.function.IntSupplier labelResSupplier,
            java.util.function.IntSupplier blockedStateResSupplier) {
        row.setOnClickListener(v -> onClick.run());
        ViewCompat.setAccessibilityDelegate(row, new AccessibilityDelegateCompat() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                int blockedStateRes = blockedStateResSupplier.getAsInt();
                if (blockedStateRes != 0) {
                    info.setClickable(false);
                    info.removeAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK);
                    info.setStateDescription(getString(blockedStateRes));
                    return;
                }
                info.setClassName(Button.class.getName());
                int labelRes = labelResSupplier.getAsInt();
                if (labelRes != 0) {
                    info.addAction(new AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                            AccessibilityNodeInfoCompat.ACTION_CLICK, getString(labelRes)));
                }
            }
        });
    }

    private int gmsGuardQuickActionBlockedStateRes(GmsFreezeGuardUiModel.QuickActionMode mode) {
        if (mode == GmsFreezeGuardUiModel.QuickActionMode.ADDING) {
            return R.string.gms_guard_repairing;
        }
        if (mode == GmsFreezeGuardUiModel.QuickActionMode.CONNECTING) {
            return R.string.shizuku_grant_connect_first;
        }
        return (grantingDiagnosticAccess || ShizukuBridge.isGrantInFlight())
                ? R.string.shizuku_grant_working
                : R.string.shizuku_connecting;
    }

    private static int gmsGuardQuickActionLabelRes(GmsFreezeGuardUiModel.QuickActionMode mode) {
        if (mode == GmsFreezeGuardUiModel.QuickActionMode.ADDING) {
            return R.string.gms_guard_adding_button;
        }
        if (mode == GmsFreezeGuardUiModel.QuickActionMode.CONNECTING) {
            return R.string.shizuku_connecting;
        }
        if (mode == GmsFreezeGuardUiModel.QuickActionMode.ADD_IN_PLACE) {
            return R.string.env_action_add_gms_guard;
        }
        if (mode == GmsFreezeGuardUiModel.QuickActionMode.START_SHIZUKU) {
            return R.string.env_action_start_shizuku_gms_guard;
        }
        return R.string.env_action_open_gms_guard;
    }

    private boolean isShizukuInstalledNow() {
        return ShizukuBridge.installedOverrideForTest != null
                ? ShizukuBridge.installedOverrideForTest
                : shizukuInstalled;
    }

    private GmsFreezeGuardUiModel.QuickActionEvaluation evaluateCurrentGmsGuardQuickAction(boolean needsAttention) {
        return GmsFreezeGuardUiModel.evaluateQuickAction(
                needsAttention,
                isShizukuInstalledNow(),
                ShizukuBridge.isRunning(),
                GmsFreezeGuard.isAddingInFlight(),
                ShizukuBridge.isRequestingGuardPermission(),
                isDiagnosticGrantBusy());
    }

    private GmsFreezeGuardUiModel.QuickActionEvaluation evaluateCurrentPostBatteryQuickAction() {
        return GmsFreezeGuardUiModel.evaluateQuickAction(
                true,
                false,
                ShizukuBridge.isRunning(),
                GmsFreezeGuard.isAddingInFlight(),
                ShizukuBridge.isRequestingGuardPermission(),
                isDiagnosticGrantBusy());
    }

    private static int envActionLabelRes(EnvironmentUiModel.ActionKind action, boolean gmsPackageInstalled) {
        if (action == null) return 0;
        switch (action) {
            case OPEN_WIRELESS_SETTINGS: return R.string.env_a11y_open_network_settings;
            case OPEN_VPN_SETTINGS: return R.string.env_a11y_open_vpn_settings;
            case OPEN_GMS_APP_SETTINGS:
                return gmsPackageInstalled ? R.string.env_a11y_open_gms_settings : R.string.env_a11y_open_sync_settings;
            case OPEN_SYNC_SETTINGS: return R.string.env_a11y_open_sync_settings;
            case OPEN_GMS_BATTERY_SETTINGS:
                return gmsPackageInstalled ? R.string.env_a11y_open_gms_battery : R.string.env_a11y_open_sync_settings;
            case OPEN_GMS_DOZE_SETTINGS:
                return gmsPackageInstalled ? R.string.env_a11y_open_gms_doze_settings : R.string.env_a11y_open_sync_settings;
            case OPEN_GMS_GUARD_SETTINGS:
                return R.string.env_action_open_gms_guard;
            case OPEN_SETTINGS_TAB: return R.string.env_a11y_open_settings_tab;
            case SHOW_GMS_FREEZER_DIALOG:
            case SHOW_DEEP_DOZE_DIALOG:
                return R.string.env_action_view_details;
            case NONE:
            default:
                return 0;
        }
    }

    private static int deepDozeDialogBodyRes(EnvironmentUiModel.DeepDozeDetail detail) {
        return detail == EnvironmentUiModel.DeepDozeDetail.SHORTENED
                ? R.string.env_deep_doze_dialog_body
                : R.string.env_deep_doze_info_dialog_body;
    }

    private EnvironmentUiModel.ActionKind defaultKeepAliveFallbackAction() {
        return GmsFreezeGuard.isHyperOsDevice() && GmsFreezeGuard.readGmsListed(this) != null
                ? EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS
                : EnvironmentUiModel.ActionKind.OPEN_GMS_BATTERY_SETTINGS;
    }

    private static int gmsFreezerDialogBodyRes(EnvironmentUiModel.KeepAliveDetail detail) {
        if (detail == EnvironmentUiModel.KeepAliveDetail.HYPEROS_LISTED_AND_FREEZER
                || detail == EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNKNOWN_DOZE_LISTED_FREEZER) {
            return R.string.env_gms_freezer_dialog_body_listed;
        }
        if (detail == EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNAVAILABLE_AND_FREEZER
                || detail == EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNKNOWN_DOZE_UNAVAILABLE_FREEZER) {
            return R.string.env_gms_freezer_dialog_body_hyperos;
        }
        return R.string.env_gms_freezer_dialog_body;
    }

    private static int gmsFreezerDialogPositiveRes(EnvironmentUiModel.KeepAliveDetail detail) {
        if (detail == EnvironmentUiModel.KeepAliveDetail.HYPEROS_LISTED_AND_FREEZER
                || detail == EnvironmentUiModel.KeepAliveDetail.HYPEROS_UNKNOWN_DOZE_LISTED_FREEZER) {
            return 0;
        }
        return R.string.env_action_gms_battery;
    }

    private static SystemPushPolicy applyGmsAvailableTestOverride(SystemPushPolicy policy) {
        Boolean gmsAvailableOverride = GmsFreezeGuard.gmsAvailableOverrideForTest;
        if (gmsAvailableOverride == null || policy == null || gmsAvailableOverride.equals(policy.gmsAvailable())) {
            return policy;
        }
        return SystemPushPolicy.evaluate(
                gmsAvailableOverride,
                policy.gmsIgnoresDoze(),
                policy.autoSyncEnabled(),
                policy.gmsFreezer(),
                policy.deepDoze());
    }

    private static SystemPushPolicy reconcileHyperOsGmsAvailability(
            SystemPushPolicy policy, boolean romSupported, Boolean liveGmsAvailable) {
        if (!romSupported || policy == null || liveGmsAvailable == null) {
            return policy;
        }
        if (Boolean.FALSE.equals(liveGmsAvailable) && !Boolean.FALSE.equals(policy.gmsAvailable())) {
            return SystemPushPolicy.evaluate(
                    Boolean.FALSE, null, policy.autoSyncEnabled(), null, policy.deepDoze());
        }
        if (Boolean.TRUE.equals(liveGmsAvailable) && !Boolean.TRUE.equals(policy.gmsAvailable())) {
            return SystemPushPolicy.evaluate(
                    Boolean.TRUE, null, policy.autoSyncEnabled(), null, policy.deepDoze());
        }
        return policy;
    }

    private record LiveEnvironmentCheck(
            NetworkProbe.State probeState,
            SystemPushPolicy policy,
            boolean ownAccess,
            boolean networkBusy,
            boolean diagnosticsBusy,
            boolean romSupported,
            Boolean gmsListed,
            EnvironmentUiModel.Evaluation eval) { }

    private LiveEnvironmentCheck evaluateLiveEnvironmentSnapshot() {
        boolean ownAccess = envAccessChecker.getAsBoolean();
        boolean romSupported = GmsFreezeGuard.isHyperOsDevice();
        Boolean liveGmsAvailable = romSupported ? GmsFreezeGuard.readGmsAvailableState(this) : null;
        NetworkProbe.State probeState;
        SystemPushPolicy basePolicy;
        boolean networkBusy;
        boolean diagnosticsBusy;
        if (lastEnvPolicyRevision >= 0) {
            PushRuntime.PolicySnapshot latest = PushRuntime.policySnapshot;
            probeState = PushRuntime.probeSnapshot.state();
            basePolicy = latest.systemPolicy();
            networkBusy = PushRuntime.busy();
            diagnosticsBusy = PushRuntime.isDiagnosticsBusy();
        } else {
            probeState = lastEnvProbeState;
            basePolicy = lastEnvPolicy;
            networkBusy = lastEnvNetworkBusy;
            diagnosticsBusy = lastEnvDiagnosticsBusy;
        }
        SystemPushPolicy latestPolicy = reconcileHyperOsGmsAvailability(
                applyGmsAvailableTestOverride(basePolicy), romSupported, liveGmsAvailable);
        if (lastEnvPolicyRevision >= 0
                && latestPolicy != null
                && Boolean.TRUE.equals(latestPolicy.gmsAvailable())) {
            Boolean liveDoze = PushRuntime.readGmsDoze(this);
            if (liveDoze != null && !liveDoze.equals(latestPolicy.gmsIgnoresDoze())) {
                latestPolicy = SystemPushPolicy.evaluate(
                        Boolean.TRUE,
                        liveDoze,
                        latestPolicy.autoSyncEnabled(),
                        latestPolicy.gmsFreezer(),
                        latestPolicy.deepDoze());
            }
        }
        Boolean gmsListed = romSupported && latestPolicy != null && Boolean.TRUE.equals(latestPolicy.gmsAvailable())
                ? GmsFreezeGuard.readGmsListed(this)
                : null;
        EnvironmentUiModel.Evaluation eval = EnvironmentUiModel.evaluate(
                probeState,
                latestPolicy,
                ownAccess,
                networkBusy,
                diagnosticsBusy,
                romSupported,
                gmsListed);
        return new LiveEnvironmentCheck(
                probeState, latestPolicy, ownAccess, networkBusy, diagnosticsBusy, romSupported, gmsListed, eval);
    }

    private void applyLiveEnvironmentToUi(LiveEnvironmentCheck live) {
        if (lastEnvPolicyRevision >= 0) {
            int savedRevision = lastEnvPolicyRevision;
            renderEnvironment(
                    live.probeState(),
                    live.policy(),
                    live.ownAccess(),
                    live.networkBusy(),
                    live.diagnosticsBusy(),
                    live.romSupported(),
                    live.gmsListed());
            lastEnvPolicyRevision = savedRevision;
            boolean gmsReady = live.policy() != null && Boolean.TRUE.equals(live.policy().gmsAvailable());
            renderGmsGuardSettings(live.romSupported(), gmsReady, live.gmsListed());
        } else {
            lastEnvEval = live.eval();
            lastEnvGuardQuickAction = evaluateCurrentGmsGuardQuickAction(live.eval().needsGmsGuardAttention());
        }
    }

    private void handleKeepAliveEnvironmentClick() {
        if (lastEnvEval == null) {
            handleEnvironmentAction(defaultKeepAliveFallbackAction(), null);
            return;
        }
        boolean clickedGuardQuickAdd = lastEnvEval.keepAliveAction() == EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS
                && lastEnvEval.needsGmsGuardAttention()
                && lastEnvGuardQuickAction.usesInPlaceFlow();
        LiveEnvironmentCheck live = evaluateLiveEnvironmentSnapshot();
        if (live.eval().keepAliveAction() != lastEnvEval.keepAliveAction()
                || live.eval().keepAliveDetail() != lastEnvEval.keepAliveDetail()
                || live.eval().needsGmsGuardAttention() != lastEnvEval.needsGmsGuardAttention()) {
            applyLiveEnvironmentToUi(live);
        }
        if (clickedGuardQuickAdd) {
            if (live.eval().needsGmsGuardAttention()) {
                handleEnvironmentGmsGuardAction(true, live);
                return;
            }
            if (Boolean.TRUE.equals(live.gmsListed())) {
                AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "already_listed");
                message(getString(R.string.gms_guard_repair_already_listed), VigilToast.Tone.INFO);
            }
            return;
        }
        if (live.eval().keepAliveAction() == EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS
                && live.eval().needsGmsGuardAttention()) {
            handleEnvironmentGmsGuardAction(false, live);
            return;
        }
        handleEnvironmentAction(live.eval().keepAliveAction(), live.eval().keepAliveDetail());
    }

    private void handleGmsGuardButtonClick() {
        if (lastEnvEval == null) {
            AnalyticsRuntime.recordSettingsShortcutClick(this, "gms_unrestricted_card", "environment", null, null);
            openGmsGuardSettingsCard();
            return;
        }
        boolean wasInPlaceQuickAdd = lastEnvEval.needsGmsGuardAttention()
                && lastEnvGuardQuickAction.usesInPlaceFlow();
        LiveEnvironmentCheck live = evaluateLiveEnvironmentSnapshot();
        if (live.eval().needsGmsGuardAttention()) {
            handleEnvironmentGmsGuardAction(wasInPlaceQuickAdd, live);
            return;
        }
        applyLiveEnvironmentToUi(live);
        if (wasInPlaceQuickAdd) {
            if (Boolean.TRUE.equals(live.gmsListed())) {
                AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "already_listed");
                message(getString(R.string.gms_guard_repair_already_listed), VigilToast.Tone.INFO);
            }
            return;
        }
        if (live.eval().keepAliveAction() == EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS) {
            AnalyticsRuntime.recordSettingsShortcutClick(this, "gms_unrestricted_card", "environment", null, null);
            openGmsGuardSettingsCard();
        }
    }

    private void handleEnvironmentGmsGuardAction(boolean wasInPlaceQuickAdd, LiveEnvironmentCheck live) {
        if (GmsFreezeGuard.isAddingInFlight() || ShizukuBridge.isRequestingGuardPermission()) {
            return;
        }
        boolean wasStartShizuku = lastEnvGuardQuickAction.mode() == GmsFreezeGuardUiModel.QuickActionMode.START_SHIZUKU;
        if (ShizukuBridge.isRunning()) {
            if (isDiagnosticGrantBusy()) {
                return;
            }
            AnalyticsRuntime.recordSettingsShortcutClick(
                    this, "gms_unrestricted_quick_add", "environment", null, null);
            onGmsGuardAddClicked(GmsGuardDialogOrigin.ENVIRONMENT);
            return;
        }
        if (isShizukuInstalledNow()) {
            if (isDiagnosticGrantBusy()) {
                return;
            }
            AnalyticsRuntime.recordSettingsShortcutClick(
                    this, "gms_unrestricted_start_shizuku", "environment", null, null);
            onGmsGuardAddClicked(GmsGuardDialogOrigin.ENVIRONMENT);
            return;
        }
        if (wasInPlaceQuickAdd) {
            applyLiveEnvironmentToUi(live);
            if (isDiagnosticGrantBusy()) {
                return;
            }
            AnalyticsRuntime.recordSettingsShortcutClick(
                    this,
                    wasStartShizuku ? "gms_unrestricted_start_shizuku" : "gms_unrestricted_quick_add",
                    "environment",
                    null,
                    null);
            onGmsGuardAddClicked(GmsGuardDialogOrigin.ENVIRONMENT);
            return;
        }
        AnalyticsRuntime.recordSettingsShortcutClick(this, "gms_unrestricted_card", "environment", null, null);
        openGmsGuardSettingsCard();
    }

    private boolean isEnvDialogActionStillValid(EnvironmentUiModel.ActionKind kind) {
        if (lastEnvEval == null) return false;
        if (!envAccessChecker.getAsBoolean()) {
            dismissEnvInfoDialog();
            renderConnection();
            return false;
        }
        LiveEnvironmentCheck live = evaluateLiveEnvironmentSnapshot();
        EnvironmentUiModel.Evaluation eval = live.eval();
        if (kind == EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG) {
            boolean stillValid = eval.keepAliveAction() == kind
                    && activeEnvDialogBodyRes == gmsFreezerDialogBodyRes(eval.keepAliveDetail())
                    && activeEnvDialogPositiveRes == gmsFreezerDialogPositiveRes(eval.keepAliveDetail());
            if (!stillValid) {
                dismissEnvInfoDialog();
                if (lastEnvPolicyRevision >= 0) {
                    applyLiveEnvironmentToUi(live);
                }
            }
            return stillValid;
        }
        return false;
    }

    private void handleEnvironmentAction(EnvironmentUiModel.ActionKind action) {
        handleEnvironmentAction(action, lastEnvEval != null ? lastEnvEval.keepAliveDetail() : null);
    }

    private void handleEnvironmentAction(
            EnvironmentUiModel.ActionKind action,
            EnvironmentUiModel.KeepAliveDetail keepAliveDetail) {
        if (action == null || action == EnvironmentUiModel.ActionKind.NONE) return;
        switch (action) {
            case OPEN_WIRELESS_SETTINGS:
                AnalyticsRuntime.recordSettingsShortcutClick(this, "wireless_settings", "environment", null, null);
                if (!HyperOsSettings.openWirelessSettings(this)) message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
                break;
            case OPEN_VPN_SETTINGS:
                AnalyticsRuntime.recordSettingsShortcutClick(this, "vpn_settings", "environment", null, null);
                if (!HyperOsSettings.openVpnSettings(this)) message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
                break;
            case OPEN_GMS_APP_SETTINGS:
                AnalyticsRuntime.recordSettingsShortcutClick(this, "gms_app_settings", "environment", null, null);
                if (!HyperOsSettings.openGmsSettings(this)) message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
                break;
            case OPEN_SYNC_SETTINGS:
                AnalyticsRuntime.recordSettingsShortcutClick(this, "sync_settings", "environment", null, null);
                if (!HyperOsSettings.openSyncSettings(this)) message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
                break;
            case OPEN_GMS_BATTERY_SETTINGS:
                AnalyticsRuntime.recordSettingsShortcutClick(this, "gms_battery_settings", "environment", null, null);
                if (!HyperOsSettings.openGmsBatterySettings(this)) message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
                break;
            case OPEN_GMS_DOZE_SETTINGS:
                AnalyticsRuntime.recordSettingsShortcutClick(this, "gms_doze_settings", "environment", null, null);
                if (!HyperOsSettings.openGmsDozeExemptionSettings(this)) message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
                break;
            case SHOW_GMS_FREEZER_DIALOG: {
                int bodyRes = gmsFreezerDialogBodyRes(keepAliveDetail);
                int positiveRes = gmsFreezerDialogPositiveRes(keepAliveDetail);
                Runnable positiveAction = null;
                if (positiveRes == R.string.env_action_gms_battery) {
                    positiveAction = () -> {
                        AnalyticsRuntime.recordSettingsShortcutClick(
                                this, "gms_battery_settings", "freezer_dialog", null, null);
                        if (!HyperOsSettings.openGmsBatterySettings(this)) {
                            message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
                        }
                    };
                }
                showEnvInfoDialog(
                        EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG,
                        R.string.env_gms_freezer_dialog_title,
                        bodyRes,
                        positiveRes,
                        positiveAction);
                break;
            }
            case OPEN_GMS_GUARD_SETTINGS:
                AnalyticsRuntime.recordSettingsShortcutClick(this, "gms_unrestricted_card", "environment", null, null);
                openGmsGuardSettingsCard();
                break;
            case OPEN_SETTINGS_TAB:
                selectTab(R.id.nav_settings, "env_shortcut");
                scrollTabToTop(R.id.nav_settings);
                break;
            case SHOW_DEEP_DOZE_DIALOG: {
                int bodyRes = deepDozeDialogBodyRes(
                        lastEnvEval != null ? lastEnvEval.deepDozeDetail() : null);
                showEnvInfoDialog(
                        EnvironmentUiModel.ActionKind.SHOW_DEEP_DOZE_DIALOG,
                        R.string.env_deep_doze_dialog_title,
                        bodyRes,
                        0,
                        null);
                break;
            }
            default:
                break;
        }
    }

    private void showEnvInfoDialog(
            EnvironmentUiModel.ActionKind kind,
            int titleRes,
            int bodyRes,
            int positiveRes,
            Runnable positiveAction) {
        if (isFinishing() || isDestroyed()) return;
        dismissEnvInfoDialog();
        final long dialogGeneration = ++activeEnvDialogGeneration;
        final AlertDialog[] dialogRef = new AlertDialog[1];
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(titleRes)
                .setMessage(bodyRes);
        if (positiveRes != 0 && positiveAction != null) {
            builder.setPositiveButton(positiveRes, (d, which) -> {
                if (isFinishing() || isDestroyed()
                        || activeEnvDialogGeneration != dialogGeneration
                        || activeEnvInfoDialog != dialogRef[0]
                        || activeEnvDialogAction != kind
                        || !isEnvDialogActionStillValid(kind)) {
                    return;
                }
                // Synchronously invalidate before running the action so back-to-back queued
                // clicks cannot fire twice before AlertDialog's asynchronous OnDismissListener runs.
                activeEnvDialogGeneration++;
                activeEnvInfoDialog = null;
                activeEnvDialogAction = null;
                activeEnvDialogBodyRes = 0;
                activeEnvDialogPositiveRes = 0;
                positiveAction.run();
            }).setNegativeButton(R.string.about_close_action, null);
        } else {
            builder.setPositiveButton(R.string.about_close_action, null);
        }
        AlertDialog dialog = builder.create();
        dialogRef[0] = dialog;
        dialog.setOnDismissListener(d -> {
            if (activeEnvInfoDialog == dialog) {
                activeEnvInfoDialog = null;
                activeEnvDialogAction = null;
                activeEnvDialogBodyRes = 0;
                activeEnvDialogPositiveRes = 0;
            }
        });
        activeEnvInfoDialog = dialog;
        activeEnvDialogAction = kind;
        activeEnvDialogBodyRes = bodyRes;
        activeEnvDialogPositiveRes = positiveRes;
        dialog.show();
    }

    private void dismissEnvInfoDialog() {
        activeEnvDialogGeneration++;
        if (activeEnvInfoDialog != null) {
            activeEnvInfoDialog.setOnDismissListener(null);
            activeEnvInfoDialog.dismiss();
            activeEnvInfoDialog = null;
        }
        activeEnvDialogAction = null;
        activeEnvDialogBodyRes = 0;
        activeEnvDialogPositiveRes = 0;
    }

    void renderEnvironment(NetworkProbe.State probeState, SystemPushPolicy rawPolicy, boolean ownAccess) {
        renderEnvironment(probeState, rawPolicy, ownAccess, PushRuntime.busy(), PushRuntime.isDiagnosticsBusy());
    }

    void renderEnvironment(
            NetworkProbe.State probeState,
            SystemPushPolicy rawPolicy,
            boolean ownAccess,
            boolean networkBusy,
            boolean diagnosticsBusy) {
        boolean romSupported = GmsFreezeGuard.isHyperOsDevice();
        Boolean gmsListed = romSupported && rawPolicy != null && Boolean.TRUE.equals(rawPolicy.gmsAvailable())
                ? GmsFreezeGuard.readGmsListed(this)
                : null;
        renderEnvironment(probeState, rawPolicy, ownAccess, networkBusy, diagnosticsBusy, romSupported, gmsListed);
    }

    private void renderEnvironment(
            NetworkProbe.State probeState,
            SystemPushPolicy rawPolicy,
            boolean ownAccess,
            boolean networkBusy,
            boolean diagnosticsBusy,
            boolean romSupported,
            Boolean gmsListed) {
        SystemPushPolicy policy = ownAccess
                ? (rawPolicy == null ? new SystemPushPolicy(null, null, null) : rawPolicy)
                : (rawPolicy == null ? new SystemPushPolicy(null, null, null) : rawPolicy.withoutDiagnosticDumpSignals());
        EnvironmentUiModel.Evaluation eval = EnvironmentUiModel.evaluate(
                probeState, policy, ownAccess, networkBusy, diagnosticsBusy, romSupported, gmsListed);
        GmsFreezeGuardUiModel.QuickActionEvaluation guardQuickAction =
                evaluateCurrentGmsGuardQuickAction(eval.needsGmsGuardAttention());
        lastEnvEval = eval;
        lastEnvGuardQuickAction = guardQuickAction;
        lastEnvProbeState = probeState;
        lastEnvPolicy = policy;
        lastEnvNetworkBusy = networkBusy;
        lastEnvDiagnosticsBusy = diagnosticsBusy;
        lastEnvPolicyRevision = -1;
        lastGmsPackageInstalled = HyperOsSettings.isPackageInstalled(this, SystemPushPolicy.GMS_PACKAGE);

        if (activeEnvDialogAction == EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG
                && (eval.keepAliveAction() != EnvironmentUiModel.ActionKind.SHOW_GMS_FREEZER_DIALOG
                        || activeEnvDialogBodyRes != gmsFreezerDialogBodyRes(eval.keepAliveDetail())
                        || activeEnvDialogPositiveRes != gmsFreezerDialogPositiveRes(eval.keepAliveDetail()))) {
            dismissEnvInfoDialog();
        } else if (activeEnvDialogAction == EnvironmentUiModel.ActionKind.SHOW_DEEP_DOZE_DIALOG
                && (eval.deepDozeAction() != EnvironmentUiModel.ActionKind.SHOW_DEEP_DOZE_DIALOG
                        || activeEnvDialogBodyRes != deepDozeDialogBodyRes(eval.deepDozeDetail()))) {
            dismissEnvInfoDialog();
        }

        TextView badge = ui(R.id.envStatusBadge);
        TextView summary = ui(R.id.envSummaryText);
        LinearLayout itemsContainer = ui(R.id.envItemsContainer);
        View rowNetwork = ui(R.id.envRowNetwork);
        View rowGms = ui(R.id.envRowGms);
        View rowAutoSync = ui(R.id.envRowAutoSync);
        View rowKeepAlive = ui(R.id.envRowGmsKeepAlive);
        View rowDeepDoze = ui(R.id.envRowDeepDoze);
        View foldedDivider = ui(R.id.envFoldedDivider);
        View actionsRow = ui(R.id.envActionsRow);
        MaterialButton networkActionBtn = ui(R.id.envNetworkActionBtn);
        MaterialButton gmsActionBtn = ui(R.id.envGmsActionBtn);
        MaterialButton syncActionBtn = ui(R.id.syncSettingsBtn);
        MaterialButton keepAliveActionBtn = ui(R.id.envKeepAliveActionBtn);
        MaterialButton gmsGuardActionBtn = ui(R.id.envGmsGuardActionBtn);
        View expandRow = ui(R.id.envExpandRow);
        TextView expandText = ui(R.id.envExpandText);
        ImageView expandChevron = ui(R.id.envExpandChevron);

        int errorColor = MaterialColors.getColor(badge, androidx.appcompat.R.attr.colorError);
        int bodyColor = MaterialColors.getColor(badge, com.google.android.material.R.attr.colorOnSurfaceVariant);

        if (eval.badgeState() == EnvironmentUiModel.BadgeState.ATTENTION) {
            badge.setText(eval.anomalyCount() == 1
                    ? getString(R.string.env_badge_attention_one)
                    : getString(R.string.env_badge_attention_many, eval.anomalyCount()));
            badge.setBackgroundTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(badge, com.google.android.material.R.attr.colorErrorContainer)));
            badge.setTextColor(
                    MaterialColors.getColor(badge, com.google.android.material.R.attr.colorOnErrorContainer));
        } else if (eval.badgeState() == EnvironmentUiModel.BadgeState.ADVISORY) {
            badge.setText(eval.advisoryCount() == 1
                    ? getString(R.string.env_badge_advisory_one)
                    : getString(R.string.env_badge_advisory_many, eval.advisoryCount()));
            badge.setBackgroundTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(badge, com.google.android.material.R.attr.colorSecondaryContainer)));
            badge.setTextColor(
                    MaterialColors.getColor(badge, com.google.android.material.R.attr.colorOnSecondaryContainer));
        } else if (eval.badgeState() == EnvironmentUiModel.BadgeState.CHECKING) {
            badge.setText(R.string.checking);
            badge.setBackgroundTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(badge, com.google.android.material.R.attr.colorSecondaryContainer)));
            badge.setTextColor(
                    MaterialColors.getColor(badge, com.google.android.material.R.attr.colorOnSecondaryContainer));
        } else if (eval.badgeState() == EnvironmentUiModel.BadgeState.INCOMPLETE) {
            badge.setText(R.string.env_badge_incomplete);
            badge.setBackgroundTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(badge, com.google.android.material.R.attr.colorSurfaceContainerHighest)));
            badge.setTextColor(
                    MaterialColors.getColor(badge, com.google.android.material.R.attr.colorOnSurfaceVariant));
        } else {
            badge.setText(R.string.env_badge_normal);
            badge.setBackgroundTintList(ColorStateList.valueOf(statusOkContainerColor()));
            badge.setTextColor(onStatusOkContainerColor());
        }

        // Populate each structured environment row.
        bindEnvRow(ui(R.id.envNetworkDot), ui(R.id.envNetworkStatus), eval.networkTone(),
                formatNetworkDetail(eval.networkDetail()), errorColor, bodyColor);
        bindEnvRow(ui(R.id.envGmsDot), ui(R.id.envGmsStatus), eval.gmsTone(),
                formatGmsDetail(eval.gmsDetail()), errorColor, bodyColor);
        bindEnvRow(ui(R.id.envAutoSyncDot), ui(R.id.envAutoSyncStatus), eval.autoSyncTone(),
                formatAutoSyncDetail(eval.autoSyncDetail()), errorColor, bodyColor);
        boolean keepAliveGuardInProgress = eval.keepAliveAction() == EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS
                && eval.needsGmsGuardAttention()
                && (guardQuickAction.mode() == GmsFreezeGuardUiModel.QuickActionMode.ADDING
                        || guardQuickAction.mode() == GmsFreezeGuardUiModel.QuickActionMode.CONNECTING);
        EnvironmentUiModel.Tone keepAliveVisualTone = keepAliveGuardInProgress
                ? EnvironmentUiModel.Tone.ADVISORY
                : eval.keepAliveTone();
        bindEnvRow(ui(R.id.envGmsKeepAliveDot), ui(R.id.envGmsKeepAliveStatus), keepAliveVisualTone,
                formatKeepAliveDetail(eval.keepAliveDetail(), policy, guardQuickAction),
                errorColor, bodyColor);
        bindEnvRow(ui(R.id.envDeepDozeDot), ui(R.id.envDeepDozeStatus), eval.deepDozeTone(),
                formatDeepDozeDetail(eval.deepDozeDetail(), policy), errorColor, bodyColor);

        // Update contextual action buttons unconditionally so state stays accurate across collapsed/expanded views.
        networkActionBtn.setText(eval.networkAction() == EnvironmentUiModel.ActionKind.OPEN_VPN_SETTINGS
                ? R.string.env_action_vpn_settings
                : R.string.env_action_network_settings);
        networkActionBtn.setVisibility(eval.networkTone() == EnvironmentUiModel.Tone.ANOMALY ? View.VISIBLE : View.GONE);
        gmsActionBtn.setText(lastGmsPackageInstalled
                ? R.string.env_action_gms_settings
                : R.string.open_sync_settings);
        boolean showGmsBtn = eval.gmsTone() == EnvironmentUiModel.Tone.ANOMALY
                && (lastGmsPackageInstalled || eval.autoSyncTone() != EnvironmentUiModel.Tone.ANOMALY);
        gmsActionBtn.setVisibility(showGmsBtn ? View.VISIBLE : View.GONE);
        syncActionBtn.setVisibility(eval.autoSyncTone() == EnvironmentUiModel.Tone.ANOMALY ? View.VISIBLE : View.GONE);
        boolean keepAliveApplicable = eval.keepAliveDetail() != EnvironmentUiModel.KeepAliveDetail.HIDDEN;
        int keepAliveBtnRes;
        boolean keepAliveBtnEnabled = true;
        if (eval.keepAliveAction() == EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS) {
            keepAliveBtnRes = eval.needsGmsGuardAttention()
                    ? gmsGuardQuickActionLabelRes(guardQuickAction.mode())
                    : R.string.env_action_open_gms_guard;
            keepAliveBtnEnabled = !eval.needsGmsGuardAttention() || guardQuickAction.enabled();
        } else if (eval.keepAliveAction() == EnvironmentUiModel.ActionKind.OPEN_GMS_DOZE_SETTINGS) {
            keepAliveBtnRes = R.string.env_action_gms_doze_settings;
        } else {
            keepAliveBtnRes = R.string.env_action_gms_battery;
        }
        keepAliveActionBtn.setText(keepAliveBtnRes);
        keepAliveActionBtn.setEnabled(keepAliveBtnEnabled);
        keepAliveActionBtn.setVisibility(
                keepAliveApplicable && eval.keepAliveTone() == EnvironmentUiModel.Tone.ANOMALY ? View.VISIBLE : View.GONE);
        boolean showSecondaryGuardBtn = keepAliveApplicable
                && eval.needsGmsGuardAttention()
                && eval.keepAliveAction() != EnvironmentUiModel.ActionKind.OPEN_GMS_GUARD_SETTINGS;
        gmsGuardActionBtn.setText(showSecondaryGuardBtn
                ? gmsGuardQuickActionLabelRes(guardQuickAction.mode())
                : R.string.env_action_open_gms_guard);
        gmsGuardActionBtn.setEnabled(!showSecondaryGuardBtn || guardQuickAction.enabled());
        gmsGuardActionBtn.setVisibility(showSecondaryGuardBtn ? View.VISIBLE : View.GONE);
        actionsRow.setVisibility(eval.hasActionableAnomalies() ? View.VISIBLE : View.GONE);

        boolean showItems = eval.anomalyCount() > 0 || envExpanded;
        if (!showItems) {
            int summaryRes;
            if (eval.summaryKind() == EnvironmentUiModel.SummaryKind.CHECKING) {
                summaryRes = R.string.env_summary_checking;
            } else if (eval.summaryKind() == EnvironmentUiModel.SummaryKind.INCOMPLETE_ADVISORY) {
                summaryRes = R.string.env_summary_incomplete_advisory;
            } else if (eval.summaryKind() == EnvironmentUiModel.SummaryKind.INCOMPLETE) {
                summaryRes = R.string.env_summary_incomplete;
            } else if (eval.summaryKind() == EnvironmentUiModel.SummaryKind.ADVISORY) {
                summaryRes = R.string.env_summary_advisory;
            } else if (eval.summaryKind() == EnvironmentUiModel.SummaryKind.HEALTHY_FULL) {
                summaryRes = R.string.env_summary_healthy_full;
            } else {
                summaryRes = R.string.env_summary_healthy_basic;
            }
            summary.setText(summaryRes);
            summary.setVisibility(View.VISIBLE);
            itemsContainer.setVisibility(View.GONE);
            foldedDivider.setVisibility(View.GONE);
        } else {
            summary.setVisibility(View.GONE);
            itemsContainer.setVisibility(View.VISIBLE);

            List<View> anomalyRows = new ArrayList<>(5);
            List<View> otherRows = new ArrayList<>(5);
            classifyEnvRow(rowNetwork, eval.networkTone(), true, anomalyRows, otherRows);
            classifyEnvRow(rowGms, eval.gmsTone(), true, anomalyRows, otherRows);
            classifyEnvRow(rowAutoSync, eval.autoSyncTone(), true, anomalyRows, otherRows);
            classifyEnvRow(rowKeepAlive, eval.keepAliveTone(), keepAliveApplicable, anomalyRows, otherRows);
            classifyEnvRow(rowDeepDoze, eval.deepDozeTone(), true, anomalyRows, otherRows);

            List<View> desiredOrder = new ArrayList<>(7);
            desiredOrder.addAll(anomalyRows);
            desiredOrder.add(actionsRow);
            desiredOrder.add(foldedDivider);
            desiredOrder.addAll(otherRows);
            if (!keepAliveApplicable) {
                desiredOrder.add(rowKeepAlive);
            }
            applyChildOrderIfChanged(itemsContainer, desiredOrder);

            for (View row : anomalyRows) {
                row.setVisibility(View.VISIBLE);
            }
            for (View row : otherRows) {
                row.setVisibility(envExpanded ? View.VISIBLE : View.GONE);
            }
            if (!keepAliveApplicable) {
                rowKeepAlive.setVisibility(View.GONE);
            }
            boolean showDivider = envExpanded && eval.anomalyCount() > 0 && eval.anomalyCount() < eval.totalItems();
            foldedDivider.setVisibility(showDivider ? View.VISIBLE : View.GONE);
        }

        if (envExpanded) {
            expandText.setText(R.string.env_collapse_details);
            expandChevron.setRotation(180f);
        } else {
            expandText.setText(eval.anomalyCount() > 0
                    ? getString(R.string.env_expand_all_details, eval.totalItems())
                    : getString(R.string.env_expand_details, eval.totalItems()));
            expandChevron.setRotation(0f);
        }
        ViewCompat.setStateDescription(expandRow,
                getString(envExpanded ? R.string.env_state_expanded : R.string.env_state_collapsed));
    }

    private void bindEnvRow(
            View dot,
            TextView statusView,
            EnvironmentUiModel.Tone tone,
            String text,
            int emphasisColor,
            int bodyColor) {
        dot.setBackgroundTintList(ColorStateList.valueOf(toneDotColor(statusView, tone)));
        statusView.setText(text);
        statusView.setTextColor(tone == EnvironmentUiModel.Tone.ANOMALY ? emphasisColor : bodyColor);
    }

    private static void classifyEnvRow(
            View row,
            EnvironmentUiModel.Tone tone,
            boolean applicable,
            List<View> anomalyRows,
            List<View> otherRows) {
        if (!applicable) return;
        if (tone == EnvironmentUiModel.Tone.ANOMALY) {
            anomalyRows.add(row);
        } else {
            otherRows.add(row);
        }
    }

    private static void applyChildOrderIfChanged(LinearLayout container, List<View> desiredOrder) {
        boolean matches = container.getChildCount() == desiredOrder.size();
        if (matches) {
            for (int i = 0; i < desiredOrder.size(); i++) {
                if (container.getChildAt(i) != desiredOrder.get(i)) {
                    matches = false;
                    break;
                }
            }
        }
        if (matches) return;
        for (int i = 0; i < desiredOrder.size(); i++) {
            View child = desiredOrder.get(i);
            if (container.getChildAt(i) != child) {
                container.removeView(child);
                container.addView(child, i);
            }
        }
    }

    private String formatNetworkDetail(EnvironmentUiModel.NetworkDetail detail) {
        switch (detail) {
            case REACHABLE: return getString(R.string.network_reachable);
            case OFFLINE: return getString(R.string.network_offline);
            case UNREACHABLE: return getString(R.string.network_failed);
            case UNAVAILABLE: return getString(R.string.network_unknown);
            case CHECKING: return getString(R.string.checking);
            case NOT_CHECKED:
            default:
                return getString(R.string.network_none);
        }
    }

    private String formatGmsDetail(EnvironmentUiModel.GmsDetail detail) {
        switch (detail) {
            case ENABLED: return getString(R.string.env_gms_enabled);
            case MISSING: return getString(R.string.env_gms_missing);
            case CHECKING: return getString(R.string.checking);
            case UNKNOWN:
            default:
                return getString(R.string.unknown_state);
        }
    }

    private String formatAutoSyncDetail(EnvironmentUiModel.AutoSyncDetail detail) {
        switch (detail) {
            case ENABLED: return getString(R.string.enabled_state);
            case DISABLED: return getString(R.string.env_autosync_disabled);
            case CHECKING: return getString(R.string.checking);
            case UNKNOWN:
            default:
                return getString(R.string.unknown_state);
        }
    }

    private String formatFreezerAnomaly(GreezerParser.Report freezer) {
        if (freezer == null) return "";
        Long longestMs = freezer.maxFreezeDurationMs();
        boolean hasMax = longestMs != null && longestMs > 0L;
        boolean hasNet = freezer.netFreezeObserved();
        if (hasMax && hasNet) {
            return getString(R.string.gms_freezer_anomaly_max_net,
                    freezer.freezeCount(), formatCompactDuration(longestMs));
        }
        if (hasMax) {
            return getString(R.string.gms_freezer_anomaly_max,
                    freezer.freezeCount(), formatCompactDuration(longestMs));
        }
        if (hasNet) {
            return getString(R.string.gms_freezer_anomaly_net, freezer.freezeCount());
        }
        return getString(R.string.gms_freezer_anomaly, freezer.freezeCount());
    }

    private String formatKeepAliveDetail(
            EnvironmentUiModel.KeepAliveDetail detail,
            SystemPushPolicy policy,
            GmsFreezeGuardUiModel.QuickActionEvaluation guardQuickAction) {
        switch (detail) {
            case OK_FULL: return getString(R.string.env_gms_keepalive_ok_full);
            case OK_DOZE: return getString(R.string.env_gms_keepalive_ok_doze);
            case UNGRANTED_DOZE_OK: return getString(R.string.env_gms_keepalive_ungranted);
            case HYPEROS_OK_FULL: return getString(R.string.env_gms_keepalive_hyperos_ok_full);
            case HYPEROS_OK_LISTED: return getString(R.string.env_gms_keepalive_hyperos_ok_listed);
            case HYPEROS_OK_UNAVAILABLE_FULL: return getString(R.string.env_gms_keepalive_hyperos_ok_unavailable_full);
            case HYPEROS_OK_UNAVAILABLE_DOZE: return getString(R.string.env_gms_keepalive_hyperos_ok_unavailable_doze);
            case HYPEROS_UNGRANTED_LISTED: return getString(R.string.env_gms_keepalive_hyperos_ungranted_listed);
            case HYPEROS_UNGRANTED_UNAVAILABLE:
                return getString(R.string.env_gms_keepalive_hyperos_ungranted_unavailable);
            case HYPEROS_UNLISTED:
                return formatHyperOsUnlistedPrimaryLine(guardQuickAction);
            case HYPEROS_UNLISTED_AND_FREEZER:
                return formatHyperOsUnlistedPrimaryLine(guardQuickAction) + "\n"
                        + formatFreezerAnomaly(policy.gmsFreezer());
            case DOZE_ONLY: return getString(R.string.gms_doze_restricted_anomaly);
            case DOZE_AND_FREEZER:
                return getString(R.string.gms_doze_restricted_anomaly) + "\n"
                        + formatFreezerAnomaly(policy.gmsFreezer());
            case HYPEROS_DOZE_LISTED:
                return getString(R.string.env_gms_keepalive_hyperos_doze_listed);
            case HYPEROS_DOZE_LISTED_AND_FREEZER:
                return getString(R.string.env_gms_keepalive_hyperos_doze_listed) + "\n"
                        + formatFreezerAnomaly(policy.gmsFreezer());
            case HYPEROS_DOZE_AND_UNLISTED:
                return getString(R.string.env_gms_keepalive_hyperos_doze_and_unlisted);
            case HYPEROS_DOZE_UNLISTED_AND_FREEZER:
                return getString(R.string.env_gms_keepalive_hyperos_doze_and_unlisted) + "\n"
                        + formatFreezerAnomaly(policy.gmsFreezer());
            case FREEZER_ONLY:
                return getString(R.string.env_gms_keepalive_ok_doze) + "\n"
                        + formatFreezerAnomaly(policy.gmsFreezer());
            case HYPEROS_LISTED_AND_FREEZER:
                return getString(R.string.env_gms_keepalive_hyperos_ok_listed) + "\n"
                        + formatFreezerAnomaly(policy.gmsFreezer());
            case HYPEROS_UNAVAILABLE_AND_FREEZER:
                return getString(R.string.env_gms_keepalive_hyperos_ok_unavailable_doze) + "\n"
                        + formatFreezerAnomaly(policy.gmsFreezer());
            case UNKNOWN_DOZE_AND_FREEZER:
            case HYPEROS_UNKNOWN_DOZE_UNAVAILABLE_FREEZER:
                return getString(R.string.env_gms_keepalive_doze_unknown) + "\n"
                        + formatFreezerAnomaly(policy.gmsFreezer());
            case HYPEROS_UNKNOWN_DOZE_LISTED_FREEZER:
                return getString(R.string.env_gms_keepalive_hyperos_doze_unknown_listed) + "\n"
                        + formatFreezerAnomaly(policy.gmsFreezer());
            case HYPEROS_UNKNOWN_DOZE_LISTED:
                return getString(R.string.env_gms_keepalive_hyperos_doze_unknown_listed);
            case HIDDEN: return "";
            case CHECKING: return getString(R.string.checking);
            case UNKNOWN:
            default:
                return getString(R.string.unknown_state);
        }
    }

    private String formatHyperOsUnlistedPrimaryLine(GmsFreezeGuardUiModel.QuickActionEvaluation guardQuickAction) {
        if (guardQuickAction != null) {
            if (guardQuickAction.mode() == GmsFreezeGuardUiModel.QuickActionMode.ADDING) {
                return getString(R.string.gms_guard_repairing);
            }
            if (guardQuickAction.mode() == GmsFreezeGuardUiModel.QuickActionMode.CONNECTING) {
                return getString(R.string.shizuku_grant_connect_first);
            }
            if (guardQuickAction.mode() == GmsFreezeGuardUiModel.QuickActionMode.ADD_IN_PLACE
                    && guardQuickAction.enabled()) {
                return getString(R.string.env_gms_keepalive_hyperos_unlisted_shizuku_ready);
            }
            if (guardQuickAction.mode() == GmsFreezeGuardUiModel.QuickActionMode.START_SHIZUKU
                    && guardQuickAction.enabled()) {
                return getString(R.string.env_gms_keepalive_hyperos_unlisted_shizuku_stopped);
            }
        }
        return getString(R.string.env_gms_keepalive_hyperos_unlisted);
    }

    private String formatDeepDozeDetail(EnvironmentUiModel.DeepDozeDetail detail, SystemPushPolicy policy) {
        switch (detail) {
            case OK:
                return getString(R.string.env_deep_doze_ok,
                        formatCompactDuration(policy.deepDoze().entryDelayMs()));
            case SHORTENED:
                return getString(R.string.deep_doze_shortened_anomaly,
                        formatCompactDuration(policy.deepDoze().entryDelayMs()));
            case CHECKING: return getString(R.string.checking);
            case REQUIRES_ACCESS: return getString(R.string.env_requires_access);
            case UNKNOWN:
            default:
                return getString(R.string.unknown_state);
        }
    }
    private String formatCompactDuration(long durationMs) {
        long totalSeconds = durationMs <= 0L ? 0L : Math.max(1L, durationMs / 1000L);
        if (totalSeconds < 60L) {
            return getString(R.string.duration_seconds, (int) totalSeconds);
        }
        long totalMinutes = totalSeconds / 60L;
        long remSeconds = totalSeconds % 60L;
        if (totalMinutes < 60L) {
            return remSeconds == 0L
                    ? getString(R.string.duration_minutes, (int) totalMinutes)
                    : getString(R.string.duration_minutes_seconds, (int) totalMinutes, (int) remSeconds);
        }
        long hours = totalMinutes / 60L;
        long remMinutes = totalMinutes % 60L;
        int clampedHours = (int) Math.min(Integer.MAX_VALUE, hours);
        return remMinutes == 0L
                ? getString(R.string.duration_hours, clampedHours)
                : getString(R.string.duration_hours_minutes, clampedHours, (int) remMinutes);
    }
    private String formatDisconnectReason(String rawError) {
        GmsConnectionState.DisconnectReason reason = GmsConnectionState.classifyDisconnectReason(rawError);
        if (reason == null) return rawError;
        switch (reason) {
            case CONNECTION_CLOSED: return getString(R.string.fcm_error_connection_closed);
            case CONNECTION_RESET: return getString(R.string.fcm_error_connection_reset);
            case CONNECT_FAILED: return getString(R.string.fcm_error_connect_failed);
            case HEARTBEAT_TIMEOUT: return getString(R.string.fcm_error_heartbeat_timeout);
            case CONNECTION_REFUSED: return getString(R.string.fcm_error_connection_refused);
            case NETWORK_TIMEOUT: return getString(R.string.fcm_error_timeout);
            case NETWORK_UNAVAILABLE: return getString(R.string.fcm_error_network_unavailable);
            case TLS_FAILED: return getString(R.string.fcm_error_tls_failed);
            case DNS_FAILED: return getString(R.string.fcm_error_dns_failed);
            case AUTH_FAILED: return getString(R.string.fcm_error_auth_failed);
            case IO_INTERRUPTED: return getString(R.string.fcm_error_io);
            default: return rawError;
        }
    }
    private static int disconnectGuidanceRes(DisconnectGuidancePolicy.Kind kind) {
        if (kind == null) return 0;
        switch (kind) {
            case CONNECTION_CLOSED: return R.string.fcm_guidance_connection_closed;
            case CONNECTION_RESET: return R.string.fcm_guidance_connection_reset;
            case CONNECT_FAILED: return R.string.fcm_guidance_connect_failed;
            case HEARTBEAT_TIMEOUT: return R.string.fcm_guidance_heartbeat_timeout;
            case CONNECTION_REFUSED: return R.string.fcm_guidance_connection_refused;
            case NETWORK_TIMEOUT: return R.string.fcm_guidance_network_timeout;
            case NETWORK_UNAVAILABLE: return R.string.fcm_guidance_network_unavailable;
            case TLS_FAILED: return R.string.fcm_guidance_tls_failed;
            case DNS_FAILED: return R.string.fcm_guidance_dns_failed;
            case AUTH_FAILED: return R.string.fcm_guidance_auth_failed;
            case IO_INTERRUPTED: return R.string.fcm_guidance_io_interrupted;
            case UNKNOWN_ERROR: return R.string.fcm_guidance_unknown_error;
            case HIDDEN:
            default:
                return 0;
        }
    }
    void renderEnhanced(EnhancedStatus.Snapshot status) {
        lastRenderedEnhancedStatus = status;
        long nowElapsed = SystemClock.elapsedRealtime();
        EnhancedStatus.Result current = status.currentResult(nowElapsed);
        GmsConnectionState.Stability stability = status.currentStability(nowElapsed);
        boolean verdict = current == EnhancedStatus.Result.CONNECTED || current == EnhancedStatus.Result.DISCONNECTED;
        TextView headlineView = ui(R.id.statusHeadline);
        headlineView.setText(getString(current == EnhancedStatus.Result.CONNECTED ? R.string.gms_connected :
                current == EnhancedStatus.Result.DISCONNECTED ? R.string.gms_disconnected : R.string.connection_unknown));
        View statusDot = ui(R.id.statusIndicatorDot);
        int dotColor = current == EnhancedStatus.Result.CONNECTED
                ? statusOkColor()
                : current == EnhancedStatus.Result.DISCONNECTED
                        ? MaterialColors.getColor(headlineView, androidx.appcompat.R.attr.colorError)
                        : MaterialColors.getColor(headlineView, com.google.android.material.R.attr.colorOutline);
        statusDot.setBackgroundTintList(ColorStateList.valueOf(dotColor));

        TextView sourceView = ui(R.id.connectionSource);
        if (status.access == EnhancedStatus.Access.READY) {
            styleConnectionSource(sourceView, false);
            List<String> liveLines = new ArrayList<>();
            if (status.checkedAt > 0) {
                liveLines.add(getString(R.string.enhanced_checked_at, time(status.checkedAt)));
            }
            if (current == EnhancedStatus.Result.CONNECTED && stability.sessionUptime() != null) {
                liveLines.add(getString(R.string.fcm_session_uptime, stability.sessionUptime()));
            }
            if (liveLines.isEmpty()) {
                sourceView.setText("");
                sourceView.setVisibility(View.GONE);
            } else {
                sourceView.setText(TextUtils.join("\n", liveLines));
                sourceView.setVisibility(View.VISIBLE);
            }
        } else {
            sourceView.setText(R.string.connection_access_hint);
            styleConnectionSource(sourceView, true);
            sourceView.setVisibility(View.VISIBLE);
        }

        // Spacing rule inside the top connection card: 12dp between distinct sections, 6dp within the same status group.
        View stabilityCard = ui(R.id.stabilityCard);
        TextView stabilityTitle = ui(R.id.stabilityText);
        TextView dropsValue = ui(R.id.stabilityDropsValue);
        TextView delayValue = ui(R.id.stabilityDelayValue);
        View reasonDivider = ui(R.id.stabilityReasonDivider);
        TextView reasonText = ui(R.id.stabilityReasonText);
        TextView guidanceText = ui(R.id.stabilityGuidanceText);
        if (stability.totalDrops24h() != null && stability.maxLatencySec24h() != null) {
            adaptStabilityGridLayout();
            stabilityTitle.setText(R.string.fcm_stability_24h_title);
            dropsValue.setText(getString(R.string.fcm_stability_drops_value, stability.totalDrops24h()));
            String maxLatencyText = formatCompactDuration(
                    Math.max(0L, (long) stability.maxLatencySec24h()) * 1000L);
            delayValue.setText(maxLatencyText);
            DisconnectGuidancePolicy.Kind guidanceKind = DisconnectGuidancePolicy.evaluate(stability);
            int guidanceRes = disconnectGuidanceRes(guidanceKind);
            if (guidanceKind != DisconnectGuidancePolicy.Kind.HIDDEN && guidanceRes != 0) {
                reasonText.setText(getString(R.string.fcm_stability_main_reason,
                        formatDisconnectReason(stability.dominantError24h().trim())));
                guidanceText.setText(guidanceRes);
                reasonDivider.setVisibility(View.VISIBLE);
                reasonText.setVisibility(View.VISIBLE);
                guidanceText.setVisibility(View.VISIBLE);
            } else {
                reasonText.setText("");
                guidanceText.setText("");
                reasonDivider.setVisibility(View.GONE);
                reasonText.setVisibility(View.GONE);
                guidanceText.setVisibility(View.GONE);
            }
            setTopMarginDp(stabilityCard, sourceView.getVisibility() == View.VISIBLE ? 12 : 6);
            stabilityCard.setVisibility(View.VISIBLE);
            if (guidanceKind != DisconnectGuidancePolicy.Kind.HIDDEN && guidanceRes != 0) {
                scheduleDisconnectGuidanceVisibilityCheck();
            }
        } else {
            stabilityTitle.setText("");
            dropsValue.setText("");
            delayValue.setText("");
            reasonText.setText("");
            guidanceText.setText("");
            reasonDivider.setVisibility(View.GONE);
            reasonText.setVisibility(View.GONE);
            guidanceText.setVisibility(View.GONE);
            stabilityCard.setVisibility(View.GONE);
        }

        // Only surface non-verdict read states (loading, stale, or read failures) and observer warnings.
        List<String> evidenceLines = new ArrayList<>();
        if (status.access == EnhancedStatus.Access.READY && !verdict) {
            evidenceLines.add(getString(resultLabel(current)));
        }
        if (PushRuntime.monitorError != null) {
            evidenceLines.add(getString(R.string.diagnostic_observer_unavailable));
        }
        TextView evidenceView = ui(R.id.evidenceText);
        if (evidenceLines.isEmpty()) {
            evidenceView.setText("");
            evidenceView.setVisibility(View.GONE);
        } else {
            boolean separateSection = stabilityCard.getVisibility() == View.VISIBLE
                    || (verdict && sourceView.getVisibility() == View.VISIBLE);
            setTopMarginDp(evidenceView, separateSection ? 12 : 6);
            evidenceView.setText(TextUtils.join("\n", evidenceLines));
            evidenceView.setVisibility(View.VISIBLE);
        }
        reconnectRowVisible = ConnectionUiPolicy.shouldShowReconnectAction(
                status, nowElapsed, resumed, reconnectRowVisible);
        View reconnectBtn = ui(R.id.reconnectBtn);
        if (reconnectBtn != null) {
            reconnectBtn.setVisibility(reconnectRowVisible ? View.VISIBLE : View.GONE);
        }
        TextView lastReconnect = ui(R.id.lastReconnectText);
        if (lastReconnect != null) {
            long request = DiagnosticPreferences.prefs(this).getLong("request_time", 0);
            if (reconnectRowVisible && request > 0) {
                lastReconnect.setText(getString(R.string.request_time, time(request)));
                lastReconnect.setVisibility(View.VISIBLE);
            } else {
                lastReconnect.setText("");
                lastReconnect.setVisibility(View.GONE);
            }
        }
        boolean ownAccess = DirectGmsAccess.isReady(this);
        AnalyticsRuntime.observeAndRecordGrantState(this);
        boolean shizukuAvailable = !ownAccess && (shizukuInstalled || ShizukuBridge.isBinderAlive());
        if ((ownAccess || shizukuAvailable) &&
                activeShizukuMissingDialog != null && activeShizukuMissingDialog.isShowing()) {
            activeShizukuMissingDialog.dismiss();
        }
        if (settingsTab == null) return;
        boolean restrictedDenied = ownAccess && DirectGmsAccess.isRestrictedSettingsDenied(this);
        set(R.id.directGrantText, getString(ownAccess
                ? (restrictedDenied ? R.string.direct_grant_ready_restricted_warning : R.string.direct_grant_ready)
                : (shizukuAvailable ? R.string.direct_grant_missing : R.string.direct_grant_missing_no_shizuku)));
        MaterialButton grant = ui(R.id.shizukuGrantBtn);
        boolean working = grantingDiagnosticAccess || ShizukuBridge.isGrantInFlight();
        boolean preparing = (ShizukuBridge.isGrantSessionActive() || awaitingShizukuConsent) &&
                (ShizukuBridge.isConnecting() || ShizukuBridge.isRequestingPermission());
        boolean guardBusy = GmsFreezeGuard.isAddingInFlight() || ShizukuBridge.isRequestingGuardPermission();
        grant.setText(working ? R.string.shizuku_grant_working :
                ownAccess ? R.string.shizuku_grant_done :
                preparing ? R.string.shizuku_connecting : R.string.shizuku_grant_title);
        grant.setEnabled(!ownAccess && !working && !preparing && !guardBusy);
        MaterialButton adbGrant = ui(R.id.adbGrantBtn);
        adbGrant.setVisibility(!ownAccess || restrictedDenied ? View.VISIBLE : View.GONE);
        adbGrant.setEnabled(!working && !preparing && !guardBusy);
    }
    void refreshDiagnosticGrantState() {
        if (isFinishing() || isDestroyed()) return;
        shizukuInstalled = ShizukuBridge.isInstalled(this);
        if (DirectGmsAccess.isReady(this)) {
            EnhancedStatus.Snapshot snapshot = EnhancedRuntime.snapshot(this);
            if (snapshot.currentResult(SystemClock.elapsedRealtime()) == EnhancedStatus.Result.NOT_CHECKED) {
                EnhancedRuntime.invalidate(this);
                SettingsGuard.invalidateLockedAppsCache();
                SystemPushDiagnostics.invalidateCache();
                requestAppRefresh();
            }
        } else {
            PushRuntime.clearPrivilegedPolicySignals();
        }
        renderConnection();
    }
    private boolean copyTextToClipboard(String label, String text) {
        try {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            if (clipboard == null) return false;
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text));
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private boolean copyAdbCommands(String commands) {
        return copyTextToClipboard(getString(R.string.adb_grant_title), commands);
    }
    void showAdbGrantDialog() {
        showAdbGrantDialog("settings_button");
    }

    private void showAdbGrantDialog(String trigger) {
        if (isFinishing() || isDestroyed() || isDiagnosticGrantBusy()
                || GmsFreezeGuard.isAddingInFlight() || ShizukuBridge.isRequestingGuardPermission()) {
            return;
        }
        boolean ownReady = DirectGmsAccess.isReady(this);
        boolean restrictedDenied = ownReady && DirectGmsAccess.isRestrictedSettingsDenied(this);
        if (ownReady && !restrictedDenied) {
            refreshDiagnosticGrantState();
            return;
        }
        AnalyticsRuntime.recordGrantFlowStart(this, "adb", trigger, resolveShizukuState(), restrictedDenied);
        if (activeShizukuMissingDialog != null && activeShizukuMissingDialog.isShowing()) {
            activeShizukuMissingDialog.dismiss();
        }
        if (activeAdbGrantDialog != null && activeAdbGrantDialog.isShowing()) {
            activeAdbGrantDialog.dismiss();
        }
        int userId = DiagnosticGrantTarget.userForUid(android.os.Process.myUid());
        String commands = DiagnosticGrantTarget.adbGrantCommands(userId);
        View content = LayoutInflater.from(this).inflate(R.layout.dialog_adb_grant, null);
        ((TextView) content.findViewById(R.id.adbGrantCommands)).setText(commands);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.adb_grant_title)
                .setView(content)
                .setPositiveButton(R.string.adb_grant_copy, null)
                .setNeutralButton(R.string.adb_grant_share, (d, which) -> {
                    AnalyticsRuntime.recordGrantFlowResult(this, "adb", "commands_shared");
                    Intent send = new Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.adb_grant_title))
                            .putExtra(Intent.EXTRA_TEXT, commands);
                    try {
                        startActivity(Intent.createChooser(send, getString(R.string.adb_grant_title)));
                        UpdateRuntime.notifyOutboundNavigation();
                    } catch (RuntimeException ignored) {
                        message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
                    }
                })
                .setNegativeButton(R.string.about_close_action, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (activeAdbGrantDialog == dialog) activeAdbGrantDialog = null;
            refreshDiagnosticGrantState();
        });
        activeAdbGrantDialog = dialog;
        dialog.show();
        Button copyButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (copyButton != null) {
            copyButton.setOnClickListener(v -> {
                if (copyAdbCommands(commands)) {
                    AnalyticsRuntime.recordGrantFlowResult(this, "adb", "commands_copied");
                    dialog.dismiss();
                    message(getString(R.string.adb_grant_copied), VigilToast.Tone.SUCCESS);
                } else {
                    message(getString(R.string.adb_grant_copy_failed), VigilToast.Tone.ERROR);
                }
            });
        }
    }
    void showShizukuNotInstalledDialog() {
        if (isFinishing() || isDestroyed() || grantingDiagnosticAccess || ShizukuBridge.isGrantInFlight()
                || ShizukuBridge.isGrantSessionActive() || awaitingShizukuConsent) {
            return;
        }
        if (DirectGmsAccess.isReady(this)) {
            refreshDiagnosticGrantState();
            return;
        }
        if (activeShizukuMissingDialog != null && activeShizukuMissingDialog.isShowing()) {
            activeShizukuMissingDialog.dismiss();
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.shizuku_not_installed_title)
                .setMessage(R.string.shizuku_not_installed_message)
                .setPositiveButton(R.string.adb_grant_title, (d, which) -> showAdbGrantDialog("shizuku_missing_dialog"))
                .setNeutralButton(R.string.shizuku_get_action, (d, which) -> openShizukuDownloadPage())
                .setNegativeButton(R.string.about_close_action, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (activeShizukuMissingDialog == dialog) activeShizukuMissingDialog = null;
        });
        activeShizukuMissingDialog = dialog;
        dialog.show();
    }
    private void openShizukuDownloadPage() {
        LocaleList locales = getResources().getConfiguration().getLocales();
        Locale locale = locales.isEmpty() ? Locale.getDefault() : locales.get(0);
        String url = DiagnosticGrantTarget.shizukuDownloadUrl(locale);
        if (!UpdateChecker.isSafeExternalHttpsUrl(url)) {
            message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            startActivity(intent);
            UpdateRuntime.notifyOutboundNavigation();
        } catch (RuntimeException ignored) {
            message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
        }
    }
    private void openExternalUrl(String url) {
        if (!UpdateChecker.isSafeExternalHttpsUrl(url)) {
            message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            startActivity(intent);
            UpdateRuntime.notifyOutboundNavigation();
        } catch (RuntimeException ignored) {
            message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
        }
    }
    void showShizukuGrant() {
        if (grantingDiagnosticAccess || ShizukuBridge.isGrantInFlight() || DirectGmsAccess.isReady(this)
                || GmsFreezeGuard.isAddingInFlight() || ShizukuBridge.isRequestingGuardPermission()) return;
        AnalyticsRuntime.recordGrantFlowStart(this, "shizuku", "settings_button", resolveShizukuState(), false);
        if (!ShizukuBridge.isRunning()) { openShizuku(); return; }
        if (ownedGrantSessionId == 0L || !ShizukuBridge.isGrantSessionActive(ownedGrantSessionId)) {
            ownedGrantSessionId = ShizukuBridge.beginGrantSession();
        }
        if (ShizukuBridge.isReady(ownedGrantSessionId)) {
            awaitingShizukuConsent = false;
            presentShizukuConsentDialog();
            return;
        }
        awaitingShizukuConsent = true;
        ShizukuBridge.requestPermission(ownedGrantSessionId);
        renderConnection();
        if (!ShizukuBridge.isReady(ownedGrantSessionId) && (shizukuConsentDialog == null || !shizukuConsentDialog.isShowing())) {
            message(getString(R.string.shizuku_grant_connect_first), VigilToast.Tone.INFO);
        }
    }
    void continuePendingShizukuGrant() {
        if (isFinishing() || isDestroyed()) return;
        if (ownedGrantSessionId != 0L && !ShizukuBridge.isGrantSessionActive(ownedGrantSessionId)
                && !grantingDiagnosticAccess) {
            if (awaitingShizukuConsent) {
                AnalyticsRuntime.recordGrantFlowResult(this, "shizuku", "shizuku_permission_denied");
            }
            ownedGrantSessionId = 0L;
            awaitingShizukuConsent = false;
            dismissShizukuConsentDialog();
            renderEnhanced(EnhancedRuntime.snapshot(this));
            return;
        }
        if (!awaitingShizukuConsent) return;
        if (DirectGmsAccess.isReady(this)) {
            finishShizukuSetup();
            return;
        }
        if (ownedGrantSessionId != 0L && ShizukuBridge.isReady(ownedGrantSessionId)) {
            if (!resumed) return;
            awaitingShizukuConsent = false;
            presentShizukuConsentDialog();
            return;
        }
        if (!ShizukuBridge.isRunning() ||
                (!ShizukuBridge.isRequestingPermission() && !ShizukuBridge.isConnecting())) {
            AnalyticsRuntime.recordGrantFlowResult(this, "shizuku", "shizuku_permission_denied");
            finishShizukuSetup();
        }
    }
    private void dismissShizukuConsentDialog() {
        if (shizukuConsentDialog != null) {
            shizukuConsentDialog.setOnDismissListener(null);
            shizukuConsentDialog.dismiss();
            shizukuConsentDialog = null;
        }
    }
    private void presentShizukuConsentDialog() {
        if (shizukuConsentDialog != null && shizukuConsentDialog.isShowing()) return;
        if (activeShizukuMissingDialog != null && activeShizukuMissingDialog.isShowing()) {
            activeShizukuMissingDialog.dismiss();
        }
        if (activeAdbGrantDialog != null && activeAdbGrantDialog.isShowing()) {
            activeAdbGrantDialog.dismiss();
        }
        final boolean[] cancelledRecorded = {false};
        Runnable onCancelled = () -> {
            if (!cancelledRecorded[0]) {
                cancelledRecorded[0] = true;
                AnalyticsRuntime.recordGrantFlowResult(this, "shizuku", "cancelled_consent");
            }
            finishShizukuSetup();
        };
        shizukuConsentDialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.shizuku_grant_title)
                .setMessage(R.string.shizuku_grant_consent)
                .setPositiveButton(R.string.shizuku_grant_confirm, (dialog, which) -> grantWithShizuku())
                .setNegativeButton(R.string.cancel_action, (dialog, which) -> onCancelled.run())
                .setOnCancelListener(dialog -> onCancelled.run())
                .create();
        shizukuConsentDialog.setOnDismissListener(dialog -> shizukuConsentDialog = null);
        shizukuConsentDialog.show();
    }
    private void finishShizukuSetup() {
        awaitingShizukuConsent = false;
        long sessionToClose = ownedGrantSessionId;
        ownedGrantSessionId = 0L;
        if (sessionToClose != 0L) {
            ShizukuBridge.endGrantSession(sessionToClose);
        }
        if (!isFinishing() && !isDestroyed()) renderEnhanced(EnhancedRuntime.snapshot(this));
    }
    private void grantWithShizuku() {
        if (grantingDiagnosticAccess || ShizukuBridge.isGrantInFlight()) return;
        final long sessionId = ownedGrantSessionId;
        final ISettingsService targetService = ShizukuBridge.serviceForSession(sessionId);
        grantingDiagnosticAccess = true;
        awaitingShizukuConsent = false;
        ownedGrantSessionId = 0L;
        ShizukuBridge.markGrantInFlight(sessionId);
        renderConnection();
        // The scan executor is shut down when this activity is destroyed.
        new Thread(() -> {
            try {
                ShizukuBridge.grantDiagnosticAccess(sessionId, targetService);
            } catch (Exception failure) {
                android.util.Log.w("FCMGuardGrant", "Diagnostic permission request failed", failure);
            } finally {
                connectionHandler.post(() -> finishShizukuGrant(sessionId));
            }
        }, "shizuku-grant").start();
    }
    private void finishShizukuGrant(long sessionId) {
        Context app = getApplicationContext();
        // Verify and attribute the grant outcome before ending the session or returning on a
        // destroyed Activity so a subsequent observation never misattributes it to external ADB.
        boolean ready = DirectGmsAccess.isReady(app);
        boolean restrictedDenied = ready && DirectGmsAccess.isRestrictedSettingsDenied(app);
        if (ready) {
            AnalyticsRuntime.markShizukuGrantJustCompleted();
            AnalyticsRuntime.observeAndRecordGrantState(app);
        }
        AnalyticsRuntime.recordGrantFlowResult(
                app,
                "shizuku",
                ready ? (restrictedDenied ? "success_restricted_blocked" : "success") : "failed");
        ShizukuBridge.endGrantSession(sessionId);
        grantingDiagnosticAccess = false;
        EnhancedRuntime.invalidate(app);
        SettingsGuard.invalidateLockedAppsCache();
        SystemPushDiagnostics.invalidateCache();
        if (!ready) {
            PushRuntime.clearPrivilegedPolicySignals();
        }
        if (isFinishing() || isDestroyed()) return;

        renderConnection();
        requestAppRefresh();
        View settingsScroll = ui(R.id.settingsScroll);
        if (settingsScroll != null && settingsScroll.getVisibility() == View.VISIBLE) {
            settingsScroll.post(() -> {
                View grant = ui(R.id.shizukuGrantBtn);
                if (!isFinishing() && !isDestroyed() && grant != null && grant.isShown()) {
                    grant.requestRectangleOnScreen(
                            new android.graphics.Rect(0, 0, grant.getWidth(), grant.getHeight()), true);
                }
            });
        }
        message(getString(ready
                        ? (restrictedDenied ? R.string.shizuku_grant_success_restricted_warning : R.string.shizuku_grant_success)
                        : R.string.shizuku_grant_failed),
                ready
                        ? (restrictedDenied ? VigilToast.Tone.WARNING : VigilToast.Tone.SUCCESS)
                        : VigilToast.Tone.ERROR);
    }
    private int resultLabel(EnhancedStatus.Result result) {
        switch (result) {
            case CONNECTED: return R.string.gms_connected;
            case DISCONNECTED: return R.string.gms_disconnected;
            case SERVICE_UNAVAILABLE: return R.string.gms_service_unavailable;
            case STALE: return R.string.gms_state_stale;
            case CHECKING: return R.string.enhanced_checking;
            case SYSTEM_RESTRICTED: return R.string.enhanced_restricted;
            case COMMAND_UNSUPPORTED: return R.string.enhanced_command_unsupported;
            case FORMAT_UNSUPPORTED: return R.string.enhanced_format_unsupported;
            case TIMEOUT: return R.string.enhanced_timeout;
            case READ_FAILED: return R.string.enhanced_read_failed;
            case NO_DATA: return R.string.enhanced_no_data;
            default: return R.string.enhanced_not_checked;
        }
    }
    void openDiagnostics() {
        openDiagnostics("connection_hero");
    }

    private void openDiagnostics(String analyticsSurface) {
        AnalyticsRuntime.recordSettingsShortcutClick(this, "fcm_diagnostics", analyticsSurface, null, null);
        String[] names = {"com.google.android.gms.gcm.GcmDiagnostics", "com.google.android.gms.gtalkservice.diagnostics.GTalkServiceDiagnostics"};
        for (String name : names) if (openGms(name)) return;
        try {
            PackageInfo info = getPackageManager().getPackageInfo(
                    "com.google.android.gms",
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES));
            if (info.activities != null) for (ActivityInfo a : info.activities) {
                String lower = a.name.toLowerCase(Locale.ROOT);
                if (lower.contains("diagnostic") && (lower.contains("gcm") || lower.contains("fcm") || lower.contains("gtalk"))) if (openGms(a.name)) return;
            }
        } catch (Exception ignored) { }
        message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
    }
    private boolean openGms(String name) {
        try {
            startActivity(new Intent().setClassName("com.google.android.gms", name));
            UpdateRuntime.notifyOutboundNavigation();
            return true;
        } catch (RuntimeException e) { return false; }
    }
    private void styleConnectionSource(TextView sourceView, boolean clickableGrantHint) {
        if (sourceView == null) return;
        if (lastConnectionSourceClickable != null && lastConnectionSourceClickable == clickableGrantHint) {
            return;
        }
        lastConnectionSourceClickable = clickableGrantHint;
        setTopMarginDp(sourceView, clickableGrantHint ? 10 : 6);
        if (clickableGrantHint) {
            int primaryColor = MaterialColors.getColor(
                    sourceView, androidx.appcompat.R.attr.colorPrimary);
            sourceView.setTextColor(primaryColor);
            sourceView.setBackgroundResource(R.drawable.bg_clickable_hint_row);
            sourceView.setMinimumHeight(dp(48));
            sourceView.setGravity(Gravity.CENTER_VERTICAL);
            sourceView.setPaddingRelative(dp(12), dp(8), dp(10), dp(8));
            Drawable chevron = AppCompatResources.getDrawable(this, R.drawable.ic_chevron_right);
            if (chevron != null) {
                chevron = DrawableCompat.wrap(chevron.mutate());
                DrawableCompat.setTint(chevron, primaryColor);
                int size = dp(18);
                chevron.setBounds(0, 0, size, size);
            }
            sourceView.setCompoundDrawablesRelative(null, null, chevron, null);
            sourceView.setCompoundDrawablePadding(dp(6));
            sourceView.setClickable(true);
            sourceView.setFocusable(true);
            sourceView.setOnClickListener(v -> {
                AnalyticsRuntime.recordSettingsShortcutClick(
                        this, "diagnostic_access_card", "connection_hero", null, null);
                openDiagnosticAccessSettingsCard("connection_hero_grant_hint");
            });
            ViewCompat.setAccessibilityDelegate(sourceView, new AccessibilityDelegateCompat() {
                @Override
                public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfoCompat info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClassName(Button.class.getName());
                    info.addAction(new AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                            AccessibilityNodeInfoCompat.ACTION_CLICK,
                            getString(R.string.env_a11y_open_settings_tab)));
                }
            });
        } else {
            sourceView.setOnClickListener(null);
            sourceView.setClickable(false);
            sourceView.setFocusable(false);
            sourceView.setBackground(null);
            sourceView.setMinimumHeight(0);
            sourceView.setGravity(Gravity.START);
            sourceView.setPaddingRelative(0, 0, 0, 0);
            sourceView.setCompoundDrawablesRelative(null, null, null, null);
            sourceView.setCompoundDrawablePadding(0);
            sourceView.setTextColor(MaterialColors.getColor(
                    sourceView, com.google.android.material.R.attr.colorOnSurfaceVariant));
            ViewCompat.setAccessibilityDelegate(sourceView, null);
        }
    }

    private void openDiagnosticAccessSettingsCard(String analyticsSource) {
        selectTab(R.id.nav_settings, analyticsSource);
        NestedScrollView scroll = ui(R.id.settingsScroll);
        if (scroll != null) scroll.scrollTo(0, 0);
        scrollSettingsCardIntoView(R.id.settingsAccessCard);
    }

    private void requestAppRefresh() {
        observedAppPolicy = PushRuntime.policySnapshot.appPolicy();
        awaitingAppPolicy = true;
        targetPolicyRevision = PushRuntime.refresh(this);
    }

    private void refreshApps() {
        if (worker.isShutdown()) return;
        if (scanning) { scanPending = true; return; }
        scanning = true;
        final boolean scanFull = showAll || forceFullScanNext;
        forceFullScanNext = false;
        final String pinnedSheetPkg = activeSheetPackage;
        PushRuntime.AppPolicy policy = PushRuntime.policySnapshot.appPolicy();
        if (policy.lockedAppsFromDump() && !DirectGmsAccess.isReady(this)) {
            PushRuntime.clearPrivilegedPolicySignals();
            clearPrivilegedRowSignals();
            policy = PushRuntime.policySnapshot.appPolicy();
            observedAppPolicy = policy;
        }
        final PushRuntime.AppPolicy scanPolicy = policy;
        worker.execute(() -> {
          try {
            List<FcmAppScanner.AppEntry> found = FcmAppScanner.scanAllAndPruneSelected(
                    this, () -> !isDestroyed() && !Thread.currentThread().isInterrupted()).apps;
            Set<String> targetWatched = DiagnosticPreferences.selected(this);
            String list = scanPolicy.whitelist();
            Set<String> packages = list == null ? null : PackageList.parse(list);
            List<AppDiagnostics> result = new ArrayList<>(scanFull ? found.size() : targetWatched.size() + 1);
            for (FcmAppScanner.AppEntry app : found) {
                if (scanFull
                        || targetWatched.contains(app.packageName)
                        || (pinnedSheetPkg != null && pinnedSheetPkg.equals(app.packageName))) {
                    result.add(new AppDiagnostics(
                            this, app, packages, scanPolicy.lockedApps(), scanPolicy.lockedAppsFromDump()));
                }
            }
            runOnUiThread(() -> {
                scanning = false;
                if (isDestroyed()) return;
                if (scanPolicy.lockedAppsFromDump() && !DirectGmsAccess.isReady(this)) {
                    PushRuntime.clearPrivilegedPolicySignals();
                    clearPrivilegedRowSignals();
                    scanPending = false;
                    refreshApps();
                    return;
                }
                Set<String> currentChosen = DiagnosticPreferences.selected(this);
                boolean missingOpenSheetRow = !scanFull
                        && activeSheetPackage != null
                        && activeSheetFromScannedRows
                        && catalogContains(found, activeSheetPackage)
                        && !rowsContain(result, activeSheetPackage);
                boolean needScopeUpgrade = (showAll && !scanFull)
                        || (!scanFull && hasMissingWatchedRow(found, result, currentChosen))
                        || missingOpenSheetRow;
                if (scanPending || needScopeUpgrade || !scanPolicy.equals(PushRuntime.policySnapshot.appPolicy())) {
                    scanPending = false;
                    if (showAll && !scanFull) {
                        forceFullScanNext = true;
                        pendingScrollToTopOnFullUpgrade = true;
                    }
                    refreshApps();
                    return;
                }
                boolean upgradedToFull = scanFull && !rowsCoverAllCatalog && pendingScrollToTopOnFullUpgrade;
                pendingScrollToTopOnFullUpgrade = false;
                appsLoaded = true;
                rowsAppPolicy = scanPolicy;
                apps = found;
                rows = result;
                lastScannedRowsRef = result;
                rowsCoverAllCatalog = scanFull;
                renderApps();
                if (upgradedToFull && showAll) {
                    resetAppsListScrollToTop();
                }
            });
          } catch (RuntimeException e) {
            runOnUiThread(() -> {
                scanning = false;
                boolean retry = scanPending || !scanPolicy.equals(PushRuntime.policySnapshot.appPolicy());
                scanPending = false;
                if (!isDestroyed()) {
                    message(getString(R.string.scan_failed), VigilToast.Tone.ERROR);
                    if (retry) refreshApps();
                }
            });
          }
        });
    }
    private static boolean hasMissingWatchedRow(
            List<FcmAppScanner.AppEntry> catalog,
            List<AppDiagnostics> scannedRows,
            Set<String> chosen) {
        if (catalog == null || catalog.isEmpty() || chosen == null || chosen.isEmpty()) return false;
        Set<String> scannedPackages = new HashSet<>(scannedRows == null ? 0 : scannedRows.size());
        if (scannedRows != null) {
            for (AppDiagnostics row : scannedRows) {
                if (row != null && row.app != null && row.app.packageName != null) {
                    scannedPackages.add(row.app.packageName);
                }
            }
        }
        for (FcmAppScanner.AppEntry entry : catalog) {
            if (entry != null && chosen.contains(entry.packageName) && !scannedPackages.contains(entry.packageName)) {
                return true;
            }
        }
        return false;
    }
    private static boolean catalogContains(List<FcmAppScanner.AppEntry> catalog, String packageName) {
        if (catalog == null || packageName == null) return false;
        for (FcmAppScanner.AppEntry entry : catalog) {
            if (entry != null && packageName.equals(entry.packageName)) return true;
        }
        return false;
    }
    private static boolean rowsContain(List<AppDiagnostics> scannedRows, String packageName) {
        if (scannedRows == null || packageName == null) return false;
        for (AppDiagnostics row : scannedRows) {
            if (row != null && row.app != null && packageName.equals(row.app.packageName)) return true;
        }
        return false;
    }
    private void clearPrivilegedRowSignals() {
        if (rows.isEmpty()) return;
        boolean tracksScanned = (rows == lastScannedRowsRef);
        boolean changed = false;
        List<AppDiagnostics> sanitized = new ArrayList<>(rows.size());
        for (AppDiagnostics row : rows) {
            AppDiagnostics cleaned = row.withoutPrivilegedLockedState();
            if (cleaned != row) changed = true;
            sanitized.add(cleaned);
        }
        if (changed) {
            rows = sanitized;
            if (tracksScanned) {
                lastScannedRowsRef = sanitized;
            }
            renderApps();
        }
    }

    private void resetAppsListScrollToTop() {
        restoredListState = null;
        final int token = ++scrollToTopToken;
        pendingScrollToTop = true;
        AppBarLayout controlsBar = ui(R.id.appsControlsBar);
        if (controlsBar != null) controlsBar.setExpanded(true, false);
        if (list != null) list.scrollToPosition(0);
        connectionHandler.post(() -> {
            if (scrollToTopToken == token) {
                pendingScrollToTop = false;
            }
        });
    }

    private void syncAppsControlButtons() {
        MaterialButton showAllButton = ui(R.id.showAllBtn);
        if (showAllButton != null) {
            showAllButton.setText(showAll ? R.string.watched_apps : R.string.all_apps);
        }
        MaterialButton attentionButton = ui(R.id.attentionFilterBtn);
        if (attentionButton != null) {
            attentionButton.setChecked(attentionOnly);
            attentionButton.setIconResource(attentionOnly ? R.drawable.ic_check : 0);
        }
    }

    void renderApps() {
        Set<String> chosen = DiagnosticPreferences.selected(this);
        boolean externalRowsInjected = (rows != lastScannedRowsRef);
        boolean scopeUpgradeNeeded = !externalRowsInjected && appsLoaded && (
                (showAll && !rowsCoverAllCatalog)
                || (!showAll && !rowsCoverAllCatalog && hasMissingWatchedRow(apps, rows, chosen)));
        if (scopeUpgradeNeeded) {
            if (showAll) {
                forceFullScanNext = true;
                pendingScrollToTopOnFullUpgrade = true;
            }
            if (scanning) scanPending = true;
            else refreshApps();
        }
        boolean effectiveAppsLoaded = appsLoaded && !scopeUpgradeNeeded;
        lastRenderAppsEffectiveLoaded = effectiveAppsLoaded;
        if (appsTab != null) {
            renderAppsTab(chosen, effectiveAppsLoaded, externalRowsInjected);
        }
        renderWatchedSummary(chosen);
        refreshActiveAppSheetFromRows(chosen);
        if (effectiveAppsLoaded) {
            maybeRecordDiagnosticSnapshot(false);
            AnalyticsRuntime.maybeSampleWatchedApps(
                    this,
                    rows,
                    chosen,
                    PushRuntime.policySnapshot,
                    EnhancedRuntime.snapshot(this),
                    envAccessChecker.getAsBoolean(),
                    GmsFreezeGuard.isHyperOsDevice());
        }
    }

    private void renderAppsTab(Set<String> chosen, boolean effectiveAppsLoaded, boolean externalRowsInjected) {
        AppsTabPolicy.Evaluation eval = externalRowsInjected
                ? AppsTabPolicy.evaluate(rows, chosen, showAll, attentionOnly, appsLoaded)
                : AppsTabPolicy.evaluate(apps, rows, chosen, showAll, attentionOnly, effectiveAppsLoaded);
        syncAppsControlButtons();
        if (!effectiveAppsLoaded || eval.emptyKind() == AppsTabPolicy.EmptyKind.LOADING) {
            set(R.id.fcmAppsStatusText, getString(R.string.checking));
        } else if (attentionOnly) {
            set(R.id.fcmAppsStatusText, getString(
                    R.string.apps_counts_attention_filtered,
                    eval.visibleRows().size(),
                    eval.scannedCount(),
                    eval.fcmCount(),
                    eval.watchedInCatalogCount(),
                    eval.visibleEnabledCount(),
                    eval.visibleDisabledCount(),
                    eval.visiblePartialCount(),
                    eval.visibleUnknownCount()));
        } else {
            set(R.id.fcmAppsStatusText, getString(
                    R.string.apps_counts,
                    eval.scannedCount(),
                    eval.fcmCount(),
                    eval.watchedInCatalogCount(),
                    eval.visibleEnabledCount(),
                    eval.visibleDisabledCount(),
                    eval.visiblePartialCount(),
                    eval.visibleUnknownCount()));
        }
        TextView empty = ui(R.id.noChosenText);
        switch (eval.emptyKind()) {
            case NO_WATCHED_APPS:
                empty.setText(R.string.no_chosen);
                empty.setVisibility(View.VISIBLE);
                break;
            case NO_APPS_FOUND:
                empty.setText(R.string.apps_empty);
                empty.setVisibility(View.VISIBLE);
                break;
            case WATCHED_NO_ATTENTION:
                empty.setText(R.string.watched_apps_no_attention);
                empty.setVisibility(View.VISIBLE);
                break;
            case ALL_NO_ATTENTION:
                empty.setText(R.string.all_apps_no_attention);
                empty.setVisibility(View.VISIBLE);
                break;
            case LOADING:
                if (showAll && !rowsCoverAllCatalog) {
                    empty.setText(R.string.checking);
                    empty.setVisibility(View.VISIBLE);
                } else {
                    empty.setText("");
                    empty.setVisibility(View.GONE);
                }
                break;
            case NONE:
            default:
                empty.setText("");
                empty.setVisibility(View.GONE);
                break;
        }
        if (eval.visibleRows().isEmpty()) {
            AppBarLayout controlsBar = ui(R.id.appsControlsBar);
            if (controlsBar != null) controlsBar.setExpanded(true, false);
        }
        ListEvidenceState listEvidence = selectedTabId == R.id.nav_apps
                ? evaluateVisibleRowsEvidence(eval.visibleRows(), chosen, PushRuntime.policySnapshot)
                : ListEvidenceState.EMPTY;
        lastVisibleAppRows = eval.visibleRows();
        lastVisibleChosen = new HashSet<>(chosen);
        lastSubmittedListEvidence = listEvidence.byPackage();
        appAdapter.submit(eval.visibleRows(), chosen, listEvidence.byPackage());
        scheduleListEvidenceExpiry(listEvidence.earliestExpiryElapsed(), listEvidence.nowElapsed());
        maybeRestoreListState();
    }

    private void cancelListEvidenceExpiry() {
        connectionHandler.removeCallbacks(listEvidenceExpiryRunnable);
    }

    private void scheduleListEvidenceExpiry(long earliestExpiryElapsed, long nowElapsed) {
        cancelListEvidenceExpiry();
        if (resumed && selectedTabId == R.id.nav_apps && earliestExpiryElapsed > nowElapsed) {
            long delayMs = Math.max(1L, earliestExpiryElapsed - nowElapsed + 1L);
            connectionHandler.postDelayed(listEvidenceExpiryRunnable, delayMs);
        }
    }

    private void syncVisibleAppsEvidence(PushRuntime.PolicySnapshot snapshot) {
        if (appAdapter == null || lastVisibleAppRows.isEmpty()) {
            cancelListEvidenceExpiry();
            lastSubmittedListEvidence = Collections.emptyMap();
            return;
        }
        boolean envAccess = envAccessChecker.getAsBoolean();
        if (!envAccess) {
            cancelListEvidenceExpiry();
            if (!lastSubmittedListEvidence.isEmpty()) {
                lastSubmittedListEvidence = Collections.emptyMap();
                appAdapter.submit(lastVisibleAppRows, lastVisibleChosen, Collections.emptyMap());
            }
            return;
        }
        if (selectedTabId != R.id.nav_apps) {
            cancelListEvidenceExpiry();
            return;
        }
        ListEvidenceState next = evaluateVisibleRowsEvidence(lastVisibleAppRows, lastVisibleChosen, snapshot);
        if (!next.byPackage().equals(lastSubmittedListEvidence)) {
            lastSubmittedListEvidence = next.byPackage();
            appAdapter.submit(lastVisibleAppRows, lastVisibleChosen, next.byPackage());
        }
        scheduleListEvidenceExpiry(next.earliestExpiryElapsed(), next.nowElapsed());
    }

    private ListEvidenceState evaluateVisibleRowsEvidence(
            List<AppDiagnostics> visibleRows,
            Set<String> chosen,
            PushRuntime.PolicySnapshot snapshot) {
        if (visibleRows == null || visibleRows.isEmpty()) return ListEvidenceState.EMPTY;
        boolean ownAccess = envAccessChecker.getAsBoolean();
        boolean hyperOs = GmsFreezeGuard.isHyperOsDevice();
        if (!ownAccess || !hyperOs) return ListEvidenceState.EMPTY;

        long nowElapsed = SystemClock.elapsedRealtime();
        long freezeExpiry = greezerFreezeExpiryElapsed(
                snapshot, SystemPushDiagnostics.currentGeneration(), nowElapsed);
        GreezerParser.Report freezer = freezeExpiry > 0L && snapshot != null && snapshot.systemPolicy() != null
                ? snapshot.systemPolicy().gmsFreezer()
                : null;
        EnhancedStatus.Snapshot enhanced = EnhancedRuntime.snapshot(this);
        Set<String> safeChosen = chosen == null ? Collections.emptySet() : chosen;
        boolean useSnapshotWhitelist = (rows == lastScannedRowsRef)
                && snapshot != null && snapshot.appPolicy() != null;
        Set<String> parsedWhitelist = null;
        if (useSnapshotWhitelist) {
            String rawWhitelist = snapshot.appPolicy().whitelist();
            if (rawWhitelist != null) {
                parsedWhitelist = PackageList.parse(rawWhitelist);
            }
        }

        Map<String, AppDetailEvidenceUiModel.Kind> byPkg = null;
        long earliestExpiry = 0L;
        for (AppDiagnostics row : visibleRows) {
            if (row == null || row.app == null || row.app.packageName == null) continue;
            Boolean effectiveInSystemList = useSnapshotWhitelist
                    ? (parsedWhitelist == null
                            ? null
                            : (PackageList.validPackage(row.app.packageName)
                                    && parsedWhitelist.contains(row.app.packageName)))
                    : row.inSystemList;
            boolean currentlyFrozen = freezer != null && freezer.isUidCurrentlyFrozen(row.uid);
            Long fcmExpiry = enhanced.unacknowledgedBroadcastExpiryElapsed(row.app.packageName, nowElapsed);
            boolean fcmUnacked = fcmExpiry != null;
            AppDetailEvidenceUiModel.Evaluation eval = AppDetailEvidenceUiModel.evaluate(
                    new AppDetailEvidenceUiModel.Input(
                            true,
                            true,
                            effectiveInSystemList,
                            row.stopped,
                            row.app.declaresFcm,
                            safeChosen.contains(row.app.packageName),
                            currentlyFrozen,
                            fcmUnacked));
            if (!eval.visible()) continue;
            if (byPkg == null) byPkg = new HashMap<>();
            byPkg.put(row.app.packageName, eval.kind());
            long rowExpiry = 0L;
            switch (eval.kind()) {
                case LISTED_STILL_FROZEN:
                    rowExpiry = freezeExpiry;
                    break;
                case UNLISTED_FROZEN_AND_FCM_UNACKED:
                    rowExpiry = fcmExpiry != null ? Math.min(freezeExpiry, fcmExpiry) : freezeExpiry;
                    break;
                case UNLISTED_FCM_UNACKED_ONLY:
                    rowExpiry = fcmExpiry != null ? fcmExpiry : 0L;
                    break;
                case HIDDEN:
                default:
                    break;
            }
            if (rowExpiry > nowElapsed && (earliestExpiry == 0L || rowExpiry < earliestExpiry)) {
                earliestExpiry = rowExpiry;
            }
        }
        if (byPkg == null) return ListEvidenceState.EMPTY;
        return new ListEvidenceState(Collections.unmodifiableMap(byPkg), earliestExpiry, nowElapsed);
    }

    private void refreshActiveAppSheetFromRows(Set<String> chosen) {
        if (activeAppSheet == null || !activeAppSheet.isShowing() || activeSheetPackage == null) return;
        AppDiagnostics matchedRow = findRowByPackage(activeSheetPackage);
        if (matchedRow != null) {
            activeSheetRow = matchedRow;
            activeSheetFromScannedRows = true;
            if (rowsAppPolicy != null) activeSheetBaselineAppPolicy = rowsAppPolicy;
            View sheet = activeAppSheet.findViewById(R.id.detailContentRoot);
            if (sheet != null) bindAppSheetDetails(sheet, matchedRow, chosen, PushRuntime.policySnapshot);
        } else if (appsLoaded && activeSheetFromScannedRows
                && ((rows != lastScannedRowsRef) || !catalogContains(apps, activeSheetPackage))) {
            activeAppSheet.dismiss();
        } else if (activeSheetRow != null) {
            View sheet = activeAppSheet.findViewById(R.id.detailContentRoot);
            if (sheet != null) bindAppSheetDetails(sheet, activeSheetRow, chosen, PushRuntime.policySnapshot);
        }
    }

    private void refreshActiveAppSheetIfShowing() {
        refreshActiveAppSheetIfShowing(PushRuntime.policySnapshot);
    }

    private void refreshActiveAppSheetIfShowing(PushRuntime.PolicySnapshot snapshot) {
        if (activeAppSheet == null || !activeAppSheet.isShowing() || activeSheetPackage == null) return;
        AppDiagnostics target = findRowByPackage(activeSheetPackage);
        if (target != null) {
            activeSheetRow = target;
            activeSheetFromScannedRows = true;
            if (rowsAppPolicy != null) activeSheetBaselineAppPolicy = rowsAppPolicy;
        } else {
            target = activeSheetRow;
        }
        if (target == null) return;
        View sheet = activeAppSheet.findViewById(R.id.detailContentRoot);
        if (sheet != null) {
            bindAppSheetDetails(sheet, target, DiagnosticPreferences.selected(this), snapshot);
        }
    }

    private void cancelDetailEvidenceExpiry() {
        connectionHandler.removeCallbacks(detailEvidenceExpiryRunnable);
    }

    static long greezerFreezeExpiryElapsed(
            PushRuntime.PolicySnapshot snapshot,
            long currentCacheGeneration,
            long nowElapsed) {
        if (snapshot == null || snapshot.systemPolicy() == null) return 0L;
        return AppDetailEvidenceUiModel.greezerFreezeExpiryElapsed(
                snapshot.systemPolicy().gmsFreezer(),
                snapshot.greezerMeasuredElapsed(),
                snapshot.greezerCacheGeneration(),
                currentCacheGeneration,
                SystemPushDiagnostics.GREEZER_CACHE_TTL_MS,
                nowElapsed);
    }

    private Boolean resolveEffectiveInSystemList(AppDiagnostics row, PushRuntime.PolicySnapshot snapshot) {
        if (row == null) return null;
        if (snapshot == null || snapshot.appPolicy() == null) return row.inSystemList;
        PushRuntime.AppPolicy latest = snapshot.appPolicy();
        String whitelist = latest.whitelist();
        if (activeSheetFromScannedRows) {
            return whitelist == null ? null : PackageList.containsPackage(whitelist, row.app.packageName);
        }
        PushRuntime.AppPolicy baseline = activeSheetBaselineAppPolicy;
        if (baseline != null && Objects.equals(whitelist, baseline.whitelist())) {
            return row.inSystemList;
        }
        return whitelist == null ? null : PackageList.containsPackage(whitelist, row.app.packageName);
    }

    private AppDiagnostics findRowByPackage(String packageName) {
        if (packageName == null) return null;
        for (AppDiagnostics row : rows) {
            if (packageName.equals(row.app.packageName)) {
                return row;
            }
        }
        return null;
    }

    private void renderWatchedSummary() {
        renderWatchedSummary(DiagnosticPreferences.selected(this));
    }

    private void renderWatchedSummary(Set<String> chosen) {
        int attentionCount = 0;
        int scannedCount = 0;
        Set<String> seen = new HashSet<>();
        for (AppDiagnostics row : rows) {
            if (chosen.contains(row.app.packageName) && seen.add(row.app.packageName)) {
                scannedCount++;
                if (row.needsAttention()) attentionCount++;
            }
        }
        String attentionPart = null;
        if (attentionCount > 0) {
            attentionPart = attentionCount > 99
                    ? getString(R.string.watched_attention_overflow)
                    : attentionCount == 1
                            ? getString(R.string.watched_attention_one)
                            : getString(R.string.watched_attention_count, attentionCount);
        }
        TextView body = ui(R.id.appsSummaryBody);
        if (!appsLoaded && rows.isEmpty()) {
            body.setText(R.string.checking);
        } else if (chosen.isEmpty()) {
            body.setText(R.string.no_chosen);
        } else if (attentionCount == 0) {
            if (scannedCount < chosen.size()) {
                body.setText(getString(R.string.watched_summary_partial, chosen.size(), scannedCount));
            } else {
                body.setText(getString(R.string.watched_summary_no_issues, chosen.size()));
            }
        } else {
            String countPart = getString(R.string.watched_count_label, chosen.size());
            String full = getString(R.string.watched_summary_join, countPart, attentionPart);
            SpannableStringBuilder styled = new SpannableStringBuilder(full);
            int start = full.lastIndexOf(attentionPart);
            if (start >= 0) {
                int errorColor = MaterialColors.getColor(body, androidx.appcompat.R.attr.colorError);
                styled.setSpan(new ForegroundColorSpan(errorColor),
                        start, start + attentionPart.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            body.setText(styled);
        }
        BottomNavigationView nav = ui(R.id.bottomNav);
        if (nav != null) {
            if (attentionCount > 0) {
                BadgeDrawable badge = nav.getOrCreateBadge(R.id.nav_apps);
                badge.clearNumber();
                badge.setContentDescriptionNumberless(attentionPart);
                badge.setVisible(true);
            } else {
                nav.removeBadge(R.id.nav_apps);
            }
        }
    }

    static int priority(AppDiagnostics a) {
        return AppsTabPolicy.severityPriority(a);
    }
    int autoLabel(AutostartStatusReader.Status state) { return state == AutostartStatusReader.Status.ENABLED ? R.string.enabled_state : state == AutostartStatusReader.Status.DISABLED ? R.string.disabled_state : state == AutostartStatusReader.Status.PARTIAL ? R.string.partial_state : R.string.unknown_state; }
    int notificationLabel(AppDiagnostics row) { return row.notificationPermission == null ? R.string.permission_unknown : row.notificationPermission ? R.string.permission_granted : R.string.permission_denied; }
    String flag(Boolean value, int yes, int no) { return getString(value == null ? R.string.unknown_state : value ? yes : no); }

    void chooseApps() {
        startActivity(new Intent(this, ChooseAppsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    void showApp(AppDiagnostics row) {
        if (row == null || isFinishing() || isDestroyed()) return;
        if (activeAppSheet != null) {
            if (postBatteryToastSheet == activeAppSheet) {
                postBatteryToastSheet = null;
                postBatteryToastRemainingMs = 0L;
                postBatteryToastNoAutoTimeout = false;
            }
            if (activeAppSheet.isShowing()) activeAppSheet.dismiss();
        }
        AppDiagnostics existingRow = findRowByPackage(row.app.packageName);
        AppDiagnostics targetRow = existingRow != null ? existingRow : row;
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        dialog.setContentView(R.layout.bottom_sheet_app_details);
        View sheet = dialog.findViewById(R.id.detailContentRoot);
        ((ImageView) sheet.findViewById(R.id.detailAppIcon)).setImageDrawable(AppIconCache.load(this, targetRow.app.packageName));
        ((TextView) sheet.findViewById(R.id.detailAppTitle)).setText(targetRow.app.label);
        ((TextView) sheet.findViewById(R.id.detailAppPackage)).setText(targetRow.app.packageName);

        activeAppSheet = dialog;
        activeSheetPackage = targetRow.app.packageName;
        activeSheetRow = targetRow;
        activeSheetFromScannedRows = existingRow != null;
        Set<String> initialSelected = DiagnosticPreferences.selected(this);
        activeSheetInitiallyWatched = initialSelected.contains(targetRow.app.packageName);
        activeSheetBaselineAppPolicy = activeSheetFromScannedRows && rowsAppPolicy != null
                ? rowsAppPolicy
                : PushRuntime.policySnapshot.appPolicy();

        bindAppSheetDetails(sheet, targetRow, initialSelected, PushRuntime.policySnapshot);

        sheet.findViewById(R.id.detailOpenSettingsBtn).setOnClickListener(v -> {
            recordAppDetailShortcutClick("app_settings", targetRow);
            HyperOsSettings.openApplicationSettings(this, targetRow.app.packageName);
        });
        sheet.findViewById(R.id.detailOpenNotificationsBtn).setOnClickListener(v -> {
            recordAppDetailShortcutClick("app_notifications", targetRow);
            HyperOsSettings.openNotificationSettings(this, targetRow.app.packageName);
        });
        sheet.findViewById(R.id.detailOpenBatteryBtn).setOnClickListener(v -> {
            AppDiagnostics currentRow = activeSheetRow != null ? activeSheetRow : targetRow;
            recordAppDetailShortcutClick("app_battery", currentRow);
            boolean shouldWatch = GmsFreezeGuard.isHyperOsDevice()
                    && Boolean.TRUE.equals(gmsAvailableReader.get())
                    && Boolean.TRUE.equals(gmsListedReader.get());
            boolean opened = batterySettingsLauncher.open(this, currentRow.app.packageName);
            if (shouldWatch && opened) {
                armedBatteryGmsWatch = true;
                pausedAfterBatteryGmsWatch = false;
                postBatteryRetryUntilElapsed = 0L;
            }
        });
        sheet.findViewById(R.id.detailLockHelpBtn).setOnClickListener(v -> {
            recordAppDetailShortcutClick("recents_lock_settings", targetRow);
            if (!HyperOsSettings.openLockedAppsSettings(this)) {
                if (isFinishing() || isDestroyed()) return;
                if (activeLockHelpDialog != null && activeLockHelpDialog.isShowing()) {
                    activeLockHelpDialog.dismiss();
                }
                AlertDialog help = new MaterialAlertDialogBuilder(this)
                        .setMessage(R.string.lock_help)
                        .setPositiveButton(R.string.done_action, null)
                        .create();
                help.setOnDismissListener(d -> {
                    if (activeLockHelpDialog == help) activeLockHelpDialog = null;
                });
                activeLockHelpDialog = help;
                help.show();
            }
        });

        dialog.setOnDismissListener(d -> {
            VigilToast.dismissFor(dialog);
            boolean isActiveSheet = activeAppSheet == dialog;
            boolean ownedToast = postBatteryToastSheet == dialog;
            if (ownedToast) {
                final long remainingMs = postBatteryToastRemainingMs;
                final boolean noAutoTimeout = postBatteryToastNoAutoTimeout;
                postBatteryToastSheet = null;
                postBatteryToastRemainingMs = 0L;
                postBatteryToastNoAutoTimeout = false;
                if (isActiveSheet && !postBatteryToastActionConsumed
                        && resumed && !isFinishing() && !isDestroyed()
                        && (noAutoTimeout || remainingMs >= POST_BATTERY_MIGRATE_MIN_REMAINING_MS)) {
                    final long migrationGeneration = postBatteryToastGeneration;
                    connectionHandler.post(() -> {
                        if (resumed && !isFinishing() && !isDestroyed()
                                && !postBatteryToastActionConsumed && activeAppSheet == null
                                && migrationGeneration == postBatteryToastGeneration
                                && GmsFreezeGuard.isHyperOsDevice()
                                && Boolean.TRUE.equals(gmsAvailableReader.get())
                                && Boolean.FALSE.equals(gmsListedReader.get())) {
                            showPostBatteryGmsResetToast(remainingMs, noAutoTimeout, true, true, false);
                        }
                    });
                }
            }
            if (isActiveSheet) {
                cancelDetailEvidenceExpiry();
                activeAppSheet = null;
                activeSheetPackage = null;
                activeSheetRow = null;
                activeSheetFromScannedRows = false;
                activeSheetInitiallyWatched = false;
                activeSheetBaselineAppPolicy = null;
            }
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            View decor = dialog.getWindow().getDecorView();
            decor.getViewTreeObserver().addOnWindowFocusChangeListener(hasFocus -> {
                if (activeAppSheet == dialog && !isFinishing() && !isDestroyed()) {
                    handlePostBatteryWindowFocusChange(hasFocus);
                }
            });
        }
    }

    private void bindAppSheetDetails(
            View sheet, AppDiagnostics row, Set<String> chosen, PushRuntime.PolicySnapshot snapshot) {
        cancelDetailEvidenceExpiry();
        boolean currentlyWatched = chosen.contains(row.app.packageName);
        Boolean effectiveInSystemList = resolveEffectiveInSystemList(row, snapshot);
        boolean ownAccess = envAccessChecker.getAsBoolean();
        boolean hyperOs = GmsFreezeGuard.isHyperOsDevice();
        long nowElapsed = SystemClock.elapsedRealtime();
        boolean currentlyFrozen = false;
        boolean fcmUnacked = false;
        boolean hasFreezerReport = false;
        long freezeExpiry = 0L;
        Long fcmExpiry = null;
        if (ownAccess && hyperOs) {
            // Reuses the existing Play services greezer read (no extra dumpsys process);
            // freeze hints therefore apply on HyperOS when Play services is available and diagnostics ran.
            freezeExpiry = greezerFreezeExpiryElapsed(
                    snapshot, SystemPushDiagnostics.currentGeneration(), nowElapsed);
            GreezerParser.Report freezer = freezeExpiry > 0L ? snapshot.systemPolicy().gmsFreezer() : null;
            hasFreezerReport = freezer != null;
            currentlyFrozen = freezer != null && freezer.isUidCurrentlyFrozen(row.uid);
            EnhancedStatus.Snapshot enhanced = EnhancedRuntime.snapshot(this);
            fcmExpiry = enhanced.unacknowledgedBroadcastExpiryElapsed(row.app.packageName, nowElapsed);
            fcmUnacked = fcmExpiry != null;
        }
        MaterialButton watchBtn = sheet.findViewById(R.id.detailWatchBtn);
        if (watchBtn != null) {
            final Boolean frozenForSignal = hasFreezerReport ? currentlyFrozen : null;
            final Boolean unackedForSignal = (ownAccess && hyperOs) ? fcmUnacked : null;
            watchBtn.setText(currentlyWatched ? R.string.unwatch_this_app : R.string.watch_this_app);
            watchBtn.setOnClickListener(v -> {
                DiagnosticPreferences.SelectionChange change =
                        DiagnosticPreferences.setSelectedWithChange(this, row.app.packageName, !currentlyWatched);
                if (change.changed()) {
                    if (!currentlyWatched) {
                        AnalyticsRuntime.recordWatchedAppAdded(
                                this,
                                row.app.packageName,
                                row.app.declaresFcm,
                                row,
                                effectiveInSystemList,
                                frozenForSignal,
                                unackedForSignal);
                    } else {
                        AnalyticsRuntime.recordAppUnwatch(
                                this,
                                "app_detail",
                                row.app.declaresFcm,
                                row.needsAttention(),
                                activeSheetInitiallyWatched,
                                change.selected().size());
                    }
                }
                renderApps();
            });
        }
        AppDetailEvidenceUiModel.Evaluation evidence = AppDetailEvidenceUiModel.evaluate(
                new AppDetailEvidenceUiModel.Input(
                        hyperOs,
                        ownAccess,
                        effectiveInSystemList,
                        row.stopped,
                        row.app.declaresFcm,
                        currentlyWatched,
                        currentlyFrozen,
                        fcmUnacked));
        bindRuntimeEvidenceCard(sheet, row, evidence);
        if (evidence.visible()) {
            long nextExpiry = 0L;
            switch (evidence.kind()) {
                case LISTED_STILL_FROZEN:
                    nextExpiry = freezeExpiry;
                    break;
                case UNLISTED_FROZEN_AND_FCM_UNACKED:
                    nextExpiry = fcmExpiry != null
                            ? Math.min(freezeExpiry, fcmExpiry)
                            : freezeExpiry;
                    break;
                case UNLISTED_FCM_UNACKED_ONLY:
                    nextExpiry = fcmExpiry != null ? fcmExpiry : 0L;
                    break;
                case HIDDEN:
                default:
                    break;
            }
            if (nextExpiry > nowElapsed) {
                long delayMs = Math.max(1L, nextExpiry - nowElapsed);
                connectionHandler.postDelayed(detailEvidenceExpiryRunnable, delayMs);
            }
        }
        int errorColor = MaterialColors.getColor(sheet, androidx.appcompat.R.attr.colorError);
        int titleColor = MaterialColors.getColor(sheet, com.google.android.material.R.attr.colorOnSurface);
        int bodyColor = MaterialColors.getColor(sheet, com.google.android.material.R.attr.colorOnSurfaceVariant);

        ((TextView) sheet.findViewById(R.id.detailFcm)).setText(
                row.app.declaresFcm ? R.string.fcm_detected : R.string.fcm_not_detected);

        TextView autostart = sheet.findViewById(R.id.detailAutostart);
        autostart.setText(getString(R.string.auto_label, getString(autoLabel(row.autostart))));
        autostart.setTextColor(row.autostart == AutostartStatusReader.Status.DISABLED ||
                row.autostart == AutostartStatusReader.Status.PARTIAL ? errorColor : titleColor);

        TextView notifications = sheet.findViewById(R.id.detailNotifications);
        notifications.setText(getString(R.string.notifications_label, getString(notificationLabel(row))));
        notifications.setTextColor(Boolean.FALSE.equals(row.notificationPermission) ? errorColor : titleColor);

        // HyperOS Unrestricted battery toggles both MILLET_NO_RESTRICT_APP and Doze exemption.
        // Because MiPush, system-sync (e.g. Gmail), and non-urgent apps do not need it while
        // pure-FCM instant-alert apps may need it against HyperOS greezer freezes, keep both
        // rows neutral alongside the concise policy hint and evidence-driven runtime card.
        TextView listStatus = sheet.findViewById(R.id.detailList);
        listStatus.setText(getString(R.string.list_label, flag(effectiveInSystemList, R.string.listed, R.string.not_listed)));
        listStatus.setTextColor(titleColor);

        TextView doze = sheet.findViewById(R.id.detailDoze);
        doze.setText(getString(R.string.doze_label, flag(row.ignoresDoze, R.string.enabled_state, R.string.disabled_state)));
        doze.setTextColor(titleColor);

        TextView stopped = sheet.findViewById(R.id.detailStopped);
        stopped.setText(row.stopped == null ? getString(R.string.stopped_unknown) :
                getString(row.stopped ? R.string.stopped_yes : R.string.stopped_no));
        stopped.setTextColor(Boolean.TRUE.equals(row.stopped) ? errorColor : bodyColor);

        MaterialButton stoppedOpenBtn = sheet.findViewById(R.id.detailStoppedOpenAppBtn);
        if (stoppedOpenBtn != null) {
            boolean showStoppedLaunch = Boolean.TRUE.equals(row.stopped)
                    && row.app != null
                    && appLauncher.canLaunch(this, row.app.packageName);
            if (showStoppedLaunch) {
                stoppedOpenBtn.setVisibility(View.VISIBLE);
                stoppedOpenBtn.setOnClickListener(v -> {
                    recordAppDetailShortcutClick("force_stopped_open_app", row);
                    if (!appLauncher.launch(this, row.app.packageName)) {
                        showSheetMessage(getString(R.string.detail_evidence_open_app_failed), VigilToast.Tone.ERROR);
                    }
                });
            } else {
                stoppedOpenBtn.setVisibility(View.GONE);
                stoppedOpenBtn.setOnClickListener(null);
            }
        }

        TextView locked = sheet.findViewById(R.id.detailLocked);
        locked.setText(getString(R.string.recents_lock_label,
                flag(row.lockedInRecents, R.string.recents_locked, R.string.recents_not_locked)));
        locked.setTextColor(titleColor);
    }

    private void bindRuntimeEvidenceCard(
            View sheet, AppDiagnostics row, AppDetailEvidenceUiModel.Evaluation evidence) {
        String packageName = row.app.packageName;
        View card = sheet.findViewById(R.id.detailRuntimeEvidenceCard);
        if (card == null) return;
        TextView titleView = sheet.findViewById(R.id.detailRuntimeEvidenceTitle);
        TextView bodyView = sheet.findViewById(R.id.detailRuntimeEvidenceBody);
        MaterialButton actionBtn = sheet.findViewById(R.id.detailRuntimeEvidenceActionBtn);
        if (evidence == null || !evidence.visible()) {
            clearRuntimeEvidenceCard(card, titleView, bodyView, actionBtn);
            return;
        }
        int titleRes;
        int bodyRes;
        switch (evidence.kind()) {
            case LISTED_STILL_FROZEN:
                titleRes = R.string.detail_evidence_listed_frozen_title;
                bodyRes = R.string.detail_evidence_listed_frozen_body;
                break;
            case UNLISTED_FROZEN_AND_FCM_UNACKED:
                titleRes = R.string.detail_evidence_unlisted_both_title;
                bodyRes = R.string.detail_evidence_unlisted_both_body;
                break;
            case UNLISTED_FCM_UNACKED_ONLY:
                titleRes = R.string.detail_evidence_unlisted_unacked_title;
                bodyRes = R.string.detail_evidence_unlisted_unacked_body;
                break;
            case HIDDEN:
            default:
                clearRuntimeEvidenceCard(card, titleView, bodyView, actionBtn);
                return;
        }
        if (titleView != null) titleView.setText(titleRes);
        if (bodyView != null) bodyView.setText(bodyRes);
        if (actionBtn != null) {
            if (evidence.showOpenAppAction() && appLauncher.canLaunch(this, packageName)) {
                actionBtn.setVisibility(View.VISIBLE);
                actionBtn.setOnClickListener(v -> {
                    recordAppDetailShortcutClick("thaw_open_app", row);
                    if (!appLauncher.launch(this, packageName)) {
                        showSheetMessage(getString(R.string.detail_evidence_open_app_failed), VigilToast.Tone.ERROR);
                    }
                });
            } else {
                actionBtn.setVisibility(View.GONE);
                actionBtn.setOnClickListener(null);
            }
        }
        card.setVisibility(View.VISIBLE);
    }

    private static void clearRuntimeEvidenceCard(
            View card, TextView titleView, TextView bodyView, MaterialButton actionBtn) {
        card.setVisibility(View.GONE);
        if (titleView != null) titleView.setText("");
        if (bodyView != null) bodyView.setText("");
        if (actionBtn != null) {
            actionBtn.setVisibility(View.GONE);
            actionBtn.setOnClickListener(null);
        }
    }

    private void showSheetMessage(String text, VigilToast.Tone tone) {
        VigilToast.builder(activeAppSheet, this)
                .setMessage(text)
                .setTone(tone)
                .setBottomAnchor(ui(R.id.bottomNav))
                .show();
    }

    private void clearPostBatteryGmsWatch() {
        armedBatteryGmsWatch = false;
        pausedAfterBatteryGmsWatch = false;
        postBatteryRetryUntilElapsed = 0L;
        connectionHandler.removeCallbacks(postBatteryRetryExpiryRunnable);
    }

    private void maybeCheckPostBatteryGmsGuardReset() {
        if (!armedBatteryGmsWatch || !pausedAfterBatteryGmsWatch) return;
        if (isFinishing() || isDestroyed()) return;
        long now = SystemClock.elapsedRealtime();
        if (postBatteryRetryUntilElapsed > 0L && now >= postBatteryRetryUntilElapsed) {
            clearPostBatteryGmsWatch();
            return;
        }
        if (!GmsFreezeGuard.isHyperOsDevice() || !Boolean.TRUE.equals(gmsAvailableReader.get())) {
            clearPostBatteryGmsWatch();
            return;
        }
        Boolean listedNow = gmsListedReader.get();
        if (listedNow == null) {
            if (postBatteryRetryUntilElapsed == 0L) {
                postBatteryRetryUntilElapsed = now + POST_BATTERY_UNKNOWN_RETRY_WINDOW_MS;
                connectionHandler.removeCallbacks(postBatteryRetryExpiryRunnable);
                connectionHandler.postDelayed(postBatteryRetryExpiryRunnable, POST_BATTERY_UNKNOWN_RETRY_WINDOW_MS);
                PushRuntime.refresh(this);
                return;
            }
            return;
        }
        clearPostBatteryGmsWatch();
        if (Boolean.FALSE.equals(listedNow)) {
            PushRuntime.refresh(this);
            showPostBatteryGmsResetToast(POST_BATTERY_TOAST_DURATION_MS, false, false, false, true);
        }
    }

    private void dismissPostBatteryGmsResetToast() {
        postBatteryToastGeneration++;
        postBatteryToastSheet = null;
        postBatteryToastRemainingMs = 0L;
        postBatteryToastNoAutoTimeout = false;
        if (activePostBatteryGmsToast != null) {
            VigilToast toast = activePostBatteryGmsToast;
            activePostBatteryGmsToast = null;
            toast.dismissImmediate();
        }
    }

    private static int postBatteryToastActionLabelRes(GmsFreezeGuardUiModel.QuickActionMode mode) {
        if (mode == GmsFreezeGuardUiModel.QuickActionMode.ADDING) {
            return R.string.gms_guard_adding_button;
        }
        if (mode == GmsFreezeGuardUiModel.QuickActionMode.CONNECTING) {
            return R.string.shizuku_connecting;
        }
        if (mode == GmsFreezeGuardUiModel.QuickActionMode.ADD_IN_PLACE) {
            return R.string.gms_guard_reset_alert_quick_action;
        }
        return R.string.gms_guard_reset_alert_action;
    }

    private void syncPostBatteryGmsResetToastAction() {
        VigilToast toast = activePostBatteryGmsToast;
        if (toast == null || !toast.isShowing()) return;
        View root = toast.getView();
        if (root == null) return;
        View actionView = root.findViewById(R.id.vigilToastAction);
        if (!(actionView instanceof TextView actionBtn)) return;
        GmsFreezeGuardUiModel.QuickActionEvaluation quickAction = evaluateCurrentPostBatteryQuickAction();
        actionBtn.setText(postBatteryToastActionLabelRes(quickAction.mode()));
        actionBtn.setEnabled(quickAction.enabled());
        actionBtn.setAlpha(quickAction.enabled() ? 1f : 0.48f);
    }

    private void showPostBatteryGmsResetToast(
            long durationMs,
            boolean noAutoTimeout,
            boolean exactMigrationDuration,
            boolean forceRoot,
            boolean animateEnter) {
        if (isFinishing() || isDestroyed()) return;
        dismissPostBatteryGmsResetToast();
        final BottomSheetDialog targetSheet = forceRoot ? null : activeAppSheet;
        final GmsFreezeGuardUiModel.QuickActionEvaluation initialQuickAction =
                evaluateCurrentPostBatteryQuickAction();
        final VigilToast[] holder = {null};
        VigilToast.Builder builder = VigilToast.builder(targetSheet, this)
                .setMessage(R.string.gms_guard_reset_alert_message)
                .setTone(VigilToast.Tone.WARNING)
                .setBottomAnchor(ui(R.id.bottomNav))
                .setAnimateEnter(animateEnter)
                .setAction(postBatteryToastActionLabelRes(initialQuickAction.mode()), v -> {
                    postBatteryToastGeneration++;
                    postBatteryToastActionConsumed = true;
                    postBatteryToastSheet = null;
                    postBatteryToastRemainingMs = 0L;
                    postBatteryToastNoAutoTimeout = false;
                    if (activePostBatteryGmsToast == holder[0]) {
                        activePostBatteryGmsToast = null;
                    }
                    if (isFinishing() || isDestroyed()) return;
                    if (!GmsFreezeGuard.isHyperOsDevice() || !Boolean.TRUE.equals(gmsAvailableReader.get())) {
                        renderConnection();
                        return;
                    }
                    Boolean listedNow = gmsListedReader.get();
                    if (Boolean.TRUE.equals(listedNow)) {
                        AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "already_listed");
                        renderConnection();
                        showSheetMessage(getString(R.string.gms_guard_repair_already_listed), VigilToast.Tone.INFO);
                        return;
                    }
                    if (listedNow == null) {
                        renderConnection();
                        return;
                    }
                    GmsFreezeGuardUiModel.QuickActionEvaluation liveQuick =
                            evaluateCurrentPostBatteryQuickAction();
                    if (!liveQuick.enabled()) {
                        renderConnection();
                        return;
                    }
                    if (activeAppSheet != null && activeAppSheet.isShowing()) {
                        activeAppSheet.dismiss();
                    }
                    if (liveQuick.mode() == GmsFreezeGuardUiModel.QuickActionMode.ADD_IN_PLACE) {
                        AnalyticsRuntime.recordSettingsShortcutClick(
                                this, "gms_unrestricted_quick_add", "post_battery_snackbar", null, null);
                        onGmsGuardAddClicked(GmsGuardDialogOrigin.POST_BATTERY_SNACKBAR);
                        return;
                    }
                    AnalyticsRuntime.recordSettingsShortcutClick(
                            this, "gms_unrestricted_card", "post_battery_snackbar", null, null);
                    openGmsGuardSettingsCard("post_battery_gms_alert");
                })
                .setCallback(new VigilToast.Callback() {
                    @Override
                    public void onDismissed(VigilToast dismissedToast, VigilToast.DismissReason reason) {
                        if (activePostBatteryGmsToast == dismissedToast) {
                            activePostBatteryGmsToast = null;
                            if (reason == VigilToast.DismissReason.DETACHED) {
                                postBatteryToastRemainingMs = dismissedToast.getRemainingDurationMs();
                                postBatteryToastNoAutoTimeout = dismissedToast.isNoAutoTimeout();
                            } else {
                                postBatteryToastSheet = null;
                                postBatteryToastRemainingMs = 0L;
                                postBatteryToastNoAutoTimeout = false;
                            }
                        }
                    }
                });
        if (exactMigrationDuration) {
            builder.setExactDurationForMigration(durationMs, noAutoTimeout);
        } else {
            builder.setDurationMs((int) Math.max(1_500L, Math.min(Integer.MAX_VALUE - 1L, durationMs)));
        }
        VigilToast toast = builder.show();
        if (toast == null) return;
        holder[0] = toast;
        activePostBatteryGmsToast = toast;
        postBatteryToastSheet = toast.isHostedInDialog() ? targetSheet : null;
        postBatteryToastActionConsumed = false;
        postBatteryToastRemainingMs = toast.getRemainingDurationMs();
        postBatteryToastNoAutoTimeout = toast.isNoAutoTimeout();
        syncPostBatteryGmsResetToastAction();
    }

    private void openGmsGuardSettingsCard() {
        openGmsGuardSettingsCard("env_shortcut");
    }

    private void openGmsGuardSettingsCard(String analyticsSource) {
        selectTab(R.id.nav_settings, analyticsSource);
        scrollSettingsCardIntoView(R.id.gmsGuardCard);
    }

    private void scrollSettingsCardIntoView(int cardId) {
        NestedScrollView scroll = ui(R.id.settingsScroll);
        View card = ui(cardId);
        if (scroll == null || card == null) return;
        Runnable scrollIntoView = () -> {
            if (!isFinishing() && !isDestroyed() && card.isShown() && card.getHeight() > 0) {
                card.requestRectangleOnScreen(
                        new android.graphics.Rect(0, 0, card.getWidth(), card.getHeight()), false);
            }
        };
        if (card.getHeight() > 0) {
            scroll.post(scrollIntoView);
        } else {
            card.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
                @Override public void onGlobalLayout() {
                    if (card.getViewTreeObserver().isAlive()) {
                        card.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                    }
                    scroll.post(scrollIntoView);
                }
            });
        }
    }

    private static void reportGmsGuardOutcome(
            Context app, GmsFreezeGuard.Outcome outcome, GmsGuardDialogOrigin origin) {
        if (app != null && outcome != null) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(
                    app, "execute", outcome.name().toLowerCase(Locale.ROOT));
        }
        pendingGmsGuardOutcome = outcome;
        pendingGmsGuardOrigin = origin != null ? origin : GmsGuardDialogOrigin.SETTINGS;
        MainActivity activity = tileFeedbackActivity.get();
        if (activity != null) activity.showPendingGmsGuardFeedback();
    }

    private void showPendingGmsGuardFeedback() {
        if (pendingGmsGuardOutcome == null || !resumed || isFinishing() || isDestroyed()) return;
        GmsFreezeGuard.Outcome outcome = pendingGmsGuardOutcome;
        GmsGuardDialogOrigin outcomeOrigin = pendingGmsGuardOrigin != null
                ? pendingGmsGuardOrigin
                : GmsGuardDialogOrigin.SETTINGS;
        pendingGmsGuardOutcome = null;
        pendingGmsGuardOrigin = GmsGuardDialogOrigin.SETTINGS;
        activeGmsGuardFlowOrigin = GmsGuardDialogOrigin.SETTINGS;
        renderConnection();
        switch (outcome) {
            case RESTORED:
                message(getString(R.string.gms_guard_repair_done), VigilToast.Tone.SUCCESS);
                break;
            case RESTORED_CLEANUP_INCOMPLETE:
                message(getString(R.string.gms_guard_repair_done_cleanup_warning), VigilToast.Tone.WARNING);
                break;
            case ALREADY_LISTED:
                message(getString(R.string.gms_guard_repair_already_listed), VigilToast.Tone.INFO);
                break;
            case ALREADY_LISTED_CLEANUP_INCOMPLETE:
                message(getString(R.string.gms_guard_already_listed_cleanup_warning), VigilToast.Tone.WARNING);
                break;
            case LIST_UNAVAILABLE:
                message(getString(R.string.gms_guard_list_unavailable), VigilToast.Tone.ERROR);
                break;
            case SHIZUKU_UNAVAILABLE:
                shizukuInstalled = ShizukuBridge.isInstalled(this);
                GmsGuardDialogOrigin fallbackOrigin = outcomeOrigin.offerSettingsShortcut
                        ? outcomeOrigin
                        : (selectedTabId != R.id.nav_settings
                                ? GmsGuardDialogOrigin.ENVIRONMENT
                                : GmsGuardDialogOrigin.SETTINGS);
                if (shizukuInstalled) showShizukuStoppedForGuardDialog(fallbackOrigin);
                else showShizukuRequiredForGuardDialog(fallbackOrigin);
                break;
            case SHIZUKU_UNAUTHORIZED:
                message(getString(R.string.gms_guard_shizuku_auth_denied), VigilToast.Tone.WARNING);
                break;
            case GMS_UNAVAILABLE:
                message(getString(R.string.gms_guard_gms_unavailable), VigilToast.Tone.ERROR);
                break;
            case WRITE_FAILED_CLEANUP_INCOMPLETE:
                message(getString(R.string.gms_guard_repair_failed_cleanup_warning), VigilToast.Tone.ERROR);
                break;
            case WRITE_FAILED:
            default:
                message(getString(R.string.gms_guard_repair_failed), VigilToast.Tone.ERROR);
                break;
        }
    }

    private boolean isDiagnosticGrantBusy() {
        return grantingDiagnosticAccess || ShizukuBridge.isGrantInFlight()
                || ShizukuBridge.isGrantSessionActive() || awaitingShizukuConsent;
    }

    private void onGmsGuardAddClicked(GmsGuardDialogOrigin origin) {
        if (isFinishing() || isDestroyed() || isDiagnosticGrantBusy()
                || GmsFreezeGuard.isAddingInFlight() || ShizukuBridge.isRequestingGuardPermission()) {
            return;
        }
        if (!GmsFreezeGuard.isHyperOsDevice() || !GmsFreezeGuard.isGmsAvailable(this)) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "gms_unavailable");
            renderConnection();
            return;
        }
        Boolean listed = GmsFreezeGuard.readGmsListed(this);
        if (listed == null) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "list_unavailable");
            renderConnection();
            return;
        }
        if (Boolean.TRUE.equals(listed)) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "already_listed");
            renderConnection();
            message(getString(R.string.gms_guard_repair_already_listed), VigilToast.Tone.INFO);
            return;
        }
        activeGmsGuardFlowOrigin = origin;
        shizukuInstalled = ShizukuBridge.isInstalled(this);
        boolean shizukuRunning = ShizukuBridge.isRunning();
        if (!shizukuRunning && !isShizukuInstalledNow() && !ShizukuBridge.isBinderAlive()) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "shizuku_not_installed");
            showShizukuRequiredForGuardDialog(origin);
            return;
        }
        if (!shizukuRunning) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "shizuku_stopped");
            showShizukuStoppedForGuardDialog(origin);
            return;
        }
        showGmsGuardConsentDialog(origin);
    }

    void showGmsGuardAdbDialog() {
        if (isFinishing() || isDestroyed() || isDiagnosticGrantBusy()
                || GmsFreezeGuard.isAddingInFlight() || ShizukuBridge.isRequestingGuardPermission()) {
            return;
        }
        if (!GmsFreezeGuard.isHyperOsDevice() || !GmsFreezeGuard.isGmsAvailable(this)) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "gms_unavailable");
            renderConnection();
            return;
        }
        Boolean listed = GmsFreezeGuard.readGmsListed(this);
        if (listed == null) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "list_unavailable");
            renderConnection();
            return;
        }
        if (Boolean.TRUE.equals(listed)) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "precheck", "already_listed");
            renderConnection();
            message(getString(R.string.gms_guard_repair_already_listed), VigilToast.Tone.INFO);
            return;
        }
        AnalyticsRuntime.recordGmsUnrestrictedAction(this, "adb", "dialog_opened");
        if (activeGmsGuardShizukuDialog != null && activeGmsGuardShizukuDialog.isShowing()) {
            activeGmsGuardShizukuDialog.dismiss();
        }
        if (activeGmsGuardAdbDialog != null && activeGmsGuardAdbDialog.isShowing()) {
            activeGmsGuardAdbDialog.dismiss();
        }
        int userId = DiagnosticGrantTarget.userForUid(android.os.Process.myUid());
        String command = DiagnosticGrantTarget.adbGmsGuardCommand(userId);
        View content = LayoutInflater.from(this).inflate(R.layout.dialog_adb_grant, null);
        ((TextView) content.findViewById(R.id.adbGrantGuideText)).setText(R.string.gms_guard_adb_guide);
        ((TextView) content.findViewById(R.id.adbGrantCommands)).setText(command);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.gms_guard_adb_title)
                .setView(content)
                .setPositiveButton(R.string.adb_grant_copy, null)
                .setNeutralButton(R.string.adb_grant_share, (d, which) -> {
                    AnalyticsRuntime.recordGmsUnrestrictedAction(this, "adb", "commands_shared");
                    Intent send = new Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.gms_guard_adb_title))
                            .putExtra(Intent.EXTRA_TEXT, command);
                    try {
                        startActivity(Intent.createChooser(send, getString(R.string.gms_guard_adb_title)));
                        UpdateRuntime.notifyOutboundNavigation();
                    } catch (RuntimeException ignored) {
                        message(getString(R.string.page_missing), VigilToast.Tone.ERROR);
                    }
                })
                .setNegativeButton(R.string.about_close_action, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (activeGmsGuardAdbDialog == dialog) activeGmsGuardAdbDialog = null;
            if (!isFinishing() && !isDestroyed()) renderConnection();
        });
        activeGmsGuardAdbDialog = dialog;
        dialog.show();
        Button copyButton = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (copyButton != null) {
            copyButton.setOnClickListener(v -> {
                if (copyTextToClipboard(getString(R.string.gms_guard_adb_title), command)) {
                    AnalyticsRuntime.recordGmsUnrestrictedAction(this, "adb", "commands_copied");
                    dialog.dismiss();
                    message(getString(R.string.gms_guard_adb_copied), VigilToast.Tone.SUCCESS);
                } else {
                    message(getString(R.string.adb_grant_copy_failed), VigilToast.Tone.ERROR);
                }
            });
        }
    }

    private void showGmsGuardConsentDialog(GmsGuardDialogOrigin origin) {
        if (isFinishing() || isDestroyed()) return;
        if (activeGmsGuardConsentDialog != null && activeGmsGuardConsentDialog.isShowing()) {
            return;
        }
        activeGmsGuardFlowOrigin = origin;
        final boolean[] cancelledRecorded = {false};
        Runnable onCancelled = () -> {
            if (!cancelledRecorded[0]) {
                cancelledRecorded[0] = true;
                activeGmsGuardFlowOrigin = GmsGuardDialogOrigin.SETTINGS;
                AnalyticsRuntime.recordGmsUnrestrictedAction(this, "consent", "cancelled");
            }
            renderConnection();
        };
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.gms_guard_consent_title)
                .setMessage(R.string.gms_guard_consent_body)
                .setPositiveButton(R.string.gms_guard_consent_confirm,
                        (d, which) -> onGmsGuardConsentConfirmed(origin))
                .setNegativeButton(R.string.cancel_action, (d, which) -> onCancelled.run())
                .setOnCancelListener(d -> onCancelled.run())
                .create();
        dialog.setOnDismissListener(d -> {
            if (activeGmsGuardConsentDialog == dialog) {
                activeGmsGuardConsentDialog = null;
            }
        });
        activeGmsGuardConsentDialog = dialog;
        dialog.show();
    }

    private void onGmsGuardConsentConfirmed(GmsGuardDialogOrigin origin) {
        if (isFinishing() || isDestroyed() || isDiagnosticGrantBusy()) return;
        if (!GmsFreezeGuard.isHyperOsDevice() || !GmsFreezeGuard.isGmsAvailable(this)) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "consent", "gms_unavailable");
            renderConnection();
            return;
        }
        Boolean listed = GmsFreezeGuard.readGmsListed(this);
        if (listed == null) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "consent", "list_unavailable");
            renderConnection();
            return;
        }
        if (Boolean.TRUE.equals(listed)) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "consent", "already_listed");
            renderConnection();
            message(getString(R.string.gms_guard_repair_already_listed), VigilToast.Tone.INFO);
            return;
        }
        activeGmsGuardFlowOrigin = origin;
        shizukuInstalled = ShizukuBridge.isInstalled(this);
        boolean shizukuRunning = ShizukuBridge.isRunning();
        if (!shizukuRunning && !shizukuInstalled && !ShizukuBridge.isBinderAlive()) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "consent", "shizuku_not_installed");
            showShizukuRequiredForGuardDialog(origin);
            return;
        }
        if (!shizukuRunning) {
            AnalyticsRuntime.recordGmsUnrestrictedAction(this, "consent", "shizuku_stopped");
            showShizukuStoppedForGuardDialog(origin);
            return;
        }
        Context app = getApplicationContext();
        ownedGuardPermissionRequestId = GmsFreezeGuard.startConfirmedOneTimeAdd(
                this, outcome -> reportGmsGuardOutcome(app, outcome, origin));
        renderConnection();
    }

    private void openShizukuForGuard(GmsGuardDialogOrigin origin) {
        boolean wasInstalled = shizukuInstalled;
        shizukuInstalled = ShizukuBridge.isInstalled(this);
        if (!shizukuInstalled) {
            if (wasInstalled) renderConnection();
            showShizukuRequiredForGuardDialog(origin);
            return;
        }
        if (!wasInstalled) renderConnection();
        try {
            Intent intent = getPackageManager().getLaunchIntentForPackage(ShizukuBridge.MANAGER_PACKAGE);
            if (intent != null) {
                startActivity(intent);
                UpdateRuntime.notifyOutboundNavigation();
                return;
            }
        } catch (RuntimeException ignored) { }
        message(getString(R.string.shizuku_open_failed), VigilToast.Tone.WARNING);
    }

    private void showShizukuRequiredForGuardDialog(GmsGuardDialogOrigin origin) {
        showGmsGuardShizukuDialog(
                1,
                R.string.shizuku_not_installed_title,
                R.string.gms_guard_shizuku_missing_message,
                R.string.shizuku_get_action,
                this::openShizukuDownloadPage,
                origin);
    }

    private void showShizukuStoppedForGuardDialog(GmsGuardDialogOrigin origin) {
        showGmsGuardShizukuDialog(
                2,
                R.string.gms_guard_shizuku_stopped_title,
                R.string.gms_guard_shizuku_stopped_message,
                R.string.gms_guard_action_open_shizuku,
                () -> openShizukuForGuard(origin),
                origin);
    }

    private void showGmsGuardShizukuDialog(
            int kind,
            int titleRes,
            int messageRes,
            int positiveLabelRes,
            Runnable positiveAction,
            GmsGuardDialogOrigin origin) {
        if (isFinishing() || isDestroyed()) return;
        if (activeGmsGuardShizukuDialog != null && activeGmsGuardShizukuDialog.isShowing()) {
            activeGmsGuardShizukuDialog.dismiss();
        }
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(titleRes)
                .setMessage(messageRes)
                .setPositiveButton(positiveLabelRes, (d, which) -> positiveAction.run())
                .setNegativeButton(R.string.about_close_action, null);
        if (origin.offerSettingsShortcut && selectedTabId != R.id.nav_settings) {
            builder.setNeutralButton(R.string.gms_guard_action_open_settings, (d, which) -> {
                AnalyticsRuntime.recordSettingsShortcutClick(
                        this, "gms_unrestricted_card", origin.analyticsSurface, null, null);
                openGmsGuardSettingsCard(origin.tabAnalyticsSource);
            });
        }
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            if (activeGmsGuardShizukuDialog == dialog) {
                activeGmsGuardShizukuDialog = null;
                activeGmsGuardShizukuDialogKind = 0;
            }
        });
        activeGmsGuardShizukuDialog = dialog;
        activeGmsGuardShizukuDialogKind = kind;
        dialog.show();
    }

    private int guardToneDotColor(View anchor, GmsFreezeGuardUiModel.Tone tone) {
        if (tone == GmsFreezeGuardUiModel.Tone.OK) return statusOkColor();
        if (tone == GmsFreezeGuardUiModel.Tone.ADVISORY) {
            return MaterialColors.getColor(anchor, androidx.appcompat.R.attr.colorPrimary);
        }
        if (tone == GmsFreezeGuardUiModel.Tone.ANOMALY) {
            return MaterialColors.getColor(anchor, androidx.appcompat.R.attr.colorError);
        }
        return MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorOutline);
    }

    private void syncUpdateFlowDialogs(UpdateFlowController controller) {
        activeUpdateDialog = controller.activeUpdateDialog;
        activeDownloadDialog = controller.activeDownloadDialog;
        activeInstallPermissionDialog = controller.activeInstallPermissionDialog;
        activeDownloadErrorDialog = controller.activeDownloadErrorDialog;
        activeInstallErrorDialog = controller.activeInstallErrorDialog;
    }

    private void maybePresentPendingAutoUpdatePrompt() {
        if (!resumed || awaitingRecreate || isFinishing() || isDestroyed()) {
            return;
        }
        UpdateRuntime.PendingPrompt pending = UpdateRuntime.peekPendingAutoPrompt();
        if (pending == null) {
            return;
        }
        if (!canPresentAutoUpdateDialog()) {
            UpdateRuntime.consumePendingAutoPrompt(pending.sessionId);
            return;
        }
        UpdateRuntime.PendingPrompt claimed = UpdateRuntime.claimPendingAutoPrompt();
        if (claimed != null) {
            updateFlow.showUpdateDialog(claimed.release, true);
        }
    }

    private boolean canPresentAutoUpdateDialog() {
        if (!resumed || awaitingRecreate || isFinishing() || isDestroyed()) return false;
        if (updateFlow != null && updateFlow.hasActiveDialogOrWork()) return false;
        if (logExport != null && logExport.hasActiveDialogOrWork()) return false;
        if (isDialogShowing(shizukuConsentDialog)
                || isDialogShowing(activeShizukuMissingDialog)
                || isDialogShowing(activeAdbGrantDialog)
                || isDialogShowing(activeLockHelpDialog)
                || isDialogShowing(activeGmsGuardConsentDialog)
                || isDialogShowing(activeGmsGuardShizukuDialog)
                || isDialogShowing(activeGmsGuardAdbDialog)
                || isDialogShowing(activeEnvInfoDialog)) {
            return false;
        }
        if (activeAppSheet != null && activeAppSheet.isShowing()) return false;
        return !isDiagnosticGrantBusy()
                && !GmsFreezeGuard.isAddingInFlight()
                && !ShizukuBridge.isRequestingGuardPermission();
    }

    private static boolean isDialogShowing(AlertDialog dialog) {
        return dialog != null && dialog.isShowing();
    }

    void renderUpdateIndicators() {
        UpdateChecker.ReleaseInfo available = UpdateRuntime.availableUpdate();
        boolean hasUpdate = available != null;
        boolean gmsUnlisted = lastEnvEval != null && lastEnvEval.needsGmsGuardAttention();

        BottomNavigationView nav = ui(R.id.bottomNav);
        if (nav != null) {
            UpdateRuntime.SettingsBadgeKind kind =
                    UpdateRuntime.resolveSettingsBadge(gmsUnlisted, hasUpdate);
            if (kind == UpdateRuntime.SettingsBadgeKind.NONE) {
                nav.removeBadge(R.id.nav_settings);
            } else {
                BadgeDrawable badge = nav.getOrCreateBadge(R.id.nav_settings);
                badge.clearNumber();
                String a11y;
                if (kind == UpdateRuntime.SettingsBadgeKind.BOTH) {
                    a11y = getString(R.string.nav_settings_combined_badge_a11y, available.tagName);
                } else if (kind == UpdateRuntime.SettingsBadgeKind.UPDATE_AVAILABLE) {
                    a11y = getString(R.string.nav_settings_update_badge_a11y, available.tagName);
                } else {
                    a11y = getString(R.string.nav_settings_badge_a11y);
                }
                badge.setContentDescriptionNumberless(a11y);
                badge.setVisible(true);
            }
        }

        View aboutDot = ui(R.id.aboutUpdateDot);
        if (aboutDot != null) {
            aboutDot.setVisibility(hasUpdate ? View.VISIBLE : View.GONE);
        }
        View aboutCard = ui(R.id.aboutCard);
        if (aboutCard != null) {
            ViewCompat.setStateDescription(aboutCard,
                    hasUpdate ? getString(R.string.nav_settings_update_badge_a11y, available.tagName) : null);
        }
    }

    private static CharSequence formatStyledGmsGuardStatus(View anchor, String plainStatus, boolean highlightPrefix) {
        if (!highlightPrefix || plainStatus.isEmpty()) {
            return plainStatus;
        }
        int sep = plainStatus.indexOf(" · ");
        int end = sep > 0 ? sep : plainStatus.length();
        SpannableStringBuilder styled = new SpannableStringBuilder(plainStatus);
        int errorColor = MaterialColors.getColor(anchor, androidx.appcompat.R.attr.colorError);
        styled.setSpan(new ForegroundColorSpan(errorColor), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return styled;
    }

    private void renderGmsGuardSettings(boolean romSupported, boolean gmsAvailable, Boolean gmsListed) {
        renderUpdateIndicators();

        boolean addingInFlight = GmsFreezeGuard.isAddingInFlight();
        boolean requestingPermission = ShizukuBridge.isRequestingGuardPermission();
        if (ownedGuardPermissionRequestId != 0L
                && !ShizukuBridge.isRequestingGuardPermission(ownedGuardPermissionRequestId)) {
            ownedGuardPermissionRequestId = 0L;
        }
        boolean shizukuRunning = ShizukuBridge.isRunning();
        boolean installedNow = isShizukuInstalledNow();
        boolean hasShizuku = installedNow || shizukuRunning || ShizukuBridge.isBinderAlive();

        if (!Boolean.FALSE.equals(gmsListed)) {
            if (activeGmsGuardConsentDialog != null && activeGmsGuardConsentDialog.isShowing()) {
                activeGmsGuardConsentDialog.dismiss();
            }
            if (activeGmsGuardShizukuDialog != null && activeGmsGuardShizukuDialog.isShowing()) {
                activeGmsGuardShizukuDialog.dismiss();
            }
            if (activeGmsGuardAdbDialog != null && activeGmsGuardAdbDialog.isShowing()) {
                activeGmsGuardAdbDialog.dismiss();
            }
            if (Boolean.TRUE.equals(gmsListed)) {
                dismissPostBatteryGmsResetToast();
            }
        } else {
            syncPostBatteryGmsResetToastAction();
            if (activeGmsGuardShizukuDialog != null && activeGmsGuardShizukuDialog.isShowing()) {
                if ((activeGmsGuardShizukuDialogKind == 1 && hasShizuku)
                        || (activeGmsGuardShizukuDialogKind == 2 && (shizukuRunning || !hasShizuku))) {
                    activeGmsGuardShizukuDialog.dismiss();
                }
            }
        }

        if (settingsTab == null) return;
        View card = ui(R.id.gmsGuardCard);
        View statusDot = ui(R.id.gmsGuardStatusDot);
        TextView statusView = ui(R.id.gmsGuardStatusText);
        MaterialButton addBtn = ui(R.id.gmsGuardAddBtn);
        MaterialButton adbBtn = ui(R.id.gmsGuardAdbBtn);
        View divider = ui(R.id.gmsGuardDivider);
        View noteView = ui(R.id.gmsGuardNoteText);
        GmsFreezeGuardUiModel.Evaluation eval = GmsFreezeGuardUiModel.evaluate(new GmsFreezeGuardUiModel.Input(
                romSupported,
                gmsAvailable,
                gmsListed,
                addingInFlight,
                requestingPermission,
                hasShizuku,
                shizukuRunning));

        card.setVisibility(eval.cardVisible() ? View.VISIBLE : View.GONE);
        if (!eval.cardVisible()) return;

        statusDot.setBackgroundTintList(ColorStateList.valueOf(guardToneDotColor(statusDot, eval.statusTone())));
        String plainStatus = formatGmsGuardStatus(eval.statusKind());
        boolean wantErrorSpan = eval.statusTone() == GmsFreezeGuardUiModel.Tone.ANOMALY;
        CharSequence currentText = statusView.getText();
        boolean hasErrorSpan = currentText instanceof Spanned
                && ((Spanned) currentText).getSpans(0, currentText.length(), ForegroundColorSpan.class).length > 0;
        if (!android.text.TextUtils.equals(currentText, plainStatus) || hasErrorSpan != wantErrorSpan) {
            statusView.setText(formatStyledGmsGuardStatus(statusView, plainStatus, wantErrorSpan));
        }

        boolean showButton = eval.buttonState() != GmsFreezeGuardUiModel.ButtonState.HIDDEN;
        boolean actionsEnabled = eval.buttonState() == GmsFreezeGuardUiModel.ButtonState.ADD_IDLE
                && !isDiagnosticGrantBusy();
        addBtn.setVisibility(showButton ? View.VISIBLE : View.GONE);
        adbBtn.setVisibility(showButton ? View.VISIBLE : View.GONE);
        if (showButton) {
            int labelRes = eval.buttonState() == GmsFreezeGuardUiModel.ButtonState.ADDING
                    ? R.string.gms_guard_adding_button
                    : eval.buttonState() == GmsFreezeGuardUiModel.ButtonState.CONNECTING
                            ? R.string.shizuku_connecting
                            : R.string.gms_guard_add_action;
            addBtn.setText(labelRes);
            addBtn.setEnabled(actionsEnabled);
            adbBtn.setEnabled(actionsEnabled);
        }

        boolean showNote = eval.showPitfallNote();
        divider.setVisibility(showNote ? View.VISIBLE : View.GONE);
        noteView.setVisibility(showNote ? View.VISIBLE : View.GONE);
    }

    private String formatGmsGuardStatus(GmsFreezeGuardUiModel.StatusKind kind) {
        switch (kind) {
            case GMS_UNAVAILABLE: return getString(R.string.gms_guard_gms_unavailable);
            case LIST_UNAVAILABLE: return getString(R.string.gms_guard_list_unavailable);
            case PROTECTED: return getString(R.string.gms_guard_status_protected);
            case ADDING: return getString(R.string.gms_guard_repairing);
            case UNLISTED_SHIZUKU_NOT_RUNNING: return getString(R.string.gms_guard_status_unlisted_shizuku_stopped);
            case UNLISTED_SHIZUKU_MISSING: return getString(R.string.gms_guard_status_unlisted_no_shizuku);
            case CONNECTING_SHIZUKU: return getString(R.string.shizuku_grant_connect_first);
            case UNLISTED_SHIZUKU_READY:
            case HIDDEN_UNSUPPORTED_ROM:
            default:
                return getString(R.string.gms_guard_status_unlisted);
        }
    }

    private void renderTileSettings() {
        if (settingsTab == null) return;
        boolean added = DiagnosticPreferences.isQuickSettingsTileAdded(this);
        ui(R.id.addTileBtn).setVisibility(added ? View.GONE : View.VISIBLE);
        ui(R.id.tileAddedStatus).setVisibility(added ? View.VISIBLE : View.GONE);
    }

    private void addTile() {
        Context app = getApplicationContext();
        try {
            StatusBarManager statusBar = app.getSystemService(StatusBarManager.class);
            if (statusBar != null) {
                statusBar.requestAddTileService(new ComponentName(this, GuardTileService.class),
                        getString(R.string.app_name), Icon.createWithResource(this, R.drawable.ic_guard_tile),
                        app.getMainExecutor(), result -> onTileAddResult(app, result));
                return;
            }
        } catch (RuntimeException ignored) { }
        AnalyticsRuntime.recordTileAction(app, "add_failed", "na", null);
        reportTileFeedback(R.string.tile_add_failed);
    }

    static void onTileAddResult(Context app, int result) {
        int feedback;
        String action;
        if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED) {
            DiagnosticPreferences.setQuickSettingsTileAdded(app, true);
            feedback = R.string.tile_added_to_quick_settings;
            action = "add_added";
        } else if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
            DiagnosticPreferences.setQuickSettingsTileAdded(app, true);
            feedback = R.string.tile_added_to_quick_settings;
            action = "add_already_added";
        } else if (result == StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS) {
            feedback = R.string.tile_add_in_progress;
            action = "add_in_progress";
        } else if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED) {
            feedback = R.string.tile_add_failed;
            action = "add_not_added";
        } else {
            feedback = R.string.tile_add_failed;
            action = "add_failed";
        }
        AnalyticsRuntime.recordTileAction(app, action, "na", null);
        reportTileFeedback(feedback);
    }

    private static void reportTileFeedback(int feedback) {
        pendingTileFeedback = feedback;
        MainActivity activity = tileFeedbackActivity.get();
        if (activity != null) activity.showPendingTileFeedback();
    }

    private void showPendingTileFeedback() {
        if (pendingTileFeedback == 0 || !resumed || isFinishing() || isDestroyed()) return;
        int feedback = pendingTileFeedback;
        pendingTileFeedback = 0;
        renderTileSettings();
        VigilToast.Tone tone = feedback == R.string.tile_added_to_quick_settings
                ? VigilToast.Tone.SUCCESS
                : feedback == R.string.tile_add_in_progress
                        ? VigilToast.Tone.INFO
                        : VigilToast.Tone.WARNING;
        message(getString(feedback), tone);
    }

    private RecyclerView.ItemDecoration edgeSpacingDecoration(int topPx, int bottomPx) {
        return new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(android.graphics.Rect outRect, View view, RecyclerView parent, RecyclerView.State state) {
                int position = parent.getChildAdapterPosition(view);
                if (position == RecyclerView.NO_POSITION) return;
                if (position == 0 && topPx > 0) outRect.top = topPx;
                if (position == state.getItemCount() - 1 && bottomPx > 0) outRect.bottom = bottomPx;
            }
        };
    }

    private int dp(int n) { return (int) (n * getResources().getDisplayMetrics().density + .5f); }
    private void setTopMarginDp(View view, int marginDp) {
        ViewGroup.LayoutParams raw = view.getLayoutParams();
        if (raw instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
            int px = dp(marginDp);
            if (lp.topMargin != px) {
                lp.topMargin = px;
                view.setLayoutParams(lp);
            }
        }
    }
    private void recordPendingAppOpenIfNeeded() {
        String entry = pendingLaunchAppOpenRecord ? pendingLaunchEntry : "launcher";
        boolean external = pendingLaunchAppOpenRecord && pendingLaunchExternal;
        pendingLaunchAppOpenRecord = false;
        LocaleList locales = getResources().getConfiguration().getLocales();
        Locale primaryLocale = locales.isEmpty() ? Locale.getDefault() : locales.get(0);
        Boolean gmsAvailable = lastEnvPolicy != null ? lastEnvPolicy.gmsAvailable()
                : PushRuntime.policySnapshot.systemPolicy().gmsAvailable();
        AnalyticsRuntime.recordAppOpen(
                this,
                entry,
                external,
                primaryLocale,
                ThemeHelper.getMode(this),
                ThemeHelper.isDark(this),
                DirectGmsAccess.isReady(this),
                gmsAvailable,
                DiagnosticPreferences.isQuickSettingsTileAdded(this));
    }

    private void scheduleDiagnosticSnapshotFallbackIfNeeded() {
        connectionHandler.removeCallbacks(diagnosticSnapshotFallbackRunnable);
        if (!AnalyticsRuntime.canRecord(this)) return;
        if (!AnalyticsRuntime.hasRecordedDiagnosticSnapshotForCurrentSession()) {
            connectionHandler.postDelayed(diagnosticSnapshotFallbackRunnable, 8_000L);
        }
    }

    private void maybeRecordDiagnosticSnapshot(boolean force) {
        if (!AnalyticsRuntime.canRecord(this)) return;
        if (AnalyticsRuntime.hasRecordedDiagnosticSnapshotForCurrentSession()) return;
        boolean ownAccess = DirectGmsAccess.isReady(this);
        EnhancedStatus.Snapshot enhanced = EnhancedRuntime.snapshot(this);
        EnhancedStatus.Result currentFcm = enhanced.currentResult(SystemClock.elapsedRealtime());
        boolean enhancedSettled = !ownAccess
                || (currentFcm != EnhancedStatus.Result.NOT_CHECKED
                        && currentFcm != EnhancedStatus.Result.CHECKING);
        boolean envSettled = lastEnvProbeState != null
                && lastEnvProbeState != NetworkProbe.State.NOT_CHECKED
                && lastEnvEval != null
                && lastEnvEval.badgeState() != EnvironmentUiModel.BadgeState.CHECKING
                && lastEnvPolicyRevision > 0;
        Set<String> chosen = DiagnosticPreferences.selected(this);
        boolean watchedRowsIncomplete = !appsLoaded
                || ((rows == lastScannedRowsRef)
                        && !rowsCoverAllCatalog
                        && hasMissingWatchedRow(apps, rows, chosen));
        if (!force) {
            if (watchedRowsIncomplete || PushRuntime.busy() || PushRuntime.isDiagnosticsBusy()
                    || !enhancedSettled || !envSettled) {
                return;
            }
        }
        connectionHandler.removeCallbacks(diagnosticSnapshotFallbackRunnable);
        int attentionCount;
        if (watchedRowsIncomplete && !chosen.isEmpty()) {
            attentionCount = -1;
        } else {
            attentionCount = 0;
            Set<String> seen = new HashSet<>();
            for (AppDiagnostics row : rows) {
                if (chosen.contains(row.app.packageName) && seen.add(row.app.packageName)) {
                    if (row.needsAttention()) attentionCount++;
                }
            }
        }
        SystemPushPolicy policy = lastEnvPolicy != null
                ? lastEnvPolicy : PushRuntime.policySnapshot.systemPolicy();
        boolean romSupported = GmsFreezeGuard.isHyperOsDevice();
        Boolean gmsListed = romSupported && policy != null && Boolean.TRUE.equals(policy.gmsAvailable())
                ? GmsFreezeGuard.readGmsListed(this) : null;
        AnalyticsRuntime.recordDiagnosticSnapshot(
                this,
                ownAccess,
                enhanced,
                lastEnvProbeState,
                policy,
                romSupported,
                gmsListed,
                lastEnvEval,
                chosen.size(),
                attentionCount);
    }

    private void recordReconnectAnalytics(String source) {
        boolean ownAccess = DirectGmsAccess.isReady(this);
        EnhancedStatus.Result current = EnhancedRuntime.snapshot(this)
                .currentResult(SystemClock.elapsedRealtime());
        boolean rateLimited = !DiagnosticPreferences.canRequestNow(this);
        AnalyticsRuntime.recordReconnectClick(
                this,
                source,
                ownAccess,
                current,
                NetworkProbe.online(this),
                rateLimited);
    }

    private void scheduleDisconnectGuidanceVisibilityCheck() {
        if (!resumed || selectedTabId != R.id.nav_connection || guidancePreDrawScheduled) return;
        View guidanceText = ui(R.id.stabilityGuidanceText);
        if (guidanceText == null || guidanceText.getVisibility() != View.VISIBLE) return;
        guidancePreDrawScheduled = true;
        androidx.core.view.OneShotPreDrawListener.add(guidanceText, () -> {
            guidancePreDrawScheduled = false;
            if (!isDestroyed()) {
                maybeRecordDisconnectGuidanceView(lastRenderedEnhancedStatus != null
                        ? lastRenderedEnhancedStatus : EnhancedRuntime.snapshot(this));
            }
        });
    }

    private void maybeRecordDisconnectGuidanceView(EnhancedStatus.Snapshot status) {
        if (!resumed || selectedTabId != R.id.nav_connection || status == null) return;
        View stabilityCard = ui(R.id.stabilityCard);
        View guidanceText = ui(R.id.stabilityGuidanceText);
        if (stabilityCard == null || stabilityCard.getVisibility() != View.VISIBLE
                || guidanceText == null || guidanceText.getVisibility() != View.VISIBLE) {
            return;
        }
        long nowElapsed = SystemClock.elapsedRealtime();
        GmsConnectionState.Stability stability = status.currentStability(nowElapsed);
        DisconnectGuidancePolicy.Kind guidanceKind = DisconnectGuidancePolicy.evaluate(stability);
        if (guidanceKind == DisconnectGuidancePolicy.Kind.HIDDEN
                || disconnectGuidanceRes(guidanceKind) == 0
                || AnalyticsRuntime.hasRecordedDisconnectGuidanceInCurrentSession(guidanceKind)) {
            return;
        }
        View connectionScroll = ui(R.id.connectionScroll);
        if (!isViewVisibleInViewport(connectionScroll, guidanceText)) {
            return;
        }
        AnalyticsRuntime.recordDisconnectGuidanceView(
                this,
                guidanceKind,
                stability,
                status.access == EnhancedStatus.Access.READY,
                status.currentResult(nowElapsed));
    }

    private static boolean isViewVisibleInViewport(View viewport, View target) {
        if (viewport == null || target == null || !target.isShown()) return false;
        if (target.getWidth() <= 0 || target.getHeight() <= 0) return false;
        android.graphics.Rect targetRect = new android.graphics.Rect();
        android.graphics.Rect viewportRect = new android.graphics.Rect();
        if (!target.getGlobalVisibleRect(targetRect) || !viewport.getGlobalVisibleRect(viewportRect)) {
            return false;
        }
        return android.graphics.Rect.intersects(targetRect, viewportRect);
    }

    private void recordAppDetailShortcutClick(String target, AppDiagnostics row) {
        if (row == null || row.app == null) return;
        boolean isWatched = DiagnosticPreferences.selected(this).contains(row.app.packageName);
        AnalyticsRuntime.recordSettingsShortcutClick(
                this, target, "app_detail", isWatched, row.app.declaresFcm);
    }

    private String resolveShizukuState() {
        boolean running = ShizukuBridge.isRunning();
        if (running) {
            return ShizukuBridge.isAuthorized() ? "authorized" : "running_unauthorized";
        }
        boolean installed = ShizukuBridge.installedOverrideForTest != null
                ? ShizukuBridge.installedOverrideForTest
                : shizukuInstalled;
        return installed ? "installed_stopped" : "not_installed";
    }

    private android.app.Dialog topFullScreenDialog() {
        return (activeAppSheet != null && activeAppSheet.isShowing()) ? activeAppSheet : null;
    }

    private void message(String message, VigilToast.Tone tone) {
        VigilToast.builder(topFullScreenDialog(), this)
                .setMessage(message)
                .setTone(tone)
                .setBottomAnchor(ui(R.id.bottomNav))
                .show();
    }
}
