package net.namekdev.moments

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class TickAppTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var service: TickService
    private var bound = false
    private val connected = CountDownLatch(1)
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as TickService.LocalBinder).service
            connected.countDown()
        }
        override fun onServiceDisconnected(name: ComponentName) = Unit
    }

    @Before fun setUp() {
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        context.getSharedPreferences("tick_settings", Context.MODE_PRIVATE).edit().clear().commit()
        SettingsStore(context).notificationRequested = true
        scenario = ActivityScenario.launch(MainActivity::class.java)
        bound = context.bindService(Intent(context, TickService::class.java), connection, Context.BIND_AUTO_CREATE)
        assertTrue(connected.await(5, TimeUnit.SECONDS))
        await { activityValue { it.findViewById<Button>(R.id.start_stop).isEnabled } }
    }

    @After fun tearDown() {
        if (::service.isInitialized) instrumentation.runOnMainSync {
            service.onStartCommand(Intent().setAction(TickService.ACTION_STOP), 0, 0)
        }
        context.stopService(Intent(context, TickService::class.java))
        if (::scenario.isInitialized) scenario.close()
        if (bound) context.unbindService(connection)
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
    }

    @Test fun defaultsValidationAndAutomaticSettingsRestoration() {
        assertEquals(TickSettings(), SettingsStore(context).load())
        assertEquals("00:10", activityValue { it.findViewById<TextView>(R.id.interval).text.toString() })
        assertEquals(R.id.count_mode, activityValue { it.findViewById<RadioGroup>(R.id.limit_mode).checkedRadioButtonId })
        assertFalse(activityValue { it.findViewById<View>(R.id.playback_error).isShown })
        scenario.onActivity { activity ->
            val repeats = activity.findViewById<EditText>(R.id.repeats)
            for (invalid in listOf("", "0", "-1", "2147483648")) {
                repeats.setText(invalid)
                activity.findViewById<Button>(R.id.start_stop).performClick()
                assertNotNull(repeats.error)
                assertFalse(service.state.active)
            }
            activity.setIntervalSeconds(7)
            repeats.setText("13")
            activity.findViewById<RadioButton>(R.id.unlimited).isChecked = true
            assertFalse(repeats.isEnabled)
            assertFalse(repeats.isShown)
        }
        assertEquals(TickSettings(7, 13, true), SettingsStore(context).load())
        scenario.recreate()
        assertEquals("00:07", activityValue { it.findViewById<TextView>(R.id.interval).text.toString() })
        assertEquals("13", activityValue { it.findViewById<EditText>(R.id.repeats).text.toString() })
        assertTrue(activityValue { it.findViewById<RadioButton>(R.id.unlimited).isChecked })
        assertFalse(activityValue { it.findViewById<EditText>(R.id.repeats).isEnabled })
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        assertEquals("00:07", activityValue { it.findViewById<TextView>(R.id.interval).text.toString() })
        assertEquals("13", activityValue { it.findViewById<EditText>(R.id.repeats).text.toString() })
        assertFalse(activityValue { it.findViewById<EditText>(R.id.repeats).isEnabled })
        scenario.onActivity { it.findViewById<RadioGroup>(R.id.limit_mode).check(R.id.count_mode) }
        assertTrue(activityValue { it.findViewById<EditText>(R.id.repeats).isEnabled })
        assertTrue(activityValue { it.findViewById<EditText>(R.id.repeats).isShown })
    }

    @Test fun intervalPickerChoosesMinutesAndSecondsRejectsZeroAndPersists() {
        val doneLabel = context.getString(R.string.done)
        val cancelLabel = context.getString(R.string.cancel)
        fun clickPickerAction(label: String) {
            await {
                instrumentation.uiAutomation.rootInActiveWindow
                    ?.findAccessibilityNodeInfosByText(label)?.any { it.text?.toString() == label } == true
            }
            val action = instrumentation.uiAutomation.rootInActiveWindow
                .findAccessibilityNodeInfosByText(label).first { it.text?.toString() == label }
            assertTrue(action.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        }
        scenario.onActivity { it.findViewById<View>(R.id.interval_dial).performClick() }
        await { activityValue { it.intervalPicker?.isShowing == true } }
        scenario.onActivity { activity ->
            val picker = activity.intervalPicker!!
            assertEquals(0, picker.minutesPicker.value)
            assertEquals(10, picker.secondsPicker.value)
            picker.minutesPicker.value = 5
            picker.secondsPicker.value = 0
        }
        clickPickerAction(doneLabel)
        await { activityValue { it.intervalPicker == null } }
        assertEquals("05:00", activityValue { it.findViewById<TextView>(R.id.interval).text.toString() })
        assertEquals(300, SettingsStore(context).load().intervalSeconds)
        assertEquals("50:00", activityValue { it.findViewById<TextView>(R.id.duration_preview).text.toString() })

        // Cancelling leaves the saved interval unchanged.
        scenario.onActivity { it.findViewById<View>(R.id.interval_dial).performClick() }
        await { activityValue { it.intervalPicker?.isShowing == true } }
        scenario.onActivity { activity ->
            val picker = activity.intervalPicker!!
            assertEquals(5, picker.minutesPicker.value)
            assertEquals(0, picker.secondsPicker.value)
            picker.minutesPicker.value = 1
            picker.secondsPicker.value = 30
        }
        clickPickerAction(cancelLabel)
        await { activityValue { it.intervalPicker == null } }
        assertEquals("05:00", activityValue { it.findViewById<TextView>(R.id.interval).text.toString() })
        assertEquals(300, SettingsStore(context).load().intervalSeconds)

        // Zero minutes and zero seconds cannot be confirmed.
        scenario.onActivity { it.findViewById<View>(R.id.interval_dial).performClick() }
        await { activityValue { it.intervalPicker?.isShowing == true } }
        scenario.onActivity { activity ->
            val picker = activity.intervalPicker!!
            picker.minutesPicker.value = 0
            picker.secondsPicker.value = 0
        }
        clickPickerAction(doneLabel)
        instrumentation.waitForIdleSync()
        assertTrue(activityValue { it.intervalPicker?.isShowing == true })
        assertEquals(300, SettingsStore(context).load().intervalSeconds)
        val minError = context.getString(R.string.interval_min_error)
        assertTrue(instrumentation.uiAutomation.rootInActiveWindow
            .findAccessibilityNodeInfosByText(minError).any { it.text?.toString() == minError })

        // Selecting minutes and seconds commits and survives recreation and relaunch.
        scenario.onActivity { activity ->
            val picker = activity.intervalPicker!!
            picker.minutesPicker.value = 1
            picker.secondsPicker.value = 30
        }
        clickPickerAction(doneLabel)
        await { activityValue { it.intervalPicker == null } }
        assertEquals("01:30", activityValue { it.findViewById<TextView>(R.id.interval).text.toString() })
        assertEquals(90, SettingsStore(context).load().intervalSeconds)
        assertEquals("15:00", activityValue { it.findViewById<TextView>(R.id.duration_preview).text.toString() })
        scenario.recreate()
        assertEquals("01:30", activityValue { it.findViewById<TextView>(R.id.interval).text.toString() })
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        assertEquals("01:30", activityValue { it.findViewById<TextView>(R.id.interval).text.toString() })
        assertEquals(90, SettingsStore(context).load().intervalSeconds)
    }

    @Test fun intervalPickerSurvivesRotationWithPendingValues() {
        scenario.onActivity { it.findViewById<View>(R.id.interval_dial).performClick() }
        await { activityValue { it.intervalPicker?.isShowing == true } }
        scenario.onActivity { activity ->
            val picker = activity.intervalPicker!!
            picker.minutesPicker.value = 3
            picker.secondsPicker.value = 45
        }
        scenario.recreate()
        await { activityValue { it.intervalPicker?.isShowing == true } }
        assertEquals(10, SettingsStore(context).load().intervalSeconds)
        scenario.onActivity { activity ->
            val picker = activity.intervalPicker!!
            assertEquals(3, picker.minutesPicker.value)
            assertEquals(45, picker.secondsPicker.value)
        }
        val doneLabel = context.getString(R.string.done)
        await {
            instrumentation.uiAutomation.rootInActiveWindow
                ?.findAccessibilityNodeInfosByText(doneLabel)?.any { it.text?.toString() == doneLabel } == true
        }
        val confirm = instrumentation.uiAutomation.rootInActiveWindow
            .findAccessibilityNodeInfosByText(doneLabel).first { it.text?.toString() == doneLabel }
        assertTrue(confirm.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await { activityValue { it.intervalPicker == null } }
        assertEquals("03:45", activityValue { it.findViewById<TextView>(R.id.interval).text.toString() })
        assertEquals(225, SettingsStore(context).load().intervalSeconds)
    }

    @Test fun settingsFitAndSoundRowsStayFixedAcrossModesInBothOrientations() {
        for ((requested, expected) in listOf(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT to Configuration.ORIENTATION_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE to Configuration.ORIENTATION_LANDSCAPE,
        )) {
            scenario.onActivity { it.requestedOrientation = requested }
            await { activityValue { it.resources.configuration.orientation == expected } }
            var soundPositions: List<Int>? = null
            for (mode in listOf(R.id.count_mode, R.id.time_mode, R.id.unlimited)) {
                scenario.onActivity { it.findViewById<RadioGroup>(R.id.limit_mode).check(mode) }
                instrumentation.waitForIdleSync()
                assertFalse("Settings require scrolling in orientation $expected, mode $mode", activityValue {
                    val screen = it.findViewById<ScrollView>(R.id.configuration_screen)
                    screen.canScrollVertically(1) || screen.canScrollVertically(-1)
                })
                val positions = activityValue { activity ->
                    listOf(R.id.boundary_sound, R.id.sound, R.id.finish_sound).map { id ->
                        IntArray(2).also { activity.findViewById<View>(id).getLocationOnScreen(it) }[1]
                    }
                }
                if (soundPositions == null) soundPositions = positions
                assertEquals("Sound rows moved in orientation $expected, mode $mode", soundPositions, positions)
                scenario.onActivity { activity ->
                    for (id in listOf(R.id.brand_header, R.id.limit_mode, R.id.interval_dial, R.id.interval, R.id.interval_decrease,
                        R.id.interval_increase, R.id.boundary_sound, R.id.sound, R.id.finish_sound, R.id.duration_fields, R.id.start_stop)) {
                        val view = activity.findViewById<View>(id)
                        val visible = android.graphics.Rect()
                        assertTrue("Control $id is hidden", view.getGlobalVisibleRect(visible))
                        assertEquals("Control $id is clipped horizontally", view.width, visible.width())
                        assertEquals("Control $id is clipped vertically", view.height, visible.height())
                    }
                    val screen = activity.findViewById<ScrollView>(R.id.configuration_screen)
                    val content = screen.getChildAt(0)
                    val screenLoc = IntArray(2).also { screen.getLocationOnScreen(it) }
                    val begin = activity.findViewById<View>(R.id.start_stop)
                    val beginLoc = IntArray(2).also { begin.getLocationOnScreen(it) }
                    val expectedBottom = screenLoc[1] + screen.height - content.paddingBottom
                    assertTrue("Begin should stay pinned to the bottom of the screen",
                        kotlin.math.abs((beginLoc[1] + begin.height) - expectedBottom) <= 4)
                }
            }
        }
    }

    @Test fun compactPortraitKeepsBeginVisibleAndSoundRowsFixedAfterResizing() {
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        await { activityValue { it.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT } }
        await { activityValue { it.findViewById<View>(R.id.configuration_screen).let { screen -> screen.isLaidOut && !screen.isLayoutRequested } } }
        var compactDialHeight = 0
        for ((widthDp, heightDp) in listOf(360 to 640, 320 to 640, 360 to 760)) {
            scenario.onActivity {
                val density = it.resources.displayMetrics.density
                it.findViewById<ScrollView>(R.id.configuration_screen).apply {
                    layoutParams = layoutParams.apply {
                        width = (widthDp * density).toInt()
                        height = minOf((heightDp * density).toInt(), it.findViewById<View>(R.id.root).height)
                    }
                }
            }
            var soundPositions: List<Int>? = null
            for (mode in listOf(R.id.count_mode, R.id.time_mode, R.id.unlimited)) {
                scenario.onActivity { it.findViewById<RadioGroup>(R.id.limit_mode).check(mode) }
                instrumentation.waitForIdleSync()
                scenario.onActivity { activity ->
                    val screen = activity.findViewById<ScrollView>(R.id.configuration_screen)
                    assertEquals((widthDp * activity.resources.displayMetrics.density).toInt(), screen.width)
                    assertFalse("Settings overflow ${widthDp}x$heightDp, mode $mode", screen.canScrollVertically(1) || screen.canScrollVertically(-1))
                    val begin = activity.findViewById<Button>(R.id.start_stop)
                    val visible = android.graphics.Rect()
                    assertTrue(begin.getGlobalVisibleRect(visible))
                    assertEquals("Begin is clipped", begin.height, visible.height())
                    val positions = listOf(R.id.boundary_sound, R.id.sound, R.id.finish_sound).map { id ->
                        IntArray(2).also { activity.findViewById<View>(id).getLocationOnScreen(it) }[1]
                    }
                    if (soundPositions == null) soundPositions = positions
                    assertEquals("Sound rows moved in mode $mode", soundPositions, positions)
                    val dialHeight = activity.findViewById<View>(R.id.interval_fields).height
                    if (heightDp == 640) {
                        assertTrue("Dial did not adapt to the shorter viewport", dialHeight < activity.resources.getDimensionPixelSize(R.dimen.dial_area_height))
                        compactDialHeight = dialHeight
                    } else {
                        assertTrue("Dial did not grow after enlarging the viewport", dialHeight > compactDialHeight)
                    }
                    for (id in listOf(R.id.interval_decrease, R.id.interval_increase, R.id.count_decrease, R.id.count_increase)) {
                        assertTrue(activity.findViewById<View>(id).height >= 48 * activity.resources.displayMetrics.density)
                    }
                }
            }
        }
    }

    @Test fun dialDoesNotShrinkWhenSoftKeyboardOpens() {
        if (Build.VERSION.SDK_INT < 30) return
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        await { activityValue { it.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT } }
        await { activityValue { it.findViewById<View>(R.id.configuration_screen).let { screen -> screen.isLaidOut && !screen.isLayoutRequested } } }
        val initialDialWidth = activityValue { it.findViewById<View>(R.id.interval_dial).width }
        val initialAreaHeight = activityValue { it.findViewById<View>(R.id.interval_fields).height }
        val previousImePref = shell("settings get secure show_ime_with_hard_keyboard").trim()
        shell("settings put secure show_ime_with_hard_keyboard 1")
        try {
            scenario.onActivity { activity ->
                val repeats = activity.findViewById<EditText>(R.id.repeats)
                repeats.requestFocus()
                activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    .showSoftInput(repeats, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
            await {
                activityValue {
                    it.findViewById<View>(R.id.root).rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == true
                }
            }
            instrumentation.waitForIdleSync()
            assertEquals("Dial width shrank when IME opened", initialDialWidth,
                activityValue { it.findViewById<View>(R.id.interval_dial).width })
            assertEquals("Dial area height shrank when IME opened", initialAreaHeight,
                activityValue { it.findViewById<View>(R.id.interval_fields).height })
        } finally {
            scenario.onActivity { activity ->
                val repeats = activity.findViewById<EditText>(R.id.repeats)
                activity.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    .hideSoftInputFromWindow(repeats.windowToken, 0)
            }
            if (previousImePref.isNotEmpty() && previousImePref != "null") {
                shell("settings put secure show_ime_with_hard_keyboard $previousImePref")
            }
        }
    }

    @Test fun steppersRespectBoundsSaveAndLockDuringPlayback() {
        scenario.onActivity { activity ->
            val interval = activity.findViewById<TextView>(R.id.interval)
            val count = activity.findViewById<EditText>(R.id.repeats)
            activity.findViewById<Button>(R.id.interval_increase).performClick()
            activity.findViewById<Button>(R.id.count_decrease).performClick()
            assertEquals("00:11", interval.text.toString())
            assertEquals(TickSettings(11, 9), SettingsStore(context).load())
            assertEquals("01:39", activity.findViewById<TextView>(R.id.duration_preview).text.toString())
            activity.setIntervalSeconds(59)
            activity.findViewById<Button>(R.id.interval_increase).performClick()
            assertEquals("01:00", interval.text.toString())
            activity.findViewById<Button>(R.id.interval_decrease).performClick()
            assertEquals("00:59", interval.text.toString())
            activity.setIntervalSeconds(1)
            activity.findViewById<Button>(R.id.interval_decrease).performClick()
            assertEquals("00:01", interval.text.toString())
            activity.setIntervalSeconds(Int.MAX_VALUE)
            activity.findViewById<Button>(R.id.interval_increase).performClick()
            assertEquals(formatInterval(Int.MAX_VALUE), interval.text.toString())
            count.setText("1")
            activity.findViewById<Button>(R.id.count_decrease).performClick()
            assertEquals("1", count.text.toString())
            count.setText(Int.MAX_VALUE.toString())
            activity.findViewById<Button>(R.id.count_increase).performClick()
            assertEquals(Int.MAX_VALUE.toString(), count.text.toString())
            count.setText("")
            activity.findViewById<Button>(R.id.count_decrease).performClick()
            assertEquals("1", count.text.toString())
            assertNull(count.error)
        }
        configure(10, 9, true)
        selectSound(TickSound.NONE)
        click()
        await { currentState().phase == Phase.PLAYING }
        for (id in listOf(R.id.interval_dial, R.id.interval_decrease, R.id.interval_increase, R.id.count_decrease, R.id.count_increase)) {
            assertFalse(activityValue { it.findViewById<View>(id).isEnabled })
        }
        click()
        await { currentState().phase == Phase.STOPPED }
        assertTrue(activityValue { it.findViewById<View>(R.id.interval_dial).isEnabled })
        assertTrue(activityValue { it.findViewById<View>(R.id.interval_increase).isEnabled })
        assertFalse(activityValue { it.findViewById<View>(R.id.count_increase).isEnabled })
    }

    @Test fun durationPreviewFollowsValidEditsModesAndRestoration() {
        fun preview() = activityValue { it.findViewById<TextView>(R.id.duration_preview).text.toString() }
        assertEquals("01:40", preview())
        configure(300, 10, false)
        assertEquals("50:00", preview())
        configure(7, 13, false)
        assertEquals("01:31", preview())
        configureTime(2, 5)
        assertEquals("02:05", preview())
        scenario.onActivity { it.findViewById<EditText>(R.id.time_seconds).setText("60") }
        assertEquals(context.getString(R.string.duration_invalid), preview())
        scenario.onActivity { it.findViewById<RadioGroup>(R.id.limit_mode).check(R.id.unlimited) }
        assertEquals(context.getString(R.string.no_time_limit), preview())
        configure(Int.MAX_VALUE, Int.MAX_VALUE, false)
        assertEquals(formatTimer(Int.MAX_VALUE.toLong() * Int.MAX_VALUE), preview())
        scenario.recreate()
        assertEquals(formatTimer(Int.MAX_VALUE.toLong() * Int.MAX_VALUE), preview())
    }

    @Test fun invalidEditsNeverReplaceSavedValidValues() {
        configure(4, 17, false)
        scenario.onActivity {
            it.findViewById<EditText>(R.id.repeats).setText("0")
        }
        assertEquals(TickSettings(4, 17, false), SettingsStore(context).load())
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        assertEquals("00:04", activityValue { it.findViewById<TextView>(R.id.interval).text.toString() })
        assertEquals("17", activityValue { it.findViewById<EditText>(R.id.repeats).text.toString() })
    }

    @Test fun finitePlaybackCountsExactlyAndReleasesResources() {
        configure(1, 3, false)
        click()
        await { currentState().phase == Phase.PLAYING }
        assertTrue(activityValue { it.findViewById<View>(R.id.playback_screen).isShown })
        assertFalse(activityValue { it.findViewById<View>(R.id.configuration_screen).isShown })
        assertFalse(activityValue { it.findViewById<View>(R.id.interval_dial).isEnabled })
        assertFalse(activityValue { it.findViewById<TextView>(R.id.interval).isEnabled })
        assertFalse(activityValue { it.findViewById<RadioButton>(R.id.unlimited).isEnabled })
        await { currentState().phase == Phase.COMPLETE }
        assertEquals(3L, currentState().completed)
        assertFalse(activityValue { it.findViewById<View>(R.id.playback_error).isShown })
        assertTrue(activityValue { it.findViewById<View>(R.id.interval_dial).isEnabled })
        assertTrue(activityValue { it.findViewById<TextView>(R.id.interval).isEnabled })
        assertTrue(activityValue { it.findViewById<View>(R.id.configuration_screen).isShown })
        assertReleased()
    }

    @Test fun rotationAndReopeningKeepActiveSession() {
        configure(1, 2, true)
        click()
        await { currentState().completed >= 1 }
        val before = currentState().completed
        val startedAt = currentState().startedAtMillis
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        await { activityValue { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE } }
        scenario.recreate()
        await { activityValue { it.findViewById<Button>(R.id.stop).isShown } }
        assertTimerMatchesSession()
        assertTrue(currentState().completed >= before)
        scenario.close()
        val closedCount = currentState().completed
        await { currentState().completed > closedCount }
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await { activityValue { it.findViewById<Button>(R.id.stop).isShown } }
        assertTimerMatchesSession()
        assertEquals(startedAt, currentState().startedAtMillis)
        assertFalse(activityValue { it.findViewById<TextView>(R.id.interval).isEnabled })
        click()
        await { currentState().phase == Phase.STOPPED }
        assertReleased()
    }

    @Test fun rapidStartStopAndDuplicateStartsDoNotLeakOrRestart() {
        configure(1, 1, true)
        repeat(12) {
            click()
            click()
            await { currentState().phase == Phase.STOPPED }
            assertReleased()
        }
        click()
        await { currentState().completed >= 1 }
        val count = currentState().completed
        instrumentation.runOnMainSync {
            service.onStartCommand(startIntent(10, 10, false), 0, 0)
        }
        assertTrue(currentState().completed >= count)
        assertEquals(TickSettings(1, 1, true), currentState().settings)
        click()
        await { currentState().phase == Phase.STOPPED }
        configure(1, 1, false)
        click()
        await { currentState().phase == Phase.COMPLETE }
        assertEquals(1L, currentState().completed)
        assertReleased()
    }

    @Test fun stopWhileSoundLoadsCannotBeUndoneByLoadCallback() {
        // Same main-loop turn guarantees Stop precedes SoundPool's asynchronous load callback.
        scenario.onActivity { activity ->
            service.onStartCommand(startIntent(1, 10, true), 0, 0)
            assertEquals(Phase.LOADING, service.state.phase)
            assertFalse(activity.findViewById<Button>(R.id.pause_resume).isEnabled)
            service.onStartCommand(Intent().setAction(TickService.ACTION_PAUSE), 0, 0)
            service.onStartCommand(Intent().setAction(TickService.ACTION_RESUME), 0, 0)
            assertEquals(Phase.LOADING, service.state.phase)
            service.onStartCommand(Intent().setAction(TickService.ACTION_STOP), 0, 0)
        }
        SystemClock.sleep(500)
        assertEquals(Phase.STOPPED, currentState().phase)
        assertEquals(0L, currentState().completed)
        assertReleased()
        configure(1, 1, false)
        click()
        await { currentState().phase == Phase.COMPLETE }
        assertEquals(1L, currentState().completed)
    }

    @Test fun queuedRestartSurvivesRemovingEveryActivityAndTestBinding() {
        scenario.onActivity {
            context.startForegroundService(startIntent(1, 1, true))
            context.startService(Intent(context, TickService::class.java).setAction(TickService.ACTION_STOP))
            context.startForegroundService(startIntent(1, 7, true))
        }
        await { currentState().settings == TickSettings(1, 7, true) && currentState().completed >= 1 }
        scenario.close()
        context.unbindService(connection)
        bound = false
        SystemClock.sleep(1_500)
        val dump = shell("dumpsys activity service net.namekdev.moments/.TickService")
        assertTrue(dump, dump.contains("engineRunning=true foreground=true"))
    }

    @Test fun screenOffPlaybackHoldsWakeLockAndStopsCleanly() {
        configure(1, 2, true)
        click()
        await { currentState().completed >= 1 }
        val before = currentState().completed
        shell("input keyevent KEYCODE_SLEEP")
        await { !context.getSystemService(PowerManager::class.java).isInteractive }
        await { currentState().completed >= before + 3 }
        val dump = shell("dumpsys activity service net.namekdev.moments/.TickService")
        assertTrue(dump, dump.contains("wakeLockHeld=true"))
        assertTrue(dump, dump.contains("foreground=true"))
        // Exercise the notification's actual PendingIntent while the screen is off.
        val notification = context.getSystemService(NotificationManager::class.java).activeNotifications.single()
        assertTrue(notification.notification.flags and android.app.Notification.FLAG_ONGOING_EVENT != 0)
        notification.notification.actions.single { it.title == "Stop" }.actionIntent.send()
        await { currentState().phase == Phase.STOPPED }
        assertReleased()
    }

    @Test fun notificationIsSilentAndStopActionCancelsPlayback() {
        configure(1, 2, true)
        click()
        await { currentState().completed >= 1 }
        val manager = context.getSystemService(NotificationManager::class.java)
        val notification = manager.activeNotifications.single().notification
        val channel = manager.getNotificationChannel(notification.channelId)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
        val contentText = notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Unexpected notification text: $contentText", contentText.contains("Interval: 00:01"))
        assertEquals(listOf("Pause", "Stop"), notification.actions.map { it.title.toString() })
        notification.actions.single { it.title == "Stop" }.actionIntent.send()
        await { currentState().phase == Phase.STOPPED }
        assertReleased()
    }

    @Test fun selectingUnlimitedPreservesTheLastValidFiniteCount() {
        configure(1, 17, false)
        scenario.onActivity {
            it.findViewById<EditText>(R.id.repeats).setText("")
            it.findViewById<RadioButton>(R.id.unlimited).isChecked = true
        }
        assertEquals(TickSettings(1, 17, true), SettingsStore(context).load())
        scenario.onActivity { it.findViewById<RadioGroup>(R.id.limit_mode).check(R.id.count_mode) }
        assertEquals("17", activityValue { it.findViewById<EditText>(R.id.repeats).text.toString() })
        assertTrue(activityValue { it.findViewById<EditText>(R.id.repeats).isEnabled })
    }

    @Test fun slowTimerRenderingCatchesUpWithoutWaitingAnotherSecond() {
        selectSound(TickSound.NONE)
        for (unlimited in listOf(false, true)) {
            configure(10, 2, unlimited)
            click()
            await { currentState().phase == Phase.PLAYING }
            val checked = CountDownLatch(1)
            var delayed = false
            var expected = ""
            var actual = ""
            lateinit var timer: TextView
            val watcher = object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (delayed) return
                    delayed = true
                    // Simulate rendering work that crosses the next second boundary.
                    SystemClock.sleep(1_150)
                    timer.post {
                        val state = service.state
                        val elapsedMillis = state.elapsedMillis(SystemClock.elapsedRealtime())
                        expected = formatTimer(state.settings!!.remainingSeconds(elapsedMillis) ?: elapsedMillis / 1_000)
                        actual = timer.text.toString()
                        checked.countDown()
                    }
                }
            }
            scenario.onActivity {
                timer = it.findViewById(R.id.elapsed)
                timer.addTextChangedListener(watcher)
            }
            try {
                assertTrue("Delayed timer update did not complete", checked.await(8, TimeUnit.SECONDS))
                assertEquals("Timer must catch up immediately after rendering, unlimited=$unlimited", expected, actual)
            } finally {
                scenario.onActivity { timer.removeTextChangedListener(watcher) }
            }
            click()
            await { currentState().phase == Phase.STOPPED }
        }
    }

    @Test fun elapsedTimeAdvancesBetweenTicksAndStopRequiresConfirmation() {
        configure(10, 7, true)
        click()
        await { currentState().phase == Phase.PLAYING }
        val startedAt = currentState().startedAtMillis!!
        val initialTime = displayedSeconds()
        await { displayedSeconds() > initialTime }
        assertEquals(0L, currentState().completed)
        assertEquals("Elapsed", activityValue { it.findViewById<TextView>(R.id.timer_label).text.toString() })
        assertFalse(activityValue { it.findViewById<View>(R.id.playback_counter).isShown })
        assertTimerMatchesSession()

        requestStop()
        await { dialogButton("Keep going") != null }
        assertTrue(currentState().active)
        chooseDialog("Keep going")
        assertTrue(currentState().active)
        assertFalse(activityValue { it.findViewById<View>(R.id.configuration_screen).isShown })
        assertEquals(startedAt, currentState().startedAtMillis)

        requestStop()
        chooseDialog("Stop")
        await { currentState().phase == Phase.STOPPED }
        assertTrue(activityValue { it.findViewById<View>(R.id.configuration_screen).isShown })
        assertFalse(activityValue { it.findViewById<View>(R.id.playback_screen).isShown })
        assertEquals(TickSettings(10, 7, true), SettingsStore(context).load())
        assertReleased()

        click()
        await { currentState().phase == Phase.PLAYING }
        assertTrue(currentState().startedAtMillis!! > startedAt)
        assertTimerMatchesSession()
    }

    @Test fun bothLimitsAndSelectedModeSurviveRotationReopeningAndUnlimited() {
        configure(7, 13, false)
        configureTime(1, 25)
        selectSound(TickSound.NONE)
        val saved = TickSettings(7, 13, false, TickSound.NONE, LimitMode.TIME, 85)
        assertEquals(saved, SettingsStore(context).load())
        scenario.recreate()
        assertEquals(R.id.time_mode, activityValue { it.findViewById<RadioGroup>(R.id.limit_mode).checkedRadioButtonId })
        assertEquals("1", activityValue { it.findViewById<EditText>(R.id.time_minutes).text.toString() })
        assertEquals("25", activityValue { it.findViewById<EditText>(R.id.time_seconds).text.toString() })
        assertFalse(activityValue { it.findViewById<View>(R.id.repeats).isShown })
        scenario.onActivity { it.findViewById<RadioButton>(R.id.unlimited).isChecked = true }
        for (id in listOf(R.id.time_minutes, R.id.time_seconds)) {
            assertFalse(activityValue { it.findViewById<View>(id).isEnabled })
        }
        for (id in listOf(R.id.repeats, R.id.time_limit_fields, R.id.limit_label)) {
            assertFalse(activityValue { it.findViewById<View>(id).isShown })
        }
        for (id in listOf(R.id.unlimited, R.id.count_mode, R.id.time_mode)) {
            assertTrue(activityValue { it.findViewById<View>(id).isEnabled })
            assertEquals(id == R.id.unlimited, activityValue { it.findViewById<RadioButton>(id).isChecked })
        }
        scenario.recreate()
        assertEquals(R.id.unlimited, activityValue { it.findViewById<RadioGroup>(R.id.limit_mode).checkedRadioButtonId })
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        assertEquals(saved.copy(unlimited = true), SettingsStore(context).load())
        assertFalse(activityValue { it.findViewById<View>(R.id.time_seconds).isEnabled })
        scenario.onActivity { it.findViewById<RadioGroup>(R.id.limit_mode).check(R.id.count_mode) }
        assertFalse(activityValue { it.findViewById<RadioButton>(R.id.unlimited).isChecked })
        assertEquals("13", activityValue { it.findViewById<EditText>(R.id.repeats).text.toString() })
        assertTrue(activityValue { it.findViewById<View>(R.id.repeats).isEnabled })
        assertTrue(activityValue { it.findViewById<View>(R.id.repeats).isShown })
        scenario.onActivity { it.findViewById<RadioGroup>(R.id.limit_mode).check(R.id.time_mode) }
        assertEquals(saved, SettingsStore(context).load())
        assertEquals("25", activityValue { it.findViewById<EditText>(R.id.time_seconds).text.toString() })
        assertTrue(activityValue { it.findViewById<View>(R.id.time_seconds).isEnabled })
    }

    @Test fun invalidTimeLimitsCannotStartOrReplaceTheLastValidLimit() {
        configure(2, 7, false)
        configureTime(0, 9)
        scenario.onActivity { activity ->
            val minutes = activity.findViewById<EditText>(R.id.time_minutes)
            val seconds = activity.findViewById<EditText>(R.id.time_seconds)
            for ((m, s) in listOf("0" to "", "0" to "0", "0" to "-1", "0" to "60",
                "0" to "2147483648", "" to "9", "-1" to "9", "35791394" to "9")) {
                seconds.setText("")
                minutes.setText(m)
                seconds.setText(s)
                activity.findViewById<Button>(R.id.start_stop).performClick()
                assertNotNull(minutes.error)
                assertNotNull(seconds.error)
                assertFalse(service.state.active)
            }
        }
        assertEquals(9, SettingsStore(context).load().timeLimitSeconds)
        scenario.onActivity { it.findViewById<RadioButton>(R.id.unlimited).isChecked = true }
        assertEquals("0", activityValue { it.findViewById<EditText>(R.id.time_minutes).text.toString() })
        assertEquals("9", activityValue { it.findViewById<EditText>(R.id.time_seconds).text.toString() })
        click()
        await { currentState().phase == Phase.PLAYING }
        assertTrue(currentState().settings!!.unlimited)
        assertEquals("Elapsed", activityValue { it.findViewById<TextView>(R.id.timer_label).text.toString() })
        assertFalse(activityValue { it.findViewById<View>(R.id.playback_counter).isShown })
        click()
        assertReleased()
    }

    @Test fun countModeCountsDownTimeAndIntervalsThroughTheFinalSound() {
        configure(2, 2, false)
        selectSound(TickSound.GONG)
        click()
        await { currentState().phase == Phase.PLAYING }
        assertEquals(4L, displayedSeconds())
        assertEquals("Time left", activityValue { it.findViewById<TextView>(R.id.timer_label).text.toString() })
        assertEquals("2 intervals left", activityValue { it.findViewById<TextView>(R.id.playback_counter).text.toString() })
        await { displayedSeconds() == 3L }
        assertEquals(0L, currentState().completed)
        await { currentState().completed == 1L }
        assertEquals("1 interval left", activityValue { it.findViewById<TextView>(R.id.playback_counter).text.toString() })
        await { displayedSeconds() == 0L }
        assertEquals("0 intervals left", activityValue { it.findViewById<TextView>(R.id.playback_counter).text.toString() })
        assertEquals(Phase.PLAYING, currentState().phase)
        SystemClock.sleep(1_100)
        assertEquals(0L, displayedSeconds())
        assertEquals(Phase.PLAYING, currentState().phase)
        await { currentState().phase == Phase.COMPLETE }
        assertTrue(activityValue { it.findViewById<View>(R.id.configuration_screen).isShown })
        assertReleased()
    }

    @Test fun timeLimitCountsDownWithoutIntervalsAndEndsBetweenTicks() {
        configure(2, 99, false)
        configureTime(0, 5)
        selectSound(TickSound.GONG)
        click()
        await { currentState().phase == Phase.PLAYING }
        val started = currentState().startedAtMillis!!
        assertEquals(5L, displayedSeconds())
        assertEquals(LimitMode.TIME, currentState().settings!!.limitMode)
        assertEquals("Time left", activityValue { it.findViewById<TextView>(R.id.timer_label).text.toString() })
        assertFalse(activityValue { it.findViewById<View>(R.id.playback_counter).isShown })
        for (id in listOf(R.id.time_minutes, R.id.time_seconds, R.id.count_mode, R.id.time_mode)) {
            assertFalse(activityValue { it.findViewById<View>(id).isEnabled })
        }
        await { displayedSeconds() == 4L }
        await { displayedSeconds() == 0L }
        assertEquals(2L, currentState().completed)
        assertEquals(Phase.PLAYING, currentState().phase)
        SystemClock.sleep(1_100)
        assertEquals(0L, displayedSeconds())
        assertEquals(Phase.PLAYING, currentState().phase)
        await { currentState().phase == Phase.COMPLETE }
        val duration = SystemClock.elapsedRealtime() - started
        assertTrue("Unexpected duration: $duration", duration in 8_200..9_500)
        assertTrue(activityValue { it.findViewById<View>(R.id.configuration_screen).isShown })
        assertReleased()
    }

    @Test fun finiteCountdownSurvivesRotationAndReopeningWithoutResetting() {
        configure(2, 30, false)
        configureTime(0, 30)
        click()
        await { currentState().phase == Phase.PLAYING }
        val started = currentState().startedAtMillis
        await { displayedSeconds() < 30 }
        val before = displayedSeconds()
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        await { activityValue { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE } }
        scenario.recreate()
        await { activityValue { it.findViewById<Button>(R.id.stop).isShown } }
        assertEquals(started, currentState().startedAtMillis)
        assertTrue(displayedSeconds() <= before)
        assertTimerMatchesSession()
        scenario.close()
        SystemClock.sleep(1_200)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await { activityValue { it.findViewById<Button>(R.id.stop).isShown } }
        assertEquals(started, currentState().startedAtMillis)
        assertTrue(displayedSeconds() < before)
        assertTimerMatchesSession()
        click()
        await { currentState().phase == Phase.STOPPED }
        assertEquals(LimitMode.TIME, SettingsStore(context).load().limitMode)
        assertReleased()
    }

    @Test fun stopConfirmationSurvivesRotationWithoutStoppingTheSession() {
        configure(1, 1, true)
        click()
        await { currentState().completed >= 1 }
        val startedAt = currentState().startedAtMillis
        requestStop()
        await { dialogButton("Keep going") != null }
        scenario.recreate()
        await { dialogButton("Keep going") != null }
        assertTrue(currentState().active)
        assertEquals(startedAt, currentState().startedAtMillis)
        chooseDialog("Stop")
        await { currentState().phase == Phase.STOPPED }
        assertTrue(activityValue { it.findViewById<View>(R.id.configuration_screen).isShown })
    }

    @Test fun finiteCompletionDismissesAPendingStopConfirmation() {
        configure(1, 3, false)
        click()
        await { currentState().completed >= 1 }
        requestStop()
        await { dialogButton("Keep going") != null }
        await { currentState().phase == Phase.COMPLETE }
        assertEquals(3L, currentState().completed)
        assertTrue(activityValue { it.findViewById<View>(R.id.configuration_screen).isShown })
        await { dialogButton("Keep going") == null }
        assertReleased()
    }

    @Test fun invalidServiceCommandFailsWithoutAcquiringResources() {
        instrumentation.runOnMainSync { service.onStartCommand(startIntent(0, -1, false), 0, 0) }
        assertEquals(Phase.FAILED, currentState().phase)
        assertTrue(activityValue { it.findViewById<View>(R.id.playback_error).isShown })
        assertEquals(context.getString(R.string.playback_error),
            activityValue { it.findViewById<TextView>(R.id.playback_error).text.toString() })
        assertReleased()
        instrumentation.runOnMainSync {
            service.onStartCommand(startIntent(1, 1, false).putExtra(TickService.EXTRA_TIME_MODE, true)
                .putExtra(TickService.EXTRA_TIME_LIMIT, 0), 0, 0)
        }
        assertEquals(Phase.FAILED, currentState().phase)
        assertReleased()
        configure(1, 1, false)
        click()
        await { currentState().phase == Phase.COMPLETE }
        assertFalse(activityValue { it.findViewById<View>(R.id.playback_error).isShown })
        assertReleased()
    }

    @Test fun invalidAndRacedStartForegroundServiceCommandsDoNotCrashOrLeak() {
        // Real startForegroundService() with invalid extras must satisfy the FGS contract before stopping.
        context.startForegroundService(startIntent(0, -1, false))
        await { currentState().phase == Phase.FAILED }
        assertTrue(activityValue { it.findViewById<View>(R.id.playback_error).isShown })
        assertReleased()

        // Raced duplicate startForegroundService() while active or paused must not disrupt playback or crash.
        configure(1, 20, true)
        selectSound(TickSound.NONE)
        click()
        await { currentState().phase == Phase.PLAYING }
        val startedAt = currentState().startedAtMillis
        context.startForegroundService(startIntent(10, 10, false))
        SystemClock.sleep(200)
        assertEquals(Phase.PLAYING, currentState().phase)
        assertEquals(startedAt, currentState().startedAtMillis)
        assertEquals(TickSettings(1, 20, true, TickSound.NONE), currentState().settings)

        pauseOrResume()
        await { currentState().phase == Phase.PAUSED }
        val paused = currentState()
        context.startForegroundService(startIntent(0, 0, false))
        SystemClock.sleep(200)
        assertEquals(paused, currentState())

        // Queued Stop followed by an invalid startForegroundService() must also stop cleanly.
        scenario.onActivity {
            context.startService(Intent(context, TickService::class.java).setAction(TickService.ACTION_STOP))
            context.startForegroundService(startIntent(0, 0, false))
        }
        await { currentState().phase == Phase.FAILED }
        assertReleased()

        // Follow-up valid session confirms the service remains healthy after defensive FGS stops.
        configure(1, 1, false)
        selectSound(TickSound.NONE)
        click()
        await { currentState().phase == Phase.COMPLETE }
        assertReleased()
    }

    @Test fun longIntervalReleasesWakeLockBetweenCuesAndCancelsAlarmOnPauseAndStop() {
        // Silent 2-minute interval releases wake lock immediately and arms AlarmManager.
        configure(120, 2, false)
        selectSound(TickSound.NONE)
        click()
        await { currentState().phase == Phase.PLAYING }
        val silentDump = shell("dumpsys activity service net.namekdev.moments/.TickService")
        assertTrue(silentDump, silentDump.contains("wakeLockHeld=false soundPoolLoaded=false engineRunning=true foreground=true"))
        assertTrue(silentDump, silentDump.contains("alarmScheduled=true"))

        pauseOrResume()
        await { currentState().phase == Phase.PAUSED }
        val pausedDump = shell("dumpsys activity service net.namekdev.moments/.TickService")
        assertTrue(pausedDump, pausedDump.contains("wakeLockHeld=false"))
        assertTrue(pausedDump, pausedDump.contains("alarmScheduled=false"))

        pauseOrResume()
        await { currentState().phase == Phase.PLAYING }
        val resumedDump = shell("dumpsys activity service net.namekdev.moments/.TickService")
        assertTrue(resumedDump, resumedDump.contains("wakeLockHeld=false"))
        assertTrue(resumedDump, resumedDump.contains("alarmScheduled=true"))

        click()
        await { currentState().phase == Phase.STOPPED }
        assertReleased()

        // Audible 2-minute interval holds wake lock while the cue plays, then releases it while keeping the alarm armed.
        configure(120, 2, false)
        selectSound(TickSound.CLOCK)
        click()
        await { currentState().phase == Phase.PLAYING }
        await {
            val dump = shell("dumpsys activity service net.namekdev.moments/.TickService")
            dump.contains("wakeLockHeld=false") && dump.contains("alarmScheduled=true")
        }
        click()
        await { currentState().phase == Phase.STOPPED }
        assertReleased()
    }

    @Test fun alarmManagerWakesLongSessionInScreenOffAndDozeMode() {
        instrumentation.runOnMainSync { service.setAlarmTimingForTest(thresholdMillis = 3_000L, leadMillis = 500L) }
        try {
            configure(6, 5, true)
            selectSound(TickSound.CLOCK)
            click()
            await { currentState().phase == Phase.PLAYING }
            await {
                val dump = shell("dumpsys activity service net.namekdev.moments/.TickService")
                dump.contains("wakeLockHeld=false") && dump.contains("alarmScheduled=true")
            }
            val before = currentState().completed
            shell("dumpsys battery unplug")
            shell("input keyevent KEYCODE_SLEEP")
            await { !context.getSystemService(PowerManager::class.java).isInteractive }
            shell("dumpsys deviceidle force-idle")
            await(timeoutMillis = 18_000L) { currentState().completed >= before + 2 }
            val activeDump = shell("dumpsys activity service net.namekdev.moments/.TickService")
            assertTrue(activeDump, activeDump.contains("foreground=true"))
            context.startService(Intent(context, TickService::class.java).setAction(TickService.ACTION_STOP))
            await { currentState().phase == Phase.STOPPED }
            assertReleased()
        } finally {
            instrumentation.runOnMainSync { service.setAlarmTimingForTest() }
            shell("dumpsys deviceidle unforce")
            shell("dumpsys battery reset")
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
    }

    @Test fun legacySoundRestoresAllThreeChoicesWithoutPreviewing() {
        val preferences = context.getSharedPreferences("tick_settings", Context.MODE_PRIVATE)
        preferences.edit().putString("sound", TickSound.GONG.id).remove("boundary_sound").remove("finish_sound").commit()
        scenario.recreate()
        assertEquals(TickSound.GONG, SettingsStore(context).load().sound)
        assertEquals(TickSound.GONG, SettingsStore(context).load().boundarySound)
        assertEquals(TickSound.GONG, SettingsStore(context).load().finishSound)
        for (id in listOf(R.id.sound, R.id.boundary_sound, R.id.finish_sound)) {
            assertEquals(TickSound.GONG.ordinal, activityValue { it.findViewById<SoundSpinner>(id).selectedItemPosition })
        }
        assertFalse(activityValue { it.preview.active })
        // Legacy boundary_sound without finish_sound restores both Start and Finish.
        preferences.edit().putString("boundary_sound", TickSound.BELL.id).remove("finish_sound").commit()
        scenario.recreate()
        assertEquals(TickSound.BELL, SettingsStore(context).load().boundarySound)
        assertEquals(TickSound.BELL, SettingsStore(context).load().finishSound)
        scenario.onActivity { it.findViewById<SoundSpinner>(R.id.boundary_sound).commitSelection(TickSound.NONE.ordinal) }
        assertEquals(TickSound.GONG, SettingsStore(context).load().sound)
        assertEquals(TickSound.NONE, SettingsStore(context).load().boundarySound)
        assertEquals(TickSound.BELL, SettingsStore(context).load().finishSound)
        scenario.recreate()
        assertEquals(TickSound.NONE.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.boundary_sound).selectedItemPosition })
        assertEquals(TickSound.BELL.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.finish_sound).selectedItemPosition })
        assertFalse(activityValue { it.preview.active })
        preferences.edit().putString("boundary_sound", "unknown-sound").putString("finish_sound", "unknown-sound").commit()
        assertEquals(TickSound.CLOCK, SettingsStore(context).load().boundarySound)
        assertEquals(TickSound.CLOCK, SettingsStore(context).load().finishSound)
    }

    @Test fun separateSoundsPreviewPersistAndLoadTogetherAcrossPauseAndReopening() {
        configure(2, 2, false)
        scenario.onActivity {
            it.findViewById<SoundSpinner>(R.id.boundary_sound).commitSelection(TickSound.CHIME.ordinal)
            it.findViewById<View>(R.id.boundary_sound_preview).performClick()
        }
        await { activityValue { it.preview.playing && it.preview.sound == TickSound.CHIME } }
        scenario.onActivity {
            it.findViewById<SoundSpinner>(R.id.sound).commitSelection(TickSound.TEMPLE_BLOCK.ordinal)
            it.findViewById<View>(R.id.sound_preview).performClick()
        }
        await { activityValue { it.preview.playing && it.preview.sound == TickSound.TEMPLE_BLOCK } }
        scenario.onActivity {
            it.findViewById<SoundSpinner>(R.id.finish_sound).commitSelection(TickSound.GONG.ordinal)
            it.findViewById<View>(R.id.finish_sound_preview).performClick()
        }
        await { activityValue { it.preview.playing && it.preview.sound == TickSound.GONG } }
        val saved = TickSettings(2, 2, sound = TickSound.TEMPLE_BLOCK, boundarySound = TickSound.CHIME, finishSound = TickSound.GONG)
        assertEquals(saved, SettingsStore(context).load())
        scenario.recreate()
        assertFalse(activityValue { it.preview.active })
        assertEquals(TickSound.CHIME.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.boundary_sound).selectedItemPosition })
        assertEquals(TickSound.TEMPLE_BLOCK.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.sound).selectedItemPosition })
        assertEquals(TickSound.GONG.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.finish_sound).selectedItemPosition })
        click()
        await { currentState().phase == Phase.PLAYING }
        assertEquals(saved, currentState().settings)
        val loaded = shell("dumpsys activity service net.namekdev.moments/.TickService")
        assertTrue(loaded, loaded.contains("loadedSounds=temple_block, chime, gong"))
        for (id in listOf(R.id.sound, R.id.boundary_sound, R.id.finish_sound)) {
            assertFalse(activityValue { it.findViewById<SoundSpinner>(id).isEnabled })
        }
        pauseOrResume()
        await { currentState().phase == Phase.PAUSED }
        scenario.recreate()
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await { activityValue { it.findViewById<Button>(R.id.pause_resume).isEnabled } }
        assertEquals(saved, currentState().settings)
        pauseOrResume()
        await { currentState().phase == Phase.COMPLETE }
        assertReleased()
        assertEquals(saved, SettingsStore(context).load())
    }

    @Test fun eitherSoundCanBeSilentWithoutDisablingTheOther() {
        for ((intervalSound, startSound, endSound) in listOf(
            Triple(TickSound.NONE, TickSound.GONG, TickSound.NONE),
            Triple(TickSound.GONG, TickSound.NONE, TickSound.NONE),
            Triple(TickSound.NONE, TickSound.NONE, TickSound.GONG),
        )) {
            configure(1, 2, false)
            scenario.onActivity {
                it.findViewById<SoundSpinner>(R.id.sound).commitSelection(intervalSound.ordinal)
                it.findViewById<SoundSpinner>(R.id.boundary_sound).commitSelection(startSound.ordinal)
                it.findViewById<SoundSpinner>(R.id.finish_sound).commitSelection(endSound.ordinal)
            }
            click()
            await { currentState().phase == Phase.PLAYING }
            val started = currentState().startedAtMillis!!
            assertTrue(shell("dumpsys activity service net.namekdev.moments/.TickService").contains("loadedSounds=gong"))
            await { currentState().phase == Phase.COMPLETE }
            val expected = when {
                endSound != TickSound.NONE -> 2_000
                intervalSound != TickSound.NONE -> 1_000
                else -> 0
            }
            assertTrue(SystemClock.elapsedRealtime() - started >= expected + TickSound.GONG.completionMillis)
            assertReleased()
        }
    }

    @Test fun everySoundLoadsPlaysAndFinishesWithoutLeaking() {
        configure(1, 1, false)
        for (sound in TickSound.entries.filter { it != TickSound.NONE }) {
            assertEquals(sound.id, context.resources.getResourceEntryName(sound.audioRes))
            selectSound(sound)
            await { SettingsStore(context).load().sound == sound }
            click()
            await { currentState().phase == Phase.PLAYING }
            assertEquals(sound, currentState().settings?.sound)
            assertFalse(activityValue { it.findViewById<SoundSpinner>(R.id.sound).isEnabled })
            val started = currentState().startedAtMillis!!
            await { currentState().phase == Phase.COMPLETE }
            assertTrue(SystemClock.elapsedRealtime() - started >= 1_000 + sound.completionMillis)
            assertEquals(1L, currentState().completed)
            assertTrue(activityValue { it.findViewById<SoundSpinner>(R.id.sound).isEnabled })
            assertReleased()
        }
    }

    @Test fun soundSelectionSurvivesRotationReopeningAndUnlimited() {
        for (sound in listOf(TickSound.ELECTRIC_CLOCK, TickSound.LOW_BELL, TickSound.TEMPLE_BLOCK, TickSound.TINGSHA)) {
            configure(10, 17, true)
            selectSound(sound)
            await { SettingsStore(context).load().sound == sound }
            scenario.recreate()
            assertEquals(sound.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.sound).selectedItemPosition })
            click()
            await { currentState().phase == Phase.PLAYING }
            scenario.recreate()
            await { activityValue { it.findViewById<Button>(R.id.stop).isShown } }
            assertEquals(sound, currentState().settings?.sound)
            scenario.close()
            scenario = ActivityScenario.launch(MainActivity::class.java)
            await { activityValue { it.findViewById<Button>(R.id.stop).isShown } }
            click()
            await { currentState().phase == Phase.STOPPED }
            assertEquals(TickSettings(10, 17, true, sound), SettingsStore(context).load())
            assertEquals(sound.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.sound).selectedItemPosition })
            assertFalse(activityValue { it.findViewById<EditText>(R.id.repeats).isEnabled })
            scenario.onActivity { it.findViewById<RadioGroup>(R.id.limit_mode).check(R.id.count_mode) }
            assertEquals("17", activityValue { it.findViewById<EditText>(R.id.repeats).text.toString() })
            assertTrue(activityValue { it.findViewById<EditText>(R.id.repeats).isEnabled })
        }
    }

    @Test fun noSoundCancelsLoadingAndPlayingPreviewsAndRestoresWithoutAudio() {
        scenario.onActivity {
            it.preview.play(TickSound.GONG)
            assertTrue(it.preview.active)
            it.preview.play(TickSound.NONE)
            assertFalse(it.preview.active)
        }
        scenario.onActivity { it.preview.play(TickSound.BOWL) }
        await { activityValue { it.preview.playing } }
        scenario.onActivity { it.preview.play(TickSound.NONE) }
        selectSound(TickSound.NONE)
        assertFalse(activityValue { it.preview.active })
        assertFalse(activityValue { it.preview.playing })
        scenario.recreate()
        assertEquals(TickSound.NONE, SettingsStore(context).load().sound)
        assertEquals(TickSound.NONE.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.sound).selectedItemPosition })
        assertFalse(activityValue { it.preview.active })
        assertReleased()
    }

    @Test fun silentCountAndTimeSessionsFlashRedThenGreenWithoutLoadingAudio() {
        selectSound(TickSound.NONE)
        for (mode in LimitMode.entries) {
            configure(2, 2, false)
            if (mode == LimitMode.TIME) configureTime(0, 3)
            click()
            await { currentState().phase == Phase.PLAYING }
            assertEquals(Color.BLACK, playbackBackground())
            assertIntervalRemaining(2)
            assertTrue(shell("dumpsys activity service net.namekdev.moments/.TickService")
                .contains("wakeLockHeld=true soundPoolLoaded=false engineRunning=true foreground=true"))
            await { displayedSeconds() == if (mode == LimitMode.COUNT) 3L else 2L }
            assertIntervalRemaining(1)
            await { playbackBackground() == context.getColor(R.color.interval_flash) }
            assertEquals(1L, currentState().completed)
            assertIntervalRemaining(if (mode == LimitMode.COUNT) 2 else 1)
            await { playbackBackground() == Color.BLACK }
            await { playbackBackground() == context.getColor(R.color.completion_flash) }
            assertEquals(0L, displayedSeconds())
            assertIntervalRemaining(0)
            await { currentState().phase == Phase.COMPLETE }
            assertTrue(activityValue { it.findViewById<View>(R.id.configuration_screen).isShown })
            assertReleased()
        }
    }

    @Test fun audibleIntervalsUpdateTheirFlashInTheSameCueCallback() {
        for (sound in listOf(TickSound.CLOCK, TickSound.BOWL)) {
            for (mode in LimitMode.entries) {
                configure(2, 2, false)
                if (mode == LimitMode.TIME) configureTime(0, 3)
                selectSound(sound)
                val flashes = mutableListOf<Int>()
                lateinit var root: View
                scenario.onActivity { root = it.findViewById(R.id.root) }
                val observer: (SessionState) -> Unit = { state ->
                    if (state.phase == Phase.PLAYING && state.lastIntervalAtMillis != null) {
                        flashes.add((root.background as ColorDrawable).color)
                    }
                }
                instrumentation.runOnMainSync { service.observe(observer) }
                try {
                    click()
                    await { currentState().phase == Phase.PLAYING }
                    await { currentState().phase == Phase.COMPLETE }
                    instrumentation.runOnMainSync {
                        assertEquals("${sound.id}, $mode", listOf(context.getColor(R.color.interval_flash),
                            context.getColor(R.color.completion_flash)), flashes)
                    }
                    assertReleased()
                } finally {
                    instrumentation.runOnMainSync { service.removeObserver(observer) }
                }
            }
        }
    }

    @Test fun silentUnlimitedPausesBothTimersAndReopensWithoutReplayingAFlash() {
        configure(2, 2, true)
        selectSound(TickSound.NONE)
        click()
        await { playbackBackground() == context.getColor(R.color.interval_flash) }
        pauseOrResume()
        await { currentState().phase == Phase.PAUSED }
        assertEquals(Color.BLACK, playbackBackground())
        val displayed = displayedSeconds()
        val interval = activityValue { it.findViewById<TextView>(R.id.interval_remaining).text.toString() }
        SystemClock.sleep(1_100)
        assertEquals(displayed, displayedSeconds())
        assertEquals(interval, activityValue { it.findViewById<TextView>(R.id.interval_remaining).text.toString() })
        assertTrue(shell("dumpsys activity service net.namekdev.moments/.TickService")
            .contains("wakeLockHeld=false soundPoolLoaded=false engineRunning=true foreground=true"))
        scenario.recreate()
        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await { activityValue { it.findViewById<Button>(R.id.pause_resume).isEnabled } }
        assertEquals(interval, activityValue { it.findViewById<TextView>(R.id.interval_remaining).text.toString() })
        assertEquals(Color.BLACK, playbackBackground())
        pauseOrResume()
        await { currentState().phase == Phase.PLAYING }
        assertEquals(Color.BLACK, playbackBackground())
        await { currentState().completed == 2L }
        assertEquals(Phase.PLAYING, currentState().phase)
        click()
        await { currentState().phase == Phase.STOPPED }
        assertReleased()
    }

    @Test fun dropdownPreviewsTheSoundAndCanReplayTheSameSelection() {
        assertFalse(activityValue { it.preview.active })
        val doneLabel = context.getString(R.string.done)
        val cancelLabel = context.getString(R.string.cancel)
        fun savedFor(id: Int): TickSound = SettingsStore(context).load().let {
            when (id) {
                R.id.sound -> it.sound
                R.id.finish_sound -> it.finishSound
                else -> it.boundarySound
            }
        }
        fun findPickerOption(label: String): AccessibilityNodeInfo {
            val listId = "${context.packageName}:id/picker_list"
            await {
                val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
                val list = root.findAccessibilityNodeInfosByViewId(listId).firstOrNull() ?: return@await false
                if (root.findAccessibilityNodeInfosByText(label).any { it.text?.toString() == label }) return@await true
                list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                false
            }
            return instrumentation.uiAutomation.rootInActiveWindow
                .findAccessibilityNodeInfosByText(label).first { it.text?.toString() == label }
        }
        for (id in listOf(R.id.sound, R.id.boundary_sound, R.id.finish_sound)) {
            for (sound in listOf(TickSound.TEMPLE_BLOCK, TickSound.TINGSHA)) {
                val previous = savedFor(id)
                repeat(2) { attempt ->
                    scenario.onActivity {
                        val target = if (attempt == 0) {
                            when (id) {
                                R.id.sound -> R.id.sound_fields
                                R.id.finish_sound -> R.id.finish_sound_fields
                                else -> R.id.boundary_sound_fields
                            }
                        } else id
                        it.findViewById<View>(target).performClick()
                    }
                    val label = context.getString(sound.labelRes)
                    val option = findPickerOption(label)
                    if (attempt == 1) assertTrue("Current sound should be marked selected", option.isSelected)
                    assertTrue(option.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    await { activityValue { it.preview.playing && it.preview.sound == sound } }
                    // Auditioning inside the modal must not overwrite the saved setting before Done.
                    assertEquals(if (attempt == 0) previous else sound, savedFor(id))
                    val actionLabel = if (attempt == 0) doneLabel else cancelLabel
                    val action = instrumentation.uiAutomation.rootInActiveWindow
                        .findAccessibilityNodeInfosByText(actionLabel).first { it.text?.toString() == actionLabel }
                    assertTrue(action.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    await { activityValue { !it.preview.active } }
                    assertEquals(sound, savedFor(id))
                    assertFalse(currentState().active)
                    assertReleased()
                }
            }
            // Previewing another sound and cancelling leaves the saved sound unchanged.
            val beforeCancel = savedFor(id)
            scenario.onActivity { it.findViewById<View>(id).performClick() }
            val otherLabel = context.getString(TickSound.GONG.labelRes)
            val otherOption = findPickerOption(otherLabel)
            assertTrue(otherOption.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await { activityValue { it.preview.playing && it.preview.sound == TickSound.GONG } }
            val cancelButton = instrumentation.uiAutomation.rootInActiveWindow
                .findAccessibilityNodeInfosByText(cancelLabel).first { it.text?.toString() == cancelLabel }
            assertTrue(cancelButton.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            await { activityValue { !it.preview.active } }
            assertEquals(beforeCancel, savedFor(id))
        }
    }

    @Test fun soundPickerSurvivesRotationWithPendingSelection() {
        val gongLabel = context.getString(TickSound.GONG.labelRes)
        val doneLabel = context.getString(R.string.done)
        val listId = "${context.packageName}:id/picker_list"
        scenario.onActivity { it.findViewById<View>(R.id.finish_sound).performClick() }
        await {
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: return@await false
            val list = root.findAccessibilityNodeInfosByViewId(listId).firstOrNull() ?: return@await false
            if (root.findAccessibilityNodeInfosByText(gongLabel).any { it.text?.toString() == gongLabel }) return@await true
            list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            false
        }
        val gongOption = instrumentation.uiAutomation.rootInActiveWindow
            .findAccessibilityNodeInfosByText(gongLabel).first { it.text?.toString() == gongLabel }
        assertTrue(gongOption.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await { activityValue { it.preview.playing && it.preview.sound == TickSound.GONG } }
        assertEquals(TickSound.CLOCK, SettingsStore(context).load().finishSound)

        scenario.recreate()
        await { activityValue { it.findViewById<SoundSpinner>(R.id.finish_sound).isPickerShowing } }
        assertFalse("Restoring the picker after rotation must not autoplay", activityValue { it.preview.active })
        assertEquals(TickSound.CLOCK, SettingsStore(context).load().finishSound)
        await {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            root?.findAccessibilityNodeInfosByViewId(listId)?.isNotEmpty() == true &&
                root.findAccessibilityNodeInfosByText(gongLabel).any { it.text?.toString() == gongLabel && it.isSelected }
        }
        val confirm = instrumentation.uiAutomation.rootInActiveWindow
            .findAccessibilityNodeInfosByText(doneLabel).first { it.text?.toString() == doneLabel }
        assertTrue(confirm.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        await { activityValue { !it.findViewById<SoundSpinner>(R.id.finish_sound).isPickerShowing } }
        assertEquals(TickSound.GONG, SettingsStore(context).load().finishSound)
        assertEquals(TickSound.GONG.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.finish_sound).selectedItemPosition })
    }

    @Test fun leftSoundIconsPreviewSelectedSoundWithoutOpeningPicker() {
        scenario.onActivity {
            it.findViewById<SoundSpinner>(R.id.boundary_sound).commitSelection(TickSound.CHIME.ordinal)
            it.findViewById<SoundSpinner>(R.id.sound).commitSelection(TickSound.KALIMBA.ordinal)
            it.findViewById<SoundSpinner>(R.id.finish_sound).commitSelection(TickSound.GONG.ordinal)
        }
        var firstPool: android.media.SoundPool? = null
        scenario.onActivity {
            assertTrue(it.findViewById<View>(R.id.boundary_sound_preview).performClick())
            assertTrue(it.preview.active)
            assertEquals(TickSound.CHIME, it.preview.sound)
            assertTrue(it.findViewById<View>(R.id.boundary_sound_preview).isSelected)
            assertFalse(it.findViewById<View>(R.id.sound_preview).isSelected)
            firstPool = it.preview.poolForTest
            assertNotNull(firstPool)
        }
        await { activityValue { it.preview.playing && it.preview.sound == TickSound.CHIME } }
        assertNull(instrumentation.uiAutomation.rootInActiveWindow
            ?.findAccessibilityNodeInfosByText(context.getString(R.string.sound_chime))
            ?.firstOrNull { it.isSelected })
        scenario.onActivity {
            assertTrue(it.findViewById<View>(R.id.sound_preview).performClick())
            assertEquals(TickSound.KALIMBA, it.preview.sound)
            assertFalse(it.findViewById<View>(R.id.boundary_sound_preview).isSelected)
            assertTrue(it.findViewById<View>(R.id.sound_preview).isSelected)
            assertSame("Preview should reuse a single SoundPool", firstPool, it.preview.poolForTest)
        }
        await { activityValue { it.preview.playing && it.preview.sound == TickSound.KALIMBA } }
        scenario.onActivity {
            assertTrue(it.findViewById<View>(R.id.finish_sound_preview).performClick())
            assertEquals(TickSound.GONG, it.preview.sound)
            assertTrue(it.findViewById<View>(R.id.finish_sound_preview).isSelected)
        }
        await { activityValue { it.preview.playing && it.preview.sound == TickSound.GONG } }
        // Tapping the playing preview button again stops the preview instead of restarting it.
        scenario.onActivity {
            assertTrue(it.findViewById<View>(R.id.finish_sound_preview).performClick())
            assertFalse(it.preview.active)
            assertFalse(it.findViewById<View>(R.id.finish_sound_preview).isSelected)
        }
        scenario.onActivity { it.findViewById<SoundSpinner>(R.id.sound).commitSelection(TickSound.NONE.ordinal) }
        scenario.onActivity {
            assertFalse(it.findViewById<View>(R.id.sound_preview).isEnabled)
            assertTrue(it.findViewById<View>(R.id.sound_preview).alpha < 0.5f)
            it.findViewById<View>(R.id.sound_preview).performClick()
            assertFalse(it.preview.active)
        }
        // Unlimited dims and disables the Finish row while retaining its saved selection.
        scenario.onActivity { it.findViewById<RadioGroup>(R.id.limit_mode).check(R.id.unlimited) }
        scenario.onActivity {
            assertFalse(it.findViewById<View>(R.id.finish_sound).isEnabled)
            assertFalse(it.findViewById<View>(R.id.finish_sound_preview).isEnabled)
            assertTrue(it.findViewById<View>(R.id.finish_sound_fields).alpha < 0.5f)
        }
    }

    @Test fun replacingALoadingPreviewAndStartingPlaybackReleaseTheOldPreview() {
        configure(1, 1, true)
        scenario.onActivity {
            it.findViewById<SoundSpinner>(R.id.sound).commitSelection(TickSound.GONG.ordinal)
            it.preview.play(TickSound.GONG)
            assertTrue(it.preview.active)
            assertFalse(it.preview.playing)
            it.findViewById<SoundSpinner>(R.id.sound).commitSelection(TickSound.BOWL.ordinal)
            it.preview.play(TickSound.BOWL)
            assertEquals(TickSound.BOWL, it.preview.sound)
        }
        await { activityValue { it.preview.playing } }
        scenario.onActivity {
            it.findViewById<SoundSpinner>(R.id.sound).commitSelection(TickSound.BELL.ordinal)
            it.preview.play(TickSound.BELL)
            assertFalse(it.preview.playing)
            it.findViewById<Button>(R.id.start_stop).performClick()
            assertFalse(it.preview.active)
            assertNull(it.preview.poolForTest)
        }
        await { currentState().phase == Phase.PLAYING }
        assertEquals(TickSound.BELL, currentState().settings?.sound)
        assertFalse(activityValue { it.preview.active })
        click()
        await { currentState().phase == Phase.STOPPED }
        assertReleased()
    }

    @Test fun rotationAndReopeningReleasePreviewWithoutAutoplaying() {
        selectSound(TickSound.GONG)
        scenario.onActivity { it.preview.play(TickSound.GONG) }
        await { activityValue { it.preview.playing } }
        val oldPreview = activityValue { it.preview }
        scenario.recreate()
        assertFalse(oldPreview.active)
        assertNull(oldPreview.poolForTest)
        assertFalse(activityValue { it.preview.active })
        assertEquals(TickSound.GONG.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.sound).selectedItemPosition })
        selectSound(TickSound.BOWL)
        scenario.onActivity { it.preview.play(TickSound.BOWL) }
        await { activityValue { it.preview.playing } }
        val closingPreview = activityValue { it.preview }
        scenario.close()
        assertFalse(closingPreview.active)
        assertNull(closingPreview.poolForTest)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        instrumentation.waitForIdleSync()
        assertFalse(activityValue { it.preview.active })
        assertEquals(TickSound.BOWL.ordinal, activityValue { it.findViewById<SoundSpinner>(R.id.sound).selectedItemPosition })
        assertFalse(currentState().active)
    }

    @Test fun finalGongRingsBeforeCompletionAndReleasesResourcesAfterwards() {
        configure(1, 2, false)
        selectSound(TickSound.GONG)
        click()
        await { currentState().phase == Phase.PLAYING }
        val started = currentState().startedAtMillis!!
        await { currentState().completed == 2L }
        assertEquals(Phase.PLAYING, currentState().phase)
        assertTrue(shell("dumpsys activity service net.namekdev.moments/.TickService").contains("wakeLockHeld=true"))
        await { currentState().phase == Phase.COMPLETE }
        assertTrue(SystemClock.elapsedRealtime() - started >= 2_000 + TickSound.GONG.completionMillis)
        assertReleased()
    }

    @Test fun pauseFreezesBothFiniteLimitsAndResumeCompletesTheRemainingTime() {
        for (mode in LimitMode.entries) {
            configure(2, 2, false)
            if (mode == LimitMode.TIME) configureTime(0, 3)
            click()
            await { currentState().phase == Phase.PLAYING }
            await { currentState().elapsedMillis(SystemClock.elapsedRealtime()) >= 500 }
            pauseOrResume()
            await { currentState().phase == Phase.PAUSED }
            val paused = currentState()
            val displayed = displayedSeconds()
            assertFalse(activityValue { it.findViewById<TextView>(R.id.interval).isEnabled })
            assertEquals("Resume", activityValue { it.findViewById<Button>(R.id.pause_resume).text.toString() })
            assertTrue(shell("dumpsys activity service net.namekdev.moments/.TickService")
                .contains("wakeLockHeld=false soundPoolLoaded=true engineRunning=true foreground=true"))
            SystemClock.sleep(1_200)
            assertEquals(paused, currentState())
            assertEquals(displayed, displayedSeconds())
            assertTimerMatchesSession()
            val resumedAt = SystemClock.elapsedRealtime()
            pauseOrResume()
            await { currentState().phase == Phase.PLAYING }
            assertTrue(shell("dumpsys activity service net.namekdev.moments/.TickService").contains("wakeLockHeld=true"))
            await { currentState().phase == Phase.COMPLETE }
            val remaining = paused.settings!!.durationSeconds!! * 1_000 - paused.elapsedMillis(resumedAt)
            assertTrue(SystemClock.elapsedRealtime() - resumedAt >= remaining + TickSound.CLOCK.completionMillis)
            assertEquals(if (mode == LimitMode.COUNT) 2L else 1L, currentState().completed)
            assertReleased()
        }
    }

    @Test fun pausedUnlimitedSessionSurvivesRotationReopeningAndScreenLock() {
        configure(1, 3, true)
        click()
        await { currentState().completed >= 1 }
        pauseOrResume()
        await { currentState().phase == Phase.PAUSED }
        val paused = currentState()
        val displayed = displayedSeconds()
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        await { activityValue { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE } }
        scenario.recreate()
        await { activityValue { it.findViewById<Button>(R.id.pause_resume).isEnabled } }
        assertEquals("Resume", activityValue { it.findViewById<Button>(R.id.pause_resume).text.toString() })
        scenario.close()
        shell("input keyevent KEYCODE_SLEEP")
        SystemClock.sleep(1_500)
        assertEquals(paused, currentState())
        assertTrue(shell("dumpsys activity service net.namekdev.moments/.TickService").contains("wakeLockHeld=false"))
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await { activityValue { it.findViewById<Button>(R.id.pause_resume).isEnabled } }
        assertEquals(displayed, displayedSeconds())
        assertTimerMatchesSession()
        requestStop()
        chooseDialog("Keep paused")
        assertEquals(paused, currentState())
        pauseOrResume()
        await { currentState().completed > paused.completed }
        assertTimerMatchesSession()
        pauseOrResume()
        await { currentState().phase == Phase.PAUSED }
        requestStop()
        scenario.recreate()
        await { dialogButton("Keep paused") != null }
        chooseDialog("Stop")
        await { currentState().phase == Phase.STOPPED }
        assertTrue(activityValue { it.findViewById<View>(R.id.configuration_screen).isShown })
        assertReleased()
    }

    @Test fun notificationPauseResumeAreImmediateAndDuplicateCommandsDoNotRestart() {
        configure(10, 2, true)
        click()
        await { currentState().phase == Phase.PLAYING }
        val manager = context.getSystemService(NotificationManager::class.java)
        // Pause must appear as soon as the sample loads, before the first interval ends.
        await {
            manager.activeNotifications.singleOrNull()?.notification?.actions?.any { it.title == "Pause" } == true
        }
        val pause = manager.activeNotifications.single().notification.actions.single { it.title == "Pause" }.actionIntent
        pause.send()
        await { currentState().phase == Phase.PAUSED }
        val paused = currentState()
        pause.send()
        instrumentation.runOnMainSync { service.onStartCommand(startIntent(1, 99, true), 0, 0) }
        assertEquals(paused, currentState())
        await {
            manager.activeNotifications.singleOrNull()?.notification?.actions?.any { it.title == "Resume" } == true
        }
        val notification = manager.activeNotifications.single().notification
        assertEquals("Moments is paused", notification.extras.getString(android.app.Notification.EXTRA_TITLE))
        val resume = notification.actions.single { it.title == "Resume" }.actionIntent
        resume.send()
        await { currentState().phase == Phase.PLAYING }
        val resumedBase = currentState().startedAtMillis
        resume.send()
        assertEquals(resumedBase, currentState().startedAtMillis)
        assertEquals(paused.completed, currentState().completed)
        pause.send()
        await { currentState().phase == Phase.PAUSED }
        notification.actions.single { it.title == "Stop" }.actionIntent.send()
        await { currentState().phase == Phase.STOPPED }
        resume.send()
        pause.send()
        SystemClock.sleep(200)
        assertEquals(Phase.STOPPED, currentState().phase)
        assertReleased()
        click()
        await { currentState().phase == Phase.PLAYING }
        assertEquals(0L, currentState().completed)
        assertNull(currentState().pausedAtMillis)
    }

    @Test fun pausingTheFinalGongWaitsForResumeBeforeCompleting() {
        configure(1, 1, false)
        selectSound(TickSound.GONG)
        click()
        await { currentState().completed == 1L }
        pauseOrResume()
        await { currentState().phase == Phase.PAUSED }
        val pausedAt = currentState().pausedAtMillis!!
        assertEquals(0L, displayedSeconds())
        SystemClock.sleep(TickSound.GONG.completionMillis + 100)
        assertEquals(Phase.PAUSED, currentState().phase)
        assertEquals(0L, displayedSeconds())
        val resumedAt = SystemClock.elapsedRealtime()
        pauseOrResume()
        await { currentState().phase == Phase.PLAYING }
        await { currentState().phase == Phase.COMPLETE }
        assertTrue(SystemClock.elapsedRealtime() - currentState().startedAtMillis!! >= 1_000 + TickSound.GONG.completionMillis)
        assertTrue(resumedAt - pausedAt >= TickSound.GONG.completionMillis)
        assertEquals(1L, currentState().completed)
        assertReleased()
    }

    @Test fun rapidPauseResumeCommandsThenStopCannotLeavePendingPlayback() {
        configure(1, 20, true)
        click()
        await { currentState().phase == Phase.PLAYING }
        instrumentation.runOnMainSync {
            repeat(20) {
                service.onStartCommand(Intent().setAction(TickService.ACTION_PAUSE), 0, 0)
                service.onStartCommand(Intent().setAction(TickService.ACTION_RESUME), 0, 0)
            }
            service.onStartCommand(Intent().setAction(TickService.ACTION_PAUSE), 0, 0)
            service.onStartCommand(Intent().setAction(TickService.ACTION_STOP), 0, 0)
            service.onStartCommand(Intent().setAction(TickService.ACTION_RESUME), 0, 0)
        }
        val completed = currentState().completed
        SystemClock.sleep(1_100)
        assertEquals(Phase.STOPPED, currentState().phase)
        assertEquals(completed, currentState().completed)
        assertReleased()
    }

    @Test fun keepScreenOnAppliesOnlyDuringActivePlaybackAndPersistsAcrossSessions() {
        assertFalse(SettingsStore(context).keepScreenOn)
        assertTrue(SettingsStore(context).screenFlash)
        assertFalse(activityValue { it.findViewById<View>(R.id.keep_screen_on).isShown })
        assertFalse(activityValue { it.findViewById<View>(R.id.screen_flash).isShown })
        assertFalse(hasKeepScreenOnFlag())

        configure(10, 2, true)
        selectSound(TickSound.NONE)
        click()
        await { currentState().phase == Phase.PLAYING }
        assertFalse(hasKeepScreenOnFlag())
        scenario.onActivity { activity ->
            val minTouch = 48 * activity.resources.displayMetrics.density
            for (id in listOf(R.id.keep_screen_on, R.id.screen_flash)) {
                val toggle = activity.findViewById<CheckBox>(id)
                val visible = android.graphics.Rect()
                assertTrue("Playback toggle $id is hidden", toggle.getGlobalVisibleRect(visible))
                assertEquals("Playback toggle $id is clipped horizontally", toggle.width, visible.width())
                assertEquals("Playback toggle $id is clipped vertically", toggle.height, visible.height())
                assertTrue("Playback toggle $id touch target too small", toggle.height >= minTouch)
            }
            assertFalse(activity.findViewById<CheckBox>(R.id.keep_screen_on).isChecked)
            assertTrue(activity.findViewById<CheckBox>(R.id.screen_flash).isChecked)
            activity.findViewById<CheckBox>(R.id.keep_screen_on).performClick()
        }
        assertTrue(SettingsStore(context).keepScreenOn)
        assertTrue(hasKeepScreenOnFlag())

        pauseOrResume()
        await { currentState().phase == Phase.PAUSED }
        assertFalse("FLAG_KEEP_SCREEN_ON must clear while paused", hasKeepScreenOnFlag())
        assertTrue(activityValue { it.findViewById<CheckBox>(R.id.keep_screen_on).isChecked })

        pauseOrResume()
        await { currentState().phase == Phase.PLAYING }
        assertTrue("FLAG_KEEP_SCREEN_ON must return on resume", hasKeepScreenOnFlag())

        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        await { activityValue { it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE } }
        scenario.recreate()
        await { activityValue { it.findViewById<Button>(R.id.stop).isShown } }
        assertTrue(activityValue { it.findViewById<CheckBox>(R.id.keep_screen_on).isChecked })
        assertTrue(hasKeepScreenOnFlag())
        scenario.onActivity { activity ->
            for (id in listOf(R.id.keep_screen_on, R.id.screen_flash)) {
                val toggle = activity.findViewById<View>(id)
                val visible = android.graphics.Rect()
                assertTrue("Landscape playback toggle $id is hidden", toggle.getGlobalVisibleRect(visible))
                assertEquals("Landscape playback toggle $id is clipped horizontally", toggle.width, visible.width())
                assertEquals("Landscape playback toggle $id is clipped vertically", toggle.height, visible.height())
            }
        }

        click()
        await { currentState().phase == Phase.STOPPED }
        assertFalse("FLAG_KEEP_SCREEN_ON must clear on settings", hasKeepScreenOnFlag())
        assertFalse(activityValue { it.findViewById<View>(R.id.keep_screen_on).isShown })
        assertTrue(SettingsStore(context).keepScreenOn)

        scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        await { activityValue { it.findViewById<Button>(R.id.start_stop).isEnabled } }
        assertFalse(hasKeepScreenOnFlag())
        click()
        await { currentState().phase == Phase.PLAYING }
        assertTrue(activityValue { it.findViewById<CheckBox>(R.id.keep_screen_on).isChecked })
        assertTrue(hasKeepScreenOnFlag())

        scenario.onActivity { it.findViewById<CheckBox>(R.id.keep_screen_on).performClick() }
        assertFalse(SettingsStore(context).keepScreenOn)
        assertFalse(hasKeepScreenOnFlag())
        click()
        await { currentState().phase == Phase.STOPPED }
        assertReleased()
    }

    @Test fun disablingScreenFlashSuppressesIntervalAndCompletionFlashesAndPersists() {
        selectSound(TickSound.NONE)
        for (mode in LimitMode.entries) {
            configure(2, 2, false)
            if (mode == LimitMode.TIME) configureTime(0, 3)
            val observedColors = mutableListOf<Int>()
            lateinit var root: View
            scenario.onActivity { root = it.findViewById(R.id.root) }
            val observer: (SessionState) -> Unit = { state ->
                if (state.phase == Phase.PLAYING && state.lastIntervalAtMillis != null) {
                    observedColors.add((root.background as ColorDrawable).color)
                }
            }
            instrumentation.runOnMainSync { service.observe(observer) }
            try {
                click()
                await { currentState().phase == Phase.PLAYING }
                if (mode == LimitMode.COUNT) {
                    scenario.onActivity { it.findViewById<CheckBox>(R.id.screen_flash).performClick() }
                    assertFalse(SettingsStore(context).screenFlash)
                } else {
                    assertFalse("Screen flash off choice must persist across sessions",
                        activityValue { it.findViewById<CheckBox>(R.id.screen_flash).isChecked })
                }
                await { currentState().phase == Phase.COMPLETE }
                instrumentation.runOnMainSync {
                    assertEquals("Expected two cues in $mode", 2, observedColors.size)
                    assertTrue("Flashes must stay pure black in $mode: $observedColors",
                        observedColors.all { it == Color.BLACK })
                }
                assertReleased()
            } finally {
                instrumentation.runOnMainSync { service.removeObserver(observer) }
            }
            if (mode == LimitMode.COUNT) {
                scenario.close()
                scenario = ActivityScenario.launch(MainActivity::class.java)
                await { activityValue { it.findViewById<Button>(R.id.start_stop).isEnabled } }
            }
        }

        // Re-enabling flashes mid-session restores visual cues on subsequent intervals.
        configure(1, 2, true)
        click()
        await { currentState().phase == Phase.PLAYING }
        scenario.onActivity { it.findViewById<CheckBox>(R.id.screen_flash).performClick() }
        assertTrue(SettingsStore(context).screenFlash)
        await { playbackBackground() == context.getColor(R.color.interval_flash) }
        click()
        await { currentState().phase == Phase.STOPPED }
        assertReleased()
    }

    @Test fun midFlashDisableClearsImmediatelyAndCompletionClearsKeepScreenOn() {
        SettingsStore(context).keepScreenOn = true
        SettingsStore(context).screenFlash = true
        configure(1, 2, false)
        selectSound(TickSound.NONE)
        click()
        await { currentState().phase == Phase.PLAYING }
        assertTrue(hasKeepScreenOnFlag())
        await { playbackBackground() == context.getColor(R.color.interval_flash) }
        scenario.onActivity { activity ->
            val flash = activity.findViewById<CheckBox>(R.id.screen_flash)
            flash.performClick()
            assertEquals(Color.BLACK, (activity.findViewById<View>(R.id.root).background as ColorDrawable).color)
            // Re-enabling immediately must not replay the already-suppressed interval flash.
            flash.performClick()
            assertEquals(Color.BLACK, (activity.findViewById<View>(R.id.root).background as ColorDrawable).color)
        }
        await { currentState().phase == Phase.COMPLETE }
        assertFalse("FLAG_KEEP_SCREEN_ON must clear after natural completion", hasKeepScreenOnFlag())
        assertReleased()
    }

    private fun selectSound(sound: TickSound) = scenario.onActivity { activity ->
        for (id in listOf(R.id.sound, R.id.boundary_sound, R.id.finish_sound)) {
            activity.findViewById<SoundSpinner>(id).commitSelection(sound.ordinal)
        }
    }

    private fun configure(seconds: Int, count: Int, unlimited: Boolean) {
        scenario.onActivity {
            it.setIntervalSeconds(seconds)
            it.findViewById<EditText>(R.id.repeats).setText(count.toString())
            it.findViewById<RadioGroup>(R.id.limit_mode).check(if (unlimited) R.id.unlimited else R.id.count_mode)
        }
    }

    private fun configureTime(minutes: Int, seconds: Int) = scenario.onActivity {
        it.findViewById<RadioGroup>(R.id.limit_mode).check(R.id.time_mode)
        it.findViewById<EditText>(R.id.time_minutes).setText(minutes.toString())
        it.findViewById<EditText>(R.id.time_seconds).setText(seconds.toString())
    }

    private fun displayedSeconds(): Long = activityValue {
        it.findViewById<TextView>(R.id.elapsed).text.split(':').fold(0L) { total, part -> total * 60 + part.toLong() }
    }

    private fun playbackBackground() = activityValue { (it.findViewById<View>(R.id.root).background as ColorDrawable).color }

    private fun hasKeepScreenOnFlag() = activityValue {
        (it.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
    }

    private fun assertIntervalRemaining(seconds: Long) {
        assertEquals(context.getString(R.string.interval_remaining, formatTimer(seconds)),
            activityValue { it.findViewById<TextView>(R.id.interval_remaining).text.toString() })
    }

    private fun assertTimerMatchesSession() {
        val state = currentState()
        val elapsedSeconds = state.elapsedMillis(SystemClock.elapsedRealtime()) / 1_000
        val duration = state.settings!!.durationSeconds
        val expected = duration?.let { (it - elapsedSeconds).coerceAtLeast(0) } ?: elapsedSeconds
        assertTrue("Timer does not match service start time", kotlin.math.abs(displayedSeconds() - expected) <= 1)
    }

    private fun startIntent(seconds: Int, count: Int, unlimited: Boolean) =
        Intent(context, TickService::class.java).setAction(TickService.ACTION_START)
            .putExtra(TickService.EXTRA_INTERVAL, seconds)
            .putExtra(TickService.EXTRA_REPEATS, count)
            .putExtra(TickService.EXTRA_UNLIMITED, unlimited)

    private fun click() {
        if (activityValue { it.findViewById<View>(R.id.playback_screen).isShown }) {
            requestStop()
            chooseDialog("Stop")
        } else {
            scenario.onActivity { it.findViewById<Button>(R.id.start_stop).performClick() }
        }
    }

    private fun requestStop() = scenario.onActivity { it.findViewById<Button>(R.id.stop).performClick() }

    private fun pauseOrResume() = scenario.onActivity { it.findViewById<Button>(R.id.pause_resume).performClick() }

    private fun dialogButton(text: String): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        val title = context.getString(R.string.confirm_stop_title)
        if (root.findAccessibilityNodeInfosByText(title).none { it.text?.toString() == title }) return null
        return root.findAccessibilityNodeInfosByText(text)
            .firstOrNull { it.className == "android.widget.Button" && it.text?.toString().equals(text, ignoreCase = true) }
    }

    private fun chooseDialog(text: String) {
        await { dialogButton(text) != null }
        assertTrue(dialogButton(text)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }

    private fun currentState(): SessionState {
        var state = SessionState()
        instrumentation.runOnMainSync { state = service.state }
        return state
    }

    private fun <T> activityValue(block: (MainActivity) -> T): T {
        var value: T? = null
        scenario.onActivity { value = block(it) }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun await(timeoutMillis: Long = 10_000L, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (!condition()) {
            if (SystemClock.elapsedRealtime() >= deadline) fail("Timed out waiting for app state")
            SystemClock.sleep(30)
        }
    }

    private fun assertReleased() {
        val dump = shell("dumpsys activity service net.namekdev.moments/.TickService")
        assertTrue(dump, dump.contains("wakeLockHeld=false soundPoolLoaded=false engineRunning=false foreground=false"))
        assertTrue(dump, dump.contains("alarmScheduled=false"))
        assertTrue(context.getSystemService(NotificationManager::class.java).activeNotifications.isEmpty())
    }

    private fun shell(command: String): String = instrumentation.uiAutomation.executeShellCommand(command).use {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
    }
}
