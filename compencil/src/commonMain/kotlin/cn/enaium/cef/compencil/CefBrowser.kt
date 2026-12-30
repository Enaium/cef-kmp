package cn.enaium.cef.compencil

import cn.enaium.cef.CefEventFlags
import cn.enaium.cef.CefKeyEvent
import cn.enaium.cef.CefKeyEventType
import cn.enaium.cef.CefMouseButton
import cn.enaium.cef.CefRuntime
import cn.enaium.compencil.geometry.Offset
import cn.enaium.compencil.runtime.Composable
import cn.enaium.compencil.runtime.DisposableEffect
import cn.enaium.compencil.runtime.LaunchedEffect
import cn.enaium.compencil.runtime.mutableStateOf
import cn.enaium.compencil.runtime.remember
import cn.enaium.compencil.ui.Box
import cn.enaium.compencil.ui.ContentScale
import cn.enaium.compencil.ui.ExternalSurface
import cn.enaium.compencil.ui.FocusRequester
import cn.enaium.compencil.ui.KeyEvent
import cn.enaium.compencil.ui.LocalDensity
import cn.enaium.compencil.ui.Modifier
import cn.enaium.compencil.ui.NestedScrollConnection
import cn.enaium.compencil.ui.NestedScrollSource
import cn.enaium.compencil.ui.PointerButton
import cn.enaium.compencil.ui.PointerEventType
import cn.enaium.compencil.ui.PointerInputChange
import cn.enaium.compencil.ui.fillMaxSize
import cn.enaium.compencil.ui.focusRequester
import cn.enaium.compencil.ui.focusable
import cn.enaium.compencil.ui.nestedScroll
import cn.enaium.compencil.ui.onKeyEvent
import cn.enaium.compencil.ui.onSizeChanged
import cn.enaium.compencil.ui.pointerInput
import kotlin.math.abs
import kotlin.math.roundToInt

/** Keyboard and mouse state shared between the pointer and key handlers. */
private class CefInputState {
    var shiftDown = false
    var ctrlDown = false
    var altDown = false
    var metaDown = false
    var buttons = 0
    var lastX = 0
    var lastY = 0
    var width = 0
    var height = 0
    var lastClickTime = -1L
    var lastClickX = 0
    var lastClickY = 0
    var clickCount = 0
    var scale = 1f
    var wheelRemainderX = 0f
    var wheelRemainderY = 0f

    /** Accumulates fractional wheel deltas and returns whole CEF deltas. */
    fun consumeWheelDelta(compencilX: Float, compencilY: Float): Pair<Int, Int> {
        // Compencil reports positive deltas toward the bottom/right; CEF uses
        // positive deltaX for scrolling left and positive deltaY for up.
        wheelRemainderX -= compencilX
        wheelRemainderY -= compencilY
        val deltaX = wheelRemainderX.toInt()
        val deltaY = wheelRemainderY.toInt()
        wheelRemainderX -= deltaX
        wheelRemainderY -= deltaY
        return deltaX to deltaY
    }

    fun keyboardModifiers(): Int {
        var flags = 0
        if (shiftDown) flags = flags or CefEventFlags.SHIFT_DOWN
        if (ctrlDown) flags = flags or CefEventFlags.CONTROL_DOWN
        if (altDown) flags = flags or CefEventFlags.ALT_DOWN
        if (metaDown) flags = flags or CefEventFlags.COMMAND_DOWN
        return flags
    }

    fun pointerModifiers(): Int = keyboardModifiers() or buttons

    fun updateModifiers(event: KeyEvent) {
        shiftDown = event.isShiftPressed
        ctrlDown = event.isCtrlPressed
        altDown = event.isAltPressed
        metaDown = event.isMetaPressed
    }

    fun wheelPosition(): Pair<Int, Int> {
        if (lastX == 0 && lastY == 0 && width > 0 && height > 0) {
            return width / 2 to height / 2
        }
        return lastX to lastY
    }
}

private fun cefButton(button: PointerButton): CefMouseButton = when (button) {
    PointerButton.Secondary -> CefMouseButton.Right
    PointerButton.Middle -> CefMouseButton.Middle
    else -> CefMouseButton.Left
}

private fun cefButtonFlag(button: PointerButton): Int = when (button) {
    PointerButton.Secondary -> CefEventFlags.RIGHT_MOUSE_BUTTON
    PointerButton.Middle -> CefEventFlags.MIDDLE_MOUSE_BUTTON
    else -> CefEventFlags.LEFT_MOUSE_BUTTON
}

/**
 * Off-screen CEF browser embedded in Compencil.
 *
 * The application must load and initialize CEF before composing this
 * component. Use [CefRuntime.startDedicatedMessageLoop] before entering the
 * Compencil/SDL loop; on macOS it must be called on the main thread (JVM
 * Compencil uses `-XstartOnFirstThread`, Native `main` is already main).
 *
 * ```kotlin
 * CefRuntime.load(distDir)
 * CefRuntime.startDedicatedMessageLoop(CefSettings())
 * ```
 *
 * Painted frames are copied into an [cn.enaium.compencil.graphics.OffscreenFramePool]
 * and displayed through `ExternalSurface`. Mouse, wheel and keyboard input are
 * forwarded to the page.
 */
@Composable
fun CefBrowser(
    modifier: Modifier = Modifier,
    controller: CefBrowserController = remember { CefBrowserController() },
    url: String = "about:blank",
) {
    check(CefRuntime.isInitialized) {
        "CEF is not initialized. Call CefRuntime.load(...) and CefRuntime.startDedicatedMessageLoop(...) " +
            "(or initialize plus a message pump) before composing CefBrowser."
    }
    val focusRequester = remember { FocusRequester() }
    val input = remember { CefInputState() }
    val size = remember { mutableStateOf(cn.enaium.compencil.geometry.IntSize.Zero) }
    val density = LocalDensity.current.density

    LaunchedEffect(controller, size.value.width, size.value.height, density) {
        if (size.value.width > 0 && size.value.height > 0) {
            val scale = if (density > 0f && density.isFinite()) density else 1f
            input.scale = scale
            input.width = (size.value.width / scale).roundToInt().coerceAtLeast(1)
            input.height = (size.value.height / scale).roundToInt().coerceAtLeast(1)
            controller.onViewSizeChanged(size.value.width, size.value.height, scale)
            controller.ensureCreated(url)
        }
    }
    LaunchedEffect(controller, url, controller.isReady) {
        controller.syncUrl(url)
    }
    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }

    val scrollConnection = remember(controller, input) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.Wheel) return Offset.Zero
                val host = controller.browser?.getHost() ?: return available
                val (x, y) = input.wheelPosition()
                val scale = if (input.scale > 0f && input.scale.isFinite()) input.scale else 1f
                val (deltaX, deltaY) = input.consumeWheelDelta(available.x / scale, available.y / scale)
                if (deltaX != 0 || deltaY != 0) {
                    host.sendMouseWheelEvent(x, y, deltaX, deltaY, input.keyboardModifiers())
                }
                return available
            }
        }
    }

    Box(
        modifier
            .onSizeChanged { size.value = it }
            .focusRequester(focusRequester)
            .focusable()
            .onKeyEvent { event -> handleKeyEvent(controller, input, event) }
            .nestedScroll(scrollConnection)
            .pointerInput { change ->
                handlePointerChange(controller, input, focusRequester, change)
            },
    ) {
        val pool = controller.framePool
        if (pool != null) {
            ExternalSurface(
                frameSource = pool,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
                contentDescription = "CEF browser",
            )
        }
    }
}

private fun handlePointerChange(
    controller: CefBrowserController,
    input: CefInputState,
    focusRequester: FocusRequester,
    change: PointerInputChange,
) {
    val host = controller.browser?.getHost() ?: return
    val scale = if (input.scale > 0f && input.scale.isFinite()) input.scale else 1f
    val x = (change.localPosition.x / scale).roundToInt()
    val y = (change.localPosition.y / scale).roundToInt()
    when (change.type) {
        PointerEventType.Press -> {
            focusRequester.requestFocus()
            host.setFocus(true)
            input.lastX = x
            input.lastY = y
            val button = change.button
            val now = change.uptimeMillis
            val moved = abs(x - input.lastClickX) > 4 || abs(y - input.lastClickY) > 4
            input.clickCount = if (!moved && now - input.lastClickTime in 0..350) input.clickCount + 1 else 1
            input.lastClickTime = now
            input.lastClickX = x
            input.lastClickY = y
            input.buttons = input.buttons or cefButtonFlag(button)
            val modifiers = input.pointerModifiers()
            host.sendMouseMoveEvent(x, y, mouseLeave = false, modifiers = modifiers)
            host.sendMouseClickEvent(
                x, y, cefButton(button), mouseUp = false, clickCount = input.clickCount, modifiers = modifiers,
            )
            change.consume()
        }

        PointerEventType.Release -> {
            input.lastX = x
            input.lastY = y
            val button = change.button
            input.buttons = input.buttons and cefButtonFlag(button).inv()
            host.sendMouseClickEvent(
                x, y, cefButton(button), mouseUp = true,
                clickCount = input.clickCount.coerceAtLeast(1),
                modifiers = input.pointerModifiers(),
            )
            change.consume()
        }

        PointerEventType.Move -> {
            input.lastX = x
            input.lastY = y
            host.sendMouseMoveEvent(x, y, mouseLeave = false, modifiers = input.pointerModifiers())
        }

        PointerEventType.Enter -> {
            input.lastX = x
            input.lastY = y
            host.sendMouseMoveEvent(x, y, mouseLeave = false, modifiers = input.pointerModifiers())
        }

        PointerEventType.Exit -> {
            host.sendMouseMoveEvent(input.lastX, input.lastY, mouseLeave = true, modifiers = 0)
        }

        PointerEventType.Scroll -> Unit
    }
}

private fun handleKeyEvent(
    controller: CefBrowserController,
    input: CefInputState,
    event: KeyEvent,
): Boolean {
    input.updateModifiers(event)
    val host = controller.browser?.getHost() ?: return false
    host.setFocus(true)
    val vk = compencilKeyToVk(event.key)
    val modifiers = input.keyboardModifiers()
    val candidate = compencilKeyCharacter(event.key, event.isShiftPressed)
    val character = candidate?.takeIf {
        it.code > 0x1F && it.code != 0x7F && !event.isCtrlPressed && !event.isMetaPressed
    }
    if (event.isPressed) {
        if (vk != 0) {
            val ch = character ?: 0.toChar()
            host.sendKeyEvent(
                CefKeyEvent(
                    type = CefKeyEventType.RawKeyDown,
                    modifiers = modifiers,
                    windowsKeyCode = vk,
                    character = ch,
                    unmodifiedCharacter = ch,
                ),
            )
        }
        if (character != null) {
            host.sendKeyEvent(
                CefKeyEvent(
                    type = CefKeyEventType.Char,
                    modifiers = modifiers,
                    character = character,
                    unmodifiedCharacter = character,
                ),
            )
        }
        return vk != 0 || character != null
    }

    if (vk != 0) {
        host.sendKeyEvent(
            CefKeyEvent(
                type = CefKeyEventType.KeyUp,
                modifiers = modifiers,
                windowsKeyCode = vk,
            ),
        )
    }
    return vk != 0
}
