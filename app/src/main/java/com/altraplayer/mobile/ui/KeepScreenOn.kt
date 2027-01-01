package com.altraplayer.mobile.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.altraplayer.mobile.appContainer
import com.altraplayer.mobile.data.KEEP_SCREEN_ALWAYS
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The "Keep screen on while charging" setting: holds the window's keep-screen-on flag while the
 * device is plugged in, until the chosen time has passed since the last touch. After that
 * Android's own timeout applies again, so this can lengthen that timeout but never shorten it.
 */
class KeepScreenOn(private val activity: ComponentActivity) : DefaultLifecycleObserver {

    private val handler = Handler(Looper.getMainLooper())
    private val expire = Runnable { setFlag(false) }
    private var minutes = 0
    private var pluggedIn = false

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onBattery(intent)
    }

    init {
        activity.lifecycle.addObserver(this)
        activity.lifecycleScope.launch {
            activity.appContainer.settingsRepository.settings
                .map { it.keepScreenOnMinutes }
                .distinctUntilChanged()
                .collect {
                    minutes = it
                    restart()
                }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        // Sticky: registering also delivers the current state.
        activity.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        restart()
    }

    override fun onStop(owner: LifecycleOwner) {
        activity.unregisterReceiver(batteryReceiver)
        handler.removeCallbacks(expire)
    }

    fun onUserInteraction() = restart()

    private fun onBattery(intent: Intent) {
        val now = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        // Sent on every charge-level change too; those mustn't restart the clock.
        if (now == pluggedIn) return
        pluggedIn = now
        restart()
    }

    private fun restart() {
        handler.removeCallbacks(expire)
        val on = pluggedIn && minutes != 0
        setFlag(on)
        if (on && minutes != KEEP_SCREEN_ALWAYS) handler.postDelayed(expire, minutes * 60_000L)
    }

    private fun setFlag(on: Boolean) {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (on) activity.window.addFlags(flag) else activity.window.clearFlags(flag)
    }
}
