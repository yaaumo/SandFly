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

import java.util.Locale

/**
 * The phrase that starts a hands-free command, and the command that follows it. A recognizer
 * rarely writes the phrase as typed, so the first words said are compared with it allowing a
 * share of the characters to differ, and the rest of what was said is the command. Fork addition.
 */
object WakePhrase {
  /** The phrase as it is written in the settings, until the user chooses another. */
  const val DEFAULT = "يا ساندفلاي"

  /** The share of the phrase that may differ and it is still taken for the phrase. */
  private const val MAX_ERRORS = 0.45

  /** The most words the phrase may be said in, so that "يا ساند فلاي" counts. */
  private const val MAX_WORDS = 4

  /**
   * The command in [said], which is what was said without the phrase, or null when [said] doesn't
   * start with [phrase]. Null means it wasn't meant for SandFly, so nothing runs and nothing is
   * said.
   */
  @JvmStatic
  @JvmOverloads
  fun commandFrom(said: String, locale: Locale, phrase: String = DEFAULT): String? {
    val target = letters(VoiceGrammar.normalize(phrase, locale))
    if (target.isEmpty()) return null
    val words = VoiceGrammar.normalize(said, locale).split(' ').filter { it.isNotEmpty() }
    // The words that match the phrase best are the phrase; what follows is the command. Taking the
    // best rather than the first match keeps a misheard ending, as in "يا سندف لي", from being read
    // as the command.
    var bestErrors = Int.MAX_VALUE
    var bestCount = 0
    for (count in 1..minOf(MAX_WORDS, words.size)) {
      val heard = letters(words.take(count).joinToString(""))
      if (heard.isEmpty()) continue
      val errors = distance(target, heard)
      if (errors <= MAX_ERRORS * target.length && errors < bestErrors) {
        bestErrors = errors
        bestCount = count
      }
    }
    if (bestCount == 0) return null
    return words.drop(bestCount).joinToString(" ").ifEmpty { null }
  }

  /** Whether [said] is the phrase and nothing else, so the next thing said is the command. */
  @JvmStatic
  @JvmOverloads
  fun isOnlyPhrase(said: String, locale: Locale, phrase: String = DEFAULT): Boolean {
    val target = letters(VoiceGrammar.normalize(phrase, locale))
    val heard = letters(VoiceGrammar.normalize(said, locale))
    if (target.isEmpty() || heard.isEmpty()) return false
    return distance(target, heard).toDouble() / target.length <= MAX_ERRORS
  }

  /**
   * Arabic letters written one way and diacritics dropped, without spaces, so that what a
   * recognizer heard can be compared with the phrase: the same word with or without a hamza, a
   * shadda or a final ya comes out the same.
   */
  @JvmStatic
  fun letters(text: String): String {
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
        ' ' -> Unit
        else -> builder.append(ch)
      }
    }
    return builder.toString()
  }

  /** The number of single-character edits that turn [a] into [b]. */
  @JvmStatic
  fun distance(a: String, b: String): Int {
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
}
