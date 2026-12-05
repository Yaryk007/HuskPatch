// SPDX-License-Identifier: GPL-2.0-or-later
package android.media;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.IBinder;

public class MediaScannerConnection implements ServiceConnection {
    private final MediaScannerConnectionClient client;
    private boolean connected;

    public MediaScannerConnection(Context context, MediaScannerConnectionClient client) { this.client = client; }

    public static void scanFile(Context context, String[] paths, String[] mimeTypes, OnScanCompletedListener listener) {
        if (paths == null) return;
        for (int i = 0; i < paths.length; i++) {
            String mime = mimeTypes != null && i < mimeTypes.length ? mimeTypes[i] : null;
            Uri uri = husk.VideoMedia.scan(paths[i], mime);
            if (listener != null) listener.onScanCompleted(paths[i], uri);
        }
    }

    public void connect() {
        connected = true;
        if (client != null) client.onMediaScannerConnected();
    }

    public void disconnect() { connected = false; }
    public boolean isConnected() { return connected; }

    public void scanFile(String path, String mime) {
        if (!connected) throw new IllegalStateException("not connected");
        Uri uri = husk.VideoMedia.scan(path, mime);
        if (client != null) client.onScanCompleted(path, uri);
    }

    @Override public void onServiceConnected(ComponentName component, IBinder binder) { connect(); }
    @Override public void onServiceDisconnected(ComponentName component) { disconnect(); }

    public interface OnScanCompletedListener { void onScanCompleted(String path, Uri uri); }
    public interface MediaScannerConnectionClient extends OnScanCompletedListener { void onMediaScannerConnected(); }
}
