#include <jni.h>
#include <stdint.h>
#include <stddef.h>
#include <opus.h>

enum { RATE = 48000, FRAME = 960, MAX_PACKET = 1275, BITRATE = 24000 };

/* Handles are privately owned by a single Kotlin audio worker and destroyed
 * only after that worker exits. No native pointer crosses the network. */
static jlong as_handle(void *p) { return (jlong)(intptr_t)p; }
static OpusEncoder *enc_ptr(jlong h) { return (OpusEncoder *)(intptr_t)h; }
static OpusDecoder *dec_ptr(jlong h) { return (OpusDecoder *)(intptr_t)h; }

JNIEXPORT jstring JNICALL Java_com_ridermesh_lab_audio_NativeOpusBridge_version
  (JNIEnv *env, jclass cls) {
    (void)cls;
    return (*env)->NewStringUTF(env, opus_get_version_string());
}
JNIEXPORT jlong JNICALL Java_com_ridermesh_lab_audio_NativeOpusBridge_createEncoder
  (JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    int err;
    OpusEncoder *enc = opus_encoder_create(RATE, 1, OPUS_APPLICATION_VOIP, &err);
    if (enc == NULL || err != OPUS_OK) {
        if (enc != NULL) opus_encoder_destroy(enc);
        return 0;
    }
    /* Fixed 20ms input, mono, target bitrate, no speech clipping via DTX. */
    if (opus_encoder_ctl(enc, OPUS_SET_BITRATE(BITRATE)) != OPUS_OK ||
        opus_encoder_ctl(enc, OPUS_SET_COMPLEXITY(5)) != OPUS_OK ||
        opus_encoder_ctl(enc, OPUS_SET_DTX(0)) != OPUS_OK ||
        opus_encoder_ctl(enc, OPUS_SET_PACKET_LOSS_PERC(10)) != OPUS_OK ||
        opus_encoder_ctl(enc, OPUS_SET_INBAND_FEC(1)) != OPUS_OK) {
        opus_encoder_destroy(enc);
        return 0;
    }
    return as_handle(enc);
}
JNIEXPORT jlong JNICALL Java_com_ridermesh_lab_audio_NativeOpusBridge_createDecoder
  (JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    int err;
    OpusDecoder *dec = opus_decoder_create(RATE, 1, &err);
    if (dec == NULL || err != OPUS_OK) {
        if (dec != NULL) opus_decoder_destroy(dec);
        return 0;
    }
    return as_handle(dec);
}
JNIEXPORT jint JNICALL Java_com_ridermesh_lab_audio_NativeOpusBridge_setBitrate
  (JNIEnv *env, jclass cls, jlong handle, jint bitrate) {
    (void)env; (void)cls;
    if (handle == 0 || (bitrate != 12000 && bitrate != 16000 && bitrate != 24000)) return OPUS_BAD_ARG;
    return opus_encoder_ctl(enc_ptr(handle), OPUS_SET_BITRATE(bitrate));
}
JNIEXPORT jint JNICALL Java_com_ridermesh_lab_audio_NativeOpusBridge_encode
  (JNIEnv *env, jclass cls, jlong handle, jshortArray pcm, jbyteArray packet) {
    (void)cls;
    if (handle == 0 || pcm == NULL || packet == NULL ||
        (*env)->GetArrayLength(env, pcm) != FRAME ||
        (*env)->GetArrayLength(env, packet) < MAX_PACKET) return OPUS_BAD_ARG;
    jshort raw[FRAME];
    opus_int16 audio[FRAME];
    unsigned char encoded[MAX_PACKET];
    (*env)->GetShortArrayRegion(env, pcm, 0, FRAME, raw);
    if ((*env)->ExceptionCheck(env)) return OPUS_INTERNAL_ERROR;
    for (int i = 0; i < FRAME; ++i) audio[i] = (opus_int16)raw[i];
    int n = opus_encode(enc_ptr(handle), audio, FRAME, encoded, MAX_PACKET);
    if (n > 0) {
        (*env)->SetByteArrayRegion(env, packet, 0, n, (const jbyte *)encoded);
        if ((*env)->ExceptionCheck(env)) return OPUS_INTERNAL_ERROR;
    }
    return n;
}
JNIEXPORT jint JNICALL Java_com_ridermesh_lab_audio_NativeOpusBridge_decode
  (JNIEnv *env, jclass cls, jlong handle, jbyteArray packet, jshortArray pcm, jboolean fec) {
    (void)cls;
    if (handle == 0 || pcm == NULL || (*env)->GetArrayLength(env, pcm) != FRAME) return OPUS_BAD_ARG;
    unsigned char encoded[MAX_PACKET];
    opus_int16 audio[FRAME];
    int len = 0;
    if (packet != NULL) {
        len = (*env)->GetArrayLength(env, packet);
        if (len < 1 || len > MAX_PACKET) return OPUS_BAD_ARG;
        (*env)->GetByteArrayRegion(env, packet, 0, len, (jbyte *)encoded);
        if ((*env)->ExceptionCheck(env)) return OPUS_INTERNAL_ERROR;
        /* Reject packets that do not represent exactly one mono 20ms frame. */
        if (opus_packet_get_nb_channels(encoded) != 1 ||
            opus_packet_get_nb_samples(encoded, len, RATE) != FRAME) return OPUS_INVALID_PACKET;
    }
    int n = opus_decode(dec_ptr(handle), packet == NULL ? NULL : encoded, len, audio, FRAME, (fec && packet != NULL) ? 1 : 0);
    if (n == FRAME) {
        jshort raw[FRAME];
        for (int i = 0; i < FRAME; ++i) raw[i] = (jshort)audio[i];
        (*env)->SetShortArrayRegion(env, pcm, 0, FRAME, raw);
        if ((*env)->ExceptionCheck(env)) return OPUS_INTERNAL_ERROR;
    }
    return n;
}
JNIEXPORT jint JNICALL Java_com_ridermesh_lab_audio_NativeOpusBridge_resetDecoder
  (JNIEnv *env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    return handle == 0 ? OPUS_BAD_ARG : opus_decoder_ctl(dec_ptr(handle), OPUS_RESET_STATE);
}
JNIEXPORT void JNICALL Java_com_ridermesh_lab_audio_NativeOpusBridge_destroyEncoder
  (JNIEnv *env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    if (handle != 0) opus_encoder_destroy(enc_ptr(handle));
}
JNIEXPORT void JNICALL Java_com_ridermesh_lab_audio_NativeOpusBridge_destroyDecoder
  (JNIEnv *env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    if (handle != 0) opus_decoder_destroy(dec_ptr(handle));
}
