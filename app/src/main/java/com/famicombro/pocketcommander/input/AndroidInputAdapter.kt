package com.famicombro.pocketcommander.input

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal data class ConnectedController(val profile: ControllerProfile, val name: String, val deviceId: Int)

internal data class DiagnosticEvent(val details: String, val actions: List<InputAction> = emptyList())

internal class AndroidInputAdapter(
    context: Context
) : InputManager.InputDeviceListener {
    private val manager = context.getSystemService(InputManager::class.java)
    private val store = InputBindingStore(context)
    var browserHandler: ((InputAction) -> Boolean)? = null
    var onSelectionEnded: (() -> Unit)? = null
    var onSettingsBack: (() -> Unit)? = null
    private var diagnosticsReturn = InputMode.SETTINGS
    private var diagnosticBackPending = false

    private val router = InputRouter(store.load()) { action ->
        when (mode) {
            InputMode.BROWSER -> browserHandler?.invoke(action) == true
            InputMode.SETTINGS -> if (action == InputAction.BACK) {
                onSettingsBack?.invoke() ?: show(InputMode.BROWSER)
                true
            } else false
            InputMode.DIAGNOSTICS -> if (action == InputAction.BACK) {
                diagnosticBackPending = true
                true
            } else false
            InputMode.LEARNING -> false
        }
    }
    init {
        router.onActionReleased = { action ->
            if (action == InputAction.SELECT) onSelectionEnded?.invoke()
            if (action == InputAction.BACK && diagnosticBackPending) closeDiagnostics()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private data class AxisKey(val device: Int, val source: Int, val axis: Int)
    private val backPair = BackKeyPair()
    private val axes = mutableMapOf<AxisKey, AxisLatch>()
    private val consumedAxes = mutableSetOf<AxisKey>()
    private var installedWindow: Window? = null
    private var original: Window.Callback? = null
    private var interceptor: Window.Callback? = null

    var mode by mutableStateOf(InputMode.BROWSER)
        private set
    var layout by mutableStateOf(router.layout)
        private set
    var devices by mutableStateOf<List<ConnectedController>>(emptyList())
        private set
    var diagnostics by mutableStateOf<List<DiagnosticEvent>>(emptyList())
        private set
    var learning by mutableStateOf<InputAction?>(null)
        private set
    var candidate by mutableStateOf<InputPress?>(null)
        private set
    var ambiguous by mutableStateOf(false)
        private set

    private var repeatScheduled = false

    private val repeatTick = object : Runnable {
        override fun run() {
            router.repeat(SystemClock.uptimeMillis())
            repeatScheduled = false
            scheduleRepeat()
        }
    }

    fun install(window: Window) {
        if (installedWindow != null) return
        val callback = window.callback ?: return
        val bridge = object : Window.Callback by callback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                handleKey(event) || callback.dispatchKeyEvent(event)

            override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
                handleMotion(event) || callback.dispatchGenericMotionEvent(event)
        }
        original = callback
        interceptor = bridge
        installedWindow = window
        window.callback = bridge
        manager?.registerInputDeviceListener(this, handler)
        refreshDevices()
    }

    fun dispose() {
        browserHandler = null
        onSettingsBack = null
        reset()
        onSelectionEnded = null
        manager?.unregisterInputDeviceListener(this)
        installedWindow?.let { window ->
            if (window.callback === interceptor) window.callback = original
        }
        original = null
        interceptor = null
        installedWindow = null
    }

    fun show(newMode: InputMode) {
        if (newMode != mode) {
            if (newMode == InputMode.DIAGNOSTICS) diagnosticsReturn = mode
            diagnosticBackPending = false
            onSelectionEnded?.invoke()
        }
        mode = newMode
        router.mode = newMode
        stopRepeat()
        if (newMode != InputMode.LEARNING) {
            learning = null
            candidate = null
            ambiguous = false
        }
    }

    fun learn(action: InputAction) {
        show(InputMode.LEARNING)
        learning = action
        candidate = null
        ambiguous = false
        axes.values.forEach { it.requireNeutral() }
    }

    fun conflict(): InputAction? {
        val captured = candidate ?: return null
        val associated = layout.action(captured.profile, captured.binding)
        return associated?.takeIf { it != learning }
    }

    fun confirm(): ControllerProfile? {
        val captured = candidate ?: return null
        val profile = captured.profile ?: return null
        val action = learning ?: return null
        save(layout.assign(profile, action, captured.binding))
        show(InputMode.SETTINGS)
        return profile
    }

    fun remove(profile: ControllerProfile, action: InputAction) = save(layout.remove(profile, action))

    fun resetLayout(profile: ControllerProfile) = save(layout.reset(profile))

    fun closeDiagnostics() = show(diagnosticsReturn)

    fun observeSystemBack() {
        if (mode == InputMode.DIAGNOSTICS) log("Android Back callback", emptyList())
    }

    fun resetAllLayouts() = save(InputLayout())

    fun clearDiagnostics() {
        diagnostics = emptyList()
    }

    fun stopRepeating() {
        router.stopRepeating()
        stopRepeat()
    }

    private fun save(value: InputLayout) {
        layout = value
        router.layout = value
        store.save(value)
    }

    private fun handleKey(event: KeyEvent): Boolean {
        val recording = mode == InputMode.DIAGNOSTICS
        val device = event.device
        val profile = device?.takeUnless { it.isVirtual }?.profile()
        val binding = InputBinding(event.source, key = event.keyCode, scan = event.scanCode)
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        val actionName = when (event.action) {
            KeyEvent.ACTION_DOWN -> "DOWN"
            KeyEvent.ACTION_UP -> "UP"
            else -> "UNKNOWN"
        }
        val eligible = isBindableKey(event.keyCode) && (down || up) && (mode != InputMode.BROWSER || device != null)
        val result = if (eligible) {
            router.handle(InputPress(event.deviceId, profile, binding), down, event.repeatCount, event.eventTime)
        } else {
            InputResult(false, null)
        }
        val hardwareKey = BackKeyPair.HardwareKey(event.deviceId, event.scanCode, event.eventTime)
        if (result.consumed && result.action == InputAction.BACK && down && event.repeatCount == 0 &&
            mode != InputMode.LEARNING
        ) {
            backPair.remember(hardwareKey)
        }
        val handledBackAlias = event.keyCode == KeyEvent.KEYCODE_BACK && (down || up) &&
            backPair.consume(hardwareKey, down)
        if (candidate == null && !ambiguous) candidate = result.candidate
        if (recording) {
            log(
                "KeyEvent · ${device?.description(event.deviceId) ?: "Device ID ${event.deviceId}"}\n" +
                    "${KeyEvent.keyCodeToString(event.keyCode)} (${event.keyCode}) · ScanCode ${event.scanCode}" +
                    " · Source 0x${event.source.toString(16)}\n" +
                    "Action $actionName (${event.action}) · RepeatCount ${event.repeatCount}" +
                    " · Pressed: ${if (down) "yes" else if (up) "no" else "—"}" +
                    "\nDefault: ${InputLayout().action(profile, binding)?.name ?: "—"}" +
                    " · Profile override: ${profile?.let { layout.overrides(it).isNotEmpty() } == true}",
                listOfNotNull(result.action)
            )
        }
        scheduleRepeat()
        return result.consumed || handledBackAlias
    }

    private fun handleMotion(event: MotionEvent): Boolean {
        val device = event.device ?: return false
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) &&
            !event.isFromSource(InputDevice.SOURCE_GAMEPAD) &&
            !event.isFromSource(InputDevice.SOURCE_DPAD)
        ) return false
        if (event.actionMasked != MotionEvent.ACTION_MOVE) return false
        val profile = device.profile()
        val transitions = mutableListOf<InputPress>()
        val actions = linkedSetOf<InputAction>()
        val recording = mode == InputMode.DIAGNOSTICS
        val axisReport = if (recording) StringBuilder() else null
        var consumed = recording || mode == InputMode.LEARNING
        for (axis in supportedAxes) {
            val range = device.getMotionRange(axis, event.source) ?: continue
            val key = AxisKey(event.deviceId, event.source, axis)
            val latch = axes.getOrPut(key) {
                AxisLatch().apply {
                    if (mode != InputMode.LEARNING &&
                        (axis == MotionEvent.AXIS_HAT_X || axis == MotionEvent.AXIS_HAT_Y || axis == MotionEvent.AXIS_LTRIGGER || axis == MotionEvent.AXIS_RTRIGGER)
                    ) sample(0f)
                }
            }
            val value = event.getAxisValue(axis)
            val previous = latch.direction
            val direction = latch.sample(normalizeAxis(axis, value, range.min, range.max, range.flat))
            if (previous != direction) {
                if (previous != 0) {
                    val press = InputPress(event.deviceId, profile, InputBinding(event.source, axis = axis, direction = previous))
                    val result = router.handle(press, false, 0, event.eventTime)
                    consumed = consumedAxes.remove(key) || result.consumed || consumed
                    result.action?.let(actions::add)
                }
                if (direction != 0) {
                    val press = InputPress(event.deviceId, profile, InputBinding(event.source, axis = axis, direction = direction))
                    val result = router.handle(press, true, 0, event.eventTime)
                    result.action?.let(actions::add)
                    result.candidate?.let(transitions::add)
                    if (result.consumed) consumedAxes.add(key)
                }
            } else if (recording && direction != 0) {
                val binding = InputBinding(event.source, axis = axis, direction = direction)
                layout.action(profile, binding)?.let(actions::add)
            }
            consumed = key in consumedAxes || consumed
            axisReport?.appendLine(
                "${MotionEvent.axisToString(axis)} = $value [${range.min}, ${range.max}], flat ${range.flat}, direction $direction"
            )
        }
        if (candidate == null && !ambiguous) {
            candidate = transitions.singleOrNull()
            ambiguous = transitions.size > 1
        }
        if (ambiguous && axes.values.all { it.direction == 0 }) ambiguous = false
        if (axisReport != null) {
            log(
                "MotionEvent · ${device.description(event.deviceId)}\n" +
                    "Source 0x${event.source.toString(16)} · Action ${MotionEvent.actionToString(event.action)}\n$axisReport",
                actions.toList()
            )
        }
        scheduleRepeat()
        return consumed
    }

    private fun log(text: String, actions: List<InputAction>) {
        diagnostics = (diagnostics + DiagnosticEvent(text.trimEnd(), actions)).takeLast(48)
    }

    private fun scheduleRepeat() {
        if (router.hasRepeat() && !repeatScheduled) {
            repeatScheduled = true
            handler.postDelayed(repeatTick, 30)
        }
    }

    private fun stopRepeat() {
        handler.removeCallbacks(repeatTick)
        repeatScheduled = false
    }

    fun reset(device: Int? = null) {
        diagnosticBackPending = false
        onSelectionEnded?.invoke()
        router.reset(device)
        backPair.reset(device)
        axes.keys.removeAll { device == null || it.device == device }
        consumedAxes.removeAll { device == null || it.device == device }
        if (!router.hasRepeat()) stopRepeat()
    }

    override fun onInputDeviceAdded(deviceId: Int) = refreshDevices()
    override fun onInputDeviceChanged(deviceId: Int) = onInputDeviceRemoved(deviceId)

    override fun onInputDeviceRemoved(deviceId: Int) {
        reset(deviceId)
        if (candidate?.device == deviceId) candidate = null
        refreshDevices()
    }

    private fun refreshDevices() {
        val input = manager ?: return
        devices = input.inputDeviceIds.asSequence().mapNotNull { id ->
            val device = input.getInputDevice(id)?.takeUnless { it.isVirtual } ?: return@mapNotNull null
            if (!device.supportsSource(InputDevice.SOURCE_KEYBOARD) &&
                !device.supportsSource(InputDevice.SOURCE_GAMEPAD) &&
                !device.supportsSource(InputDevice.SOURCE_JOYSTICK) &&
                !device.supportsSource(InputDevice.SOURCE_DPAD)
            ) return@mapNotNull null
            device.profile()?.let { ConnectedController(it, device.name, id) }
        }.distinctBy { it.profile }.toList()
    }

    private fun InputDevice.profile(): ControllerProfile? =
        descriptor.takeIf { it.isNotBlank() }?.let { ControllerProfile(it, vendorId, productId) }

    private fun InputDevice.description(id: Int): String =
        "$name · Descriptor $descriptor · Device ID $id" +
            " · Vendor ID ${vendorId.takeIf { it != 0 } ?: "—"}" +
            " · Product ID ${productId.takeIf { it != 0 } ?: "—"} · Device sources 0x${sources.toString(16)}"
}

internal fun normalizeAxis(axis: Int, value: Float, min: Float, max: Float, flat: Float): Float {
    val trigger = axis == MotionEvent.AXIS_LTRIGGER || axis == MotionEvent.AXIS_RTRIGGER
    val center = when {
        trigger -> min
        min < 0f && max > 0f -> 0f
        else -> (min + max) / 2f
    }
    val distance = value - center
    val span = if (distance < 0f) center - min else max - center
    return if (span <= 0f || kotlin.math.abs(distance) <= flat) 0f else (distance / span).coerceIn(-1f, 1f)
}
