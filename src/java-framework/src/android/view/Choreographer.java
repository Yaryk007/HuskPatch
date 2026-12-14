package android.view;

import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;

/** Runs input, animation and window traversal in order on the owning looper. */
public final class Choreographer {
    public interface FrameCallback { void doFrame(long frameTimeNanos); }
    public static final int CALLBACK_INPUT = 0, CALLBACK_ANIMATION = 1, CALLBACK_INSETS_ANIMATION = 2, CALLBACK_TRAVERSAL = 3, CALLBACK_COMMIT = 4;
    private static final ThreadLocal<Choreographer> sThread = new ThreadLocal<>();
    private static Choreographer sMain;
    private final Handler mHandler;
    @SuppressWarnings("unchecked")
    private final ArrayList<Object[]>[] mQueues = new ArrayList[5];   /* {callback (Runnable or FrameCallback), token, dueNanos} */
    private final ArrayList<Object[]> mReady = new ArrayList<>();
    private long mScheduledAtMillis = -1;
    private boolean mInFrame;
    private volatile long mLastFrameTimeNanos;
    private long mNextFrameTimeNanos;
    private final Runnable mDoFrame = this::doFrame;

    private Choreographer(Looper l) { mHandler = new Handler(l); for (int i = 0; i < 5; i++) mQueues[i] = new ArrayList<>(); }
    public static Choreographer getInstance() {
        Choreographer c = sThread.get();
        if (c == null) {
            Looper l = Looper.myLooper() != null ? Looper.myLooper() : Looper.getMainLooper();
            if (l == Looper.getMainLooper() && sMain != null) c = sMain;
            else { c = new Choreographer(l); if (l == Looper.getMainLooper()) sMain = c; }
            sThread.set(c);
        }
        return c;
    }
    public static Choreographer getMainThreadInstance() { if (sMain == null) sMain = new Choreographer(Looper.getMainLooper()); return sMain; }
    public static long getFrameDelay() { return 1000L / husk.Native.displayRefreshRate(); }
    public static void setFrameDelay(long d) {}
    public long getFrameTime() { return mLastFrameTimeNanos / 1_000_000L; }
    public long getFrameTimeNanos() { return mLastFrameTimeNanos; }
    public long getFrameIntervalNanos() { return 1_000_000_000L / husk.Native.displayRefreshRate(); }

    private synchronized void add(int type, Object cb, Object token, long delayMs) {
        mQueues[type].add(new Object[] { cb, token, delayMs <= 0 ? 0L : System.nanoTime() + delayMs * 1_000_000L });
        schedule();
    }
    private void schedule() {
        if (mInFrame) return;
        long earliest = Long.MAX_VALUE;
        for (ArrayList<Object[]> queue : mQueues) {
            for (int i = 0; i < queue.size() && earliest != 0; i++) {
                earliest = Math.min(earliest, (Long) queue.get(i)[2]);
            }
        }
        if (earliest == Long.MAX_VALUE) {
            if (mScheduledAtMillis >= 0) mHandler.removeCallbacks(mDoFrame);
            mScheduledAtMillis = -1;
            return;
        }

        long now = System.nanoTime();
        long frame = Math.max(mNextFrameTimeNanos, earliest);
        long when = frame <= now ? now / 1_000_000L : (frame + 999_999L) / 1_000_000L;
        if (mScheduledAtMillis >= 0) {
            if (mScheduledAtMillis <= when) return;
            mHandler.removeCallbacks(mDoFrame);
        }
        mScheduledAtMillis = mHandler.postAtTime(mDoFrame, when) ? when : -1;
    }
    public void postCallback(int type, Runnable r, Object token) { add(type, r, token, 0); }
    public void postCallbackDelayed(int type, Runnable r, Object token, long delayMs) { add(type, r, token, delayMs); }
    public void removeCallbacks(int type, Runnable r, Object token) { remove(type, r, token); }
    public void postFrameCallback(FrameCallback cb) { add(CALLBACK_ANIMATION, cb, null, 0); }
    public void postFrameCallbackDelayed(FrameCallback cb, long delayMs) { add(CALLBACK_ANIMATION, cb, null, delayMs); }
    public void removeFrameCallback(FrameCallback cb) { remove(CALLBACK_ANIMATION, cb, null); }
    private synchronized void remove(int type, Object cb, Object token) {
        ArrayList<Object[]> q = mQueues[type];
        for (int i = q.size() - 1; i >= 0; i--) { Object[] e = q.get(i); if ((cb == null || e[0] == cb) && (token == null || e[1] == token)) q.remove(i); }
        schedule();
    }

    private void doFrame() {
        long now = System.nanoTime();
        synchronized (this) {
            mScheduledAtMillis = -1;
            mInFrame = true;
            long interval = getFrameIntervalNanos();
            // Advance past missed display ticks without running a burst of stale frames.
            long frameTime = now;
            if (mNextFrameTimeNanos > 0 && now >= mNextFrameTimeNanos) {
                frameTime = now - (now - mNextFrameTimeNanos) % interval;
            }
            mLastFrameTimeNanos = frameTime;
            mNextFrameTimeNanos = frameTime + interval;
        }
        try {
            for (int type = 0; type < 5; type++) {
                long phaseTime = System.nanoTime();
                synchronized (this) {
                    ArrayList<Object[]> q = mQueues[type];
                    for (int i = 0; i < q.size(); ) {
                        Object[] e = q.get(i);
                        if ((Long) e[2] <= phaseTime) { mReady.add(e); q.remove(i); }
                        else i++;
                    }
                }
                for (int i = 0; i < mReady.size(); i++) {
                    Object[] e = mReady.get(i);
                    if (e[0] instanceof FrameCallback) ((FrameCallback) e[0]).doFrame(mLastFrameTimeNanos);
                    else ((Runnable) e[0]).run();
                }
                mReady.clear();
            }
        } finally {
            mReady.clear();
            synchronized (this) {
                mInFrame = false;
                schedule();
            }
        }
    }
    // ---- generated by tools/compat/fillmembers.py: the platform's members this class does not write (signatures only)
    public static android.view.Choreographer getSfInstance() { return null; }
    public static void releaseInstance() {}
    public static long subtractFrameDelay(long p0) { return 0L; }
    public long getExpectedPresentationTimeMillis() { return 0L; }
    public long getFrameDeadline() { return 0L; }
    public long getLastFrameTimeNanos() { return mLastFrameTimeNanos; }
    public long getLatestExpectedPresentTimeNanos() { return 0L; }
    public android.os.Looper getLooper() { return null; }
    public void onWaitForBufferRelease(long p0) {}
    public void postVsyncCallback(android.view.Choreographer.VsyncCallback p0) {}
    public void removeVsyncCallback(android.view.Choreographer.VsyncCallback p0) {}
    // ---- end of generated members
    // ---- generated by tools/compat/genstubs.py: the platform's nested classes this class does not write
    public static class FrameData {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public long getFrameTimeNanos() { return (huskProps.get("FrameTimeNanos") instanceof Long ? (Long) huskProps.get("FrameTimeNanos") : 0L); }
        public android.view.Choreographer.FrameTimeline[] getFrameTimelines() { return (android.view.Choreographer.FrameTimeline[]) huskProps.get("FrameTimelines"); }
        public android.view.Choreographer.FrameTimeline getPreferredFrameTimeline() { return (android.view.Choreographer.FrameTimeline) huskProps.get("PreferredFrameTimeline"); }
        protected FrameData() {}
    }
    public static class FrameTimeline {
        private final java.util.HashMap<String, Object> huskProps = new java.util.HashMap<>();
        public long getDeadlineNanos() { return (huskProps.get("DeadlineNanos") instanceof Long ? (Long) huskProps.get("DeadlineNanos") : 0L); }
        public long getExpectedPresentationTimeNanos() { return (huskProps.get("ExpectedPresentationTimeNanos") instanceof Long ? (Long) huskProps.get("ExpectedPresentationTimeNanos") : 0L); }
        public long getVsyncId() { return (huskProps.get("VsyncId") instanceof Long ? (Long) huskProps.get("VsyncId") : 0L); }
        protected FrameTimeline() {}
    }
    public interface VsyncCallback {
        void onVsync(android.view.Choreographer.FrameData p0);
    }
    // ---- end of generated nested classes
}
