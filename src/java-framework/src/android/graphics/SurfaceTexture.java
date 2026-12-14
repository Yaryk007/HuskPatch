package android.graphics;

/**
 * A stream of frames from a producer (a Surface made on it: MediaCodec's video, lockCanvas drawing, an EGL window surface) to a
 * consumer. Husk keeps the frames in software: a back buffer the producer draws, and the front one the consumer (a TextureView)
 * shows, or uploads into its current external texture.
 */
public class SurfaceTexture {
    public interface OnFrameAvailableListener { void onFrameAvailable(SurfaceTexture t); }
    public interface OnSetFrameRateListener { void onSetFrameRate(SurfaceTexture t, float rate, int compat, int strategy); }
    public static class OutOfResourcesException extends Exception { public OutOfResourcesException() {} public OutOfResourcesException(String s) { super(s); } }
    private int mTex;
    private final Object mLock = new Object();
    private int mW, mH;
    private Bitmap mFront, mBack;
    private Canvas mFrontCanvas, mBackCanvas;
    private boolean mViewFramePending;
    private long mViewGeneration;
    private boolean mLocked, mReleased;
    private long mTimestamp, mLatchedTimestamp, mSerial, mUploaded = -1;
    private int mUploadedWidth, mUploadedHeight;
    private OnFrameAvailableListener mListener;
    private android.os.Handler mHandler;
    /** The TextureView showing this texture, told when a frame arrives. */
    public volatile android.view.View huskView;
    public SurfaceTexture(int texName) { this(texName, false); }
    public SurfaceTexture(int texName, boolean singleBufferMode) { mTex = texName; }
    public SurfaceTexture(boolean singleBufferMode) { mTex = 0; }
    public void setOnFrameAvailableListener(OnFrameAvailableListener l) { setOnFrameAvailableListener(l, null); }
    public void setOnFrameAvailableListener(OnFrameAvailableListener l, android.os.Handler h) {
        mListener = l;
        mHandler = l == null ? null : h != null ? h : new android.os.Handler(android.os.Looper.myLooper() != null ? android.os.Looper.myLooper() : android.os.Looper.getMainLooper());
    }
    public void setOnSetFrameRateListener(OnSetFrameRateListener l, android.os.Handler h) {}
    public void setDefaultBufferSize(int w, int h) { synchronized (mLock) { mW = w; mH = h; } }
    public void huskSetInitialSize(int width, int height) {
        synchronized (mLock) {
            if (mW <= 0 || mH <= 0) { mW = width; mH = height; }
        }
    }
    /** The buffer size producers draw at (the consumer's size when it never set one). */
    public int[] huskSize() { synchronized (mLock) { return new int[] { mW, mH }; } }
    private Bitmap prepareBackLocked(int width, int height) {
        if (mBack != null && mBack.getWidth() == width && mBack.getHeight() == height) return mBack;
        if (mBackCanvas != null) mBackCanvas.huskRelease();
        mBackCanvas = null;
        if (mBack != null) mBack.recycle();
        mBack = null;
        mBack = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        return mBack;
    }
    public Canvas huskLock(Rect dirty) {
        synchronized (mLock) {
            if (mReleased) return null;
            while (mLocked) { try { mLock.wait(); } catch (InterruptedException e) { return null; } if (mReleased) return null; }
            int w = mW > 0 ? mW : 1, h = mH > 0 ? mH : 1;
            prepareBackLocked(w, h);
            if (mBackCanvas == null) mBackCanvas = new Canvas(mBack);
            mLocked = true;
            mBackCanvas.save();
            if (dirty != null) mBackCanvas.clipRect(dirty);
            return mBackCanvas;
        }
    }
    public void huskPost(Canvas c) { huskPost(c, System.nanoTime()); }
    public void huskPost(Canvas c, long timestampNs) {
        synchronized (mLock) {
            if (!mLocked || c != mBackCanvas) return;
            c.restore();
            if (!mReleased) publishLocked(timestampNs);
            mLocked = false;
            if (mReleased) releaseFramesLocked();
            mLock.notifyAll();
        }
        notifyFrame();
    }

    /** EGL previews can capture straight into a reusable bitmap. Every pixel is replaced, in display row order. */
    public boolean huskCaptureGL(int width, int height) {
        Bitmap frame;
        synchronized (mLock) {
            if (mReleased) return false;
            if (mLocked) return true;
            frame = prepareBackLocked(width, height);
            mLocked = true;
        }
        boolean posted = false;
        try {
            posted = husk.EGLNative.readSurfaceBitmap(frame);
            if (posted) frame.huskTouched();
        } finally {
            synchronized (mLock) {
                if (posted && !mReleased) publishLocked(System.nanoTime());
                mLocked = false;
                if (mReleased) releaseFramesLocked();
                mLock.notifyAll();
            }
        }
        if (posted) notifyFrame();
        return posted;
    }

    private void publishLocked(long timestampNs) {
        Bitmap old = mFront;
        mFront = mBack;
        mBack = old;
        Canvas oldCanvas = mFrontCanvas;
        mFrontCanvas = mBackCanvas;
        mBackCanvas = oldCanvas;
        mTimestamp = timestampNs;
        mSerial++;
    }

    public void huskSetView(android.view.View view) {
        synchronized (mLock) {
            if (huskView == view) return;
            huskView = view;
            mViewGeneration++;
            mViewFramePending = false;
        }
        notifyView();
    }

    private void notifyView() {
        android.view.View view;
        long generation;
        synchronized (mLock) {
            view = mReleased || mViewFramePending || mFront == null ? null : huskView;
            generation = mViewGeneration;
            if (view != null) mViewFramePending = true;
        }
        if (view != null) view.postOnAnimation(() -> {
            synchronized (mLock) {
                if (mViewGeneration != generation) return;
                mViewFramePending = false;
                if (mReleased) return;
            }
            view.invalidate();
        });
    }

    private void notifyFrame() {
        notifyView();
        OnFrameAvailableListener l = mListener;
        android.os.Handler h = mHandler;
        if (l != null && h != null) h.post(() -> l.onFrameAvailable(this));
    }

    public boolean huskValid() { return !isReleased(); }
    private Bitmap mStage;
    /** Native SurfaceTexture producers provide RGBA; flip only when their rows start at the bottom. */
    public void huskPostRgba(long addr, int w, int h, boolean flip) {
        if (mStage == null || mStage.getWidth() != w || mStage.getHeight() != h) mStage = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        mStage.huskSetRgba(addr);
        Canvas c = huskLock(null);
        if (c == null) return;
        int save = c.save();
        try {
            if (flip) c.scale(1, -1, c.getWidth() / 2f, c.getHeight() / 2f);
            c.drawColor(0, PorterDuff.Mode.CLEAR);
            c.drawBitmap(mStage, null, new Rect(0, 0, c.getWidth(), c.getHeight()), null);
        } finally {
            c.restoreToCount(save);
            huskPost(c);
        }
    }

    /** Draw under the frame lock so its bitmap cannot become the producer's back buffer mid-draw. */
    public long huskDrawFront(Canvas canvas, Rect destination, Paint paint) {
        synchronized (mLock) {
            if (mFront == null) return -1;
            canvas.drawBitmap(mFront, null, destination, paint);
            return mSerial;
        }
    }
    public void updateTexImage() {
        synchronized (mLock) {
            if (mReleased) throw new IllegalStateException("updateTexImage on a released SurfaceTexture");
            if (mTex == 0 || mFront == null || mUploaded == mSerial) return;
            int width = mFront.getWidth(), height = mFront.getHeight();
            boolean allocate = mUploaded < 0 || mUploadedWidth != width || mUploadedHeight != height;
            if (husk.EGLNative.updateExternalTexture(mTex, mFront, allocate)) {
                mUploaded = mSerial;
                mUploadedWidth = width;
                mUploadedHeight = height;
                mLatchedTimestamp = mTimestamp;
            }
        }
    }
    public void releaseTexImage() {}
    public void detachFromGLContext() { synchronized (mLock) { mTex = 0; mUploaded = -1; } }
    public void attachToGLContext(int tex) { synchronized (mLock) { mTex = tex; mUploaded = -1; } }
    public void getTransformMatrix(float[] m) {
        android.opengl.Matrix.setIdentityM(m, 0);
        m[5] = -1;
        m[13] = 1;
    }
    public long getTimestamp() { synchronized (mLock) { return mLatchedTimestamp; } }
    public int getDataSpace() { return 0; }
    public boolean isSingleBuffered() { return false; }
    private void releaseFramesLocked() {
        if (mFrontCanvas != null) mFrontCanvas.huskRelease();
        if (mBackCanvas != null) mBackCanvas.huskRelease();
        if (mFront != null) mFront.recycle();
        if (mBack != null) mBack.recycle();
        mFrontCanvas = mBackCanvas = null;
        mFront = mBack = null;
    }

    public void release() {
        synchronized (mLock) {
            mReleased = true;
            if (!mLocked) releaseFramesLocked();
            mLock.notifyAll();
        }
    }
    public boolean isReleased() { return mReleased; }
}
