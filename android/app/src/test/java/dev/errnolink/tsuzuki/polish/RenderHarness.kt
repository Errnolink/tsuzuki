package dev.errnolink.tsuzuki.polish

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RenderNode
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.ThemeMode
import eu.kanade.tachiyomi.ui.main.MainActivity
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.ContinuationInterceptor
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** A window to draw in, in dp, with what the system keeps of its edges. The notch of a phone on its side is at the left. */
internal enum class Room(
    val folder: String,
    val width: Int,
    val height: Int,
    val status: Int = 28,
    val gestures: Int = 20,
    val notch: Int = 0,
    val buttons: Int = 0,
) {
    Phone("phone", 412, 892),
    PhoneButtons("phone-buttons", 412, 892, gestures = 48),
    Landscape("landscape", 892, 412, status = 24, notch = 36),
    LandscapeButtons("landscape-buttons", 892, 412, status = 24, gestures = 0, notch = 36, buttons = 48),
    Foldable("foldable", 700, 840),
    Tablet("tablet", 800, 1280),
    TabletLandscape("tablet-landscape", 1280, 800),

    /** A half and a third of a tablet on its side. */
    SplitHalf("split-half", 640, 800),
    SplitThird("split-third", 427, 800),
}

internal enum class Look(val suffix: String, val dark: Boolean, val fontScale: Float) {
    Light("light", false, 1f),
    Dark("dark", true, 1f),
    LargeText("light-1.3x", false, 1.3f),
    LargestText("light-1.5x", false, 1.5f),

    /** Only where a scene names it. */
    HugeText("light-2x", false, 2f),
}

/** What the first view is given to, in percent of the window. Every number is read from the layout. */
internal data class Measure(
    val covers: Double,
    val reading: Double,
    val controls: Double,
    val coverWidth: Int,
    val coverHeight: Int,
    val titles: Int,
) {
    val content get() = covers + reading
    val rest get() = 100 - content - controls
}

/** [left], [right] and [bottom] in window pixels. */
internal data class Word(val text: String, val left: Float, val right: Float, val bottom: Float, val alpha: Float)

internal class Window(private var controller: ActivityController<out Activity>) {
    private val frame = RenderNode("frame")
    val activity: Activity get() = controller.get()
    val density get() = activity.resources.displayMetrics.density

    /** Whether fingers and the system's edges reach the window above the activity's. */
    var inDialog = false

    /** Whether menus with a window of their own, as those of a sheet, are seen and drawn too. */
    var withPopups = false

    /** How far the keyboard covers the window, in dp. */
    var keyboard = 0

    /** Runs frames and lets the IO threads finish; one round is 48 ms of app time. */
    fun settle(rounds: Int = 45) {
        repeat(rounds) {
            insets()
            shadowOf(Looper.getMainLooper()).idleFor(48, TimeUnit.MILLISECONDS)
            drawFrame()
            Thread.sleep(12)
        }
    }

    /** Runs frames until [ready], for what waits by the wall clock and not by the clock of the test. */
    fun await(what: String, seconds: Int = 8, ready: Window.() -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!ready()) {
            check(System.nanoTime() < end) { "No $what after $seconds s" }
            settle(1)
        }
    }

    /** One frame of 16 ms, for looking at a movement. */
    fun frame(beforeDraw: () -> Unit = {}) {
        shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS)
        beforeDraw()
        drawFrame()
    }

    /** The words on screen with their place and their opacity as every layer above them leaves it. */
    fun words(accept: (String) -> Boolean): List<Word> = nodes().mapNotNull { node ->
        val text = node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text?.takeIf(accept) ?: return@mapNotNull null
        val at = node.layoutInfo.coordinates.takeIf { it.isAttached } ?: return@mapNotNull null
        val a = at.localToWindow(Offset.Zero)
        val b = at.localToWindow(Offset(at.size.width.toFloat(), at.size.height.toFloat()))
        Word(text, minOf(a.x, b.x), maxOf(a.x, b.x), b.y, at.opacity())
    }

    /** Compose keeps the alpha of a layer to itself. */
    private fun LayoutCoordinates.opacity(): Float {
        val type = generateSequence<Class<*>>(javaClass) { it.superclass }.first { it.simpleName == "NodeCoordinator" }
        fun read(owner: Any, name: String) = type.getDeclaredField(name).apply { isAccessible = true }.get(owner)
        return generateSequence<Any>(this) { read(it, "wrappedBy") }.fold(1f) { alpha, coordinator ->
            if (read(coordinator, "layer") == null) alpha else alpha * read(coordinator, "lastLayerAlpha") as Float
        }
    }

    /** Robolectric windows have no surface and never draw by themselves, and Compose measures while drawing. */
    private fun drawFrame() {
        val view = activity.window.decorView
        view.viewTreeObserver.dispatchOnPreDraw()
        view.draw(frame.beginRecording(view.width, view.height))
        frame.endRecording()
        if (inDialog) windows().drop(1).forEach {
            it.decorView.viewTreeObserver.dispatchOnPreDraw()
            it.decorView.draw(frame.beginRecording(it.decorView.width, it.decorView.height))
            frame.endRecording()
        }
        popups().forEach {
            it.viewTreeObserver.dispatchOnPreDraw()
            it.draw(frame.beginRecording(it.width, it.height))
            frame.endRecording()
        }
    }

    /** Settles, waits for every cover, then lets arrival animations end. */
    fun settleImages() {
        settle(25)
        var quiet = 0
        repeat(200) { if (quiet < 6) { settle(1); quiet = if (PendingImages.count.get() <= 0) quiet + 1 else 0 } }
        settle(30)
        println("NOTE images pending ${PendingImages.count.get()} done ${PendingImages.done.get()}")
    }

    fun insets() {
        val px = { dp: Int -> (dp * density).toInt() }
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(room.status), 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, px(room.buttons), px(room.gestures)))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px(keyboard)))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(px(room.notch), 0, 0, 0))
            .build()
        activity.window.decorView.dispatchApplyWindowInsets(insets.toWindowInsets())
        if (inDialog) windows().last().decorView.dispatchApplyWindowInsets(insets.toWindowInsets())
    }

    fun navigator(): Navigator {
        val field = MainActivity::class.java.getDeclaredField("navigator").apply { isAccessible = true }
        repeat(50) { (field.get(activity) as Navigator?)?.let { return it }; settle(1) }
        error("The home navigator never appeared")
    }

    /** Layout nodes of the screen a new one covers. Voyager keeps them alive underneath; measuring must not see them. */
    private val covered = mutableSetOf<Int>()

    fun coverScreen() { walkLayout { covered += it.semanticsId } }

    fun push(screen: Screen) { settleImages(); coverScreen(); navigator().push(screen) }

    /** Sheets open in a window of their own, above the activity's. */
    private fun windows(): List<android.view.Window> = listOfNotNull(
        activity.window,
        ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.takeIf { it.decorView.width > 0 },
    )

    /** The windows of open menus, which belong to no activity and to no dialog. */
    fun popups(): List<View> {
        if (!withPopups) return emptyList()
        val type = Class.forName("android.view.WindowManagerGlobal")
        val views = type.getDeclaredField("mViews").apply { isAccessible = true }.get(type.getMethod("getInstance").invoke(null)) as List<*>
        return views.filterIsInstance<View>().filter { it.javaClass.simpleName == "PopupLayout" && it.width > 0 }
    }

    /** What another app shows behind a window that lets it through. */
    var behind: ((Canvas) -> Unit)? = null

    private fun Bitmap.overOther(): Bitmap {
        val other = behind ?: return this
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            Canvas(it).run { other(this); drawBitmap(this@overOther, 0f, 0f, null) }
            recycle()
        }
    }

    fun save(file: File) {
        val layers = windows().map(::copy).let { listOf(it.first().overOther()) + it.drop(1) }
        val bitmap = layers.first()
        layers.drop(1).forEach { Canvas(bitmap).drawBitmap(it, 0f, 0f, null); it.recycle() }
        popups().forEach { view ->
            val at = view.layoutParams as android.view.WindowManager.LayoutParams
            val copy = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val request = PixelCopy.Request.Builder.ofWindow(view).setSourceRect(Rect(0, 0, view.width, view.height)).setDestinationBitmap(copy).build()
            var result = -1
            PixelCopy.request(request, { it.run() }) { result = it.status }
            repeat(100) { if (result < 0) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) } }
            check(result == PixelCopy.SUCCESS) { "PixelCopy of a menu failed: $result" }
            Canvas(bitmap).drawBitmap(copy, at.x.toFloat(), at.y.toFloat(), null)
            copy.recycle()
        }
        file.parentFile!!.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    /** The window now, over what is behind it. */
    internal fun shot(): Bitmap {
        val layers = windows().map(::copy).let { listOf(it.first().overOther()) + it.drop(1) }
        layers.drop(1).forEach { Canvas(layers.first()).drawBitmap(it, 0f, 0f, null); it.recycle() }
        return layers.first()
    }

    /** [count] pictures of one movement side by side, one every [every] frames, from [top] to [bottom] of the window in dp. */
    fun strip(file: File, count: Int, every: Int = 2, top: Int = 0, bottom: Int = room.height, scale: Float = 0.5f, before: (Int) -> Unit = {}) {
        val from = (top * density).toInt()
        val height = ((bottom - top) * density).toInt()
        val width = activity.window.decorView.width
        val cell = Bitmap.createBitmap((width * scale).toInt() + 6, (height * scale).toInt(), Bitmap.Config.ARGB_8888)
        val sheet = Bitmap.createBitmap(cell.width * count, cell.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(sheet)
        repeat(count) { index ->
            before(index)
            // A frame that is not drawn leaves out layers of the next one.
            repeat(every - 1) { frame(); shot().recycle() }
            frame()
            val picture = shot()
            canvas.drawBitmap(
                picture, Rect(0, from, width, from + height),
                Rect(index * cell.width, 0, index * cell.width + cell.width - 6, cell.height), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG),
            )
            picture.recycle()
        }
        file.parentFile!!.mkdirs()
        file.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        cell.recycle()
        sheet.recycle()
    }

    private fun copy(window: android.view.Window): Bitmap {
        val view = window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val done = CountDownLatch(1)
        var result = -1
        PixelCopy.request(window, Rect(0, 0, view.width, view.height), bitmap, { result = it; done.countDown() }, Handler(Looper.getMainLooper()))
        repeat(100) { if (done.count > 0) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5) } }
        check(result == PixelCopy.SUCCESS) { "PixelCopy failed: $result" }
        return bitmap
    }

    private fun roots(): List<RootForTest> {
        val out = mutableListOf<RootForTest>()
        fun visit(view: View) {
            if (view is RootForTest) out += view
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        windows().forEach { visit(it.decorView) }
        popups().forEach(::visit)
        return out
    }

    /** Whether what a screen reader never meets is left out. */
    var asHeard = false

    fun nodes(): List<SemanticsNode> = roots().flatMap { root ->
        val out = mutableListOf<SemanticsNode>()
        fun visit(node: SemanticsNode) { out += node; if (!asHeard || !node.config.isClearingSemantics) node.children.forEach(::visit) }
        visit(root.semanticsOwner.unmergedRootSemanticsNode)
        out
    }

    /** Taps the first node whose text or description matches. */
    fun tap(label: String, opensScreen: Boolean = false, settles: Boolean = true): Boolean {
        val target = nodes().firstOrNull { node ->
            node.id !in covered && node.label().any { it == label } && generateSequence(node) { it.parent }.any { it.config.getOrNull(SemanticsActions.OnClick) != null }
        } ?: return false
        if (opensScreen) coverScreen()
        generateSequence(target) { it.parent }.first { it.config.getOrNull(SemanticsActions.OnClick) != null }
            .config[SemanticsActions.OnClick].action?.invoke()
        if (settles) settle(20)
        return true
    }

    /** Types [text] into the field called [label], in place of what is there. */
    fun typeInto(label: String, text: String) {
        val field = nodes().first { node -> node.id !in covered && node.label().any { it == label } && node.config.getOrNull(SemanticsActions.SetText) != null }
        field.config[SemanticsActions.SetText].action?.invoke(androidx.compose.ui.text.AnnotatedString(text))
        settle(12)
    }

    /** Taps the first control whose name starts with [label]: "Reading, 13 titles". */
    fun tapStart(label: String, settles: Boolean = true): Boolean =
        nodes().firstOrNull { node -> node.id !in covered && node.config.getOrNull(SemanticsActions.OnClick) != null && node.label().any { it.startsWith(label) } }
            ?.config?.get(SemanticsActions.OnClick)?.action?.invoke().also { if (settles) settle(20) } ?: false

    /** Holds the first control with this name, the way a long press or a screen reader's action does. */
    fun hold(label: String): Boolean {
        val target = nodes().firstOrNull { node -> node.id !in covered && node.label().any { it == label } } ?: return false
        val held = generateSequence(target) { it.parent }.firstOrNull { it.config.getOrNull(SemanticsActions.OnLongClick) != null } ?: return false
        held.config[SemanticsActions.OnLongClick].action?.invoke()
        settle(30)
        return true
    }

    /** Moves the page up by [dp] without a finger. */
    fun scrollPage(dp: Float) {
        nodes().first { it.id !in covered && it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null && it.boundsInWindow.height > 300 * density }
            .config[SemanticsActions.ScrollBy].action?.invoke(0f, dp * density)
        settle(12)
    }

    /** Scrolls the page to its end. */
    fun scrollToEnd() {
        repeat(20) {
            val scroll = nodes().firstNotNullOfOrNull { node -> node.config.getOrNull(SemanticsActions.ScrollBy)?.takeIf { node.id !in covered && node.boundsInWindow.height > 300 * density } }
            scroll?.action?.invoke(0f, 500f * density)
            settle(6)
        }
        settle(20)
    }

    /** Scrolls the page until [label] is laid out. */
    fun reveal(label: String): Boolean {
        repeat(12) {
            if (nodes().any { node -> node.id !in covered && node.label().any { it == label } }) return true
            val scroll = nodes().firstNotNullOfOrNull { node -> node.config.getOrNull(SemanticsActions.ScrollBy)?.takeIf { node.id !in covered && node.boundsInWindow.height > 300 } }
            scroll?.action?.invoke(0f, 600f)
            settle(12)
        }
        return false
    }

    private var downAt = 0L

    /** One step of a finger, or of two, at window pixels. */
    fun touch(action: Int, fingers: List<Offset>, settles: Boolean = true) {
        val now = android.os.SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downAt = now
        val ids = fingers.mapIndexed { i, _ -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }.toTypedArray()
        val at = fingers.map { MotionEvent.PointerCoords().apply { x = it.x; y = it.y; pressure = 1f; size = 1f } }.toTypedArray()
        val event = MotionEvent.obtain(downAt, now, action, fingers.size, ids, at, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
        if (inDialog) windows().last().decorView.dispatchTouchEvent(event) else activity.dispatchTouchEvent(event)
        event.recycle()
        if (settles) settle(1)
    }

    /** Moves a finger from [from] to [to] in steps; the finger stays down unless [lift]. */
    fun drag(from: Offset, to: Offset, lift: Boolean = true, steps: Int = 8) {
        touch(MotionEvent.ACTION_DOWN, listOf(from))
        for (i in 1..steps) touch(MotionEvent.ACTION_MOVE, listOf(from + (to - from) * (i / steps.toFloat())))
        if (lift) touch(MotionEvent.ACTION_UP, listOf(to))
    }

    /** A short, quick throw: a move every frame, as on a phone. */
    fun fling(from: Offset, to: Offset, steps: Int = 5) {
        fun step(action: Int, at: Offset) { touch(action, listOf(at), settles = false); frame() }
        step(MotionEvent.ACTION_DOWN, from)
        for (i in 1..steps) step(MotionEvent.ACTION_MOVE, from + (to - from) * (i / steps.toFloat()))
        step(MotionEvent.ACTION_UP, to)
    }

    /** The finger rests, so that it does not throw anything when it is lifted. */
    fun hold(at: Offset) = repeat(8) { touch(MotionEvent.ACTION_MOVE, listOf(at)) }

    fun lift(at: Offset) = touch(MotionEvent.ACTION_UP, listOf(at))

    /** One push of the finger up the page, without a fling. */
    fun scroll() {
        val page = activity.window.decorView
        drag(Offset(page.width / 2f, page.height * 0.85f), Offset(page.width / 2f, page.height * 0.2f), lift = false)
        settle(4)
        touch(MotionEvent.ACTION_UP, listOf(Offset(page.width / 2f, page.height * 0.2f)))
    }

    fun press(at: Offset) {
        touch(MotionEvent.ACTION_DOWN, listOf(at))
        touch(MotionEvent.ACTION_UP, listOf(at))
    }

    /** Bounds of the first control with this description, in window pixels. */
    fun bounds(label: String) = nodes().first { node -> node.label().any { it == label } }.boundsInWindow

    fun close() {
        if (!opened.remove(this)) return
        controller.pause().stop().destroy()
        settle(2)
    }

    /**
     * Android ended the process in the background: only the saved state comes back, as bytes. An intent in [arriving]
     * is what brought the task back: Android hands it over after the activity is made and before it resumes.
     */
    fun restoredAfterDeath(vararg arriving: Intent): Window {
        val intent = Intent(activity.intent)
        val state = android.os.Bundle()
        controller.pause().stop().saveInstanceState(state).destroy()
        settle(2)
        val bytes = android.os.Parcel.obtain().run { writeBundle(state); marshall().also { recycle() } }
        val back = android.os.Parcel.obtain().run { unmarshall(bytes, 0, bytes.size); setDataPosition(0); readBundle(activity.javaClass.classLoader).also { recycle() } }
        val again = Robolectric.buildActivity(activity.javaClass, intent)
        opened -= this
        if (arriving.isEmpty()) {
            again.setup(back)
        } else {
            again.create(back).start().restoreInstanceState(back).postCreate(back)
            arriving.forEach(again::newIntent)
            again.resume().visible().topActivityResumed(true)
        }
        return Window(again).apply { opened += this; insets(); settle() }
    }

    /** Another app is in front. */
    fun leave() { controller.pause().stop() }

    /** Brought back by [arriving], which Android hands over before the activity resumes. */
    fun comeBack(vararg arriving: Intent) {
        controller.restart().start()
        arriving.forEach(controller::newIntent)
        controller.resume()
        // Compose hears of what an activity writes by itself through a queue that ends with the first test.
        Snapshot.sendApplyNotifications()
    }

    /** [arriving] reaches the activity while it is in front: Android pauses it for that moment. */
    fun receive(vararg arriving: Intent) {
        controller.pause()
        arriving.forEach(controller::newIntent)
        controller.resume()
        // Compose hears of what an activity writes by itself through a queue that ends with the first test.
        Snapshot.sendApplyNotifications()
    }

    /** Turns or unfolds the screen: the activity is made again from what it saved. */
    fun turn(look: Look, to: Room) {
        room = to
        qualify(look)
        val app = RuntimeEnvironment.getApplication()
        controller.configurationChange(android.content.res.Configuration(app.resources.configuration))
        // A new activity has no window until it is shown.
        if (!activity.window.decorView.isAttachedToWindow) controller.visible()
        insets()
        settle()
        settleImages()
    }

    private fun walkLayout(visitNode: (LayoutInfo) -> Unit) = roots().forEach { root ->
        fun visit(info: Any) {
            visitNode(info as LayoutInfo)
            val children = info.javaClass.methods.first { it.name.startsWith("getChildren") && it.parameterCount == 0 }.invoke(info) as List<*>
            children.forEach { it?.let(::visit) }
        }
        visit(root.javaClass.methods.first { it.name == "getRoot" && it.parameterCount == 0 }.invoke(root)!!)
    }

    /** Every layer that casts an elevation shadow now, with the outline it casts it from. Compose keeps its layers to itself. */
    fun lifted(): List<GraphicsLayer> {
        val out = mutableSetOf<GraphicsLayer>()
        walkLayout { info ->
            if (!info.isPlaced) return@walkLayout
            info.getModifierInfo().forEach { modifier ->
                val type = generateSequence<Class<*>>(modifier.coordinates.javaClass) { it.superclass }.first { it.simpleName == "NodeCoordinator" }
                val owned = type.getDeclaredField("layer").apply { isAccessible = true }.get(modifier.coordinates) ?: return@forEach
                val layer = owned.javaClass.declaredFields.first { it.type == GraphicsLayer::class.java }.apply { isAccessible = true }.get(owned) as GraphicsLayer
                if (layer.shadowElevation > 0f) out += layer
            }
        }
        return out.toList()
    }

    /** Pictures: the covers and pages, found by the painter that Coil installs. */
    internal fun pictures() = drawn({ w, h -> w / density >= 32 && h / density >= 40 && h > w * 1.1f }) {
        it.startsWith("coil3.compose.") && it.endsWith("ContentPainterElement") || it.startsWith("androidx.compose.ui.draw.PainterElement")
    }

    private fun texts() = drawn { it.startsWith("androidx.compose.foundation.text.modifiers.Text") }

    /** [shaped] judges the whole size of a node, so a cover that the screen's edge cuts is still a cover. */
    private fun drawn(shaped: (Int, Int) -> Boolean = { _, _ -> true }, byModifier: (String) -> Boolean): List<androidx.compose.ui.geometry.Rect> {
        val out = mutableListOf<androidx.compose.ui.geometry.Rect>()
        walkLayout { info ->
            if (info.semanticsId in covered) return@walkLayout
            info.getModifierInfo().forEach { modifier ->
                if (byModifier(modifier.modifier.javaClass.name) && modifier.coordinates.size.let { shaped(it.width, it.height) }) {
                    modifier.coordinates.visible()?.let(out::add)
                }
            }
        }
        return out
    }

    /** What a look at the picture easily misses: touch areas under 48 dp, words that are cut, and words on top of each other. */
    fun faults(): List<String> {
        val d = density
        val screen = androidx.compose.ui.geometry.Rect(0f, 0f, room.width * d, room.height * d)
        val seen = nodes().filter { it.id !in covered && it.layoutInfo.isPlaced && it.boundsInWindow.let { at -> at.width > 1 && at.height > 1 && at.overlaps(screen) } }
        fun name(node: SemanticsNode): String = node.label().joinToString(" ").ifBlank {
            generateSequence(listOf(node)) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten().flatMap { it.label() }.take(3).joinToString(" ")
        }.replace("\n", " ").take(60)
        val small = seen.filter { node ->
            val at = node.boundsInWindow
            // Cut by the edge of the window or of a list, its size here says nothing.
            val whole = at.width >= node.size.width - 1 && at.height >= node.size.height - 1
            whole && node.config.getOrNull(SemanticsActions.OnClick) != null && node.config.getOrNull(SemanticsProperties.Disabled) == null &&
                node.touchBoundsInRoot.let { it.width < 47.5f * d || it.height < 47.5f * d }
        }.map { "small\t${name(it)}\t${(it.touchBoundsInRoot.width / d).toInt()} x ${(it.touchBoundsInRoot.height / d).toInt()}" }
        val words = seen.filter { it.config.getOrNull(SemanticsProperties.Text) != null }
        val cut = words.mapNotNull { node ->
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
            val result = results.firstOrNull() ?: return@mapNotNull null
            val dots = (0 until result.lineCount).any(result::isLineEllipsized)
            if (dots || result.hasVisualOverflow) "cut\t${name(node)}\t${if (dots) "ends in dots" else "runs over"}" else null
        }
        val over = words.flatMapIndexed { i, a ->
            words.drop(i + 1).mapNotNull { b ->
                val both = a.boundsInWindow.intersect(b.boundsInWindow)
                val related = generateSequence(a) { it.parent }.any { it.id == b.id } || generateSequence(b) { it.parent }.any { it.id == a.id }
                if (!related && both.width > 4 * d && both.height > 4 * d) "over\t${name(a)} | ${name(b)}\t${(both.width / d).toInt()} x ${(both.height / d).toInt()}" else null
            }
        }
        return (small + cut + over).distinct()
    }

    private fun LayoutCoordinates.visible() = if (isAttached) boundsInWindow().takeIf { it.width > 1 && it.height > 1 } else null

    fun measure(pageIsContent: Boolean = false): Measure {
        val d = density
        val grid = Array(room.height) { ByteArray(room.width) }
        fun fill(r: androidx.compose.ui.geometry.Rect, value: Byte, over: Boolean) {
            for (y in (r.top / d).toInt().coerceAtLeast(0) until (r.bottom / d).toInt().coerceAtMost(room.height)) {
                for (x in (r.left / d).toInt().coerceAtLeast(0) until (r.right / d).toInt().coerceAtMost(room.width)) {
                    if (over || grid[y][x] == 0.toByte()) grid[y][x] = value
                }
            }
        }
        val covers = pictures()
        if (pageIsContent) {
            fill(androidx.compose.ui.geometry.Rect(0f, 0f, room.width * d, room.height * d), 1, true)
        } else {
            covers.forEach { fill(it, 1, true) }
        }
        val all = nodes().filter { it.id !in covered && !it.boundsInWindow.isEmpty }
        val window = room.width * room.height * d * d
        val controls = all.filter { node ->
            val role = node.config.getOrNull(SemanticsProperties.Role)
            val bounds = node.boundsInWindow
            val compact = bounds.width < room.width * d * 0.86f && bounds.height < 90 * d
            val press = node.config.getOrNull(SemanticsActions.OnClick) != null || role in ControlRoles ||
                node.config.getOrNull(SemanticsProperties.EditableText) != null ||
                node.config.getOrNull(SemanticsActions.SetProgress) != null
            press && compact && bounds.width * bounds.height < window * 0.2f && covers.none { bounds.contains(it.center) }
        }
        controls.forEach { fill(it.boundsInWindow, 3, true) }
        texts().forEach { fill(it, 2, false) }
        fun share(value: Int) = grid.sumOf { row -> row.count { it.toInt() == value } } * 100.0 / (room.width * room.height)
        val largest = covers.groupingBy { (it.width / d).toInt() }.eachCount().maxByOrNull { (w, n) -> w.toLong() * n }?.key ?: 0
        return Measure(
            covers = share(1), reading = share(2), controls = share(3),
            coverWidth = largest,
            coverHeight = covers.filter { (it.width / d).toInt() == largest }.maxOfOrNull { (it.height / d).toInt() } ?: 0,
            titles = covers.count { it.height > it.width * 1.1f && it.bottom < room.height * d },
        )
    }

    private val ControlRoles = setOf(Role.Button, Role.Tab, Role.Switch, Role.Checkbox, Role.RadioButton)

    companion object {
        private var room = Room.Phone

        private fun qualify(look: Look) = RuntimeEnvironment.setQualifiers(
            "sw${minOf(room.width, room.height)}dp-w${room.width}dp-h${room.height}dp-${if (room.width > room.height) "land" else "port"}-" +
                "${if (look.dark) "night" else "notnight"}-xhdpi",
        )

        fun configure(look: Look, room: Room = Room.Phone) {
            this.room = room
            // Frames follow the harness clock; unpaused, an endless spinner would advance it forever.
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            qualify(look)
            RuntimeEnvironment.setFontScale(look.fontScale)
            Injekt.get<UiPreferences>().themeMode().set(if (look.dark) ThemeMode.DARK else ThemeMode.LIGHT)
        }

        private val opened = mutableListOf<Window>()

        /** A scene that failed leaves its window open, and the header of the app belongs to the process: it would write into the next picture. */
        fun closeAll() = opened.toList().forEach { runCatching { it.close() } }

        /** A new app starts without the windows of the last one. */
        fun forgetAll() = opened.clear()

        fun last(): Window? = opened.lastOrNull()

        fun home(): Window = open(MainActivity::class.java, Intent(Intent.ACTION_MAIN))

        fun <T : Activity> open(type: Class<T>, intent: Intent): Window {
            wakeComposeDispatcher()
            val controller = Robolectric.buildActivity(type, intent.setClass(RuntimeEnvironment.getApplication(), type))
            val window = Window(controller.setup())
            opened += window
            window.insets()
            return window
        }
    }
}

internal fun SemanticsNode.label(): List<String> =
    config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
        config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

private var dispatcherApp: android.app.Application? = null

/**
 * Compose keeps the main dispatcher of the first app a process starts. Robolectric drops that app's
 * posted work between tests, so the dispatcher waits for a callback that never comes and the next
 * app draws nothing. It gets the new app's choreographer and forgets what it had posted.
 */
private fun wakeComposeDispatcher() {
    val app = RuntimeEnvironment.getApplication()
    if (dispatcherApp === app) return
    val first = dispatcherApp == null
    dispatcherApp = app
    if (first) return
    val dispatcher = AndroidUiDispatcher.Main[ContinuationInterceptor]!!
    val clock = AndroidUiDispatcher.Main[MonotonicFrameClock]!!
    fun set(owner: Any, name: String, value: Any) =
        owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(owner, value)
    listOf(dispatcher, clock).forEach { set(it, "choreographer", Choreographer.getInstance()) }
    set(dispatcher, "scheduledTrampolineDispatch", false)
    set(dispatcher, "scheduledFrameDispatch", false)
}
