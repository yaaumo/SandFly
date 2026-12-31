/*
 * Copyright 2026 SandFly contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package io.github.aaron_gh.sandfly.screenreader.handsfree

import android.app.ActivityManager
import android.content.Context
import io.github.aaron_gh.sandfly.libraries.utils.log.LogUtils
import io.github.aaron_gh.sandfly.screenreader.R
import io.github.aaron_gh.sandfly.screenreader.actor.voicecommands.WakePhrase
import io.github.aaron_gh.sandfly.screenreader.dictation.SandflyDictation
import io.github.aaron_gh.sandfly.utils.SharedPreferencesUtils

/** Where something said while listening without touch goes. */
fun interface HandsFreeSink {
  fun onSaid(text: String)
}

/** Says why the mode could not start. */
fun interface HandsFreeSayer {
  fun onMessage(messageResId: Int)
}

/**
 * Listens without a gesture, so that a command can be said from across a room. Off until the user
 * turns it on, and the only thing that keeps the microphone open. One session runs at a time and
 * hands each thing said to [HandsFreeSink]; the voice commands decide whether it was addressed to
 * SandFly, and a risky command is answered in the same session rather than by opening the
 * microphone a second time.
 *
 * Fork addition. Nothing here runs unless the setting is on.
 */
object HandsFree {
  private const val TAG = "HandsFree"

  /** Whether the mode is on. Off by default. */
  const val KEY = "pref_hands_free"

  /** The phrase that starts a command, as the user wrote it. */
  const val PHRASE_KEY = "pref_hands_free_phrase"

  /**
   * The memory that must be free before the mode starts, in megabytes. Below it the mode refuses to
   * start and says why, rather than loading a recognition model on a phone already short of memory.
   */
  private const val MIN_FREE_MB = 300L

  /** Whether a session is running. */
  @Volatile private var running = false

  /** The application context, kept so that [stop] and [resume] can read the setting. */
  @Volatile private var appContext: Context? = null

  /** Where each thing said goes, while the mode is on. */
  @Volatile private var sink: HandsFreeSink? = null

  /** Says why the mode cannot start. */
  @Volatile private var sayer: HandsFreeSayer? = null

  @JvmStatic
  fun isOn(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

  /** The phrase to listen for, or [WakePhrase.DEFAULT] when the user hasn't chosen one. */
  @JvmStatic
  fun phrase(context: Context): String =
    prefs(context).getString(PHRASE_KEY, null)?.takeIf { it.isNotBlank() } ?: WakePhrase.DEFAULT

  @JvmStatic
  fun setPhrase(context: Context, phrase: String) {
    prefs(context).edit().putString(PHRASE_KEY, phrase).apply()
  }

  /** Whether the microphone is open for this mode now. */
  @JvmStatic
  val isRunning: Boolean
    get() = running

  /**
   * Turns the mode on and starts listening. Returns false, and says why through [sayer], when it
   * cannot start: dictation is unavailable, or memory is short.
   */
  @JvmStatic
  fun start(context: Context, sink: HandsFreeSink, sayer: HandsFreeSayer): Boolean {
    val app = context.applicationContext
    appContext = app
    this.sink = sink
    this.sayer = sayer
    prefs(app).edit().putBoolean(KEY, true).apply()
    if (!SandflyDictation.isAvailable) {
      sayer.onMessage(R.string.hands_free_no_dictation)
      return false
    }
    val freeMb = freeMemoryMb(app)
    if (freeMb in 0 until MIN_FREE_MB) {
      LogUtils.w(TAG, "Not enough memory for hands-free: %d MB", freeMb)
      sayer.onMessage(R.string.hands_free_low_memory)
      return false
    }
    running = true
    listen()
    return true
  }

  /** Turns the mode off, closes the microphone and lets the recognition model be unloaded. */
  @JvmStatic
  @JvmOverloads
  fun stop(context: Context? = null) {
    val app = context?.applicationContext ?: appContext
    if (app != null) prefs(app).edit().putBoolean(KEY, false).apply()
    running = false
    sink = null
    if (SandflyDictation.isListening) SandflyDictation.cancelListen()
  }

  /** Closes the microphone while a command runs, so that its own speech isn't taken as a command. */
  @JvmStatic
  fun pause() {
    if (!running) return
    running = false
    if (SandflyDictation.isListening) SandflyDictation.cancelListen()
  }

  /** Opens the microphone again after a command, when the mode is still on. */
  @JvmStatic
  fun resume() {
    val app = appContext ?: return
    if (running || !isOn(app)) return
    running = true
    listen()
  }

  /** Keeps one listening session going, handing each thing said to the sink. */
  private fun listen() {
    if (!running) return
    val target = sink ?: return
    val started =
      SandflyDictation.listen(correct = false, session = true, startChime = false) { text ->
        if (!running) return@listen
        if (text.isNullOrBlank()) {
          listen()
          return@listen
        }
        target.onSaid(text)
      }
    if (!started) {
      LogUtils.w(TAG, "Cannot start listening")
      running = false
      sayer?.onMessage(R.string.hands_free_no_dictation)
    }
  }

  /** The memory that is free now, in megabytes, or -1 when it cannot be read. */
  private fun freeMemoryMb(context: Context): Long =
    try {
      val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
      val info = ActivityManager.MemoryInfo()
      manager.getMemoryInfo(info)
      info.availMem / (1024 * 1024)
    } catch (e: Throwable) {
      -1L
    }

  private fun prefs(context: Context) = SharedPreferencesUtils.getSharedPreferences(context)
}
