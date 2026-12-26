#include <fcntl.h>
#include <jni.h>
#include <string.h>
#include <chrono>
#include <memory>

#include "conversation.h"
#include "engine.h"

namespace {
constexpr size_t kMaxResponseBytes = 16384;
using Clock = std::chrono::steady_clock;
jlong Micros(Clock::time_point from, Clock::time_point to) {
    return std::chrono::duration_cast<std::chrono::microseconds>(to - from).count();
}

struct LocalEngine {
    std::unique_ptr<LiteRtLmEngineSettings, decltype(&litert_lm_engine_settings_delete)>
        settings{nullptr, litert_lm_engine_settings_delete};
    std::unique_ptr<LiteRtLmEngine, decltype(&litert_lm_engine_delete)>
        engine{nullptr, litert_lm_engine_delete};
};

std::nullptr_t Fail(JNIEnv* env, const char* reason) {
    if (jclass exception = env->FindClass("java/lang/IllegalStateException")) {
        env->ThrowNew(exception, reason);
    }
    return nullptr;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_mariepop13_auvlo_localimage_NativeLocalImage_openEngineNative(
    JNIEnv* env, jobject, jint model_fd, jlongArray timing) {
    const auto started_at = Clock::now();
    const int engine_fd = fcntl(model_fd, F_DUPFD_CLOEXEC, 0);
    if (engine_fd < 0) {
        Fail(env, "MODEL_DESCRIPTOR");
        return 0;
    }

    LiteRtLmEngineSettings* raw_settings = nullptr;
    // The C API takes ownership of this duplicate, including on failure.
    if (litert_lm_engine_settings_create_from_raw_file_descriptor(
            engine_fd, "cpu", "cpu", nullptr, &raw_settings) != kLiteRtLmStatusOk) {
        Fail(env, "MODEL_FORMAT");
        return 0;
    }
    auto engine = std::make_unique<LocalEngine>();
    engine->settings.reset(raw_settings);
    if (litert_lm_engine_settings_set_max_num_tokens(engine->settings.get(), 2048) != kLiteRtLmStatusOk) {
        Fail(env, "INITIALIZATION");
        return 0;
    }
    const auto settings_ready_at = Clock::now();
    LiteRtLmEngine* raw_engine = nullptr;
    if (litert_lm_engine_create(engine->settings.get(), &raw_engine) != kLiteRtLmStatusOk) {
        Fail(env, "INITIALIZATION");
        return 0;
    }
    engine->engine.reset(raw_engine);
    if (timing) {
        const jlong phases[] = {
            Micros(started_at, settings_ready_at),
            Micros(settings_ready_at, Clock::now()),
        };
        env->SetLongArrayRegion(timing, 0, 2, phases);
        if (env->ExceptionCheck()) return 0;
    }
    return reinterpret_cast<jlong>(engine.release());
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_mariepop13_auvlo_localimage_NativeLocalImage_closeEngineNative(
    JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<LocalEngine*>(handle);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_io_github_mariepop13_auvlo_localimage_NativeLocalImage_analyzeNative(
    JNIEnv* env, jobject, jlong handle, jstring message, jlongArray timing) {
    const auto engine_ready_at = Clock::now();
    auto* engine = reinterpret_cast<LocalEngine*>(handle);
    LiteRtLmSessionConfig* raw_session = nullptr;
    if (litert_lm_session_config_create(&raw_session) != kLiteRtLmStatusOk) {
        return Fail(env, "INITIALIZATION");
    }
    std::unique_ptr<LiteRtLmSessionConfig, decltype(&litert_lm_session_config_delete)>
        session(raw_session, litert_lm_session_config_delete);

    LiteRtLmSamplerParams* raw_sampler = nullptr;
    if (litert_lm_sampler_params_create(kLiteRtLmSamplerTypeGreedy, &raw_sampler) != kLiteRtLmStatusOk) {
        return Fail(env, "INITIALIZATION");
    }
    std::unique_ptr<LiteRtLmSamplerParams, decltype(&litert_lm_sampler_params_delete)>
        sampler(raw_sampler, litert_lm_sampler_params_delete);
    if (litert_lm_session_config_set_max_output_tokens(session.get(), 32) != kLiteRtLmStatusOk ||
        litert_lm_session_config_set_sampler_params(session.get(), sampler.get()) != kLiteRtLmStatusOk) {
        return Fail(env, "INITIALIZATION");
    }

    LiteRtLmConversationConfig* raw_config = nullptr;
    if (litert_lm_conversation_config_create(&raw_config) != kLiteRtLmStatusOk) {
        return Fail(env, "INITIALIZATION");
    }
    std::unique_ptr<LiteRtLmConversationConfig, decltype(&litert_lm_conversation_config_delete)>
        config(raw_config, litert_lm_conversation_config_delete);
    if (litert_lm_conversation_config_set_session_config(config.get(), session.get()) != kLiteRtLmStatusOk) {
        return Fail(env, "INITIALIZATION");
    }
    LiteRtLmConversation* raw_conversation = nullptr;
    if (litert_lm_conversation_create(engine->engine.get(), config.get(), &raw_conversation) != kLiteRtLmStatusOk) {
        return Fail(env, "INITIALIZATION");
    }
    std::unique_ptr<LiteRtLmConversation, decltype(&litert_lm_conversation_delete)>
        conversation(raw_conversation, litert_lm_conversation_delete);

    // Kotlin sends an ASCII prompt and a base64 image in the standard message envelope.
    const char* message_json = env->GetStringUTFChars(message, nullptr);
    if (!message_json) return nullptr;
    LiteRtLmJsonResponse* raw_response = nullptr;
    const auto generation_started_at = Clock::now();
    const auto status = litert_lm_conversation_send_message(
        conversation.get(), message_json, nullptr, nullptr, &raw_response);
    const auto generation_done_at = Clock::now();
    env->ReleaseStringUTFChars(message, message_json);
    if (status != kLiteRtLmStatusOk) return Fail(env, "ENGINE");
    std::unique_ptr<LiteRtLmJsonResponse, decltype(&litert_lm_json_response_delete)>
        response(raw_response, litert_lm_json_response_delete);
    const char* result = nullptr;
    if (litert_lm_json_response_get_string(response.get(), &result) != kLiteRtLmStatusOk || !result) {
        return Fail(env, "ENGINE");
    }
    const auto size = strnlen(result, kMaxResponseBytes + 1);
    if (size > kMaxResponseBytes) return Fail(env, "ENGINE");
    jbyteArray output = env->NewByteArray(static_cast<jsize>(size));
    if (output) {
        env->SetByteArrayRegion(output, 0, static_cast<jsize>(size),
                                reinterpret_cast<const jbyte*>(result));
    }
    const auto teardown_started_at = Clock::now();
    response.reset();
    conversation.reset();
    config.reset();
    sampler.reset();
    session.reset();
    if (timing && output && !env->ExceptionCheck()) {
        const jlong phases[] = {
            Micros(engine_ready_at, generation_started_at),
            Micros(generation_started_at, generation_done_at),
            Micros(teardown_started_at, Clock::now()),
        };
        env->SetLongArrayRegion(timing, 2, 3, phases);
    }
    return output;
}
