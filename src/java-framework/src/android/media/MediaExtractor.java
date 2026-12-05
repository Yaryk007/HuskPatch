package android.media;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import husk.Audio;
import husk.MediaAssetNative;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Map;

/** Reads local movies through AVFoundation and exposes their compressed samples to Android apps. */
@SuppressWarnings({"rawtypes", "deprecation"})
public final class MediaExtractor {
    public static final int SAMPLE_FLAG_SYNC = 1, SAMPLE_FLAG_ENCRYPTED = 2, SAMPLE_FLAG_PARTIAL_FRAME = 4;
    public static final int SEEK_TO_PREVIOUS_SYNC = 0, SEEK_TO_NEXT_SYNC = 1, SEEK_TO_CLOSEST_SYNC = 2;
    private static final byte[] START = {0, 0, 0, 1};
    private long asset;
    private Cursor[] cursors = new Cursor[0];
    private long position;
    private android.media.metrics.LogSessionId session;

    public MediaExtractor() {}
    public void setDataSource(String path) throws IOException {
        if (asset != 0) throw new IllegalStateException("Data source already set");
        if (path == null) throw new IllegalArgumentException("No media path");
        if (path.startsWith("file:")) path = Uri.parse(path).getPath();
        asset = MediaAssetNative.open(path);
        if (asset == 0) throw new IOException("Could not open local media");
        int count = MediaAssetNative.count(asset);
        cursors = new Cursor[count];
        for (int index = 0; index < count; index++) cursors[index] = new Cursor(index);
    }
    public void setDataSource(String path, Map headers) throws IOException { setDataSource(path); }
    public void setDataSource(FileDescriptor fd) throws IOException { setDataSource(fd, 0, -1); }
    public void setDataSource(FileDescriptor fd, long offset, long length) throws IOException {
        if (offset != 0) throw new IOException("Media inside a file segment is unavailable");
        String path = MediaAssetNative.descriptorPath(Audio.fdOf(fd));
        if (path == null) throw new IOException("Could not resolve local media descriptor");
        setDataSource(path);
    }
    public void setDataSource(AssetFileDescriptor fd) throws IOException {
        setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
    }
    public void setDataSource(Context context, Uri uri, Map headers) throws IOException {
        if (uri.getScheme() == null || "file".equals(uri.getScheme())) {
            setDataSource(uri.getPath());
            return;
        }
        try (ParcelFileDescriptor fd = context.getContentResolver().openFileDescriptor(uri, "r")) {
            if (fd == null) throw new IOException("Could not open local media URI");
            setDataSource(fd.getFileDescriptor());
        }
    }
    public void setDataSource(MediaDataSource source) throws IOException { throw new IOException("Local file media required"); }

    public int getTrackCount() { return cursors.length; }
    public MediaFormat getTrackFormat(int index) {
        Cursor cursor = cursor(index);
        return new MediaFormat(cursor.format);
    }
    private Cursor cursor(int index) {
        if (index < 0 || index >= cursors.length) throw new IllegalArgumentException("Invalid track index");
        return cursors[index];
    }
    public void selectTrack(int index) {
        Cursor cursor = cursor(index);
        if (!cursor.selected) { cursor.selected = true; cursor.open(position); }
    }
    public void unselectTrack(int index) {
        Cursor cursor = cursor(index);
        cursor.selected = false;
        cursor.close();
    }
    public void seekTo(long timeUs, int mode) {
        if (mode < SEEK_TO_PREVIOUS_SYNC || mode > SEEK_TO_CLOSEST_SYNC) throw new IllegalArgumentException("Invalid seek mode");
        position = Math.max(0, timeUs);
        for (Cursor cursor : cursors) if (cursor.selected) cursor.seek(position, mode);
    }
    private Cursor current() {
        Cursor result = null;
        for (Cursor cursor : cursors) {
            if (cursor.selected && cursor.sample != null && (result == null || cursor.dts() < result.dts())) result = cursor;
        }
        return result;
    }
    public boolean advance() {
        Cursor cursor = current();
        if (cursor == null) return false;
        position = Math.max(0, cursor.pts());
        cursor.next();
        return current() != null;
    }
    public long getSampleTime() { Cursor c = current(); return c == null ? -1 : c.pts(); }
    public int getSampleTrackIndex() { Cursor c = current(); return c == null ? -1 : c.index; }
    public long getSampleSize() { Cursor c = current(); return c == null ? -1 : c.sample.length; }
    public int getSampleFlags() { Cursor c = current(); return c == null ? -1 : (int)c.info[2]; }
    public int readSampleData(ByteBuffer data, int offset) {
        Cursor cursor = current();
        if (cursor == null) return -1;
        if (offset < 0 || offset > data.capacity() - cursor.sample.length) throw new IllegalArgumentException("Sample exceeds buffer");
        data.clear();
        data.position(offset);
        data.put(cursor.sample);
        data.limit(data.position());
        data.position(offset);
        return cursor.sample.length;
    }
    public void release() {
        for (Cursor cursor : cursors) cursor.close();
        cursors = new Cursor[0];
        if (asset != 0) MediaAssetNative.close(asset);
        asset = 0;
    }
    @Override protected void finalize() { release(); }
    public boolean getSampleCryptoInfo(MediaCodec.CryptoInfo info) { return false; }
    public long getCachedDuration() { return -1; }
    public boolean hasCacheReachedEndOfStream() { return false; }
    public java.util.List getAudioPresentations(int index) { return java.util.Collections.emptyList(); }
    public CasInfo getCasInfo(int index) { return null; }
    public DrmInitData getDrmInitData() { return null; }
    public Map getPsshInfo() { return null; }
    public android.os.PersistableBundle getMetrics() { return new android.os.PersistableBundle(); }
    public void setMediaCas(MediaCas cas) {}
    public void setLogSessionId(android.media.metrics.LogSessionId id) { session = id; }
    public android.media.metrics.LogSessionId getLogSessionId() { return session; }

    private final class Cursor {
        final int index;
        final String mime;
        final MediaFormat format;
        final long[] info = new long[3];
        int lengthSize;
        long reader;
        byte[] sample;
        boolean selected;
        Cursor(int index) {
            this.index = index;
            long[] description = new long[5];
            String type = MediaAssetNative.track(asset, index, description);
            mime = type == null ? "application/octet-stream" : type;
            if (mime.startsWith("video/")) {
                format = MediaFormat.createVideoFormat(mime, (int)description[1], (int)description[2]);
                format.setInteger(MediaFormat.KEY_ROTATION, (int)description[3]);
                if (description[4] > 0) format.setFloat(MediaFormat.KEY_FRAME_RATE, description[4] / 1000f);
            } else if (mime.startsWith("audio/")) {
                format = MediaFormat.createAudioFormat(mime, (int)description[1], (int)description[2]);
            } else {
                format = new MediaFormat();
                format.setString(MediaFormat.KEY_MIME, mime);
            }
            format.setLong(MediaFormat.KEY_DURATION, description[0]);
            byte[] config = MediaAssetNative.config(asset, index);
            if (config != null) setConfig(config);
        }
        void setConfig(byte[] config) {
            if (MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime) && config.length >= 7) {
                ByteBuffer atoms = ByteBuffer.wrap(config);
                lengthSize = (config[4] & 3) + 1;
                atoms.position(5);
                putConfig(atoms, atoms.get() & 31, "csd-0");
                if (atoms.hasRemaining()) putConfig(atoms, atoms.get() & 255, "csd-1");
            } else if (MediaFormat.MIMETYPE_VIDEO_HEVC.equals(mime) && config.length >= 23) {
                lengthSize = (config[21] & 3) + 1;
                ByteBuffer atoms = ByteBuffer.wrap(config);
                atoms.position(22);
                int count = atoms.get() & 255;
                ByteArrayOutputStream nalUnits = new ByteArrayOutputStream();
                for (int i = 0; i < count && atoms.remaining() >= 3; i++) {
                    atoms.get();
                    if (!readConfig(atoms, atoms.getShort() & 65535, nalUnits)) return;
                }
                format.setByteBuffer("csd-0", ByteBuffer.wrap(nalUnits.toByteArray()));
            } else {
                format.setByteBuffer("csd-0", ByteBuffer.wrap(config));
            }
        }
        void putConfig(ByteBuffer atoms, int count, String key) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            if (count > 0 && readConfig(atoms, count, out)) format.setByteBuffer(key, ByteBuffer.wrap(out.toByteArray()));
        }
        void close() {
            if (reader != 0) MediaAssetNative.closeReader(reader);
            reader = 0; sample = null;
        }
        void open(long start) {
            close();
            reader = MediaAssetNative.reader(asset, index, start);
            next();
        }
        void seek(long pts, int mode) {
            // For previous-sync, locate the keyframe on the sample timeline before reopening at its timestamp.
            if (pts == 0 || mode == SEEK_TO_NEXT_SYNC || !mime.startsWith("video/")) {
                open(pts);
                while (sample != null && mime.startsWith("video/") && (info[2] & SAMPLE_FLAG_SYNC) == 0) next();
                return;
            }
            open(0);
            long previous = 0;
            while (sample != null) {
                if ((info[2] & SAMPLE_FLAG_SYNC) != 0) {
                    if (pts() > pts) {
                        if (mode == SEEK_TO_CLOSEST_SYNC && pts() - pts < pts - previous) return;
                        break;
                    }
                    previous = pts();
                    if (previous == pts) return;
                }
                next();
            }
            open(previous);
        }
        void next() {
            sample = reader == 0 ? null : MediaAssetNative.next(reader, info);
            if (sample != null && lengthSize > 0) sample = annexB(sample, lengthSize);
        }
        long pts() { return info[0]; }
        long dts() { return info[1] == Long.MIN_VALUE ? info[0] : info[1]; }
    }
    private static boolean readConfig(ByteBuffer atoms, int count, ByteArrayOutputStream out) {
        for (int i = 0; i < count; i++) {
            if (atoms.remaining() < 2) return false;
            byte[] nal = new byte[atoms.getShort() & 65535];
            if (nal.length > atoms.remaining()) return false;
            atoms.get(nal);
            out.write(START, 0, START.length);
            out.write(nal, 0, nal.length);
        }
        return true;
    }
    private static byte[] annexB(byte[] sample, int lengthSize) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(sample.length);
        for (int offset = 0; offset < sample.length;) {
            if (sample.length - offset < lengthSize) return null;
            int size = 0;
            for (int b = 0; b < lengthSize; b++) size = size << 8 | sample[offset++] & 255;
            if (size <= 0 || size > sample.length - offset) return null;
            out.write(START, 0, START.length);
            out.write(sample, offset, size);
            offset += size;
        }
        return out.toByteArray();
    }
    public static final class CasInfo {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public byte[] getPrivateData() { return (byte[]) huskProps.get("PrivateData"); }
        public android.media.MediaCas.Session getSession() { return (android.media.MediaCas.Session) huskProps.get("Session"); }
        public int getSystemId() { return (huskProps.get("SystemId") instanceof Integer ? (Integer) huskProps.get("SystemId") : 0); }
        protected CasInfo() {}
    }
    public static final class MetricsConstants {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public static final java.lang.String FORMAT = "android.media.mediaextractor.fmt";
        public static final java.lang.String MIME_TYPE = "android.media.mediaextractor.mime";
        public static final java.lang.String TRACKS = "android.media.mediaextractor.ntrk";
        protected MetricsConstants() {}
    }
}
