// llama.cpp inside an app process: Gemma 4 on the Hexagon NPU, with its MTP draft.
// The guess-ahead loop follows llama.cpp's examples/speculative-simple.
#include "arg.h"
#include "common.h"
#include "llama.h"
#include "sampling.h"
#include "speculative.h"

#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <cmath>
#include <memory>
#include <string>
#include <vector>

struct Engine {
    common_params params;
    common_init_result_ptr target;
    common_speculative_init_result_ptr draft;
};

static void to_logcat(ggml_log_level level, const char * text, void *) {
    if (level == GGML_LOG_LEVEL_DEBUG) return;
    const int p = level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : level == GGML_LOG_LEVEL_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
    __android_log_write(p, "NpuEngine", text);
}

static std::string str(JNIEnv * env, jstring s) {
    const jsize n = env->GetArrayLength((jbyteArray) env->CallObjectMethod(s, env->GetMethodID(env->GetObjectClass(s), "getBytes", "()[B")));
    std::string out(n, 0);
    auto bytes = (jbyteArray) env->CallObjectMethod(s, env->GetMethodID(env->GetObjectClass(s), "getBytes", "()[B"));
    env->GetByteArrayRegion(bytes, 0, n, (jbyte *) out.data());
    return out;
}

static jbyteArray bytes(JNIEnv * env, const std::string & s) {
    jbyteArray a = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(a, 0, (jsize) s.size(), (const jbyte *) s.data());
    return a;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nimbus_ai_spike_npu_Engine_open(JNIEnv * env, jclass, jstring model, jstring draft, jstring context) {
    auto e = std::make_unique<Engine>();
    common_init();
    llama_log_set(to_logcat, nullptr);
    std::vector<std::string> args = {
        "engine", "-m", str(env, model), "-md", str(env, draft), "--spec-type", "draft-mtp", "-c", str(env, context),
        "--temp", "0", "-ngl", "99", "-ngld", "99", "--device", "HTP0", "--device-draft", "HTP0", "-t", "4",
        "--spec-draft-n-max", "3", "--spec-draft-p-min", "0.5", "-p", "x",
    };
    std::vector<char *> argv;
    for (auto & a : args) argv.push_back(a.data());
    if (!common_params_parse((int) argv.size(), argv.data(), e->params, LLAMA_EXAMPLE_SPECULATIVE)) return 0;
    const auto limits = common_speculative_get_output_limits(e->params.n_batch, e->params.n_parallel, common_speculative_n_max(&e->params.speculative));
    e->params.n_outputs_max = limits.total;
    e->params.n_outputs_max_per_seq = limits.per_seq;
    llama_backend_init();
    e->params.speculative.draft.ctx_paired = true;
    e->target = common_init_from_params(e->params);
    if (!e->target || !e->target->context()) return 0;
    common_params p = common_base_params_to_speculative(e->params);
    e->draft = common_speculative_init_from_params(p, e->target->model(), e->target->context());
    if (!e->draft || !e->draft->context()) return 0;
    e->params.speculative.draft.ctx_tgt = e->target->context();
    e->params.speculative.draft.ctx_dft = e->draft->context();
    return (jlong) e.release();
}

// Returns "readTokens readMs writtenTokens writeMs guessed accepted\n" and then the answer.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_nimbus_ai_spike_npu_Engine_write(JNIEnv * env, jclass, jlong handle, jstring prompt, jint limit) {
    Engine & e = *(Engine *) handle;
    llama_context * tgt = e.target->context();
    llama_context * dft = e.draft->context();
    const llama_vocab * vocab = llama_model_get_vocab(e.target->model());
    llama_memory_clear(llama_get_memory(tgt), true);
    llama_memory_clear(llama_get_memory(dft), true);

    llama_tokens input = common_tokenize(tgt, str(env, prompt), true, true);
    if (input.size() < 2 || input.size() > llama_n_batch(tgt)) return bytes(env, "error: prompt size " + std::to_string(input.size()));
    common_sampler_ptr sampler(common_sampler_init(e.target->model(), e.params.sampling));
    std::unique_ptr<common_speculative, void (*)(common_speculative *)> spec(common_speculative_init(e.params.speculative, 1), common_speculative_free);
    if (!spec) return bytes(env, "error: no guessing");

    const int64_t t0 = ggml_time_us();
    common_batch batch(tgt);
    for (size_t i = 0; i + 1 < input.size(); i++) batch.add(input[i], i, 0, false);
    if (llama_process(tgt, LLAMA_PROCESS_TYPE_DECODE, batch.get()) || !common_speculative_process(spec.get(), batch)) return bytes(env, "error: read failed");
    llama_synchronize(tgt);
    const int64_t t1 = ggml_time_us();

    llama_token last = input.back();
    llama_tokens history(input.begin(), input.end() - 1);
    int past = (int) input.size() - 1, written = 0, guessed = 0, accepted = 0;
    bool done = false;
    std::string answer;
    common_speculative_begin(spec.get(), 0, history);
    while (!done && written < limit) {
        llama_tokens guess;
        const int room = std::max(0, std::min((int) llama_n_ctx(tgt) - past - 2, limit - written - 1));
        common_speculative_get_draft_params(spec.get(), 0) = { true, room, past, last, &history, &guess };
        common_speculative_draft(spec.get());
        llama_memory_seq_rm(llama_get_memory(dft), 0, past, -1);
        batch.clear();
        batch.add(last, past++, 0, true);
        for (size_t i = 0; i < guess.size(); i++) batch.add(guess[i], past + i, 0, true);
        if (llama_process(tgt, LLAMA_PROCESS_TYPE_DECODE, batch.get()) || !common_speculative_process(spec.get(), batch)) return bytes(env, "error: write failed");
        const auto ids = common_sampler_sample_and_accept_n(sampler.get(), tgt, guess);
        common_speculative_accept(spec.get(), 0, ids.size() - 1);
        past += ids.size() - 1;
        guessed += guess.size();
        accepted += ids.size() - 1;
        for (auto id : ids) {
            history.push_back(last);
            last = id;
            written++;
            if (llama_vocab_is_eog(vocab, id)) { done = true; break; }
            answer += common_token_to_piece(tgt, id);
        }
        llama_memory_seq_rm(llama_get_memory(tgt), 0, past, -1);
        llama_memory_seq_rm(llama_get_memory(dft), 0, past, -1);
    }
    const int64_t t2 = ggml_time_us();
    char head[160];
    snprintf(head, sizeof head, "%zu %.0f %d %.0f %d %d\n", input.size(), (t1 - t0) / 1e3, written, (t2 - t1) / 1e3, guessed, accepted);
    return bytes(env, head + answer);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nimbus_ai_spike_npu_Engine_close(JNIEnv *, jclass, jlong handle) {
    auto * e = (Engine *) handle;
    e->draft.reset(); // the draft borrows from the target
    delete e;
}
