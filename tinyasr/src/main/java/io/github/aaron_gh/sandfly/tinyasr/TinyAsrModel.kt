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

package io.github.aaron_gh.sandfly.tinyasr

import io.github.aaron_gh.sandfly.libraries.utils.log.LogUtils
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import org.json.JSONArray

/**
 * A TinyASR recognizer on the phone: its model files, and the text of one recording.
 *
 * The model file is stored gzipped and unpacked once on first use, because the library reads it
 * uncompressed and maps it. The voice activity model is a small ONNX file beside it.
 */
class TinyAsrModel
private constructor(private val handle: Long, val languages: List<String>) {

  /** Whether this recognizer is usable: the library is in the build and the model loaded. */
  val isLoaded: Boolean
    get() = handle != 0L

  /**
   * What was said in [samples], mono 16 kHz in [-1, 1], or an empty string when nothing was
   * recognized. [language] must be one of [languages].
   */
  fun transcribe(samples: FloatArray, language: String, beam: Int = 4): String {
    if (handle == 0L || samples.isEmpty()) return ""
    val json = NativeTinyAsr.transcribe(handle, samples, language, beam) ?: return ""
    val builder = StringBuilder()
    for (line in json.lineSequence()) {
      val trimmed = line.trim()
      if (trimmed.isEmpty()) continue
      try {
        val pieces = JSONArray(trimmed)
        for (i in 0 until pieces.length()) {
          val text = pieces.optJSONObject(i)?.optString("text").orEmpty()
          if (text.isNotEmpty()) {
            if (builder.isNotEmpty()) builder.append(' ')
            builder.append(text)
          }
        }
      } catch (e: Exception) {
        LogUtils.w(TAG, "Unreadable piece: %s", e.toString())
      }
    }
    return builder.toString().trim()
  }

  fun close() {
    if (handle != 0L) NativeTinyAsr.free(handle)
  }

  companion object {
    private const val TAG = "TinyAsrModel"

    /** How wide the full-context passes search. 4 is the library's default. */
    private const val DEFAULT_BEAM = 4

    /**
     * Opens the recognizer whose files are [model] (gzipped or plain .tzf) and [vad] (Silero VAD,
     * MIT). Returns null when the library is not in this build or the files are missing.
     */
    @JvmStatic
    fun open(model: File, vad: File): TinyAsrModel? {
      if (!NativeTinyAsr.isAvailable) return null
      val asr = unpack(model) ?: return null
      if (!vad.isFile) return null
      val handle = NativeTinyAsr.load(asr.absolutePath, vad.absolutePath)
      if (handle == 0L) {
        LogUtils.w(TAG, "Cannot load the model: %s", NativeTinyAsr.lastError())
        return null
      }
      val codes =
        NativeTinyAsr.languages(handle)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
          ?: emptyList()
      return TinyAsrModel(handle, codes)
    }

    /**
     * The model file the library can read: [file] itself when it is already a plain .tzf, else the
     * same file unpacked beside it, which is done once and kept.
     */
    private fun unpack(file: File): File? {
      if (!file.isFile) return null
      if (!file.name.endsWith(".gz")) return file
      val plain = File(file.parentFile, file.name.removeSuffix(".gz"))
      if (plain.isFile && plain.length() > 0) return plain
      return try {
        GZIPInputStream(file.inputStream().buffered()).use { input ->
          FileOutputStream(plain).use { output -> copy(input, output) }
        }
        plain
      } catch (e: Exception) {
        LogUtils.w(TAG, "Cannot unpack the model: %s", e.toString())
        plain.delete()
        null
      }
    }

    private fun copy(input: InputStream, output: FileOutputStream) {
      val buffer = ByteArray(64 * 1024)
      while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        output.write(buffer, 0, read)
      }
    }
  }
}
