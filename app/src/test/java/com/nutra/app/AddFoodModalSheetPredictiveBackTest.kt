package com.nutra.app

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.nutra.app.core.designsystem.NutraPredictiveBackOverlayHost
import com.nutra.app.core.designsystem.NutraTheme
import com.nutra.app.core.designsystem.PredictiveBackOverlayState
import com.nutra.app.core.designsystem.rememberPredictiveBackOverlayState
import com.nutra.app.domain.model.FoodCategory
import com.nutra.app.domain.model.FoodItem
import com.nutra.app.domain.model.MealType
import com.nutra.app.feature.dashboard.LoggingSheetUiState
import com.nutra.app.feature.logging.AddFoodModalSheet
import kotlinx.collections.immutable.persistentListOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], qualifiers = "w411dp-h915dp-xxhdpi", application = Application::class)
class AddFoodModalSheetPredictiveBackTest {

    private val eggFood = FoodItem(
        id = 1L,
        name = "Haşlanmış Yumurta",
        subtitle = "1 Adet",
        category = FoodCategory.BREAKFAST,
        caloriesPer100g = 155,
        proteinPer100g = 13f,
        carbsPer100g = 1.1f,
        fatPer100g = 11f,
        defaultUnitLabel = "1 Adet",
        defaultUnitGrams = 50f,
    )

    private val oatsFood = FoodItem(
        id = 2L,
        name = "Yulaf Ezmesi",
        subtitle = "1 Kase",
        category = FoodCategory.BREAKFAST,
        caloriesPer100g = 379,
        proteinPer100g = 13.2f,
        carbsPer100g = 67.7f,
        fatPer100g = 6.5f,
        defaultUnitLabel = "1 Kase",
        defaultUnitGrams = 50f,
    )

    private fun pumpFrames(count: Int) {
        val looper = shadowOf(Looper.getMainLooper())
        repeat(count) {
            looper.idleFor(Duration.ofMillis(16))
        }
    }

    private fun performPredictiveBack(dialog: ComponentDialog) {
        dialog.onBackPressedDispatcher.dispatchOnBackStarted(
            BackEventCompat(10f, 300f, 0.05f, BackEventCompat.EDGE_LEFT),
        )
        pumpFrames(2)
        dialog.onBackPressedDispatcher.dispatchOnBackProgressed(
            BackEventCompat(90f, 300f, 0.5f, BackEventCompat.EDGE_LEFT),
        )
        pumpFrames(2)
        dialog.onBackPressedDispatcher.onBackPressed()
        pumpFrames(25)
    }

    @Suppress("DEPRECATION")
    private fun configureChoreographer() {
        ShadowChoreographer.setPostFrameCallbackDelay(16)
    }

    private fun findComposeRootView(root: View): View? {
        if (root is RootForTest) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findComposeRootView(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun findSemanticsNode(
        dialog: ComponentDialog,
        predicate: (SemanticsNode) -> Boolean,
    ): Pair<View, SemanticsNode>? {
        val decorView = dialog.window?.decorView ?: return null
        val composeView = findComposeRootView(decorView) ?: return null
        val rootForTest = composeView as RootForTest
        rootForTest.measureAndLayoutForTest()
        val nodes = rootForTest.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        val match = nodes.firstOrNull(predicate) ?: return null
        return composeView to match
    }

    private fun tapNodeByTextOrDescription(dialog: ComponentDialog, label: String): String {
        var lastBounds: androidx.compose.ui.geometry.Rect? = null
        var stableFrames = 0
        var target: Pair<View, SemanticsNode>? = null
        repeat(100) {
            val found = findSemanticsNode(dialog) { node ->
                val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                val descriptions = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                texts.any { it.text == label } || descriptions.any { it == label }
            }
            if (found != null) {
                val (view, node) = found
                val b = node.boundsInRoot
                val inBounds = b.width > 0f && b.height > 0f &&
                    b.center.x in 0f..view.width.toFloat() &&
                    b.center.y in 0f..view.height.toFloat()
                if (inBounds && b == lastBounds) {
                    stableFrames++
                    if (stableFrames >= 3) {
                        target = found
                        return@repeat
                    }
                } else {
                    stableFrames = 0
                }
                lastBounds = b
                target = found
            }
            pumpFrames(1)
        }
        assertNotNull("Expected visible semantics node with label '$label'", target)
        val (composeView, node) = target!!
        val bounds = node.boundsInRoot
        assertTrue(
            "Expected non-empty bounds for '$label' inside ${composeView.width}x${composeView.height} but got $bounds",
            bounds.width > 0f && bounds.height > 0f,
        )
        val cx = bounds.center.x
        val cy = bounds.center.y
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, cx, cy, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        val up = MotionEvent.obtain(downTime, downTime + 40L, MotionEvent.ACTION_UP, cx, cy, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        val downHandled: Boolean
        val upHandled: Boolean
        try {
            downHandled = composeView.dispatchTouchEvent(down)
            pumpFrames(2)
            upHandled = composeView.dispatchTouchEvent(up)
            pumpFrames(30)
        } finally {
            down.recycle()
            up.recycle()
        }
        return "label=$label, view=${composeView.width}x${composeView.height}, bounds=$bounds, down=$downHandled, up=$upHandled, stable=$stableFrames"
    }

    @Test
    fun addFoodModalSheet_systemBackFromPortionAndCustomFoodRestoresTouchInteractivity() {
        configureChoreographer()
        ShadowDialog.reset()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f)

        var dialog: ComponentDialog? = null
        try {
            var sheetState by mutableStateOf(
                LoggingSheetUiState(
                    activeLoggingMealType = MealType.BREAKFAST,
                    isCatalogLoading = false,
                    rankedFoods = persistentListOf(eggFood, oatsFood),
                ),
            )
            var dismissSheetCount = 0
            var closePortionCount = 0
            var closeCustomCount = 0

            activity.setContent {
                NutraTheme {
                    AddFoodModalSheet(
                        state = sheetState,
                        searchQuery = "",
                        onDismiss = { dismissSheetCount++ },
                        onDismissSheetFeedback = {},
                        onSelectMealType = {},
                        onSearchQueryChange = {},
                        onSelectCategory = {},
                        onSelectFavoritesOnly = {},
                        onSelectFoodForPortion = { food ->
                            sheetState = sheetState.copy(selectedFoodForPortion = food)
                        },
                        onQuickAddFood = {},
                        onClosePortionPicker = {
                            closePortionCount++
                            sheetState = sheetState.copy(selectedFoodForPortion = null)
                        },
                        onOpenCustomFoodCreator = {
                            sheetState = sheetState.copy(isCreatingCustomFood = true, selectedFoodForPortion = null)
                        },
                        onCloseCustomFoodCreator = {
                            closeCustomCount++
                            sheetState = sheetState.copy(isCreatingCustomFood = false)
                        },
                        onToggleFavorite = {},
                        onConfirmLogFood = { _, _, _, _ -> },
                        onLogSmartCombo = {},
                        onCustomFoodDraftChange = {},
                        onCreateAndLogCustomFood = { _, _, _, _, _, _, _, _ -> },
                    )
                }
            }

            pumpFrames(60)
            dialog = ShadowDialog.getLatestDialog() as? ComponentDialog
            assertNotNull("ModalBottomSheet dialog should be active", dialog)
            val dlg = dialog!!

            // 1. Tap a food row in catalog -> opens portion detail -> perform phone back gesture -> returns to catalog
            val tap1 = tapNodeByTextOrDescription(dlg, eggFood.name)
            assertEquals("Tapping food should open portion detail ($tap1)", eggFood, sheetState.selectedFoodForPortion)

            performPredictiveBack(dlg)
            assertEquals("Portion picker should close via predictive back", 1, closePortionCount)
            assertNull("selectedFoodForPortion should be cleared", sheetState.selectedFoodForPortion)
            assertEquals("Bottom sheet itself should stay open", 0, dismissSheetCount)

            // 2. Tap another food row in catalog after system back -> must remain interactive and open portion detail!
            tapNodeByTextOrDescription(dlg, oatsFood.name)
            assertEquals(
                "Catalog must accept real touch taps after returning from portion detail via system back",
                oatsFood,
                sheetState.selectedFoodForPortion,
            )

            // Also verify top-left header back button still works cleanly
            tapNodeByTextOrDescription(dlg, "Geri")
            assertEquals("Header back button should close portion picker", 2, closePortionCount)
            assertNull("selectedFoodForPortion should be cleared", sheetState.selectedFoodForPortion)
            assertEquals(0, dismissSheetCount)

            // 3. Tap custom food '+' button right of search box -> perform phone back gesture -> returns to catalog
            tapNodeByTextOrDescription(dlg, "Özel besin oluştur")
            assertTrue("Tapping '+' button should open custom food page", sheetState.isCreatingCustomFood)

            performPredictiveBack(dlg)
            assertEquals("Custom food page should close via predictive back", 1, closeCustomCount)
            assertFalse("isCreatingCustomFood should be cleared", sheetState.isCreatingCustomFood)
            assertEquals("Bottom sheet itself should stay open after custom food back", 0, dismissSheetCount)

            // 4. Tap a food row again after returning from custom food via system back -> must remain interactive!
            tapNodeByTextOrDescription(dlg, eggFood.name)
            assertEquals(
                "Catalog must accept real touch taps after returning from custom food via system back",
                eggFood,
                sheetState.selectedFoodForPortion,
            )

            performPredictiveBack(dlg)
            assertEquals("Portion picker should close cleanly via predictive back again", 3, closePortionCount)
            assertNull(sheetState.selectedFoodForPortion)
            assertEquals(0, dismissSheetCount)
        } finally {
            dialog?.dismiss()
            pumpFrames(5)
            controller.pause().stop().destroy()
            pumpFrames(10)
            ShadowDialog.reset()
        }
    }

    @Test
    fun addFoodModalSheet_reducedMotionAsyncDismissDoesNotDeadlockOverlay() {
        configureChoreographer()
        ShadowDialog.reset()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

        var dialog: ComponentDialog? = null
        try {
            var sheetState by mutableStateOf(
                LoggingSheetUiState(
                    activeLoggingMealType = MealType.LUNCH,
                    isCatalogLoading = false,
                    rankedFoods = persistentListOf(eggFood, oatsFood),
                ),
            )
            var closePortionCount = 0
            var dismissSheetCount = 0

            activity.setContent {
                NutraTheme {
                    AddFoodModalSheet(
                        state = sheetState,
                        searchQuery = "",
                        onDismiss = { dismissSheetCount++ },
                        onDismissSheetFeedback = {},
                        onSelectMealType = {},
                        onSearchQueryChange = {},
                        onSelectCategory = {},
                        onSelectFavoritesOnly = {},
                        onSelectFoodForPortion = { food ->
                            sheetState = sheetState.copy(selectedFoodForPortion = food)
                        },
                        onQuickAddFood = {},
                        onClosePortionPicker = {
                            closePortionCount++
                            // Simulate asynchronous ViewModel/StateFlow emission one frame later
                            android.os.Handler(Looper.getMainLooper()).postDelayed(
                                { sheetState = sheetState.copy(selectedFoodForPortion = null) },
                                16L,
                            )
                        },
                        onOpenCustomFoodCreator = {
                            sheetState = sheetState.copy(isCreatingCustomFood = true, selectedFoodForPortion = null)
                        },
                        onCloseCustomFoodCreator = {
                            sheetState = sheetState.copy(isCreatingCustomFood = false)
                        },
                        onToggleFavorite = {},
                        onConfirmLogFood = { _, _, _, _ -> },
                        onLogSmartCombo = {},
                        onCustomFoodDraftChange = {},
                        onCreateAndLogCustomFood = { _, _, _, _, _, _, _, _ -> },
                    )
                }
            }

            pumpFrames(60)
            dialog = ShadowDialog.getLatestDialog() as? ComponentDialog
            assertNotNull("ModalBottomSheet dialog should be active", dialog)
            val dlg = dialog!!

            tapNodeByTextOrDescription(dlg, eggFood.name)
            assertEquals(eggFood, sheetState.selectedFoodForPortion)

            performPredictiveBack(dlg)

            assertEquals(1, closePortionCount)
            assertNull(sheetState.selectedFoodForPortion)
            assertEquals(0, dismissSheetCount)

            // Verify catalog is still touch-interactive after reduced-motion + async ViewModel dismissal
            tapNodeByTextOrDescription(dlg, oatsFood.name)
            assertEquals(
                "Catalog must remain touch-interactive after reduced-motion async back dismissal",
                oatsFood,
                sheetState.selectedFoodForPortion,
            )
        } finally {
            Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f)
            dialog?.dismiss()
            pumpFrames(5)
            controller.pause().stop().destroy()
            pumpFrames(10)
            ShadowDialog.reset()
        }
    }

    @Test
    fun overlayHost_localFunctionReferenceAndVetoedDismissNeverLockOutInput() {
        configureChoreographer()
        ShadowDialog.reset()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1.0f)

        try {
            var destination by mutableStateOf<String?>(null)
            var vetoDismiss by mutableStateOf(true)
            var overlayState: PredictiveBackOverlayState<String>? = null
            var dismissedValue: String? = null

            activity.setContent {
                val current = destination
                fun localDismiss() {
                    dismissedValue = current
                    if (!vetoDismiss) {
                        destination = null
                    }
                }
                NutraTheme {
                    val state = rememberPredictiveBackOverlayState(current)
                    overlayState = state
                    Box(Modifier.fillMaxSize()) {
                        NutraPredictiveBackOverlayHost(
                            currentDestination = current,
                            state = state,
                            onDismiss = ::localDismiss,
                        ) { page ->
                            Text(page)
                        }
                    }
                }
            }

            pumpFrames(10)
            destination = "Detail"
            pumpFrames(20)

            // 1. Vetoed dismiss: handler runs localDismiss with latest captured value ("Detail"),
            //    and overlay recovers to non-committing visible state instead of staying locked.
            activity.onBackPressedDispatcher.dispatchOnBackStarted(
                BackEventCompat(10f, 300f, 0.05f, BackEventCompat.EDGE_LEFT),
            )
            pumpFrames(2)
            activity.onBackPressedDispatcher.onBackPressed()
            pumpFrames(25)

            val state = overlayState!!
            assertEquals("Latest local function reference capture must be invoked", "Detail", dismissedValue)
            assertEquals("Detail", state.renderedDestination)
            assertFalse("Vetoed dismiss must not leave isCommittingExit stuck true", state.isCommittingExit)
            assertTrue("Overlay must recover to visible (commitExitProgress == 0f)", state.commitExitProgress.value < 0.01f)

            // 2. Allow dismiss: overlay exits cleanly and clears renderedDestination + isCommittingExit.
            vetoDismiss = false
            pumpFrames(5)
            activity.onBackPressedDispatcher.dispatchOnBackStarted(
                BackEventCompat(10f, 300f, 0.05f, BackEventCompat.EDGE_LEFT),
            )
            pumpFrames(2)
            activity.onBackPressedDispatcher.onBackPressed()
            pumpFrames(25)

            assertNull(destination)
            assertNull(state.renderedDestination)
            assertFalse(state.isCommittingExit)
        } finally {
            controller.pause().stop().destroy()
            pumpFrames(10)
            ShadowDialog.reset()
        }
    }
}
