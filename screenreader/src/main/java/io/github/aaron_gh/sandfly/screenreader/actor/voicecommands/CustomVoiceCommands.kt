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

import android.content.SharedPreferences
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Voice commands the user made: a phrase that runs a command, such as a macro or a script's. */
object CustomVoiceCommands {
  const val KEY = "pref_custom_voice_commands"

  /** The most custom voice commands kept. */
  const val MAX = 500

  /** The longest phrase kept. */
  const val MAX_PHRASE = 200

  /** The share of a phrase that may differ before it is no longer taken for that phrase. */
  private const val MAX_ERRORS = 0.25

  /** How much closer the nearest phrase must be than the next one, or the phrase is refused. */
  private const val MARGIN = 0.05

  /** Commands never reached by a close phrase: they press something, or run a macro or a script. */
  private val NEVER_GUESSED =
    listOf("CLICK", "TAP", "MACRO", "SCRIPT", "SEND", "CALL", "DIAL", "DELETE", "REMOVE", "PAY", "BUY", "UNINSTALL")

  data class Entry(val id: String, val phrase: String, val value: String)

  @JvmStatic fun newId(): String = UUID.randomUUID().toString()

  /**
   * Sudanese phrasing seeded on a fresh install, so the commands work before anyone teaches
   * them. Added by the yaaumo/SandFly fork (Apache-2.0, same licence as the rest of the app);
   * upstream SandFly ships no defaults here.
   *
   * No entry here activates, sends, calls or pays: those phrases stay out so that a stray word
   * cannot press a button. The click, double-click and long-click commands are left to the
   * built-in phrases and to whatever the user assigns himself.
   */
  private val SUDANESE_DEFAULTS: List<Entry> =
    listOf(
    Entry("sd-01", "اقرا لي من فوق", "READ_FROM_TOP"),
    Entry("sd-02", "اقرا من هنا", "READ_FROM_CURRENT"),
    Entry("sd-03", "العنصر البعدو", "NEXT"),
    Entry("sd-04", "العنصر القبلو", "PREVIOUS"),
    Entry("sd-05", "ارجع ورا", "BACK"),
    Entry("sd-06", "روح للبيت", "HOME"),
    Entry("sd-07", "التطبيقات المفتوحة", "OVERVIEW"),
    Entry("sd-08", "انزل تحت", "SCROLL_DOWN"),
    Entry("sd-09", "اطلع فوق", "SCROLL_UP"),
    Entry("sd-10", "روح لآخر الشاشة", "SCROLL_TO_BOTTOM"),
    Entry("sd-11", "روح لأول الشاشة", "SCROLL_TO_TOP"),
    Entry("sd-12", "فتش في الشاشة", "SCREEN SEARCH"),
    Entry("sd-13", "اقرا الإشعارات", "READ_NOTIFICATIONS"),
    Entry("sd-14", "آخر إشعار شنو", "READ_LAST_NOTIFICATION"),
    Entry("sd-15", "افتح الإشعارات", "NOTIFICATIONS"),
    Entry("sd-16", "افتح الإعدادات السريعة", "QUICK_SETTINGS"),
    Entry("sd-17", "قائمة ساندفلاي", "TALKBACK_BREAKOUT"),
    Entry("sd-21", "شغل الصوت", "MEDIA_CONTROL"),
    Entry("sd-22", "علي الصوت", "INCREASE_VOLUME"),
    Entry("sd-23", "وطي الصوت", "DECREASE_VOLUME"),
    Entry("sd-24", "الأغنية البعدها", "NEXT_TRACK"),
    Entry("sd-25", "الأغنية القبلها", "PREVIOUS_TRACK"),
    Entry("sd-26", "اسكت", "PAUSE_FEEDBACK"),
    )

  @JvmStatic
  fun read(prefs: SharedPreferences): List<Entry> {
    val stored = prefs.getString(KEY, null)
    if (stored.isNullOrEmpty()) return SUDANESE_DEFAULTS
    return parse(stored)
  }

  @JvmStatic
  fun write(prefs: SharedPreferences, entries: List<Entry>) {
    prefs.edit().putString(KEY, serialize(entries)).apply()
  }

  /** Returns the entry whose phrase is [phrase] once both are normalized, or null. */
  fun find(entries: List<Entry>, phrase: String, locale: Locale): Entry? {
    val normalized = VoiceGrammar.normalize(phrase, locale)
    if (normalized.isEmpty()) return null
    entries.firstOrNull { VoiceGrammar.normalize(it.phrase, locale) == normalized }?.let { return it }
    return closest(entries, normalized, locale)
  }

  /**
   * Arabic letters written one way, and diacritics dropped, so that what a recognizer heard can be
   * compared with what was typed: the same word with or without a hamza, a shadda or a final ya
   * comes out the same. This is a fork addition; upstream compares the normalized text only.
   */
  private fun fold(text: String): String {
    val builder = StringBuilder(text.length)
    for (ch in text) {
      when (ch) {
        in '\u064B'..'\u065F',
        '\u0670',
        '\u0640' -> Unit
        'أ', 'إ', 'آ', 'ٱ' -> builder.append('ا')
        'ى' -> builder.append('ي')
        'ة' -> builder.append('ه')
        'ؤ' -> builder.append('و')
        'ئ' -> builder.append('ي')
        else -> builder.append(ch)
      }
    }
    return builder.toString()
  }

  /** The number of single-character edits that turn [a] into [b]. */
  private fun distance(a: String, b: String): Int {
    var previous = IntArray(b.length + 1) { it }
    var current = IntArray(b.length + 1)
    for (i in 1..a.length) {
      current[0] = i
      for (j in 1..b.length) {
        val substitution = previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
        current[j] = minOf(previous[j] + 1, current[j - 1] + 1, substitution)
      }
      val swap = previous
      previous = current
      current = swap
    }
    return previous[b.length]
  }

  /**
   * The entry that a phrase close to [normalized] most likely means, or null. A recognizer rarely
   * writes a phrase exactly as it was typed, so the closest phrase is taken when it is within
   * [MAX_ERRORS] of the heard text and no other phrase is nearly as close; a near tie is refused
   * rather than guessed, because Arabic pairs such as علي and وطي differ by one letter.
   *
   * Commands that press a button, or that run a macro or a script, are never guessed: they match
   * exactly or not at all.
   */
  private fun closest(entries: List<Entry>, normalized: String, locale: Locale): Entry? {
    val heard = fold(normalized)
    if (heard.isEmpty()) return null
    var best: Entry? = null
    var bestRate = Double.MAX_VALUE
    var runnerUp = Double.MAX_VALUE
    for (entry in entries) {
      if (!mayBeGuessed(entry.value)) continue
      val target = fold(VoiceGrammar.normalize(entry.phrase, locale))
      if (target.isEmpty()) continue
      val rate = distance(target, heard).toDouble() / target.length
      if (rate < bestRate) {
        runnerUp = bestRate
        bestRate = rate
        best = entry
      } else if (rate < runnerUp) {
        runnerUp = rate
      }
    }
    if (best == null || bestRate > MAX_ERRORS) return null
    if (runnerUp - bestRate < MARGIN) return null
    return best
  }

  /** Whether [value] may be reached by a close phrase rather than an exact one. */
  private fun mayBeGuessed(value: String): Boolean {
    val id = value.uppercase(Locale.ROOT)
    return NEVER_GUESSED.none { id.contains(it) }
  }

  internal fun parse(json: String?): List<Entry> {
    if (json.isNullOrEmpty()) return emptyList()
    return try {
      val array = JSONArray(json)
      (0 until minOf(array.length(), MAX)).mapNotNull { index ->
        val item = array.optJSONObject(index) ?: return@mapNotNull null
        val phrase = item.optString("phrase").trim().take(MAX_PHRASE)
        val value = item.optString("value")
        if (phrase.isEmpty() || value.isEmpty()) null
        else Entry(item.optString("id").ifEmpty { newId() }, phrase, value)
      }
    } catch (e: JSONException) {
      emptyList()
    }
  }

  internal fun serialize(entries: List<Entry>): String {
    val array = JSONArray()
    for (entry in entries.take(MAX)) {
      array.put(JSONObject().put("id", entry.id).put("phrase", entry.phrase).put("value", entry.value))
    }
    return array.toString()
  }
}
