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
    Entry("sd-22", "علّي الصوت", "INCREASE_VOLUME"),
    Entry("sd-23", "وطّي الصوت", "DECREASE_VOLUME"),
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
    return entries.firstOrNull { VoiceGrammar.normalize(it.phrase, locale) == normalized }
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
