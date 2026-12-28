/* 把 DTS / DTS-WAV 解码为 16 位立体声 WAV。使用 libdca（GPL v2 或更高版本）。 */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include "dca.h"

static void le(FILE *f, uint32_t v, int n) { while (n--) { fputc(v & 255, f); v >>= 8; } }

static void header(FILE *f, int rate, uint32_t data) {
    fseek(f, 0, SEEK_SET);
    fwrite("RIFF", 1, 4, f); le(f, data + 36, 4); fwrite("WAVEfmt ", 1, 8, f);
    le(f, 16, 4); le(f, 1, 2); le(f, 2, 2); le(f, rate, 4); le(f, rate * 4, 4); le(f, 4, 2); le(f, 16, 2);
    fwrite("data", 1, 4, f); le(f, data, 4);
}

/* 返回解码出的帧数；0 表示没有有效 DTS 数据，负数表示文件读写失败 */
int dts_to_wav(int fd, const char *path) {
    static uint8_t buf[65536];
    int have = 0, frames = 0, rate = 44100, eof = 0;
    uint32_t data = 0;
    dca_state_t *state = dca_init(0);
    FILE *out = fopen(path, "wb");
    if (!state || !out) { if (out) fclose(out); if (state) dca_free(state); return -1; }
    header(out, rate, 0);
    for (;;) {
        while (!eof && have < (int)sizeof buf) {
            ssize_t n = read(fd, buf + have, sizeof buf - have);
            if (n <= 0) eof = 1; else have += n;
        }
        int at = 0;
        /* 缓冲区里至少留 18000 字节，保证完整的一帧在内 */
        while (at + 16 <= have && (eof || at + 18000 <= have)) {
            int flags, srate, bitrate, length;
            int size = dca_syncinfo(state, buf + at, &flags, &srate, &bitrate, &length);
            if (size <= 0 || size > 18000) { at++; continue; }
            if (at + size > have) { at = have; break; }
            level_t level = 1;
            flags = DCA_STEREO;
            if (dca_frame(state, buf + at, &flags, &level, 0)) { at++; continue; }
            int blocks = dca_blocks_num(state);
            for (int b = 0; b < blocks; b++) {
                if (dca_block(state)) break;
                sample_t *s = dca_samples(state);
                for (int i = 0; i < 256; i++) for (int c = 0; c < 2; c++) {
                    float v = s[c * 256 + i] * 32767.0f * 0.4f;   /* libdca 忽略 level，混成立体声后在此衰减 */
                    int x = v > 32767 ? 32767 : v < -32768 ? -32768 : (int)v;
                    le(out, (uint16_t)x, 2);
                }
                data += 1024;
            }
            rate = srate; frames++; at += size;
        }
        if (at == 0 && eof) break;
        memmove(buf, buf + at, have - at); have -= at;
        if (eof && have < 16) break;
    }
    header(out, rate, data);
    int bad = ferror(out);
    if (fclose(out)) bad = 1;
    dca_free(state);
    return bad ? -1 : frames;
}

#ifdef __ANDROID__
#include <jni.h>
JNIEXPORT jint JNICALL Java_com_hifimusic_player_DtsNative_dtsToWav(JNIEnv *env, jobject self, jint fd, jstring path) {
    const char *p = (*env)->GetStringUTFChars(env, path, 0);
    int result = dts_to_wav(fd, p);
    (*env)->ReleaseStringUTFChars(env, path, p);
    return result;
}
#endif
