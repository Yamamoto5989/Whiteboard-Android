package jp.yamamoto5989.whiteboard;

import android.Manifest;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.ActionBar;
import android.app.AlertDialog;
import android.app.RecoverableSecurityException;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** 保存した画像の一覧・表示・共有・削除を行う「ダウンロード管理」画面 */
public class DownloadsActivity extends Activity {

    private static final int REQ_PERMISSION = 200;
    private static final int REQ_DELETE_ACCESS = 201;

    private static final int DELETE_OK = 1;
    private static final int DELETE_FAILED = 0;
    private static final int DELETE_NEEDS_USER_ACTION = -1;

    private final List<ImageStore.Item> items = new ArrayList<ImageStore.Item>();
    private ListView listView;
    private ItemAdapter adapter;
    private ThumbLoader thumbs;
    private Uri pendingDelete;
    private boolean askedPermission;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_downloads);

        ActionBar bar = getActionBar();
        if (bar != null) {
            bar.setDisplayHomeAsUpEnabled(true);
        }

        thumbs = new ThumbLoader(getContentResolver());
        listView = (ListView) findViewById(R.id.list);
        listView.setEmptyView(findViewById(R.id.empty));
        adapter = new ItemAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                openImage(items.get(position));
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ImageStore.needsLegacyPermission(this) && Build.VERSION.SDK_INT >= 23) {
            if (!askedPermission) {
                askedPermission = true;
                requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_PERMISSION);
            }
            return;
        }
        refresh();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSION) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            refresh();
        } else {
            Toast.makeText(this, R.string.permission_denied, Toast.LENGTH_LONG).show();
        }
    }

    private void refresh() {
        items.clear();
        items.addAll(ImageStore.query(this));
        adapter.notifyDataSetChanged();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.downloads, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        if (item.getItemId() == R.id.action_delete_all) {
            if (!items.isEmpty()) confirmDeleteAll();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    // ---- 操作 ----

    private void openImage(ImageStore.Item item) {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(item.uri, "image/png");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_viewer, Toast.LENGTH_SHORT).show();
        }
    }

    private void shareImage(ImageStore.Item item) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("image/png");
        send.putExtra(Intent.EXTRA_STREAM, item.uri);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, getString(R.string.share_title)));
    }

    private void confirmDelete(final ImageStore.Item item) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_confirm_title)
                .setMessage(item.name)
                .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        deleteSingle(item.uri);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void confirmDeleteAll() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_all_confirm_title)
                .setMessage(R.string.delete_all_confirm_message)
                .setPositiveButton(R.string.delete_all, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int failed = 0;
                        for (ImageStore.Item item : new ArrayList<ImageStore.Item>(items)) {
                            if (deleteUri(item.uri) != DELETE_OK) failed++;
                            thumbs.remove(item.id);
                        }
                        refresh();
                        if (failed > 0) {
                            Toast.makeText(DownloadsActivity.this, R.string.delete_failed,
                                    Toast.LENGTH_SHORT).show();
                        }
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void deleteSingle(Uri uri) {
        int result = deleteUri(uri);
        if (result == DELETE_FAILED) {
            Toast.makeText(this, R.string.delete_failed, Toast.LENGTH_SHORT).show();
        }
        if (result != DELETE_NEEDS_USER_ACTION) {
            refresh();
        }
    }

    /** 削除結果: DELETE_OK / DELETE_FAILED / DELETE_NEEDS_USER_ACTION（Android 10+ で他アプリ作成の画像など） */
    private int deleteUri(Uri uri) {
        try {
            int rows = getContentResolver().delete(uri, null, null);
            return rows > 0 ? DELETE_OK : DELETE_FAILED;
        } catch (SecurityException e) {
            if (Build.VERSION.SDK_INT >= 29 && requestDeleteAccess(uri, e)) {
                return DELETE_NEEDS_USER_ACTION;
            }
            return DELETE_FAILED;
        }
    }

    @TargetApi(29)
    private boolean requestDeleteAccess(Uri uri, SecurityException e) {
        if (!(e instanceof RecoverableSecurityException)) return false;
        try {
            IntentSender sender = ((RecoverableSecurityException) e)
                    .getUserAction().getActionIntent().getIntentSender();
            pendingDelete = uri;
            startIntentSenderForResult(sender, REQ_DELETE_ACCESS, null, 0, 0, 0);
            return true;
        } catch (IntentSender.SendIntentException ex) {
            pendingDelete = null;
            return false;
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_DELETE_ACCESS) {
            Uri uri = pendingDelete;
            pendingDelete = null;
            if (resultCode == RESULT_OK && uri != null) {
                if (deleteUri(uri) == DELETE_FAILED) {
                    Toast.makeText(this, R.string.delete_failed, Toast.LENGTH_SHORT).show();
                }
            }
            refresh();
        }
    }

    @Override
    protected void onDestroy() {
        thumbs.shutdown();
        super.onDestroy();
    }

    // ---- 一覧アダプター ----

    private class ItemAdapter extends BaseAdapter {
        private final DateFormat dateFormat =
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return items.get(position).id;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(DownloadsActivity.this)
                        .inflate(R.layout.item_download, parent, false);
            }
            final ImageStore.Item item = items.get(position);
            ImageView thumb = (ImageView) row.findViewById(R.id.thumb);
            ((TextView) row.findViewById(R.id.name)).setText(item.name);
            ((TextView) row.findViewById(R.id.info)).setText(
                    dateFormat.format(new Date(item.dateMs)) + "  ·  "
                            + Formatter.formatShortFileSize(DownloadsActivity.this, item.size));
            float density = getResources().getDisplayMetrics().density;
            thumbs.load(item.id, item.uri, thumb, (int) (72 * density));
            row.findViewById(R.id.share).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    shareImage(item);
                }
            });
            row.findViewById(R.id.delete).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    confirmDelete(item);
                }
            });
            return row;
        }
    }
}
