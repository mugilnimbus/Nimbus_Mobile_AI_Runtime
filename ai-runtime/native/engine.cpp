// Gemma 4 text on the Hexagon NPU: llama.cpp behind a small JNI interface (NpuLibrary.kt).
// One model and one chat in memory. A new prompt reuses the part it shares with the last one.
// The guess-ahead loop follows llama.cpp's examples/speculative-simple.
#include "arg.h"
#include "chat.h"
#include "common.h"
#include "json.h"
#include "llama.h"
#include "sampling.h"
#include "speculative.h"

#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace {

struct Engine {
    common_params params;
    common_init_result_ptr target;
    common_speculative_init_result_ptr draft; // borrows from target
    common_chat_templates_ptr templates;
    llama_tokens cached;                      // the tokens in the model's memory
    ~Engine() { draft.reset(); }
};

// Set from any thread, also while no engine is open, so it does not live in Engine.
std::atomic<bool> stop_requested { false };

void to_logcat(ggml_log_level level, const char * text, void *) {
    if (level == GGML_LOG_LEVEL_ERROR) __android_log_write(ANDROID_LOG_ERROR, "NimbusNpu", text);
    else if (level == GGML_LOG_LEVEL_WARN) __android_log_write(ANDROID_LOG_WARN, "NimbusNpu", text);
}

std::string to_string(JNIEnv * env, jbyteArray value) {
    if (!value) return {};
    std::string out(env->GetArrayLength(value), 0);
    env->GetByteArrayRegion(value, 0, (jsize) out.size(), (jbyte *) out.data());
    return out;
}

template <typename T, typename F> T guarded(JNIEnv * env, T other, F && run) {
    try {
        return run();
    } catch (const std::exception & e) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
    }
    return other;
}

// Sends text to Kotlin in whole UTF-8 characters.
class Output {
  public:
    Output(JNIEnv * env, jobject sink) : env(env), sink(sink), accept(env->GetMethodID(env->GetObjectClass(sink), "accept", "([B)V")) {}

    void add(const std::string & piece) {
        pending += piece;
        send(pending.size() - unfinished());
    }
    void finish() { send(pending.size()); }

  private:
    size_t unfinished() const {
        for (size_t back = 1; back <= std::min<size_t>(3, pending.size()); back++) {
            const unsigned char c = pending[pending.size() - back];
            if ((c & 0xC0) == 0x80) continue;
            const size_t length = c >= 0xF0 ? 4 : c >= 0xE0 ? 3 : c >= 0xC0 ? 2 : 1;
            return length > back ? back : 0;
        }
        return 0;
    }
    void send(size_t n) {
        if (n == 0) return;
        jbyteArray bytes = env->NewByteArray((jsize) n);
        env->SetByteArrayRegion(bytes, 0, (jsize) n, (const jbyte *) pending.data());
        env->CallVoidMethod(sink, accept, bytes);
        env->DeleteLocalRef(bytes);
        pending.erase(0, n);
        if (env->ExceptionCheck()) throw std::runtime_error("The reader of the answer failed");
    }

    JNIEnv * env;
    jobject sink;
    jmethodID accept;
    std::string pending;
};

// Text from people and apps never becomes a control token, such as an end of turn.
llama_tokens tokenize(const llama_vocab * vocab, const common_chat_prompt & prompt) {
    llama_tokens tokens;
    if (llama_vocab_get_add_bos(vocab)) tokens.push_back(llama_vocab_bos(vocab));
    for (const auto & part : prompt.parts) {
        const auto more = common_tokenize(vocab, part.text, false, !part.is_input());
        tokens.insert(tokens.end(), more.begin(), more.end());
    }
    // Some templates write the first token themselves.
    if (tokens.size() > 1 && tokens[0] == llama_vocab_bos(vocab) && tokens[1] == tokens[0]) tokens.erase(tokens.begin());
    return tokens;
}

Engine * open(const std::string & model, const std::string & draft, int context) {
    auto e = std::make_unique<Engine>();
    common_init();
    llama_log_set(to_logcat, nullptr);
    std::vector<std::string> args = {
        "nimbus", "-m", model, "-c", std::to_string(context), "-ngl", "99", "--device", "HTP0", "-t", "4",
        // The embedding tables stay in the mapped file instead of the NPU's shared memory.
        "--no-host", "-p", "-",
    };
    if (!draft.empty()) {
        // Three guesses at most, and none that the draft doubts: .spikes/npu-first.
        for (const char * a : { "--spec-type", "draft-mtp", "-ngld", "99", "--device-draft", "HTP0", "--spec-draft-n-max", "3", "--spec-draft-p-min", "0.5" }) args.push_back(a);
        args.push_back("-md");
        args.push_back(draft);
    }
    std::vector<char *> argv;
    for (auto & a : args) argv.push_back(a.data());
    if (!common_params_parse((int) argv.size(), argv.data(), e->params, LLAMA_EXAMPLE_SPECULATIVE)) throw std::runtime_error("The engine refused its settings");
    if (!draft.empty()) {
        const auto limits = common_speculative_get_output_limits(e->params.n_batch, e->params.n_parallel, common_speculative_n_max(&e->params.speculative));
        e->params.n_outputs_max = limits.total;
        e->params.n_outputs_max_per_seq = limits.per_seq;
        e->params.speculative.draft.ctx_paired = true;
    }
    llama_backend_init();
    e->target = common_init_from_params(e->params);
    if (!e->target || !e->target->context()) throw std::runtime_error("The model did not load on the NPU");
    if (!draft.empty()) {
        common_params p = common_base_params_to_speculative(e->params);
        e->draft = common_speculative_init_from_params(p, e->target->model(), e->target->context());
        if (!e->draft || !e->draft->context()) throw std::runtime_error("The draft model did not load on the NPU");
        e->params.speculative.draft.ctx_tgt = e->target->context();
        e->params.speculative.draft.ctx_dft = e->draft->context();
    }
    e->templates = common_chat_templates_init(e->target->model(), "");
    return e.release();
}

struct Settings {
    int limit, top_k, seed;
    float temperature, top_p;
};

// Returns { prompt tokens, reused tokens, written tokens, read ms, write ms, guessed, accepted }.
std::vector<double> generate(Engine & e, const std::string & chat, const std::string & grammar, const Settings & settings, Output & out) {
    llama_context * tgt = e.target->context();
    llama_context * dft = e.draft ? e.draft->context() : nullptr;
    const llama_vocab * vocab = llama_model_get_vocab(e.target->model());

    const auto request = common_json::parse(chat);
    common_chat_templates_inputs inputs;
    inputs.messages = common_chat_msgs_parse_oaicompat(request.at("messages"));
    if (request.contains("tools")) inputs.tools = common_chat_tools_parse_oaicompat(request.at("tools"));
    inputs.parallel_tool_calls = true;
    inputs.enable_thinking = false;
    const auto formatted = common_chat_templates_apply(e.templates.get(), inputs);
    const llama_tokens prompt = tokenize(vocab, formatted.prompt);
    const int n_ctx = (int) llama_n_ctx(tgt);
    if (prompt.size() < 3) throw std::runtime_error("The prompt is empty");
    if ((int) prompt.size() + 8 > n_ctx) throw std::runtime_error("The prompt has " + std::to_string(prompt.size()) + " tokens; the NPU's context holds " + std::to_string(n_ctx));

    common_params_sampling sampling = e.params.sampling;
    sampling.temp = settings.temperature;
    sampling.top_p = settings.top_p;
    sampling.top_k = settings.top_k;
    if (settings.seed != 0) sampling.seed = settings.seed;
    if (!inputs.tools.empty() && !formatted.grammar.empty()) {
        sampling.grammar = { COMMON_GRAMMAR_TYPE_TOOL_CALLS, formatted.grammar };
        sampling.grammar_lazy = formatted.grammar_lazy;
        sampling.generation_prompt = formatted.generation_prompt;
        common_sampling_add_preserved_tokens(sampling, vocab, formatted.preserved_tokens);
        common_sampling_add_grammar_triggers(sampling, vocab, formatted.grammar_triggers);
    } else if (!grammar.empty()) {
        sampling.grammar = { COMMON_GRAMMAR_TYPE_USER, grammar };
    }
    common_sampler_ptr sampler(common_sampler_init(e.target->model(), sampling));
    if (!sampler) throw std::runtime_error("The reply rules could not be read");
    common_speculative_ptr spec;
    if (dft) {
        spec.reset(common_speculative_init(e.params.speculative, 1));
        if (!spec) throw std::runtime_error("The draft model could not start");
    }

    const auto cut = [&](size_t n) {
        const bool kept = llama_memory_seq_rm(llama_get_memory(tgt), 0, (llama_pos) n, -1);
        if (dft) llama_memory_seq_rm(llama_get_memory(dft), 0, (llama_pos) n, -1);
        return kept;
    };
    const auto forget = [&] {
        llama_memory_clear(llama_get_memory(tgt), true);
        if (dft) llama_memory_clear(llama_get_memory(dft), true);
        e.cached.clear();
    };

    // Reuse what the last chat shares with this prompt. The last token is always written, and the one
    // before it always read, because the draft starts from the model's state there.
    size_t reused = 0;
    while (reused < e.cached.size() && reused + 2 < prompt.size() && e.cached[reused] == prompt[reused]) reused++;
    const int first = llama_memory_seq_pos_min(llama_get_memory(tgt), 0);
    const int window = llama_model_n_swa(e.target->model());
    // The sliding-window layers forget old tokens; going back further than they remember needs a full read.
    if (reused > 0 && (first < 0 || (first > 0 && first > (int) reused - window) || !cut(reused))) reused = 0;
    if (reused == 0) forget();
    e.cached.resize(reused);

    const auto process = [&](common_batch & batch) {
        if (llama_process(tgt, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0 || (spec && !common_speculative_process(spec.get(), batch))) {
            forget();
            throw std::runtime_error("The NPU could not compute the answer");
        }
    };

    const int64_t t0 = ggml_time_us();
    common_batch batch(tgt);
    const size_t end = prompt.size() - 1;
    for (size_t at = reused; at < end && !stop_requested;) {
        const size_t next = std::min(end, at + llama_n_batch(tgt));
        batch.clear();
        for (size_t i = at; i < next; i++) batch.add(prompt[i], (llama_pos) i, 0, false);
        process(batch);
        e.cached.insert(e.cached.end(), prompt.begin() + at, prompt.begin() + next);
        at = next;
    }
    llama_synchronize(tgt);
    const int64_t t1 = ggml_time_us();

    llama_token last = prompt.back();
    int written = 0, guessed = 0, accepted = 0;
    bool done = false;
    const int limit = std::min(settings.limit, n_ctx - (int) prompt.size() - 4);
    if (spec && !stop_requested) common_speculative_begin(spec.get(), 0, e.cached);
    while (!done && !stop_requested && written < limit) {
        int past = (int) e.cached.size();
        llama_tokens guess;
        const int room = limit - written - 1;
        if (spec && room > 0) {
            auto & p = common_speculative_get_draft_params(spec.get(), 0);
            p.drafting = true;
            p.n_max = room;
            p.pos0 = past;
            p.id_last = last;
            p.prompt = &e.cached;
            p.result = &guess;
            common_speculative_draft(spec.get());
            llama_memory_seq_rm(llama_get_memory(dft), 0, past, -1);
        }
        batch.clear();
        batch.add(last, past, 0, true);
        for (size_t i = 0; i < guess.size(); i++) batch.add(guess[i], past + 1 + (llama_pos) i, 0, true);
        process(batch);
        const auto ids = common_sampler_sample_and_accept_n(sampler.get(), tgt, guess);
        if (spec) common_speculative_accept(spec.get(), 0, (uint16_t) (ids.size() - 1));
        guessed += (int) guess.size();
        accepted += (int) ids.size() - 1;
        for (const auto id : ids) {
            e.cached.push_back(last);
            last = id;
            written++;
            if (llama_vocab_is_eog(vocab, id)) { done = true; break; }
            out.add(common_token_to_piece(tgt, id));
        }
        if (!cut(e.cached.size())) { forget(); break; }
    }
    out.finish();
    const int64_t t2 = ggml_time_us();
    return { (double) prompt.size(), (double) reused, (double) written, (t1 - t0) / 1e3, (t2 - t1) / 1e3, (double) guessed, (double) accepted };
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_com_nimbus_ai_runtime_NpuLibrary_open(JNIEnv * env, jobject, jbyteArray model, jbyteArray draft, jint context) {
    return guarded(env, (jlong) 0, [&] { return (jlong) open(to_string(env, model), to_string(env, draft), context); });
}

JNIEXPORT jdoubleArray JNICALL Java_com_nimbus_ai_runtime_NpuLibrary_generate(JNIEnv * env, jobject, jlong handle, jbyteArray chat, jbyteArray grammar,
        jint limit, jfloat temperature, jfloat top_p, jint top_k, jint seed, jobject sink) {
    return guarded(env, (jdoubleArray) nullptr, [&] {
        Output out(env, sink);
        const auto result = generate(*(Engine *) handle, to_string(env, chat), to_string(env, grammar), { limit, top_k, seed, temperature, top_p }, out);
        jdoubleArray values = env->NewDoubleArray((jsize) result.size());
        env->SetDoubleArrayRegion(values, 0, (jsize) result.size(), result.data());
        return values;
    });
}

JNIEXPORT void JNICALL Java_com_nimbus_ai_runtime_NpuLibrary_stop(JNIEnv *, jobject, jboolean value) { stop_requested = value; }

JNIEXPORT void JNICALL Java_com_nimbus_ai_runtime_NpuLibrary_close(JNIEnv *, jobject, jlong handle) { delete (Engine *) handle; }

}
