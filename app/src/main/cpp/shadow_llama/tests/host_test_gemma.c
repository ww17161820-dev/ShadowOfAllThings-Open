/* 主机侧自检：纯 C11 Gemma3 解码内核与 Python 参考实现「逐元素数值对账」。
 *
 * 构建：
 *   gcc -std=c11 -O2 -I.. host_test_gemma.c ../gguf_file.c ../qwen_tokenizer.c ../qwen_decode.c -lm -o /tmp/host_test_gemma
 * 运行：
 *   python3 make_tiny_gemma.py && /tmp/host_test_gemma tiny_gemma.gguf tiny_gemma_expect.txt
 */
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "gguf_file.h"
#include "qwen_decode.h"
#include "qwen_tokenizer.h"

static int read_expect(const char *path, float *out, int cap) {
    FILE *f = fopen(path, "r");
    int n = 0;
    float v;
    if (f == NULL) return -1;
    while (n < cap && fscanf(f, "%f", &v) == 1) out[n++] = v;
    fclose(f);
    return n;
}

int main(int argc, char **argv) {
    static const int ids[] = {2, 3, 2, 10, 11, 12, 13, 14, 15, 16, 2, 3};
    char err[SL_ERR_MAX];
    sl_session *s;
    sl_model *m;
    float got[256];
    float want[256];
    int n_want, n_got, i, bad = 0;
    double max_abs = 0.0;
    int enc[16];
    int n_enc;

    if (argc < 3) {
        printf("FAIL|用法 host_test_gemma <tiny_gemma.gguf> <expect.txt>\n");
        return 2;
    }
    s = sl_session_open(argv[1], 32, err, sizeof(err));
    if (s == NULL) {
        printf("FAIL|open|%s\n", err);
        return 1;
    }
    sl_session_info(s, err, sizeof(err));
    printf("INFO|%s\n", err);
    if (strstr(err, "arch=gemma3") == NULL) {
        printf("FAIL|架构未识别为 gemma3\n");
        sl_session_close(s);
        return 1;
    }

    /* SPM 分词：真按词表贪心切分，不是假装 */
    m = sl_model_open(argv[1], err, sizeof(err));
    if (m == NULL) {
        printf("FAIL|model|%s\n", err);
        sl_session_close(s);
        return 1;
    }
    {
        sl_tokenizer tok;
        if (!sl_tok_init(m, &tok)) {
            printf("FAIL|分词器初始化失败\n");
            sl_model_close(m);
            sl_session_close(s);
            return 1;
        }
        n_enc = sl_tok_encode(&tok, "hello world", enc, 16);
        if (n_enc != 2 || enc[0] != 2 || enc[1] != 3) {
            printf("FAIL|SPM 分词不符：n=%d ids=%d,%d\n", n_enc,
                   n_enc > 0 ? enc[0] : -1, n_enc > 1 ? enc[1] : -1);
            bad++;
        } else {
            printf("TOK|hello world -> [%d,%d]\n", enc[0], enc[1]);
        }
        sl_tok_free(&tok);
    }
    sl_model_close(m);

    if (!sl_session_eval(s, ids, (int) (sizeof(ids) / sizeof(ids[0])), err, sizeof(err))) {
        printf("FAIL|eval|%s\n", err);
        sl_session_close(s);
        return 1;
    }
    n_got = sl_session_copy_logits(s, got, 256);
    n_want = read_expect(argv[2], want, 256);
    if (n_want <= 0 || n_got != n_want) {
        printf("FAIL|对账文件与 logits 数量不符：got=%d want=%d\n", n_got, n_want);
        sl_session_close(s);
        return 1;
    }
    for (i = 0; i < n_want; ++i) {
        double d = fabs((double) got[i] - (double) want[i]);
        if (d > max_abs) max_abs = d;
        if (d > 2e-3) {
            if (bad < 6) printf("MISMATCH|%d|got=%.6f|want=%.6f|diff=%.6f\n", i, got[i], want[i], d);
            bad++;
        }
    }
    printf("LOGITS|n=%d|max_abs_diff=%.8f|mismatch=%d\n", n_want, max_abs, bad);
    sl_session_close(s);
    if (bad > 0) {
        printf("FAIL|Gemma 前向与参考实现不一致\n");
        return 1;
    }
    printf("PASS|Gemma3 前向逐元素对账通过（四段 norm/QK-norm/RoPE/滑动窗口/GeGLU/softcap）\n");
    return 0;
}
