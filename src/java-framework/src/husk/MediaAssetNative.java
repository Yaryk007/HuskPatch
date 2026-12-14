package husk;

/** Local media tracks and thumbnails from the iOS AVFoundation stack. */
public final class MediaAssetNative {
    private MediaAssetNative() {}
    public static native String descriptorPath(int fd);
    public static native long open(String path);
    public static native void close(long asset);
    public static native int count(long asset);
    public static native String track(long asset, int index, long[] info);
    public static native byte[] config(long asset, int index);
    public static native long reader(long asset, int index, long startUs);
    public static native void closeReader(long reader);
    /** Returns sample size, 0 at end, or the negated required capacity. */
    public static native int next(long reader, long[] info, byte[] data);
    /** Advances an index reader to a sync sample without copying its compressed data. */
    public static native long nextSyncTime(long reader);
    public static native byte[] thumbnail(long asset, long timeUs, int width, int height, int option);
}
