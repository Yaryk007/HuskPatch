package husk;

import android.app.Dialog;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.Adapter;
import android.widget.EditText;
import android.widget.TextView;
import java.util.HashMap;
import java.util.Map;

/**
 * HuskPatch: the iOS look (Developer options › iOS look, a test). An app's alert dialogs -- the platform's, AppCompat's and
 * Material Components' alike, all built on android.app.Dialog with the platform's button and message ids -- are shown as the
 * iPhone's own alert or action sheet (frosted or Liquid Glass, HUSK_IOS_UI), and its text toasts as an iOS glass capsule.
 * A tap goes back to the dialog's real button or list row, so the app's own listeners run as they would on Android. Dialogs
 * that cannot be told natively (a custom view, a text field, a multi-choice list) keep Android's look.
 * The answer comes back through the input queue (phase 13) to deliver(), on the main thread.
 */
public final class NativeUI {
    private NativeUI() {}

    private static String sStyle;
    /** "frosted" or "liquid" when the iOS look is on, else null. */
    public static String style() {
        if (sStyle == null) { String s = System.getenv("HUSK_IOS_UI"); sStyle = s == null || s.isEmpty() ? "" : s; }
        return sStyle.isEmpty() ? null : sStyle;
    }
    public static boolean enabled() { return style() != null; }

    /** A dialog on screen as a native alert: what its choices are tied to. */
    private static final class Shown {
        final Dialog dialog; final View[] buttons; final AbsListView list; final int count;
        Shown(Dialog d, View[] b, AbsListView l, int n) { dialog = d; buttons = b; list = l; count = n; }
    }
    private static final HashMap<Integer, Shown> sShown = new HashMap<>();
    private static int sNext = 1;

    /** From Dialog.show, once the dialog's views are made: true when it is now on screen as the iPhone's own alert. */
    public static boolean showAlert(Dialog d, View decor) {
        if (!enabled() || decor == null) return false;
        try {
            Found f = new Found();
            scan(decor, f);
            if (f.reject) return false;
            View[] buttons = { visibleText(f.b1), visibleText(f.b2), visibleText(f.b3) };
            boolean anyButton = buttons[0] != null || buttons[1] != null || buttons[2] != null;
            AbsListView list = f.list != null && f.list.getVisibility() == View.VISIBLE && f.list.getAdapter() != null ? f.list : null;
            if (list != null) {
                int mode = list.getChoiceMode();
                if (mode == AbsListView.CHOICE_MODE_MULTIPLE || mode == AbsListView.CHOICE_MODE_MULTIPLE_MODAL) return false;
                if (mode == AbsListView.CHOICE_MODE_SINGLE && anyButton) return false;  /* pick, then confirm: Android's own */
            }
            if (!anyButton && list == null) return false;
            String title = text(f.title);
            if (title.isEmpty() && d instanceof android.app.AlertDialog) title = ((android.app.AlertDialog) d).huskTitle();
            String message = text(f.message);
            if (message.isEmpty() && d instanceof android.app.AlertDialog) message = ((android.app.AlertDialog) d).huskMessage();
            StringBuilder bs = new StringBuilder();
            for (int k = 0; k < 3; k++) { if (k > 0) bs.append('\n'); if (buttons[k] != null) bs.append(oneLine(((TextView) buttons[k]).getText())); }
            StringBuilder items = new StringBuilder();
            int n = 0, checked = -1;
            if (list != null) {
                Adapter a = list.getAdapter();
                n = Math.min(a.getCount(), 200);
                for (int i = 0; i < n; i++) {
                    if (i > 0) items.append('\n');
                    items.append(oneLine(itemText(a, i, list)));
                }
                if (list.getChoiceMode() == AbsListView.CHOICE_MODE_SINGLE) checked = list.getCheckedItemPosition();
            }
            /* bit 0: an action sheet (a list to pick from); bit 1: it can be cancelled (back, a tap outside) */
            int style = (list != null && message.isEmpty() ? 1 : 0) | (d.huskCancelable() ? 2 : 0);
            int id;
            synchronized (sShown) { id = sNext++; sShown.put(id, new Shown(d, buttons, list, n)); }
            boolean ok = Native.nativeAlert(id, style, title, message, bs.toString(), items.toString(), checked);
            if (!ok) { synchronized (sShown) { sShown.remove(id); } return false; }
            return true;
        } catch (Throwable t) {
            android.util.Log.w("Husk", "iOS look: showing the dialog natively failed; Android's look instead", t);
            return false;
        }
    }

    /** The app dismissed a dialog shown natively: the alert goes away too. */
    public static void closed(Dialog d) {
        Integer id = null;
        synchronized (sShown) {
            for (Map.Entry<Integer, Shown> e : sShown.entrySet()) if (e.getValue().dialog == d) { id = e.getKey(); break; }
            if (id != null) sShown.remove(id);
        }
        if (id != null) try { Native.nativeDismiss(id); } catch (Throwable t) {}
    }

    /** From the input queue: what was tapped -- 0..2 a button (positive, negative, neutral), 100 + i row i, -1 cancelled. */
    static void deliver(int id, int choice) {
        Shown s;
        synchronized (sShown) { s = sShown.remove(id); }
        if (s == null) return;
        Dialog d = s.dialog;
        try {
            if (choice >= 0 && choice < 3 && s.buttons[choice] != null) {
                s.buttons[choice].performClick();
            } else if (choice >= 100 && s.list != null && choice - 100 < s.count) {
                int pos = choice - 100;
                int first = s.list.getFirstVisiblePosition();
                View row = pos - first >= 0 && pos - first < s.list.getChildCount() ? s.list.getChildAt(pos - first) : null;
                s.list.performItemClick(row, pos, s.list.getAdapter().getItemId(pos));
            } else {
                d.cancel();
            }
        } catch (Throwable t) {
            android.util.Log.e("Husk", "iOS look: the dialog's listener failed", t);
        }
        /* the alert is gone on the iPhone: a dialog its listener left up (a single-choice list) closes as the alert did */
        if (d.isShowing()) d.dismiss();
    }

    /** Toast.show: a text toast as an iOS glass capsule. true when the host showed it. */
    public static boolean toast(CharSequence text, boolean longDuration) {
        if (!enabled() || text == null) return false;
        try { return Native.nativeToast(text.toString(), longDuration); } catch (Throwable t) { return false; }
    }

    // ---- reading the dialog's views
    private static final class Found {
        TextView title, message; View b1, b2, b3; AbsListView list; boolean reject;
    }
    private static void scan(View v, Found f) {
        if (v.getVisibility() == View.GONE) return;
        if (v instanceof EditText || v instanceof android.webkit.WebView || v instanceof android.view.SurfaceView) { f.reject = true; return; }
        int id = v.getId();
        if (id == android.R.id.button1) f.b1 = v;
        else if (id == android.R.id.button2) f.b2 = v;
        else if (id == android.R.id.button3) f.b3 = v;
        else if (id == android.R.id.message && v instanceof TextView) f.message = (TextView) v;
        else if (id != View.NO_ID) {
            String name = entry(v);
            if ("alertTitle".equals(name) && v instanceof TextView) f.title = (TextView) v;
            else if (("custom".equals(name) || id == android.R.id.custom) && v instanceof ViewGroup && ((ViewGroup) v).getChildCount() > 0) { f.reject = true; return; }
        }
        if (v instanceof AbsListView) { if (f.list == null) f.list = (AbsListView) v; return; }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount() && !f.reject; i++) scan(g.getChildAt(i), f);
        }
    }
    private static String entry(View v) {
        try { return v.getResources().getResourceEntryName(v.getId()); } catch (RuntimeException e) { return null; }
    }
    private static View visibleText(View b) {
        if (!(b instanceof TextView) || b.getVisibility() != View.VISIBLE) return null;
        CharSequence t = ((TextView) b).getText();
        return t != null && t.length() > 0 ? b : null;
    }
    private static String text(TextView t) {
        if (t == null || t.getVisibility() != View.VISIBLE || t.getText() == null) return "";
        return t.getText().toString();
    }
    private static String oneLine(CharSequence s) { return s == null ? "" : s.toString().replace('\n', ' ').trim(); }
    private static CharSequence itemText(Adapter a, int i, ViewGroup parent) {
        Object o = a.getItem(i);
        if (o instanceof CharSequence) return (CharSequence) o;
        try {
            View row = a.getView(i, null, parent);
            TextView t = firstText(row);
            if (t != null) return t.getText();
        } catch (RuntimeException e) {}
        return o == null ? "" : o.toString();
    }
    private static TextView firstText(View v) {
        if (v instanceof TextView) return (TextView) v;
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) { TextView t = firstText(((ViewGroup) v).getChildAt(i)); if (t != null) return t; }
        return null;
    }
}
