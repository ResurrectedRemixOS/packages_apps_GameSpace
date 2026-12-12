/*
 * SPDX-FileCopyrightText: The Resurrected Remix Project
 * SPDX-License-Identifier: Apache-2.0
 */
package io.chaldeaprjkt.gamespace.data

import android.app.GameManager
import io.chaldeaprjkt.gamespace.R

enum class GameProfile(val id: Int, val gameMode: Int, val label: Int) {
    Eco(0, GameManager.GAME_MODE_BATTERY, R.string.game_profile_eco),
    Balance(1, GameManager.GAME_MODE_STANDARD, R.string.game_profile_balance),
    Rise(2, GameManager.GAME_MODE_PERFORMANCE, R.string.game_profile_rise),
    Overdrive(3, GameManager.GAME_MODE_PERFORMANCE, R.string.game_profile_overdrive),
}
