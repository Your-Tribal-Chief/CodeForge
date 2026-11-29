package dev.codeforge.ide.ui

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.webkit.WebView
import dev.codeforge.ide.terminal.ModifierKeys

/**
 * WebView that turns on-screen modifier keys into real Android KeyEvents. WebView converts those into
 * trusted DOM KeyboardEvents, so VS Code keybindings (Ctrl+S, Ctrl+Shift+P, Ctrl+`) work from touch.
 * With CTRL/ALT armed, the next character typed on the soft keyboard is sent as a key chord as well.
 */
@SuppressLint("ViewConstructor")
class CfWebView(context: Context, private val mods: ModifierKeys) : WebView(context) {
    private val charMap: KeyCharacterMap by lazy { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD) }

    private fun armedMeta(): Int {
        var m = 0
        if (mods.ctrl) m = m or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        if (mods.alt) m = m or KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        return m
    }

    private fun disarm() {
        mods.ctrl = false
        mods.alt = false
    }

    /** Sends a key (down + up) with [extraMeta] plus any armed modifiers. */
    fun sendKey(keyCode: Int, extraMeta: Int = 0) {
        val meta = extraMeta or armedMeta()
        val now = SystemClock.uptimeMillis()
        dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta))
        dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta))
        disarm()
    }

    /** Types [ch] as real key events (needed for chords); falls back to text input if unmappable. */
    fun sendChar(ch: Char) {
        val extra = armedMeta()
        val events = charMap.getEvents(charArrayOf(ch))
        if (events == null) {
            evaluateJavascript("document.execCommand('insertText', false, ${org.json.JSONObject.quote(ch.toString())})", null)
        } else {
            for (e in events) {
                dispatchKeyEvent(KeyEvent(e.downTime, e.eventTime, e.action, e.keyCode, e.repeatCount, e.metaState or extra))
            }
        }
        disarm()
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(base, true) {
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                if ((mods.ctrl || mods.alt) && text != null && text.length == 1) {
                    sendChar(text[0].lowercaseChar())
                    return true
                }
                return super.commitText(text, newCursorPosition)
            }
        }
    }
}
