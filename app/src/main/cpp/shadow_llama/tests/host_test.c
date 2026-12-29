/* 主机侧自检：验证纯 C11 GGUF 解析 / 反量化 / 分词 / 前向 / 流式输出。
 *
 * 构建（不含 JNI，不需要 Android NDK）：
 *   gcc -std=c11 -O2 -I.. host_test.c ../gguf_file.c ../qwen_tokenizer.c ../qwen_decode.c -lm -o /tmp/shadow_host_test
 * 运行：
 *   python3 make_tiny_gguf.py && /tmp/shadow_host_test tiny_qwen.gguf
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "gguf_file.h"
#include "qwen_decode.h"
#include "qwen_tokenizer.h"

static void on_delta(void *user, const char *text, int len) {
    (void) user;
    printf("DELTA|%.*s\n", len, text);
    fflush(stdout);
}

int main(int argc, char **argv) {
    char err[SL_ERR_MAX];
    sl_model *m;
    sl_tokenizer tok;
    const char *probes[3];
    int i;

    if (argc < 2) {
        printf("FAIL|用法 host_test <tiny.gguf>\n");
        return 2;
    }
    m = sl_model_open(argv[1], err, sizeof(err));
    if (m == NULL) {
        printf("FAIL|%s\n", err);
        return 1;
    }
    printf("MODEL|layers=%d|embd=%d|heads=%d|kv=%d|ff=%d|ctx=%d|vocab_tokens=%zu|eos=%d|arch=%s|tensors=%zu\n",
           m->n_layer, m->n_embd, m->n_head, m->n_head_kv, m->n_ff, m->n_ctx_train,
           m->n_tokens, m->eos_id, m->arch, m->n_tensors);

    probes[0] = "probe_q4k.weight";
    probes[1] = "probe_q40.weight";
    probes[2] = "probe_f16.weight";
    for (i = 0; i < 3; ++i) {
        const sl_tensor *t = sl_model_tensor(m, probes[i]);
        const uint8_t *p;
        uint64_t bytes = 0;
        float buf[256];
        int k;
        if (t == NULL) {
            printf("PROBE_MISSING|%s\n", probes[i]);
            continue;
        }
        p = sl_tensor_data(m, t, &bytes);
        if (p == NULL || sl_dequant(p, (int) t->type, buf, 256) != 256) {
            printf("PROBE_FAIL|%s\n", probes[i]);
            continue;
        }
        printf("PROBE|%s", probes[i]);
        for (k = 0; k < 256; ++k) printf("|%.9g", (double) buf[k]);
        printf("\n");
    }

    if (!sl_tok_init(m, &tok)) {
        printf("FAIL|分词器初始化失败\n");
        sl_model_close(m);
        return 1;
    }
    {
        int ids[64];
        int n = sl_tok_encode(&tok, "<|im_start|>user\n你好 hello 世界<|im_end|>", ids, 64);
        int k;
        printf("TOKENS|n=%d", n);
        for (k = 0; k < n; ++k) printf("|%d", ids[k]);
        printf("\n");
        printf("ROUNDTRIP|");
        for (k = 0; k < n; ++k) {
            char piece[16];
            int bl = sl_tok_piece(&tok, ids[k], piece, sizeof(piece));
            int j;
            for (j = 0; j < bl; ++j) putchar(piece[j]);
        }
        printf("\n");
    }
    sl_tok_free(&tok);

    {
        sl_session *s = sl_session_open(argv[1], 128, err, sizeof(err));
        char info[256];
        int n;
        if (s == NULL) {
            printf("FAIL|会话创建失败：%s\n", err);
            sl_model_close(m);
            return 1;
        }
        sl_session_info(s, info, sizeof(info));
        printf("SESSION|%s\n", info);
        n = sl_session_generate(
            s, "<|im_start|>user\n你好<|im_end|>\n<|im_start|>assistant\n", 6, on_delta, NULL, NULL,
            NULL, err, sizeof(err));
        if (n < 0) {
            printf("FAIL|生成失败：%s\n", err);
            sl_session_close(s);
            sl_model_close(m);
            return 1;
        }
        printf("GENERATED|chunks=%d\n", n);
        sl_session_close(s);
    }
    sl_model_close(m);
    printf("HOST_TEST_OK\n");
    return 0;
}
