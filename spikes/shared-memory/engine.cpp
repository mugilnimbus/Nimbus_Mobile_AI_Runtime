// Reads a prompt on one device and writes the answer on another, by copying the chat's state between two contexts.
// With "shared", the second device reads the first one's weights in place.
// Usage: handoff model.gguf prompt.txt n_predict read_device write_device [runs] [shared]
#include "llama.h"
#include "ggml-backend.h"
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

static double now_ms() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

static void batch_set_tokens(llama_batch_ext * batch, const llama_token * tokens, int32_t n_tokens, llama_pos pos_0) {
    llama_batch_ext_clear(batch);
    for (int32_t i = 0; i < n_tokens; ++i) {
        const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
        const llama_pos pos = pos_0 + i;
        llama_batch_ext_set_pos(batch, idx, &pos);
    }
    llama_batch_ext_set_output_logits(batch, n_tokens - 1, true);
}

struct Side {
    llama_model   * model = nullptr;
    llama_context * ctx   = nullptr;
    llama_batch_ext * batch = nullptr;
};

static long available_mb() {
    std::ifstream f("/proc/meminfo");
    std::string line;
    while (std::getline(f, line)) {
        if (line.rfind("MemAvailable:", 0) == 0) return atol(line.c_str() + 13) / 1024;
    }
    return -1;
}

static Side open_side(const char * path, const char * device) {
    ggml_backend_dev_t dev = ggml_backend_dev_by_name(device);
    if (!dev) { fprintf(stderr, "no device %s\n", device); exit(2); }
    ggml_backend_dev_t devs[] = { dev, nullptr };
    llama_model_params mp = llama_model_default_params();
    mp.devices = devs;
    mp.n_gpu_layers = 99;
    mp.no_host = true;
    mp.load_mode = LLAMA_LOAD_MODE_MMAP; // the embedding tables stay in the mapped file, once for both devices
    Side s;
    s.model = llama_model_load_from_file(path, mp);
    if (!s.model) { fprintf(stderr, "load failed on %s\n", device); exit(3); }
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = 4096;
    cp.n_batch = 2048;
    cp.n_ubatch = 512;
    cp.n_threads = 4;
    cp.n_threads_batch = 4;
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    s.ctx = llama_init_from_model(s.model, cp);
    if (!s.ctx) { fprintf(stderr, "context failed on %s\n", device); exit(4); }
    s.batch = llama_batch_ext_init(s.ctx);
    return s;
}

int main(int argc, char ** argv) {
    if (argc < 6) { fprintf(stderr, "usage: handoff model prompt.txt n_predict read_device write_device [runs]\n"); return 1; }
    const int  n_predict = atoi(argv[3]);
    const int  runs      = argc > 6 ? atoi(argv[6]) : 1;
    const bool same      = std::string(argv[4]) == argv[5];
    std::ifstream in(argv[2]);
    const std::string prompt((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());

    ggml_backend_load_all();
    const long free_0 = available_mb();
    double t = now_ms();
    Side reader = open_side(argv[1], argv[4]);
    const long free_1 = available_mb();
    const bool shared = argc > 7 && std::string(argv[7]) == "shared";
    using lookup_fn = bool (*)(const char *, int, const int64_t *, int *, void **, size_t *, size_t *);
    using set_fn    = void (*)(lookup_fn);
    set_fn set_shared = nullptr;
    if (shared) {
        auto reg_of = [](const char * name) { return ggml_backend_dev_backend_reg(ggml_backend_dev_by_name(name)); };
        auto lookup = (lookup_fn) ggml_backend_reg_get_proc_address(reg_of(argv[4]), "ggml_backend_hexagon_shared_weight");
        set_shared  = (set_fn)    ggml_backend_reg_get_proc_address(reg_of(argv[5]), "ggml_backend_opencl_set_shared_weights");
        if (!lookup || !set_shared) { fprintf(stderr, "sharing is not available\n"); return 8; }
        set_shared(lookup);
    }
    Side writer = same ? reader : open_side(argv[1], argv[5]);
    if (set_shared) set_shared(nullptr);
    printf("free_mb before %ld, after first %ld, after both %ld\n", free_0, free_1, available_mb());
    printf("load_ms %.0f\n", now_ms() - t);

    const llama_vocab * vocab = llama_model_get_vocab(reader.model);
    std::vector<llama_token> tokens(prompt.size() + 16);
    tokens.resize(llama_tokenize(vocab, prompt.c_str(), prompt.size(), tokens.data(), tokens.size(), true, true));
    llama_sampler * greedy = llama_sampler_init_greedy();
    std::vector<uint8_t> state;

    for (int run = 0; run < runs; run++) {
        llama_memory_clear(llama_get_memory(reader.ctx), true);
        if (!same) llama_memory_clear(llama_get_memory(writer.ctx), true);

        t = now_ms();
        batch_set_tokens(reader.batch, tokens.data(), tokens.size(), 0);
        if (llama_process(reader.ctx, LLAMA_PROCESS_TYPE_DECODE, reader.batch)) { fprintf(stderr, "read failed\n"); return 5; }
        llama_token next = llama_sampler_sample(greedy, reader.ctx, -1);
        const double read_ms = now_ms() - t;

        double hand_ms = 0;
        size_t bytes = 0;
        if (!same) {
            t = now_ms();
            state.resize(llama_state_seq_get_size(reader.ctx, 0));
            bytes = llama_state_seq_get_data(reader.ctx, state.data(), state.size(), 0);
            if (!bytes || !llama_state_seq_set_data(writer.ctx, state.data(), bytes, 0)) { fprintf(stderr, "hand-over failed\n"); return 6; }
            hand_ms = now_ms() - t;
        }

        std::string text;
        int written = 0;
        t = now_ms();
        while (written < n_predict && !llama_vocab_is_eog(vocab, next)) {
            char piece[256];
            const int n = llama_token_to_piece(vocab, next, piece, sizeof(piece), 0, true);
            if (n > 0) text.append(piece, n);
            batch_set_tokens(writer.batch, &next, 1, tokens.size() + written);
            if (llama_process(writer.ctx, LLAMA_PROCESS_TYPE_DECODE, writer.batch)) { fprintf(stderr, "write failed\n"); return 7; }
            next = llama_sampler_sample(greedy, writer.ctx, -1);
            written++;
        }
        llama_synchronize(writer.ctx);
        const double write_ms = now_ms() - t;
        printf("run %d prompt %zu read_ms %.0f hand_ms %.1f hand_mb %.1f written %d write_tps %.1f total_ms %.0f\n",
               run, tokens.size(), read_ms, hand_ms, bytes / 1048576.0, written, written * 1000.0 / write_ms, read_ms + hand_ms + write_ms);
        if (run == 0) printf("TEXT<<%s>>\n", text.c_str());
        fflush(stdout);
    }
    // how well the writer predicts the prompt: mean negative log probability per token
    if (getenv("SCORE")) {
        llama_memory_clear(llama_get_memory(writer.ctx), true);
        const int n_vocab = llama_vocab_n_tokens(vocab);
        double nll = 0;
        int counted = 0, top1 = 0;
        for (int i = 0; i + 4 < (int) tokens.size(); i += 4) {
            batch_set_tokens(writer.batch, tokens.data() + i, 4, i);
            for (int j = 0; j < 4; j++) llama_batch_ext_set_output_logits(writer.batch, j, true);
            if (llama_process(writer.ctx, LLAMA_PROCESS_TYPE_DECODE, writer.batch)) { fprintf(stderr, "score failed\n"); return 9; }
            for (int j = 0; j < 4; j++) {
                const float * l = llama_get_logits_ith(writer.ctx, j);
                float best = l[0];
                int at = 0;
                for (int v = 1; v < n_vocab; v++) if (l[v] > best) { best = l[v]; at = v; }
                double z = 0;
                for (int v = 0; v < n_vocab; v++) z += exp((double) (l[v] - best));
                nll += log(z) + best - l[tokens[i + j + 1]];
                top1 += at == tokens[i + j + 1];
                counted++;
            }
        }
        printf("score %.4f over %d tokens, right first guess %d\n", nll / counted, counted, top1);
    }
    // cost of checking several guessed tokens in one pass
    for (int n : { 1, 2, 3, 4, 6, 8 }) {
        if (!getenv("CHECK")) break;
        const int pos = llama_memory_seq_pos_max(llama_get_memory(writer.ctx), 0) + 1;
        double sum = 0;
        for (int i = 0; i < 12; i++) {
            batch_set_tokens(writer.batch, tokens.data() + 20, n, pos);
            for (int j = 0; j < n; j++) llama_batch_ext_set_output_logits(writer.batch, j, true);
            t = now_ms();
            if (llama_process(writer.ctx, LLAMA_PROCESS_TYPE_DECODE, writer.batch)) { fprintf(stderr, "check failed\n"); return 9; }
            llama_synchronize(writer.ctx);
            if (i >= 2) sum += now_ms() - t;
            llama_memory_seq_rm(llama_get_memory(writer.ctx), 0, pos, -1);
        }
        printf("check %d tokens: %.1f ms\n", n, sum / 10);
    }
    llama_sampler_free(greedy);
    // the device that borrows the weights closes first
    for (Side * s : { &writer, &reader }) {
        if (s == &reader && same) break;
        llama_batch_ext_free(s->batch);
        llama_free(s->ctx);
        llama_model_free(s->model);
    }
    llama_backend_free();
    printf("closed\n");
    return 0;
}
