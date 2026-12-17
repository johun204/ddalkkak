// 폰 안 VLM(Qwen3-VL-2B 등) 실행용 JNI. 한 번에 한 요청만 들어온다(코틀린 쪽에서 직렬화).
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <string>
#include <vector>
#include "llama.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#define TAG "FstLlm"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

struct Handle {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    mtmd_context *mctx = nullptr;
    std::atomic<bool> cancel{false};
};

static std::string jstr(JNIEnv *env, jstring s) {
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

// 잘린 UTF-8 꼬리를 빼고 자바 문자열로(멀티바이트 한글이 토큰 경계에서 잘릴 수 있음)
static jstring toJava(JNIEnv *env, const std::string &s) {
    size_t n = s.size(), i = n;
    while (i > 0 && (static_cast<unsigned char>(s[i - 1]) & 0xC0) == 0x80) i--;
    if (i > 0) {
        unsigned char lead = s[i - 1];
        size_t need = lead >= 0xF0 ? 4 : lead >= 0xE0 ? 3 : lead >= 0xC0 ? 2 : 1;
        if (n - (i - 1) < need) n = i - 1;
    }
    return env->NewStringUTF(s.substr(0, n).c_str());
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_johun_fst_engine_LlamaNative_load(JNIEnv *env, jobject, jstring model, jstring mmproj,
                                           jint threads, jint nCtx) {
    llama_backend_init();
    auto *h = new Handle();
    auto mp = llama_model_default_params();
    h->model = llama_model_load_from_file(jstr(env, model).c_str(), mp);
    if (!h->model) { delete h; return 0; }
    auto cp = llama_context_default_params();
    cp.n_ctx = nCtx;
    cp.n_batch = 1024;
    cp.n_ubatch = 1024;
    cp.n_threads = threads;
    cp.n_threads_batch = threads;
    h->ctx = llama_init_from_model(h->model, cp);
    auto mcp = mtmd_context_params_default();
    mcp.use_gpu = false;
    mcp.n_threads = threads;
    mcp.print_timings = false;
    mcp.warmup = false;
    // 화면 한 장 토큰 상한. 실기기: 1024 면 이미지 1장에 수십 초~SIGSEGV(배치 분할 시) → 256 으로(n_ubatch 보다 작게)
    mcp.image_max_tokens = 256;
    h->mctx = mtmd_init_from_file(jstr(env, mmproj).c_str(), h->model, mcp);
    if (!h->ctx || !h->mctx) {
        if (h->mctx) mtmd_free(h->mctx);
        if (h->ctx) llama_free(h->ctx);
        llama_model_free(h->model);
        delete h;
        return 0;
    }
    return reinterpret_cast<jlong>(h);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_johun_fst_engine_LlamaNative_marker(JNIEnv *env, jobject) {
    return env->NewStringUTF(mtmd_default_marker());
}

extern "C" JNIEXPORT void JNICALL
Java_com_johun_fst_engine_LlamaNative_cancel(JNIEnv *, jobject, jlong ptr) {
    if (ptr) reinterpret_cast<Handle *>(ptr)->cancel = true;
}

/** rgba 가 null 이면 글만. prompt 는 채팅 템플릿이 이미 적용된 문자열(이미지 자리에 marker). */
extern "C" JNIEXPORT jstring JNICALL
Java_com_johun_fst_engine_LlamaNative_generate(JNIEnv *env, jobject, jlong ptr, jbyteArray rgba,
                                               jint w, jint hgt, jstring prompt, jint maxTokens,
                                               jfloat temp) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (!h) return nullptr;
    h->cancel = false;
    llama_memory_clear(llama_get_memory(h->ctx), true);

    std::string p = jstr(env, prompt);
    mtmd_input_text text{p.c_str(), p.size(), true, true};
    std::vector<const mtmd_bitmap *> bitmaps;
    mtmd_bitmap *bmp = nullptr;
    if (rgba) {
        // mtmd 는 RGB 를 받는다
        jsize n = env->GetArrayLength(rgba);
        std::vector<unsigned char> src(n), rgb(static_cast<size_t>(w) * hgt * 3);
        env->GetByteArrayRegion(rgba, 0, n, reinterpret_cast<jbyte *>(src.data()));
        for (size_t i = 0, j = 0; i + 3 < src.size() && j + 2 < rgb.size(); i += 4, j += 3) {
            rgb[j] = src[i]; rgb[j + 1] = src[i + 1]; rgb[j + 2] = src[i + 2];
        }
        bmp = mtmd_bitmap_init(w, hgt, rgb.data());
        bitmaps.push_back(bmp);
    }
    mtmd_input_chunks *chunks = mtmd_input_chunks_init();
    int32_t rc = mtmd_tokenize(h->mctx, chunks, &text, bitmaps.data(), bitmaps.size());
    if (bmp) mtmd_bitmap_free(bmp);
    if (rc != 0) {
        mtmd_input_chunks_free(chunks);
        LOGE("tokenize 실패 %d", rc);
        return nullptr;
    }
    llama_pos nPast = 0;
    rc = mtmd_helper_eval_chunks(h->mctx, h->ctx, chunks, 0, 0, 1024, true, &nPast);
    mtmd_input_chunks_free(chunks);
    if (rc != 0) { LOGE("eval 실패 %d", rc); return nullptr; }

    auto sp = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sp);
    if (temp <= 0.01f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(20));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(1234));
    }
    const llama_vocab *vocab = llama_model_get_vocab(h->model);
    llama_batch_ext *batch = llama_batch_ext_init(h->ctx);
    std::string out;
    char buf[256];
    for (int i = 0; i < maxTokens && !h->cancel; i++) {
        llama_token tok = llama_sampler_sample(smpl, h->ctx, -1);
        if (llama_vocab_is_eog(vocab, tok)) break;
        int n = llama_token_to_piece(vocab, tok, buf, sizeof(buf), 0, false);
        if (n > 0) out.append(buf, n);
        llama_batch_ext_clear(batch);
        int32_t idx = llama_batch_ext_add_token(batch, 0, tok);
        llama_pos pos = nPast++;
        llama_batch_ext_set_pos(batch, idx, &pos);
        llama_batch_ext_set_output_logits(batch, idx, true);
        if (llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) break;
    }
    llama_batch_ext_free(batch);
    llama_sampler_free(smpl);
    return toJava(env, out);
}

extern "C" JNIEXPORT void JNICALL
Java_com_johun_fst_engine_LlamaNative_free(JNIEnv *, jobject, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (!h) return;
    mtmd_free(h->mctx);
    llama_free(h->ctx);
    llama_model_free(h->model);
    delete h;
}
