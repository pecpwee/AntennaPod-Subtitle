#include <jni.h>
#include <whisper.h>
#include <chrono>
#include <cstring>
#include <thread>
#include <vector>

namespace {
struct Cancellation {
    JNIEnv *env;
    jobject output;
    jmethodID shouldCancel;
    std::thread::id caller = std::this_thread::get_id();
    std::chrono::steady_clock::time_point nextCheck{};
    bool stopped = false;
};

bool cancelled(void *opaque) {
    auto &check = *static_cast<Cancellation *>(opaque);
    if (std::this_thread::get_id() != check.caller) {
        return false;
    }
    auto now = std::chrono::steady_clock::now();
    if (!check.stopped && now >= check.nextCheck) {
        check.nextCheck = now + std::chrono::milliseconds(100);
        auto result = check.env->CallBooleanMethod(check.output, check.shouldCancel);
        check.stopped = check.env->ExceptionCheck() || result;
    }
    return check.stopped;
}
}

extern "C" JNIEXPORT jlong JNICALL
Java_de_danoeh_antennapod_localasr_WhisperEngine_openModel(JNIEnv *env, jclass, jstring path) {
    const char *file = env->GetStringUTFChars(path, nullptr);
    if (!file) {
        return 0;
    }
    whisper_context *model = nullptr;
    try {
        auto params = whisper_context_default_params();
        params.use_gpu = false;
        model = whisper_init_from_file_with_params(file, params);
    } catch (...) {
        model = nullptr;
    }
    env->ReleaseStringUTFChars(path, file);
    return reinterpret_cast<jlong>(model);
}

extern "C" JNIEXPORT void JNICALL
Java_de_danoeh_antennapod_localasr_WhisperEngine_releaseModel(JNIEnv *, jclass, jlong handle) {
    whisper_free(reinterpret_cast<whisper_context *>(handle));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_de_danoeh_antennapod_localasr_WhisperEngine_decode(JNIEnv *env, jclass, jlong handle,
                                                      jfloatArray samples, jobject output) {
    auto *model = reinterpret_cast<whisper_context *>(handle);
    auto type = env->GetObjectClass(output);
    auto stop = env->GetMethodID(type, "shouldCancel", "()Z");
    if (!stop) {
        return false;
    }
    auto append = env->GetMethodID(type, "append", "(JJ[B)V");
    if (!append) {
        return false;
    }
    Cancellation check{env, output, stop};
    auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = 2;
    params.greedy.best_of = 1;
    params.temperature_inc = 0;
    params.language = "en";
    params.print_progress = false;
    params.print_timestamps = false;
    params.abort_callback = cancelled;
    params.abort_callback_user_data = &check;
    try {
        jsize count = env->GetArrayLength(samples);
        std::vector<float> audio(count);
        env->GetFloatArrayRegion(samples, 0, count, audio.data());
        if (env->ExceptionCheck() || whisper_full(model, params, audio.data(), count) != 0 || check.stopped) {
            return false;
        }
        for (int i = 0; i < whisper_full_n_segments(model); ++i) {
            const char *text = whisper_full_get_segment_text(model, i);
            auto size = static_cast<jsize>(std::strlen(text));
            auto bytes = env->NewByteArray(size);
            if (!bytes) {
                return false;
            }
            env->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte *>(text));
            if (env->ExceptionCheck()) {
                return false;
            }
            auto start = static_cast<jlong>(whisper_full_get_segment_t0(model, i) * 10);
            auto end = static_cast<jlong>(whisper_full_get_segment_t1(model, i) * 10);
            env->CallVoidMethod(output, append, start, end, bytes);
            env->DeleteLocalRef(bytes);
            if (env->ExceptionCheck()) {
                return false;
            }
        }
        return true;
    } catch (...) {
        return false;
    }
}
