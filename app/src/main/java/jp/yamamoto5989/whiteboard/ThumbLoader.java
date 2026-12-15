package jp.yamamoto5989.whiteboard;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** サムネイルをバックグラウンドで読み込む簡易ローダー */
final class ThumbLoader {

    private final ContentResolver resolver;
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<Long, Bitmap> cache;

    ThumbLoader(ContentResolver resolver) {
        this.resolver = resolver;
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
        cache = new LruCache<Long, Bitmap>(maxKb / 8) {
            @Override
            protected int sizeOf(Long key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
    }

    void load(final long id, final Uri uri, final boolean wbd, final ImageView view, final int px) {
        view.setTag(Long.valueOf(id));
        Bitmap cached = cache.get(id);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        view.setImageDrawable(null);
        pool.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bm = wbd ? decodeWbd(uri, px) : decode(uri, px);
                if (bm == null) return;
                cache.put(id, bm);
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        Object tag = view.getTag();
                        if (tag instanceof Long && ((Long) tag).longValue() == id) {
                            view.setImageBitmap(bm);
                        }
                    }
                });
            }
        });
    }

    void remove(long id) {
        cache.remove(id);
    }

    void shutdown() {
        pool.shutdownNow();
        cache.evictAll();
    }

    /** wbd の中のPNGをサムネイルにする */
    private Bitmap decodeWbd(Uri uri, int px) {
        try {
            InputStream in = resolver.openInputStream(uri);
            if (in == null) return null;
            byte[] data;
            try {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 128 * 1024 * 1024) return null;
                }
                data = out.toByteArray();
            } finally {
                in.close();
            }
            int[] range = WbdFormat.findPng(data);
            if (range == null) return null;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, range[0], range[1], opts);
            int sample = 1;
            while (opts.outWidth / (sample * 2) >= px && opts.outHeight / (sample * 2) >= px) {
                sample *= 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, range[0], range[1], opts);
        } catch (IOException e) {
            return null;
        } catch (RuntimeException e) {
            return null;
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    private Bitmap decode(Uri uri, int px) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            InputStream in = resolver.openInputStream(uri);
            if (in == null) return null;
            try {
                BitmapFactory.decodeStream(in, null, opts);
            } finally {
                in.close();
            }
            int sample = 1;
            while (opts.outWidth / (sample * 2) >= px && opts.outHeight / (sample * 2) >= px) {
                sample *= 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            in = resolver.openInputStream(uri);
            if (in == null) return null;
            try {
                return BitmapFactory.decodeStream(in, null, opts);
            } finally {
                in.close();
            }
        } catch (IOException e) {
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}
