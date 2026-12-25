package com.grimm.gryshelf.office

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.grimm.gryshelf.BgLog

// WordCraft-style command input (v0.7.3, Director order; WordCraft engine
// itself blocked this run: no AAR, SDK37/NDK29/Gradle-Windows build, alpha
// fidelity -- audit verdict, fallback input rebuild authorized).
//
// The document is the only text truth. This view holds NO editable mirror
// of it: the IME is treated purely as a command source.
//  - commitText            -> insert into the document immediately
//  - setComposingText      -> buffer only (Gboard composing word); it is
//                             committed by commitText (which replaces the
//                             buffer) or flushed by finishComposingText
//  - deleteSurroundingText -> backspace/delete commands to the document
//  - sendKeyEvent DEL/ENTER/TAB -> control-key commands, charCode 0
// The old sentinel BasicTextField withheld everything while composition
// was active (onValueChange kept the IME value and sent nothing), so
// Gboard typing never reached the document and deletion of the sentinel
// was unreachable once composition started. That gate is gone.
// BgLog records lengths/counts only, never text content.
class DocInputView(context: Context) : View(context) {
    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = "Document text input"
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_ACTION_NONE
        outAttrs.initialSelStart = 0
        outAttrs.initialSelEnd = 0
        BgLog.log("ime", "createInputConnection")
        active?.flushComposing("restart")
        return DocInputConnection(this).also { active = it }
    }

    private var active: DocInputConnection? = null
    fun flushComposing(reason: String = "flush") { active?.flushComposing(reason) }
    override fun onDetachedFromWindow() { flushComposing("detach"); super.onDetachedFromWindow() }
    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        if (!gainFocus) flushComposing("focusLoss")
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    private class DocInputConnection(view: View) : BaseInputConnection(view, false) {
        // Gboard composing word, not yet in the document.
        private val composing = StringBuilder()

        fun flushComposing(reason: String) {
            if (EditBus.packageBusy || !EditBus.docReady) return
            EditBus.composingText = ""
            if (composing.isEmpty()) return
            val text = composing.toString()
            composing.setLength(0)
            BgLog.log("ime", "finishComposing flush len=${text.length} reason=$reason")
            EditBus.insertText(text)
        }

        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            // Commit replaces any composing buffer; insert immediately.
            val s = text?.toString().orEmpty()
            composing.setLength(0); EditBus.composingText = "" 
            BgLog.log("ime", "commitText len=${s.length}")
            if (s.isNotEmpty()) EditBus.insertText(s)
            return true
        }

        override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
            composing.setLength(0)
            composing.append(text?.toString().orEmpty())
            EditBus.composingText = composing.toString()
            BgLog.log("ime", "setComposing len=${composing.length}")
            return true
        }

        override fun setComposingRegion(start: Int, end: Int): Boolean = true

        override fun finishComposingText(): Boolean {
            flushComposing("finish")
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            var before = beforeLength.coerceIn(0, 4096)
            val after = afterLength.coerceIn(0, 4096)
            // Backspace inside a composing word edits the buffer first;
            // only the remainder deletes document text.
            if (before > 0 && composing.isNotEmpty()) {
                val drop = minOf(before, composing.length)
                composing.delete(composing.length - drop, composing.length)
                EditBus.composingText = composing.toString()
                before -= drop
            }
            BgLog.log("ime", "deleteSurrounding before=$before after=$after composingLen=${composing.length}")
            if (before > 0) EditBus.deleteBackward(before)
            if (after > 0) EditBus.deleteForward(after)
            return true
        }

        override fun deleteSurroundingTextInCodePoints(
            beforeLength: Int, afterLength: Int,
        ): Boolean = deleteSurroundingText(beforeLength, afterLength)

        override fun sendKeyEvent(event: KeyEvent?): Boolean {
            if (event == null) return false
            val handled = event.keyCode in HANDLED_KEYS || event.unicodeChar != 0
            if (!handled) return false
            if (event.action != KeyEvent.ACTION_DOWN) return true
            when (event.keyCode) {
                KeyEvent.KEYCODE_DEL -> {
                    if (composing.isNotEmpty()) {
                        composing.deleteCharAt(composing.length - 1); EditBus.composingText = composing.toString()
                        BgLog.log("ime", "key DEL composingLen=${composing.length}")
                    } else {
                        BgLog.log("ime", "key DEL")
                        EditBus.key(EditBus.KEY_BACKSPACE, 0)
                    }
                }
                KeyEvent.KEYCODE_FORWARD_DEL -> {
                    BgLog.log("ime", "key FORWARD_DEL")
                    EditBus.key(EditBus.KEY_DELETE, 0)
                }
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    flushComposing("enter")
                    BgLog.log("ime", "key ENTER")
                    EditBus.key(EditBus.KEY_RETURN, 0)
                }
                KeyEvent.KEYCODE_TAB -> {
                    flushComposing("tab")
                    BgLog.log("ime", "key TAB")
                    EditBus.key(EditBus.KEY_TAB, 0)
                }
                else -> {
                    val ch = event.unicodeChar
                    if (ch != 0) {
                        BgLog.log("ime", "key char len=1")
                        EditBus.insertText(ch.toChar().toString())
                    }
                }
            }
            return true
        }

        override fun performEditorAction(editorAction: Int): Boolean {
            flushComposing("editorAction")
            EditBus.key(EditBus.KEY_RETURN, 0)
            return true
        }

        // No local mirror exists to report; empty context keeps the IME in
        // command mode instead of letting it edit a phantom buffer.
        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = ""
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""
        override fun getSelectedText(flags: Int): CharSequence? = null
        override fun getCursorCapsMode(reqModes: Int): Int = 0
        override fun clearMetaKeyStates(states: Int): Boolean = true

        companion object {
            private val HANDLED_KEYS = setOf(
                KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_TAB,
            )
        }
    }
}
