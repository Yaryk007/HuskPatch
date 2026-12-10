package android.media;

import android.os.ParcelFileDescriptor;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Streams AVC and AAC samples into an MP4, retaining only the sample index until stop. */
public final class MediaMuxer {
    public static final class OutputFormat {
        public static final int MUXER_OUTPUT_MPEG_4 = 0, MUXER_OUTPUT_WEBM = 1, MUXER_OUTPUT_3GPP = 2,
            MUXER_OUTPUT_HEIF = 3, MUXER_OUTPUT_OGG = 4;
        private OutputFormat() {}
    }

    private static final int TIMESCALE = 1000000;
    private final FileOutputStream output;
    private final FileChannel file;
    private final List<Track> tracks = new ArrayList<>();
    private int rotation;
    private long mdat;
    private boolean started, stopped, released;

    public MediaMuxer(String path, int format) throws IOException { this(open(path, format)); }
    public MediaMuxer(FileDescriptor fd, int format) throws IOException { this(open(fd, format)); }
    private MediaMuxer(FileOutputStream output) {
        this.output = output;
        file = output.getChannel();
    }
    private static FileOutputStream open(String path, int format) throws IOException {
        checkFormat(format);
        return new FileOutputStream(path);
    }
    private static FileOutputStream open(FileDescriptor fd, int format) throws IOException {
        checkFormat(format);
        return new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd));
    }
    private static void checkFormat(int format) {
        if (format != OutputFormat.MUXER_OUTPUT_MPEG_4) throw new IllegalArgumentException("Husk muxes MP4");
    }

    public synchronized int addTrack(MediaFormat format) {
        beforeStart();
        try {
            Track track = new Track(format);
            tracks.add(track);
            return tracks.size() - 1;
        } catch (IOException error) {
            throw new IllegalArgumentException("Invalid codec configuration", error);
        }
    }
    public synchronized void setOrientationHint(int degrees) {
        beforeStart();
        if (degrees != 0 && degrees != 90 && degrees != 180 && degrees != 270) throw new IllegalArgumentException("Invalid orientation");
        rotation = degrees;
    }
    public void setLocation(float latitude, float longitude) {
        throw new UnsupportedOperationException("MP4 location metadata is unavailable");
    }
    private void beforeStart() {
        if (started || stopped || released) throw new IllegalStateException("Muxer has already started or closed");
    }
    private void whileStarted() {
        if (!started || stopped || released) throw new IllegalStateException("Muxer is not writing samples");
    }
    public synchronized void start() {
        beforeStart();
        if (tracks.isEmpty()) throw new IllegalStateException("No MP4 tracks");
        try {
            file.truncate(0);
            file.position(0);
            output.write(box("ftyp", d -> { d.writeBytes("isom"); d.writeInt(512); d.writeBytes("isomiso2avc1mp41"); }));
            mdat = file.position();
            output.write(ByteBuffer.allocate(16).putInt(1).putInt(0x6d646174).putLong(0).array());
            started = true;
        } catch (IOException error) { throw new IllegalStateException("Could not start MP4", error); }
    }
    public synchronized void writeSampleData(int index, ByteBuffer data, MediaCodec.BufferInfo info) {
        whileStarted();
        if (index < 0 || index >= tracks.size() || info.offset < 0 || info.size < 0 || info.offset > data.capacity() - info.size)
            throw new IllegalArgumentException("Invalid MP4 sample");
        Track track = tracks.get(index);
        if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) return;
        if (info.size == 0) {
            if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) track.endPts = info.presentationTimeUs;
            return;
        }
        int count = track.samples.size();
        if (count > 0 && info.presentationTimeUs <= track.samples.get(count - 1).pts) {
            if (!track.video) throw new IllegalArgumentException("MP4 audio timestamps must increase");
            track.reordered = true;
        }
        ByteBuffer source = data.duplicate();
        source.clear();
        source.position(info.offset);
        source.limit(info.offset + info.size);
        try {
            long offset = file.position();
            if (track.annexB) {
                byte[] frame = new byte[info.size];
                source.get(frame);
                writeAvcSample(frame);
            } else {
                while (source.hasRemaining()) file.write(source);
            }
            track.samples.add(new Sample(offset, (int)(file.position() - offset), info.presentationTimeUs,
                (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0));
        } catch (IOException error) { throw new IllegalStateException("Could not write MP4 sample", error); }
    }
    private void writeAvcSample(byte[] frame) throws IOException {
        int start = startCode(frame, 0);
        if (start != 0) throw new IOException("Expected Annex B AVC data");
        while (start < frame.length) {
            int nal = start + (frame[start + 2] == 1 ? 3 : 4);
            int end = startCode(frame, nal);
            if (end <= nal) throw new IOException("Empty AVC NAL unit");
            output.write(ByteBuffer.allocate(4).putInt(end - nal).array());
            output.write(frame, nal, end - nal);
            start = end;
        }
    }
    private static int startCode(byte[] data, int start) {
        for (int i = start; i + 2 < data.length; i++)
            if (data[i] == 0 && data[i + 1] == 0 && (data[i + 2] == 1 ||
                i + 3 < data.length && data[i + 2] == 0 && data[i + 3] == 1)) return i;
        return data.length;
    }
    public synchronized void stop() {
        whileStarted();
        if (tracks.stream().anyMatch(track -> track.samples.isEmpty())) throw new IllegalStateException("MP4 track has no samples");
        try {
            long end = file.position();
            file.position(mdat + 8);
            output.write(ByteBuffer.allocate(8).putLong(end - mdat).array());
            file.position(end);
            output.write(movie());
            output.flush();
            stopped = true;
        } catch (IOException error) { throw new IllegalStateException("Could not finish MP4", error); }
    }
    public synchronized void release() {
        if (released) return;
        try { output.close(); } catch (IOException ignored) { }
        released = true;
    }
    @Override protected void finalize() { release(); }

    private interface BoxWriter { void write(DataOutputStream out) throws IOException; }
    private static byte[] box(String type, BoxWriter write) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream data = new DataOutputStream(buffer);
        data.writeInt(0);
        data.writeBytes(type);
        write.write(data);
        byte[] bytes = buffer.toByteArray();
        ByteBuffer.wrap(bytes).putInt(bytes.length);
        return bytes;
    }
    private static void matrix(DataOutputStream d, int angle) throws IOException {
        int cos = angle == 0 ? 65536 : angle == 180 ? -65536 : 0;
        int sin = angle == 90 ? 65536 : angle == 270 ? -65536 : 0;
        for (int v : new int[] { cos, sin, 0, -sin, cos, 0, 0, 0, 0x40000000 }) d.writeInt(v);
    }
    private byte[] movie() throws IOException {
        for (Track track : tracks) track.prepareTimeline();
        long base = tracks.stream().mapToLong(Track::startPts).min().orElse(0);
        long duration = tracks.stream().mapToLong(t -> t.duration() + t.startPts() - base).max().orElse(0);
        return box("moov", d -> {
            d.write(box("mvhd", x -> {
                x.writeInt(0x01000000); x.writeLong(0); x.writeLong(0); x.writeInt(TIMESCALE); x.writeLong(duration);
                x.writeInt(65536); x.writeShort(256); x.write(new byte[10]); matrix(x, 0); x.write(new byte[24]); x.writeInt(tracks.size() + 1);
            }));
            for (int i = 0; i < tracks.size(); i++) {
                Track track = tracks.get(i);
                int id = i + 1;
                d.write(track.movieTrack(id, track.video ? rotation : 0, track.startPts() - base));
            }
        });
    }
    private static final class Sample {
        final long offset, pts;
        final int size;
        final boolean sync;
        Sample(long offset, int size, long pts, boolean sync) {
            this.offset = offset; this.size = size; this.pts = pts; this.sync = sync;
        }
    }
    private static final class Track {
        final boolean video, annexB;
        final byte[] config;
        final int width, height, channels, rate, fps;
        final List<Sample> samples = new ArrayList<>();
        boolean reordered;
        long[] decodeTimes;
        long endPts;
        Track(MediaFormat f) throws IOException {
            String mime = f.getString(MediaFormat.KEY_MIME);
            video = MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime);
            if (!video && !MediaFormat.MIMETYPE_AUDIO_AAC.equals(mime)) throw new IllegalArgumentException("Unsupported MP4 track " + mime);
            width = f.getInteger(MediaFormat.KEY_WIDTH, 0);
            height = f.getInteger(MediaFormat.KEY_HEIGHT, 0);
            rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0);
            channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0);
            if (!video && (rate <= 0 || channels <= 0)) throw new IllegalArgumentException("Invalid MP4 audio format");
            fps = f.containsKey(MediaFormat.KEY_FRAME_RATE) && f.getValueTypeForKey(MediaFormat.KEY_FRAME_RATE) == MediaFormat.TYPE_FLOAT
                ? Math.round(f.getFloat(MediaFormat.KEY_FRAME_RATE)) : f.getInteger(MediaFormat.KEY_FRAME_RATE, 30);
            byte[] csd = bytes(f.getByteBuffer("csd-0"));
            if (csd.length == 0) throw new IllegalArgumentException("MP4 track has no codec configuration");
            annexB = video && csd[0] != 1;
            config = annexB ? avcConfig(csd, bytes(f.getByteBuffer("csd-1"))) : csd;
        }
        private static byte[] bytes(ByteBuffer b) {
            if (b == null) return new byte[0];
            ByteBuffer copy = b.duplicate();
            byte[] result = new byte[copy.remaining()];
            copy.get(result);
            return result;
        }
        private static byte[] avcConfig(byte[] csd0, byte[] csd1) throws IOException {
            byte[] combined = Arrays.copyOf(csd0, csd0.length + csd1.length);
            System.arraycopy(csd1, 0, combined, csd0.length, csd1.length);
            byte[] sps = null, pps = null;
            for (int start = startCode(combined, 0); start < combined.length;) {
                int nal = start + (combined[start + 2] == 1 ? 3 : 4);
                int end = startCode(combined, nal);
                if (nal < end) {
                    int type = combined[nal] & 31;
                    if (type == 7) sps = Arrays.copyOfRange(combined, nal, end);
                    if (type == 8) pps = Arrays.copyOfRange(combined, nal, end);
                }
                start = end;
            }
            if (sps == null || sps.length < 4 || pps == null || sps.length > 65535 || pps.length > 65535)
                throw new IOException("Missing AVC SPS or PPS");
            return ByteBuffer.allocate(11 + sps.length + pps.length).put((byte)1)
                .put(sps, 1, 3).put((byte)255).put((byte)225).putShort((short)sps.length).put(sps)
                .put((byte)1).putShort((short)pps.length).put(pps).array();
        }
        void prepareTimeline() {
            if (!reordered) return;
            // Android's muxer receives presentation times and samples in decode order.
            // Build decode slots from the presentation cadence, leaving the encoded samples
            // in their original order. The composition offsets then place the B-frames.
            decodeTimes = new long[samples.size()];
            for (int i = 0; i < decodeTimes.length; i++) decodeTimes[i] = samples.get(i).pts;
            Arrays.sort(decodeTimes);
            for (int i = 1; i < decodeTimes.length; i++) {
                if (decodeTimes[i] <= decodeTimes[i - 1]) decodeTimes[i] = decodeTimes[i - 1] + 1;
            }
        }
        long decodeTime(int index) { return reordered ? decodeTimes[index] : samples.get(index).pts; }
        long startPts() { return decodeTime(0); }
        long step(int i) {
            long timestamp = decodeTime(i);
            if (i + 1 < samples.size()) return decodeTime(i + 1) - timestamp;
            if (endPts > timestamp) return endPts - timestamp;
            if (!video) return 1024L * TIMESCALE / rate;
            if (i > 0) return timestamp - decodeTime(i - 1);
            return TIMESCALE / Math.max(1, fps);
        }
        long duration() { int last = samples.size() - 1; return decodeTime(last) - startPts() + step(last); }
        int mediaTimescale() { return video ? TIMESCALE : rate; }
        long mediaTime(long us) {
            if (video) return us;
            return (us / TIMESCALE) * rate + ((us % TIMESCALE) * rate + TIMESCALE / 2) / TIMESCALE;
        }
        byte[] movieTrack(int id, int rotation, long delay) throws IOException {
            return box("trak", d -> {
                d.write(box("tkhd", x -> {
                    x.writeInt(0x01000007); x.writeLong(0); x.writeLong(0); x.writeInt(id); x.writeInt(0); x.writeLong(duration() + delay);
                    x.writeLong(0); x.writeShort(0); x.writeShort(0); x.writeShort(video ? 0 : 256); x.writeShort(0);
                    matrix(x, rotation); x.writeInt(width << 16); x.writeInt(height << 16);
                }));
                if (delay > 0) d.write(box("edts", x -> x.write(box("elst", y -> {
                    y.writeInt(0x01000000); y.writeInt(2);
                    y.writeLong(delay); y.writeLong(-1); y.writeInt(65536);
                    y.writeLong(duration()); y.writeLong(0); y.writeInt(65536);
                }))));
                d.write(box("mdia", x -> {
                    x.write(box("mdhd", y -> {
                        y.writeInt(0x01000000); y.writeLong(0); y.writeLong(0);
                        y.writeInt(mediaTimescale()); y.writeLong(mediaTime(duration()));
                        y.writeShort(0x55c4); y.writeShort(0);
                    }));
                    x.write(box("hdlr", y -> {
                        y.writeInt(0); y.writeInt(0); y.writeBytes(video ? "vide" : "soun"); y.write(new byte[13]);
                    }));
                    x.write(box("minf", y -> {
                        y.write(box(video ? "vmhd" : "smhd", z -> { z.writeInt(video ? 1 : 0); z.writeInt(0); if (video) z.writeInt(0); }));
                        y.write(box("dinf", z -> z.write(box("dref", a -> {
                            a.writeInt(0); a.writeInt(1); a.write(box("url ", b -> b.writeInt(1)));
                        }))));
                        y.write(sampleTable());
                    }));
                }));
            });
        }
        private byte[] sampleTable() throws IOException {
            return box("stbl", d -> {
                d.write(box("stsd", x -> { x.writeInt(0); x.writeInt(1); x.write(sampleEntry()); }));
                d.write(box("stts", x -> {
                    x.writeInt(0);
                    ArrayList<int[]> runs = new ArrayList<>();
                    for (int i = 0; i < samples.size(); i++) {
                        long relative = decodeTime(i) - startPts();
                        int delta = (int)(mediaTime(relative + step(i)) - mediaTime(relative));
                        if (runs.isEmpty() || runs.get(runs.size() - 1)[1] != delta) runs.add(new int[] { 1, delta });
                        else runs.get(runs.size() - 1)[0]++;
                    }
                    x.writeInt(runs.size());
                    for (int[] run : runs) { x.writeInt(run[0]); x.writeInt(run[1]); }
                }));
                if (reordered) d.write(box("ctts", x -> {
                    x.writeInt(1 << 24); // version 1 accepts signed composition offsets
                    ArrayList<int[]> runs = new ArrayList<>();
                    for (int i = 0; i < samples.size(); i++) {
                        long offset = samples.get(i).pts - decodeTime(i);
                        if (offset < Integer.MIN_VALUE || offset > Integer.MAX_VALUE)
                            throw new IOException("AVC composition offset exceeds MP4 limits");
                        int delta = (int)offset;
                        if (runs.isEmpty() || runs.get(runs.size() - 1)[1] != delta) runs.add(new int[] { 1, delta });
                        else runs.get(runs.size() - 1)[0]++;
                    }
                    x.writeInt(runs.size());
                    for (int[] run : runs) { x.writeInt(run[0]); x.writeInt(run[1]); }
                }));
                d.write(box("stsc", x -> { x.writeInt(0); x.writeInt(1); x.writeInt(1); x.writeInt(1); x.writeInt(1); }));
                d.write(box("stsz", x -> {
                    x.writeInt(0); x.writeInt(0); x.writeInt(samples.size());
                    for (Sample sample : samples) x.writeInt(sample.size);
                }));
                d.write(box("co64", x -> {
                    x.writeInt(0); x.writeInt(samples.size());
                    for (Sample sample : samples) x.writeLong(sample.offset);
                }));
                if (video) d.write(box("stss", x -> {
                    x.writeInt(0); x.writeInt((int)samples.stream().filter(sample -> sample.sync).count());
                    for (int i = 0; i < samples.size(); i++) if (samples.get(i).sync) x.writeInt(i + 1);
                }));
            });
        }
        private byte[] sampleEntry() throws IOException {
            return box(video ? "avc1" : "mp4a", d -> {
                d.write(new byte[6]); d.writeShort(1);
                if (video) {
                    d.write(new byte[16]); d.writeShort(width); d.writeShort(height);
                    d.writeInt(0x00480000); d.writeInt(0x00480000); d.writeInt(0); d.writeShort(1);
                    d.write(new byte[32]); d.writeShort(24); d.writeShort(-1);
                    d.write(box("avcC", x -> x.write(config)));
                } else {
                    d.writeLong(0); d.writeShort(channels); d.writeShort(16); d.writeInt(0); d.writeInt(rate << 16);
                    d.write(box("esds", x -> {
                        x.writeInt(0);
                        byte[] details = descriptor(5, a -> a.write(config));
                        byte[] decoder = descriptor(4, a -> {
                            a.writeByte(0x40); a.writeByte(0x15); a.write(new byte[3]); a.writeLong(0); a.write(details);
                        });
                        x.write(descriptor(3, a -> {
                            a.writeShort(1); a.writeByte(0); a.write(decoder); a.write(descriptor(6, b -> b.writeByte(2)));
                        }));
                    }));
                }
            });
        }
        private static byte[] descriptor(int type, BoxWriter write) throws IOException {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            write.write(new DataOutputStream(buffer));
            byte[] bytes = buffer.toByteArray();
            ByteArrayOutputStream descriptor = new ByteArrayOutputStream();
            descriptor.write(type);
            for (int shift = 21; shift > 0; shift -= 7)
                if (bytes.length >> shift != 0) descriptor.write(0x80 | bytes.length >> shift & 127);
            descriptor.write(bytes.length & 127);
            descriptor.write(bytes);
            return descriptor.toByteArray();
        }
    }
}
