package husk;

/** VideoToolbox H.264 surface encoding and AudioToolbox AAC-LC encoding. */
public final class MediaEncoderNative {
    private MediaEncoderNative() {}
    public static native long open(boolean video, int widthOrRate, int heightOrChannels, int fps, int bitrate, int interval, int profile);
    public static native boolean glFrame(long encoder, long ptsUs);
    public static native boolean pcm(long encoder, byte[] pcm, long ptsUs);
    public static native boolean finish(long encoder);
    public static native byte[] csd(long encoder, int index);
    public static native byte[] next(long encoder, long[] info);
    public static native void close(long encoder);
}
