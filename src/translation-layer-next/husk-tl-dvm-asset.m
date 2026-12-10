/* SPDX-License-Identifier: GPL-2.0-or-later */
#import <AVFoundation/AVFoundation.h>
#import <ImageIO/ImageIO.h>
#include <fcntl.h>
#include <math.h>
#include <sys/param.h>
#include <unistd.h>
#include "husk-tl-dvm-internal.h"

const char *tl_path_resolve(const char *path, char *buf, size_t n);

@interface TLAssetCursor : NSObject
@property(nonatomic, strong) AVAssetReader *reader;
@property(nonatomic, strong) AVAssetReaderTrackOutput *output;
@end
@implementation TLAssetCursor
#if !__has_feature(objc_arc)
- (void)dealloc
{
    [_reader release];
    [_output release];
    [super dealloc];
}
#endif
@end

#define NAT(fn) static bool fn(jobj *self, const jvalue *a, jvalue *ret)
#define ASSET ((__bridge AVURLAsset *)(void *)(uintptr_t)a[0].j)
#define CURSOR ((__bridge TLAssetCursor *)(void *)(uintptr_t)a[0].j)

static int64_t us(CMTime t) { return CMTIME_IS_NUMERIC(t) ? CMTimeConvertScale(t, 1000000, kCMTimeRoundingMethod_Default).value : 0; }

static AVAssetTrack *track(AVAsset *asset, int index)
{
    NSArray<AVAssetTrack *> *tracks = asset.tracks;
    return index >= 0 && (NSUInteger)index < tracks.count ? tracks[(NSUInteger)index] : nil;
}

static CMFormatDescriptionRef format_of(AVAssetTrack *t) { return (__bridge CMFormatDescriptionRef)t.formatDescriptions.firstObject; }

static jobj *copy_bytes(const void *data, size_t size)
{
    if (!data || !size || size > INT32_MAX) return NULL;
    jobj *result = tl_jni_new_prim_array('B', (uint32_t)size);
    if (result) memcpy(result->arr.data, data, size);
    return result;
}

NAT(A_descriptorPath)
{
    (void)self;
    char path[MAXPATHLEN];
    ret->l = a[0].i >= 0 && fcntl(a[0].i, F_GETPATH, path) != -1 ? dvm_new_string_utf8(path) : NULL;
    return true;
}

NAT(A_open)
{
    (void)self;
    ret->j = 0;
    @autoreleasepool {
        const char *name = tl_jni_string(a[0].l);
        if (!name) return true;
        char resolved[2048];
        NSString *path = [NSString stringWithUTF8String:tl_path_resolve(name, resolved, sizeof(resolved))];
        if (!path || ![[NSFileManager defaultManager] isReadableFileAtPath:path]) return true;
        AVURLAsset *asset = [AVURLAsset URLAssetWithURL:[NSURL fileURLWithPath:path]
            options:@{ AVURLAssetPreferPreciseDurationAndTimingKey: @YES }];
        if (asset.tracks.count) ret->j = (int64_t)(uintptr_t)CFBridgingRetain(asset);
    }
    return true;
}
NAT(A_close)
{
    (void)self; (void)ret;
    if (a[0].j) CFRelease((CFTypeRef)(uintptr_t)a[0].j);
    return true;
}
NAT(A_count) { (void)self; @autoreleasepool { ret->j = ASSET.tracks.count; } return true; }

NAT(A_track)
{
    (void)self;
    ret->l = NULL;
    @autoreleasepool {
        AVAssetTrack *t = track(ASSET, a[1].i);
        CMFormatDescriptionRef f = format_of(t);
        if (!f) return true;
        uint32_t codec = CMFormatDescriptionGetMediaSubType(f);
        const char *mime = NULL;
        int64_t *info = ((jobj *)a[2].l)->arr.data;
        memset(info, 0, 5 * sizeof(*info));
        info[0] = us(t.timeRange.duration);
        if ([t.mediaType isEqual:AVMediaTypeVideo]) {
            if (codec == kCMVideoCodecType_H264) mime = "video/avc";
            else if (codec == kCMVideoCodecType_HEVC) mime = "video/hevc";
            else if (codec == kCMVideoCodecType_MPEG4Video) mime = "video/mp4v-es";
            else mime = "video/unknown";
            CMVideoDimensions size = CMVideoFormatDescriptionGetDimensions(f);
            CGAffineTransform transform = t.preferredTransform;
            info[1] = size.width; info[2] = size.height;
            info[3] = (360 + (int)lround(atan2(transform.b, transform.a) * 180 / M_PI)) % 360;
            info[4] = (int64_t)(t.nominalFrameRate * 1000);
        } else if ([t.mediaType isEqual:AVMediaTypeAudio]) {
            if (codec == kAudioFormatMPEG4AAC || codec == kAudioFormatMPEG4AAC_HE || codec == kAudioFormatMPEG4AAC_HE_V2) mime = "audio/mp4a-latm";
            else if (codec == kAudioFormatMPEGLayer3) mime = "audio/mpeg";
            else mime = "audio/unknown";
            const AudioStreamBasicDescription *st = CMAudioFormatDescriptionGetStreamBasicDescription(f);
            if (st) { info[1] = (int64_t)st->mSampleRate; info[2] = st->mChannelsPerFrame; }
        }
        if (mime) ret->l = dvm_new_string_utf8(mime);
    }
    return true;
}

NAT(A_config)
{
    (void)self;
    ret->l = NULL;
    @autoreleasepool {
        CMFormatDescriptionRef f = format_of(track(ASSET, a[1].i));
        if (!f) return true;
        uint32_t codec = CMFormatDescriptionGetMediaSubType(f);
        if (codec == kCMVideoCodecType_H264 || codec == kCMVideoCodecType_HEVC) {
            CFDictionaryRef atoms = CMFormatDescriptionGetExtension(f, kCMFormatDescriptionExtension_SampleDescriptionExtensionAtoms);
            CFDataRef data = atoms ? CFDictionaryGetValue(atoms, codec == kCMVideoCodecType_H264 ? CFSTR("avcC") : CFSTR("hvcC")) : NULL;
            if (data && CFGetTypeID(data) == CFDataGetTypeID())
                ret->l = copy_bytes(CFDataGetBytePtr(data), CFDataGetLength(data));
        } else if (codec == kAudioFormatMPEG4AAC) {
            const AudioStreamBasicDescription *st = CMAudioFormatDescriptionGetStreamBasicDescription(f);
            if (!st) return true;
            const int rates[] = {96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350};
            for (size_t i = 0; i < sizeof(rates) / sizeof(rates[0]); i++) {
                if (rates[i] != st->mSampleRate || st->mChannelsPerFrame > 7) continue;
                uint8_t config[] = { (uint8_t)(2 << 3 | i >> 1), (uint8_t)((i & 1) << 7 | st->mChannelsPerFrame << 3) };
                ret->l = copy_bytes(config, sizeof(config));
                break;
            }
        }
    }
    return true;
}

NAT(A_reader)
{
    (void)self;
    ret->j = 0;
    @autoreleasepool {
        AVAssetTrack *t = track(ASSET, a[1].i);
        if (!t) return true;
        AVAssetReader *reader = [[AVAssetReader alloc] initWithAsset:ASSET error:NULL];
        AVAssetReaderTrackOutput *output = [[AVAssetReaderTrackOutput alloc] initWithTrack:t outputSettings:nil];
        if (reader && output && [reader canAddOutput:output]) {
            output.alwaysCopiesSampleData = NO;
            [reader addOutput:output];
            if (a[2].j > 0) {
                CMTime start = CMTimeMake(a[2].j, 1000000);
                CMTime end = CMTimeRangeGetEnd(t.timeRange);
                if (CMTimeCompare(end, start) <= 0) {
#if !__has_feature(objc_arc)
                    [output release]; [reader release];
#endif
                    return true;
                }
                reader.timeRange = CMTimeRangeFromTimeToTime(start, end);
            }
            if ([reader startReading]) {
                TLAssetCursor *cursor = [[TLAssetCursor alloc] init];
                cursor.reader = reader; cursor.output = output;
                ret->j = (int64_t)(uintptr_t)CFBridgingRetain(cursor);
#if !__has_feature(objc_arc)
                [cursor release];
#endif
            }
        }
#if !__has_feature(objc_arc)
        [output release]; [reader release];
#endif
    }
    return true;
}

NAT(A_closeReader)
{
    (void)self; (void)ret;
    if (a[0].j) {
        @autoreleasepool { [CURSOR.reader cancelReading]; CFRelease((CFTypeRef)(uintptr_t)a[0].j); }
    }
    return true;
}

static bool is_sync_sample(CMSampleBufferRef sample)
{
    CFArrayRef attachments = CMSampleBufferGetSampleAttachmentsArray(sample, false);
    CFDictionaryRef first = attachments && CFArrayGetCount(attachments) ? CFArrayGetValueAtIndex(attachments, 0) : NULL;
    return !first || !CFDictionaryContainsKey(first, kCMSampleAttachmentKey_NotSync);
}

NAT(A_nextSyncTime)
{
    (void)self;
    ret->j = INT64_MIN;
    for (;;) {
        @autoreleasepool {
            CMSampleBufferRef sample = [CURSOR.output copyNextSampleBuffer];
            if (!sample) return true;
            CMTime timestamp = CMSampleBufferGetPresentationTimeStamp(sample);
            bool sync = is_sync_sample(sample) && CMTIME_IS_NUMERIC(timestamp);
            CFRelease(sample);
            if (sync) {
                ret->j = us(timestamp);
                return true;
            }
        }
    }
}

NAT(A_next)
{
    (void)self;
    ret->l = NULL;
    @autoreleasepool {
        CMSampleBufferRef sample = [CURSOR.output copyNextSampleBuffer];
        if (!sample) return true;
        CMBlockBufferRef block = CMSampleBufferGetDataBuffer(sample);
        size_t length = block ? CMBlockBufferGetDataLength(block) : 0;
        if (length > 0 && length <= INT32_MAX) {
            jobj *bytes = tl_jni_new_prim_array('B', (uint32_t)length);
            if (bytes && !CMBlockBufferCopyDataBytes(block, 0, length, bytes->arr.data)) {
                int64_t *info = ((jobj *)a[1].l)->arr.data;
                info[0] = us(CMSampleBufferGetPresentationTimeStamp(sample));
                CMTime dts = CMSampleBufferGetDecodeTimeStamp(sample);
                info[1] = CMTIME_IS_NUMERIC(dts) ? us(dts) : INT64_MIN;
                info[2] = is_sync_sample(sample) ? 1 : 0;
                ret->l = bytes;
            }
        }
        CFRelease(sample);
    }
    return true;
}

NAT(A_thumbnail)
{
    (void)self;
    ret->l = NULL;
    @autoreleasepool {
        AVAssetImageGenerator *generator = [AVAssetImageGenerator assetImageGeneratorWithAsset:ASSET];
        generator.appliesPreferredTrackTransform = YES;
        if (a[2].i > 0 && a[3].i > 0) generator.maximumSize = CGSizeMake(a[2].i, a[3].i);
        if (a[4].i == 0 || a[4].i == 3) generator.requestedTimeToleranceAfter = kCMTimeZero;
        if (a[4].i == 1 || a[4].i == 3) generator.requestedTimeToleranceBefore = kCMTimeZero;
        CMTime time = a[1].j >= 0 ? CMTimeMake(a[1].j, 1000000) : kCMTimeZero;
        CGImageRef image = [generator copyCGImageAtTime:time actualTime:NULL error:NULL];
        if (!image) return true;
        CFMutableDataRef data = CFDataCreateMutable(NULL, 0);
        CGImageDestinationRef dest = data ? CGImageDestinationCreateWithData(data, CFSTR("public.png"), 1, NULL) : NULL;
        if (dest) {
            CGImageDestinationAddImage(dest, image, NULL);
            if (CGImageDestinationFinalize(dest)) ret->l = copy_bytes(CFDataGetBytePtr(data), CFDataGetLength(data));
            CFRelease(dest);
        }
        if (data) CFRelease(data);
        CGImageRelease(image);
    }
    return true;
}

dvm_native_fn tl_asset_native(const char *name, const char *sig)
{
    static const struct { const char *name, *sig; dvm_native_fn fn; } methods[] = {
        { "descriptorPath", "(I)Ljava/lang/String;", A_descriptorPath },
        { "open", "(Ljava/lang/String;)J", A_open }, { "close", "(J)V", A_close },
        { "count", "(J)I", A_count }, { "track", "(JI[J)Ljava/lang/String;", A_track },
        { "config", "(JI)[B", A_config }, { "reader", "(JIJ)J", A_reader }, { "closeReader", "(J)V", A_closeReader },
        { "next", "(J[J)[B", A_next }, { "nextSyncTime", "(J)J", A_nextSyncTime },
        { "thumbnail", "(JJIII)[B", A_thumbnail },
    };
    for (size_t i = 0; i < sizeof(methods) / sizeof(methods[0]); i++)
        if (!strcmp(methods[i].name, name) && !strcmp(methods[i].sig, sig)) return methods[i].fn;
    return NULL;
}
