#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <inttypes.h>
#include <android/log.h>
#include <openssl/curve25519.h>
#include <openssl/hkdf.h>
#include <openssl/evp.h>

#define LOG_TAG "PerfCatAdbPair"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static const uint8_t kClientName[] = "adb pair client";
static const uint8_t kServerName[] = "adb pair server";
#define kHkdfKeyLength 16

typedef struct {
    SPAKE2_CTX *spake2_ctx;
    uint8_t key[SPAKE2_MAX_MSG_SIZE];
    size_t key_size;
    EVP_AEAD_CTX *aes_ctx;
    uint64_t dec_sequence;
    uint64_t enc_sequence;
} PairingContextNative;

static jlong JNICALL PairingContext_Constructor(JNIEnv *env, jclass clazz, jboolean isClient, jbyteArray jPassword) {
    (void)clazz;
    enum spake2_role_t spake_role;
    const uint8_t *my_name;
    const uint8_t *their_name;
    size_t my_len;
    size_t their_len;

    if (isClient) {
        spake_role = spake2_role_alice;
        my_name = kClientName;
        my_len = sizeof(kClientName);
        their_name = kServerName;
        their_len = sizeof(kServerName);
    } else {
        spake_role = spake2_role_bob;
        my_name = kServerName;
        my_len = sizeof(kServerName);
        their_name = kClientName;
        their_len = sizeof(kClientName);
    }

    SPAKE2_CTX *spake2_ctx = SPAKE2_CTX_new(spake_role, my_name, my_len, their_name, their_len);
    if (spake2_ctx == NULL) {
        LOGE("Unable to create SPAKE2 context");
        return 0;
    }

    jsize pswd_size = (*env)->GetArrayLength(env, jPassword);
    jbyte *pswd = (*env)->GetByteArrayElements(env, jPassword, NULL);
    if (pswd == NULL) {
        SPAKE2_CTX_free(spake2_ctx);
        return 0;
    }

    size_t key_size = 0;
    uint8_t key[SPAKE2_MAX_MSG_SIZE];
    memset(key, 0, sizeof(key));
    int status = SPAKE2_generate_msg(spake2_ctx, key, &key_size, SPAKE2_MAX_MSG_SIZE,
                                     (const uint8_t *)pswd, (size_t)pswd_size);
    (*env)->ReleaseByteArrayElements(env, jPassword, pswd, JNI_ABORT);

    if (status != 1 || key_size == 0) {
        LOGE("Unable to generate SPAKE2 public message");
        SPAKE2_CTX_free(spake2_ctx);
        return 0;
    }

    PairingContextNative *ctx = (PairingContextNative *)calloc(1, sizeof(PairingContextNative));
    if (ctx == NULL) {
        SPAKE2_CTX_free(spake2_ctx);
        return 0;
    }
    ctx->spake2_ctx = spake2_ctx;
    memcpy(ctx->key, key, key_size);
    ctx->key_size = key_size;
    return (jlong)(intptr_t)ctx;
}

static jbyteArray JNICALL PairingContext_Msg(JNIEnv *env, jobject obj, jlong ptr) {
    (void)obj;
    PairingContextNative *ctx = (PairingContextNative *)(intptr_t)ptr;
    if (ctx == NULL) return NULL;
    jbyteArray out = (*env)->NewByteArray(env, (jsize)ctx->key_size);
    if (out != NULL) {
        (*env)->SetByteArrayRegion(env, out, 0, (jsize)ctx->key_size, (const jbyte *)ctx->key);
    }
    return out;
}

static jboolean JNICALL PairingContext_InitCipher(JNIEnv *env, jobject obj, jlong ptr, jbyteArray jTheirMsg) {
    (void)obj;
    PairingContextNative *ctx = (PairingContextNative *)(intptr_t)ptr;
    if (ctx == NULL || jTheirMsg == NULL) return JNI_FALSE;

    jsize their_msg_size = (*env)->GetArrayLength(env, jTheirMsg);
    if (their_msg_size <= 0 || their_msg_size > SPAKE2_MAX_MSG_SIZE) {
        LOGE("their_msg size [%d] out of bounds", their_msg_size);
        return JNI_FALSE;
    }

    jbyte *their_msg = (*env)->GetByteArrayElements(env, jTheirMsg, NULL);
    if (their_msg == NULL) return JNI_FALSE;

    size_t key_material_len = 0;
    uint8_t key_material[SPAKE2_MAX_KEY_SIZE];
    int status = SPAKE2_process_msg(ctx->spake2_ctx, key_material, &key_material_len,
                                    sizeof(key_material), (const uint8_t *)their_msg, (size_t)their_msg_size);
    (*env)->ReleaseByteArrayElements(env, jTheirMsg, their_msg, JNI_ABORT);

    if (status != 1) {
        LOGE("SPAKE2_process_msg failed");
        return JNI_FALSE;
    }

    uint8_t key[kHkdfKeyLength];
    const uint8_t info[] = "adb pairing_auth aes-128-gcm key";
    status = HKDF(key, sizeof(key), EVP_sha256(), key_material, key_material_len,
                  NULL, 0, info, sizeof(info) - 1);
    if (status != 1) {
        LOGE("HKDF failed");
        return JNI_FALSE;
    }

    ctx->aes_ctx = EVP_AEAD_CTX_new(EVP_aead_aes_128_gcm(), key, sizeof(key), EVP_AEAD_DEFAULT_TAG_LENGTH);
    if (ctx->aes_ctx == NULL) {
        LOGE("EVP_AEAD_CTX_new failed");
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

static jbyteArray JNICALL PairingContext_Encrypt(JNIEnv *env, jobject obj, jlong ptr, jbyteArray jIn) {
    (void)obj;
    PairingContextNative *ctx = (PairingContextNative *)(intptr_t)ptr;
    if (ctx == NULL || ctx->aes_ctx == NULL || jIn == NULL) return NULL;

    jsize in_size = (*env)->GetArrayLength(env, jIn);
    jbyte *in = (*env)->GetByteArrayElements(env, jIn, NULL);
    if (in == NULL) return NULL;

    size_t out_size = (size_t)in_size + EVP_AEAD_max_overhead(EVP_AEAD_CTX_aead(ctx->aes_ctx));
    uint8_t *out = (uint8_t *)malloc(out_size);
    if (out == NULL) {
        (*env)->ReleaseByteArrayElements(env, jIn, in, JNI_ABORT);
        return NULL;
    }

    size_t nonce_size = EVP_AEAD_nonce_length(EVP_AEAD_CTX_aead(ctx->aes_ctx));
    uint8_t nonce[32];
    memset(nonce, 0, sizeof(nonce));
    memcpy(nonce, &ctx->enc_sequence, sizeof(ctx->enc_sequence));

    size_t written_sz = 0;
    int status = EVP_AEAD_CTX_seal(ctx->aes_ctx, out, &written_sz, out_size,
                                   nonce, nonce_size, (const uint8_t *)in, (size_t)in_size, NULL, 0);
    (*env)->ReleaseByteArrayElements(env, jIn, in, JNI_ABORT);

    if (!status) {
        LOGE("EVP_AEAD_CTX_seal failed");
        free(out);
        return NULL;
    }
    ++ctx->enc_sequence;

    jbyteArray jOut = (*env)->NewByteArray(env, (jsize)written_sz);
    if (jOut != NULL) {
        (*env)->SetByteArrayRegion(env, jOut, 0, (jsize)written_sz, (const jbyte *)out);
    }
    free(out);
    return jOut;
}

static jbyteArray JNICALL PairingContext_Decrypt(JNIEnv *env, jobject obj, jlong ptr, jbyteArray jIn) {
    (void)obj;
    PairingContextNative *ctx = (PairingContextNative *)(intptr_t)ptr;
    if (ctx == NULL || ctx->aes_ctx == NULL || jIn == NULL) return NULL;

    jsize in_size = (*env)->GetArrayLength(env, jIn);
    if (in_size <= 0) return NULL;
    jbyte *in = (*env)->GetByteArrayElements(env, jIn, NULL);
    if (in == NULL) return NULL;

    uint8_t *out = (uint8_t *)malloc((size_t)in_size);
    if (out == NULL) {
        (*env)->ReleaseByteArrayElements(env, jIn, in, JNI_ABORT);
        return NULL;
    }

    size_t nonce_size = EVP_AEAD_nonce_length(EVP_AEAD_CTX_aead(ctx->aes_ctx));
    uint8_t nonce[32];
    memset(nonce, 0, sizeof(nonce));
    memcpy(nonce, &ctx->dec_sequence, sizeof(ctx->dec_sequence));

    size_t written_sz = 0;
    int status = EVP_AEAD_CTX_open(ctx->aes_ctx, out, &written_sz, (size_t)in_size,
                                   nonce, nonce_size, (const uint8_t *)in, (size_t)in_size, NULL, 0);
    (*env)->ReleaseByteArrayElements(env, jIn, in, JNI_ABORT);

    if (!status) {
        LOGE("EVP_AEAD_CTX_open failed (wrong pairing code)");
        free(out);
        return NULL;
    }
    ++ctx->dec_sequence;

    jbyteArray jOut = (*env)->NewByteArray(env, (jsize)written_sz);
    if (jOut != NULL) {
        (*env)->SetByteArrayRegion(env, jOut, 0, (jsize)written_sz, (const jbyte *)out);
    }
    free(out);
    return jOut;
}

static void JNICALL PairingContext_Destroy(JNIEnv *env, jobject obj, jlong ptr) {
    (void)env;
    (void)obj;
    PairingContextNative *ctx = (PairingContextNative *)(intptr_t)ptr;
    if (ctx == NULL) return;
    if (ctx->spake2_ctx != NULL) SPAKE2_CTX_free(ctx->spake2_ctx);
    if (ctx->aes_ctx != NULL) EVP_AEAD_CTX_free(ctx->aes_ctx);
    free(ctx);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void)reserved;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    jclass cls = (*env)->FindClass(env, "com/perfcat/app/adb/PerfCatPairingContext");
    if (cls == NULL) return JNI_ERR;

    static const JNINativeMethod methods[] = {
        {"nativeConstructor", "(Z[B)J",  (void *)PairingContext_Constructor},
        {"nativeMsg",         "(J)[B",   (void *)PairingContext_Msg},
        {"nativeInitCipher",  "(J[B)Z",  (void *)PairingContext_InitCipher},
        {"nativeEncrypt",     "(J[B)[B", (void *)PairingContext_Encrypt},
        {"nativeDecrypt",     "(J[B)[B", (void *)PairingContext_Decrypt},
        {"nativeDestroy",     "(J)V",    (void *)PairingContext_Destroy},
    };
    if ((*env)->RegisterNatives(env, cls, methods, (jint)(sizeof(methods) / sizeof(methods[0]))) < 0) {
        return JNI_ERR;
    }
    return JNI_VERSION_1_6;
}
