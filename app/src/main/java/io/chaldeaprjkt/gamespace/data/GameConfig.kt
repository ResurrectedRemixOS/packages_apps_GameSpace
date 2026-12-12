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
package io.chaldeaprjkt.gamespace.data

import android.app.GameManager

/**
 * data class for setting up the Game Mode API Intervention
 */
data class GameConfig(val mode: Int, val fps: Int = 0, val useAngle: Boolean = false) {
    override fun toString(): String =
        buildList {
            add("mode=$mode")
            if (fps > 0) add("fps=$fps")
            if (useAngle) add("useAngle=true")
        }.joinToString(",")

    companion object {
        fun Iterable<GameConfig>.asConfig() = this.joinToString(":") { it.toString() }
    }

    object ModeBuilder {
        var useAngle = false

        fun build(ecoFps: Int = 0) = listOf(
            GameConfig(GameManager.GAME_MODE_PERFORMANCE, useAngle = useAngle),
            GameConfig(GameManager.GAME_MODE_BATTERY, ecoFps, useAngle)
        )
    }
}
