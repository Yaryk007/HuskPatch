package android.media;

import android.graphics.ImageFormat;
import android.graphics.Rect;
import java.nio.ByteBuffer;

/** A decoder output slot's tightly packed YUV_420_888 image. */
final class DecodedImage extends Image {
    private final int width, height;
    private long timestamp;
    private Rect crop;
    private final Plane[] planes;
    private volatile boolean closed;

    DecodedImage(ByteBuffer pixels, int width, int height, long timestamp) {
        this.width = width;
        this.height = height;
        this.timestamp = timestamp;
        int chromaWidth = (width + 1) / 2;
        int lumaSize = width * height;
        int chromaSize = chromaWidth * ((height + 1) / 2);
        planes = new Plane[] {
            new DecodedPlane(pixels, 0, lumaSize, width),
            new DecodedPlane(pixels, lumaSize, chromaSize, chromaWidth),
            new DecodedPlane(pixels, lumaSize + chromaSize, chromaSize, chromaWidth)
        };
    }

    static int byteCount(int width, int height) {
        if (width <= 0 || height <= 0) return 0;
        long count = (long) width * height + 2 * ((width + 1L) / 2) * ((height + 1L) / 2);
        return count <= Integer.MAX_VALUE ? (int) count : 0;
    }

    boolean isClosed() { return closed; }
    @Override public void close() { closed = true; }
    @Override protected void throwISEIfImageIsInvalid() {
        if (closed) throw new IllegalStateException("Decoded image is closed");
    }
    @Override public int getFormat() { throwISEIfImageIsInvalid(); return ImageFormat.YUV_420_888; }
    @Override public int getWidth() { throwISEIfImageIsInvalid(); return width; }
    @Override public int getHeight() { throwISEIfImageIsInvalid(); return height; }
    @Override public Plane[] getPlanes() { throwISEIfImageIsInvalid(); return planes.clone(); }
    @Override public int getPlaneCount() { throwISEIfImageIsInvalid(); return planes.length; }
    @Override public long getTimestamp() { throwISEIfImageIsInvalid(); return timestamp; }
    @Override public void setTimestamp(long timestamp) { throwISEIfImageIsInvalid(); this.timestamp = timestamp; }
    @Override public int getScalingMode() { throwISEIfImageIsInvalid(); return 0; }
    @Override public int getTransform() { throwISEIfImageIsInvalid(); return 0; }
    @Override public Rect getCropRect() {
        throwISEIfImageIsInvalid();
        return crop == null ? new Rect(0, 0, width, height) : new Rect(crop);
    }
    @Override public void setCropRect(Rect rect) {
        throwISEIfImageIsInvalid();
        crop = rect == null ? null : new Rect(rect);
        if (crop != null && !crop.intersect(0, 0, width, height)) crop.setEmpty();
    }

    private final class DecodedPlane extends Plane {
        private final ByteBuffer buffer;
        private final int rowStride;

        DecodedPlane(ByteBuffer pixels, int offset, int length, int rowStride) {
            ByteBuffer view = pixels.duplicate();
            view.position(offset);
            view.limit(offset + length);
            buffer = view.slice();
            this.rowStride = rowStride;
        }

        @Override public ByteBuffer getBuffer() { throwISEIfImageIsInvalid(); return buffer; }
        @Override public int getPixelStride() { throwISEIfImageIsInvalid(); return 1; }
        @Override public int getRowStride() { throwISEIfImageIsInvalid(); return rowStride; }
    }
}
