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
    private Canvas mBackCanvas;
    private boolean mLocked, mReleased;
    private long mTimestamp, mLatchedTimestamp, mSerial, mUploaded = -1;
    private OnFrameAvailableListener mListener;
    private android.os.Handler mHandler;
    /** The TextureView showing this texture, told when a frame arrives. */
    public android.view.View huskView;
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
    public Canvas huskLock(Rect dirty) {
        synchronized (mLock) {
            if (mReleased) return null;
            while (mLocked) { try { mLock.wait(); } catch (InterruptedException e) { return null; } if (mReleased) return null; }
            int w = mW > 0 ? mW : 1, h = mH > 0 ? mH : 1;
            if (mBack == null || mBack.getWidth() != w || mBack.getHeight() != h) {
                if (mBackCanvas != null) mBackCanvas.huskRelease();
                mBack = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                mBackCanvas = new Canvas(mBack);
            }
            mLocked = true;
            mBackCanvas.save();
            if (dirty != null) mBackCanvas.clipRect(dirty);
            return mBackCanvas;
        }
    }
    public void huskPost(Canvas c) { huskPost(c, System.nanoTime()); }
    public void huskPost(Canvas c, long timestampNs) {
        synchronized (mLock) {
            if (!mLocked) return;
            mBackCanvas.restore();
            Bitmap f = mFront; mFront = mBack; mBack = f;
            if (mBack != null && (mBack.getWidth() != mFront.getWidth() || mBack.getHeight() != mFront.getHeight())) mBack = null;
            mBackCanvas = mBack != null ? new Canvas(mBack) : null;
            mLocked = false; mTimestamp = timestampNs; mSerial++;
            mLock.notifyAll();
        }
        android.view.View v = huskView;
        if (v != null) v.postInvalidate();
        OnFrameAvailableListener l = mListener; android.os.Handler h = mHandler;
        if (l != null && h != null) h.post(() -> l.onFrameAvailable(this));
    }
    public boolean huskValid() { return !mReleased; }
    private Bitmap mStage;
    /** A native producer's frame (husk-tl-egl.c's TextureView windows, ANativeWindow_lock): w x h RGBA at addr, bottom row first when flip. */
    public void huskPostRgba(long addr, int w, int h, boolean flip) {
        if (mStage == null || mStage.getWidth() != w || mStage.getHeight() != h) mStage = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        mStage.huskSetRgba(addr);
        Canvas c = huskLock(null);
        if (c == null) return;
        try {
            c.save();
            if (flip) c.scale(1, -1, c.getWidth() / 2f, c.getHeight() / 2f);
            c.drawColor(0, PorterDuff.Mode.CLEAR);
            c.drawBitmap(mStage, null, new Rect(0, 0, c.getWidth(), c.getHeight()), null);
            c.restore();
        } finally { huskPost(c); }
    }
    /** The latest frame (null before the first). */
    public Bitmap huskFront() { synchronized (mLock) { return mFront; } }
    public void updateTexImage() {
        synchronized (mLock) {
            if (mReleased) throw new IllegalStateException("updateTexImage on a released SurfaceTexture");
            if (mTex != 0 && mFront != null && mUploaded != mSerial
                && husk.EGLNative.updateExternalTexture(mTex, mFront)) {
                mUploaded = mSerial;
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
    public void release() { synchronized (mLock) { mReleased = true; mLock.notifyAll(); } }
    public boolean isReleased() { return mReleased; }
}
