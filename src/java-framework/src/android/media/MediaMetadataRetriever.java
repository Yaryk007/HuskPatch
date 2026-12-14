package android.media;

@SuppressWarnings({"unchecked", "rawtypes", "deprecation"})
public class MediaMetadataRetriever implements java.lang.AutoCloseable {
    private long asset;
    public static final int METADATA_KEY_ALBUM = 1;
    public static final int METADATA_KEY_ALBUMARTIST = 13;
    public static final int METADATA_KEY_ARTIST = 2;
    public static final int METADATA_KEY_AUTHOR = 3;
    public static final int METADATA_KEY_BITRATE = 20;
    public static final int METADATA_KEY_BITS_PER_SAMPLE = 39;
    public static final int METADATA_KEY_CAPTURE_FRAMERATE = 25;
    public static final int METADATA_KEY_CD_TRACK_NUMBER = 0;
    public static final int METADATA_KEY_COLOR_RANGE = 37;
    public static final int METADATA_KEY_COLOR_STANDARD = 35;
    public static final int METADATA_KEY_COLOR_TRANSFER = 36;
    public static final int METADATA_KEY_COMPILATION = 15;
    public static final int METADATA_KEY_COMPOSER = 4;
    public static final int METADATA_KEY_DATE = 5;
    public static final int METADATA_KEY_DISC_NUMBER = 14;
    public static final int METADATA_KEY_DURATION = 9;
    public static final int METADATA_KEY_EXIF_LENGTH = 34;
    public static final int METADATA_KEY_EXIF_OFFSET = 33;
    public static final int METADATA_KEY_GENRE = 6;
    public static final int METADATA_KEY_HAS_AUDIO = 16;
    public static final int METADATA_KEY_HAS_IMAGE = 26;
    public static final int METADATA_KEY_HAS_VIDEO = 17;
    public static final int METADATA_KEY_IMAGE_COUNT = 27;
    public static final int METADATA_KEY_IMAGE_HEIGHT = 30;
    public static final int METADATA_KEY_IMAGE_PRIMARY = 28;
    public static final int METADATA_KEY_IMAGE_ROTATION = 31;
    public static final int METADATA_KEY_IMAGE_WIDTH = 29;
    public static final int METADATA_KEY_IS_DRM = 22;
    public static final int METADATA_KEY_LOCATION = 23;
    public static final int METADATA_KEY_MIMETYPE = 12;
    public static final int METADATA_KEY_NUM_TRACKS = 10;
    public static final int METADATA_KEY_SAMPLERATE = 38;
    public static final int METADATA_KEY_TIMED_TEXT_LANGUAGES = 21;
    public static final int METADATA_KEY_TITLE = 7;
    public static final int METADATA_KEY_VIDEO_CODEC_MIME_TYPE = 40;
    public static final int METADATA_KEY_VIDEO_FRAME_COUNT = 32;
    public static final int METADATA_KEY_VIDEO_HEIGHT = 19;
    public static final int METADATA_KEY_VIDEO_ROTATION = 24;
    public static final int METADATA_KEY_VIDEO_WIDTH = 18;
    public static final int METADATA_KEY_WRITER = 11;
    public static final int METADATA_KEY_XMP_LENGTH = 42;
    public static final int METADATA_KEY_XMP_OFFSET = 41;
    public static final int METADATA_KEY_YEAR = 8;
    public static final int OPTION_CLOSEST = 3;
    public static final int OPTION_CLOSEST_SYNC = 2;
    public static final int OPTION_NEXT_SYNC = 1;
    public static final int OPTION_PREVIOUS_SYNC = 0;
    public MediaMetadataRetriever() {}
    public void close() { release(); }
    public String extractMetadata(int key) {
        if (asset == 0) return null;
        long[] info = new long[5];
        int count = husk.MediaAssetNative.count(asset);
        if (key == METADATA_KEY_NUM_TRACKS) return Integer.toString(count);
        long duration = 0;
        for (int i = 0; i < count; i++) {
            String mime = husk.MediaAssetNative.track(asset, i, info);
            if (mime == null) continue;
            duration = Math.max(duration, info[0]);
            if (mime.startsWith("video/")) {
                switch (key) {
                    case METADATA_KEY_HAS_VIDEO: return "yes";
                    case METADATA_KEY_VIDEO_WIDTH: return Long.toString(info[1]);
                    case METADATA_KEY_VIDEO_HEIGHT: return Long.toString(info[2]);
                    case METADATA_KEY_VIDEO_ROTATION: return Long.toString(info[3]);
                    case METADATA_KEY_CAPTURE_FRAMERATE: return Float.toString(info[4] / 1000f);
                    case METADATA_KEY_VIDEO_FRAME_COUNT: return Long.toString(Math.round(info[0] / 1000000d * info[4] / 1000d));
                    case METADATA_KEY_VIDEO_CODEC_MIME_TYPE: return mime;
                    case METADATA_KEY_MIMETYPE: return "video/mp4";
                    default: break;
                }
            }
            if (mime.startsWith("audio/")) {
                if (key == METADATA_KEY_HAS_AUDIO) return "yes";
                if (key == METADATA_KEY_SAMPLERATE) return Long.toString(info[1]);
            }
        }
        return key == METADATA_KEY_DURATION ? Long.toString(duration / 1000) : null;
    }
    @Override protected void finalize() { release(); }
    public byte[] getEmbeddedPicture() { return null; }
    public android.graphics.Bitmap getFrameAtIndex(int p0) { return null; }
    public android.graphics.Bitmap getFrameAtIndex(int p0, android.media.MediaMetadataRetriever.BitmapParams p1) { return null; }
    public android.graphics.Bitmap getFrameAtTime() { return getFrameAtTime(-1); }
    public android.graphics.Bitmap getFrameAtTime(long timeUs) { return getFrameAtTime(timeUs, OPTION_CLOSEST_SYNC); }
    public android.graphics.Bitmap getFrameAtTime(long timeUs, int option) { return frame(timeUs, option, 0, 0); }
    public android.graphics.Bitmap getFrameAtTime(long timeUs, int option, BitmapParams params) { return getFrameAtTime(timeUs, option); }
    public java.util.List getFramesAtIndex(int p0, int p1) { return new java.util.ArrayList(); }
    public java.util.List getFramesAtIndex(int p0, int p1, android.media.MediaMetadataRetriever.BitmapParams p2) { return new java.util.ArrayList(); }
    public android.graphics.Bitmap getImageAtIndex(int p0) { return null; }
    public android.graphics.Bitmap getImageAtIndex(int p0, android.media.MediaMetadataRetriever.BitmapParams p1) { return null; }
    public android.graphics.Bitmap getPrimaryImage() { return null; }
    public android.graphics.Bitmap getPrimaryImage(android.media.MediaMetadataRetriever.BitmapParams p0) { return null; }
    public android.graphics.Bitmap getScaledFrameAtTime(long timeUs, int option, int width, int height) {
        return frame(timeUs, option, width, height);
    }
    public android.graphics.Bitmap getScaledFrameAtTime(long timeUs, int option, int width, int height, BitmapParams params) {
        return frame(timeUs, option, width, height);
    }
    public android.graphics.Bitmap getThumbnailImageAtIndex(int index, BitmapParams params, int targetSize, int maxPixels) { return null; }
    private android.graphics.Bitmap frame(long timeUs, int option, int width, int height) {
        if (asset == 0) return null;
        byte[] bytes = husk.MediaAssetNative.thumbnail(asset, timeUs, width, height, option);
        return bytes == null ? null : android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
    }
    public void release() {
        if (asset != 0) husk.MediaAssetNative.close(asset);
        asset = 0;
    }
    public void setDataSource(android.content.Context context, android.net.Uri uri) {
        if (uri.getScheme() == null || "file".equals(uri.getScheme())) {
            setDataSource(uri.getPath());
            return;
        }
        try (android.os.ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(uri, "r")) {
            if (fd == null) throw new IllegalArgumentException("Could not open local media URI");
            setDataSource(fd.getFileDescriptor());
        } catch (java.io.IOException e) { throw new IllegalArgumentException("Could not open local media URI", e); }
    }
    public void setDataSource(MediaDataSource source) { throw new IllegalArgumentException("Local file media required"); }
    public void setDataSource(java.io.FileDescriptor fd) { setDataSource(fd, 0, -1); }
    public void setDataSource(java.io.FileDescriptor fd, long offset, long length) {
        if (offset != 0) throw new IllegalArgumentException("Media inside a file segment is unavailable");
        String path = husk.MediaAssetNative.descriptorPath(husk.Audio.fdOf(fd));
        if (path == null) throw new IllegalArgumentException("Could not resolve local media descriptor");
        setDataSource(path);
    }
    public void setDataSource(String path) {
        if (path == null) throw new IllegalArgumentException("No media path");
        if (path.startsWith("file:")) path = android.net.Uri.parse(path).getPath();
        long next = husk.MediaAssetNative.open(path);
        if (next == 0) throw new IllegalArgumentException("Could not open local media");
        release();
        asset = next;
    }
    public void setDataSource(String path, java.util.Map headers) { setDataSource(path); }
    public static final class BitmapParams {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public BitmapParams() {}
        public android.graphics.Bitmap.Config getActualConfig() { return (android.graphics.Bitmap.Config) huskProps.get("ActualConfig"); }
        public android.graphics.Bitmap.Config getPreferredConfig() { return (android.graphics.Bitmap.Config) huskProps.get("PreferredConfig"); }
        public void setPreferredConfig(android.graphics.Bitmap.Config p0) { huskProps.put("PreferredConfig", p0); }
    }
}
