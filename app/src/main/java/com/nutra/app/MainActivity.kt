package com.nutra.app

import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nutra.app.core.datastore.ProfileStorageState
import com.nutra.app.core.datastore.UserPreferencesDataStore
import com.nutra.app.core.designsystem.InlinePredictiveBackHandler
import com.nutra.app.core.designsystem.NutraButton
import com.nutra.app.core.designsystem.NutraCard
import com.nutra.app.core.designsystem.NutraContentMaxWidth
import com.nutra.app.core.designsystem.NutraEmptyState
import com.nutra.app.core.designsystem.NutraPredictiveBackOverlayHost
import com.nutra.app.core.designsystem.NutraSkeletonBar
import com.nutra.app.core.designsystem.NutraStickyScreenHeader
import com.nutra.app.core.designsystem.NutraStickySubScreenHeaderTopReservedPadding
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.core.designsystem.PredictiveBackTransform
import com.nutra.app.core.designsystem.predictiveBackBackground
import com.nutra.app.core.designsystem.predictiveBackForeground
import com.nutra.app.core.designsystem.rememberDisplayCornerRadiusPx
import com.nutra.app.core.designsystem.rememberInlinePredictiveBackState
import com.nutra.app.core.designsystem.rememberPredictiveBackOverlayState
import com.nutra.app.core.designsystem.rememberSkeletonPulseAlpha
import com.nutra.app.core.designsystem.resolveIsDark
import com.nutra.app.domain.model.ThemePreference
import com.nutra.app.feature.analytics.AnalyticsFeedbackScope
import com.nutra.app.feature.analytics.AnalyticsScreen
import com.nutra.app.feature.analytics.AnalyticsViewModel
import com.nutra.app.feature.analytics.WeightHistoryScreen
import com.nutra.app.feature.bloodlabs.BloodLabDetailScreen
import com.nutra.app.feature.dashboard.DashboardScreen
import com.nutra.app.feature.dashboard.DashboardViewModel
import com.nutra.app.feature.intelligence.IntelligenceViewModel
import com.nutra.app.feature.intelligence.NutraIntelligenceScreen
import com.nutra.app.feature.metabolism.MetabolismDetailLoadingScreen
import com.nutra.app.feature.metabolism.MetabolismDetailScreen
import com.nutra.app.feature.micronutrients.MicronutrientDetailScreen
import com.nutra.app.feature.micronutrients.SupplementManagerScreen
import com.nutra.app.feature.onboarding.OnboardingScreen
import com.nutra.app.feature.onboarding.OnboardingViewModel
import com.nutra.app.feature.profile.DailyGoalsScreen
import com.nutra.app.feature.profile.DietaryPreferencesScreen
import com.nutra.app.feature.profile.EditBodyProfileScreen
import com.nutra.app.feature.profile.ProfileFeedbackScope
import com.nutra.app.feature.profile.ProfileScreen
import com.nutra.app.feature.profile.ProfileViewModel
import com.nutra.app.feature.profile.WaterReminderScreen
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
private data class RootAppConfig(
    val onboardingCompleted: Boolean,
    val themePreference: ThemePreference,
    val useDynamicColor: Boolean,
)

/** Height reserved at the bottom of every tab so content can scroll above the floating nav bar. */
private val BottomBarReservedHeight = 96.dp

private const val CONTENT_READY_PREDRAW_TIMEOUT_MS = 350L
private const val CONFIG_EMERGENCY_PREDRAW_TIMEOUT_MS = 1200L

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var preferencesDataStore: UserPreferencesDataStore

    private var hasRootConfig = false
    private var isAppReady = false
    private var lastAppliedIsDark: Boolean? = null
    private val showSkeletonFallbackState = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val cachedProfile = preferencesDataStore.currentCachedProfile()
        val initialDark = when (cachedProfile?.themePreference) {
            ThemePreference.DARK -> true
            ThemePreference.LIGHT -> false
            ThemePreference.SYSTEM, null ->
                (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        }
        applyEdgeToEdgeForTheme(initialDark)

        val contentView: View = findViewById(android.R.id.content)
        val preDrawStartMs = SystemClock.uptimeMillis()
        contentView.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    val elapsed = SystemClock.uptimeMillis() - preDrawStartMs
                    val timedOutWithConfig = hasRootConfig && elapsed >= CONTENT_READY_PREDRAW_TIMEOUT_MS
                    val allowDraw = isAppReady || timedOutWithConfig || elapsed >= CONFIG_EMERGENCY_PREDRAW_TIMEOUT_MS
                    return if (allowDraw) {
                        if (!isAppReady && timedOutWithConfig) {
                            showSkeletonFallbackState.value = true
                        }
                        contentView.viewTreeObserver.removeOnPreDrawListener(this)
                        true
                    } else {
                        false
                    }
                }
            },
        )

        setContent {
            val storageState by preferencesDataStore.profileStorageState.collectAsStateWithLifecycle()
            val retryScope = rememberCoroutineScope()
            var isRetryingRead by remember { mutableStateOf(false) }

            val resolvedProfile = when (val state = storageState) {
                is ProfileStorageState.Loaded -> state.profile
                is ProfileStorageState.Loading -> cachedProfile
                is ProfileStorageState.ReadError -> null
            }

            if (storageState is ProfileStorageState.ReadError) {
                val errMsg = (storageState as ProfileStorageState.ReadError).message
                SideEffect {
                    hasRootConfig = true
                    isAppReady = true
                }
                NutraTheme(themePreference = ThemePreference.SYSTEM, useDynamicColor = false) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(NutraTheme.colors.background)
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        NutraEmptyState(
                            icon = Icons.Rounded.Warning,
                            title = "Veriler okunamadı",
                            message = errMsg,
                            action = {
                                NutraButton(
                                    text = "Tekrar dene",
                                    loading = isRetryingRead,
                                    onClick = {
                                        if (!isRetryingRead) {
                                            isRetryingRead = true
                                            retryScope.launch {
                                                preferencesDataStore.retryReadProfile()
                                                isRetryingRead = false
                                            }
                                        }
                                    },
                                )
                            },
                        )
                    }
                }
                return@setContent
            }

            val config = remember(
                resolvedProfile?.onboardingCompleted,
                resolvedProfile?.themePreference,
                resolvedProfile?.useDynamicColor,
            ) {
                resolvedProfile?.let { profile ->
                    RootAppConfig(
                        onboardingCompleted = profile.onboardingCompleted,
                        themePreference = profile.themePreference,
                        useDynamicColor = profile.useDynamicColor,
                    )
                }
            }
            if (config == null) {
                SideEffect {
                    hasRootConfig = false
                    isAppReady = false
                }
                return@setContent
            }

            SideEffect { hasRootConfig = true }

            LaunchedEffect(config.themePreference) {
                withFrameNanos { }
                preferencesDataStore.applySystemNightMode(config.themePreference)
            }

            val isDark = config.themePreference.resolveIsDark()
            SideEffect {
                applyEdgeToEdgeForTheme(isDark)
            }

            NutraTheme(
                themePreference = config.themePreference,
                useDynamicColor = config.useDynamicColor,
            ) {
                NutraAppRoot(
                    onboardingCompleted = config.onboardingCompleted,
                    showSkeletonFallback = showSkeletonFallbackState.value,
                    onReadyChanged = { ready -> isAppReady = ready },
                )
            }
        }
    }

    private fun applyEdgeToEdgeForTheme(isDark: Boolean) {
        if (lastAppliedIsDark == isDark) return
        lastAppliedIsDark = isDark
        val barStyle = if (isDark) {
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            )
        }
        enableEdgeToEdge(
            statusBarStyle = barStyle,
            navigationBarStyle = barStyle,
        )
    }
}

private enum class OverlayDestination {
    INTELLIGENCE_STUDIO,
    METABOLISM_DETAIL,
    WEIGHT_HISTORY,
    MICRONUTRIENT_DETAIL,
    SUPPLEMENT_MANAGER,
    BLOOD_LAB_DETAIL,
    EDIT_BODY_PROFILE,
    DAILY_GOALS,
    WATER_REMINDER,
    DIETARY_PREFERENCES,
}

@Composable
fun NutraAppRoot(
    onboardingCompleted: Boolean,
    showSkeletonFallback: Boolean = false,
    onReadyChanged: (Boolean) -> Unit = {},
) {
    var activeTab by rememberSaveable { mutableStateOf(PrimaryDestination.DASHBOARD) }
    var activeOverlay by rememberSaveable { mutableStateOf<OverlayDestination?>(null) }
    var returnToOverlayAfterSupplements by rememberSaveable { mutableStateOf<OverlayDestination?>(null) }
    var openBloodLabBatchSheetOnEntry by rememberSaveable { mutableStateOf(false) }

    Crossfade(
        targetState = onboardingCompleted,
        animationSpec = tween(240),
        label = "RootOnboardingTransition",
    ) { isCompleted ->
        if (!isCompleted) {
            SideEffect { onReadyChanged(true) }
            ReportDrawnWhen { true }
            val onboardingViewModel: OnboardingViewModel = viewModel()
            OnboardingScreen(
                viewModel = onboardingViewModel,
                onOnboardingFinished = {
                    activeTab = PrimaryDestination.DASHBOARD
                    activeOverlay = null
                },
            )
        } else {
            val dashboardViewModel: DashboardViewModel = viewModel()
            val isDashboardReady by dashboardViewModel.isReady.collectAsStateWithLifecycle()
            // Read isDashboardReady directly in composition so NutraAppRoot recomposes the instant
            // Room emits and releases the pre-draw splash gate without waiting for the fallback timeout.
            val readyNow = isDashboardReady
            SideEffect { onReadyChanged(readyNow) }
            ReportDrawnWhen { isDashboardReady }

            if (!readyNow && !showSkeletonFallback) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(NutraTheme.colors.background),
                )
                return@Crossfade
            }

            // Mount Dashboard immediately for first frame, and keep at most one secondary tab
            // (the active or most recently visited secondary tab) alive in composition so peak
            // memory stays bounded while SaveableStateProvider preserves scroll state across swaps.
            var lastSecondaryTab by rememberSaveable { mutableStateOf<PrimaryDestination?>(null) }

            LaunchedEffect(activeTab) {
                if (activeTab == PrimaryDestination.ANALYTICS || activeTab == PrimaryDestination.PROFILE) {
                    lastSecondaryTab = activeTab
                }
            }

            val mountAnalytics = activeTab == PrimaryDestination.ANALYTICS || lastSecondaryTab == PrimaryDestination.ANALYTICS
            val mountProfile = activeTab == PrimaryDestination.PROFILE || lastSecondaryTab == PrimaryDestination.PROFILE
            val saveableStateHolder = rememberSaveableStateHolder()
            var dashboardScrollTopTick by remember { mutableIntStateOf(0) }
            var analyticsScrollTopTick by remember { mutableIntStateOf(0) }
            var profileScrollTopTick by remember { mutableIntStateOf(0) }

            val intelligenceViewModel: IntelligenceViewModel = viewModel()
            val densityObj = LocalDensity.current
            val density = densityObj.density
            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            val colors = NutraTheme.colors
            val isDarkTheme = colors.isDark
            val reducedMotion = NutraTheme.reducedMotion
            val deviceCornerRadiusPx = rememberDisplayCornerRadiusPx()

            val overlayBackState = rememberPredictiveBackOverlayState(activeOverlay)
            val tabBackState = rememberInlinePredictiveBackState()
            var skipNextTabCrossfade by remember { mutableStateOf(false) }

            val hasActiveOverlay = activeOverlay != null
            val hasRenderedOverlay = overlayBackState.hasRenderedOverlay
            val isOverlayBackgroundRevealed = overlayBackState.isBackgroundRevealed
            val overlayFullyCoversBase = overlayBackState.overlayFullyCoversBase
            val isBaseInteractive = !hasActiveOverlay && !overlayBackState.isCommittingExit
            val isTabBackActive = tabBackState.isActive && !hasRenderedOverlay && activeTab != PrimaryDestination.DASHBOARD

            val analyticsResumeViewModel: AnalyticsViewModel? = if (mountAnalytics) viewModel() else null

            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                dashboardViewModel.refreshToday()
                intelligenceViewModel.refreshToday()
                analyticsResumeViewModel?.refreshToday()
            }

            // Side-effect-only date sync so NutraAppRoot never recomposes on Dashboard date changes.
            LaunchedEffect(dashboardViewModel, intelligenceViewModel) {
                dashboardViewModel.uiState
                    .map { it.selectedDate }
                    .distinctUntilChanged()
                    .collect { selectedDate ->
                        intelligenceViewModel.syncDate(selectedDate)
                    }
            }

            // Secondary primary tabs (Analytics / Profile) return to Dashboard with Cross-Activity Predictive Back.
            // On root Dashboard (no overlay), no handler is enabled so Android's native Back-to-Home runs.
            InlinePredictiveBackHandler(
                enabled = !hasActiveOverlay && !hasRenderedOverlay && activeTab != PrimaryDestination.DASHBOARD,
                state = tabBackState,
                onCommit = {
                    skipNextTabCrossfade = true
                    activeTab = PrimaryDestination.DASHBOARD
                },
            )

            LaunchedEffect(activeTab) {
                if (skipNextTabCrossfade) {
                    withFrameNanos { }
                    skipNextTabCrossfade = false
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.background)
                    .onSizeChanged { size ->
                        if (size.width > 0) {
                            tabBackState.containerWidthPx = size.width.toFloat()
                        }
                    },
            ) {
                val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                var measuredBottomBarHeight by remember { mutableStateOf(BottomBarReservedHeight + navBarBottom) }
                val effectiveBottomClearance = maxOf(BottomBarReservedHeight + navBarBottom, measuredBottomBarHeight)
                val contentPadding = remember(statusBarTop, effectiveBottomClearance) {
                    PaddingValues(
                        top = statusBarTop,
                        bottom = effectiveBottomClearance,
                    )
                }

                val horizontalContentInsets = WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
                    .union(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))

                // Layer 1: Unified Base Screen (primary tabs + floating NutraBottomBar) so the
                // entire previous screen reveals cleanly behind shrinking predictive-back overlays.
                val latestBaseInteractive by rememberUpdatedState(isBaseInteractive)
                val baseLayerModifier = Modifier
                    .fillMaxSize()
                    .zIndex(1f)
                    .predictiveBackBackground(
                        transformProvider = {
                            if (isOverlayBackgroundRevealed) {
                                overlayBackState.currentTransform(
                                    density = density,
                                    deviceCornerRadiusPx = deviceCornerRadiusPx,
                                    isDarkTheme = isDarkTheme,
                                    reducedMotion = reducedMotion,
                                    isRtl = isRtl,
                                )
                            } else {
                                PredictiveBackTransform.Identity
                            }
                        },
                    )
                    .focusProperties { canFocus = isBaseInteractive }
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (!latestBaseInteractive) {
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        }
                    }

                Box(
                    modifier = if (isBaseInteractive) {
                        baseLayerModifier
                    } else {
                        baseLayerModifier.clearAndSetSemantics {}
                    },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(horizontalContentInsets),
                    ) {
                        val isDashboardActive = activeTab == PrimaryDestination.DASHBOARD
                        val isDashboardRevealedForOverlay = isDashboardActive && isOverlayBackgroundRevealed
                        val isDashboardRevealedForTabBack = isTabBackActive

                        TabSlotBox(
                            isSelected = isDashboardActive && isBaseInteractive,
                            modifier = if (isDashboardRevealedForTabBack) {
                                Modifier.predictiveBackBackground(
                                    transformProvider = {
                                        tabBackState.currentTransform(
                                            density = density,
                                            deviceCornerRadiusPx = deviceCornerRadiusPx,
                                            isDarkTheme = isDarkTheme,
                                            reducedMotion = reducedMotion,
                                            isRtl = isRtl,
                                        )
                                    },
                                )
                            } else {
                                Modifier
                            },
                            isRevealedInBackground = isDashboardRevealedForOverlay || isDashboardRevealedForTabBack,
                            instantTransition = skipNextTabCrossfade,
                            zIndexOverride = if (isDashboardRevealedForTabBack) 0.5f else null,
                        ) {
                            saveableStateHolder.SaveableStateProvider(PrimaryDestination.DASHBOARD) {
                                DashboardScreen(
                                    viewModel = dashboardViewModel,
                                    contentPadding = contentPadding,
                                    scrollToTopTrigger = dashboardScrollTopTick,
                                    intelligenceCardStateFlow = intelligenceViewModel.dashboardCardState,
                                    onOpenIntelligenceStudio = { mealType ->
                                        intelligenceViewModel.openForMeal(mealType)
                                        activeOverlay = OverlayDestination.INTELLIGENCE_STUDIO
                                    },
                                    onRequestIntelligenceMealPage = intelligenceViewModel::requestDashboardMealPage,
                                    onQuickLogIntelligenceRecommendation = { rec ->
                                        intelligenceViewModel.logRecommendation(
                                            recommendation = rec,
                                            emitStudioFeedback = false,
                                        ) { mealType, msg ->
                                            dashboardViewModel.onIntelligenceMealLogged(mealType, msg, showBanner = true)
                                        }
                                    },
                                    onOpenSupplementManager = {
                                        returnToOverlayAfterSupplements = null
                                        activeOverlay = OverlayDestination.SUPPLEMENT_MANAGER
                                    },
                                )
                            }
                        }

                        if (mountAnalytics) {
                            val isAnalyticsActive = activeTab == PrimaryDestination.ANALYTICS
                            val isAnalyticsGesturingBack = isAnalyticsActive && isTabBackActive
                            TabSlotBox(
                                isSelected = isAnalyticsActive && isBaseInteractive,
                                modifier = if (isAnalyticsGesturingBack) {
                                    Modifier
                                        .predictiveBackForeground(
                                            transformProvider = {
                                                tabBackState.currentTransform(
                                                    density = density,
                                                    deviceCornerRadiusPx = deviceCornerRadiusPx,
                                                    isDarkTheme = isDarkTheme,
                                                    reducedMotion = reducedMotion,
                                                    isRtl = isRtl,
                                                )
                                            },
                                        )
                                        .background(colors.background)
                                } else {
                                    Modifier
                                },
                                isRevealedInBackground = isAnalyticsActive && isOverlayBackgroundRevealed,
                                instantTransition = skipNextTabCrossfade,
                                zIndexOverride = if (isAnalyticsGesturingBack) 1.5f else null,
                            ) {
                                saveableStateHolder.SaveableStateProvider(PrimaryDestination.ANALYTICS) {
                                    val analyticsViewModel: AnalyticsViewModel = viewModel()
                                    AnalyticsScreen(
                                        viewModel = analyticsViewModel,
                                        contentPadding = contentPadding,
                                        scrollToTopTrigger = analyticsScrollTopTick,
                                        onOpenMetabolismDetail = { activeOverlay = OverlayDestination.METABOLISM_DETAIL },
                                        onOpenWeightHistory = { activeOverlay = OverlayDestination.WEIGHT_HISTORY },
                                        onOpenMicronutrientDetail = { activeOverlay = OverlayDestination.MICRONUTRIENT_DETAIL },
                                        onOpenBloodLabDetail = { quickAdd ->
                                            openBloodLabBatchSheetOnEntry = quickAdd
                                            activeOverlay = OverlayDestination.BLOOD_LAB_DETAIL
                                        },
                                    )
                                }
                            }
                        }

                        if (mountProfile) {
                            val isProfileActive = activeTab == PrimaryDestination.PROFILE
                            val isProfileGesturingBack = isProfileActive && isTabBackActive
                            TabSlotBox(
                                isSelected = isProfileActive && isBaseInteractive,
                                modifier = if (isProfileGesturingBack) {
                                    Modifier
                                        .predictiveBackForeground(
                                            transformProvider = {
                                                tabBackState.currentTransform(
                                                    density = density,
                                                    deviceCornerRadiusPx = deviceCornerRadiusPx,
                                                    isDarkTheme = isDarkTheme,
                                                    reducedMotion = reducedMotion,
                                                    isRtl = isRtl,
                                                )
                                            },
                                        )
                                        .background(colors.background)
                                } else {
                                    Modifier
                                },
                                isRevealedInBackground = isProfileActive && isOverlayBackgroundRevealed,
                                instantTransition = skipNextTabCrossfade,
                                zIndexOverride = if (isProfileGesturingBack) 1.5f else null,
                            ) {
                                saveableStateHolder.SaveableStateProvider(PrimaryDestination.PROFILE) {
                                    val profileViewModel: ProfileViewModel = viewModel()
                                    ProfileScreen(
                                        viewModel = profileViewModel,
                                        contentPadding = contentPadding,
                                        scrollToTopTrigger = profileScrollTopTick,
                                        onEditBodyProfile = { activeOverlay = OverlayDestination.EDIT_BODY_PROFILE },
                                        onOpenDailyGoals = { activeOverlay = OverlayDestination.DAILY_GOALS },
                                        onOpenWaterReminder = { activeOverlay = OverlayDestination.WATER_REMINDER },
                                        onOpenDietaryPreferences = { activeOverlay = OverlayDestination.DIETARY_PREFERENCES },
                                        onOpenSupplementManager = {
                                            returnToOverlayAfterSupplements = null
                                            activeOverlay = OverlayDestination.SUPPLEMENT_MANAGER
                                        },
                                        onOpenBloodLabDetail = {
                                            openBloodLabBatchSheetOnEntry = false
                                            activeOverlay = OverlayDestination.BLOOD_LAB_DETAIL
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (!overlayFullyCoversBase) {
                        NutraBottomBar(
                            selectedTab = activeTab,
                            onSelectTab = { dest ->
                                tabBackState.resetImmediately()
                                skipNextTabCrossfade = false
                                activeOverlay = null
                                if (dest == activeTab) {
                                    when (dest) {
                                        PrimaryDestination.DASHBOARD -> dashboardScrollTopTick++
                                        PrimaryDestination.ANALYTICS -> analyticsScrollTopTick++
                                        PrimaryDestination.PROFILE -> profileScrollTopTick++
                                    }
                                } else {
                                    activeTab = dest
                                }
                            },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .zIndex(2f)
                                .onSizeChanged { size ->
                                    if (size.height > 0) {
                                        measuredBottomBarHeight = with(densityObj) { size.height.toDp() }
                                    }
                                },
                        )
                    }
                }

                // Layer 2: Unified Cross-Activity Predictive Back Host for all full-screen sub-screens
                NutraPredictiveBackOverlayHost(
                    currentDestination = activeOverlay,
                    state = overlayBackState,
                    onDismiss = {
                        if (activeOverlay == OverlayDestination.SUPPLEMENT_MANAGER && returnToOverlayAfterSupplements != null) {
                            val target = returnToOverlayAfterSupplements
                            returnToOverlayAfterSupplements = null
                            activeOverlay = target
                        } else {
                            openBloodLabBatchSheetOnEntry = false
                            activeOverlay = null
                        }
                    },
                    deviceCornerRadiusPx = deviceCornerRadiusPx,
                    modifier = Modifier.zIndex(3f),
                ) { destination ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.background)
                            .windowInsetsPadding(horizontalContentInsets),
                    ) {
                        when (destination) {
                            OverlayDestination.INTELLIGENCE_STUDIO -> {
                                NutraIntelligenceScreen(
                                    viewModel = intelligenceViewModel,
                                    onNavigateBack = { activeOverlay = null },
                                    onLoggedMeal = { mealType, msg ->
                                        dashboardViewModel.onIntelligenceMealLogged(mealType, msg, showBanner = false)
                                    },
                                )
                            }

                            OverlayDestination.METABOLISM_DETAIL -> {
                                val analyticsViewModel: AnalyticsViewModel = viewModel()
                                val analysis by analyticsViewModel.metabolismAnalysis.collectAsStateWithLifecycle()
                                val metabolismFeedback by analyticsViewModel.metabolismFeedback.collectAsStateWithLifecycle()
                                val currentAnalysis = analysis
                                if (currentAnalysis != null) {
                                    MetabolismDetailScreen(
                                        analysis = currentAnalysis,
                                        onNavigateBack = { activeOverlay = null },
                                        onApproveProposal = { proposal ->
                                            analyticsViewModel.approveCalorieProposal(
                                                proposal = proposal,
                                                scope = AnalyticsFeedbackScope.METABOLISM_DETAIL,
                                            )
                                        },
                                        onDismissProposal = {
                                            analyticsViewModel.dismissCalorieProposal(
                                                scope = AnalyticsFeedbackScope.METABOLISM_DETAIL,
                                            )
                                        },
                                        onSimulateWhatIf = analyticsViewModel::simulateWhatIfProjection,
                                        feedbackMessage = metabolismFeedback.first,
                                        feedbackEventId = metabolismFeedback.second,
                                        onClearFeedback = {
                                            analyticsViewModel.clearFeedback(
                                                scope = AnalyticsFeedbackScope.METABOLISM_DETAIL,
                                                eventId = metabolismFeedback.second,
                                            )
                                        },
                                    )
                                } else {
                                    MetabolismDetailLoadingScreen(
                                        onNavigateBack = { activeOverlay = null },
                                    )
                                }
                            }

                            OverlayDestination.WEIGHT_HISTORY -> {
                                val analyticsViewModel: AnalyticsViewModel = viewModel()
                                val analyticsState by analyticsViewModel.uiState.collectAsStateWithLifecycle()
                                val allEntries by analyticsViewModel.allWeightEntries.collectAsStateWithLifecycle()
                                val weightFeedback by analyticsViewModel.weightHistoryFeedback.collectAsStateWithLifecycle()
                                val latestWeight = analyticsState.latestRecordedWeightKg
                                    ?: analyticsState.profile.currentWeightKg
                                WeightHistoryScreen(
                                    entries = allEntries,
                                    todayIso = analyticsState.todayIso,
                                    targetWeightKg = analyticsState.profile.targetWeightKg,
                                    latestWeightKg = latestWeight,
                                    goalType = analyticsState.profile.goalType,
                                    onNavigateBack = { activeOverlay = null },
                                    onAddWeight = { weight, dateIso ->
                                        analyticsViewModel.logNewWeight(
                                            weightKg = weight,
                                            scope = AnalyticsFeedbackScope.WEIGHT_HISTORY,
                                            dateIso = dateIso,
                                        )
                                    },
                                    onEditWeightEntry = { entry, weight ->
                                        analyticsViewModel.updateWeightEntry(
                                            entry = entry,
                                            newWeightKg = weight,
                                            scope = AnalyticsFeedbackScope.WEIGHT_HISTORY,
                                        )
                                    },
                                    onDeleteWeightEntry = { entry ->
                                        analyticsViewModel.deleteWeightEntry(
                                            entry = entry,
                                            scope = AnalyticsFeedbackScope.WEIGHT_HISTORY,
                                        )
                                    },
                                    feedbackMessage = weightFeedback.first,
                                    feedbackEventId = weightFeedback.second,
                                    onClearFeedback = {
                                        analyticsViewModel.clearFeedback(
                                            scope = AnalyticsFeedbackScope.WEIGHT_HISTORY,
                                            eventId = weightFeedback.second,
                                        )
                                    },
                                )
                            }

                            OverlayDestination.MICRONUTRIENT_DETAIL -> {
                                val analyticsViewModel: AnalyticsViewModel = viewModel()
                                val analyticsState by analyticsViewModel.uiState.collectAsStateWithLifecycle()
                                val microAnalysis by analyticsViewModel.micronutrientAnalysis.collectAsStateWithLifecycle()
                                val supplementDefs by analyticsViewModel.allSupplementDefinitions.collectAsStateWithLifecycle()
                                val microFeedback by analyticsViewModel.micronutrientFeedback.collectAsStateWithLifecycle()
                                val currentMicro = microAnalysis
                                if (currentMicro != null) {
                                    MicronutrientDetailScreen(
                                        analysis = currentMicro,
                                        selectedRange = analyticsState.selectedRange,
                                        activeSupplementCount = supplementDefs.count { it.isActive },
                                        onSelectRange = analyticsViewModel::selectRange,
                                        onUpdateCustomGoal = analyticsViewModel::updateMicronutrientGoalOverride,
                                        onOpenSupplementManager = {
                                            returnToOverlayAfterSupplements = OverlayDestination.MICRONUTRIENT_DETAIL
                                            activeOverlay = OverlayDestination.SUPPLEMENT_MANAGER
                                        },
                                        onNavigateBack = { activeOverlay = null },
                                        feedbackMessage = microFeedback.first,
                                        feedbackEventId = microFeedback.second,
                                        onClearFeedback = {
                                            analyticsViewModel.clearFeedback(
                                                scope = AnalyticsFeedbackScope.MICRONUTRIENT_DETAIL,
                                                eventId = microFeedback.second,
                                            )
                                        },
                                    )
                                } else {
                                    SubScreenLoadingSkeleton(
                                        title = "Mikro besinler",
                                        onNavigateBack = { activeOverlay = null },
                                    )
                                }
                            }

                            OverlayDestination.SUPPLEMENT_MANAGER -> {
                                val analyticsViewModel: AnalyticsViewModel = viewModel()
                                val supplementDefs by analyticsViewModel.allSupplementDefinitions.collectAsStateWithLifecycle()
                                val suppFeedback by analyticsViewModel.supplementFeedback.collectAsStateWithLifecycle()
                                SupplementManagerScreen(
                                    definitions = supplementDefs,
                                    onSaveDefinition = analyticsViewModel::saveSupplementDefinition,
                                    onToggleActive = analyticsViewModel::toggleSupplementDefinitionActive,
                                    onDeleteDefinition = analyticsViewModel::deleteSupplementDefinition,
                                    onNavigateBack = {
                                        val target = returnToOverlayAfterSupplements
                                        returnToOverlayAfterSupplements = null
                                        activeOverlay = target
                                    },
                                    feedbackMessage = suppFeedback.first,
                                    feedbackEventId = suppFeedback.second,
                                    onClearFeedback = {
                                        analyticsViewModel.clearFeedback(
                                            scope = AnalyticsFeedbackScope.SUPPLEMENT_MANAGER,
                                            eventId = suppFeedback.second,
                                        )
                                    },
                                )
                            }

                            OverlayDestination.BLOOD_LAB_DETAIL -> {
                                val analyticsViewModel: AnalyticsViewModel = viewModel()
                                val bloodLabAnalysis by analyticsViewModel.bloodLabAnalysis.collectAsStateWithLifecycle()
                                val microAnalysis by analyticsViewModel.micronutrientAnalysis.collectAsStateWithLifecycle()
                                val bloodLabRange by analyticsViewModel.bloodLabRange.collectAsStateWithLifecycle()
                                val selectedBiomarker by analyticsViewModel.selectedBiomarker.collectAsStateWithLifecycle()
                                val labFeedback by analyticsViewModel.bloodLabFeedback.collectAsStateWithLifecycle()
                                BloodLabDetailScreen(
                                    analysis = bloodLabAnalysis,
                                    dietaryContext = microAnalysis,
                                    selectedRange = bloodLabRange,
                                    selectedBiomarker = selectedBiomarker,
                                    openBatchSheetInitially = openBloodLabBatchSheetOnEntry,
                                    onSelectRange = analyticsViewModel::selectBloodLabRange,
                                    onSelectBiomarker = analyticsViewModel::selectBiomarker,
                                    onSaveSession = { dateIso, labName, note, entries, existing, fastingState ->
                                        openBloodLabBatchSheetOnEntry = false
                                        analyticsViewModel.saveBloodLabSession(
                                            dateIso = dateIso,
                                            labName = labName,
                                            note = note,
                                            entries = entries,
                                            existing = existing,
                                            fastingState = fastingState,
                                        )
                                    },
                                    onDeleteSession = analyticsViewModel::deleteBloodLabSession,
                                    onNavigateBack = {
                                        openBloodLabBatchSheetOnEntry = false
                                        activeOverlay = null
                                    },
                                    onBatchSheetDismissed = {
                                        openBloodLabBatchSheetOnEntry = false
                                    },
                                    feedbackMessage = labFeedback.first,
                                    feedbackEventId = labFeedback.second,
                                    onClearFeedback = {
                                        analyticsViewModel.clearFeedback(
                                            scope = AnalyticsFeedbackScope.BLOOD_LAB_DETAIL,
                                            eventId = labFeedback.second,
                                        )
                                    },
                                )
                            }

                            OverlayDestination.EDIT_BODY_PROFILE -> {
                                val profileViewModel: ProfileViewModel = viewModel()
                                val profileState by profileViewModel.uiState.collectAsStateWithLifecycle()
                                if (profileState.isLoading) {
                                    SubScreenLoadingSkeleton(
                                        title = "Vücut bilgileri",
                                        onNavigateBack = { activeOverlay = null },
                                    )
                                } else {
                                    EditBodyProfileScreen(
                                        profile = profileState.profile,
                                        onNavigateBack = { activeOverlay = null },
                                        onProfileChange = { sex, age, heightCm, currentWeight, targetWeight, activity, goalType, recalculate ->
                                            profileViewModel.updateBodyProfile(
                                                sex = sex,
                                                age = age,
                                                heightCm = heightCm,
                                                currentWeightKg = currentWeight,
                                                targetWeightKg = targetWeight,
                                                activityLevel = activity,
                                                goalType = goalType,
                                                recalculateGoals = recalculate,
                                            )
                                        },
                                    )
                                }
                            }

                            OverlayDestination.DAILY_GOALS -> {
                                val profileViewModel: ProfileViewModel = viewModel()
                                val profileState by profileViewModel.uiState.collectAsStateWithLifecycle()
                                if (profileState.isLoading) {
                                    SubScreenLoadingSkeleton(
                                        title = "Günlük hedefler",
                                        onNavigateBack = { activeOverlay = null },
                                    )
                                } else {
                                    val analyticsViewModel: AnalyticsViewModel = viewModel()
                                    val metabolismAnalysis by analyticsViewModel.metabolismAnalysis.collectAsStateWithLifecycle()
                                    val dailyGoalsFeedback = profileState.feedback
                                        ?.takeIf { it.scope == ProfileFeedbackScope.DAILY_GOALS }
                                    DailyGoalsScreen(
                                        profile = profileState.profile,
                                        onNavigateBack = { activeOverlay = null },
                                        onGoalsChange = { updatedGoals, source ->
                                            profileViewModel.updateDailyGoals(updatedGoals, source)
                                        },
                                        metabolismAnalysis = metabolismAnalysis,
                                        onRecalculateMifflin = profileViewModel::recalculateWithMifflinStJeor,
                                        onUndoRecalculate = profileViewModel::undoRecalculateGoals,
                                        feedback = dailyGoalsFeedback,
                                        onClearFeedback = {
                                            dailyGoalsFeedback?.eventId?.let(profileViewModel::clearFeedback)
                                        },
                                    )
                                }
                            }

                            OverlayDestination.DIETARY_PREFERENCES -> {
                                val profileViewModel: ProfileViewModel = viewModel()
                                val profileState by profileViewModel.uiState.collectAsStateWithLifecycle()
                                if (profileState.isLoading) {
                                    SubScreenLoadingSkeleton(
                                        title = "Beslenme tercihleri",
                                        onNavigateBack = { activeOverlay = null },
                                    )
                                } else {
                                    val dietaryFeedback = profileState.feedback
                                        ?.takeIf { it.scope == ProfileFeedbackScope.DIETARY_PREFERENCES }
                                    DietaryPreferencesScreen(
                                        profile = profileState.profile,
                                        dislikedFoods = profileState.dislikedFoods,
                                        onNavigateBack = { activeOverlay = null },
                                        onDietaryProfileChange = profileViewModel::updateDietaryProfile,
                                        onAdaptiveMetabolismEnabledChange = profileViewModel::updateAdaptiveMetabolismEnabled,
                                        onRestoreDislikedFood = profileViewModel::restoreDislikedFood,
                                        feedback = dietaryFeedback,
                                        onClearFeedback = {
                                            dietaryFeedback?.eventId?.let(profileViewModel::clearFeedback)
                                        },
                                    )
                                }
                            }

                            OverlayDestination.WATER_REMINDER -> {
                                val profileViewModel: ProfileViewModel = viewModel()
                                val profileState by profileViewModel.uiState.collectAsStateWithLifecycle()
                                if (profileState.isLoading) {
                                    SubScreenLoadingSkeleton(
                                        title = "Su hatırlatıcıları",
                                        onNavigateBack = { activeOverlay = null },
                                    )
                                } else {
                                    WaterReminderScreen(
                                        initialSettings = profileState.profile.waterReminder,
                                        waterGoalMl = profileState.profile.goals.waterMl,
                                        onNavigateBack = { activeOverlay = null },
                                        onSettingsChange = { updatedReminder ->
                                            profileViewModel.updateWaterReminder(updatedReminder)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubScreenLoadingSkeleton(
    title: String,
    onNavigateBack: () -> Unit,
) {
    val colors = NutraTheme.colors
    val collapseState = remember { mutableFloatStateOf(0f) }
    val pulseAlpha = rememberSkeletonPulseAlpha("subScreenLoadingPulse")
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = NutraContentMaxWidth)
                .fillMaxSize()
                .navigationBarsPadding()
                .padding(
                    start = NutraTheme.spacing.screen,
                    end = NutraTheme.spacing.screen,
                    top = statusBarTop + NutraStickySubScreenHeaderTopReservedPadding + 8.dp,
                    bottom = 24.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(NutraTheme.spacing.lg),
        ) {
            repeat(3) {
                NutraCard(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    NutraSkeletonBar(pulseAlpha, Modifier.fillMaxWidth(0.45f).height(14.dp))
                    NutraSkeletonBar(pulseAlpha, Modifier.fillMaxWidth().height(42.dp), shape = NutraTheme.shapes.sm)
                }
            }
        }
        NutraStickyScreenHeader(
            title = title,
            eyebrow = "Yükleniyor...",
            collapseFractionState = collapseState,
            onNavigateBack = onNavigateBack,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }
}
