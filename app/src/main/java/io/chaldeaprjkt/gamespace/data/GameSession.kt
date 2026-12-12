/*
 * Copyright (C) 2021 Chaldeaprjkt
 *               2022-2026 crDroid Android Project
 * Copyright (C) 2023 risingOS Android Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.chaldeaprjkt.gamespace.data

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.os.UserHandle
import android.view.Display
import com.google.gson.Gson
import javax.inject.Inject
import kotlin.math.roundToInt

class GameSession @Inject constructor(
    private val context: Context,
    private val appSettings: AppSettings,
    private val systemSettings: SystemSettings,
    private val gson: Gson,
) {

    private val db by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }
    private val audioManager by lazy { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    private val displayManager by lazy { context.getSystemService(DisplayManager::class.java) }

    private var state
        get() = db.getString(KEY_SAVED_SESSION, "")
            .takeIf { !it.isNullOrEmpty() }
            ?.let {
                try {
                    gson.fromJson(it, SessionState::class.java)
                } catch (e: RuntimeException) {
                    null
                }
            }
        set(value) = db.edit()
            .putString(KEY_SAVED_SESSION, value?.let {
                try {
                    gson.toJson(value)
                } catch (e: RuntimeException) {
                    ""
                }
            } ?: "")
            .apply()

    val refreshRates: List<Int>
        get() = refreshModes().keys.sorted().takeIf { it.size > 1 } ?: emptyList()

    val refreshRate
        get() = state?.refreshRate ?: 0

    fun register(sessionName: String) {
        releaseRefreshRate()
        if (state?.packageName != sessionName) unregister()

        state = SessionState(
            packageName = sessionName,
            autoBrightness = systemSettings.autoBrightness,
            headsup = systemSettings.headsup,
            threeScreenshot = systemSettings.threeScreenshot,
            ringerMode = audioManager.ringerModeInternal,
            doubleTapToSleep =
                if (appSettings.noDoubleTapToSleep) systemSettings.doubleTapToSleep else null,
            refreshRate = chosenRefreshRate(sessionName),
        )
        if (appSettings.noAutoBrightness) {
            systemSettings.autoBrightness = false
        }
        if (appSettings.danmakuNotification) {
            systemSettings.headsup = false
        }
        if (appSettings.noThreeScreenshot) {
            systemSettings.threeScreenshot = 0
        }
        if (appSettings.noDoubleTapToSleep) {
            systemSettings.doubleTapToSleep = false
        }
        if (appSettings.ringerMode != 3) {
            audioManager.ringerModeInternal = appSettings.ringerMode
        }
        if (appSettings.stayAwake) {
            systemSettings.stayAwake = true
        }
        holdRefreshRate()
    }

    fun unregister() {
        releaseRefreshRate()
        val orig = state?.copy() ?: return
        if (appSettings.noAutoBrightness) {
            orig.autoBrightness?.let { systemSettings.autoBrightness = it }
        }
        if (appSettings.danmakuNotification) {
            orig.headsup?.let { systemSettings.headsup = it }
        }
        if (appSettings.noThreeScreenshot) {
            systemSettings.threeScreenshot = orig.threeScreenshot
        }
        orig.doubleTapToSleep?.let { systemSettings.doubleTapToSleep = it }
        if (appSettings.ringerMode != 3) {
            audioManager.ringerModeInternal = orig.ringerMode
        }
        systemSettings.stayAwake = false
        state = null
    }

    fun finalize() {
        unregister()
    }

    fun setRefreshRate(rate: Int) {
        val current = state ?: return
        appSettings.setRefreshRate(current.packageName, rate)
        state = current.copy(refreshRate = if (rate in refreshRates) rate else 0)
        holdRefreshRate()
    }

    fun pauseRefreshRate() = releaseRefreshRate()

    fun resumeRefreshRate() {
        if (ActivityManager.getCurrentUser() == UserHandle.myUserId()) holdRefreshRate()
    }

    private fun refreshModes(): Map<Int, Float> {
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: return emptyMap()
        val current = display.mode
        return display.supportedModes
            .filter {
                it.physicalWidth == current.physicalWidth &&
                    it.physicalHeight == current.physicalHeight
            }
            .groupBy({ it.refreshRate.roundToInt() }, { it.refreshRate })
            .mapValues { it.value.max() }
    }

    private fun chosenRefreshRate(packageName: String): Int {
        val own = appSettings.getRefreshRate(packageName)
        val rate = if (own >= 0) own else systemSettings.gameRefreshDefault
        return if (rate in refreshRates) rate else 0
    }

    private fun holdRefreshRate() {
        val current = state ?: return
        val value = refreshModes()[current.refreshRate]
        if (current.refreshRate <= 0 || value == null) {
            releaseRefreshRate()
            return
        }
        val held = current.heldRefreshRate > 0f
        val next = current.copy(
            heldRefreshRate = value,
            peakRefreshRate = if (held) current.peakRefreshRate else systemSettings.peakRefreshRate,
            minRefreshRate = if (held) current.minRefreshRate else systemSettings.minRefreshRate,
        )
        val saved = try {
            gson.toJson(next)
        } catch (e: RuntimeException) {
            return
        }
        if (!db.edit().putString(KEY_SAVED_SESSION, saved).commit()) {
            state = current
            return
        }
        systemSettings.gameRefreshActive = current.refreshRate
        systemSettings.minRefreshRate = value.toString()
        systemSettings.peakRefreshRate = value.toString()
    }

    private fun releaseRefreshRate() {
        val current = state
        val held = current?.heldRefreshRate ?: 0f
        if (current != null && held > 0f) {
            if (systemSettings.minRefreshRate?.toFloatOrNull() == held) {
                systemSettings.minRefreshRate = current.minRefreshRate
            }
            if (systemSettings.peakRefreshRate?.toFloatOrNull() == held) {
                systemSettings.peakRefreshRate = current.peakRefreshRate
            }
            state = current.copy(
                heldRefreshRate = 0f,
                peakRefreshRate = null,
                minRefreshRate = null,
            )
        }
        if (systemSettings.gameRefreshActive != 0) {
            systemSettings.gameRefreshActive = 0
        }
    }

    companion object {
        const val PREFS_NAME = "persisted_session"
        const val KEY_SAVED_SESSION = "session"
    }
}
