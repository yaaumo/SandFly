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
import io.github.aaron_gh.sandfly.screenreader.Feedback
import io.github.aaron_gh.sandfly.screenreader.R
import io.github.aaron_gh.sandfly.screenreader.SandFlyService
import io.github.aaron_gh.sandfly.screenreader.actor.voicecommands.VoiceCommandActor
import io.github.aaron_gh.sandfly.screenreader.actor.voicecommands.WakePhrase
import io.github.aaron_gh.sandfly.screenreader.dictation.SandflyDictation
import io.github.aaron_gh.sandfly.utils.SharedPreferencesUtils
import io.github.aaron_gh.sandfly.utils.output.FeedbackItem
import io.github.aaron_gh.sandfly.utils.output.SpeechController.SpeakOptions

/**
 * Listens without a gesture (session of the hands-free mode), so that a command can be said from across a room. Off until the user
 * turns it on, and the only thing that keeps the microphone open. One session runs at a time and
 * hands each thing said to HandsFreeSink; the voice commands decide whether it was addressed to
 * SandFly, and a risky command is answered in the same session rather than by opening the
 * microphone a second time.
 *
 * Fork addition. Nothing here runs unless the setting is on.
 */
object HandsFreeSession {
  /** The language code of the messages this mode speaks. */
  private const val ARABIC = "ar"

  private const val TAG = "HandsFreeSession"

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
  @Volatile private var actor: VoiceCommandActor? = null

  /** Why [start] didn't start the mode. */
  enum class Result {
    /** The mode is on and listening. */
    ON,
    /** There is no speech recognizer to listen with. */
    NO_DICTATION,
    /** There is not enough free memory to load a recognition model. */
    LOW_MEMORY,
  }

  /** Sets where what is heard goes. The voice command actor does this when it is made. */
  @JvmStatic
  fun setActor(actor: VoiceCommandActor) {
    this.actor = actor
  }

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
   * Turns the mode on and starts listening. Returns false, and says why through sayer, when it
   * cannot start: dictation is unavailable, or memory is short.
   */
  @JvmStatic
  fun start(context: Context): Result {
    val app = context.applicationContext
    appContext = app
    if (actor == null || !SandflyDictation.isAvailable) return Result.NO_DICTATION
    val freeMb = freeMemoryMb(app)
    if (freeMb in 0 until MIN_FREE_MB) {
      LogUtils.w(TAG, "Not enough memory for hands-free: %d MB", freeMb)
      return Result.LOW_MEMORY
    }
    prefs(app).edit().putBoolean(KEY, true).apply()
    running = true
    listen()
    return Result.ON
  }

  /** Turns the mode off, closes the microphone and lets the recognition model be unloaded. */
  @JvmStatic
  fun stop(context: Context? = null) {
    val app = context?.applicationContext ?: appContext
    if (app != null) prefs(app).edit().putBoolean(KEY, false).apply()
    running = false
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
    val target = actor ?: return
    val started =
      SandflyDictation.listen(correct = false, session = true, startChime = false) { text ->
        if (!running) return@listen
        if (text.isNullOrBlank()) {
          listen()
          return@listen
        }
        target.handleHandsFree(text)
      }
    if (!started) {
      LogUtils.w(TAG, "Cannot start listening")
      running = false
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

  /**
   * What to play for [messageRes] when the mode is switched on, off or fails: the message itself
   * when the phone can speak Arabic, and a short tone when it cannot, so that starting, stopping or
   * failing is never silent.
   */
  @JvmStatic
  fun feedbackFor(service: SandFlyService, messageRes: Int): Feedback.Part.Builder {
    // The voices the phone's engine lists, not a language query: the engine has no public one.
    val voices = service.speechController?.failoverTts?.voices
    val speaksArabic = voices != null && voices.any { it.locale?.language == ARABIC }
    if (speaksArabic) {
      return Feedback.speech(
        service.getString(messageRes),
        SpeakOptions.create().setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK_ALL))
    }
    return Feedback.sound(
      if (messageRes == R.string.hands_free_now_on) R.raw.chime_up else R.raw.chime_down)
  }

  private fun prefs(context: Context) = SharedPreferencesUtils.getSharedPreferences(context)
}
