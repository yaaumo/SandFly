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

package io.github.aaron_gh.sandfly.screenreader.actor.voicecommands

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import io.github.aaron_gh.sandfly.libraries.utils.log.LogUtils
import io.github.aaron_gh.sandfly.screenreader.Feedback
import io.github.aaron_gh.sandfly.screenreader.R
import io.github.aaron_gh.sandfly.screenreader.SandFlyService
import io.github.aaron_gh.sandfly.screenreader.actor.gemini.AiAnswerLanguage
import io.github.aaron_gh.sandfly.screenreader.handsfree.HandsFreeSession
import io.github.aaron_gh.sandfly.screenreader.actor.gemini.AiTextRequests
import io.github.aaron_gh.sandfly.utils.Performance.EVENT_ID_UNTRACKED
import io.github.aaron_gh.sandfly.utils.SharedPreferencesUtils
import io.github.aaron_gh.sandfly.utils.output.FeedbackItem
import io.github.aaron_gh.sandfly.utils.output.SpeechController.SpeakOptions
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Handles what was said as a voice command: custom voice commands, command names, the phrase
 * patterns and chains of them first, then TalkBack's own voice commands, then, when the user turned
 * it on, the AI service. Main thread.
 */
class VoiceCommandEngine(
  private val service: SandFlyService,
  private val processor: VoiceCommandProcessor,
) {
  private val mainHandler = Handler(Looper.getMainLooper())

  // Bumped for each command, so that a command's late results are dropped after another starts.
  private var generation = 0

  private var ai: AiTextRequests? = null

  private var phrases: Pair<Locale, VoiceGrammar.Phrases>? = null

  /** Listens again for the answer to a confirmation, when the service has a voice command actor. */
  private var actor: VoiceCommandActor? = null

  /** The steps waiting for a spoken yes, or null when nothing is waiting. */
  private var pending: List<VoiceStep>? = null

  /** Whether the command being handled came from the hands-free listening session. */
  private var handsFree = false

  /** When the last "heard you, but you didn't say the phrase" cue played, in elapsed realtime. */
  private var lastCueAt = 0L

  /**
   * Handles [said], the text recognized. With [fromHandsFree], what was said came from the
   * listening session of the hands-free mode, so it is answered if a confirmation is waiting, and
   * otherwise it must start with the wake phrase or it is ignored as talk meant for someone else.
   */
  @JvmOverloads
  fun handle(said: String, fromHandsFree: Boolean = false) {
    handsFree = fromHandsFree
    if (fromHandsFree && pending != null) {
      handleConfirmation(said)
      return
    }
    val text =
      if (fromHandsFree) {
        val command = WakePhrase.commandFrom(said, locale(), HandsFreeSession.phrase(service))
        if (command == null) {
          // Something was said but it wasn't addressed to SandFly. A soft cue, at most every few
          // seconds, so the user knows the mode is listening, without answering the room.
          cueOnceInAWhile(said)
          return
        }
        command
      } else {
        said
      }
    VoicePlanRunner.stop()
    ai?.cancel()
    val id = ++generation
    val locale = locale()
    val phrases = phrases(locale)
    // Nothing said while a password field has input focus is counted.
    val count = NotUnderstoodPhrases.isOn(service) && !inPasswordField()
    EXECUTOR.execute {
      val targets = VoiceTargets(service, locale)
      var phrase: String? = null
      val result =
        try {
          val grammar = VoiceGrammar(phrases, targets, locale)
          grammar.parse(text).also {
            if (count && it.parts == 1 && !it.complete && !it.cancel) phrase = grammar.customPhrase(text)
          }
        } catch (e: Throwable) {
          LogUtils.w(TAG, "Cannot read the voice command: %s", e)
          null
        }
      val failed = phrase
      mainHandler.post { if (id == generation) decide(id, text, result, failed, targets, locale) }
    }
  }

  /** Stops the command running and drops results still to come, as when the service stops. */
  fun stop() {
    generation++
    pending = null
    VoicePlanRunner.stop()
    ai?.cancel()
  }

  /** Sets what listens again for the answer to a confirmation. */
  fun setActor(actor: VoiceCommandActor) {
    this.actor = actor
  }

  /**
   * Runs the steps waiting for an answer, when [said] is a yes, and drops them otherwise. A
   * confirmation that isn't answered leaves nothing to run, so silence cancels.
   */
  fun handleConfirmation(said: String) {
    val steps = pending ?: return
    pending = null
    if (isYes(said)) {
      VoicePlanRunner.run(service, steps, locale(), legacy = { text -> processor.handleIfRecognized(text) })
    } else {
      say(service.getString(R.string.voice_confirm_cancelled))
    }
    if (handsFree) mainHandler.postDelayed({ HandsFreeSession.resume() }, COMMAND_RESUME_MS)
  }

  /** Drops the steps waiting for an answer, as when nothing was heard, and says so. */
  fun cancelConfirmation() {
    if (pending == null) return
    pending = null
    say(service.getString(R.string.voice_confirm_cancelled))
    if (handsFree) mainHandler.postDelayed({ HandsFreeSession.resume() }, COMMAND_RESUME_MS)
  }

  /**
   * Runs what [result] understood of [said]. [phrase] is what is counted for Phrases not understood
   * when nothing understands it, or null when nothing is counted.
   */
  private fun decide(
    id: Int,
    said: String,
    result: VoiceGrammar.Result?,
    phrase: String?,
    targets: VoiceTargets,
    locale: Locale,
  ) {
    val legacyText = VoiceCommandActor.commandText(said)
    if (result == null) {
      if (!processor.handleIfRecognized(legacyText)) processor.sayNotRecognized(legacyText)
      return
    }
    if (result.cancel) {
      processor.handleIfRecognized(legacyText)
      return
    }
    if (result.complete) {
      run(result.steps, locale)
      return
    }
    val useAi = aiEnabled(service) && AiTextRequests.isSetUp(service)
    if (result.parts == 1 && !(useAi && result.joined)) {
      if (processor.handleIfRecognized(legacyText)) return
      if (useAi) askAi(id, said, phrase, targets, locale) else notUnderstood(legacyText, phrase, locale)
      return
    }
    if (useAi) askAi(id, said, null, targets, locale) else run(result.steps, locale)
  }

  private fun run(steps: List<VoiceStep>, locale: Locale) {
    val risky = steps.firstOrNull { isRisky(it) }
    if (risky != null && pending == null) {
      askConfirmation(steps, risky, locale)
      return
    }
    if (handsFree) {
      // Its own speech would otherwise be taken as the next command.
      HandsFreeSession.pause()
      mainHandler.postDelayed({ HandsFreeSession.resume() }, COMMAND_RESUME_MS)
    }
    VoicePlanRunner.run(service, steps, locale, legacy = { text -> processor.handleIfRecognized(text) })
  }

  /**
   * Says what [step] will do and listens for a yes. Nothing runs until it is heard: silence, a no,
   * or another command cancels it. Fork addition, so that a misheard command cannot press a button,
   * send a message or place a call on its own.
   */
  private fun askConfirmation(steps: List<VoiceStep>, step: VoiceStep, locale: Locale) {
    pending = steps
    val what =
      when (step) {
        is VoiceStep.Tap -> step.label
        is VoiceStep.Command -> step.label
        is VoiceStep.Call -> service.getString(R.string.voice_confirm_call, step.who)
        is VoiceStep.Message ->
          service.getString(R.string.voice_confirm_message, step.who ?: step.whoAndText ?: "")
        else -> ""
      }
    say(service.getString(R.string.voice_confirm_question, what))
    if (handsFree) {
      // The session that heard the command answers, so the microphone is not opened twice; a
      // question nobody answers cancels.
      mainHandler.postDelayed({ if (pending === steps) cancelConfirmation() }, CONFIRM_TIMEOUT_MS)
    } else {
      // The microphone opens after the question is spoken, or the question would be recorded.
      mainHandler.postDelayed(
        { if (pending === steps) actor?.listenForConfirmation() },
        CONFIRM_DELAY_MS,
      )
    }
  }

  /** Whether [step] does something that cannot be taken back, such as pressing, calling or sending. */
  private fun isRisky(step: VoiceStep): Boolean =
    when (step) {
      is VoiceStep.Tap,
      is VoiceStep.Call,
      is VoiceStep.Message -> true
      is VoiceStep.Command -> RISKY_COMMANDS.any { step.value.uppercase(Locale.ROOT).contains(it) }
      else -> false
    }

  /**
   * Whether [said] answers a confirmation with a yes. Only the word alone counts: with the
   * microphone open, ordinary talk such as "تمام" or "ماشي" must not confirm a call or a delete,
   * and a no anywhere in the answer cancels.
   */
  private fun isYes(said: String): Boolean {
    val text = VoiceGrammar.normalize(said, locale())
    if (NO_WORDS.any { text == it || text.startsWith("$it ") }) return false
    return YES_WORDS.any { text == it }
  }

  private fun askAi(id: Int, said: String, phrase: String?, targets: VoiceTargets, locale: Locale) {
    EXECUTOR.execute {
      val prompt =
        try {
          VoiceCommandAi.prompt(
            said,
            targets.categories,
            VoiceCommandAi.screenItems(service),
            AiAnswerLanguage.phrase(service, AiAnswerLanguage.Subject.COMMAND, locale),
          )
        } catch (e: Throwable) {
          LogUtils.w(TAG, "Cannot make the prompt: %s", e)
          null
        }
      mainHandler.post {
        if (id != generation) return@post
        if (prompt == null) {
          say(service.getString(R.string.voice_commands_error))
          return@post
        }
        val requests = ai ?: AiTextRequests(service, retryWhenBusy = false) { say(it) }.also { ai = it }
        requests.ask(prompt, json = true) { answer, failure ->
          if (id != generation) return@ask
          if (answer == null) {
            // A cancelled request has no failure.
            failure?.let { say(it.userMessage(service)) }
            return@ask
          }
          val steps = VoiceCommandAi.parse(answer, targets.commandsByValue)
          if (steps.isNullOrEmpty()) {
            LogUtils.w(TAG, "No steps in the AI answer")
            notUnderstood(VoiceCommandActor.commandText(said), phrase, locale)
          } else {
            run(steps, locale)
          }
        }
      }
    }
  }

  /**
   * Says that [legacyText] isn't understood, and counts [phrase], when it isn't null, for Phrases not
   * understood, saying so when it is listed from now on.
   */
  private fun notUnderstood(legacyText: String, phrase: String?, locale: Locale) {
    val listed =
      phrase != null &&
        try {
          NotUnderstoodPhrases.record(service, phrase, locale)
        } catch (e: RuntimeException) {
          LogUtils.w(TAG, "Cannot count the phrase: %s", e)
          false
        }
    val after = if (listed) service.getString(R.string.voice_phrases_not_understood_listed) else null
    processor.sayNotRecognized(legacyText, after)
  }

  /** Whether the field with input focus is a password field. */
  private fun inPasswordField(): Boolean =
    try {
      service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isPassword == true
    } catch (e: RuntimeException) {
      LogUtils.w(TAG, "Cannot find the input focus: %s", e)
      // Unknown counts as a password field, so that nothing is counted.
      true
    }

  private fun say(text: String) {
    service.feedbackReturner?.returnFeedback(EVENT_ID_UNTRACKED, Feedback.speech(text, SpeakOptions.create().setFlags(FeedbackItem.FLAG_FORCE_FEEDBACK_ALL)))
  }

  /**
   * Plays a short, soft tone when the hands-free mode heard something that was not addressed to it.
   * Rate limited: ordinary talk around the phone must not make it beep again and again, and nothing
   * shorter than a couple of words counts, as that is usually a cough or a word to someone else.
   */
  private fun cueOnceInAWhile(said: String) {
    if (said.trim().length < CUE_MIN_LETTERS) return
    val now = SystemClock.elapsedRealtime()
    if (lastCueAt != 0L && now - lastCueAt < CUE_INTERVAL_MS) return
    lastCueAt = now
    service.feedbackReturner?.returnFeedback(EVENT_ID_UNTRACKED, Feedback.sound(R.raw.control_button))
  }

  private fun locale(): Locale = service.resources.configuration.locales[0] ?: Locale.getDefault()

  private fun phrases(locale: Locale): VoiceGrammar.Phrases {
    phrases?.takeIf { it.first == locale }?.let { return it.second }
    val resources = service.resources
    fun array(id: Int): List<String> = resources.getStringArray(id).toList()
    val loaded =
      VoiceGrammar.Phrases(
        chain = array(R.array.voice_commands_chain_words),
        and = array(R.array.voice_commands_and_words),
        fillersStart = array(R.array.voice_commands_fillers_start),
        fillersEnd = array(R.array.voice_commands_fillers_end),
        cancel = array(R.array.voice_commands_cancel_words),
        sendImageDescription = array(R.array.voice_commands_send_image_description),
        sendScreenDescription = array(R.array.voice_commands_send_screen_description),
        sendPrevious = array(R.array.voice_commands_send_previous),
        message = array(R.array.voice_commands_message),
        call = array(R.array.voice_commands_call),
        describeScreen = array(R.array.voice_commands_describe_screen),
        describeImage = array(R.array.voice_commands_describe_image),
        copy = array(R.array.voice_commands_copy_result),
        wait = array(R.array.voice_commands_wait),
        type = array(R.array.voice_commands_type_text),
        run = array(R.array.voice_commands_run),
        open = array(R.array.voice_commands_open),
        tap = array(R.array.voice_commands_tap),
        text = VoiceTargets.textPhrases(service),
      )
    phrases = locale to loaded
    return loaded
  }

  companion object {
    private const val TAG = "VoiceCommandEngine"

    private val EXECUTOR = newExecutor()

    /** A thread for voice command work, which ends when idle. */
    @JvmStatic
    fun newExecutor(): ThreadPoolExecutor =
      ThreadPoolExecutor(1, 1, IDLE_SECONDS, TimeUnit.SECONDS, LinkedBlockingQueue()).apply {
        allowCoreThreadTimeOut(true)
      }

    private const val IDLE_SECONDS = 30L

    /** How long the question is spoken before the microphone opens for the answer. */
    private const val CONFIRM_DELAY_MS = 2200L

    /** How long a hands-free confirmation waits for an answer before it cancels itself. */
    private const val CONFIRM_TIMEOUT_MS = 8000L

    /** How long the hands-free microphone stays closed after a command, so its speech isn't heard. */
    private const val COMMAND_RESUME_MS = 3000L

    /** The least that has to be heard before the "not addressed to me" cue plays. */
    private const val CUE_MIN_LETTERS = 6

    /** The shortest gap between two of those cues, so household talk doesn't set it off. */
    private const val CUE_INTERVAL_MS = 9000L

    /** Command values that press something, call, send, delete or pay, and are confirmed first. */
    private val RISKY_COMMANDS =
      listOf("CLICK", "TAP", "SEND", "CALL", "DIAL", "DELETE", "REMOVE", "PAY", "BUY", "UNINSTALL", "LOCK_SCREEN")

    /** What answers a confirmation with a yes, and only when said alone. */
    private val YES_WORDS = listOf("ايوه", "أيوه", "ايوة", "نعم", "اكد", "أكد", "yes")

    /** What cancels a confirmation, wherever it comes in the answer. */
    private val NO_WORDS = listOf("لا", "الغاء", "إلغاء", "no", "cancel")

    /** Whether voice commands that the phrase patterns don't understand go to the AI service. */
    @JvmStatic
    fun aiEnabled(context: Context): Boolean =
      SharedPreferencesUtils.getSharedPreferences(context)
        .getBoolean(context.getString(R.string.pref_voice_commands_ai_key), false)
  }
}
