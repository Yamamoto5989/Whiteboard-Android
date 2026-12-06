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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 画像の保存・一覧・削除を MediaStore 経由で行う。
 * 保存先は「Pictures/Whiteboard」。Android 10 以降は権限不要、9 以前は WRITE_EXTERNAL_STORAGE が必要。
 */
final class ImageStore {

    static final String FOLDER = "Whiteboard";

    private ImageStore() {}

    static final class Item {
        long id;
        Uri uri;
        String name;
        long size;
        long dateMs;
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

    /** 保存済み画像を新しい順に取得 */
    @SuppressWarnings("deprecation")
    static List<Item> query(Context ctx) {
        List<Item> list = new ArrayList<Item>();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        String[] projection = {
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_ADDED
        };
        String selection;
        String[] args;
        if (Build.VERSION.SDK_INT >= 29) {
            selection = MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?";
            args = new String[]{Environment.DIRECTORY_PICTURES + "/" + FOLDER + "/%"};
        } else {
            selection = MediaStore.Images.Media.DATA + " LIKE ?";
            args = new String[]{"%/" + Environment.DIRECTORY_PICTURES + "/" + FOLDER + "/%"};
        }
        Cursor c = null;
        try {
            c = ctx.getContentResolver().query(collection, projection, selection, args,
                    MediaStore.Images.Media.DATE_ADDED + " DESC, " + MediaStore.Images.Media._ID + " DESC");
            if (c == null) return list;
            while (c.moveToNext()) {
                Item item = new Item();
                item.id = c.getLong(0);
                item.uri = ContentUris.withAppendedId(collection, item.id);
                item.name = c.getString(1);
                item.size = c.getLong(2);
                item.dateMs = c.getLong(3) * 1000L;
                list.add(item);
            }
        } catch (SecurityException e) {
            // 権限がない場合は空の一覧を返す
        } finally {
            if (c != null) c.close();
        }
        return list;
    }
}
