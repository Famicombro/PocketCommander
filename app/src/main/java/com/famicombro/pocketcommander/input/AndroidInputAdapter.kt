package com.famicombro.pocketcommander.input

import com.famicombro.pocketcommander.R.string as Msg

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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class ConnectedController(val profile: ControllerProfile, val name: String, val deviceId: Int, val keyboard: Boolean = false)
internal data class ActiveInput(val deviceId: Int, val profile: ControllerProfile, val keyboard: Boolean)

private class DiagnosticLines(val lines: List<DiagnosticText>, val separator: String) {
    override fun toString() = lines.joinToString(separator)
}

internal class DiagnosticEvent(val id: Long, private val message: DiagnosticText, val actions: List<InputAction>) {
    val details get() = message.toString().trimEnd()
}
internal data class DiagnosticKeyPress(val binding: InputBinding, val action: InputAction?, val hotkey: HotkeyAction?)

internal class AndroidInputAdapter(
    context: Context
) : InputManager.InputDeviceListener {
    private val manager = context.getSystemService(InputManager::class.java)
    private val store = InputBindingStore(context)
    var browserHandler: ((InputAction) -> Boolean)? = null
    var browserHotkeyHandler: ((HotkeyAction) -> Boolean)? = null
    var onSelectionEnded: (() -> Unit)? = null
    var onPageDirectionReleased: (() -> Unit)? = null
    var onSelectionHeld: (() -> Unit)?
        get() = router.onSelectionHeld
        set(value) { router.onSelectionHeld = value }
    var onSettingsBack: (() -> Unit)? = null
    var confirmationHandler: ((InputAction) -> Boolean)? = null
    var settingsHandler: ((InputAction) -> Boolean)? = null
    var browserTraceContext: (() -> String)? = null
    var browserTextEntry: (() -> Boolean)? = null
    val trace = processInputTrace
    private var learningDevice: ControllerProfile? = null
    private var learningDeviceId: Int? = null
    private var captureStartedAt = 0L
    private var diagnosticsReturn = InputMode.SETTINGS
    private val diagnosticExit = DiagnosticExitChord()

    private var cursorAction by mutableLongStateOf(0L)
    fun cursorActionVersion(): Long = cursorAction

    private val router = InputRouter(store.load()) { action ->
        val origin = mode
        if (action == InputAction.OPEN || action == InputAction.SELECT || action == InputAction.CONTEXT_MENU ||
            action == InputAction.BACK) cursorAction++
        val executed = confirmationHandler?.invoke(action) ?: when (origin) {
            InputMode.BROWSER, InputMode.PRACTICE -> browserHandler?.invoke(action) == true
            InputMode.SETTINGS, InputMode.REVIEW -> if (settingsHandler?.invoke(action) == true) true else if (action == InputAction.BACK) {
                onSettingsBack?.invoke() ?: show(InputMode.BROWSER)
                true
            } else false
            InputMode.DIAGNOSTICS -> false
            InputMode.LEARNING -> false
        }
        traceEvent { "logical $action origin=$origin executed=$executed" }
        executed
    }
    init {
        router.settingsNavigation = true
        router.onHotkey = { cursorAction++; confirmationHandler != null || browserHotkeyHandler?.invoke(it) == true }
        router.onPhysicalReleased = { press ->
            if (candidate == press) {
                candidateReleased = true
                traceEvent { "capture released: $learning" }
            }
        }
        router.onActionReleased = { action ->
            if (action == InputAction.SELECT) onSelectionEnded?.invoke()
            if (action == InputAction.PAGE_UP || action == InputAction.PAGE_DOWN) onPageDirectionReleased?.invoke()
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
    var lastDiagnosticPress by mutableStateOf<DiagnosticKeyPress?>(null)
        private set
    private var diagnosticSequence = 0L
    var learning by mutableStateOf<InputAction?>(null)
        private set
    var candidate by mutableStateOf<InputPress?>(null)
        private set
    var candidateReleased by mutableStateOf(false)
        private set
    var captureReady by mutableStateOf(false)
        private set
    var activeInput by mutableStateOf<ActiveInput?>(null)
        private set
    val activeProfile: ControllerProfile? get() = activeInput?.profile
    var ambiguous by mutableStateOf(false)
        private set

    fun verticalRepeatDirection(): Int = router.verticalRepeatDirection()
    fun pageRepeatDirection(): Int = router.pageRepeatDirection()
    fun stopOppositePageRepeating(direction: Int) = router.stopOppositePageRepeating(direction)

    private var repeatScheduledAt: Long? = null
    private val selectionTick = Runnable { router.fireSelectionTimer(SystemClock.uptimeMillis()) }

    private val repeatTick = object : Runnable {
        override fun run() {
            repeatScheduledAt = null
            router.repeat(SystemClock.uptimeMillis())
            scheduleRepeat()
        }
    }

    fun install(window: Window) {
        if (installedWindow != null) return
        val callback = window.callback ?: return
        original = callback
        installedWindow = window
        interceptWindowInput(window)
        interceptor = window.callback
        manager?.registerInputDeviceListener(this, handler)
        refreshDevices()
    }

    fun interceptWindowInput(window: Window): () -> Unit {
        val callback = window.callback ?: return {}
        val bridge = object : Window.Callback by callback {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean =
                handleKey(event, window) || callback.dispatchKeyEvent(event).also { handled ->
                    traceEvent { "KeyEvent delegated; platform handled=$handled" }
                }

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) stopVerticalRepeating()
                if (event.actionMasked == MotionEvent.ACTION_UP) cursorAction++
                return callback.dispatchTouchEvent(event)
            }

            override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
                handleMotion(event) || callback.dispatchGenericMotionEvent(event).also { handled ->
                    traceEvent { "MotionEvent delegated; platform handled=$handled" }
                }
        }
        window.callback = bridge
        return { if (window.callback === bridge) window.callback = callback }
    }

    fun dispose() {
        if (mode == InputMode.DIAGNOSTICS) trace.enabled = false
        browserHandler = null
        onSettingsBack = null
        settingsHandler = null
        confirmationHandler = null
        browserTraceContext = null
        browserTextEntry = null
        reset()
        onSelectionEnded = null
        onPageDirectionReleased = null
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
            if (newMode == InputMode.DIAGNOSTICS) {
                diagnosticsReturn = mode
                trace.enabled = true
            }
            diagnosticExit.reset()
            if (mode == InputMode.DIAGNOSTICS || mode == InputMode.LEARNING || mode == InputMode.REVIEW) {
                router.disarmHeldInputs()
            }
            onSelectionEnded?.invoke()
        }
        traceEvent { "mode $mode -> $newMode" }
        if (mode == InputMode.DIAGNOSTICS && newMode != mode) trace.enabled = false
        if (newMode != InputMode.PRACTICE) {
            router.layout = layout
        }
        mode = newMode
        router.mode = newMode
        stopRepeat()
        if (newMode != InputMode.LEARNING && newMode != InputMode.REVIEW) {
            learning = null
            candidate = null
            candidateReleased = false
            ambiguous = false
            captureReady = false
        }
    }

    fun startPractice(draft: InputLayout?) {
        router.layout = draft ?: layout
        show(InputMode.PRACTICE)
    }

    fun applyDraft(draft: BindingDraft) {
        if (draft.finished) saveChecked(layout.replaceProfile(draft.profile, draft.preview), draft.profile, draft.keyboard)
    }

    fun restore(profile: ControllerProfile, action: InputAction, keyboard: Boolean) =
        saveChecked(layout.restore(profile, action, keyboard), profile, keyboard)

    fun learn(action: InputAction, profile: ControllerProfile? = null) {
        show(InputMode.LEARNING)
        learning = action
        learningDevice = profile
        learningDeviceId = devices.firstOrNull { it.profile == profile }?.deviceId
        candidate = null
        candidateReleased = false
        ambiguous = false
        captureStartedAt = SystemClock.uptimeMillis()
        axes.filterKeys { learningDeviceId == null || it.device == learningDeviceId }.values.forEach { it.beginCapture() }
        updateCaptureReady()
        traceEvent { "capture started: $action" }
    }

    fun assignmentPlan(): AssignmentPlan? {
        val captured = candidate ?: return null
        val profile = captured.profile ?: return null
        val action = learning ?: return null
        if (mode != InputMode.REVIEW || !candidateReleased || ambiguous) return null
        return layout.planAssignment(profile, action, captured.binding, captured.keyboard)
    }

    suspend fun confirmAssignment(): Boolean {
        val plan = assignmentPlan() ?: return false
        val saved = plan == AssignmentPlan.Unchanged || plan is AssignmentPlan.Ready && persist(plan.layout)
        if (saved) show(InputMode.SETTINGS)
        return saved
    }

    fun remove(profile: ControllerProfile, action: InputAction, keyboard: Boolean): Set<InputAction> =
        if (action in requiredInputActions) setOf(action)
        else saveChecked(layout.remove(profile, action), profile, keyboard)

    fun assignHotkey(profile: ControllerProfile, hotkey: Hotkey, action: HotkeyAction?) =
        save(layout.assignHotkey(profile, hotkey, action))

    suspend fun resetController(profile: ControllerProfile): Boolean = persist(layout.resetController(profile))

    private suspend fun persist(updated: InputLayout): Boolean {
        val saved = withContext(Dispatchers.IO) { runCatching { store.saveConfirmed(updated) }.getOrDefault(false) }
        if (saved) {
            layout = updated
            router.layout = updated
        }
        return saved
    }

    fun closeDiagnostics() = show(diagnosticsReturn)

    fun traceEvent(details: () -> String) {
        trace.record(SystemClock.uptimeMillis()) {
            "$mode ${browserTraceContext?.invoke().orEmpty()} · ${details()}"
        }
    }

    fun observeSystemBack() {
        cancelSelectionTimer()
        traceEvent { "Android Back callback" }
        if (mode == InputMode.DIAGNOSTICS) log(DiagnosticText(Msg.diag_back), emptyList())
    }

    fun clearDiagnostics() {
        diagnostics = emptyList()
        lastDiagnosticPress = null
        trace.clear()
    }

    fun stopRepeating() {
        router.stopRepeating()
        stopRepeat()
    }

    fun stopVerticalRepeating() {
        router.stopVerticalRepeating()
        scheduleRepeat()
    }

    fun isSelectionPressed(): Boolean = router.isActionHeld(InputAction.SELECT)

    fun cancelSelectionTimer() {
        router.cancelSelectionTimer()
        handler.removeCallbacks(selectionTick)
    }

    private fun save(value: InputLayout) {
        layout = value
        router.layout = value
        store.save(value)
    }

    private fun saveChecked(value: InputLayout, profile: ControllerProfile, keyboard: Boolean): Set<InputAction> =
        layout.lostRequired(value, profile, keyboard).also { if (it.isEmpty()) save(value) }

    private fun handleKey(event: KeyEvent, window: Window): Boolean {
        val localDiagnostic = mode == InputMode.DIAGNOSTICS
        val recording = localDiagnostic || trace.enabled
        val device = event.device
        val profile = device?.takeUnless { it.isVirtual }?.profile()
        val binding = InputBinding(event.source, key = event.keyCode, scan = event.scanCode)
        val keyboard = device?.isPhysicalKeyboard() == true && event.isFromSource(InputDevice.SOURCE_KEYBOARD) &&
            !event.isFromSource(InputDevice.SOURCE_GAMEPAD)
        val editing = confirmationHandler == null && mode == InputMode.BROWSER && browserTextEntry?.invoke() == true
        val editorShortcut = if (editing && keyboard && isBindableKey(event.keyCode) &&
            !event.isPrintingKey && event.keyCode != KeyEvent.KEYCODE_SPACE
        ) {
            val action = router.layout.action(profile, binding, keyboard)
            action == InputAction.OPEN || action == InputAction.BACK
        } else {
            false
        }
        val editorKeyboard = keyboard || device?.isVirtual == true &&
            event.isFromSource(InputDevice.SOURCE_KEYBOARD) && !event.isFromSource(InputDevice.SOURCE_GAMEPAD)
        val textFocused = editorKeyboard && !editorShortcut && mode != InputMode.LEARNING &&
            (editing || window.currentFocus?.onCheckIsTextEditor() == true)
        if (!textFocused && event.action == KeyEvent.ACTION_DOWN && profile != null && isBindableKey(event.keyCode)) {
            activeInput = ActiveInput(event.deviceId, profile, keyboard)
        }
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        val actionName = when (event.action) {
            KeyEvent.ACTION_DOWN -> "DOWN"
            KeyEvent.ACTION_UP -> "UP"
            else -> "UNKNOWN"
        }
        val press = InputPress(event.deviceId, profile, binding, keyboard,
            allowSystemShortcut = keyboard && !event.hasNoModifiers())
        if (textFocused && !router.owns(press)) {
            stopRepeating()
            onSelectionEnded?.invoke()
            traceEvent { "keyboard event delegated: text editor focused" }
            return false
        }
        val eligible = shouldRouteKey(
            isBindableKey(event.keyCode) && (down || up) && (mode != InputMode.BROWSER || device != null),
            textFocused, router.owns(press)
        )
        val result = if (eligible) {
            router.handle(press, down, event.repeatCount, event.eventTime,
                allowCapture = captureCanStart() && event.eventTime >= captureStartedAt)
        } else {
            if (down && event.repeatCount == 0) cancelSelectionTimer()
            InputResult(false, null)
        }
        val hardwareKey = BackKeyPair.HardwareKey(event.deviceId, event.scanCode, event.eventTime)
        if (result.consumed && (result.action == InputAction.BACK || result.action == null && event.keyCode == KeyEvent.KEYCODE_BUTTON_B) &&
            down && event.repeatCount == 0 &&
            mode != InputMode.LEARNING
        ) {
            backPair.remember(hardwareKey)
        }
        val handledBackAlias = event.keyCode == KeyEvent.KEYCODE_BACK && (down || up) &&
            backPair.consume(hardwareKey, down)
        if (candidate == null && !ambiguous) candidate = result.candidate?.takeIf(::matchesLearningDevice)
        if (localDiagnostic && down && event.repeatCount == 0 && !handledBackAlias) {
            lastDiagnosticPress = DiagnosticKeyPress(binding, result.action, result.hotkey)
        }
        if (recording) {
            log(
                DiagnosticText(Msg.diag_key, event.eventTime, device?.description(event.deviceId) ?: DiagnosticText(Msg.diag_id, event.deviceId),
                    KeyEvent.keyCodeToString(event.keyCode), event.keyCode, event.scanCode, event.source.toString(16),
                    actionName, event.action, event.repeatCount, if (down) DiagnosticText(Msg.diag_yes) else if (up) DiagnosticText(Msg.diag_no) else "—",
                    InputLayout().action(profile, binding, keyboard)?.let { DiagnosticText(it.label) } ?: "—",
                    DiagnosticText(if (profile?.let { router.layout.overrides(it).isNotEmpty() } == true) Msg.diag_yes else Msg.diag_no),
                    if (textFocused && !eligible) DiagnosticText(Msg.diag_editor) else result.reason,
                    DiagnosticText(if (result.consumed || handledBackAlias) Msg.diag_consumed else Msg.diag_delegated)),
                listOfNotNull(result.action), localDiagnostic
            )
        }
        if (localDiagnostic && (down || up) && diagnosticExit.handle(
                event.deviceId, event.keyCode, down, event.repeatCount != 0
            )) closeDiagnostics()
        updateCaptureReady()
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
        val reasons = mutableListOf<DiagnosticText>()
        val localDiagnostic = mode == InputMode.DIAGNOSTICS
        val recording = localDiagnostic || trace.enabled
        val axisReport = if (recording) mutableListOf<DiagnosticText>() else null
        val captureAtStart = captureCanStart() && event.eventTime >= captureStartedAt
        var consumed = mode == InputMode.DIAGNOSTICS || mode == InputMode.LEARNING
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
            // Android can batch a real neutral sample with the first deflection.
            val lastSample = event.historySize - 1
            if (mode == InputMode.LEARNING && latch.awaitingNeutral && previous == 0 && lastSample >= 0 &&
                event.getHistoricalEventTime(lastSample) >= captureStartedAt
            ) {
                val prior = event.getHistoricalAxisValue(axis, lastSample)
                val normalizedPrior = normalizeAxis(axis, prior, range.min, range.max, range.flat)
                if (normalizedPrior in -0.35f..0.35f) latch.sample(normalizedPrior)
            }
            val normalized = normalizeAxis(axis, value, range.min, range.max, range.flat)
            val direction = latch.sample(normalized)
            if (previous != direction) {
                if (previous != 0) {
                    val press = InputPress(event.deviceId, profile, InputBinding(event.source, axis = axis, direction = previous))
                    val result = router.handle(press, false, 0, event.eventTime)
                    consumed = consumedAxes.remove(key) || result.consumed || consumed
                    result.action?.let(actions::add)
                    if (recording) reasons.add(result.reason)
                }
                if (direction != 0) {
                    if (profile != null) activeInput = ActiveInput(event.deviceId, profile, keyboard = false)
                    val press = InputPress(event.deviceId, profile, InputBinding(event.source, axis = axis, direction = direction))
                    val result = router.handle(press, true, 0, event.eventTime, allowCapture = captureAtStart)
                    result.action?.let(actions::add)
                    if (recording) reasons.add(result.reason)
                    result.candidate?.takeIf(::matchesLearningDevice)?.let(transitions::add)
                    if (result.consumed) consumedAxes.add(key)
                }
            } else if (recording && direction != 0) {
                val binding = InputBinding(event.source, axis = axis, direction = direction)
                router.layout.action(profile, binding)?.let(actions::add)
            }
            consumed = key in consumedAxes || consumed
            axisReport?.add(
                DiagnosticText(Msg.diag_axis, MotionEvent.axisToString(axis), value, range.min, range.max, range.flat,
                    normalized, previous, direction, DiagnosticText(if (latch.awaitingNeutral) Msg.diag_yes else Msg.diag_no))
            )
        }
        if (candidate == null && !ambiguous) {
            candidate = transitions.singleOrNull()
            ambiguous = transitions.size > 1
        }
        if (axisReport != null) {
            log(
                DiagnosticText(Msg.diag_motion, event.eventTime, device.description(event.deviceId),
                    event.source.toString(16), MotionEvent.actionToString(event.action), DiagnosticLines(axisReport, "\n"),
                    DiagnosticLines(reasons, ", "), DiagnosticText(if (consumed) Msg.diag_consumed else Msg.diag_delegated)),
                actions.toList(), localDiagnostic
            )
        }
        updateCaptureReady()
        scheduleRepeat()
        return consumed
    }

    private fun matchesLearningDevice(press: InputPress): Boolean =
        learningDevice == null || (press.profile == learningDevice && press.device == learningDeviceId)

    private fun captureCanStart(): Boolean = mode == InputMode.LEARNING && router.captureIdle() &&
        axes.none { (axis, latch) -> (learningDeviceId == null || axis.device == learningDeviceId) && latch.deflected }

    private fun updateCaptureReady() {
        captureReady = captureCanStart()
    }

    private fun log(text: DiagnosticText, actions: List<InputAction>, keepLocal: Boolean = mode == InputMode.DIAGNOSTICS) {
        traceEvent { "$text · actions ${actions.joinToString()}" }
        if (!keepLocal) return
        diagnostics = (diagnostics + DiagnosticEvent(++diagnosticSequence, text, actions)).takeLast(48)
    }

    private fun scheduleRepeat() {
        handler.removeCallbacks(selectionTick)
        router.selectionAt?.let { handler.postAtTime(selectionTick, it) }
        val deadline = router.nextRepeatAt()
        if (deadline != repeatScheduledAt) {
            handler.removeCallbacks(repeatTick)
            repeatScheduledAt = deadline
            if (deadline != null) handler.postAtTime(repeatTick, deadline)
        }
    }

    private fun stopRepeat() {
        handler.removeCallbacks(repeatTick)
        repeatScheduledAt = null
        handler.removeCallbacks(selectionTick)
    }

    fun reset(device: Int? = null) {
        traceEvent { "input reset device=" }
        diagnosticExit.reset(device)
        onSelectionEnded?.invoke()
        router.reset(device)
        handler.removeCallbacks(selectionTick)
        backPair.reset(device)
        axes.keys.removeAll { device == null || it.device == device }
        consumedAxes.removeAll { device == null || it.device == device }
        updateCaptureReady()
        scheduleRepeat()
    }

    override fun onInputDeviceAdded(deviceId: Int) {
        traceEvent { "device connected $deviceId" }
        refreshDevices()
    }
    override fun onInputDeviceChanged(deviceId: Int) = onInputDeviceRemoved(deviceId)

    override fun onInputDeviceRemoved(deviceId: Int) {
        traceEvent { "device disconnected/changed $deviceId" }
        reset(deviceId)
        if (activeInput?.deviceId == deviceId) activeInput = null
        if (candidate?.device == deviceId) {
            candidate = null
            candidateReleased = false
        }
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
            device.profile()?.let { ConnectedController(it, device.name, id, device.isPhysicalKeyboard()) }
        }.distinctBy { it.profile }.toList()
        val recovered = devices.fold(layout) { current, device -> current.recoverRequired(device.profile, device.keyboard) }
        if (recovered !== layout) {
            layout = recovered
            if (mode != InputMode.PRACTICE) router.layout = recovered
        }
    }

    private fun InputDevice.isPhysicalKeyboard(): Boolean =
        !isVirtual && keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC

    private fun InputDevice.profile(): ControllerProfile? =
        descriptor.takeIf { it.isNotBlank() }?.let { ControllerProfile(it, vendorId, productId) }

    private fun InputDevice.description(id: Int): DiagnosticText =
        DiagnosticText(Msg.diag_device, name, descriptor, id, vendorId.takeIf { it != 0 } ?: "—",
            productId.takeIf { it != 0 } ?: "—", sources.toString(16))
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

internal fun shouldRouteKey(eligible: Boolean, textFocused: Boolean, owned: Boolean): Boolean =
    eligible && (!textFocused || owned)
