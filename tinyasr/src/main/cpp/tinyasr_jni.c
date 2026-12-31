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

// The bridge between SandFly's dictation and TinyASR's C library. It does as little as possible:
// load the model files, push the samples of one recording, and hand the JSON pieces back as text.

#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "tinyasr.h"

// The reason the last call on this thread failed, for the Java side to report.
static __thread char last_error[512];

static void set_error(const char *message) {
  if (message == NULL) message = "";
  strncpy(last_error, message, sizeof last_error - 1);
  last_error[sizeof last_error - 1] = '\0';
}

static char *copy_string(JNIEnv *env, jstring value) {
  if (value == NULL) return NULL;
  const char *chars = (*env)->GetStringUTFChars(env, value, NULL);
  if (chars == NULL) return NULL;
  char *copy = strdup(chars);
  (*env)->ReleaseStringUTFChars(env, value, chars);
  return copy;
}

JNIEXPORT jstring JNICALL
Java_io_github_aaron_1gh_sandfly_tinyasr_NativeTinyAsr_lastError(JNIEnv *env, jclass clazz) {
  return (*env)->NewStringUTF(env, last_error);
}

JNIEXPORT jlong JNICALL
Java_io_github_aaron_1gh_sandfly_tinyasr_NativeTinyAsr_load(JNIEnv *env, jclass clazz, jstring asr_path,
                                                            jstring vad_path) {
  char *asr = copy_string(env, asr_path);
  char *vad = copy_string(env, vad_path);
  char error[512];
  error[0] = '\0';
  tinyasr_models *models = tinyasr_load_file(asr, vad, error, sizeof error);
  free(asr);
  free(vad);
  if (models == NULL) set_error(error);
  return (jlong) (intptr_t) models;
}

JNIEXPORT void JNICALL
Java_io_github_aaron_1gh_sandfly_tinyasr_NativeTinyAsr_free(JNIEnv *env, jclass clazz, jlong handle) {
  tinyasr_free((tinyasr_models *) (intptr_t) handle);
}

JNIEXPORT void JNICALL
Java_io_github_aaron_1gh_sandfly_tinyasr_NativeTinyAsr_setThreads(JNIEnv *env, jclass clazz, jlong handle,
                                                                  jint threads) {
  tinyasr_set_threads((tinyasr_models *) (intptr_t) handle, (uint32_t) threads);
}

// The model's languages, comma separated, in its own order.
JNIEXPORT jstring JNICALL
Java_io_github_aaron_1gh_sandfly_tinyasr_NativeTinyAsr_languages(JNIEnv *env, jclass clazz, jlong handle) {
  tinyasr_models *models = (tinyasr_models *) (intptr_t) handle;
  uint32_t count = tinyasr_lang_count(models);
  size_t length = 1;
  for (uint32_t i = 0; i < count; i++) {
    const char *code = tinyasr_lang(models, i);
    length += (code == NULL ? 0 : strlen(code)) + 1;
  }
  char *joined = malloc(length);
  if (joined == NULL) return NULL;
  joined[0] = '\0';
  for (uint32_t i = 0; i < count; i++) {
    const char *code = tinyasr_lang(models, i);
    if (code == NULL) continue;
    if (joined[0] != '\0') strncat(joined, ",", length - strlen(joined) - 1);
    strncat(joined, code, length - strlen(joined) - 1);
  }
  jstring result = (*env)->NewStringUTF(env, joined);
  free(joined);
  return result;
}

/*
 * Transcribes one recording of mono 16 kHz samples in [-1, 1] and returns what TinyASR says, one JSON
 * array of pieces per line, the same arrays tinyasr_file_next gives. Parsing them is left to Java.
 */
JNIEXPORT jstring JNICALL
Java_io_github_aaron_1gh_sandfly_tinyasr_NativeTinyAsr_transcribe(JNIEnv *env, jclass clazz, jlong handle,
                                                                  jfloatArray samples, jstring language,
                                                                  jint beam) {
  tinyasr_models *models = (tinyasr_models *) (intptr_t) handle;
  if (models == NULL) return NULL;
  char *lang = copy_string(env, language);
  char error[256];
  error[0] = '\0';
  tinyasr_file *file = tinyasr_file_new(models, lang, (uint32_t) beam, error, sizeof error);
  free(lang);
  if (file == NULL) {
    set_error(error[0] != '\0' ? error : "TinyASR refused the language or the model");
    return NULL;
  }
  jsize length = (*env)->GetArrayLength(env, samples);
  jfloat *pcm = (*env)->GetFloatArrayElements(env, samples, NULL);
  if (pcm != NULL) {
    tinyasr_file_push(file, pcm, (size_t) length);
    (*env)->ReleaseFloatArrayElements(env, samples, pcm, JNI_ABORT);
  }
  tinyasr_file_finish(file);

  size_t capacity = 1024;
  size_t used = 0;
  char *all = malloc(capacity);
  if (all != NULL) all[0] = '\0';
  const char *piece;
  while ((piece = tinyasr_file_next(file)) != NULL) {
    size_t piece_length = strlen(piece);
    if (all == NULL) break;
    if (used + piece_length + 2 > capacity) {
      while (used + piece_length + 2 > capacity) capacity *= 2;
      char *bigger = realloc(all, capacity);
      if (bigger == NULL) {
        free(all);
        all = NULL;
        break;
      }
      all = bigger;
    }
    if (used != 0) all[used++] = '\n';
    memcpy(all + used, piece, piece_length);
    used += piece_length;
    all[used] = '\0';
  }
  tinyasr_file_free(file);
  jstring result = all == NULL ? NULL : (*env)->NewStringUTF(env, all);
  free(all);
  return result;
}
