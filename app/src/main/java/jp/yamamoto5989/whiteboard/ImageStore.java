package jp.yamamoto5989.whiteboard;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Collections;
import java.util.Comparator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 画像(PNG)とホワイトボードの保存ファイル(wbd)の保存・一覧・名前変更・削除を MediaStore 経由で行う。
 * 保存先は PNG が「Pictures/Whiteboard」、wbd が「Documents/Whiteboard」。
 * Android 10 以降は権限不要、9 以前は WRITE_EXTERNAL_STORAGE が必要。
 */
final class ImageStore {

    static final String FOLDER = "Whiteboard";

    private ImageStore() {}

    static final int TYPE_IMAGE = 0;
    static final int TYPE_WBD = 1;

    static final int RENAME_OK = 1;
    static final int RENAME_FAILED = 0;
    static final int RENAME_EXISTS = -1;

    static final class Item {
        long id;
        /** 画像とwbdで id が重なっても区別できる一意キー */
        long key;
        int type;
        Uri uri;
        String name;
        long size;
        long dateMs;
        /** Android 9 以前のみ：実ファイルのパス */
        String path;

        boolean isWbd() {
            return type == TYPE_WBD;
        }

        String mime() {
            return isWbd() ? "application/octet-stream" : "image/png";
        }
    }

    static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot) : "";
    }

    /** ファイル名に使えない文字を取り除く */
    static String sanitize(String name) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            if (ch < 0x20 || "/\\:*?\"<>|".indexOf(ch) >= 0) continue;
            sb.append(ch);
        }
        return sb.toString().trim();
    }

    /** Android 9 以前でストレージ権限が未許可か */
    static boolean needsLegacyPermission(Context ctx) {
        return Build.VERSION.SDK_INT <= 28
                && ctx.checkCallingOrSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED;
    }

    /** PNG を保存して、その Uri を返す */
    @SuppressWarnings("deprecation")
    static Uri save(Context ctx, byte[] png) throws IOException {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        String name = "whiteboard_" + stamp + ".png";
        ContentResolver resolver = ctx.getContentResolver();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;

        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");

        if (Build.VERSION.SDK_INT >= 29) {
            values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
            values.put(MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/" + FOLDER);
            values.put(MediaStore.Images.Media.IS_PENDING, 1);
            Uri uri = resolver.insert(collection, values);
            if (uri == null) throw new IOException("insert failed");
            try {
                OutputStream out = resolver.openOutputStream(uri);
                if (out == null) throw new IOException("openOutputStream failed");
                try {
                    out.write(png);
                } finally {
                    out.close();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.Images.Media.IS_PENDING, 0);
                resolver.update(uri, done, null, null);
            } catch (IOException | RuntimeException e) {
                try { resolver.delete(uri, null, null); } catch (Exception ignored) {}
                throw e;
            }
            return uri;
        }

        // Android 9 以前：ファイルを直接書いてから MediaStore に登録
        if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
            throw new IOException("storage not mounted");
        }
        File dir = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                FOLDER);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("mkdirs failed");
        File file = new File(dir, name);
        int n = 1;
        while (file.exists()) {
            file = new File(dir, "whiteboard_" + stamp + "_" + n + ".png");
            n++;
        }
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(png);
        } finally {
            out.close();
        }
        long now = System.currentTimeMillis();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, file.getName());
        values.put(MediaStore.Images.Media.TITLE, file.getName());
        values.put(MediaStore.Images.Media.DATA, file.getAbsolutePath());
        values.put(MediaStore.Images.Media.SIZE, file.length());
        values.put(MediaStore.Images.Media.DATE_ADDED, now / 1000);
        values.put(MediaStore.Images.Media.DATE_MODIFIED, now / 1000);
        Uri uri = resolver.insert(collection, values);
        if (uri == null) throw new IOException("insert failed");
        return uri;
    }

    /** wbd を保存して、その Uri を返す。名前が重複する場合は連番を付ける */
    @SuppressWarnings("deprecation")
    static Uri saveWbd(Context ctx, String requestedName, byte[] data) throws IOException {
        String base = sanitize(requestedName == null ? "" : requestedName);
        if (base.toLowerCase(Locale.US).endsWith(".wbd")) {
            base = base.substring(0, base.length() - 4);
        }
        if (base.length() == 0) {
            base = "whiteboard_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        }
        ContentResolver resolver = ctx.getContentResolver();
        Uri collection = MediaStore.Files.getContentUri("external");

        if (Build.VERSION.SDK_INT >= 29) {
            String name = base + ".wbd";
            int n = 1;
            while (nameExists(ctx, collection, name)) {
                name = base + "_" + n + ".wbd";
                n++;
            }
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOCUMENTS + "/" + FOLDER);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = resolver.insert(collection, values);
            if (uri == null) throw new IOException("insert failed");
            try {
                OutputStream out = resolver.openOutputStream(uri);
                if (out == null) throw new IOException("openOutputStream failed");
                try {
                    out.write(data);
                } finally {
                    out.close();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(uri, done, null, null);
            } catch (IOException | RuntimeException e) {
                try { resolver.delete(uri, null, null); } catch (Exception ignored) {}
                throw e;
            }
            return uri;
        }

        // Android 9 以前：ファイルを直接書いてから MediaStore に登録
        if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
            throw new IOException("storage not mounted");
        }
        File dir = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                FOLDER);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("mkdirs failed");
        File file = new File(dir, base + ".wbd");
        int n = 1;
        while (file.exists()) {
            file = new File(dir, base + "_" + n + ".wbd");
            n++;
        }
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(data);
        } finally {
            out.close();
        }
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Files.FileColumns.DISPLAY_NAME, file.getName());
        values.put(MediaStore.Files.FileColumns.TITLE, file.getName());
        values.put(MediaStore.Files.FileColumns.MIME_TYPE, "application/octet-stream");
        values.put(MediaStore.Files.FileColumns.DATA, file.getAbsolutePath());
        values.put(MediaStore.Files.FileColumns.SIZE, file.length());
        values.put(MediaStore.Files.FileColumns.DATE_ADDED, now / 1000);
        values.put(MediaStore.Files.FileColumns.DATE_MODIFIED, now / 1000);
        Uri uri = resolver.insert(collection, values);
        if (uri == null) throw new IOException("insert failed");
        return uri;
    }

    /** Android 10 以降：Documents/Whiteboard に同名のファイルがあるか */
    private static boolean nameExists(Context ctx, Uri collection, String name) {
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(collection,
                    new String[]{MediaStore.MediaColumns._ID},
                    MediaStore.MediaColumns.DISPLAY_NAME + "=? AND "
                            + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                    new String[]{name, Environment.DIRECTORY_DOCUMENTS + "/" + FOLDER + "/%"},
                    null);
            return c != null && c.getCount() > 0;
        } catch (RuntimeException e) {
            return false;
        } finally {
            if (c != null) c.close();
        }
    }

    /**
     * 名前を変更する（newName は拡張子まで含む）。
     * Android 10 以降で他アプリが作ったファイルなどは RecoverableSecurityException（SecurityException）が投げられる。
     * 重複チェックは呼び出し側（一覧の名前との比較）で行い、Android 9 以前は実ファイルの存在も確認する。
     */
    @SuppressWarnings("deprecation")
    static int rename(Context ctx, Item item, String newName) {
        ContentResolver resolver = ctx.getContentResolver();
        ContentValues values = new ContentValues();
        if (Build.VERSION.SDK_INT >= 29) {
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, newName);
            int rows = resolver.update(item.uri, values, null, null);
            return rows > 0 ? RENAME_OK : RENAME_FAILED;
        }
        if (item.path == null) return RENAME_FAILED;
        File from = new File(item.path);
        File to = new File(from.getParentFile(), newName);
        if (to.exists()) return RENAME_EXISTS;
        if (!from.renameTo(to)) return RENAME_FAILED;
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, newName);
        values.put(MediaStore.MediaColumns.TITLE, newName);
        values.put(MediaStore.MediaColumns.DATA, to.getAbsolutePath());
        try {
            resolver.update(item.uri, values, null, null);
        } catch (RuntimeException e) {
            // ファイル自体は改名できているので成功扱い（一覧は次回の再スキャンで追従する）
        }
        return RENAME_OK;
    }

    /** 保存済みの画像とwbdを新しい順に取得 */
    static List<Item> query(Context ctx) {
        List<Item> list = new ArrayList<Item>();
        queryInto(ctx, list, TYPE_IMAGE);
        queryInto(ctx, list, TYPE_WBD);
        Collections.sort(list, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                if (a.dateMs != b.dateMs) return a.dateMs < b.dateMs ? 1 : -1;
                if (a.key != b.key) return a.key < b.key ? 1 : -1;
                return 0;
            }
        });
        return list;
    }

    @SuppressWarnings("deprecation")
    private static void queryInto(Context ctx, List<Item> list, int type) {
        boolean wbd = type == TYPE_WBD;
        Uri collection = wbd ? MediaStore.Files.getContentUri("external")
                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        String dir = wbd ? Environment.DIRECTORY_DOCUMENTS : Environment.DIRECTORY_PICTURES;
        boolean modern = Build.VERSION.SDK_INT >= 29;
        String[] projection = modern
                ? new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED}
                : new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.DATA};
        String selection;
        String[] args;
        String where = wbd ? " AND " + MediaStore.MediaColumns.DISPLAY_NAME + " LIKE '%.wbd'" : "";
        if (modern) {
            selection = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?" + where;
            args = new String[]{dir + "/" + FOLDER + "/%"};
        } else {
            selection = MediaStore.MediaColumns.DATA + " LIKE ?" + where;
            args = new String[]{"%/" + dir + "/" + FOLDER + "/%"};
        }
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(collection, projection, selection, args,
                    MediaStore.MediaColumns.DATE_ADDED + " DESC");
            if (c == null) return;
            while (c.moveToNext()) {
                Item item = new Item();
                item.id = c.getLong(0);
                item.type = type;
                item.key = wbd ? -item.id : item.id;
                item.uri = ContentUris.withAppendedId(collection, item.id);
                item.name = c.getString(1);
                item.size = c.getLong(2);
                item.dateMs = c.getLong(3) * 1000L;
                if (!modern) item.path = c.getString(4);
                if (item.name == null) continue;
                list.add(item);
            }
        } catch (SecurityException e) {
            // 権限がない場合は空の一覧を返す
        } finally {
            if (c != null) c.close();
        }
    }
}
