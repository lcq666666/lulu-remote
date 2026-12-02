// SPDX-License-Identifier: GPL-3.0-only
// JNI bridge connecting Kotlin StreamActivity to moonlight-common-c + libopus.

#include <jni.h>
#include <android/log.h>
#include <opus.h>
#include <opus_multistream.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "Limelight.h"

#define LOG_TAG "LuluStreamJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static JavaVM* g_vm = NULL;
static pthread_mutex_t g_callback_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g_video_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g_audio_lock = PTHREAD_MUTEX_INITIALIZER;
static jobject g_bridge_callbacks = NULL;

// Cached Java method IDs on com.lulu.remote.stream.MoonlightBridge$NativeCallbacks
static jmethodID g_mid_stage_starting = NULL;
static jmethodID g_mid_stage_complete = NULL;
static jmethodID g_mid_stage_failed = NULL;
static jmethodID g_mid_conn_started = NULL;
static jmethodID g_mid_conn_terminated = NULL;
static jmethodID g_mid_conn_status = NULL;
static jmethodID g_mid_video_setup = NULL;
static jmethodID g_mid_video_start = NULL;
static jmethodID g_mid_video_stop = NULL;
static jmethodID g_mid_video_cleanup = NULL;
static jmethodID g_mid_video_submit = NULL;
static jmethodID g_mid_audio_init = NULL;
static jmethodID g_mid_audio_start = NULL;
static jmethodID g_mid_audio_stop = NULL;
static jmethodID g_mid_audio_cleanup = NULL;
static jmethodID g_mid_audio_play = NULL;

// Opus state owned exclusively by moonlight-common-c audio callbacks
static OpusMSDecoder* g_opus_decoder = NULL;
static int g_opus_channels = 2;
static int g_opus_samples_per_frame = 240;
static opus_int16* g_pcm_buffer = NULL;
static int g_pcm_capacity_samples = 0;

// Reusable scratch buffer for assembling Annex-B decode units
static uint8_t* g_video_scratch = NULL;
static size_t g_video_scratch_cap = 0;

static JNIEnv* attach_current_thread(bool* did_attach) {
    *did_attach = false;
    if (g_vm == NULL) return NULL;
    JNIEnv* env = NULL;
    jint status = (*g_vm)->GetEnv(g_vm, (void**)&env, JNI_VERSION_1_6);
    if (status == JNI_OK) {
        return env;
    }
    if (status == JNI_EDETACHED) {
        if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) == JNI_OK) {
            *did_attach = true;
            return env;
        }
    }
    return NULL;
}

static void detach_if_needed(bool did_attach) {
    if (did_attach && g_vm != NULL) {
        (*g_vm)->DetachCurrentThread(g_vm);
    }
}

static jobject acquire_callbacks_ref(JNIEnv* env) {
    pthread_mutex_lock(&g_callback_lock);
    jobject local = g_bridge_callbacks ? (*env)->NewLocalRef(env, g_bridge_callbacks) : NULL;
    pthread_mutex_unlock(&g_callback_lock);
    return local;
}

static void clear_exception(JNIEnv* env, const char* context) {
    if ((*env)->ExceptionCheck(env)) {
        LOGE("JNI exception in %s", context);
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

// --- Connection listener callbacks -----------------------------------------

static void cl_stage_starting(int stage) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_stage_starting) {
        const char* name = LiGetStageName(stage);
        jstring jname = (*env)->NewStringUTF(env, name ? name : "");
        (*env)->CallVoidMethod(env, cb, g_mid_stage_starting, stage, jname);
        clear_exception(env, "stageStarting");
        (*env)->DeleteLocalRef(env, jname);
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void cl_stage_complete(int stage) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_stage_complete) {
        (*env)->CallVoidMethod(env, cb, g_mid_stage_complete, stage);
        clear_exception(env, "stageComplete");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void cl_stage_failed(int stage, int errorCode) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_stage_failed) {
        const char* name = LiGetStageName(stage);
        jstring jname = (*env)->NewStringUTF(env, name ? name : "");
        (*env)->CallVoidMethod(env, cb, g_mid_stage_failed, stage, jname, errorCode);
        clear_exception(env, "stageFailed");
        (*env)->DeleteLocalRef(env, jname);
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void cl_connection_started(void) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_conn_started) {
        (*env)->CallVoidMethod(env, cb, g_mid_conn_started);
        clear_exception(env, "connectionStarted");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void cl_connection_terminated(int errorCode) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_conn_terminated) {
        (*env)->CallVoidMethod(env, cb, g_mid_conn_terminated, errorCode);
        clear_exception(env, "connectionTerminated");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void cl_connection_status(int status) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_conn_status) {
        (*env)->CallVoidMethod(env, cb, g_mid_conn_status, status);
        clear_exception(env, "connectionStatusUpdate");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void cl_log_message(const char* format, ...) {
    va_list args;
    va_start(args, format);
    __android_log_vprint(ANDROID_LOG_DEBUG, LOG_TAG, format, args);
    va_end(args);
}

// --- Video decoder callbacks -----------------------------------------------

static int dr_setup(int videoFormat, int width, int height, int redrawRate, void* context, int drFlags) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return -1;
    int result = -1;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_video_setup) {
        result = (*env)->CallIntMethod(env, cb, g_mid_video_setup, videoFormat, width, height, redrawRate);
        clear_exception(env, "videoSetup");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
    return result;
}

static void dr_start(void) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_video_start) {
        (*env)->CallVoidMethod(env, cb, g_mid_video_start);
        clear_exception(env, "videoStart");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void dr_stop(void) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_video_stop) {
        (*env)->CallVoidMethod(env, cb, g_mid_video_stop);
        clear_exception(env, "videoStop");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void dr_cleanup(void) {
    pthread_mutex_lock(&g_video_lock);
    free(g_video_scratch);
    g_video_scratch = NULL;
    g_video_scratch_cap = 0;
    pthread_mutex_unlock(&g_video_lock);

    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_video_cleanup) {
        (*env)->CallVoidMethod(env, cb, g_mid_video_cleanup);
        clear_exception(env, "videoCleanup");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static int dr_submit_decode_unit(PDECODE_UNIT decodeUnit) {
    if (!decodeUnit || decodeUnit->fullLength <= 0) {
        return DR_OK;
    }

    pthread_mutex_lock(&g_video_lock);
    size_t needed = (size_t)decodeUnit->fullLength;
    if (needed > g_video_scratch_cap) {
        size_t next_cap = needed + 65536;
        uint8_t* grown = (uint8_t*)realloc(g_video_scratch, next_cap);
        if (!grown) {
            pthread_mutex_unlock(&g_video_lock);
            return DR_NEED_IDR;
        }
        g_video_scratch = grown;
        g_video_scratch_cap = next_cap;
    }

    size_t offset = 0;
    for (PLENTRY entry = decodeUnit->bufferList; entry != NULL; entry = entry->next) {
        if (entry->data && entry->length > 0 && offset + (size_t)entry->length <= needed) {
            memcpy(g_video_scratch + offset, entry->data, (size_t)entry->length);
            offset += (size_t)entry->length;
        }
    }

    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) {
        pthread_mutex_unlock(&g_video_lock);
        return DR_NEED_IDR;
    }
    int result = DR_OK;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_video_submit) {
        jbyteArray array = (*env)->NewByteArray(env, (jsize)offset);
        if (array != NULL) {
            (*env)->SetByteArrayRegion(env, array, 0, (jsize)offset, (const jbyte*)g_video_scratch);
            pthread_mutex_unlock(&g_video_lock);
            result = (*env)->CallIntMethod(
                env,
                cb,
                g_mid_video_submit,
                array,
                (jint)offset,
                (jint)decodeUnit->frameNumber,
                (jint)decodeUnit->frameType,
                (jlong)decodeUnit->presentationTimeUs,
                (jint)decodeUnit->frameHostProcessingLatency
            );
            clear_exception(env, "videoSubmitDecodeUnit");
            (*env)->DeleteLocalRef(env, array);
        } else {
            pthread_mutex_unlock(&g_video_lock);
            result = DR_NEED_IDR;
        }
        (*env)->DeleteLocalRef(env, cb);
    } else {
        pthread_mutex_unlock(&g_video_lock);
    }
    detach_if_needed(attached);
    return result;
}

// --- Audio decoder callbacks (Opus decoded in C -> PCM shorts to Java) -----

static int ar_init(int audioConfiguration, const POPUS_MULTISTREAM_CONFIGURATION opusConfig, void* context, int arFlags) {
    if (!opusConfig) return -1;
    int error = 0;
    g_opus_decoder = opus_multistream_decoder_create(
        opusConfig->sampleRate,
        opusConfig->channelCount,
        opusConfig->streams,
        opusConfig->coupledStreams,
        opusConfig->mapping,
        &error
    );
    if (!g_opus_decoder || error != OPUS_OK) {
        LOGE("opus_multistream_decoder_create failed: %d", error);
        return -1;
    }

    g_opus_channels = opusConfig->channelCount;
    g_opus_samples_per_frame = opusConfig->samplesPerFrame > 0 ? opusConfig->samplesPerFrame : 240;
    // Allow up to 60ms opus frame safety margin (2880 samples/ch at 48kHz)
    int max_per_ch = g_opus_samples_per_frame > 2880 ? g_opus_samples_per_frame : 2880;
    g_pcm_capacity_samples = max_per_ch * g_opus_channels;
    g_pcm_buffer = (opus_int16*)malloc((size_t)g_pcm_capacity_samples * sizeof(opus_int16));
    if (!g_pcm_buffer) {
        opus_multistream_decoder_destroy(g_opus_decoder);
        g_opus_decoder = NULL;
        return -1;
    }

    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return -1;
    int result = -1;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_audio_init) {
        result = (*env)->CallIntMethod(
            env,
            cb,
            g_mid_audio_init,
            opusConfig->sampleRate,
            opusConfig->channelCount,
            g_opus_samples_per_frame
        );
        clear_exception(env, "audioInit");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
    return result;
}

static void ar_start(void) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_audio_start) {
        (*env)->CallVoidMethod(env, cb, g_mid_audio_start);
        clear_exception(env, "audioStart");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void ar_stop(void) {
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_audio_stop) {
        (*env)->CallVoidMethod(env, cb, g_mid_audio_stop);
        clear_exception(env, "audioStop");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void ar_cleanup(void) {
    pthread_mutex_lock(&g_audio_lock);
    if (g_opus_decoder) {
        opus_multistream_decoder_destroy(g_opus_decoder);
        g_opus_decoder = NULL;
    }
    free(g_pcm_buffer);
    g_pcm_buffer = NULL;
    g_pcm_capacity_samples = 0;
    pthread_mutex_unlock(&g_audio_lock);

    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) return;
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_audio_cleanup) {
        (*env)->CallVoidMethod(env, cb, g_mid_audio_cleanup);
        clear_exception(env, "audioCleanup");
        (*env)->DeleteLocalRef(env, cb);
    }
    detach_if_needed(attached);
}

static void ar_decode_and_play(char* sampleData, int sampleLength) {
    pthread_mutex_lock(&g_audio_lock);
    if (!g_opus_decoder || !g_pcm_buffer) {
        pthread_mutex_unlock(&g_audio_lock);
        return;
    }
    int max_frame_size = g_pcm_capacity_samples / (g_opus_channels > 0 ? g_opus_channels : 2);
    int decoded = opus_multistream_decode(
        g_opus_decoder,
        (const unsigned char*)sampleData,
        sampleLength,
        g_pcm_buffer,
        max_frame_size,
        0
    );
    if (decoded <= 0) {
        pthread_mutex_unlock(&g_audio_lock);
        return;
    }

    int total_shorts = decoded * g_opus_channels;
    bool attached = false;
    JNIEnv* env = attach_current_thread(&attached);
    if (!env) {
        pthread_mutex_unlock(&g_audio_lock);
        return;
    }
    jobject cb = acquire_callbacks_ref(env);
    if (cb && g_mid_audio_play) {
        jshortArray pcm = (*env)->NewShortArray(env, total_shorts);
        if (pcm != NULL) {
            (*env)->SetShortArrayRegion(env, pcm, 0, total_shorts, (const jshort*)g_pcm_buffer);
            pthread_mutex_unlock(&g_audio_lock);
            (*env)->CallVoidMethod(env, cb, g_mid_audio_play, pcm, total_shorts);
            clear_exception(env, "audioPlay");
            (*env)->DeleteLocalRef(env, pcm);
        } else {
            pthread_mutex_unlock(&g_audio_lock);
        }
        (*env)->DeleteLocalRef(env, cb);
    } else {
        pthread_mutex_unlock(&g_audio_lock);
    }
    detach_if_needed(attached);
}

static bool is_direct_lan_ipv4(const char* addr) {
    if (!addr) return false;
    unsigned int a = 0, b = 0, c = 0, d = 0;
    if (sscanf(addr, "%u.%u.%u.%u", &a, &b, &c, &d) != 4) return false;
    if (a == 192 && b == 168) return true;
    // Exclude EasyTier's default virtual overlay subnet (10.126.x.x, MTU 1360)
    // so Moonlight uses 1024B packets and remote FEC pacing over the tunnel.
    if (a == 10 && b != 126) return true;
    if (a == 172 && b >= 16 && b <= 31) return true;
    return false;
}

// --- JNI lifecycle & exports -----------------------------------------------

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    g_vm = vm;
    return JNI_VERSION_1_6;
}

static bool cache_callback_methods(JNIEnv* env, jobject callbacks) {
    jclass cls = (*env)->GetObjectClass(env, callbacks);
    if (!cls) return false;

    g_mid_stage_starting = (*env)->GetMethodID(env, cls, "onStageStarting", "(ILjava/lang/String;)V");
    g_mid_stage_complete = (*env)->GetMethodID(env, cls, "onStageComplete", "(I)V");
    g_mid_stage_failed = (*env)->GetMethodID(env, cls, "onStageFailed", "(ILjava/lang/String;I)V");
    g_mid_conn_started = (*env)->GetMethodID(env, cls, "onConnectionStarted", "()V");
    g_mid_conn_terminated = (*env)->GetMethodID(env, cls, "onConnectionTerminated", "(I)V");
    g_mid_conn_status = (*env)->GetMethodID(env, cls, "onConnectionStatusUpdate", "(I)V");
    g_mid_video_setup = (*env)->GetMethodID(env, cls, "onVideoSetup", "(IIII)I");
    g_mid_video_start = (*env)->GetMethodID(env, cls, "onVideoStart", "()V");
    g_mid_video_stop = (*env)->GetMethodID(env, cls, "onVideoStop", "()V");
    g_mid_video_cleanup = (*env)->GetMethodID(env, cls, "onVideoCleanup", "()V");
    g_mid_video_submit = (*env)->GetMethodID(env, cls, "onVideoSubmitDecodeUnit", "([BIIIJI)I");
    g_mid_audio_init = (*env)->GetMethodID(env, cls, "onAudioInit", "(III)I");
    g_mid_audio_start = (*env)->GetMethodID(env, cls, "onAudioStart", "()V");
    g_mid_audio_stop = (*env)->GetMethodID(env, cls, "onAudioStop", "()V");
    g_mid_audio_cleanup = (*env)->GetMethodID(env, cls, "onAudioCleanup", "()V");
    g_mid_audio_play = (*env)->GetMethodID(env, cls, "onAudioPlay", "([SI)V");

    (*env)->DeleteLocalRef(env, cls);
    return g_mid_stage_starting && g_mid_stage_failed && g_mid_conn_started &&
           g_mid_conn_terminated && g_mid_video_setup && g_mid_video_submit &&
           g_mid_audio_init && g_mid_audio_play;
}

JNIEXPORT jstring JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeGetLaunchUrlQueryParameters(JNIEnv* env, jclass clazz) {
    const char* params = LiGetLaunchUrlQueryParameters();
    return (*env)->NewStringUTF(env, params ? params : "");
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeStartConnection(
    JNIEnv* env,
    jclass clazz,
    jstring jaddress,
    jstring jappVersion,
    jstring jgfeVersion,
    jstring jrtspUrl,
    jint serverCodecModeSupport,
    jint width,
    jint height,
    jint fps,
    jint bitrateKbps,
    jint packetSize,
    jint supportedVideoFormats,
    jint clientRefreshRateX100,
    jbyteArray jriKey,
    jint riKeyId,
    jobject callbacks
) {
    if (!callbacks || !jaddress || !jappVersion || !jriKey) return -1;
    if (!cache_callback_methods(env, callbacks)) {
        clear_exception(env, "cache_callback_methods");
        return -2;
    }

    pthread_mutex_lock(&g_callback_lock);
    if (g_bridge_callbacks) {
        (*env)->DeleteGlobalRef(env, g_bridge_callbacks);
    }
    g_bridge_callbacks = (*env)->NewGlobalRef(env, callbacks);
    pthread_mutex_unlock(&g_callback_lock);

    const char* address = (*env)->GetStringUTFChars(env, jaddress, NULL);
    const char* appVersion = (*env)->GetStringUTFChars(env, jappVersion, NULL);
    const char* gfeVersion = jgfeVersion ? (*env)->GetStringUTFChars(env, jgfeVersion, NULL) : NULL;
    const char* rtspUrl = jrtspUrl ? (*env)->GetStringUTFChars(env, jrtspUrl, NULL) : NULL;

    SERVER_INFORMATION serverInfo;
    LiInitializeServerInformation(&serverInfo);
    serverInfo.address = address;
    serverInfo.serverInfoAppVersion = appVersion;
    serverInfo.serverInfoGfeVersion = (gfeVersion && gfeVersion[0] != '\0') ? gfeVersion : NULL;
    serverInfo.rtspSessionUrl = (rtspUrl && rtspUrl[0] != '\0') ? rtspUrl : NULL;
    serverInfo.serverCodecModeSupport = serverCodecModeSupport;

    STREAM_CONFIGURATION streamConfig;
    LiInitializeStreamConfiguration(&streamConfig);
    streamConfig.width = width;
    streamConfig.height = height;
    streamConfig.fps = fps;
    streamConfig.bitrate = bitrateKbps;
    bool directLan = is_direct_lan_ipv4(address);
    streamConfig.packetSize = directLan ? 1392 : (packetSize > 0 ? packetSize : 1024);
    // Explicitly force STREAM_CFG_REMOTE on Tailscale/CGNAT (100.64.x.x) and WAN
    // routes so Sunshine/Moonlight enables remote FEC recovery & pacing instead
    // of misclassifying 100.64.x.x as a lossless Gigabit LAN.
    streamConfig.streamingRemotely = directLan ? STREAM_CFG_LOCAL : STREAM_CFG_REMOTE;
    streamConfig.audioConfiguration = AUDIO_CONFIGURATION_STEREO;
    streamConfig.supportedVideoFormats = supportedVideoFormats;
    streamConfig.clientRefreshRateX100 = clientRefreshRateX100 > 0 ? clientRefreshRateX100 : (fps * 100);
    streamConfig.colorSpace = COLORSPACE_REC_709;
    streamConfig.colorRange = COLOR_RANGE_LIMITED;
    streamConfig.encryptionFlags = ENCFLG_ALL;

    jsize keyLen = (*env)->GetArrayLength(env, jriKey);
    if (keyLen >= 16) {
        (*env)->GetByteArrayRegion(env, jriKey, 0, 16, (jbyte*)streamConfig.remoteInputAesKey);
    }
    memset(streamConfig.remoteInputAesIv, 0, sizeof(streamConfig.remoteInputAesIv));
    uint32_t iv = (uint32_t)riKeyId;
    streamConfig.remoteInputAesIv[0] = (char)((iv >> 24) & 0xFF);
    streamConfig.remoteInputAesIv[1] = (char)((iv >> 16) & 0xFF);
    streamConfig.remoteInputAesIv[2] = (char)((iv >> 8) & 0xFF);
    streamConfig.remoteInputAesIv[3] = (char)(iv & 0xFF);

    CONNECTION_LISTENER_CALLBACKS clCallbacks;
    LiInitializeConnectionCallbacks(&clCallbacks);
    clCallbacks.stageStarting = cl_stage_starting;
    clCallbacks.stageComplete = cl_stage_complete;
    clCallbacks.stageFailed = cl_stage_failed;
    clCallbacks.connectionStarted = cl_connection_started;
    clCallbacks.connectionTerminated = cl_connection_terminated;
    clCallbacks.connectionStatusUpdate = cl_connection_status;
    clCallbacks.logMessage = cl_log_message;

    DECODER_RENDERER_CALLBACKS drCallbacks;
    LiInitializeVideoCallbacks(&drCallbacks);
    drCallbacks.setup = dr_setup;
    drCallbacks.start = dr_start;
    drCallbacks.stop = dr_stop;
    drCallbacks.cleanup = dr_cleanup;
    drCallbacks.submitDecodeUnit = dr_submit_decode_unit;
    drCallbacks.capabilities = CAPABILITY_DIRECT_SUBMIT;

    AUDIO_RENDERER_CALLBACKS arCallbacks;
    LiInitializeAudioCallbacks(&arCallbacks);
    arCallbacks.init = ar_init;
    arCallbacks.start = ar_start;
    arCallbacks.stop = ar_stop;
    arCallbacks.cleanup = ar_cleanup;
    arCallbacks.decodeAndPlaySample = ar_decode_and_play;
    arCallbacks.capabilities = CAPABILITY_SUPPORTS_ARBITRARY_AUDIO_DURATION;

    int err = LiStartConnection(
        &serverInfo,
        &streamConfig,
        &clCallbacks,
        &drCallbacks,
        &arCallbacks,
        NULL,
        0,
        NULL,
        0
    );

    (*env)->ReleaseStringUTFChars(env, jaddress, address);
    (*env)->ReleaseStringUTFChars(env, jappVersion, appVersion);
    if (gfeVersion) (*env)->ReleaseStringUTFChars(env, jgfeVersion, gfeVersion);
    if (rtspUrl) (*env)->ReleaseStringUTFChars(env, jrtspUrl, rtspUrl);

    return err;
}

JNIEXPORT void JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeStopConnection(JNIEnv* env, jclass clazz) {
    LiStopConnection();
    pthread_mutex_lock(&g_callback_lock);
    if (g_bridge_callbacks) {
        (*env)->DeleteGlobalRef(env, g_bridge_callbacks);
        g_bridge_callbacks = NULL;
    }
    pthread_mutex_unlock(&g_callback_lock);
}

JNIEXPORT void JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeInterruptConnection(JNIEnv* env, jclass clazz) {
    LiInterruptConnection();
}

JNIEXPORT void JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeRequestIdrFrame(JNIEnv* env, jclass clazz) {
    LiRequestIdrFrame();
}

JNIEXPORT jlongArray JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeGetStats(JNIEnv* env, jclass clazz) {
    uint32_t rtt = 0, rttVar = 0;
    bool hasRtt = LiGetEstimatedRttInfo(&rtt, &rttVar);
    RTP_VIDEO_STATS vstats;
    memset(&vstats, 0, sizeof(vstats));
    LiGetRTPVideoStats(&vstats);
    RTP_AUDIO_STATS astats;
    memset(&astats, 0, sizeof(astats));
    LiGetRTPAudioStats(&astats);
    uint32_t features = LiGetHostFeatureFlags();

    jlong values[7] = {
        hasRtt ? (jlong)rtt : -1,
        hasRtt ? (jlong)rttVar : -1,
        (jlong)vstats.packetCountVideo,
        (jlong)vstats.packetCountFecRecovered,
        (jlong)vstats.packetCountFecFailed,
        (jlong)astats.packetCountAudio,
        (jlong)features
    };
    jlongArray out = (*env)->NewLongArray(env, 7);
    if (out) {
        (*env)->SetLongArrayRegion(env, out, 0, 7, values);
    }
    return out;
}

// --- Input passthrough exports ---------------------------------------------

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendMouseMove(JNIEnv* env, jclass clazz, jshort dx, jshort dy) {
    return LiSendMouseMoveEvent(dx, dy);
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendMousePosition(
    JNIEnv* env, jclass clazz, jshort x, jshort y, jshort refW, jshort refH) {
    return LiSendMousePositionEvent(x, y, refW, refH);
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendMouseMoveAsPosition(
    JNIEnv* env, jclass clazz, jshort dx, jshort dy, jshort refW, jshort refH) {
    return LiSendMouseMoveAsMousePositionEvent(dx, dy, refW, refH);
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendMouseButton(JNIEnv* env, jclass clazz, jbyte action, jint button) {
    return LiSendMouseButtonEvent((char)action, (int)button);
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendHighResScroll(JNIEnv* env, jclass clazz, jshort amount) {
    return LiSendHighResScrollEvent(amount);
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendHighResHScroll(JNIEnv* env, jclass clazz, jshort amount) {
    return LiSendHighResHScrollEvent(amount);
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendKeyboardEvent2(
    JNIEnv* env, jclass clazz, jshort keyCode, jbyte action, jbyte modifiers, jbyte flags) {
    return LiSendKeyboardEvent2(keyCode, (char)action, (char)modifiers, (char)flags);
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendUtf8Text(JNIEnv* env, jclass clazz, jbyteArray jtext) {
    if (!jtext) return -1;
    jsize len = (*env)->GetArrayLength(env, jtext);
    if (len <= 0) return 0;
    jbyte* bytes = (*env)->GetByteArrayElements(env, jtext, NULL);
    if (!bytes) return -1;
    int res = LiSendUtf8TextEvent((const char*)bytes, (unsigned int)len);
    (*env)->ReleaseByteArrayElements(env, jtext, bytes, JNI_ABORT);
    return res;
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendTouchEvent(
    JNIEnv* env,
    jclass clazz,
    jbyte eventType,
    jint pointerId,
    jfloat x,
    jfloat y,
    jfloat pressure,
    jfloat major,
    jfloat minor,
    jint rotation
) {
    return LiSendTouchEvent(
        (uint8_t)eventType,
        (uint32_t)pointerId,
        x,
        y,
        pressure,
        major,
        minor,
        (uint16_t)rotation
    );
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendPenEvent(
    JNIEnv* env,
    jclass clazz,
    jbyte eventType,
    jbyte toolType,
    jbyte penButtons,
    jfloat x,
    jfloat y,
    jfloat pressure,
    jfloat major,
    jfloat minor,
    jint rotation,
    jbyte tilt
) {
    return LiSendPenEvent(
        (uint8_t)eventType,
        (uint8_t)toolType,
        (uint8_t)penButtons,
        x,
        y,
        pressure,
        major,
        minor,
        (uint16_t)rotation,
        (uint8_t)tilt
    );
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeSendControllerEvent(
    JNIEnv* env,
    jclass clazz,
    jint controllerNumber,
    jint activeMask,
    jint buttonFlags,
    jint leftTrigger,
    jint rightTrigger,
    jshort leftStickX,
    jshort leftStickY,
    jshort rightStickX,
    jshort rightStickY
) {
    return LiSendMultiControllerEvent(
        (uint8_t)controllerNumber,
        (uint16_t)activeMask,
        buttonFlags,
        (unsigned char)(leftTrigger & 0xFF),
        (unsigned char)(rightTrigger & 0xFF),
        leftStickX,
        leftStickY,
        rightStickX,
        rightStickY
    );
}

// --- M5.2 Microphone Opus encoder exports (reuses embedded libopus) --------

JNIEXPORT jlong JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeMicEncoderCreate(
    JNIEnv* env,
    jclass clazz,
    jint sampleRate,
    jint channels,
    jint bitrateBps
) {
    int err = OPUS_OK;
    OpusEncoder* enc = opus_encoder_create(
        sampleRate > 0 ? sampleRate : 48000,
        channels == 2 ? 2 : 1,
        OPUS_APPLICATION_VOIP,
        &err
    );
    if (!enc || err != OPUS_OK) {
        LOGE("opus_encoder_create failed: %d", err);
        return 0;
    }
    opus_encoder_ctl(enc, OPUS_SET_BITRATE(bitrateBps > 0 ? bitrateBps : 32000));
    opus_encoder_ctl(enc, OPUS_SET_INBAND_FEC(1));
    opus_encoder_ctl(enc, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    return (jlong)(intptr_t)enc;
}

JNIEXPORT jint JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeMicEncoderEncode(
    JNIEnv* env,
    jclass clazz,
    jlong handle,
    jshortArray jpcm,
    jint frameSamples,
    jbyteArray jout
) {
    OpusEncoder* enc = (OpusEncoder*)(intptr_t)handle;
    if (!enc || !jpcm || !jout || frameSamples <= 0) return -1;
    jsize outCap = (*env)->GetArrayLength(env, jout);
    if (outCap <= 0) return -1;
    jshort* pcm = (*env)->GetShortArrayElements(env, jpcm, NULL);
    jbyte* out = (*env)->GetByteArrayElements(env, jout, NULL);
    if (!pcm || !out) {
        if (pcm) (*env)->ReleaseShortArrayElements(env, jpcm, pcm, JNI_ABORT);
        if (out) (*env)->ReleaseByteArrayElements(env, jout, out, JNI_ABORT);
        return -1;
    }
    int encoded = opus_encode(
        enc,
        (const opus_int16*)pcm,
        (int)frameSamples,
        (unsigned char*)out,
        (opus_int32)outCap
    );
    (*env)->ReleaseShortArrayElements(env, jpcm, pcm, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, jout, out, encoded > 0 ? 0 : JNI_ABORT);
    return (jint)encoded;
}

JNIEXPORT void JNICALL
Java_com_lulu_remote_stream_MoonlightBridge_nativeMicEncoderDestroy(
    JNIEnv* env,
    jclass clazz,
    jlong handle
) {
    OpusEncoder* enc = (OpusEncoder*)(intptr_t)handle;
    if (enc) {
        opus_encoder_destroy(enc);
    }
}
