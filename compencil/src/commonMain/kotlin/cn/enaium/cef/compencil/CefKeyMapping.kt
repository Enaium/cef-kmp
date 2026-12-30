package cn.enaium.cef.compencil

import cn.enaium.cef.CefKeyCodes
import cn.enaium.compencil.ui.Key

private const val VK_LWIN = 0x5B
private const val VK_RWIN = 0x5C
private const val VK_NUMPAD0 = 0x60
private const val VK_NUMPAD1 = 0x61
private const val VK_NUMPAD2 = 0x62
private const val VK_NUMPAD3 = 0x63
private const val VK_NUMPAD4 = 0x64
private const val VK_NUMPAD5 = 0x65
private const val VK_NUMPAD6 = 0x66
private const val VK_NUMPAD7 = 0x67
private const val VK_NUMPAD8 = 0x68
private const val VK_NUMPAD9 = 0x69
private const val VK_MULTIPLY = 0x6A
private const val VK_ADD = 0x6B
private const val VK_SUBTRACT = 0x6D
private const val VK_DECIMAL = 0x6E
private const val VK_DIVIDE = 0x6F

/** Maps a Compencil logical key to a Windows virtual key code accepted by CEF. */
internal fun compencilKeyToVk(key: Key): Int = when (key) {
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

    Key.Digit0 -> CefKeyCodes.NUM_0
    Key.Digit1 -> CefKeyCodes.NUM_1
    Key.Digit2 -> CefKeyCodes.NUM_2
    Key.Digit3 -> CefKeyCodes.NUM_3
    Key.Digit4 -> CefKeyCodes.NUM_4
    Key.Digit5 -> CefKeyCodes.NUM_5
    Key.Digit6 -> CefKeyCodes.NUM_6
    Key.Digit7 -> CefKeyCodes.NUM_7
    Key.Digit8 -> CefKeyCodes.NUM_8
    Key.Digit9 -> CefKeyCodes.NUM_9

    Key.Escape -> CefKeyCodes.ESCAPE
    Key.Tab -> CefKeyCodes.TAB
    Key.Enter, Key.KeypadEnter -> CefKeyCodes.ENTER
    Key.Space -> CefKeyCodes.SPACE
    Key.Backspace -> CefKeyCodes.BACK
    Key.Delete -> CefKeyCodes.DELETE
    Key.Insert -> CefKeyCodes.INSERT
    Key.ArrowLeft -> CefKeyCodes.LEFT
    Key.ArrowRight -> CefKeyCodes.RIGHT
    Key.ArrowUp -> CefKeyCodes.UP
    Key.ArrowDown -> CefKeyCodes.DOWN
    Key.Home -> CefKeyCodes.HOME
    Key.End -> CefKeyCodes.END
    Key.PageUp -> CefKeyCodes.PAGE_UP
    Key.PageDown -> CefKeyCodes.PAGE_DOWN

    Key.LeftShift, Key.RightShift -> CefKeyCodes.SHIFT
    Key.LeftCtrl, Key.RightCtrl -> CefKeyCodes.CONTROL
    Key.LeftAlt, Key.RightAlt -> CefKeyCodes.ALT
    Key.LeftMeta -> VK_LWIN
    Key.RightMeta -> VK_RWIN

    Key.CapsLock -> CefKeyCodes.CAPS_LOCK
    Key.NumLock -> CefKeyCodes.NUM_LOCK
    Key.ScrollLock -> CefKeyCodes.SCROLL_LOCK
    Key.PrintScreen -> CefKeyCodes.PRINT_SCREEN
    Key.Pause -> CefKeyCodes.PAUSE
    Key.Application -> 0x5D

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

    Key.Keypad0 -> VK_NUMPAD0
    Key.Keypad1 -> VK_NUMPAD1
    Key.Keypad2 -> VK_NUMPAD2
    Key.Keypad3 -> VK_NUMPAD3
    Key.Keypad4 -> VK_NUMPAD4
    Key.Keypad5 -> VK_NUMPAD5
    Key.Keypad6 -> VK_NUMPAD6
    Key.Keypad7 -> VK_NUMPAD7
    Key.Keypad8 -> VK_NUMPAD8
    Key.Keypad9 -> VK_NUMPAD9
    Key.KeypadMultiply -> VK_MULTIPLY
    Key.KeypadPlus -> VK_ADD
    Key.KeypadMinus -> VK_SUBTRACT
    Key.KeypadPeriod -> VK_DECIMAL
    Key.KeypadDivide -> VK_DIVIDE

    else -> 0
}

/** Returns the US-layout character produced by [key], respecting shift. */
internal fun compencilKeyCharacter(key: Key, shift: Boolean): Char? = when (key) {
    in Key.A..Key.Z -> {
        val base = 'a'.code + (key.ordinal - Key.A.ordinal)
        if (shift) (base - 32).toChar() else base.toChar()
    }

    in Key.Digit0..Key.Digit9 -> {
        val digit = key.ordinal - Key.Digit0.ordinal
        if (!shift) {
            ('0'.code + digit).toChar()
        } else {
            ")!@#$%^&*(".getOrNull(digit)
        }
    }

    Key.Space -> ' '
    Key.Minus -> if (shift) '_' else '-'
    Key.Equals -> if (shift) '+' else '='
    Key.Comma -> if (shift) '<' else ','
    Key.Period -> if (shift) '>' else '.'
    Key.Slash -> if (shift) '?' else '/'
    Key.Semicolon -> if (shift) ':' else ';'
    Key.Apostrophe -> if (shift) '"' else '\''
    Key.LeftBracket -> if (shift) '{' else '['
    Key.Backslash -> if (shift) '|' else '\\'
    Key.RightBracket -> if (shift) '}' else ']'
    Key.Grave -> if (shift) '~' else '`'

    Key.Exclaim -> '!'
    Key.DoubleQuote -> '"'
    Key.Hash -> '#'
    Key.Dollar -> '$'
    Key.Percent -> '%'
    Key.Ampersand -> '&'
    Key.LeftParen -> '('
    Key.RightParen -> ')'
    Key.Asterisk -> '*'
    Key.Plus -> '+'
    Key.Colon -> ':'
    Key.Less -> '<'
    Key.Greater -> '>'
    Key.Question -> '?'
    Key.At -> '@'
    Key.Caret -> '^'
    Key.Underscore -> '_'
    Key.LeftBrace -> '{'
    Key.Pipe -> '|'
    Key.RightBrace -> '}'
    Key.Tilde -> '~'

    Key.Keypad0 -> '0'
    Key.Keypad1 -> '1'
    Key.Keypad2 -> '2'
    Key.Keypad3 -> '3'
    Key.Keypad4 -> '4'
    Key.Keypad5 -> '5'
    Key.Keypad6 -> '6'
    Key.Keypad7 -> '7'
    Key.Keypad8 -> '8'
    Key.Keypad9 -> '9'
    Key.KeypadMultiply -> '*'
    Key.KeypadPlus -> '+'
    Key.KeypadMinus -> '-'
    Key.KeypadPeriod -> '.'
    Key.KeypadDivide -> '/'
    Key.KeypadEquals -> '='

    else -> null
}
