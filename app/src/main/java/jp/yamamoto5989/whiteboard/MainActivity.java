package jp.yamamoto5989.whiteboard;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.View;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.UnsupportedEncodingException;

public class MainActivity extends Activity {

    private static final int REQ_STORAGE = 100;
    private static final String START_URL = "file:///android_asset/index.html";

    /**
     * Web側の「a[download] + data: URL」のクリックを横取りして、ネイティブ側で保存させるスクリプト。
     * （古いWebViewではdata:URLのダウンロードが通知されないことがあるための保険）
     */
    private static final String INJECT_JS =
            "(function(){"
                    + "if(window.__wbPatched||!window.AndroidBridge)return;"
                    + "window.__wbPatched=true;"
                    + "var orig=HTMLAnchorElement.prototype.click;"
                    + "HTMLAnchorElement.prototype.click=function(){"
                    + "var h=this.href||'';"
                    + "if(this.hasAttribute('download')&&h.indexOf('data:')===0){"
                    + "try{AndroidBridge.saveDataUrl(h);}catch(e){}"
                    + "return;}"
                    + "return orig.apply(this,arguments);};"
                    + "})();";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideSnack = new Runnable() {
        @Override
        public void run() {
            snackbar.setVisibility(View.GONE);
        }
    };

    private WebView webView;
    private View snackbar;
    private TextView snackText;
    private byte[] pendingBytes;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        webView = (WebView) findViewById(R.id.webview);
        snackbar = findViewById(R.id.snackbar);
        snackText = (TextView) findViewById(R.id.snack_text);

        View.OnClickListener openManager = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, DownloadsActivity.class));
            }
        };
        findViewById(R.id.fab_downloads).setOnClickListener(openManager);
        findViewById(R.id.snack_button).setOnClickListener(openManager);

        setupWebView();
        webView.loadUrl(START_URL);
    }

    private void setupWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setTextZoom(100);

        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setHapticFeedbackEnabled(false);
        webView.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                return true; // 長押しによる選択などを無効化
            }
        });

        webView.addJavascriptInterface(new Bridge(), "AndroidBridge");

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(INJECT_JS, null);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                // アプリ内のページ以外には遷移させない
                return !url.startsWith("file:///android_asset/");
            }
        });

        // 上のスクリプトで拾えなかった data: のダウンロードの保険
        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimetype, long contentLength) {
                if (url != null && url.startsWith("data:")) {
                    handleDataUrl(url);
                } else {
                    toast(getString(R.string.unsupported_download));
                }
            }
        });
    }

    /** JavaScript から呼ばれる（別スレッドで実行される） */
    private class Bridge {
        @JavascriptInterface
        public void saveDataUrl(String dataUrl) {
            handleDataUrl(dataUrl);
        }
    }

    private void handleDataUrl(String dataUrl) {
        final byte[] bytes = decodeDataUrl(dataUrl);
        if (bytes == null || bytes.length == 0) {
            toast(getString(R.string.save_failed));
            return;
        }
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                startSave(bytes);
            }
        });
    }

    private static byte[] decodeDataUrl(String dataUrl) {
        try {
            int comma = dataUrl.indexOf(',');
            if (comma < 0) return null;
            String header = dataUrl.substring(0, comma);
            String payload = dataUrl.substring(comma + 1);
            if (header.contains(";base64")) {
                return Base64.decode(payload, Base64.DEFAULT);
            }
            return Uri.decode(payload).getBytes("ISO-8859-1");
        } catch (IllegalArgumentException e) {
            return null;
        } catch (UnsupportedEncodingException e) {
            return null;
        }
    }

    private void startSave(byte[] bytes) {
        if (ImageStore.needsLegacyPermission(this)) {
            if (Build.VERSION.SDK_INT >= 23) {
                pendingBytes = bytes;
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            } else {
                toast(getString(R.string.permission_denied));
            }
            return;
        }
        doSave(bytes);
    }

    private void doSave(final byte[] bytes) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ImageStore.save(MainActivity.this, bytes);
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            showSnack(getString(R.string.saved_message));
                        }
                    });
                } catch (IOException e) {
                    toast(getString(R.string.save_failed));
                } catch (RuntimeException e) {
                    toast(getString(R.string.save_failed));
                }
            }
        }).start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_STORAGE) return;
        byte[] bytes = pendingBytes;
        pendingBytes = null;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (bytes != null) doSave(bytes);
        } else {
            toast(getString(R.string.permission_denied));
        }
    }

    private void showSnack(String message) {
        snackText.setText(message);
        snackbar.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideSnack);
        handler.postDelayed(hideSnack, 5000);
    }

    private void toast(final String message) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    @Override
    public void onBackPressed() {
        // 誤って戻るボタンで描いた内容が消えないよう確認する
        new AlertDialog.Builder(this)
                .setTitle(R.string.exit_title)
                .setMessage(R.string.exit_message)
                .setPositiveButton(R.string.exit, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        finish();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        webView.onResume();
    }

    @Override
    protected void onPause() {
        webView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(hideSnack);
        webView.removeJavascriptInterface("AndroidBridge");
        webView.destroy();
        super.onDestroy();
    }
}
