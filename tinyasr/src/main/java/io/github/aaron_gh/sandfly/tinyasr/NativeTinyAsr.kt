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

/**
 * The TinyASR C library, through the bridge in src/main/cpp/tinyasr_jni.c.
 *
 * The library is only in builds whose ABI it was compiled for. [isAvailable] is false elsewhere, and
 * the engine is then simply not offered, rather than failing when it is chosen.
 */
object NativeTinyAsr {

  /** Whether this build carries the TinyASR library for its ABI. */
  @JvmField val isAvailable: Boolean =
    try {
      System.loadLibrary("tinyasr_jni")
      true
    } catch (e: UnsatisfiedLinkError) {
      false
    }

  /** Loads the recognizer and its voice activity model, or returns 0 and sets [lastError]. */
  @JvmStatic external fun load(asrPath: String, vadPath: String): Long

  @JvmStatic external fun free(handle: Long)

  @JvmStatic external fun setThreads(handle: Long, threads: Int)

  /** The model's languages, comma separated, in its own order. */
  @JvmStatic external fun languages(handle: Long): String?

  /**
   * Transcribes mono 16 kHz samples in [-1, 1] and returns one JSON array of pieces per line, or null
   * when it could not, with the reason in [lastError].
   */
  @JvmStatic external fun transcribe(handle: Long, samples: FloatArray, language: String, beam: Int): String?

  /** The reason the last call on this thread failed. */
  @JvmStatic external fun lastError(): String?
}
