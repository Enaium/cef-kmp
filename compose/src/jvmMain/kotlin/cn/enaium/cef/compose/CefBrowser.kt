@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package cn.enaium.cef.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import cn.enaium.cef.CefEventFlags
import cn.enaium.cef.CefKeyCodes
import cn.enaium.cef.CefKeyEvent
import cn.enaium.cef.CefKeyEventType
import cn.enaium.cef.CefMouseButton
import cn.enaium.cef.CefRuntime
import kotlin.concurrent.Volatile
import kotlin.math.roundToInt

/** Keyboard/mouse state shared between pointer and key handlers. */
private class CefInputState {
    @Volatile var shiftDown = false
    @Volatile var ctrlDown = false
    @Volatile var altDown = false
    @Volatile var metaDown = false
    @Volatile var scale = 1f
    var lastX = 0
    var lastY = 0
    var lastClickTime = 0L
    var lastClickX = 0
    var lastClickY = 0
    var clickCount = 0
}

private fun CefInputState.keyboardModifiers(): Int {
    var flags = 0
    if (shiftDown) flags = flags or CefEventFlags.SHIFT_DOWN
    if (ctrlDown) flags = flags or CefEventFlags.CONTROL_DOWN
    if (altDown) flags = flags or CefEventFlags.ALT_DOWN
    if (metaDown) flags = flags or CefEventFlags.COMMAND_DOWN
    return flags
}

private fun pointerModifiers(event: PointerEvent, state: CefInputState): Int {
    var flags = state.keyboardModifiers()
    val buttons = event.buttons
    if (buttons.isPrimaryPressed) flags = flags or CefEventFlags.LEFT_MOUSE_BUTTON
    if (buttons.isSecondaryPressed) flags = flags or CefEventFlags.RIGHT_MOUSE_BUTTON
    if (buttons.isTertiaryPressed) flags = flags or CefEventFlags.MIDDLE_MOUSE_BUTTON
    return flags
}

private fun cefButton(button: PointerButton): CefMouseButton = when (button) {
    PointerButton.Secondary -> CefMouseButton.Right
    PointerButton.Tertiary -> CefMouseButton.Middle
    else -> CefMouseButton.Left
}

/**
 * Off-screen CEF browser embedded in Compose.
 *
 * The application must load and initialize CEF before composing this
 * component. Compose Desktop on macOS owns the main thread (AWT/AppKit), so
 * use [CefRuntime.startDedicatedMessageLoop], which initializes CEF on the
 * macOS main thread and pumps it from the main run loop:
 *
 * ```kotlin
 * CefRuntime.load(distDir)
 * CefRuntime.startDedicatedMessageLoop(CefSettings())
 * ```
 *
 * The browser paints into memory and the resulting frames are drawn as an
 * image; mouse, wheel and keyboard input are forwarded to the page.
 */
@Composable
fun CefBrowser(
    modifier: Modifier = Modifier,
    controller: CefBrowserController = remember { CefBrowserController() },
    url: String = "about:blank",
) {
    check(CefRuntime.isInitialized) {
        "CEF is not initialized. Call CefRuntime.load(...) and CefRuntime.initialize(...) " +
            "or CefRuntime.startDedicatedMessageLoop(...) before composing CefBrowser."
    }
    val focusRequester = remember { FocusRequester() }
    val input = remember { CefInputState() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current.density

    LaunchedEffect(controller, size, density) {
        if (size.width > 0 && size.height > 0) {
            input.scale = density
            controller.onViewSizeChanged(size.width, size.height, density)
            controller.ensureCreated(url)
        }
    }
    LaunchedEffect(controller, url, controller.isReady) {
        controller.syncUrl(url)
    }
    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }

    Box(
        modifier
            .onSizeChanged { size = it }
            .focusRequester(focusRequester)
            .focusable()
            .onFocusChanged { focusState ->
                controller.browser?.getHost()?.setFocus(focusState.isFocused)
            }
            .onPreviewKeyEvent { event ->
                val host = controller.browser?.getHost() ?: return@onPreviewKeyEvent false
                input.shiftDown = event.isShiftPressed
                input.ctrlDown = event.isCtrlPressed
                input.altDown = event.isAltPressed
                input.metaDown = event.isMetaPressed
                val vk = composeKeyToVk(event.key)
                val modifiers = input.keyboardModifiers()
                when (event.type) {
                    KeyEventType.KeyDown -> {
                        val codePoint = event.utf16CodePoint
                        if (vk != 0) {
                            host.sendKeyEvent(
                                CefKeyEvent(
                                    type = CefKeyEventType.RawKeyDown,
                                    modifiers = modifiers,
                                    windowsKeyCode = vk,
                                    nativeKeyCode = event.key.nativeKeyCode,
                                    character = codePoint.toChar(),
                                    unmodifiedCharacter = codePoint.toChar(),
                                ),
                            )
                        }
                        val printable = codePoint > 0x1F && codePoint != 0x7F &&
                            codePoint <= 0xFFFF && !event.isCtrlPressed && !event.isMetaPressed
                        if (printable) {
                            host.sendKeyEvent(
                                CefKeyEvent(
                                    type = CefKeyEventType.Char,
                                    modifiers = modifiers,
                                    character = codePoint.toChar(),
                                    unmodifiedCharacter = codePoint.toChar(),
                                ),
                            )
                        }
                        vk != 0 || printable
                    }

                    KeyEventType.KeyUp -> {
                        if (vk != 0) {
                            host.sendKeyEvent(
                                CefKeyEvent(
                                    type = CefKeyEventType.KeyUp,
                                    modifiers = modifiers,
                                    windowsKeyCode = vk,
                                    nativeKeyCode = event.key.nativeKeyCode,
                                ),
                            )
                        }
                        vk != 0
                    }

                    else -> false
                }
            }
            .pointerInput(controller, focusRequester) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: continue
                        handlePointerEvent(event, change, controller, input, focusRequester)
                    }
                }
            },
    ) {
        val frame = controller.frame
        if (frame != null) {
            Image(
                bitmap = frame,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
            )
        } else {
            Box(Modifier.fillMaxSize().background(Color.Black))
        }
    }
}

private fun handlePointerEvent(
    event: PointerEvent,
    change: PointerInputChange,
    controller: CefBrowserController,
    input: CefInputState,
    focusRequester: FocusRequester,
) {
    val host = controller.browser?.getHost() ?: return
    val scale = if (input.scale > 0f && input.scale.isFinite()) input.scale else 1f
    val x = (change.position.x / scale).roundToInt()
    val y = (change.position.y / scale).roundToInt()
    input.lastX = x
    input.lastY = y
    when (event.type) {
        PointerEventType.Press -> {
            focusRequester.requestFocus()
            host.setFocus(true)
            val button = cefButton(event.button ?: PointerButton.Primary)
            val now = change.uptimeMillis
            val moved = kotlin.math.abs(x - input.lastClickX) > 4 || kotlin.math.abs(y - input.lastClickY) > 4
            input.clickCount = if (!moved && now - input.lastClickTime <= 350L) input.clickCount + 1 else 1
            input.lastClickTime = now
            input.lastClickX = x
            input.lastClickY = y
            val modifiers = pointerModifiers(event, input)
            host.sendMouseMoveEvent(x, y, mouseLeave = false, modifiers = modifiers)
            host.sendMouseClickEvent(x, y, button, mouseUp = false, clickCount = input.clickCount, modifiers = modifiers)
            change.consume()
        }

        PointerEventType.Release -> {
            val button = cefButton(event.button ?: PointerButton.Primary)
            host.sendMouseClickEvent(
                x,
                y,
                button,
                mouseUp = true,
                clickCount = input.clickCount.coerceAtLeast(1),
                modifiers = pointerModifiers(event, input),
            )
            change.consume()
        }

        PointerEventType.Move -> {
            host.sendMouseMoveEvent(x, y, mouseLeave = false, modifiers = pointerModifiers(event, input))
        }

        PointerEventType.Enter -> {
            host.sendMouseMoveEvent(x, y, mouseLeave = false, modifiers = pointerModifiers(event, input))
        }

        PointerEventType.Exit -> {
            host.sendMouseMoveEvent(input.lastX, input.lastY, mouseLeave = true, modifiers = 0)
        }

        PointerEventType.Scroll -> {
            val delta = change.scrollDelta
            // Compose positive scrollDelta is toward the bottom/right; CEF's
            // SendMouseWheelEvent uses positive deltaX for left and positive
            // deltaY for up.
            val deltaX = (-delta.x * 32f).toInt()
            val deltaY = (-delta.y * 32f).toInt()
            if (deltaX != 0 || deltaY != 0) {
                host.sendMouseWheelEvent(x, y, deltaX, deltaY, pointerModifiers(event, input))
            }
            change.consume()
        }
    }
}

private fun composeKeyToVk(key: Key): Int = when (key) {
    Key.Backspace -> CefKeyCodes.BACK
    Key.Tab -> CefKeyCodes.TAB
    Key.Enter -> CefKeyCodes.ENTER
    Key.ShiftLeft, Key.ShiftRight -> CefKeyCodes.SHIFT
    Key.CtrlLeft, Key.CtrlRight -> CefKeyCodes.CONTROL
    Key.AltLeft, Key.AltRight -> CefKeyCodes.ALT
    Key.CapsLock -> CefKeyCodes.CAPS_LOCK
    Key.Escape -> CefKeyCodes.ESCAPE
    Key.Spacebar -> CefKeyCodes.SPACE
    Key.PageUp -> CefKeyCodes.PAGE_UP
    Key.PageDown -> CefKeyCodes.PAGE_DOWN
    Key.MoveEnd -> CefKeyCodes.END
    Key.MoveHome -> CefKeyCodes.HOME
    Key.DirectionLeft -> CefKeyCodes.LEFT
    Key.DirectionUp -> CefKeyCodes.UP
    Key.DirectionRight -> CefKeyCodes.RIGHT
    Key.DirectionDown -> CefKeyCodes.DOWN
    Key.Insert -> CefKeyCodes.INSERT
    Key.Delete -> CefKeyCodes.DELETE
    Key.Zero -> CefKeyCodes.NUM_0
    Key.One -> CefKeyCodes.NUM_1
    Key.Two -> CefKeyCodes.NUM_2
    Key.Three -> CefKeyCodes.NUM_3
    Key.Four -> CefKeyCodes.NUM_4
    Key.Five -> CefKeyCodes.NUM_5
    Key.Six -> CefKeyCodes.NUM_6
    Key.Seven -> CefKeyCodes.NUM_7
    Key.Eight -> CefKeyCodes.NUM_8
    Key.Nine -> CefKeyCodes.NUM_9
    Key.A -> CefKeyCodes.A
    Key.B -> CefKeyCodes.B
    Key.C -> CefKeyCodes.C
    Key.D -> CefKeyCodes.D
    Key.E -> CefKeyCodes.E
    Key.F -> CefKeyCodes.F
    Key.G -> CefKeyCodes.G
    Key.H -> CefKeyCodes.H
    Key.I -> CefKeyCodes.I
    Key.J -> CefKeyCodes.J
    Key.K -> CefKeyCodes.K
    Key.L -> CefKeyCodes.L
    Key.M -> CefKeyCodes.M
    Key.N -> CefKeyCodes.N
    Key.O -> CefKeyCodes.O
    Key.P -> CefKeyCodes.P
    Key.Q -> CefKeyCodes.Q
    Key.R -> CefKeyCodes.R
    Key.S -> CefKeyCodes.S
    Key.T -> CefKeyCodes.T
    Key.U -> CefKeyCodes.U
    Key.V -> CefKeyCodes.V
    Key.W -> CefKeyCodes.W
    Key.X -> CefKeyCodes.X
    Key.Y -> CefKeyCodes.Y
    Key.Z -> CefKeyCodes.Z
    Key.F1 -> CefKeyCodes.F1
    Key.F2 -> CefKeyCodes.F2
    Key.F3 -> CefKeyCodes.F3
    Key.F4 -> CefKeyCodes.F4
    Key.F5 -> CefKeyCodes.F5
    Key.F6 -> CefKeyCodes.F6
    Key.F7 -> CefKeyCodes.F7
    Key.F8 -> CefKeyCodes.F8
    Key.F9 -> CefKeyCodes.F9
    Key.F10 -> CefKeyCodes.F10
    Key.F11 -> CefKeyCodes.F11
    Key.F12 -> CefKeyCodes.F12
    Key.NumLock -> CefKeyCodes.NUM_LOCK
    Key.ScrollLock -> CefKeyCodes.SCROLL_LOCK
    Key.Semicolon -> CefKeyCodes.SEMICOLON
    Key.Equals -> CefKeyCodes.EQUALS
    Key.Comma -> CefKeyCodes.COMMA
    Key.Minus -> CefKeyCodes.MINUS
    Key.Period -> CefKeyCodes.PERIOD
    Key.Slash -> CefKeyCodes.SLASH
    Key.Grave -> CefKeyCodes.BACKTICK
    Key.LeftBracket -> CefKeyCodes.OPEN_BRACKET
    Key.Backslash -> CefKeyCodes.BACKSLASH
    Key.RightBracket -> CefKeyCodes.CLOSE_BRACKET
    Key.Apostrophe -> CefKeyCodes.QUOTE
    else -> 0
}
