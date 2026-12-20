package net.namekdev.moments

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextPaint
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import net.namekdev.moments.databinding.ActivityMainBinding

@SuppressLint("SetTextI18n") // Editable numbers deliberately use the parser's ungrouped ASCII format.
class MainActivity : Activity() {
    private lateinit var binding: ActivityMainBinding
    private lateinit var store: SettingsStore
    internal val preview by lazy {
        SoundPreview(applicationContext) { Toast.makeText(this, R.string.preview_error, Toast.LENGTH_SHORT).show() }
    }
    private var service: TickService? = null
    private var bound = false
    private var startPending = false
    private var updatingFields = false
    private var session = SessionState()
    private var intervalSeconds = 10
    private var stopConfirmationPending = false
    private var stopDialog: AlertDialog? = null
    private var intervalPickerOpen = false
    private var intervalPickerMinutes = 0
    private var intervalPickerSeconds = 10
    internal var intervalPicker: IntervalPickerDialog? = null
    private var soundPickerTargetId = 0
    private var soundPickerPending = 0
    private var activePreviewButtonId = 0
    private var imeInsetVisible = false
    private var visible = false
    private var suppressedFlashAt: Long? = null
    private val timerHandler = Handler(Looper.getMainLooper())
    private val clearFlash = Runnable { renderBackground(session.active || startPending) }
    private val timerTick = object : Runnable {
        override fun run() {
            val updateUptime = SystemClock.uptimeMillis()
            val elapsedMillis = session.elapsedMillis(SystemClock.elapsedRealtime())
            updateTimer(elapsedMillis)
            if (visible && session.phase == Phase.PLAYING) {
                // A slow redraw must not skip the second after the value we just displayed.
                timerHandler.postAtTime(this, updateUptime + 1_000 - elapsedMillis % 1_000)
            }
        }
    }
    private val observer: (SessionState) -> Unit = { state ->
        // onStart disables Pause until a service rebind restores the full UI.
        val intervalUpdate = session.phase == Phase.PLAYING && state.phase == Phase.PLAYING && binding.pauseResume.isEnabled
        session = state
        startPending = false
        if (intervalUpdate) {
            // Sound was just requested; update its flash without rebuilding the settings UI.
            renderBackground(true)
            updateTimer()
        } else {
            if (state.active) {
                activePreviewButtonId = 0
                preview.release()
                dismissPickers()
                state.settings?.let { showSettings(it) }
            } else dismissStopConfirmation()
            render()
            if (state.active && stopConfirmationPending) showStopConfirmation()
            if (!state.active && intervalPickerOpen && intervalPicker == null) {
                showIntervalPicker(intervalPickerMinutes, intervalPickerSeconds)
            }
            if (!state.active && soundPickerTargetId != 0 && activeSoundPicker() == null) {
                restoreSoundPicker()
            }
        }
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as TickService.LocalBinder).service
            service?.observe(observer)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            session = SessionState()
            startPending = false
            dismissStopConfirmation()
            render()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (Build.VERSION.SDK_INT >= 35) {
            binding.root.setOnApplyWindowInsetsListener { view, insets ->
                imeInsetVisible = insets.isVisible(WindowInsets.Type.ime()) ||
                    insets.getInsets(WindowInsets.Type.ime()).bottom > 0
                val padding = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(padding.left, padding.top, padding.right, padding.bottom)
                insets
            }
        }
        store = SettingsStore(this)
        configureLayout()

        val soundLabels = TickSound.entries.map { getString(it.labelRes) }
        for ((selector, titleRes) in listOf(
            binding.boundarySound to R.string.boundary_sound_label,
            binding.sound to R.string.interval_sound_label,
            binding.finishSound to R.string.finish_sound_label,
        )) {
            selector.pickerTitle = getString(titleRes)
            selector.items = soundLabels
        }

        binding.soundFields.setOnClickListener { binding.sound.performClick() }
        binding.boundarySoundFields.setOnClickListener { binding.boundarySound.performClick() }
        binding.finishSoundFields.setOnClickListener { binding.finishSound.performClick() }
        binding.soundPreview.setOnClickListener { togglePreview(binding.soundPreview, selectedSound()) }
        binding.boundarySoundPreview.setOnClickListener { togglePreview(binding.boundarySoundPreview, selectedBoundarySound()) }
        binding.finishSoundPreview.setOnClickListener {
            if (!binding.unlimited.isChecked) togglePreview(binding.finishSoundPreview, selectedFinishSound())
        }

        stopConfirmationPending = savedInstanceState?.getBoolean(STATE_CONFIRM_STOP) ?: false
        intervalPickerOpen = savedInstanceState?.getBoolean(STATE_INTERVAL_PICKER_OPEN) ?: false
        intervalPickerMinutes = savedInstanceState?.getInt(STATE_INTERVAL_PICKER_MINUTES) ?: 0
        intervalPickerSeconds = savedInstanceState?.getInt(STATE_INTERVAL_PICKER_SECONDS) ?: 10
        soundPickerTargetId = savedInstanceState?.getInt(STATE_SOUND_PICKER_TARGET) ?: 0
        soundPickerPending = savedInstanceState?.getInt(STATE_SOUND_PICKER_PENDING) ?: 0
        showSettings(store.load())
        syncDisplayOptions()

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (updatingFields) return
                if (!binding.unlimited.isChecked) {
                    if (selectedMode() == LimitMode.COUNT) validate(binding.repeats) else validateTime()
                }
                saveSettings()
            }
        }
        binding.repeats.addTextChangedListener(watcher)
        binding.timeMinutes.addTextChangedListener(watcher)
        binding.timeSeconds.addTextChangedListener(watcher)
        binding.intervalDial.setOnClickListener {
            if (!session.active && !startPending && service != null) {
                showIntervalPicker(intervalSeconds / 60, intervalSeconds % 60)
            }
        }
        for ((stepper, change) in listOf(binding.intervalDecrease to -1, binding.intervalIncrease to 1)) {
            stepper.setOnClickListener {
                setIntervalSeconds((intervalSeconds.toLong() + change).coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
            }
        }
        for ((stepper, change) in listOf(binding.countDecrease to -1, binding.countIncrease to 1)) {
            stepper.setOnClickListener {
                val current = positiveWholeNumber(binding.repeats.text.toString()) ?: 1
                binding.repeats.setText((current.toLong() + change).coerceIn(1, Int.MAX_VALUE.toLong()).toString())
            }
        }
        binding.limitMode.setOnCheckedChangeListener { _, _ ->
            if (!updatingFields) {
                restoreInvalidLimits()
                clearLimitFocus()
                if (binding.unlimited.isChecked && activePreviewButtonId == binding.finishSoundPreview.id) {
                    activePreviewButtonId = 0
                    preview.stop()
                }
                saveSettings()
                render()
            }
        }
        for (selector in soundSelectors()) {
            selector.onConfirm = {
                if (!updatingFields && !session.active && !startPending) {
                    saveSettings()
                    updatePreviewButtons(canEditSettings())
                }
            }
            selector.onPreview = { position ->
                soundPickerPending = position
                if (!session.active && !startPending) preview.play(TickSound.entries[position])
            }
            selector.onOpenPicker = {
                activePreviewButtonId = 0
                soundPickerTargetId = selector.id
                soundPickerPending = selector.currentPendingSelection
                preview.stop()
                updatePreviewButtons(canEditSettings())
            }
            selector.onDismissPicker = {
                if (soundPickerTargetId == selector.id) soundPickerTargetId = 0
                preview.stop()
            }
            selector.playingPositionProvider = { preview.sound?.ordinal }
        }
        preview.onStateChanged = {
            if (!preview.active) activePreviewButtonId = 0
            updatePreviewButtons(canEditSettings())
            for (selector in soundSelectors()) selector.refreshPicker()
        }
        binding.startStop.setOnClickListener { if (!session.active && !startPending) startPlayback() }
        binding.stop.setOnClickListener { showStopConfirmation() }
        binding.pauseResume.setOnClickListener {
            val action = when (session.phase) {
                Phase.PLAYING -> TickService.ACTION_PAUSE
                Phase.PAUSED -> TickService.ACTION_RESUME
                else -> return@setOnClickListener
            }
            startService(Intent(this, TickService::class.java).setAction(action))
        }
        binding.keepScreenOn.setOnCheckedChangeListener { _, isChecked ->
            if (updatingFields) return@setOnCheckedChangeListener
            store.keepScreenOn = isChecked
            updateKeepScreenOn()
        }
        binding.screenFlash.setOnCheckedChangeListener { _, isChecked ->
            if (updatingFields) return@setOnCheckedChangeListener
            store.screenFlash = isChecked
            if (!isChecked) suppressedFlashAt = session.lastIntervalAtMillis
            renderBackground(session.active || startPending)
        }
        render()
    }

    private fun configureLayout() {
        val configuration = resources.configuration
        val density = resources.displayMetrics.density
        val isLargeFont = configuration.fontScale >= 1.3f
        val isCompactLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && !isLargeFont
        val isCompactPortrait = configuration.orientation == Configuration.ORIENTATION_PORTRAIT && !isLargeFont

        if (isLargeFont) {
            if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                // Keep a single scrollable column when large text is active in landscape.
                binding.setupHeader.orientation = LinearLayout.VERTICAL
                binding.brandHeader.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                binding.limitMode.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = resources.getDimensionPixelSize(R.dimen.setup_gap)
                }
                binding.numberFields.orientation = LinearLayout.VERTICAL
                binding.intervalFields.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, resources.getDimensionPixelSize(R.dimen.dial_area_height),
                )
                binding.settingsDetails.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                )
                for ((content, label, selector) in listOf(
                    Triple(binding.boundarySoundContent, binding.boundarySoundLabel, binding.boundarySound),
                    Triple(binding.soundContent, binding.soundLabel, binding.sound),
                    Triple(binding.finishSoundContent, binding.finishSoundLabel, binding.finishSound),
                )) {
                    content.orientation = LinearLayout.VERTICAL
                    label.minWidth = 0
                    label.layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    )
                    selector.layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        topMargin = (2 * density).toInt()
                    }
                }
                (binding.playbackDisplayOptions.parent as? ViewGroup)?.removeView(binding.playbackDisplayOptions)
                binding.playbackBrand.layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                )
                binding.playbackDisplayOptions.gravity = Gravity.START
                binding.playbackDisplayOptions.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    bottomMargin = (20 * density).toInt()
                }
                val actionsIndex = binding.playbackScreen.indexOfChild(binding.playbackActions)
                binding.playbackScreen.addView(binding.playbackDisplayOptions, actionsIndex)
                for ((toggle, fullLabel) in listOf(
                    binding.keepScreenOn to R.string.keep_screen_on,
                    binding.screenFlash to R.string.screen_flash,
                )) {
                    toggle.setText(fullLabel)
                    toggle.contentDescription = null
                    toggle.layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                    ).apply {
                        marginEnd = if (toggle === binding.keepScreenOn) (12 * density).toInt() else 0
                    }
                }
            } else {
                binding.playbackDisplayOptions.orientation = LinearLayout.VERTICAL
            }
            val verticalToggles = configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            for (toggle in listOf(binding.keepScreenOn, binding.screenFlash)) {
                toggle.setAutoSizeTextTypeWithDefaults(TextView.AUTO_SIZE_TEXT_TYPE_NONE)
                toggle.maxLines = 2
                toggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                if (verticalToggles) {
                    toggle.layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = if (toggle === binding.keepScreenOn) (8 * density).toInt() else 0
                    }
                }
            }
        }

        var sizedViewportWidth = 0
        var sizedViewportHeight = 0
        binding.configurationScreen.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            val width = right - left
            val height = bottom - top
            // Mode changes keep the same dial size; only a resized viewport needs fitting.
            if (width == oldRight - oldLeft && height == oldBottom - oldTop) return@addOnLayoutChangeListener
            // Do not shrink the dial when the soft keyboard temporarily reduces viewport height.
            if (sizedViewportHeight > 0 && isImeVisible()) return@addOnLayoutChangeListener
            if (width == sizedViewportWidth && height == sizedViewportHeight) return@addOnLayoutChangeListener
            sizedViewportWidth = width
            sizedViewportHeight = height

            val screen = binding.configurationScreen
            val area = binding.intervalFields
            val content = binding.configurationContent
            val spacer = binding.bottomSpacer
            if (isCompactPortrait) {
                val last = (content.childCount - 1 downTo 0).map { content.getChildAt(it) }.first { it.visibility != View.GONE }
                val otherHeight = last.bottom + content.paddingBottom - area.height - spacer.height
                val dialAreaHeight = (screen.height - otherHeight).coerceIn(
                    (144 * density).toInt(), resources.getDimensionPixelSize(R.dimen.dial_area_height))
                if (area.layoutParams.height != dialAreaHeight) {
                    area.layoutParams = area.layoutParams.apply { this.height = dialAreaHeight }
                }
                val spacerHeight = (screen.height - otherHeight - dialAreaHeight).coerceAtLeast(0)
                if (spacer.layoutParams.height != spacerHeight) {
                    spacer.layoutParams = spacer.layoutParams.apply { this.height = spacerHeight }
                }
            } else if (isCompactLandscape) {
                val availableDetails = screen.height - content.paddingBottom - binding.numberFields.top
                val naturalDetails = binding.settingsDetails.height - spacer.height
                val spacerHeight = (availableDetails - naturalDetails).coerceAtLeast(0)
                if (spacer.layoutParams.height != spacerHeight) {
                    spacer.layoutParams = spacer.layoutParams.apply { this.height = spacerHeight }
                }
            } else {
                val last = (content.childCount - 1 downTo 0).map { content.getChildAt(it) }.first { it.visibility != View.GONE }
                val naturalHeight = last.bottom + content.paddingBottom - spacer.height
                val spacerHeight = (screen.height - naturalHeight).coerceAtLeast(0)
                if (spacer.layoutParams.height != spacerHeight) {
                    spacer.layoutParams = spacer.layoutParams.apply { this.height = spacerHeight }
                }
            }
            val defaultSize = resources.getDimension(R.dimen.dial_size)
            val dialSize = minOf(defaultSize, area.width - 112 * density,
                area.layoutParams.height - 16 * density).toInt().coerceAtLeast(1)
            binding.intervalDial.layoutParams = (binding.intervalDial.layoutParams as FrameLayout.LayoutParams).apply {
                this.width = dialSize
                this.height = dialSize
            }
            updateIntervalTextSize()
        }

        var previousWidth = 0
        binding.root.addOnLayoutChangeListener { root, _, _, _, _, _, _, _, _ ->
            val availableWidth = root.width - root.paddingLeft - root.paddingRight
            if (availableWidth == previousWidth) return@addOnLayoutChangeListener
            previousWidth = availableWidth
            for (panel in listOf(binding.configurationScreen, binding.playbackScreen)) {
                val maxWidth = if (panel === binding.configurationScreen && configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 840 else 600
                panel.layoutParams = FrameLayout.LayoutParams(
                    minOf(availableWidth, (maxWidth * density).toInt()), FrameLayout.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER_HORIZONTAL)
            }
        }
    }

    private fun isImeVisible(): Boolean {
        if (imeInsetVisible) return true
        if (Build.VERSION.SDK_INT >= 30) {
            return binding.root.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
        }
        val visibleFrame = Rect()
        window.decorView.getWindowVisibleDisplayFrame(visibleFrame)
        val decorHeight = window.decorView.height
        return decorHeight > 0 && (decorHeight - visibleFrame.bottom) > (150 * resources.displayMetrics.density)
    }

    override fun onStart() {
        super.onStart()
        visible = true
        syncDisplayOptions()
        binding.startStop.isEnabled = false
        binding.stop.isEnabled = false
        binding.pauseResume.isEnabled = false
        bound = bindService(Intent(this, TickService::class.java), connection, BIND_AUTO_CREATE)
    }

    override fun onStop() {
        visible = false
        updateKeepScreenOn()
        timerHandler.removeCallbacks(timerTick)
        renderBackground(session.active || startPending)
        activePreviewButtonId = 0
        preview.release()
        // Keep the pending sound picker selection through rotation, without retaining the old window.
        activeSoundPicker()?.let { picker ->
            soundPickerTargetId = picker.id
            soundPickerPending = picker.currentPendingSelection
        }
        dismissSoundPickers(notify = false)
        // Keep the pending interval picker values through rotation, without retaining the old window.
        intervalPicker?.let { picker ->
            val (m, s) = picker.currentMinutesAndSeconds()
            intervalPickerMinutes = m
            intervalPickerSeconds = s
            picker.dismiss(notify = false)
        }
        intervalPicker = null
        // Keep the pending choice through rotation, without retaining the old window.
        stopDialog?.setOnDismissListener(null)
        stopDialog?.dismiss()
        stopDialog = null
        service?.removeObserver(observer)
        service = null
        if (bound) unbindService(connection)
        bound = false
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_CONFIRM_STOP, stopConfirmationPending)
        outState.putBoolean(STATE_INTERVAL_PICKER_OPEN, intervalPickerOpen)
        if (intervalPickerOpen) {
            intervalPicker?.currentMinutesAndSeconds()?.let { (m, s) ->
                intervalPickerMinutes = m
                intervalPickerSeconds = s
            }
            outState.putInt(STATE_INTERVAL_PICKER_MINUTES, intervalPickerMinutes)
            outState.putInt(STATE_INTERVAL_PICKER_SECONDS, intervalPickerSeconds)
        }
        activeSoundPicker()?.let { picker ->
            soundPickerTargetId = picker.id
            soundPickerPending = picker.currentPendingSelection
        }
        outState.putInt(STATE_SOUND_PICKER_TARGET, soundPickerTargetId)
        outState.putInt(STATE_SOUND_PICKER_PENDING, soundPickerPending)
        super.onSaveInstanceState(outState)
    }

    private fun showStopConfirmation() {
        if (!session.active && !startPending) return
        val keep = if (session.phase == Phase.PAUSED) R.string.keep_paused else R.string.keep_going
        stopDialog?.let {
            it.getButton(AlertDialog.BUTTON_NEGATIVE).setText(keep)
            return
        }
        stopConfirmationPending = true
        stopDialog = AlertDialog.Builder(this)
            .setTitle(R.string.confirm_stop_title)
            .setMessage(R.string.confirm_stop_message)
            .setNegativeButton(keep, null)
            .setPositiveButton(R.string.stop) { _, _ ->
                // Use the same command queue as Start to preserve ordering.
                startService(Intent(this, TickService::class.java).setAction(TickService.ACTION_STOP))
            }
            .setOnDismissListener {
                stopConfirmationPending = false
                stopDialog = null
            }
            .show()
    }

    private fun showIntervalPicker(initialMinutes: Int, initialSeconds: Int) {
        if (session.active || startPending || intervalPicker?.isShowing == true) return
        clearLimitFocus()
        intervalPickerOpen = true
        intervalPickerMinutes = initialMinutes
        intervalPickerSeconds = initialSeconds
        intervalPicker = IntervalPickerDialog(
            context = this,
            initialMinutes = initialMinutes,
            initialSeconds = initialSeconds,
            onConfirm = { chosenSeconds ->
                intervalPickerOpen = false
                intervalPicker = null
                setIntervalSeconds(chosenSeconds)
            },
            onDismiss = {
                intervalPickerOpen = false
                intervalPicker = null
            },
        ).also { it.show() }
    }

    private fun soundSelectors(): List<SoundSpinner> = listOf(binding.boundarySound, binding.sound, binding.finishSound)

    private fun activeSoundPicker(): SoundSpinner? = soundSelectors().firstOrNull { it.isPickerShowing }

    private fun restoreSoundPicker() {
        val selector = soundSelectors().firstOrNull { it.id == soundPickerTargetId }
        if (selector != null && selector.isEnabled) {
            selector.openPicker(initialSelection = soundPickerPending)
        } else {
            soundPickerTargetId = 0
        }
    }

    private fun dismissPickers() {
        soundPickerTargetId = 0
        dismissSoundPickers(notify = false)
        intervalPickerOpen = false
        intervalPicker?.dismiss(notify = false)
        intervalPicker = null
    }

    private fun dismissSoundPickers(notify: Boolean = true) {
        for (selector in soundSelectors()) selector.dismissPicker(notify = notify)
    }

    private fun canEditSettings(): Boolean = service != null && !session.active && !startPending

    private fun togglePreview(button: ImageButton, chosen: TickSound) {
        if (!button.isEnabled || session.active || startPending || chosen == TickSound.NONE) return
        if (preview.active && activePreviewButtonId == button.id) {
            activePreviewButtonId = 0
            preview.stop()
        } else {
            activePreviewButtonId = button.id
            preview.play(chosen)
        }
        updatePreviewButtons(canEditSettings())
    }

    private fun updatePreviewButtons(canEdit: Boolean) {
        val accentTint = ColorStateList.valueOf(getColor(R.color.accent))
        val activeTint = ColorStateList.valueOf(getColor(R.color.on_accent))
        fun applyState(
            button: ImageButton,
            chosen: TickSound,
            editable: Boolean,
            rowDimmed: Boolean,
            restingIconRes: Int,
            restingDescRes: Int,
        ) {
            val hasSound = chosen != TickSound.NONE
            val enabled = editable && hasSound
            val playingThis = enabled && preview.active && activePreviewButtonId == button.id
            button.isEnabled = enabled
            button.isSelected = playingThis
            button.setImageResource(if (playingThis) R.drawable.ic_stop else restingIconRes)
            button.imageTintList = if (playingThis) activeTint else accentTint
            button.contentDescription = getString(if (playingThis) R.string.stop_sound_preview else restingDescRes)
            button.alpha = when {
                rowDimmed -> 1f // Parent row already dims evenly to 0.45f in Unlimited mode.
                enabled -> 1f
                else -> 0.4f
            }
        }
        applyState(binding.boundarySoundPreview, selectedBoundarySound(), canEdit, rowDimmed = false,
            R.drawable.ic_bell, R.string.preview_boundary_sound)
        applyState(binding.soundPreview, selectedSound(), canEdit, rowDimmed = false,
            R.drawable.ic_sound, R.string.preview_interval_sound)
        applyState(binding.finishSoundPreview, selectedFinishSound(), canEdit && !binding.unlimited.isChecked,
            rowDimmed = binding.unlimited.isChecked, R.drawable.ic_finish, R.string.preview_finish_sound)
    }

    private fun dismissStopConfirmation() {
        stopConfirmationPending = false
        stopDialog?.dismiss()
        stopDialog = null
    }

    private fun updateIntervalTextSize() {
        val defaultSize = resources.getDimension(R.dimen.dial_size)
        val dialSize = binding.intervalDial.layoutParams.width.takeIf { it > 0 }?.toFloat() ?: defaultSize
        val desiredPx = resources.getDimension(R.dimen.dial_number_size) * dialSize / defaultSize
        val availableWidth = (dialSize - binding.intervalDial.paddingLeft - binding.intervalDial.paddingRight).coerceAtLeast(1f)
        val text = binding.interval.text?.toString().orEmpty()
        val paint = TextPaint(binding.interval.paint).apply { textSize = desiredPx }
        val measuredWidth = if (text.isEmpty()) 0f else paint.measureText(text)
        val fittedPx = if (measuredWidth > availableWidth) desiredPx * availableWidth / measuredWidth else desiredPx
        binding.interval.setTextSize(TypedValue.COMPLEX_UNIT_PX, fittedPx.coerceAtLeast(1f))
    }

    internal fun setIntervalSeconds(seconds: Int, save: Boolean = true) {
        val clamped = seconds.coerceAtLeast(1)
        intervalSeconds = clamped
        binding.interval.text = formatInterval(clamped)
        updateIntervalTextSize()
        binding.intervalDial.contentDescription = getString(
            R.string.interval_description,
            formatDurationDescription(resources, clamped / 60, clamped % 60),
        )
        if (save && !updatingFields) saveSettings()
    }

    private fun showSettings(settings: TickSettings) {
        updatingFields = true
        setIntervalSeconds(settings.intervalSeconds, save = false)
        binding.repeats.setText(settings.repeatCount.toString())
        binding.timeMinutes.setText((settings.timeLimitSeconds / 60).toString())
        binding.timeSeconds.setText((settings.timeLimitSeconds % 60).toString())
        binding.limitMode.check(when {
            settings.unlimited -> R.id.unlimited
            settings.limitMode == LimitMode.TIME -> R.id.time_mode
            else -> R.id.count_mode
        })
        binding.sound.setSelectedPosition(settings.sound.ordinal)
        binding.boundarySound.setSelectedPosition(settings.boundarySound.ordinal)
        binding.finishSound.setSelectedPosition(settings.finishSound.ordinal)
        updatingFields = false
    }

    private fun saveSettings() {
        store.saveValid(intervalSeconds, binding.repeats.text.toString(), binding.unlimited.isChecked, selectedSound(),
            selectedMode(), binding.timeMinutes.text.toString(), binding.timeSeconds.text.toString(),
            selectedBoundarySound(), selectedFinishSound())
        updateDurationPreview()
    }

    private fun updateDurationPreview() {
        val duration = when {
            selectedMode() == LimitMode.TIME -> timeLimitSeconds(binding.timeMinutes.text.toString(), binding.timeSeconds.text.toString())?.toLong()
            else -> positiveWholeNumber(binding.repeats.text.toString())?.let { count -> intervalSeconds.toLong() * count }
        }
        binding.durationPreview.text = when {
            binding.unlimited.isChecked -> getString(R.string.no_time_limit)
            duration == null -> getString(R.string.duration_invalid)
            else -> formatTimer(duration)
        }
    }

    private fun selectedSound() = TickSound.entries[binding.sound.selectedItemPosition]
    private fun selectedBoundarySound() = TickSound.entries[binding.boundarySound.selectedItemPosition]
    private fun selectedFinishSound() = TickSound.entries[binding.finishSound.selectedItemPosition]
    private fun selectedMode() = when (binding.limitMode.checkedRadioButtonId) {
        R.id.time_mode -> LimitMode.TIME
        R.id.count_mode -> LimitMode.COUNT
        else -> store.load().limitMode // Keep the last finite mode while Unlimited is selected.
    }

    private fun restoreInvalidLimits() {
        val saved = store.load()
        updatingFields = true
        if (positiveWholeNumber(binding.repeats.text.toString()) == null) binding.repeats.setText(saved.repeatCount.toString())
        if (timeLimitSeconds(binding.timeMinutes.text.toString(), binding.timeSeconds.text.toString()) == null) {
            binding.timeMinutes.setText((saved.timeLimitSeconds / 60).toString())
            binding.timeSeconds.setText((saved.timeLimitSeconds % 60).toString())
        }
        listOf(binding.repeats, binding.timeMinutes, binding.timeSeconds).forEach { it.error = null }
        updatingFields = false
    }

    private fun clearLimitFocus() {
        listOf(binding.repeats, binding.timeMinutes, binding.timeSeconds).firstOrNull { it.hasFocus() }?.let {
            it.clearFocus()
            getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken, 0)
        }
    }

    private fun validate(field: EditText): Int? = positiveWholeNumber(field.text.toString()).also {
        field.error = if (it == null) getString(R.string.number_error) else null
    }

    private fun validateTime(): Int? = timeLimitSeconds(binding.timeMinutes.text.toString(), binding.timeSeconds.text.toString()).also {
        val errorText = if (it == null) getString(R.string.time_error) else null
        binding.timeMinutes.error = errorText
        binding.timeSeconds.error = errorText
    }

    private fun startPlayback() {
        val saved = store.load()
        val mode = selectedMode()
        val count = if (!binding.unlimited.isChecked && mode == LimitMode.COUNT) validate(binding.repeats) else saved.repeatCount
        val limit = if (!binding.unlimited.isChecked && mode == LimitMode.TIME) validateTime() else saved.timeLimitSeconds
        if (count == null || limit == null) return
        activePreviewButtonId = 0
        preview.release()
        dismissPickers()
        saveSettings()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(binding.interval.windowToken, 0)
        startPending = true
        val selectedSound = selectedSound()
        val selectedBoundarySound = selectedBoundarySound()
        val selectedFinishSound = selectedFinishSound()
        session = SessionState(Phase.LOADING, settings = TickSettings(intervalSeconds, count, binding.unlimited.isChecked,
            selectedSound, mode, limit, selectedBoundarySound, selectedFinishSound))
        syncDisplayOptions()
        render()
        try {
            startForegroundService(Intent(this, TickService::class.java).setAction(TickService.ACTION_START)
                .putExtra(TickService.EXTRA_INTERVAL, intervalSeconds)
                .putExtra(TickService.EXTRA_REPEATS, count)
                .putExtra(TickService.EXTRA_UNLIMITED, binding.unlimited.isChecked)
                .putExtra(TickService.EXTRA_SOUND, selectedSound.id)
                .putExtra(TickService.EXTRA_BOUNDARY_SOUND, selectedBoundarySound.id)
                .putExtra(TickService.EXTRA_FINISH_SOUND, selectedFinishSound.id)
                .putExtra(TickService.EXTRA_TIME_MODE, mode == LimitMode.TIME)
                .putExtra(TickService.EXTRA_TIME_LIMIT, limit))
        } catch (_: RuntimeException) {
            startPending = false
            session = SessionState(Phase.FAILED)
            render()
            binding.playbackError.setText(R.string.start_error)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && !store.notificationRequested) {
            store.notificationRequested = true
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            }
        }
    }

    private fun syncDisplayOptions() {
        updatingFields = true
        binding.keepScreenOn.isChecked = store.keepScreenOn
        binding.screenFlash.isChecked = store.screenFlash
        updatingFields = false
    }

    private fun updateKeepScreenOn() {
        val keepOn = visible &&
            (session.phase == Phase.LOADING || session.phase == Phase.PLAYING) &&
            store.keepScreenOn
        if (keepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun render() {
        val active = session.active || startPending
        updateKeepScreenOn()
        renderBackground(active)
        binding.configurationScreen.visibility = if (active) View.GONE else View.VISIBLE
        binding.playbackScreen.visibility = if (active) View.VISIBLE else View.GONE
        val canEdit = canEditSettings()
        val timeMode = selectedMode() == LimitMode.TIME
        binding.intervalDial.isEnabled = canEdit
        binding.interval.isEnabled = canEdit
        binding.intervalDial.nextFocusForwardId = when {
            binding.unlimited.isChecked -> R.id.sound
            timeMode -> R.id.time_minutes
            else -> R.id.repeats
        }
        binding.limitFields.visibility = if (binding.unlimited.isChecked) View.INVISIBLE else View.VISIBLE
        binding.countLimitFields.visibility = if (timeMode) View.INVISIBLE else View.VISIBLE
        binding.timeLimitFields.visibility = if (timeMode) View.VISIBLE else View.INVISIBLE
        binding.repeats.isEnabled = canEdit && !binding.unlimited.isChecked
        binding.timeMinutes.isEnabled = canEdit && !binding.unlimited.isChecked
        binding.timeSeconds.isEnabled = canEdit && !binding.unlimited.isChecked
        binding.unlimited.isEnabled = canEdit
        binding.countMode.isEnabled = canEdit
        binding.timeMode.isEnabled = canEdit
        binding.intervalDecrease.isEnabled = canEdit
        binding.intervalIncrease.isEnabled = canEdit
        binding.countDecrease.isEnabled = canEdit && !binding.unlimited.isChecked && !timeMode
        binding.countIncrease.isEnabled = canEdit && !binding.unlimited.isChecked && !timeMode
        binding.sound.isEnabled = canEdit
        binding.boundarySound.isEnabled = canEdit
        val finishEditable = canEdit && !binding.unlimited.isChecked
        binding.finishSound.isEnabled = finishEditable
        binding.soundFields.isEnabled = canEdit
        binding.boundarySoundFields.isEnabled = canEdit
        binding.finishSoundFields.isEnabled = finishEditable
        binding.finishSoundFields.alpha = if (binding.unlimited.isChecked) 0.45f else 1f
        updatePreviewButtons(canEdit)
        updateDurationPreview()
        binding.startStop.isEnabled = service != null
        binding.stop.isEnabled = service != null && active
        binding.pauseResume.isEnabled = service != null && (session.phase == Phase.PLAYING || session.phase == Phase.PAUSED)
        binding.pauseResume.setText(if (session.phase == Phase.PAUSED) R.string.resume else R.string.pause)
        timerHandler.removeCallbacks(timerTick)
        if (active) timerTick.run()
        binding.playbackError.visibility = if (session.phase == Phase.FAILED) View.VISIBLE else View.GONE
        binding.playbackError.setText(R.string.playback_error)
        val statusText = when (session.phase) {
            Phase.LOADING -> getString(R.string.loading)
            Phase.PAUSED -> getString(R.string.paused)
            else -> ""
        }
        binding.playbackStatus.visibility = if (statusText.isEmpty()) View.GONE else View.VISIBLE
        if (binding.playbackStatus.text != statusText) binding.playbackStatus.text = statusText
    }

    @Suppress("DEPRECATION") // Older Android versions use bar colors and decor flags.
    private fun renderBackground(active: Boolean) {
        timerHandler.removeCallbacks(clearFlash)
        if (!active) suppressedFlashAt = null
        val now = SystemClock.elapsedRealtime()
        val lastInterval = session.lastIntervalAtMillis
        if (!store.screenFlash && lastInterval != null) suppressedFlashAt = lastInterval
        val flashRemaining = if (visible && session.phase == Phase.PLAYING && store.screenFlash && lastInterval != suppressedFlashAt) {
            lastInterval?.let { INTERVAL_FLASH_MILLIS - (now - it) } ?: 0L
        } else 0L
        val background = when {
            !active -> getColor(R.color.background)
            flashRemaining > 0 -> getColor(
                if (session.settings?.remainingSeconds(session.elapsedMillis(now)) == 0L) R.color.completion_flash
                else R.color.interval_flash)
            else -> Color.BLACK
        }
        if (flashRemaining > 0) timerHandler.postDelayed(clearFlash, flashRemaining)
        // The root also covers the system bar insets on edge-to-edge Android versions.
        binding.root.setBackgroundColor(background)
        if (Build.VERSION.SDK_INT < 35) {
            window.statusBarColor = background
            window.navigationBarColor = background
        }
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = !active
        val lightBars = !active && resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (lightBars) mask else 0, mask)
        } else {
            val mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            window.decorView.systemUiVisibility = (window.decorView.systemUiVisibility and mask.inv()) or if (lightBars) mask else 0
        }
    }

    private fun updateTimer(elapsedMillis: Long = session.elapsedMillis(SystemClock.elapsedRealtime())) {
        val settings = session.settings ?: return
        val remaining = settings.remainingSeconds(elapsedMillis)
        binding.intervalRemaining.text = getString(
            R.string.interval_remaining, formatTimer(settings.intervalRemainingSeconds(elapsedMillis)))
        binding.elapsed.text = formatTimer(remaining ?: (elapsedMillis / 1_000))
        binding.timerLabel.setText(if (settings.unlimited) R.string.elapsed_label else R.string.remaining_label)
        binding.playbackCounter.apply {
            visibility = if (!settings.unlimited && settings.limitMode == LimitMode.COUNT) View.VISIBLE else View.GONE
            if (visibility == View.VISIBLE) {
                val left = (settings.repeatCount - settings.completedIntervals(elapsedMillis)).toInt()
                text = resources.getQuantityString(R.plurals.intervals_left, left, left)
            }
        }
    }

    companion object {
        private const val STATE_CONFIRM_STOP = "confirm_stop"
        private const val STATE_INTERVAL_PICKER_OPEN = "interval_picker_open"
        private const val STATE_INTERVAL_PICKER_MINUTES = "interval_picker_minutes"
        private const val STATE_INTERVAL_PICKER_SECONDS = "interval_picker_seconds"
        private const val STATE_SOUND_PICKER_TARGET = "sound_picker_target"
        private const val STATE_SOUND_PICKER_PENDING = "sound_picker_pending"
    }
}
