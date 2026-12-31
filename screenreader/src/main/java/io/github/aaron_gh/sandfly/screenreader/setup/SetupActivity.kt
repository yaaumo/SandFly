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

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.aaron_gh.sandfly.screenreader.R
import io.github.aaron_gh.sandfly.screenreader.dictation.SandflyDictation
import io.github.aaron_gh.sandfly.screenreader.gesture.GestureLayoutActivity
import io.github.aaron_gh.sandfly.screenreader.gesture.GestureMirroring
import io.github.aaron_gh.sandfly.screenreader.handsfree.HandsFreeSession
import io.github.aaron_gh.sandfly.screenreader.trainer.GestureTrainerActivity
import io.github.aaron_gh.sandfly.screenreader.dictation.WhisperEngines
import io.github.aaron_gh.sandfly.screenreader.dictation.WhisperModels
import io.github.aaron_gh.sandfly.utils.AccessibilityServiceCompatUtils
import io.github.aaron_gh.sandfly.utils.SharedPreferencesUtils
import java.io.File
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
 * speech, because the first screens run before the accessibility service is on. When the phone has
 * no Arabic voice installed the screen says so, so a helper can install one instead of wondering
 * why nothing is spoken.
 */
class SetupActivity : Activity() {

  private lateinit var stepLabel: TextView
  private lateinit var voiceWarning: TextView
  private lateinit var title: TextView
  private lateinit var body: TextView
  private lateinit var buttons: LinearLayout

  private var tts: TextToSpeech? = null
  private var ttsReady = false
  private var arabicVoice = false
  private var player: MediaPlayer? = null
  private var step = STEP_WELCOME
  // The model this run of the wizard downloads and uses: Whisper Base, or TinyASR for Arabic.
  private var setupModel = WhisperModels.Model.BASE

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    step = prefs(this).getInt(KEY_STEP, STEP_WELCOME)
    if (step < 0 || step >= STEP_COUNT) step = STEP_WELCOME
    setContentView(buildLayout())
    render()
    startSpeech()
  }

  override fun onResume() {
    super.onResume()
    // Coming back from the accessibility settings: say where the service stands now.
    if (step == STEP_SERVICE) render()
  }

  override fun onDestroy() {
    player?.release()
    player = null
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
      val result = engine.setLanguage(Locale("ar"))
      arabicVoice =
        result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
      if (!arabicVoice) engine.setLanguage(Locale.getDefault())
      ttsReady = true
      if (!arabicVoice) voiceWarning.text = getString(R.string.setup_tts_missing)
      // The screen was built before the engine was ready; say the step now that it can speak.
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

    voiceWarning = TextView(this)
    voiceWarning.textSize = 16f
    voiceWarning.isFocusable = true
    root.addView(voiceWarning)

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
    if (step == STEP_DRILL) {
      title.text = getString(titleOf(step))
      body.text = drillText()
    }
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
      STEP_SERVICE -> R.string.setup_service_title
      STEP_SHORTCUT -> R.string.setup_shortcut_title
      STEP_MIC -> R.string.setup_mic_title
      STEP_PHONE -> R.string.setup_phone_title
      STEP_CONTACTS -> R.string.setup_contacts_title
      STEP_MODEL -> R.string.setup_model_title
      STEP_SAY -> R.string.setup_say_title
      STEP_GESTURES -> R.string.setup_gestures_title
      STEP_DRILL -> R.string.setup_drill_title
      STEP_HANDS_FREE -> R.string.setup_hands_free_title
      STEP_PRACTICE -> R.string.setup_practice_title
      STEP_EXITS -> R.string.setup_exits_title
      else -> R.string.setup_done_title
    }

  private fun bodyOf(step: Int): Int =
    when (step) {
      STEP_WELCOME -> R.string.setup_welcome_body
      STEP_VOICE -> R.string.setup_voice_body
      STEP_SERVICE -> R.string.setup_service_body
      STEP_SHORTCUT -> R.string.setup_shortcut_body
      STEP_MIC -> R.string.setup_mic_body
      STEP_PHONE -> R.string.setup_phone_body
      STEP_CONTACTS -> R.string.setup_contacts_body
      STEP_MODEL -> R.string.setup_model_body
      STEP_SAY -> R.string.setup_say_body
      STEP_GESTURES -> R.string.setup_gestures_body
      STEP_DRILL -> R.string.setup_drill_body
      STEP_HANDS_FREE -> R.string.setup_hands_free_body
      STEP_PRACTICE -> R.string.setup_practice_body
      STEP_EXITS -> R.string.setup_exits_body
      else -> R.string.setup_done_body
    }

  private fun addButtonsFor(step: Int) {
    when (step) {
      STEP_WELCOME -> {
        addButton(R.string.setup_who_helper) { chooseHelperOrAlone(true) }
        addButton(R.string.setup_who_alone) { chooseHelperOrAlone(false) }
      }
      STEP_VOICE -> {
        addButton(R.string.setup_voice_record) { recordMicrophone() }
        addButton(R.string.setup_next) { goTo(STEP_SERVICE) }
      }
      STEP_SERVICE -> {
        addButton(R.string.setup_open_accessibility) { openAccessibilitySettings() }
        if (isServiceOn()) addButton(R.string.setup_next) { goTo(STEP_SHORTCUT) }
      }
      STEP_SHORTCUT -> {
        addButton(R.string.setup_open_accessibility) { openAccessibilitySettings() }
        addButton(R.string.setup_next) { goTo(STEP_MIC) }
      }
      STEP_MIC -> {
        addButton(R.string.setup_allow_mic) { ask(Manifest.permission.RECORD_AUDIO, STEP_PHONE) }
        addButton(R.string.setup_next) { goTo(STEP_PHONE) }
      }
      STEP_PHONE -> {
        addButton(R.string.setup_allow_phone) { ask(Manifest.permission.CALL_PHONE, STEP_CONTACTS) }
        addButton(R.string.setup_next) { goTo(STEP_CONTACTS) }
      }
      STEP_CONTACTS -> {
        addButton(R.string.setup_allow_contacts) {
          ask(Manifest.permission.READ_CONTACTS, STEP_MODEL)
        }
        addButton(R.string.setup_next) { goTo(STEP_MODEL) }
      }
      STEP_MODEL -> {
        if (modelReady()) addButton(R.string.setup_next) { goTo(STEP_SAY) }
        else {
          addButton(R.string.setup_download_model) { downloadModel(WhisperModels.Model.BASE) }
          // The phone's own Arabic engine, when this build carries its library.
          if (WhisperEngines.tinyAsrAvailable()) {
            addButton(R.string.setup_download_tinyasr) {
              downloadModel(WhisperModels.Model.TINYASR_AR)
            }
          }
        }
      }
      STEP_SAY -> {
        addButton(R.string.setup_say_start) { sayPhrase() }
        addButton(R.string.setup_next) { goTo(STEP_GESTURES) }
      }
      STEP_GESTURES -> {
        addButton(R.string.setup_open_gesture_layout) { open(GestureLayoutActivity::class.java) }
        addButton(R.string.setup_open_trainer) { open(GestureTrainerActivity::class.java) }
        addButton(R.string.setup_voice_first) {
          prefs(this).edit().putBoolean(KEY_VOICE_FIRST, true).apply()
          goTo(STEP_DRILL)
        }
        addButton(R.string.setup_next) { goTo(STEP_DRILL) }
      }
      STEP_DRILL -> {
        addButton(R.string.setup_drill_again) { say(drillText()) }
        addButton(R.string.setup_next) { goTo(STEP_HANDS_FREE) }
      }
      STEP_HANDS_FREE -> {
        addButton(R.string.setup_hands_free_on) { turnHandsFreeOn() }
        addButton(R.string.setup_hands_free_leave_off) { goTo(STEP_PRACTICE) }
      }
      STEP_PRACTICE -> {
        addButton(R.string.setup_practice_hear) { say(practiceText()) }
        addButton(R.string.setup_next) { goTo(STEP_EXITS) }
      }
      STEP_EXITS -> addButton(R.string.setup_next) { goTo(STEP_DONE) }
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
    val lp =
      LinearLayout.LayoutParams(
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

  /**
   * Records a few seconds and plays them back. It does not use the phone's speech recognizer: this
   * phone has none, and a recognizer that always fails would look like a broken microphone. What was
   * heard is tested later, with Whisper, once the model is downloaded.
   */
  private fun recordMicrophone() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
      checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_PERMISSION)
      return
    }
    say(R.string.setup_voice_recording)
    val file = File(cacheDir, "setup-microphone.wav")
    val ok =
      try {
        recordTo(file)
      } catch (e: Exception) {
        false
      }
    if (!ok) {
      say(R.string.setup_voice_record_failed)
      return
    }
    say(R.string.setup_voice_recorded)
    playBack(file)
  }

  private fun recordTo(file: File): Boolean {
    val rate = 16000
    val min =
      AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (min <= 0) return false
    val recorder =
      AudioRecord(
        MediaRecorder.AudioSource.MIC,
        rate,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        min * 2)
    if (recorder.state != AudioRecord.STATE_INITIALIZED) return false
    val samples = ShortArray(rate * RECORD_SECONDS)
    recorder.startRecording()
    var read = 0
    while (read < samples.size) {
      val n = recorder.read(samples, read, samples.size - read)
      if (n <= 0) break
      read += n
    }
    recorder.stop()
    recorder.release()
    if (read <= 0) return false
    writeWav(file, samples, read, rate)
    return true
  }

  private fun writeWav(file: File, samples: ShortArray, length: Int, rate: Int) {
    val bytes = java.nio.ByteBuffer.allocate(length * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    for (i in 0 until length) bytes.putShort(samples[i])
    val data = bytes.array()
    file.outputStream().use { out ->
      out.write("RIFF".toByteArray())
      out.write(intBytes(36 + data.size))
      out.write("WAVEfmt ".toByteArray())
      out.write(intBytes(16))
      out.write(shortBytes(1))
      out.write(shortBytes(1))
      out.write(intBytes(rate))
      out.write(intBytes(rate * 2))
      out.write(shortBytes(2))
      out.write(shortBytes(16))
      out.write("data".toByteArray())
      out.write(intBytes(data.size))
      out.write(data)
    }
  }

  private fun intBytes(value: Int) =
    byteArrayOf(
      (value and 0xff).toByte(),
      ((value shr 8) and 0xff).toByte(),
      ((value shr 16) and 0xff).toByte(),
      ((value shr 24) and 0xff).toByte())

  private fun shortBytes(value: Int) =
    byteArrayOf((value and 0xff).toByte(), ((value shr 8) and 0xff).toByte())

  private fun playBack(file: File) {
    try {
      player?.release()
      player = MediaPlayer()
      player?.setDataSource(file.path)
      player?.setOnCompletionListener {
        it.release()
        player = null
      }
      player?.prepare()
      player?.start()
    } catch (e: Exception) {
      say(R.string.setup_voice_record_failed)
    }
  }

  private fun openAccessibilitySettings() {
    say(R.string.setup_service_opening)
    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    startActivity(intent)
  }

  private fun isServiceOn(): Boolean =
    AccessibilityServiceCompatUtils.isAccessibilityServiceEnabled(
      this, AccessibilityServiceCompatUtils.Constants.SANDFLY_SERVICE.flattenToShortString())

  private fun ask(permission: String, next: Int) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
      goTo(next)
      return
    }
    if (checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
      say(R.string.setup_permission_already)
      goTo(next)
      return
    }
    requestPermissions(arrayOf(permission), REQUEST_PERMISSION)
  }

  override fun onRequestPermissionsResult(
    requestCode: Int,
    permissions: Array<out String>,
    grantResults: IntArray,
  ) {
    super.onRequestPermissionsResult(requestCode, permissions, grantResults)
    if (requestCode != REQUEST_PERMISSION) return
    val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
    if (granted) {
      say(R.string.setup_permission_granted)
      if (step == STEP_VOICE) return
      goTo(step + 1)
    } else {
      say(R.string.setup_permission_refused)
    }
  }

  private fun modelReady(): Boolean = WhisperModels.get(this).isInstalled(setupModel)

  private fun downloadModel(model: WhisperModels.Model) {
    val models = WhisperModels.get(this)
    setupModel = model
    if (models.isInstalled(model)) {
      models.setActive(model)
      goTo(STEP_SAY)
      return
    }
    if (models.state is WhisperModels.State.Downloading) {
      waitForModel(models, 0, model)
      return
    }
    models.setActive(model)
    models.startDownload(model)
    say(R.string.setup_model_downloading)
    waitForModel(models, 0, model)
  }

  /** Says how the download is going every quarter, then says when the model is there. */
  private fun waitForModel(models: WhisperModels, lastQuarter: Int, model: WhisperModels.Model) {
    title.postDelayed(
      {
        if (models.isInstalled(model)) {
          say(R.string.setup_model_done)
          render()
          return@postDelayed
        }
        when (val state = models.state) {
          is WhisperModels.State.Downloading -> {
            val quarter = models.percent(state) / 25
            if (quarter > lastQuarter && quarter in 1..3) {
              say(getString(R.string.setup_model_percent, quarter * 25))
            }
            waitForModel(models, maxOf(quarter, lastQuarter), model)
          }
          is WhisperModels.State.Failed -> say(R.string.setup_model_failed)
          else -> waitForModel(models, lastQuarter, model)
        }
      },
      1000,
    )
  }

  /** The recognition test: SandFly's own recognizer, which by now is Whisper. */
  private fun sayPhrase() {
    if (!SandflyDictation.isAvailable) {
      say(R.string.setup_say_needs_service)
      return
    }
    say(R.string.setup_say_listening)
    val started =
      SandflyDictation.listen(correct = false, session = true, startChime = true) { heard ->
        runOnUiThread {
          if (heard.isNullOrBlank()) say(R.string.setup_voice_none)
          else say(getString(R.string.setup_voice_heard, heard))
        }
      }
    if (!started) say(R.string.setup_say_needs_service)
  }

  private fun open(activity: Class<*>) {
    val intent = Intent(this, activity)
    startActivity(intent)
  }

  /**
   * The word for a direction as the user must move the finger, not as it is written: with the
   * right-to-left mirroring on, the screen is mirrored, so a swipe that is called "right" runs the
   * command of a swipe to the left. Saying the written direction here would send the user the wrong
   * way.
   */
  private fun direction(right: Boolean): String {
    val mirrored = GestureMirroring.isOn(this)
    val toRight = right != mirrored
    return getString(if (toRight) R.string.setup_dir_right else R.string.setup_dir_left)
  }

  private fun up() = getString(R.string.setup_dir_up)

  private fun down() = getString(R.string.setup_dir_down)

  private fun drillText(): CharSequence =
    getString(
      R.string.setup_drill_lines,
      getString(R.string.setup_drill_one, direction(true)),
      getString(R.string.setup_drill_two, up(), direction(true)),
      getString(R.string.setup_drill_three, down(), direction(false)))

  private fun practiceText(): CharSequence =
    getString(
      R.string.setup_practice_commands,
      getString(R.string.keycombo_menu_global_back),
      getString(R.string.keycombo_menu_global_home),
      getString(R.string.keycombo_menu_global_notifications))

  private fun turnHandsFreeOn() {
    when (HandsFreeSession.start(this)) {
      HandsFreeSession.Result.ON -> {
        say(R.string.setup_hands_free_started)
        goTo(STEP_PRACTICE)
      }
      HandsFreeSession.Result.LOW_MEMORY -> say(R.string.setup_hands_free_low_memory)
      HandsFreeSession.Result.NO_DICTATION -> say(R.string.setup_hands_free_no_dictation)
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
    prefs(this).edit().putBoolean(KEY_DONE, true).putInt(KEY_STEP, STEP_WELCOME).apply()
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

    /** Whether the user chose the voice-first, one-hand way of using the phone. */
    const val KEY_VOICE_FIRST = "pref_setup_voice_first"

    private const val REQUEST_PERMISSION = 2

    /** How long the microphone check records for, in seconds. */
    private const val RECORD_SECONDS = 4

    private const val STEP_WELCOME = 0
    private const val STEP_VOICE = 1
    private const val STEP_SERVICE = 2
    private const val STEP_SHORTCUT = 3
    private const val STEP_MIC = 4
    private const val STEP_PHONE = 5
    private const val STEP_CONTACTS = 6
    private const val STEP_MODEL = 7
    private const val STEP_SAY = 8
    private const val STEP_GESTURES = 9
    private const val STEP_DRILL = 10
    private const val STEP_HANDS_FREE = 11
    private const val STEP_PRACTICE = 12
    private const val STEP_EXITS = 13
    private const val STEP_DONE = 14
    private const val STEP_COUNT = 15

    private fun prefs(context: Context) = SharedPreferencesUtils.getSharedPreferences(context)

    /** Whether setup has been finished or skipped through. */
    @JvmStatic fun isDone(context: Context): Boolean = prefs(context).getBoolean(KEY_DONE, false)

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
