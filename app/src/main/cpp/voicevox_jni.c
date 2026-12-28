/*
 * VOICEVOX CORE (C API) への JNI ブリッジ。
 *
 * Java API の AAR は配布されていないため、C API に直接つなぐ。
 * 呼び出しは Kotlin 側 (VoicevoxEngine) で直列化される前提で、
 * ここではスレッド同期を持たない。
 *
 * 状態はプロセス内に1つだけ持つ:
 *   ONNX Runtime（load_once で一度だけ）→ OpenJTalk 辞書 →
 *   Synthesizer → 読み込み中の音声モデル（.vvm）1つ。
 */
#include <jni.h>
#include <stdlib.h>
#include <string.h>

#include "voicevox_core.h"

static const struct VoicevoxOnnxruntime *g_onnxruntime = NULL;
static struct OpenJtalkRc *g_open_jtalk = NULL;
static struct VoicevoxSynthesizer *g_synthesizer = NULL;
static struct VoicevoxVoiceModelFile *g_model_file = NULL;
static uint8_t g_model_id[16];
static int g_model_loaded = 0;
static VoicevoxResultCode g_last_result = VOICEVOX_RESULT_OK;

/* UTF-8 バイト列をヌル終端文字列にコピーする（呼び出し側で free）。
 * テキストは GetStringUTFChars（修正UTF-8）では絵文字等の
 * サロゲートペア文字が壊れるため、Kotlin 側から標準UTF-8の
 * バイト列で受け取る。失敗時は NULL。 */
static char *utf8_bytes_to_c_string(JNIEnv *env, jbyteArray bytes) {
    if (bytes == NULL) return NULL;
    jsize length = (*env)->GetArrayLength(env, bytes);
    char *out = (char *) malloc((size_t) length + 1);
    if (out == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, bytes, 0, length, (jbyte *) out);
    out[length] = '\0';
    return out;
}

/* ヌル終端文字列をバイト列にして返す。 */
static jbyteArray c_string_to_bytes(JNIEnv *env, const char *text) {
    jsize length = (jsize) strlen(text);
    jbyteArray out = (*env)->NewByteArray(env, length);
    if (out != NULL) {
        (*env)->SetByteArrayRegion(env, out, 0, length, (const jbyte *) text);
    }
    return out;
}

/* 初期化。onnxruntime_path は libvoicevox_onnxruntime.so の実ファイルパス、
 * dict_dir は OpenJTalk 辞書ディレクトリ。既に初期化済みなら何もしない。 */
JNIEXPORT jint JNICALL
Java_jp_muse_tateyomi_VoicevoxNative_nativeInit(JNIEnv *env, jobject thiz,
                                                jstring onnxruntime_path,
                                                jstring dict_dir) {
    if (g_synthesizer != NULL) {
        g_last_result = VOICEVOX_RESULT_OK;
        return VOICEVOX_RESULT_OK;
    }
    const char *ort_path = (*env)->GetStringUTFChars(env, onnxruntime_path, NULL);
    const char *dic = (*env)->GetStringUTFChars(env, dict_dir, NULL);
    if (ort_path == NULL || dic == NULL) {
        if (ort_path != NULL) (*env)->ReleaseStringUTFChars(env, onnxruntime_path, ort_path);
        if (dic != NULL) (*env)->ReleaseStringUTFChars(env, dict_dir, dic);
        g_last_result = VOICEVOX_RESULT_INVALID_UTF8_INPUT_ERROR;
        return g_last_result;
    }
    VoicevoxResultCode result = VOICEVOX_RESULT_OK;

    if (g_onnxruntime == NULL) {
        struct VoicevoxLoadOnnxruntimeOptions options =
            voicevox_make_default_load_onnxruntime_options();
        options.filename = ort_path;
        result = voicevox_onnxruntime_load_once(options, &g_onnxruntime);
    }
    if (result == VOICEVOX_RESULT_OK && g_open_jtalk == NULL) {
        result = voicevox_open_jtalk_rc_new(dic, &g_open_jtalk);
    }
    if (result == VOICEVOX_RESULT_OK) {
        struct VoicevoxInitializeOptions options =
            voicevox_make_default_initialize_options();
        result = voicevox_synthesizer_new(g_onnxruntime, g_open_jtalk, options,
                                          &g_synthesizer);
    }
    (*env)->ReleaseStringUTFChars(env, onnxruntime_path, ort_path);
    (*env)->ReleaseStringUTFChars(env, dict_dir, dic);
    g_last_result = result;
    return result;
}

/* 音声モデル（.vvm）を読み込む。別のモデルが読み込み済みなら先に外す。 */
JNIEXPORT jint JNICALL
Java_jp_muse_tateyomi_VoicevoxNative_nativeLoadModel(JNIEnv *env, jobject thiz,
                                                     jstring path) {
    if (g_synthesizer == NULL) {
        g_last_result = VOICEVOX_RESULT_NOT_LOADED_OPENJTALK_DICT_ERROR;
        return g_last_result;
    }
    const char *model_path = (*env)->GetStringUTFChars(env, path, NULL);
    if (model_path == NULL) {
        g_last_result = VOICEVOX_RESULT_INVALID_UTF8_INPUT_ERROR;
        return g_last_result;
    }
    struct VoicevoxVoiceModelFile *model = NULL;
    VoicevoxResultCode result = voicevox_voice_model_file_open(model_path, &model);
    (*env)->ReleaseStringUTFChars(env, path, model_path);
    if (result != VOICEVOX_RESULT_OK) {
        g_last_result = result;
        return result;
    }
    uint8_t model_id[16];
    voicevox_voice_model_file_id(model, &model_id);
    if (g_model_loaded && memcmp(model_id, g_model_id, 16) == 0) {
        /* 同じモデルが既に読み込み済み。 */
        voicevox_voice_model_file_delete(model);
        g_last_result = VOICEVOX_RESULT_OK;
        return VOICEVOX_RESULT_OK;
    }
    if (g_model_loaded) {
        voicevox_synthesizer_unload_voice_model(g_synthesizer, &g_model_id);
        g_model_loaded = 0;
    }
    if (g_model_file != NULL) {
        voicevox_voice_model_file_delete(g_model_file);
        g_model_file = NULL;
    }
    struct VoicevoxLoadVoiceModelOptions options =
        voicevox_make_default_load_voice_model_options();
    result = voicevox_synthesizer_load_voice_model(g_synthesizer, model, options);
    if (result == VOICEVOX_RESULT_OK) {
        g_model_file = model;
        memcpy(g_model_id, model_id, 16);
        g_model_loaded = 1;
    } else {
        voicevox_voice_model_file_delete(model);
    }
    g_last_result = result;
    return result;
}

/* 読み込み中のモデルを外す（削除前に呼ぶ）。 */
JNIEXPORT jint JNICALL
Java_jp_muse_tateyomi_VoicevoxNative_nativeUnloadModel(JNIEnv *env, jobject thiz) {
    VoicevoxResultCode result = VOICEVOX_RESULT_OK;
    if (g_synthesizer != NULL && g_model_loaded) {
        result = voicevox_synthesizer_unload_voice_model(g_synthesizer, &g_model_id);
        g_model_loaded = 0;
    }
    if (g_model_file != NULL) {
        voicevox_voice_model_file_delete(g_model_file);
        g_model_file = NULL;
    }
    g_last_result = result;
    return result;
}

/* テキスト（UTF-8バイト列）から AudioQuery JSON（UTF-8バイト列）を作る。
 * 失敗時は NULL。 */
JNIEXPORT jbyteArray JNICALL
Java_jp_muse_tateyomi_VoicevoxNative_nativeCreateAudioQuery(JNIEnv *env, jobject thiz,
                                                            jbyteArray text_utf8,
                                                            jint style_id) {
    if (g_synthesizer == NULL) return NULL;
    char *utf8 = utf8_bytes_to_c_string(env, text_utf8);
    if (utf8 == NULL) {
        g_last_result = VOICEVOX_RESULT_INVALID_UTF8_INPUT_ERROR;
        return NULL;
    }
    char *json = NULL;
    VoicevoxResultCode result = voicevox_synthesizer_create_audio_query(
        g_synthesizer, utf8, (VoicevoxStyleId) style_id, &json);
    free(utf8);
    g_last_result = result;
    if (result != VOICEVOX_RESULT_OK || json == NULL) return NULL;
    jbyteArray out = c_string_to_bytes(env, json);
    voicevox_string_free(json);
    return out;
}

/* AudioQuery JSON（UTF-8バイト列）から WAV バイト列を合成する。失敗時は NULL。 */
JNIEXPORT jbyteArray JNICALL
Java_jp_muse_tateyomi_VoicevoxNative_nativeSynthesis(JNIEnv *env, jobject thiz,
                                                     jbyteArray audio_query_json_utf8,
                                                     jint style_id) {
    if (g_synthesizer == NULL) return NULL;
    char *json = utf8_bytes_to_c_string(env, audio_query_json_utf8);
    if (json == NULL) {
        g_last_result = VOICEVOX_RESULT_INVALID_UTF8_INPUT_ERROR;
        return NULL;
    }
    struct VoicevoxSynthesisOptions options =
        voicevox_make_default_synthesis_options();
    uintptr_t wav_length = 0;
    uint8_t *wav = NULL;
    VoicevoxResultCode result = voicevox_synthesizer_synthesis(
        g_synthesizer, json, (VoicevoxStyleId) style_id, options, &wav_length, &wav);
    free(json);
    g_last_result = result;
    if (result != VOICEVOX_RESULT_OK || wav == NULL) return NULL;
    jbyteArray out = (*env)->NewByteArray(env, (jsize) wav_length);
    if (out != NULL) {
        (*env)->SetByteArrayRegion(env, out, 0, (jsize) wav_length, (const jbyte *) wav);
    }
    voicevox_bytes_free(wav);
    return out;
}

/* 直近の失敗理由（日本語メッセージ）。 */
JNIEXPORT jstring JNICALL
Java_jp_muse_tateyomi_VoicevoxNative_nativeLastError(JNIEnv *env, jobject thiz) {
    const char *message = voicevox_error_result_to_message(g_last_result);
    return (*env)->NewStringUTF(env, message != NULL ? message : "");
}

/* VOICEVOX CORE のバージョン文字列。 */
JNIEXPORT jstring JNICALL
Java_jp_muse_tateyomi_VoicevoxNative_nativeVersion(JNIEnv *env, jobject thiz) {
    return (*env)->NewStringUTF(env, voicevox_get_version());
}
