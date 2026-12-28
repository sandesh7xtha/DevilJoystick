package dev.mobilegamepad.input

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.channels.Channel
import kotlin.math.hypot

const val MOUSE_MODE_FLAG = 1 shl 1
const val MOUSE_SCROLL_FLAG = 1 shl 2
const val MOUSE_ZOOM_FLAG = 1 shl 3
const val MOUSE_SHORTCUT_FLAG = 1 shl 4
const val MOUSE_CLICK_FLAG = 1 shl 5
const val KEYBOARD_EVENT_FLAG = 1 shl 6
const val KEYBOARD_MODE_FLAG = 1 shl 7
const val MOUSE_SHORTCUT_SHIFT = 8
const val MOUSE_CLICK_SHIFT = 12

class MutableGamepadState {
    var lx = 0
    var ly = 0
    var rx = 0
    var ry = 0
    var lt = 0
    var rt = 0
    var buttons = 0
    var flags = 0
}

class InputStateHolder {
    @Volatile
    var hapticsEnabled: Boolean = false
        private set

    var lx by mutableIntStateOf(0)
        private set
    var ly by mutableIntStateOf(0)
        private set
    var rx by mutableIntStateOf(0)
        private set
    var ry by mutableIntStateOf(0)
        private set
    var lt by mutableIntStateOf(0)
        private set
    var rt by mutableIntStateOf(0)
        private set
    var buttons by mutableIntStateOf(0)
        private set

    val changes = Channel<Unit>(Channel.CONFLATED)
    private val keyboardEvents = Channel<Int>(Channel.UNLIMITED)
    private var mouseMode = false
    private var keyboardMode = false
    private var layoutEditing = false
    private var pendingMouseX = 0
    private var pendingMouseY = 0
    private var mouseLeftDown = false
    private var mouseRightDown = false
    private var pendingMouseScrollX = 0
    private var pendingMouseScrollY = 0
    private var pendingMouseZoom = 0
    private var pendingMouseShortcut = 0
    private var pendingMouseClick = 0

    @Synchronized
    fun setHapticsEnabled(enabled: Boolean) {
        hapticsEnabled = enabled
    }

    @Synchronized
    fun setLayoutEditing(enabled: Boolean) {
        if (layoutEditing == enabled) return
        layoutEditing = enabled
        if (enabled) {
            lx = 0
            ly = 0
            rx = 0
            ry = 0
            lt = 0
            rt = 0
            buttons = 0
            mouseLeftDown = false
            mouseRightDown = false
            pendingMouseX = 0
            pendingMouseY = 0
            changes.trySend(Unit)
        }
    }

    @Synchronized
    fun setMouseMode(enabled: Boolean) {
        if (mouseMode == enabled && !keyboardMode) return
        mouseMode = enabled
        keyboardMode = false
        lx = 0
        ly = 0
        rx = 0
        ry = 0
        lt = 0
        rt = 0
        buttons = 0
        pendingMouseX = 0
        pendingMouseY = 0
        mouseLeftDown = false
        mouseRightDown = false
        pendingMouseScrollX = 0
        pendingMouseScrollY = 0
        pendingMouseZoom = 0
        pendingMouseShortcut = 0
        pendingMouseClick = 0
        clearKeyboardEvents()
        changes.trySend(Unit)
    }

    @Synchronized
    fun setKeyboardMode(enabled: Boolean) {
        if (keyboardMode == enabled) return
        keyboardMode = enabled
        if (enabled) mouseMode = false
        lx = 0
        ly = 0
        rx = 0
        ry = 0
        lt = 0
        rt = 0
        buttons = 0
        mouseLeftDown = false
        mouseRightDown = false
        pendingMouseX = 0
        pendingMouseY = 0
        clearKeyboardEvents()
        changes.trySend(Unit)
    }

    @Synchronized
    fun sendKeyboardText(text: String) {
        if (!keyboardMode) return
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            keyboardEvents.trySend(codePoint)
            index += Character.charCount(codePoint)
        }
        changes.trySend(Unit)
    }

    @Synchronized
    fun sendKeyboardKey(keyCode: Int) {
        if (!keyboardMode) return
        keyboardEvents.trySend(keyCode)
        changes.trySend(Unit)
    }

    @Synchronized
    fun addMouseDelta(dx: Int, dy: Int) {
        if (layoutEditing || keyboardMode || !mouseMode || (dx == 0 && dy == 0)) return
        pendingMouseX = (pendingMouseX.toLong() + dx).coerceIn(-32768L, 32767L).toInt()
        pendingMouseY = (pendingMouseY.toLong() + dy).coerceIn(-32768L, 32767L).toInt()
        changes.trySend(Unit)
    }

    @Synchronized
    fun addMouseScroll(horizontal: Int, vertical: Int) {
        if (layoutEditing || keyboardMode || !mouseMode || (horizontal == 0 && vertical == 0)) return
        pendingMouseScrollX = (pendingMouseScrollX + horizontal).coerceIn(-127, 127)
        pendingMouseScrollY = (pendingMouseScrollY + vertical).coerceIn(-127, 127)
        changes.trySend(Unit)
    }

    @Synchronized
    fun addMouseZoom(amount: Int) {
        if (layoutEditing || keyboardMode || !mouseMode || amount == 0) return
        pendingMouseZoom = (pendingMouseZoom + amount).coerceIn(-127, 127)
        changes.trySend(Unit)
    }

    @Synchronized
    fun requestMouseShortcut(shortcut: Int) {
        if (layoutEditing || keyboardMode || !mouseMode || shortcut !in 1..5) return
        pendingMouseShortcut = shortcut
        changes.trySend(Unit)
    }

    @Synchronized
    fun requestMouseClick(left: Boolean, double: Boolean = false) {
        if (layoutEditing || keyboardMode || !mouseMode) return
        pendingMouseClick = when {
            left && double -> 3
            !left && double -> 4
            left -> 1
            else -> 2
        }
        changes.trySend(Unit)
    }

    @Synchronized
    fun setMouseButton(left: Boolean, pressed: Boolean) {
        if (layoutEditing || keyboardMode || !mouseMode) return
        if (left && mouseLeftDown != pressed) {
            mouseLeftDown = pressed
            buttons = if (pressed) buttons or (1 shl 14) else buttons and (1 shl 14).inv()
            changes.trySend(Unit)
        } else if (!left && mouseRightDown != pressed) {
            mouseRightDown = pressed
            buttons = if (pressed) buttons or (1 shl 15) else buttons and (1 shl 15).inv()
            changes.trySend(Unit)
        }
    }

    @Synchronized
    fun setStick(left: Boolean, x: Float, y: Float, deadzone: Float = 0.08f) {
        if (layoutEditing || keyboardMode) return
        val magnitude = hypot(x, y)
        val adjusted = if (magnitude <= deadzone) 0f else {
            ((magnitude - deadzone) / (1f - deadzone)).coerceAtMost(1f)
        }
        val directionX = if (magnitude == 0f) 0f else x / magnitude
        val directionY = if (magnitude == 0f) 0f else y / magnitude
        val scaledX = toAxis(directionX * adjusted)
        val scaledY = toAxis(directionY * adjusted)
        if (left) {
            if (lx != scaledX || ly != scaledY) {
                lx = scaledX
                ly = scaledY
                changes.trySend(Unit)
            }
        } else if (rx != scaledX || ry != scaledY) {
            rx = scaledX
            ry = scaledY
            changes.trySend(Unit)
        }
    }

    @Synchronized
    fun setGyroX(value: Float) {
        if (layoutEditing || keyboardMode) return
        val axis = toAxis(value.coerceIn(-1f, 1f))
        if (lx != axis) {
            lx = axis
            changes.trySend(Unit)
        }
    }

    @Synchronized
    fun setButton(bit: Int, pressed: Boolean) {
        if (layoutEditing || keyboardMode) return
        val mask = 1 shl bit
        val updated = if (pressed) buttons or mask else buttons and mask.inv()
        if (updated != buttons) {
            buttons = updated
            changes.trySend(Unit)
        }
    }

    @Synchronized
    fun setTrigger(left: Boolean, amount: Float) {
        if (layoutEditing || keyboardMode) return
        val value = (amount.coerceIn(0f, 1f) * 255f).toInt()
        if (left && lt != value) {
            lt = value
            changes.trySend(Unit)
        } else if (!left && rt != value) {
            rt = value
            changes.trySend(Unit)
        }
    }

    @Synchronized
    fun copyTo(destination: MutableGamepadState) {
        if (keyboardMode) {
            destination.lx = 0
            destination.ly = 0
            destination.rx = 0
            destination.ry = 0
            destination.lt = 0
            destination.rt = 0
            destination.buttons = 0
            var flags = KEYBOARD_MODE_FLAG
            val event = keyboardEvents.tryReceive().getOrNull()
            if (event != null) {
                destination.lx = event and 0xFFFF
                destination.ly = event ushr 16
                flags = flags or KEYBOARD_EVENT_FLAG
                changes.trySend(Unit)
            }
            destination.flags = flags
            return
        }
        if (mouseMode) {
            destination.lx = pendingMouseX
            destination.ly = pendingMouseY
            destination.rx = 0
            destination.ry = 0
            destination.lt = 0
            destination.rt = 0
            destination.buttons =
                (if (mouseLeftDown) 1 shl 14 else 0) or (if (mouseRightDown) 1 shl 15 else 0)
            var flags = MOUSE_MODE_FLAG
            if (pendingMouseShortcut != 0) {
                flags = flags or MOUSE_SHORTCUT_FLAG or
                    (pendingMouseShortcut shl MOUSE_SHORTCUT_SHIFT)
                pendingMouseShortcut = 0
            }
            if (pendingMouseClick != 0) {
                flags = flags or MOUSE_CLICK_FLAG or
                    (pendingMouseClick shl MOUSE_CLICK_SHIFT)
                pendingMouseClick = 0
            }
            when {
                pendingMouseScrollX != 0 || pendingMouseScrollY != 0 -> {
                    destination.lx = pendingMouseScrollX
                    destination.ly = pendingMouseScrollY
                    flags = flags or MOUSE_SCROLL_FLAG
                    pendingMouseScrollX = 0
                    pendingMouseScrollY = 0
                }
                pendingMouseZoom != 0 -> {
                    destination.lx = 0
                    destination.ly = pendingMouseZoom
                    flags = flags or MOUSE_ZOOM_FLAG
                    pendingMouseZoom = 0
                }
                else -> {
                    destination.lx = pendingMouseX
                    destination.ly = pendingMouseY
                    pendingMouseX = 0
                    pendingMouseY = 0
                }
            }
            destination.flags = flags
            return
        }
        destination.lx = lx
        destination.ly = ly
        destination.rx = rx
        destination.ry = ry
        destination.lt = lt
        destination.rt = rt
        destination.buttons = buttons
        destination.flags = 0
    }

    private fun clearKeyboardEvents() {
        while (keyboardEvents.tryReceive().isSuccess) Unit
    }

    private fun toAxis(value: Float): Int = (value.coerceIn(-1f, 1f) * 32767f).toInt()
}
