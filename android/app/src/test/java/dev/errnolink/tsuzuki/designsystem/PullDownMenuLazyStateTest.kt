package dev.errnolink.tsuzuki.designsystem

import android.app.Application
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Transition
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.tooling.CompositionData
import androidx.compose.runtime.tooling.CompositionGroup
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.util.concurrent.TimeUnit

private class NoOpApplier : AbstractApplier<Unit>(Unit) {
    override fun insertBottomUp(index: Int, instance: Unit) = Unit
    override fun insertTopDown(index: Int, instance: Unit) = Unit
    override fun move(from: Int, to: Int, count: Int) = Unit
    override fun remove(index: Int, count: Int) = Unit
    override fun onClear() = Unit
}

private class SteppingFrameClock : MonotonicFrameClock {
    private var frameNanos = 0L
    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
        frameNanos += 16_666_666L
        return onFrame(frameNanos)
    }
}

private fun collectSlotObjects(data: CompositionData): List<Any> {
    val result = mutableListOf<Any>()
    fun walk(group: CompositionGroup) {
        group.data.forEach { item ->
            if (item != null) result.add(item)
        }
        group.compositionGroups.forEach(::walk)
    }
    data.compositionGroups.forEach(::walk)
    return result
}

private val MENU_STATE_TYPES = setOf(
    "MenuLiquid",
    "MenuDragSession",
    "PullDownMenuPositionProvider",
    "SubmenuHolder",
    "SubmenuFootprint",
)

private fun findAllocatedMenuState(slots: List<Any>): List<Any> =
    slots.filter { item ->
        item is Animatable<*, *> ||
            item is Transition<*> ||
            item is PullDownMenuPositionProvider ||
            item is SubmenuHolder ||
            item::class.java.simpleName in MENU_STATE_TYPES
    }

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PullDownMenuLazyStateTest {

    private fun composeClosedPullDownMenu(
        reducedMotion: Boolean,
        extraRecompositions: Int = 0,
    ): Pair<List<Any>, Int> = runBlocking {
        val parentJob = SupervisorJob()
        val scope = CoroutineScope(parentJob + Dispatchers.Unconfined + SteppingFrameClock())
        val recomposer = Recomposer(scope.coroutineContext)
        val recomposeRunner = scope.launch { recomposer.runRecomposeAndApplyChanges() }

        val app = RuntimeEnvironment.getApplication()
        val haptics = Haptics.of(app)
        val tick = mutableIntStateOf(0)
        var capturedData: CompositionData? = null
        val composition = Composition(NoOpApplier(), recomposer)

        val tablesReadyJobs = parentJob.children.toSet()
        val effectJobsBefore = parentJob.children.flatMap { it.children }.toSet()

        try {
            composition.setContent {
                capturedData = currentComposer.compositionData
                val ignoredTick = tick.intValue
                CompositionLocalProvider(
                    LocalContext provides app,
                    LocalConfiguration provides app.resources.configuration,
                    LocalView provides View(app),
                    LocalDensity provides Density(3f),
                    LocalHaptics provides haptics,
                    LocalGlassContext provides null,
                    LocalTsuzukiMotion provides TsuzukiMotion(reduced = reducedMotion),
                    LocalTsuzukiComponentLabels provides TsuzukiComponentLabels(),
                ) {
                    GlassMenu(
                        expanded = false,
                        label = "Tile $ignoredTick",
                        actions = listOf(ContextMenuAction("Open", onClick = {})),
                        onDismissRequest = {},
                    )
                }
            }

            repeat(extraRecompositions) {
                Snapshot.withMutableSnapshot { tick.intValue++ }
            }

            val slots = collectSlotObjects(requireNotNull(capturedData))
            val newParentJobs = parentJob.children.count { it !in tablesReadyJobs }
            val newEffectJobs = parentJob.children.flatMap { it.children }.count { it !in effectJobsBefore }
            slots to (newParentJobs + newEffectJobs)
        } finally {
            composition.dispose()
            recomposer.cancel()
            recomposer.join()
            scope.cancel()
        }
    }

    @Test
    fun closedTileCreatesNoAnimationStateOrEffects() {
        val (slots, launchedChildren) = composeClosedPullDownMenu(
            reducedMotion = false,
            extraRecompositions = 2,
        )

        val allocated = findAllocatedMenuState(slots)
        assertTrue(
            "Closed PullDownMenuSeeded allocated menu animation/state objects: ${allocated.map { it::class.java.simpleName }}",
            allocated.isEmpty(),
        )
        assertEquals(
            "Closed PullDownMenuSeeded launched coroutines while closed",
            0,
            launchedChildren,
        )
    }

    @Test
    fun closedTileCreatesNoAnimationStateOrEffectsUnderReducedMotion() {
        val (slots, launchedChildren) = composeClosedPullDownMenu(reducedMotion = true)

        val allocated = findAllocatedMenuState(slots)
        assertTrue(
            "Closed PullDownMenuSeeded (reduced motion) allocated: ${allocated.map { it::class.java.simpleName }}",
            allocated.isEmpty(),
        )
        assertEquals(0, launchedChildren)
    }

    @Test
    fun openingMountsMenuAndInterruptingCloseKeepsItAliveUntilLanded() {
        val controller = org.robolectric.Robolectric.buildActivity(androidx.activity.ComponentActivity::class.java).setup()
        val activity = controller.get()
        val expanded = mutableStateOf(false)
        var capturedData: CompositionData? = null

        val composeView = androidx.compose.ui.platform.ComposeView(activity).apply {
            setContent {
                capturedData = currentComposer.compositionData
                TsuzukiTheme(reducedMotion = false) {
                    GlassMenu(
                        expanded = expanded.value,
                        label = "Tile",
                        actions = listOf(ContextMenuAction("Open", onClick = {})),
                        onDismissRequest = { expanded.value = false },
                    )
                }
            }
        }
        activity.setContentView(composeView)
        fun pumpFrames(count: Int = 2) {
            repeat(count) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            }
        }
        pumpFrames()

        fun allSlots(): List<Any> = collectSlotObjects(requireNotNull(capturedData))

        // Closed: PullDownMenuSeeded has not allocated any menu animation/state objects.
        assertTrue(
            "Expected no menu state while closed, found ${findAllocatedMenuState(allSlots()).map { it::class.java.simpleName }}",
            findAllocatedMenuState(allSlots()).isEmpty(),
        )

        // Open: mounts PullDownMenuMounted and creates MenuLiquid + position provider.
        Snapshot.withMutableSnapshot { expanded.value = true }
        pumpFrames()
        val openedSlots = allSlots()
        val liquidOnOpen = openedSlots.firstOrNull { it::class.java.simpleName == "MenuLiquid" }
        val providerOnOpen = openedSlots.filterIsInstance<PullDownMenuPositionProvider>().firstOrNull()
        assertNotNull("Expected MenuLiquid once menu opens", liquidOnOpen)
        assertNotNull("Expected PullDownMenuPositionProvider once menu opens", providerOnOpen)

        // Put MenuLiquid in its landed-open state (morph == 1, label == 0) so closing runs the full
        // drain animation, then interrupt the close mid-flight: the same MenuLiquid and position
        // provider must remain mounted in place.
        val morphField = liquidOnOpen!!.javaClass.getDeclaredField("morph").apply { isAccessible = true }
        val labelField = liquidOnOpen.javaClass.getDeclaredField("label").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val morphAnim = morphField.get(liquidOnOpen) as Animatable<Float, *>
        @Suppress("UNCHECKED_CAST")
        val labelAnim = labelField.get(liquidOnOpen) as Animatable<Float, *>
        runBlocking {
            morphAnim.snapTo(1f)
            labelAnim.snapTo(0f)
        }

        Snapshot.withMutableSnapshot { expanded.value = false }
        pumpFrames(1)
        assertSame(
            "Closing menu must keep its MenuLiquid mounted until landed",
            liquidOnOpen,
            allSlots().firstOrNull { it::class.java.simpleName == "MenuLiquid" },
        )

        Snapshot.withMutableSnapshot { expanded.value = true }
        pumpFrames(1)
        val interruptedSlots = allSlots()
        assertSame(
            "Interrupting a close must reuse the live MenuLiquid in place",
            liquidOnOpen,
            interruptedSlots.firstOrNull { it::class.java.simpleName == "MenuLiquid" },
        )
        assertSame(
            "Interrupting a close must reuse the live PullDownMenuPositionProvider",
            providerOnOpen,
            interruptedSlots.filterIsInstance<PullDownMenuPositionProvider>().firstOrNull(),
        )

        // Close from rest (morph == 0, presence == 1): cancels pour, lands, and unmounts.
        runBlocking {
            morphAnim.snapTo(0f)
            labelAnim.snapTo(1f)
        }
        Snapshot.withMutableSnapshot { expanded.value = false }
        pumpFrames()
        val afterLanded = findAllocatedMenuState(allSlots())
        assertFalse("Closed menu after landing should not retain MenuLiquid", afterLanded.any { it::class.java.simpleName == "MenuLiquid" })
        assertTrue(
            "Closed menu after landing should release all menu state, found: ${afterLanded.map { it::class.java.simpleName }}",
            afterLanded.isEmpty(),
        )

        controller.destroy()
    }

    @Test
    fun seededPositionProviderPreservesOffsetBottomInsetAndOutset() {
        val provider = PullDownMenuPositionProvider(
            offsetPx = IntOffset(6, 10),
            marginPx = 16,
            padPx = 24,
            bottomInsetPx = 120,
            outsetPx = 12,
        )
        val pos = provider.calculatePosition(
            anchorBounds = IntRect(920, 80, 1040, 128),
            windowSize = IntSize(1080, 2400),
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = IntSize(648, 448),
        )
        assertEquals(IntOffset(458, 90), provider.contentOffset)
        assertEquals(IntOffset(458 - 24, 90 - 24), pos)
        assertEquals(MenuAlign.End, provider.placement.align)
        assertEquals(MenuGrow.Down, provider.placement.grow)
    }
}
