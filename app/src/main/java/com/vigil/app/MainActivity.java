package com.vigil.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.StatusBarManager;
import android.content.*;
import android.content.pm.*;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.view.accessibility.AccessibilityManager;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.Interpolator;
import android.view.animation.LinearInterpolator;
import android.widget.*;
import androidx.appcompat.app.*;
import androidx.core.os.BundleCompat;
import androidx.core.view.*;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.*;
import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.*;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import java.lang.ref.WeakReference;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.*;

/** Permission-free checks first; optional app-owned diagnostic reads are explicitly attributed. */
public class MainActivity extends AppCompatActivity {
    private static final String STATE_SELECTED_TAB = "selected_tab";
    private static final String STATE_RECONNECT_ROW_VISIBLE = "reconnect_row_visible";
    private static final String TAB_CONNECTION = "connection";
    private static final String TAB_APPS = "apps";
    private static final String TAB_SETTINGS = "settings";
    static final long DEFAULT_REFRESH_SUCCESS_DURATION_MS = 2000L;
    static final long DEFAULT_REFRESH_FAILURE_DURATION_MS = 3500L;
    private static final long REFRESH_SPIN_DURATION_MS = 750L;
    private static final long REFRESH_SETTLE_MAX_DURATION_MS = 650L;
    private static final long REFRESH_SINGLE_TURN_DURATION_MS = 500L;
    // The system can return a tile result after the activity that requested it is gone.
    private static WeakReference<MainActivity> tileFeedbackActivity = new WeakReference<>(null);
    private static int pendingTileFeedback;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private List<FcmAppScanner.AppEntry> apps = new ArrayList<>();
    private List<AppDiagnostics> rows = new ArrayList<>();
    private boolean showAll;
    private boolean appsLoaded;
    private int selectedTabId = R.id.nav_connection;
    private boolean syncingBottomNav;
    private Parcelable restoredListState;
    private RecyclerView list;
    AppListAdapter appAdapter;
    AlertDialog shizukuConsentDialog;
    AlertDialog activeShizukuMissingDialog;
    AlertDialog activeAdbGrantDialog;
    AlertDialog activeLockHelpDialog;
    BottomSheetDialog activeAppSheet;
    private String activeSheetPackage;
    private boolean shizukuInstalled;
    private volatile boolean scanning;
    private boolean scanPending;
    private boolean grantingDiagnosticAccess;
    private boolean awaitingShizukuConsent;
    private long ownedGrantSessionId;
    private boolean resumed;
    long refreshStatusDurationOverrideMs = -1L;
    private PushRuntime.RefreshTicket activeManualRefreshTicket;
    private ValueAnimator refreshSpinAnimator;
    private ValueAnimator refreshSettleAnimator;
    private float refreshIconRotationDegrees;
    private boolean refreshSpinMoved;
    private boolean reconnectRowVisible;
    private final Runnable stalePermissionCheck = ShizukuBridge::clearStalePermissionRequest;
    private final Runnable hideRefreshStatusRunnable = () -> {
        if (isDestroyed()) return;
        hideToolbarRefreshStatusView();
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

    <T extends View> T ui(int id) {
        return findViewById(id);
    }

    int currentTab() {
        return selectedTabId;
    }

    void selectTab(int itemId) {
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
        ui(R.id.connectionScroll).setVisibility(onConnection ? View.VISIBLE : View.GONE);
        ui(R.id.pageApps).setVisibility(tabId == R.id.nav_apps ? View.VISIBLE : View.GONE);
        ui(R.id.settingsScroll).setVisibility(tabId == R.id.nav_settings ? View.VISIBLE : View.GONE);
        View refreshBtn = ui(R.id.toolbarRefreshBtn);
        if (refreshBtn != null) {
            refreshBtn.setVisibility(onConnection ? View.VISIBLE : View.GONE);
        }
        if (!onConnection) {
            clearToolbarRefreshUiState();
        }
        updateConnectionRefresh();
        if (tabId == R.id.nav_apps) maybeRestoreListState();
        else if (tabId == R.id.nav_settings && resumed) refreshDiagnosticGrantState();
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
            list.scrollToPosition(0);
        } else if (tabId == R.id.nav_settings) {
            ((NestedScrollView) ui(R.id.settingsScroll)).scrollTo(0, 0);
            refreshDiagnosticGrantState();
        } else {
            ((NestedScrollView) ui(R.id.connectionScroll)).scrollTo(0, 0);
        }
    }

    private void maybeRestoreListState() {
        if (restoredListState == null) return;
        if (!appsLoaded && rows.isEmpty()) return;
        if (appAdapter.getItemCount() == 0) {
            restoredListState = null;
            return;
        }
        if (selectedTabId != R.id.nav_apps) return;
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
        list = ui(R.id.scroll);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setSaveEnabled(false); // Restore after asynchronous app discovery, not against an empty adapter.
        list.setItemAnimator(null);
        list.addItemDecoration(edgeSpacingDecoration(0, dp(10)));
        appAdapter = new AppListAdapter(this);
        list.setAdapter(appAdapter);
        if (state != null) {
            if (state.containsKey(STATE_SELECTED_TAB)) {
                selectedTabId = tabIdFromKey(state.getString(STATE_SELECTED_TAB));
                restoredListState = BundleCompat.getParcelable(state, "list_state", Parcelable.class);
            }
            showAll = state.getBoolean("show_all", false);
            reconnectRowVisible = state.getBoolean(STATE_RECONNECT_ROW_VISIBLE, false);
        }
        BottomNavigationView bottomNav = ui(R.id.bottomNav);
        bottomNav.setOnItemSelectedListener(item -> {
            if (syncingBottomNav) return true;
            int next = normalizeTabId(item.getItemId());
            selectedTabId = next;
            applyTabVisibility(next);
            return true;
        });
        bottomNav.setOnItemReselectedListener(item -> scrollTabToTop(item.getItemId()));
        selectTab(selectedTabId);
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
        ui(R.id.diagBtn).setOnClickListener(v -> openDiagnostics());
        ui(R.id.appsSummaryCard).setOnClickListener(v -> {
            if (DiagnosticPreferences.selected(this).isEmpty()) chooseApps();
            else selectTab(R.id.nav_apps);
        });
        ui(R.id.toolbarRefreshBtn).setOnClickListener(v -> triggerManualToolbarRefresh());
        ui(R.id.reconnectBtn).setOnClickListener(v -> check(true));
        ui(R.id.syncSettingsBtn).setOnClickListener(v -> {
            if (!HyperOsSettings.openSyncSettings(this)) message(getString(R.string.page_missing));
        });
        ui(R.id.chooseAppsBtn).setOnClickListener(v -> chooseApps());
        ui(R.id.scanFcmAppsBtn).setOnClickListener(v -> {
            FcmAppScanner.invalidate();
            SettingsGuard.invalidateLockedAppsCache();
            SystemPushDiagnostics.invalidateCache();
            requestAppRefresh();
        });
        ui(R.id.showAllBtn).setOnClickListener(v -> { showAll = !showAll; restoredListState = null; renderApps(); });
        ui(R.id.addTileBtn).setOnClickListener(v -> addTile());
        ui(R.id.shizukuGrantBtn).setOnClickListener(v -> showShizukuGrant());
        ui(R.id.adbGrantBtn).setOnClickListener(v -> showAdbGrantDialog());
        RadioGroup appearance = ui(R.id.appearanceGroup);
        appearance.check(ThemeHelper.MODE_DARK.equals(mode) ? R.id.themeDark : ThemeHelper.MODE_LIGHT.equals(mode) ? R.id.themeLight : R.id.themeSystem);
        appearance.setOnCheckedChangeListener((v, id) -> {
            String next = id == R.id.themeDark ? ThemeHelper.MODE_DARK : id == R.id.themeLight ? ThemeHelper.MODE_LIGHT : ThemeHelper.MODE_SYSTEM;
            if (!next.equals(ThemeHelper.getMode(this))) { ThemeHelper.setMode(this, next); recreate(); }
        });
        ((TextView) ui(R.id.aboutVersionSummary)).setText(
                getString(R.string.about_entry_summary, getString(R.string.app_name), BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        ui(R.id.aboutCard).setOnClickListener(v -> startActivity(new Intent(this, AboutActivity.class)));
        PushRuntime.start(this);
        shizukuInstalled = ShizukuBridge.isInstalled(this);
        renderConnection();
        renderWatchedSummary();
        handleLaunchActions();
    }
    private void handleLaunchActions() {
        if (getIntent().getBooleanExtra("request_recovery", false)) {
            getIntent().removeExtra("request_recovery");
            PushRuntime.check(this, true);
        }
        if (getIntent().getBooleanExtra("open_diagnostics", false)) {
            getIntent().removeExtra("open_diagnostics");
            selectTab(R.id.nav_connection);
            scrollTabToTop(R.id.nav_connection);
            ui(R.id.root).post(this::openDiagnostics);
        }
    }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); setIntent(intent); handleLaunchActions(); }
    @Override protected void onStart() {
        super.onStart();
        PushRuntime.addForeground(this, stateListener);
        DiagnosticPreferences.prefs(this).registerOnSharedPreferenceChangeListener(tileSettingsListener);
        registerShizukuPackageReceiver();
        renderTileSettings();
    }
    @Override protected void onStop() {
        unregisterShizukuPackageReceiver();
        DiagnosticPreferences.prefs(this).unregisterOnSharedPreferenceChangeListener(tileSettingsListener);
        PushRuntime.remove(stateListener);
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
        updateConnectionRefresh();
        renderConnection();
    }
    @Override protected void onPause() {
        resumed = false;
        if (tileFeedbackActivity.get() == this) tileFeedbackActivity.clear();
        connectionHandler.removeCallbacks(stalePermissionCheck);
        clearToolbarRefreshUiState();
        updateConnectionRefresh();
        super.onPause();
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString(STATE_SELECTED_TAB, tabKey(selectedTabId));
        state.putBoolean("show_all", showAll);
        state.putBoolean(STATE_RECONNECT_ROW_VISIBLE, reconnectRowVisible);
        state.putParcelable("list_state", restoredListState != null ? restoredListState : list.getLayoutManager().onSaveInstanceState());
        super.onSaveInstanceState(state);
    }
    @Override protected void onDestroy() {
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
        if (activeAppSheet != null) {
            activeAppSheet.setOnDismissListener(null);
            activeAppSheet.dismiss();
            activeAppSheet = null;
            activeSheetPackage = null;
        }
        finishShizukuSetup();
        clearToolbarRefreshUiState();
        connectionHandler.removeCallbacks(stalePermissionCheck);
        EnhancedRuntime.stopRefreshing(connectionSurface);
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
            if (intent != null) { startActivity(intent); return; }
        } catch (RuntimeException ignored) { }
        message(getString(R.string.shizuku_open_failed));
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
        NetworkProbe.State probeState = probe.state();
        int network = probeState == NetworkProbe.State.REACHABLE ? R.string.network_reachable :
                probeState == NetworkProbe.State.OFFLINE ? R.string.network_offline :
                probeState == NetworkProbe.State.UNREACHABLE ? R.string.network_failed :
                probeState == NetworkProbe.State.NOT_CHECKED ? R.string.network_none : R.string.network_unknown;
        List<String> networkLines = new ArrayList<>();
        networkLines.add(getString(network));
        Boolean gmsAvailable = snapshot.systemPolicy().gmsAvailable();
        if (gmsAvailable != null) {
            networkLines.add(getString(gmsAvailable ? R.string.gms_present : R.string.gms_missing));
        }
        long checked = probe.checkedAt();
        if (checked > 0) networkLines.add(getString(R.string.last_check, time(checked)));
        long request = DiagnosticPreferences.prefs(this).getLong("request_time", 0);
        if (request > 0) networkLines.add(getString(R.string.request_time, time(request)));
        set(R.id.networkText, TextUtils.join("\n", networkLines));
        boolean ownAccess = DirectGmsAccess.isReady(this);
        if (!ownAccess) {
            if (PushRuntime.policySnapshot.systemPolicy().hasDiagnosticDumpSignals()
                    || PushRuntime.policySnapshot.appPolicy().lockedAppsFromDump()) {
                PushRuntime.clearPrivilegedPolicySignals();
            }
            clearPrivilegedRowSignals();
        }
        SystemPushPolicy policy = ownAccess
                ? snapshot.systemPolicy()
                : snapshot.systemPolicy().withoutDiagnosticDumpSignals();
        renderSystemPolicy(policy);
        EnhancedStatus.Snapshot enhanced = EnhancedRuntime.snapshot(this);
        renderEnhanced(enhanced);
        maybeCompleteManualToolbarRefresh(snapshot, probe, enhanced);
        continuePendingShizukuGrant();
    }
    void renderSystemPolicy(SystemPushPolicy policy) {
        TextView autoSync = ui(R.id.autoSyncText);
        View divider = ui(R.id.systemPolicyDivider);
        TextView gmsDoze = ui(R.id.gmsDozeText);
        TextView gmsFreezer = ui(R.id.gmsFreezerText);
        TextView deepDozeText = ui(R.id.deepDozeText);
        int errorColor = MaterialColors.getColor(autoSync, androidx.appcompat.R.attr.colorError);
        int emphasisColor = MaterialColors.getColor(autoSync, com.google.android.material.R.attr.colorOnSurface);
        int bodyColor = MaterialColors.getColor(autoSync, com.google.android.material.R.attr.colorOnSurfaceVariant);

        autoSync.setText(getString(R.string.auto_sync_label,
                flag(policy.autoSyncEnabled(), R.string.enabled_state, R.string.disabled_state)));
        autoSync.setTextColor(policy.autoSyncNeedsAttention() ? errorColor : bodyColor);

        divider.setVisibility(policy.hasAnySystemAnomaly() ? View.VISIBLE : View.GONE);

        if (policy.hasGmsDozeAnomaly()) {
            gmsDoze.setText(R.string.gms_doze_restricted_anomaly);
            gmsDoze.setTextColor(emphasisColor);
            gmsDoze.setVisibility(View.VISIBLE);
        } else {
            gmsDoze.setText("");
            gmsDoze.setVisibility(View.GONE);
        }

        if (policy.hasGmsFreezerAnomaly()) {
            GreezerParser.Report freezer = policy.gmsFreezer();
            Long longestMs = freezer.maxFreezeDurationMs();
            if (longestMs != null && longestMs > 0L) {
                gmsFreezer.setText(getString(R.string.gms_freezer_anomaly_max,
                        freezer.freezeCount(), formatCompactDuration(longestMs)));
            } else {
                gmsFreezer.setText(getString(R.string.gms_freezer_anomaly, freezer.freezeCount()));
            }
            gmsFreezer.setTextColor(emphasisColor);
            gmsFreezer.setVisibility(View.VISIBLE);
        } else {
            gmsFreezer.setText("");
            gmsFreezer.setVisibility(View.GONE);
        }

        if (policy.hasDeepDozeAnomaly()) {
            String delayText = formatCompactDuration(policy.deepDoze().entryDelayMs());
            deepDozeText.setText(getString(R.string.deep_doze_shortened_anomaly, delayText));
            deepDozeText.setTextColor(emphasisColor);
            deepDozeText.setVisibility(View.VISIBLE);
        } else {
            deepDozeText.setText("");
            deepDozeText.setVisibility(View.GONE);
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
    void renderEnhanced(EnhancedStatus.Snapshot status) {
        long nowElapsed = SystemClock.elapsedRealtime();
        EnhancedStatus.Result current = status.currentResult(nowElapsed);
        GmsConnectionState.Stability stability = status.currentStability(nowElapsed);
        boolean verdict = current == EnhancedStatus.Result.CONNECTED || current == EnhancedStatus.Result.DISCONNECTED;
        set(R.id.statusHeadline, getString(current == EnhancedStatus.Result.CONNECTED ? R.string.gms_connected :
                current == EnhancedStatus.Result.DISCONNECTED ? R.string.gms_disconnected : R.string.connection_unknown));
        TextView sourceView = ui(R.id.connectionSource);
        if (status.access == EnhancedStatus.Access.READY) {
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
            sourceView.setVisibility(View.VISIBLE);
        }
        // Spacing rule inside the top connection card: 12dp between distinct sections, 6dp within the same status group.
        TextView stabilityView = ui(R.id.stabilityText);
        if (stability.totalDrops24h() != null && stability.maxLatencySec24h() != null) {
            String maxLatencyText = formatCompactDuration(
                    Math.max(0L, (long) stability.maxLatencySec24h()) * 1000L);
            if (stability.totalDrops24h() > 0 && stability.dominantError24h() != null) {
                stabilityView.setText(getString(R.string.fcm_stability_24h_error,
                        stability.totalDrops24h(),
                        formatDisconnectReason(stability.dominantError24h()),
                        maxLatencyText));
            } else {
                stabilityView.setText(getString(R.string.fcm_stability_24h,
                        stability.totalDrops24h(), maxLatencyText));
            }
            setTopMarginDp(stabilityView, sourceView.getVisibility() == View.VISIBLE ? 12 : 6);
            stabilityView.setVisibility(View.VISIBLE);
        } else {
            stabilityView.setText("");
            stabilityView.setVisibility(View.GONE);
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
            boolean separateSection = stabilityView.getVisibility() == View.VISIBLE
                    || (verdict && sourceView.getVisibility() == View.VISIBLE);
            setTopMarginDp(evidenceView, separateSection ? 12 : 6);
            evidenceView.setText(TextUtils.join("\n", evidenceLines));
            evidenceView.setVisibility(View.VISIBLE);
        }
        reconnectRowVisible = ConnectionUiPolicy.shouldShowReconnectAction(
                status, nowElapsed, resumed, reconnectRowVisible);
        View reconnectRow = ui(R.id.networkActionsRow);
        if (reconnectRow != null) {
            reconnectRow.setVisibility(reconnectRowVisible ? View.VISIBLE : View.GONE);
        }
        boolean ownAccess = DirectGmsAccess.isReady(this);
        boolean restrictedDenied = ownAccess && DirectGmsAccess.isRestrictedSettingsDenied(this);
        boolean shizukuAvailable = !ownAccess && (shizukuInstalled || ShizukuBridge.isBinderAlive());
        if ((ownAccess || shizukuAvailable) &&
                activeShizukuMissingDialog != null && activeShizukuMissingDialog.isShowing()) {
            activeShizukuMissingDialog.dismiss();
        }
        set(R.id.directGrantText, getString(ownAccess
                ? (restrictedDenied ? R.string.direct_grant_ready_restricted_warning : R.string.direct_grant_ready)
                : (shizukuAvailable ? R.string.direct_grant_missing : R.string.direct_grant_missing_no_shizuku)));
        MaterialButton grant = ui(R.id.shizukuGrantBtn);
        boolean working = grantingDiagnosticAccess || ShizukuBridge.isGrantInFlight();
        boolean preparing = (ShizukuBridge.isGrantSessionActive() || awaitingShizukuConsent) &&
                (ShizukuBridge.isConnecting() || ShizukuBridge.isRequestingPermission());
        grant.setText(working ? R.string.shizuku_grant_working :
                ownAccess ? R.string.shizuku_grant_done :
                preparing ? R.string.shizuku_connecting : R.string.shizuku_grant_title);
        grant.setEnabled(!ownAccess && !working && !preparing);
        MaterialButton adbGrant = ui(R.id.adbGrantBtn);
        adbGrant.setVisibility(!ownAccess || restrictedDenied ? View.VISIBLE : View.GONE);
        adbGrant.setEnabled(!working && !preparing);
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
    private boolean copyAdbCommands(String commands) {
        try {
            ClipboardManager clipboard = getSystemService(ClipboardManager.class);
            if (clipboard == null) return false;
            clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.adb_grant_title), commands));
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }
    void showAdbGrantDialog() {
        if (isFinishing() || isDestroyed() || grantingDiagnosticAccess || ShizukuBridge.isGrantInFlight()
                || ShizukuBridge.isGrantSessionActive() || awaitingShizukuConsent) {
            return;
        }
        if (DirectGmsAccess.isReady(this) && !DirectGmsAccess.isRestrictedSettingsDenied(this)) {
            refreshDiagnosticGrantState();
            return;
        }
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
                    Intent send = new Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.adb_grant_title))
                            .putExtra(Intent.EXTRA_TEXT, commands);
                    try {
                        startActivity(Intent.createChooser(send, getString(R.string.adb_grant_title)));
                    } catch (RuntimeException ignored) {
                        message(getString(R.string.page_missing));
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
                    dialog.dismiss();
                    message(getString(R.string.adb_grant_copied));
                } else {
                    message(getString(R.string.adb_grant_copy_failed));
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
                .setPositiveButton(R.string.adb_grant_title, (d, which) -> showAdbGrantDialog())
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
            message(getString(R.string.page_missing));
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        try {
            startActivity(intent);
        } catch (RuntimeException ignored) {
            message(getString(R.string.page_missing));
        }
    }
    void showShizukuGrant() {
        if (grantingDiagnosticAccess || ShizukuBridge.isGrantInFlight() || DirectGmsAccess.isReady(this)) return;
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
            message(getString(R.string.shizuku_grant_connect_first));
        }
    }
    void continuePendingShizukuGrant() {
        if (isFinishing() || isDestroyed()) return;
        if (ownedGrantSessionId != 0L && !ShizukuBridge.isGrantSessionActive(ownedGrantSessionId)
                && !grantingDiagnosticAccess) {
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
        shizukuConsentDialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.shizuku_grant_title)
                .setMessage(R.string.shizuku_grant_consent)
                .setPositiveButton(R.string.shizuku_grant_confirm, (dialog, which) -> grantWithShizuku())
                .setNegativeButton(R.string.cancel_action, (dialog, which) -> finishShizukuSetup())
                .setOnCancelListener(dialog -> finishShizukuSetup())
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
        ShizukuBridge.endGrantSession(sessionId);
        grantingDiagnosticAccess = false;
        EnhancedRuntime.invalidate(getApplicationContext());
        SettingsGuard.invalidateLockedAppsCache();
        SystemPushDiagnostics.invalidateCache();
        if (isFinishing() || isDestroyed()) return;

        // Verify the actual grants in this app, including when the helper dies before replying.
        boolean ready = DirectGmsAccess.isReady(this);
        if (!ready) {
            PushRuntime.clearPrivilegedPolicySignals();
        }
        boolean restrictedDenied = ready && DirectGmsAccess.isRestrictedSettingsDenied(this);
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
                : R.string.shizuku_grant_failed));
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
        message(getString(R.string.page_missing));
    }
    private boolean openGms(String name) {
        try {
            startActivity(new Intent().setClassName("com.google.android.gms", name));
            return true;
        } catch (RuntimeException e) { return false; }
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
            String list = scanPolicy.whitelist();
            Set<String> packages = list == null ? null : PackageList.parse(list);
            List<AppDiagnostics> result = new ArrayList<>();
            for (FcmAppScanner.AppEntry app : found) {
                result.add(new AppDiagnostics(
                        this, app, packages, scanPolicy.lockedApps(), scanPolicy.lockedAppsFromDump()));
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
                if (scanPending || !scanPolicy.equals(PushRuntime.policySnapshot.appPolicy())) {
                    scanPending = false;
                    refreshApps();
                    return;
                }
                appsLoaded = true;
                apps = found; rows = result; renderApps();
            });
          } catch (RuntimeException e) {
            runOnUiThread(() -> {
                scanning = false;
                boolean retry = scanPending || !scanPolicy.equals(PushRuntime.policySnapshot.appPolicy());
                scanPending = false;
                if (!isDestroyed()) {
                    message(getString(R.string.scan_failed));
                    if (retry) refreshApps();
                }
            });
          }
        });
    }
    private void clearPrivilegedRowSignals() {
        if (rows.isEmpty()) return;
        boolean changed = false;
        List<AppDiagnostics> sanitized = new ArrayList<>(rows.size());
        for (AppDiagnostics row : rows) {
            AppDiagnostics cleaned = row.withoutPrivilegedLockedState();
            if (cleaned != row) changed = true;
            sanitized.add(cleaned);
        }
        if (changed) {
            rows = sanitized;
            renderApps();
        }
    }

    void renderApps() {
        Set<String> chosen = DiagnosticPreferences.selected(this);
        List<AppDiagnostics> visible = new ArrayList<>();
        int fcm = 0, selected = 0;
        for (AppDiagnostics row : rows) {
            if (row.app.declaresFcm) fcm++;
            if (chosen.contains(row.app.packageName)) selected++;
            if (showAll || chosen.contains(row.app.packageName)) visible.add(row);
        }
        visible.sort((a, b) -> { int byStatus = Integer.compare(priority(a), priority(b)); return byStatus != 0 ? byStatus : a.app.label.compareToIgnoreCase(b.app.label); });
        int enabled = 0, disabled = 0, partial = 0, unknown = 0;
        for (AppDiagnostics row : visible) switch (row.autostart) {
            case ENABLED: enabled++; break; case DISABLED: disabled++; break; case PARTIAL: partial++; break; default: unknown++;
        }
        set(R.id.fcmAppsStatusText, getString(R.string.apps_counts, rows.size(), fcm, selected, enabled, disabled, partial, unknown));
        ((MaterialButton) ui(R.id.showAllBtn)).setText(showAll ? R.string.watched_apps : R.string.all_apps);
        TextView empty = ui(R.id.noChosenText);
        empty.setText(showAll ? R.string.apps_empty : R.string.no_chosen);
        empty.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
        appAdapter.submit(visible, chosen);
        maybeRestoreListState();
        renderWatchedSummary(chosen);
        if (activeAppSheet != null && activeAppSheet.isShowing() && activeSheetPackage != null) {
            AppDiagnostics matchedRow = null;
            for (AppDiagnostics row : rows) {
                if (row.app.packageName.equals(activeSheetPackage)) {
                    matchedRow = row;
                    break;
                }
            }
            if (matchedRow != null) {
                View sheet = activeAppSheet.findViewById(R.id.detailContentRoot);
                if (sheet != null) bindAppSheetDetails(sheet, matchedRow, chosen);
            } else if (appsLoaded) {
                activeAppSheet.dismiss();
            }
        }
    }

    private void renderWatchedSummary() {
        renderWatchedSummary(DiagnosticPreferences.selected(this));
    }

    private void renderWatchedSummary(Set<String> chosen) {
        int checkedWatched = 0, attentionCount = 0;
        Set<String> seen = new HashSet<>();
        for (AppDiagnostics row : rows) {
            if (chosen.contains(row.app.packageName) && seen.add(row.app.packageName)) {
                checkedWatched++;
                if (row.needsAttention()) attentionCount++;
            }
        }
        TextView action = ui(R.id.appsSummaryActionText);
        TextView body = ui(R.id.appsSummaryBody);
        TextView attention = ui(R.id.appsSummaryAttention);
        if (!appsLoaded && rows.isEmpty()) {
            body.setText(R.string.checking);
            action.setText(chosen.isEmpty() ? R.string.choose_apps : R.string.view_watched_apps);
            attention.setVisibility(View.GONE);
        } else if (chosen.isEmpty()) {
            body.setText(R.string.no_chosen);
            action.setText(R.string.choose_apps);
            attention.setVisibility(View.GONE);
        } else {
            body.setText(getString(R.string.watched_health_counts, chosen.size(), checkedWatched));
            action.setText(R.string.view_watched_apps);
            if (attentionCount > 0) {
                attention.setVisibility(View.VISIBLE);
                attention.setText(attentionCount > 99
                        ? getString(R.string.watched_attention_overflow)
                        : getString(R.string.watched_attention_count, attentionCount));
            } else {
                attention.setVisibility(View.GONE);
            }
        }
        BottomNavigationView nav = ui(R.id.bottomNav);
        if (nav != null) {
            if (attentionCount > 0) {
                BadgeDrawable badge = nav.getOrCreateBadge(R.id.nav_apps);
                badge.setMaxCharacterCount(3);
                badge.setNumber(attentionCount);
                badge.setVisible(true);
            } else {
                nav.removeBadge(R.id.nav_apps);
            }
        }
    }

    private int priority(AppDiagnostics a) {
        if (a.autostart == AutostartStatusReader.Status.DISABLED) return 0;
        if (a.autostart == AutostartStatusReader.Status.PARTIAL) return 1;
        if (a.needsAttention()) return 2;
        return a.autostart == AutostartStatusReader.Status.UNKNOWN ? 3 : 4;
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
        if (activeAppSheet != null && activeAppSheet.isShowing()) activeAppSheet.dismiss();
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        dialog.setContentView(R.layout.bottom_sheet_app_details);
        View sheet = dialog.findViewById(R.id.detailContentRoot);
        ((ImageView) sheet.findViewById(R.id.detailAppIcon)).setImageDrawable(AppIconCache.load(this, row.app.packageName));
        ((TextView) sheet.findViewById(R.id.detailAppTitle)).setText(row.app.label);
        ((TextView) sheet.findViewById(R.id.detailAppPackage)).setText(row.app.packageName);

        bindAppSheetDetails(sheet, row, DiagnosticPreferences.selected(this));

        sheet.findViewById(R.id.detailOpenSettingsBtn).setOnClickListener(
                v -> HyperOsSettings.openApplicationSettings(this, row.app.packageName));
        sheet.findViewById(R.id.detailOpenNotificationsBtn).setOnClickListener(
                v -> HyperOsSettings.openNotificationSettings(this, row.app.packageName));
        sheet.findViewById(R.id.detailOpenBatteryBtn).setOnClickListener(
                v -> HyperOsSettings.openBatterySettings(this, row.app.packageName));
        sheet.findViewById(R.id.detailLockHelpBtn).setOnClickListener(v -> {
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
            if (activeAppSheet == dialog) {
                activeAppSheet = null;
                activeSheetPackage = null;
            }
        });
        activeAppSheet = dialog;
        activeSheetPackage = row.app.packageName;
        dialog.show();
    }

    private void bindAppSheetDetails(View sheet, AppDiagnostics row, Set<String> chosen) {
        MaterialButton watchBtn = sheet.findViewById(R.id.detailWatchBtn);
        if (watchBtn != null) {
            boolean currentlyWatched = chosen.contains(row.app.packageName);
            watchBtn.setText(currentlyWatched ? R.string.unwatch_this_app : R.string.watch_this_app);
            watchBtn.setOnClickListener(v -> {
                DiagnosticPreferences.setSelected(this, row.app.packageName, !currentlyWatched);
                renderApps();
            });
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

        TextView listStatus = sheet.findViewById(R.id.detailList);
        listStatus.setText(getString(R.string.list_label, flag(row.inSystemList, R.string.listed, R.string.not_listed)));
        listStatus.setTextColor(Boolean.FALSE.equals(row.inSystemList) ? errorColor : titleColor);

        // High-priority FCM wakes apps without per-app Doze exemption, so keep this row neutral
        // and show the normal-priority deferral note only when exemption is off.
        TextView doze = sheet.findViewById(R.id.detailDoze);
        doze.setText(getString(R.string.doze_label, flag(row.ignoresDoze, R.string.enabled_state, R.string.disabled_state)));
        doze.setTextColor(titleColor);
        sheet.findViewById(R.id.detailDozeHint).setVisibility(
                Boolean.FALSE.equals(row.ignoresDoze) ? View.VISIBLE : View.GONE);

        TextView stopped = sheet.findViewById(R.id.detailStopped);
        stopped.setText(row.stopped == null ? getString(R.string.stopped_unknown) :
                getString(row.stopped ? R.string.stopped_yes : R.string.stopped_no));
        stopped.setTextColor(Boolean.TRUE.equals(row.stopped) ? errorColor : bodyColor);

        TextView locked = sheet.findViewById(R.id.detailLocked);
        locked.setText(getString(R.string.recents_lock_label,
                flag(row.lockedInRecents, R.string.recents_locked, R.string.recents_not_locked)));
        locked.setTextColor(titleColor);
    }

    private void renderTileSettings() {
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
        reportTileFeedback(R.string.tile_add_failed);
    }

    static void onTileAddResult(Context app, int result) {
        int feedback;
        if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
                result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
            DiagnosticPreferences.setQuickSettingsTileAdded(app, true);
            feedback = R.string.tile_added_to_quick_settings;
        } else if (result == StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS) {
            feedback = R.string.tile_add_in_progress;
        } else {
            feedback = R.string.tile_add_failed;
        }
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
        message(getString(feedback));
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
    private void message(String message) {
        Snackbar snackbar = Snackbar.make(ui(R.id.root), message, Snackbar.LENGTH_LONG);
        View nav = ui(R.id.bottomNav);
        if (nav != null && nav.getVisibility() == View.VISIBLE) snackbar.setAnchorView(nav);
        snackbar.show();
    }
}
