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

package io.github.aaron_gh.sandfly.screenreader.setup

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aaron_gh.sandfly.screenreader.R
import io.github.aaron_gh.sandfly.utils.SharedPreferencesUtils
import java.util.Locale

/**
 * First-run setup, spoken from the first screen.
 *
 * A sighted helper walks through it once with the user; afterwards the user can run it again from
 * settings. One decision per screen, no timers, and every screen can be skipped, so a helper who
 * already knows the app is never held up. Progress is saved after each answer, so closing the app
 * in the middle resumes where it stopped.
 *
 * Fork addition. It speaks with the system text-to-speech engine rather than with SandFly's own
 * speech, because the first screens run before the accessibility service is on.
 */
class SetupActivity : Activity() {

  private lateinit var title: TextView
  private lateinit var body: TextView
  private lateinit var buttons: LinearLayout
  private lateinit var stepLabel: TextView

  private var tts: TextToSpeech? = null
  private var ttsReady = false
  private var step = STEP_WELCOME

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    step = prefs(this).getInt(KEY_STEP, STEP_WELCOME)
    if (step < 0 || step >= STEP_COUNT) step = STEP_WELCOME
    setContentView(buildLayout())
    startSpeech()
  }

  override fun onDestroy() {
    tts?.stop()
    tts?.shutdown()
    tts = null
    super.onDestroy()
  }

  // ---------------------------------------------------------------------------------------------
  // Speech. The system engine, so the first screens can talk before SandFly's service is running.

  private fun startSpeech() {
    tts = TextToSpeech(this) { status ->
      if (status != TextToSpeech.SUCCESS) return@TextToSpeech
      val engine = tts ?: return@TextToSpeech
      val arabic = Locale("ar")
      val result = engine.setLanguage(arabic)
      if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
        engine.setLanguage(Locale.getDefault())
      }
      ttsReady = true
      speak(currentSpokenText())
    }
  }

  private fun speak(text: CharSequence) {
    if (!ttsReady) return
    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "setup")
  }

  // ---------------------------------------------------------------------------------------------
  // Screens.

  private fun buildLayout(): View {
    val root = LinearLayout(this)
    root.orientation = LinearLayout.VERTICAL
    val pad = (24 * resources.displayMetrics.density).toInt()
    root.setPadding(pad, pad, pad, pad)

    stepLabel = TextView(this)
    stepLabel.textSize = 14f
    root.addView(stepLabel)

    title = TextView(this)
    title.textSize = 26f
    title.setPadding(0, pad / 2, 0, pad / 2)
    title.isFocusable = true
    title.isFocusableInTouchMode = true
    root.addView(title)

    body = TextView(this)
    body.textSize = 20f
    body.setPadding(0, 0, 0, pad)
    body.isFocusable = true
    root.addView(body)

    buttons = LinearLayout(this)
    buttons.orientation = LinearLayout.VERTICAL
    root.addView(buttons)

    val scroll = ScrollView(this)
    scroll.addView(root)
    return scroll
  }

  private fun render() {
    buttons.removeAllViews()
    stepLabel.text = getString(R.string.setup_step_of, step + 1, STEP_COUNT)
    title.text = getString(titleOf(step))
    body.text = getString(bodyOf(step))
    addButtonsFor(step)
    title.requestFocus()
    title.sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_FOCUSED)
    speak(currentSpokenText())
  }

  private fun currentSpokenText(): CharSequence {
    val parts = ArrayList<CharSequence>()
    parts.add(getString(R.string.setup_step_of, step + 1, STEP_COUNT))
    parts.add(getString(titleOf(step)))
    parts.add(getString(bodyOf(step)))
    return parts.joinToString(". ")
  }

  private fun titleOf(step: Int): Int =
    when (step) {
      STEP_WELCOME -> R.string.setup_welcome_title
      STEP_VOICE -> R.string.setup_voice_title
      else -> R.string.setup_done_title
    }

  private fun bodyOf(step: Int): Int =
    when (step) {
      STEP_WELCOME -> R.string.setup_welcome_body
      STEP_VOICE -> R.string.setup_voice_body
      else -> R.string.setup_done_body
    }

  private fun addButtonsFor(step: Int) {
    when (step) {
      STEP_WELCOME -> {
        addButton(R.string.setup_who_helper) { chooseHelperOrAlone(true) }
        addButton(R.string.setup_who_alone) { chooseHelperOrAlone(false) }
      }
      STEP_VOICE -> {
        addButton(R.string.setup_voice_try) { checkVoice() }
        addButton(R.string.setup_next) { goTo(STEP_DONE) }
      }
      else -> addButton(R.string.setup_finish) { finishSetup() }
    }
    addButton(R.string.setup_skip) { skip() }
    if (step > STEP_WELCOME) addButton(R.string.setup_back) { goTo(step - 1) }
  }

  private fun addButton(textRes: Int, onClick: () -> Unit) {
    val button = Button(this)
    button.setText(textRes)
    button.textSize = 20f
    button.gravity = Gravity.CENTER
    button.setOnClickListener { onClick() }
    val lp = LinearLayout.LayoutParams(
      LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
    lp.topMargin = (8 * resources.displayMetrics.density).toInt()
    buttons.addView(button, lp)
  }

  // ---------------------------------------------------------------------------------------------
  // Answers.

  private fun chooseHelperOrAlone(withHelper: Boolean) {
    prefs(this).edit().putBoolean(KEY_WITH_HELPER, withHelper).apply()
    goTo(STEP_VOICE)
  }

  private fun checkVoice() {
    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
    intent.putExtra(
      RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
    intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar")
    intent.putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.setup_voice_prompt))
    if (intent.resolveActivity(packageManager) == null) {
      say(R.string.setup_voice_missing)
      return
    }
    @Suppress("DEPRECATION")
    startActivityForResult(intent, REQUEST_VOICE)
  }

  @Deprecated("The platform result callback is enough here; no lifecycle owner is involved.")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    super.onActivityResult(requestCode, resultCode, data)
    if (requestCode != REQUEST_VOICE) return
    val heard =
      data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
    if (resultCode == RESULT_OK && !heard.isNullOrEmpty()) {
      prefs(this).edit().putString(KEY_VOICE_SAMPLE, heard).apply()
      say(getString(R.string.setup_voice_heard, heard))
    } else {
      say(R.string.setup_voice_none)
    }
  }

  private fun say(textRes: Int) = say(getString(textRes))

  private fun say(text: CharSequence) {
    body.text = text
    speak(text)
  }

  private fun skip() {
    if (step >= STEP_COUNT - 1) finishSetup() else goTo(step + 1)
  }

  private fun goTo(next: Int) {
    step = next
    prefs(this).edit().putInt(KEY_STEP, step).apply()
    render()
  }

  private fun finishSetup() {
    prefs(this)
      .edit()
      .putBoolean(KEY_DONE, true)
      .putInt(KEY_STEP, STEP_WELCOME)
      .apply()
    tts?.stop()
    finish()
  }

  companion object {
    /** Where the wizard stopped, so closing the app resumes rather than restarts. */
    private const val KEY_STEP = "pref_setup_step"

    /** Whether setup was finished or skipped through to the end. */
    const val KEY_DONE = "pref_setup_done"

    /** Whether a sighted helper walked through setup with the user. */
    const val KEY_WITH_HELPER = "pref_setup_with_helper"

    /** What the voice check heard, kept so later steps can show the user it worked. */
    const val KEY_VOICE_SAMPLE = "pref_setup_voice_sample"

    private const val REQUEST_VOICE = 1

    private const val STEP_WELCOME = 0
    private const val STEP_VOICE = 1
    private const val STEP_DONE = 2
    private const val STEP_COUNT = 3

    private fun prefs(context: Context) =
      SharedPreferencesUtils.getSharedPreferences(context)

    /** Whether setup has been finished or skipped through. */
    @JvmStatic
    fun isDone(context: Context): Boolean = prefs(context).getBoolean(KEY_DONE, false)

    /** Starts setup from the first screen, for the settings entry that runs it again. */
    @JvmStatic
    fun restart(context: Context) {
      prefs(context).edit().putInt(KEY_STEP, STEP_WELCOME).apply()
      val intent = Intent(context, SetupActivity::class.java)
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
    }
  }
}
