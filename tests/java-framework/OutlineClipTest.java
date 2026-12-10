package android.graphics;

/** JDK-only checks: records the clip operations instead of using a native graphics context. */
public final class OutlineClipTest {
    private static final class Probe extends Canvas {
        Path path;
        Rect box;

        @Override public boolean clipPath(Path p) { path = new Path(p); return true; }
        @Override public boolean clipRect(Rect r) { box = new Rect(r); return true; }
    }

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    public static void main(String[] args) {
        Outline outline = new Outline();
        outline.setRoundRect(0, 0, 80, 32, 16);
        Probe pill = new Probe();
        outline.huskClip(pill);
        check(pill.box == null && pill.path.ops[0] == Path.RRECT
                && pill.path.ops[5] == 16 && pill.path.ops[6] == 16, "pill uses rounded clip");

        outline.setOval(0, 0, 80, 32);
        Probe oval = new Probe();
        outline.huskClip(oval);
        check(oval.box == null && oval.path.ops[0] == Path.OVAL, "non-square oval uses oval clip");

        Path source = new Path();
        source.addRect(0, 0, 20, 20, Path.Direction.CW);
        outline.setPath(source);
        Outline snapshot = new Outline(outline);
        source.reset();
        outline.mPath.reset();
        Probe copied = new Probe();
        snapshot.huskClip(copied);
        check(!copied.path.isEmpty(), "outline snapshots a mutable path");

        outline.setRect(1, 2, 3, 4);
        Probe rect = new Probe();
        outline.huskClip(rect);
        check(rect.path == null && rect.box.equals(new Rect(1, 2, 3, 4)), "plain rect uses rectangular clip");

        RenderNode node = new RenderNode("test");
        node.huskAddEdgeStretch(0, .09f);
        node.huskAddEdgeStretch(0, -.09f);
        check(!node.clearStretch(), "opposite directions cancel");
        node.huskAddEdgeStretch(.06f, 0);
        check(node.clearStretch() && !node.clearStretch(), "clear resets pending stretch");
        System.out.println("Outline and edge-stretch smoke checks passed");
    }
}
