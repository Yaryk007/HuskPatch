/* A Keyflow-style export feeds partial PCM blocks and reads AAC back one access unit at a time. */
#include "../../src/translation-layer-next/husk-tl-dvm-encode.c"
#include "../../src/translation-layer-next/husk-tl-dvm-asset.m"
#include <assert.h>
#include <stdarg.h>
#include <stdio.h>

void tl_log_line(const char *format, ...)
{
    va_list args;
    va_start(args, format);
    vfprintf(stderr, format, args);
    va_end(args);
    fputc('\n', stderr);
}

// The native methods below receive stack-allocated guest-array stand-ins.
jobj *tl_jni_new_prim_array(char type, uint32_t length) { (void)type; (void)length; abort(); }
jobj *dvm_new_string_utf8(const char *text) { (void)text; abort(); }
const char *tl_jni_string(const jobj *object) { (void)object; abort(); }
const char *tl_path_resolve(const char *path, char *buf, size_t length) { (void)path; (void)buf; (void)length; abort(); }
bool tl_egl_read_rgba(void *pixels, int width, int height) { (void)pixels; (void)width; (void)height; abort(); }

static void check_batched_samples(encoder *e)
{
    packet *first = e->first, *second = first->next;
    size_t sizes[] = { first->length, second->length };
    size_t total = sizes[0] + sizes[1];
    CMBlockBufferRef block = NULL;
    assert(CMBlockBufferCreateWithMemoryBlock(NULL, NULL, total, NULL, NULL, 0, total,
        kCMBlockBufferAssureMemoryNowFlag, &block) == noErr);
    assert(!CMBlockBufferReplaceDataBytes(first->data, block, 0, sizes[0]));
    assert(!CMBlockBufferReplaceDataBytes(second->data, block, sizes[0], sizes[1]));
    CMSampleTimingInfo timing = { CMTimeMake(1024, 48000), kCMTimeZero, kCMTimeInvalid };
    AudioStreamBasicDescription asbd;
    UInt32 size = sizeof(asbd);
    assert(!AudioConverterGetProperty(e->audio, kAudioConverterCurrentOutputStreamDescription, &size, &asbd));
    CMAudioFormatDescriptionRef format = NULL;
    assert(!CMAudioFormatDescriptionCreate(NULL, &asbd, 0, NULL, 0, NULL, NULL, &format));
    CMSampleBufferRef buffered = NULL;
    assert(CMSampleBufferCreateReady(NULL, block, format, 2, 1, &timing, 2, sizes, &buffered) == noErr);
    CFRelease(format);
    CFRelease(block);

    TLAssetCursor *cursor = [[TLAssetCursor alloc] init];
    cursor.pending = buffered;
    int64_t info[3];
    uint8_t *data = malloc(total);
    assert(data);
    jobj metadata = { .kind = TL_K_PRIM_ARRAY, .arr = { .data = info, .len = 3 } };
    jobj buffer = { .kind = TL_K_PRIM_ARRAY, .arr = { .data = data, .len = 0 } };
    jvalue args[] = { { .j = (int64_t)(uintptr_t)(__bridge void *)cursor }, { .l = &metadata }, { .l = &buffer } };
    jvalue result;
    assert(A_next(NULL, args, &result) && result.i == -(int)sizes[0]);
    buffer.arr.len = (uint32_t)total;
    assert(A_next(NULL, args, &result) && result.i == (int)sizes[0]);
    assert(info[0] == 0 && !memcmp(data, first->data, sizes[0]));
    assert(A_next(NULL, args, &result) && result.i == (int)sizes[1]);
    assert(info[0] == 21333 && !memcmp(data, second->data, sizes[1]));
    assert(A_next(NULL, args, &result) && !result.i && !cursor.pending);
    free(data);
}

int main(void)
{
    @autoreleasepool {
        const jvalue config[] = { { .z = false }, { .i = 48000 }, { .i = 2 }, { .i = 30 }, { .i = 192000 }, {0}, {0} };
        jvalue result;
        assert(E_open(NULL, config, &result) && result.j);
        jvalue handle = result;
        encoder *e = (encoder *)(uintptr_t)handle.j;

        int16_t tone[512 * 2];
        for (size_t i = 0; i < sizeof(tone) / sizeof(tone[0]); i++) {
            tone[i] = (int16_t)(12000 * sin((double)(i / 2) * 2 * M_PI * 440 / 48000));
        }
        jobj audio = { .kind = TL_K_PRIM_ARRAY, .arr = { .data = tone } };
        const unsigned chunks[] = { 63, 304, 97, 512, 249, 511, 398, 341, 214, 317, 255 };
        int64_t pts = 3000, fed = 0;
        for (size_t i = 0; i < sizeof(chunks) / sizeof(chunks[0]); i++) {
            audio.arr.len = chunks[i] * 2 * sizeof(int16_t);
            const jvalue frame[] = { handle, { .l = &audio }, { .j = pts + fed * 1000000 / 48000 } };
            assert(E_pcm(NULL, frame, &result) && result.z);
            fed += chunks[i];
        }
        assert(E_finish(NULL, &handle, &result) && result.z);
        assert(e->first && e->first->next && e->audio_packets >= 3);
        assert(e->first->pts == pts && e->first->next->pts == pts + 21333);
        assert(e->pending_frames == 0);
        check_batched_samples(e);
        destroy_encoder(e);
        puts("AAC encoding and batched sample extraction passed");
    }
}
