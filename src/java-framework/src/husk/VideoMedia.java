// SPDX-License-Identifier: GPL-2.0-or-later
package husk;

import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.List;

/** Video writes to Android's shared gallery. The finished file stays in shared storage for Files. */
public final class VideoMedia extends ContentProvider {
    public static final VideoMedia INSTANCE = new VideoMedia();
    private static final int SAVE_TO_PHOTOS = 3;
    private static final String[] COLUMNS = { "_id", "_display_name", "mime_type", "_size", "relative_path", "is_pending", "_data" };

    private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>();
    private long nextId = 1;

    private static final class Entry {
        final File file;
        final String mime, relativePath;
        boolean pending, handedOff;
        boolean writing, writeFailed;

        Entry(File file, String mime, String relativePath, boolean pending) {
            this.file = file;
            this.mime = mime;
            this.relativePath = relativePath;
            this.pending = pending;
        }

        void publish() {
            if (!pending && !writing && !writeFailed && !handedOff && file.isFile() && file.length() > 0) {
                handedOff = Native.exportDocument(file.getAbsolutePath(), SAVE_TO_PHOTOS);
            }
        }
    }

    public static boolean handles(Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme()) || !"media".equals(uri.getAuthority())) return false;
        List<String> path = uri.getPathSegments();
        return (path.size() == 3 || path.size() == 4)
            && ("external".equals(path.get(0)) || "external_primary".equals(path.get(0)))
            && "video".equals(path.get(1)) && "media".equals(path.get(2));
    }

    private static long itemId(Uri uri) {
        if (uri.getPathSegments().size() != 4) return -1;
        try { return Long.parseLong(uri.getLastPathSegment()); }
        catch (NumberFormatException e) { return -1; }
    }

    @Override public boolean onCreate() { return true; }

    private static String relativePath(String path) {
        if (path == null || path.isEmpty()) return "Movies/";
        String[] segments = path.split("/");
        if (segments.length == 0 || (!"Movies".equals(segments[0]) && !"DCIM".equals(segments[0]))) return "Movies/";
        StringBuilder relative = new StringBuilder();
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) return "Movies/";
            relative.append(Documents.sanitize(segment)).append('/');
        }
        return relative.toString();
    }

    @Override public synchronized Uri insert(Uri uri, ContentValues values) {
        if (uri.getPathSegments().size() != 3 || values == null) return null;
        String mime = values.getAsString("mime_type");
        if (mime == null) mime = "video/mp4";
        if (!mime.startsWith("video/")) return null;
        String name = values.getAsString("_display_name");
        name = name == null ? "Video" : Documents.sanitize(name);
        if (!name.contains(".")) {
            String extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            if (extension != null) name += "." + extension;
        }
        String relative = relativePath(values.getAsString("relative_path"));
        File dir = new File(Native.externalDir(), relative);
        if (!dir.isDirectory() && !dir.mkdirs()) return null;
        File file = Documents.unique(dir, name);
        try (FileOutputStream ignored = new FileOutputStream(file)) {
            long id = nextId++;
            entries.put(id, new Entry(file, mime, relative, Boolean.TRUE.equals(values.getAsBoolean("is_pending"))));
            return ContentUris.withAppendedId(uri, id);
        } catch (IOException e) {
            return null;
        }
    }

    @Override public synchronized Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        String[] columns = projection != null ? projection : COLUMNS;
        MatrixCursor result = new MatrixCursor(columns);
        long id = itemId(uri);
        Entry entry = entries.get(id);
        if (entry == null || !entry.file.exists()) return result;
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            switch (columns[i]) {
            case "_id": row[i] = id; break;
            case "_display_name": row[i] = entry.file.getName(); break;
            case "mime_type": row[i] = entry.mime; break;
            case "_size": row[i] = entry.file.length(); break;
            case "relative_path": row[i] = entry.relativePath; break;
            case "is_pending": row[i] = entry.pending ? 1 : 0; break;
            case "_data": row[i] = entry.file.getAbsolutePath(); break;
            default: break;
            }
        }
        result.addRow(row);
        return result;
    }

    @Override public synchronized String getType(Uri uri) {
        Entry entry = entries.get(itemId(uri));
        return entry == null ? "vnd.android.cursor.dir/video" : entry.mime;
    }

    @Override public synchronized int update(Uri uri, ContentValues values, String selection, String[] args) {
        Entry entry = entries.get(itemId(uri));
        if (entry == null || values == null || !values.containsKey("is_pending")) return 0;
        entry.pending = Boolean.TRUE.equals(values.getAsBoolean("is_pending"));
        entry.publish();
        return 1;
    }

    @Override public synchronized int delete(Uri uri, String selection, String[] args) {
        long id = itemId(uri);
        Entry entry = entries.get(id);
        if (entry == null || entry.writing || (entry.file.exists() && !entry.file.delete())) return 0;
        entries.remove(id);
        return 1;
    }

    private Entry requireEntry(Uri uri) throws FileNotFoundException {
        Entry entry = entries.get(itemId(uri));
        if (entry == null) throw new FileNotFoundException(uri.toString());
        return entry;
    }

    public synchronized FileInputStream inputStream(Uri uri) throws FileNotFoundException {
        return new FileInputStream(requireEntry(uri).file);
    }

    private void beginWrite(Entry entry) {
        entry.writing = true;
        entry.writeFailed = false;
    }

    private synchronized void finishWrite(Entry entry, boolean failed) {
        entry.writing = false;
        entry.writeFailed = failed;
        entry.publish();
    }

    @Override public synchronized ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Entry entry = requireEntry(uri);
        boolean writing = mode.contains("w");
        if (writing && entry.writing) throw new FileNotFoundException("Video is already being written");
        ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.parseMode(mode));
        if (!writing) return descriptor;
        beginWrite(entry);
        return new ParcelFileDescriptor(descriptor) {
            private boolean closed;
            @Override public synchronized void close() throws IOException {
                if (closed) return;
                closed = true;
                try { super.close(); } catch (IOException e) { finishWrite(entry, true); throw e; }
                finishWrite(entry, false);
            }
        };
    }

    public synchronized OutputStream outputStream(Uri uri, String mode) throws FileNotFoundException {
        Entry entry = requireEntry(uri);
        if (entry.writing) throw new FileNotFoundException("Video is already being written");
        FileOutputStream output = new FileOutputStream(entry.file, mode != null && mode.contains("a"));
        beginWrite(entry);
        return new FilterOutputStream(output) {
            private boolean closed, writeFailed;

            @Override public void write(int value) throws IOException {
                try { out.write(value); } catch (IOException e) { writeFailed = true; throw e; }
            }

            @Override public void write(byte[] buffer, int offset, int count) throws IOException {
                try { out.write(buffer, offset, count); } catch (IOException e) { writeFailed = true; throw e; }
            }

            @Override public synchronized void close() throws IOException {
                if (closed) return;
                closed = true;
                try { super.close(); } catch (IOException e) { finishWrite(entry, true); throw e; }
                finishWrite(entry, writeFailed);
            }
        };
    }

    /** Legacy exporters write the movie themselves and ask Android to scan the finished file. */
    public static Uri scan(String path, String mime) {
        if (path == null) return null;
        File file = new File(path);
        String type = mime != null ? mime : Documents.mimeOf(file);
        if (!type.startsWith("video/") || !file.isFile() || file.length() == 0) return null;
        return Native.exportDocument(file.getAbsolutePath(), SAVE_TO_PHOTOS) ? Uri.fromFile(file) : null;
    }
}
