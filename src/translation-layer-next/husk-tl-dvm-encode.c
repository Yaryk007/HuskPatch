/* SPDX-License-Identifier: GPL-2.0-or-later */
#include <AudioToolbox/AudioToolbox.h>
#include <VideoToolbox/VideoToolbox.h>
#include <CoreVideo/CoreVideo.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include "husk-tl-dvm-internal.h"
#include "husk-tl-egl.h"

typedef struct packet {
    struct packet *next;
    int64_t pts;
    int flags;
    size_t length;
    uint8_t data[];
} packet;

typedef struct {
    VTCompressionSessionRef video;
    CVPixelBufferPoolRef pixel_pool;
    AudioConverterRef audio;
    int width, height, fps, rate, channels;
    uint8_t *rgba;
    bool audio_started;
    int64_t pcm_pts, audio_packets, video_frames, video_completed;
    uint8_t pending_pcm[1024 * 2 * sizeof(int16_t)];
    UInt32 pending_frames;
    UInt32 aac_max;
    CFDataRef csd[2];
    OSStatus error;
    pthread_mutex_t lock;
    packet *first, **tail;
} encoder;

void tl_log_line(const char *fmt, ...);

#define NAT(fn) static bool fn(jobj *self, const jvalue *a, jvalue *ret)
#define ENC ((encoder *)(uintptr_t)a[0].j)

static void append(encoder *e, packet *p)
{
    *e->tail = p;
    e->tail = &p->next;
}

static void encoded_video(void *context, void *source, OSStatus status, VTEncodeInfoFlags flags, CMSampleBufferRef sample)
{
    (void)source;
    encoder *e = context;
    pthread_mutex_lock(&e->lock);
    if (status) e->error = status;
    else if (flags & kVTEncodeInfo_FrameDropped) e->error = -1;
    if (!status && sample && CMSampleBufferDataIsReady(sample)) {
        CMFormatDescriptionRef format = CMSampleBufferGetFormatDescription(sample);
        for (size_t i = 0; i < 2 && !e->csd[i]; i++) {
            const uint8_t *bytes = NULL;
            size_t length = 0;
            if (!CMVideoFormatDescriptionGetH264ParameterSetAtIndex(format, i, &bytes, &length, NULL, NULL)) {
                CFMutableDataRef data = CFDataCreateMutable(NULL, 0);
                if (data) {
                    const uint8_t start[] = {0, 0, 0, 1};
                    CFDataAppendBytes(data, start, sizeof(start));
                    CFDataAppendBytes(data, bytes, length);
                    e->csd[i] = data;
                }
            }
        }
        CMBlockBufferRef block = CMSampleBufferGetDataBuffer(sample);
        size_t length = block ? CMBlockBufferGetDataLength(block) : 0;
        packet *p = length ? calloc(1, sizeof(*p) + length) : NULL;
        if (length && !p) e->error = -1;
        if (p && !CMBlockBufferCopyDataBytes(block, 0, length, p->data)) {
            size_t offset = 0;
            while (length - offset >= 4) {
                uint8_t *nal = p->data + offset;
                uint32_t size = (uint32_t)nal[0] << 24 | (uint32_t)nal[1] << 16 | (uint32_t)nal[2] << 8 | nal[3];
                if (!size || size > length - offset - 4) break;
                nal[0] = nal[1] = nal[2] = 0; nal[3] = 1;
                offset += 4 + size;
            }
            if (offset == length) {
                p->length = length;
                p->pts = CMTimeConvertScale(CMSampleBufferGetPresentationTimeStamp(sample), 1000000,
                    kCMTimeRoundingMethod_Default).value;
                CFArrayRef attachments = CMSampleBufferGetSampleAttachmentsArray(sample, false);
                CFDictionaryRef attachment = attachments && CFArrayGetCount(attachments) ? CFArrayGetValueAtIndex(attachments, 0) : NULL;
                p->flags = attachment && CFDictionaryContainsKey(attachment, kCMSampleAttachmentKey_NotSync) ? 0 : 1;
                append(e, p);
                e->video_completed++;
                p = NULL;
            }
        }
        if (p || !length || !e->csd[0] || !e->csd[1]) e->error = -1;
        free(p);
    }
    pthread_mutex_unlock(&e->lock);
}

static void set_number(VTCompressionSessionRef session, CFStringRef key, int value)
{
    CFNumberRef number = CFNumberCreate(NULL, kCFNumberIntType, &value);
    if (!number) return;
    VTSessionSetProperty(session, key, number);
    CFRelease(number);
}

static CVPixelBufferPoolRef video_pixel_pool(int width, int height)
{
    int format = kCVPixelFormatType_32BGRA;
    CFNumberRef w = CFNumberCreate(NULL, kCFNumberIntType, &width);
    CFNumberRef h = CFNumberCreate(NULL, kCFNumberIntType, &height);
    CFNumberRef f = CFNumberCreate(NULL, kCFNumberIntType, &format);
    CVPixelBufferPoolRef pool = NULL;
    if (w && h && f) {
        const void *keys[] = { kCVPixelBufferWidthKey, kCVPixelBufferHeightKey, kCVPixelBufferPixelFormatTypeKey };
        const void *values[] = { w, h, f };
        CFDictionaryRef attrs = CFDictionaryCreate(NULL, keys, values, 3,
            &kCFTypeDictionaryKeyCallBacks, &kCFTypeDictionaryValueCallBacks);
        if (attrs) {
            CVPixelBufferPoolCreate(NULL, NULL, attrs, &pool);
            CFRelease(attrs);
        }
    }
    if (w) CFRelease(w);
    if (h) CFRelease(h);
    if (f) CFRelease(f);
    return pool;
}

static bool open_video(encoder *e, int width, int height, int fps, int bitrate, int interval, int profile)
{
    if (width < 2 || height < 2 || width > 4096 || height > 4096 || (width | height) & 1 || fps <= 0) return false;
    e->width = width; e->height = height; e->fps = fps;
    if (VTCompressionSessionCreate(NULL, width, height, kCMVideoCodecType_H264, NULL, NULL, NULL, encoded_video, e, &e->video)) return false;
    VTSessionSetProperty(e->video, kVTCompressionPropertyKey_AllowFrameReordering, kCFBooleanFalse);
    VTSessionSetProperty(e->video, kVTCompressionPropertyKey_RealTime, kCFBooleanFalse);
    CFStringRef level = profile == 1 || profile == 65536 ? kVTProfileLevel_H264_Baseline_AutoLevel
        : profile == 2 ? kVTProfileLevel_H264_Main_AutoLevel : kVTProfileLevel_H264_High_AutoLevel;
    if (VTSessionSetProperty(e->video, kVTCompressionPropertyKey_ProfileLevel, level)) return false;
    set_number(e->video, kVTCompressionPropertyKey_ExpectedFrameRate, fps);
    set_number(e->video, kVTCompressionPropertyKey_AverageBitRate, bitrate);
    set_number(e->video, kVTCompressionPropertyKey_MaxKeyFrameInterval, fps * interval);
    VTSessionSetProperty(e->video, kVTCompressionPropertyKey_ColorPrimaries, kCVImageBufferColorPrimaries_ITU_R_709_2);
    VTSessionSetProperty(e->video, kVTCompressionPropertyKey_TransferFunction, kCVImageBufferTransferFunction_ITU_R_709_2);
    VTSessionSetProperty(e->video, kVTCompressionPropertyKey_YCbCrMatrix, kCVImageBufferYCbCrMatrix_ITU_R_709_2);
    if (VTCompressionSessionPrepareToEncodeFrames(e->video) != noErr) return false;
    e->pixel_pool = video_pixel_pool(width, height);
    return true;
}

static bool open_audio(encoder *e, int rate, int channels, int bitrate)
{
    const int rates[] = {96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350};
    unsigned index = 0;
    while (index < sizeof(rates) / sizeof(rates[0]) && rates[index] != rate) index++;
    if (index == sizeof(rates) / sizeof(rates[0]) || channels < 1 || channels > 2) return false;
    e->channels = channels; e->rate = rate;
    AudioStreamBasicDescription in = {0}, out = {0};
    in.mSampleRate = out.mSampleRate = rate;
    in.mChannelsPerFrame = out.mChannelsPerFrame = channels;
    in.mFormatID = kAudioFormatLinearPCM;
    in.mFormatFlags = kLinearPCMFormatFlagIsSignedInteger | kLinearPCMFormatFlagIsPacked;
    in.mBytesPerFrame = in.mBytesPerPacket = channels * 2;
    in.mFramesPerPacket = 1; in.mBitsPerChannel = 16;
    out.mFormatID = kAudioFormatMPEG4AAC; out.mFramesPerPacket = 1024;
    if (AudioConverterNew(&in, &out, &e->audio)) return false;
    UInt32 prime = kConverterPrimeMethod_None;
    AudioConverterSetProperty(e->audio, kAudioConverterPrimeMethod, sizeof(prime), &prime);
    UInt32 bps = bitrate;
    AudioConverterSetProperty(e->audio, kAudioConverterEncodeBitRate, sizeof(bps), &bps);
    UInt32 len = sizeof(e->aac_max);
    if (AudioConverterGetProperty(e->audio, kAudioConverterPropertyMaximumOutputPacketSize, &len, &e->aac_max) || !e->aac_max) return false;
    uint8_t asc[] = { (uint8_t)(2 << 3 | index >> 1), (uint8_t)((index & 1) << 7 | channels << 3) };
    e->csd[0] = CFDataCreate(NULL, asc, sizeof(asc));
    return e->csd[0] != NULL;
}

static void destroy_encoder(encoder *e)
{
    if (!e) return;
    if (e->video) { VTCompressionSessionInvalidate(e->video); CFRelease(e->video); }
    if (e->pixel_pool) CVPixelBufferPoolRelease(e->pixel_pool);
    if (e->audio) AudioConverterDispose(e->audio);
    for (int i = 0; i < 2; i++) if (e->csd[i]) CFRelease(e->csd[i]);
    while (e->first) { packet *p = e->first; e->first = p->next; free(p); }
    pthread_mutex_destroy(&e->lock);
    free(e->rgba); free(e);
}

NAT(E_open)
{
    (void)self;
    ret->j = 0;
    encoder *e = calloc(1, sizeof(*e));
    if (!e) return true;
    pthread_mutex_init(&e->lock, NULL);
    e->tail = &e->first;
    bool ok = a[0].z ? open_video(e, a[1].i, a[2].i, a[3].i, a[4].i, a[5].i, a[6].i)
                     : open_audio(e, a[1].i, a[2].i, a[4].i);
    if (!ok) { destroy_encoder(e); return true; }
    ret->j = (int64_t)(uintptr_t)e;
    return true;
}

NAT(E_glFrame)
{
    (void)self;
    encoder *e = ENC;
    ret->j = 0;
    if (!e->rgba) e->rgba = malloc((size_t)e->width * e->height * 4);
    if (!e->rgba) return true;
    if (!tl_egl_read_rgba(e->rgba, e->width, e->height)) {
        tl_log_line("media: export frame readback failed at frame %lld", (long long)e->video_frames);
        return true;
    }
    CVPixelBufferRef pixel = NULL;
    if (e->pixel_pool) CVPixelBufferPoolCreatePixelBuffer(NULL, e->pixel_pool, &pixel);
    if (!pixel && CVPixelBufferCreate(NULL, e->width, e->height, kCVPixelFormatType_32BGRA, NULL, &pixel)) return true;
    if (CVPixelBufferLockBaseAddress(pixel, 0)) { CVPixelBufferRelease(pixel); return true; }
    uint8_t *dst = CVPixelBufferGetBaseAddress(pixel);
    size_t stride = CVPixelBufferGetBytesPerRow(pixel);
    for (int y = 0; y < e->height; y++) {
        const uint8_t *row = e->rgba + (size_t)(e->height - 1 - y) * e->width * 4;
        uint8_t *out = dst + (size_t)y * stride;
        for (int x = 0; x < e->width; x++, row += 4, out += 4) {
            out[0] = row[2]; out[1] = row[1]; out[2] = row[0]; out[3] = 255;
        }
    }
    CVPixelBufferUnlockBaseAddress(pixel, 0);
    CMTime time = a[1].j >= 0 ? CMTimeMake(a[1].j, 1000000) : CMTimeMake(e->video_frames, e->fps);
    e->video_frames++;
    OSStatus status = VTCompressionSessionEncodeFrame(e->video, pixel, time, CMTimeMake(1, e->fps), NULL, NULL, NULL);
    CVPixelBufferRelease(pixel);
    pthread_mutex_lock(&e->lock);
    // The first packet exposes AVC configuration. Later frames can overlap
    // render work with encoding, while keeping the encoder queue bounded.
    bool drain = e->video_completed == 0 || e->video_frames - e->video_completed >= 4;
    pthread_mutex_unlock(&e->lock);
    if (!status && drain) status = VTCompressionSessionCompleteFrames(e->video, time);
    pthread_mutex_lock(&e->lock);
    ret->z = !status && !e->error;
    if (status || e->error) {
        tl_log_line("media: export frame %lld failed (submission %d, encoder %d)",
            (long long)(e->video_frames - 1), (int)status, (int)e->error);
    }
    pthread_mutex_unlock(&e->lock);
    return true;
}

/* A temporary lack of PCM is distinct from EOS: AudioConverter may retain a partial AAC frame. */
enum { PCM_PENDING = 0x6873706e };

typedef struct {
    const uint8_t *bytes;
    UInt32 remaining, channels;
    bool eos;
} pcm_input;

static OSStatus feed_pcm(AudioConverterRef converter, UInt32 *frames, AudioBufferList *data,
                         AudioStreamPacketDescription **description, void *context)
{
    (void)converter; (void)description;
    pcm_input *input = context;
    if (*frames > input->remaining) *frames = input->remaining;
    UInt32 count = *frames * input->channels * 2;
    data->mNumberBuffers = 1;
    data->mBuffers[0] = (AudioBuffer){ input->channels, count, (void *)input->bytes };
    if (count) input->bytes += count;
    input->remaining -= *frames;
    return count || input->eos ? noErr : PCM_PENDING;
}

static bool encode_audio(encoder *e, pcm_input *input)
{
    for (;;) {
        packet *p = calloc(1, sizeof(*p) + e->aac_max);
        if (!p) return false;
        AudioBufferList out = { 1, {{ (UInt32)e->channels, e->aac_max, p->data }} };
        AudioStreamPacketDescription desc = {0};
        UInt32 count = 1;
        OSStatus result = AudioConverterFillComplexBuffer(e->audio, feed_pcm, input, &count, &out, &desc);
        if (result != noErr && result != PCM_PENDING) {
            tl_log_line("media: AAC conversion failed (%d)", (int)result);
            free(p);
            return false;
        }
        UInt32 size = desc.mDataByteSize;
        if (!size && result == noErr && count == 1) size = out.mBuffers[0].mDataByteSize;
        if (count == 1 && size && size <= e->aac_max) {
            p->length = size;
            p->pts = e->pcm_pts + e->audio_packets * 1024 * 1000000 / e->rate;
            e->audio_packets++;
            append(e, p);
        } else {
            free(p);
            return true;
        }
        if (result == PCM_PENDING) return true;
    }
}

static bool encode_pcm_block(encoder *e)
{
    pcm_input input = { e->pending_pcm, 1024, (UInt32)e->channels, false };
    bool ok = encode_audio(e, &input);
    e->pending_frames = 0;
    return ok && input.remaining == 0;
}

NAT(E_pcm)
{
    (void)self;
    encoder *e = ENC;
    jobj *bytes = a[1].l;
    ret->j = 0;
    UInt32 frame_bytes = (UInt32)e->channels * 2;
    if (!bytes || !frame_bytes || bytes->arr.len % frame_bytes) return true;
    if (!e->audio_started) { e->audio_started = true; e->pcm_pts = a[2].j; }
    const uint8_t *src = bytes->arr.data;
    for (UInt32 remaining = bytes->arr.len / frame_bytes; remaining > 0;) {
        UInt32 frames = 1024 - e->pending_frames;
        if (frames > remaining) frames = remaining;
        size_t size = (size_t)frames * frame_bytes;
        memcpy(e->pending_pcm + (size_t)e->pending_frames * frame_bytes, src, size);
        e->pending_frames += frames;
        remaining -= frames;
        src += size;
        if (e->pending_frames == 1024 && !encode_pcm_block(e)) return true;
    }
    ret->z = true;
    return true;
}

NAT(E_finish)
{
    (void)self;
    encoder *e = ENC;
    ret->j = 0;
    if (e->video) {
        OSStatus status = VTCompressionSessionCompleteFrames(e->video, kCMTimeInvalid);
        pthread_mutex_lock(&e->lock);
        ret->z = !status && !e->error;
        pthread_mutex_unlock(&e->lock);
    } else {
        if (e->pending_frames) {
            size_t frame_bytes = (size_t)e->channels * 2;
            memset(e->pending_pcm + e->pending_frames * frame_bytes, 0, (1024 - e->pending_frames) * frame_bytes);
            if (!encode_pcm_block(e)) return true;
        }
        pcm_input input = { NULL, 0, (UInt32)e->channels, true };
        ret->z = !e->audio_started || encode_audio(e, &input);
    }
    return true;
}

static jobj *byte_array(const uint8_t *bytes, size_t length)
{
    jobj *result = tl_jni_new_prim_array('B', (uint32_t)length);
    if (result) memcpy(result->arr.data, bytes, length);
    return result;
}

NAT(E_csd)
{
    (void)self;
    encoder *e = ENC;
    pthread_mutex_lock(&e->lock);
    CFDataRef d = e->csd[a[1].i];
    ret->l = d ? byte_array(CFDataGetBytePtr(d), CFDataGetLength(d)) : NULL;
    pthread_mutex_unlock(&e->lock);
    return true;
}

NAT(E_next)
{
    (void)self;
    encoder *e = ENC;
    pthread_mutex_lock(&e->lock);
    packet *p = e->first;
    if (p) {
        e->first = p->next;
        if (!e->first) e->tail = &e->first;
    }
    pthread_mutex_unlock(&e->lock);
    ret->l = NULL;
    if (p) {
        int64_t *info = ((jobj *)a[1].l)->arr.data;
        info[0] = p->pts; info[1] = p->flags;
        ret->l = byte_array(p->data, p->length);
        free(p);
    }
    return true;
}

NAT(E_close) { (void)self; (void)ret; destroy_encoder(ENC); return true; }

dvm_native_fn tl_encoder_native(const char *name, const char *sig)
{
    static const struct { const char *name, *sig; dvm_native_fn fn; } methods[] = {
        { "open", "(ZIIIIII)J", E_open },
        { "glFrame", "(JJ)Z", E_glFrame }, { "pcm", "(J[BJ)Z", E_pcm },
        { "finish", "(J)Z", E_finish }, { "csd", "(JI)[B", E_csd },
        { "next", "(J[J)[B", E_next }, { "close", "(J)V", E_close },
    };
    for (size_t i = 0; i < sizeof(methods) / sizeof(methods[0]); i++)
        if (!strcmp(methods[i].name, name) && !strcmp(methods[i].sig, sig)) return methods[i].fn;
    return NULL;
}
