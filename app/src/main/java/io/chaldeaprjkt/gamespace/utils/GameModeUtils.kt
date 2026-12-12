/*
 * Copyright (C) 2021 Chaldeaprjkt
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
package io.chaldeaprjkt.gamespace.utils

import android.app.GameManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.IDeviceIdleController
import android.os.RemoteException
import android.os.ServiceManager
import android.os.UserHandle
import android.provider.DeviceConfig
import android.provider.Settings
import android.util.Log
import android.view.Display
import io.chaldeaprjkt.gamespace.R
import io.chaldeaprjkt.gamespace.data.GameConfig
import io.chaldeaprjkt.gamespace.data.GameConfig.Companion.asConfig
import io.chaldeaprjkt.gamespace.data.GameProfile
import io.chaldeaprjkt.gamespace.data.SystemSettings
import io.chaldeaprjkt.gamespace.data.UserGame
import javax.inject.Inject
import kotlin.math.roundToInt

class GameModeUtils @Inject constructor(private val context: Context) {

    private var manager: GameManager? = null
    var activeGame: UserGame? = null

    fun bind(manager: GameManager) {
        this.manager = manager
    }

    fun unbind() {
        manager = null
    }

    fun ensureIntervention(packageName: String) {
        try {
            val config = GameConfig.ModeBuilder.build(ecoFrameRate()).asConfig()
            val current =
                DeviceConfig.getProperty(DeviceConfig.NAMESPACE_GAME_OVERLAY, packageName)
            if (current.isNullOrEmpty() || (current != config && isOwnIntervention(current))) {
                DeviceConfig.setProperty(
                    DeviceConfig.NAMESPACE_GAME_OVERLAY, packageName, config, false
                )
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to set the intervention of $packageName", e)
        }
    }

    fun clearIntervention(packageName: String) {
        try {
            val current =
                DeviceConfig.getProperty(DeviceConfig.NAMESPACE_GAME_OVERLAY, packageName)
            if (current != null && isOwnIntervention(current)) {
                DeviceConfig.deleteProperty(DeviceConfig.NAMESPACE_GAME_OVERLAY, packageName)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to clear the intervention of $packageName", e)
        }
    }

    private fun isOwnIntervention(config: String) =
        config == GameConfig.ModeBuilder.build().asConfig() ||
            config == GameConfig.ModeBuilder.build(ECO_FRAME_RATE).asConfig()

    private fun ecoFrameRate(): Int {
        val top = context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
            ?.supportedModes
            ?.maxOfOrNull { it.refreshRate }
            ?: return 0
        return if (top.roundToInt() > ECO_FRAME_RATE) ECO_FRAME_RATE else 0
    }

    val isOverdriveSupported
        get() = Settings.Global.getInt(context.contentResolver, KEY_OVERDRIVE_SUPPORTED, 0) == 1

    val defaultProfile: GameProfile
        get() {
            val id = Settings.System.getIntForUser(
                context.contentResolver, KEY_PROFILE_DEFAULT, GameProfile.Balance.id,
                UserHandle.USER_CURRENT
            )
            return supported(GameProfile.values().firstOrNull { it.id == id } ?: GameProfile.Balance)
        }

    private var overdriveGames: Set<String>
        get() = Settings.System.getStringForUser(
            context.contentResolver, KEY_OVERDRIVE_LIST, UserHandle.USER_CURRENT
        ).orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        set(games) {
            Settings.System.putStringForUser(
                context.contentResolver, KEY_OVERDRIVE_LIST, games.joinToString(";"),
                UserHandle.USER_CURRENT
            )
        }

    private fun supported(profile: GameProfile) =
        if (profile == GameProfile.Overdrive && !isOverdriveSupported) GameProfile.Rise else profile

    fun ownProfileOf(game: UserGame?): GameProfile? = when (game?.mode) {
        GameManager.GAME_MODE_BATTERY -> GameProfile.Eco
        GameManager.GAME_MODE_STANDARD -> GameProfile.Balance
        GameManager.GAME_MODE_PERFORMANCE -> supported(
            if (game.packageName in overdriveGames) GameProfile.Overdrive else GameProfile.Rise
        )
        else -> null
    }

    fun profileOf(game: UserGame?) = ownProfileOf(game) ?: defaultProfile

    fun applyProfile(packageName: String, game: UserGame?) {
        ensureIntervention(packageName)
        setGameMode(packageName, profileOf(game).gameMode)
    }

    private fun setGameMode(packageName: String, mode: Int) {
        try {
            (manager ?: context.getSystemService(GameManager::class.java))
                ?.setGameMode(packageName, mode)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to set the game mode of $packageName", e)
        }
    }

    fun setProfileFor(
        packageName: String,
        systemSettings: SystemSettings,
        profile: GameProfile?
    ): UserGame {
        val overdrive = overdriveGames
        if (profile == GameProfile.Overdrive && packageName !in overdrive) {
            overdriveGames = overdrive + packageName
        }
        val game = setGameModeFor(
            packageName, systemSettings, profile?.gameMode ?: GameManager.GAME_MODE_UNSUPPORTED
        )
        if (profile != GameProfile.Overdrive && packageName in overdrive) {
            overdriveGames = overdrive - packageName
        }
        applyProfile(packageName, game)
        return game
    }

    fun clearProfile(packageName: String) {
        setGameMode(packageName, GameManager.GAME_MODE_STANDARD)
        val overdrive = overdriveGames
        if (packageName in overdrive) {
            overdriveGames = overdrive - packageName
        }
    }

    fun setActiveProfile(systemSettings: SystemSettings, profile: GameProfile) {
        val packageName = activeGame?.packageName ?: return
        activeGame = setProfileFor(packageName, systemSettings, profile)
    }

    fun setGameModeFor(packageName: String, systemSettings: SystemSettings, mode: Int): UserGame {
        val data = UserGame(packageName, mode)
        systemSettings.userGames = systemSettings.userGames
            .filter { x -> x.packageName != packageName }
            .toMutableList()
            .apply { add(data) }

        return data
    }

    fun setupBatteryMode(enable: Boolean) {
        val svc = IDeviceIdleController.Stub.asInterface(
            ServiceManager.getService(Context.DEVICE_IDLE_CONTROLLER)
        )
        try {
            val isListed = svc?.isPowerSaveWhitelistApp(context.packageName) ?: false
            if (enable && !isListed) {
                svc?.addPowerSaveWhitelistApp(context.packageName)
            } else if (!enable && isListed) {
                svc?.removePowerSaveWhitelistApp(context.packageName)
            }
        } catch (e: RemoteException) {
            e.printStackTrace()
        }
    }


    fun findAnglePackage(): ActivityInfo? {
        val intent = Intent(ACTION_ANGLE_FOR_ANDROID)
        val flags = PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_SYSTEM_ONLY.toLong())
        val info = context.packageManager.queryIntentActivities(intent, flags)
        return info.firstOrNull()?.activityInfo
    }

    fun getAngleDriverChoice(packageName: String): String {
        val resolver = context.contentResolver
        val pkgsStr = Settings.Global.getString(resolver, DRIVER_SELECTION_PACKAGES)
            ?: return DRIVER_CHOICE_DEFAULT
        val valsStr = Settings.Global.getString(resolver, DRIVER_SELECTION_VALUES)
            ?: return DRIVER_CHOICE_DEFAULT
        val pkgs = pkgsStr.split(",")
        val vals = valsStr.split(",")
        val index = pkgs.indexOf(packageName)
        if (index < 0 || index >= vals.size) return DRIVER_CHOICE_DEFAULT
        return vals[index]
    }

    fun setAngleDriverChoice(packageName: String, choice: String) {
        val resolver = context.contentResolver
        val pkgsStr = Settings.Global.getString(resolver, DRIVER_SELECTION_PACKAGES) ?: ""
        val valsStr = Settings.Global.getString(resolver, DRIVER_SELECTION_VALUES) ?: ""
        val pkgs = if (pkgsStr.isEmpty()) mutableListOf()
            else pkgsStr.split(",").toMutableList()
        val vals = if (valsStr.isEmpty()) mutableListOf()
            else valsStr.split(",").toMutableList()

        val index = pkgs.indexOf(packageName)
        if (choice == DRIVER_CHOICE_DEFAULT) {
            if (index >= 0) {
                pkgs.removeAt(index)
                vals.removeAt(index)
            }
        } else {
            if (index >= 0) {
                vals[index] = choice
            } else {
                pkgs.add(packageName)
                vals.add(choice)
            }
        }

        Settings.Global.putString(
            resolver, DRIVER_SELECTION_PACKAGES, pkgs.joinToString(",")
        )
        Settings.Global.putString(
            resolver, DRIVER_SELECTION_VALUES, vals.joinToString(",")
        )
    }

    fun isVulkanSupported(): Boolean =
        context.packageManager.hasSystemFeature(
            PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, VULKAN_1_0
        )

    companion object {
        private const val TAG = "GameModeUtils"
        private const val ECO_FRAME_RATE = 60
        private const val KEY_PROFILE_DEFAULT = "rr_game_profile_default"
        private const val KEY_OVERDRIVE_LIST = "rr_game_overdrive_list"
        private const val KEY_OVERDRIVE_SUPPORTED = "rr_game_overdrive_supported"
        const val defaultPreferredMode = GameManager.GAME_MODE_STANDARD
        const val ACTION_ANGLE_FOR_ANDROID = "android.app.action.ANGLE_FOR_ANDROID"
        private const val DRIVER_SELECTION_PACKAGES = "angle_gl_driver_selection_pkgs"
        private const val DRIVER_SELECTION_VALUES = "angle_gl_driver_selection_values"
        const val DRIVER_CHOICE_DEFAULT = "default"
        const val DRIVER_CHOICE_ANGLE = "angle"
        const val DRIVER_CHOICE_NATIVE = "native"
        private const val VULKAN_1_0 = 0x00400000

        fun Context.describeGameMode(mode: Int) =
            resources.getStringArray(R.array.game_mode_names)[mode] ?: resources.getString(R.string.game_mode_unsupported)
    }
}
