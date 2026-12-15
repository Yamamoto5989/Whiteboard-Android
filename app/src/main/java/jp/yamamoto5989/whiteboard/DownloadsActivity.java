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
import android.text.InputType;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.SearchView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 保存した画像(PNG)とwbdの一覧・表示・読み込み・共有・名前変更・検索・削除を行う「ダウンロード管理」画面 */
public class DownloadsActivity extends Activity {

    private static final int REQ_PERMISSION = 200;
    private static final int REQ_DELETE_ACCESS = 201;
    private static final int REQ_RENAME_ACCESS = 202;

    private static final int DELETE_OK = 1;
    private static final int DELETE_FAILED = 0;
    private static final int DELETE_NEEDS_USER_ACTION = -1;

    /** 保存済みの全ファイル */
    private final List<ImageStore.Item> allItems = new ArrayList<ImageStore.Item>();
    /** 検索で絞り込んだ、画面に表示中のファイル */
    private final List<ImageStore.Item> items = new ArrayList<ImageStore.Item>();
    private String query = "";
    private TextView emptyView;
    private ListView listView;
    private ItemAdapter adapter;
    private ThumbLoader thumbs;
    private Uri pendingDelete;
    private ImageStore.Item pendingRenameItem;
    private String pendingRenameName;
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
        emptyView = (TextView) findViewById(R.id.empty);
        listView.setEmptyView(emptyView);
        adapter = new ItemAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                ImageStore.Item item = items.get(position);
                if (item.isWbd()) {
                    openWbd(item);
                } else {
                    openImage(item);
                }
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
        allItems.clear();
        allItems.addAll(ImageStore.query(this));
        applyFilter();
    }

    /** 検索文字列で一覧を絞り込む（大文字小文字は区別しない） */
    private void applyFilter() {
        items.clear();
        String q = query.trim().toLowerCase(Locale.getDefault());
        for (ImageStore.Item item : allItems) {
            if (q.length() == 0 || item.name.toLowerCase(Locale.getDefault()).contains(q)) {
                items.add(item);
            }
        }
        emptyView.setText(q.length() > 0 && !allItems.isEmpty()
                ? R.string.no_match : R.string.empty_downloads);
        adapter.notifyDataSetChanged();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.downloads, menu);
        MenuItem searchItem = menu.findItem(R.id.action_search);
        SearchView searchView = (SearchView) searchItem.getActionView();
        searchView.setQueryHint(getString(R.string.search_hint));
        searchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
            @Override
            public boolean onQueryTextSubmit(String text) {
                query = text == null ? "" : text;
                applyFilter();
                return true;
            }

            @Override
            public boolean onQueryTextChange(String text) {
                query = text == null ? "" : text;
                applyFilter();
                return true;
            }
        });
        if (query.length() > 0) {
            // 画面の作り直し（回転など）後も検索中の状態を保つ
            String keep = query;
            searchItem.expandActionView();
            searchView.setQuery(keep, false);
        }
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

    /** wbd をホワイトボードに読み込む（呼び出し元のメイン画面に Uri を返す） */
    private void openWbd(ImageStore.Item item) {
        Intent result = new Intent();
        result.setData(item.uri);
        result.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        setResult(RESULT_OK, result);
        finish();
    }

    private void shareImage(ImageStore.Item item) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(item.mime());
        send.putExtra(Intent.EXTRA_STREAM, item.uri);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, getString(R.string.share_title)));
    }

    private void confirmDelete(final ImageStore.Item item) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.delete_file_confirm_title)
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
                .setTitle(query.trim().length() > 0
                        ? getString(R.string.delete_shown_title, items.size())
                        : getString(R.string.delete_all_confirm_title))
                .setMessage(R.string.delete_all_confirm_message)
                .setPositiveButton(R.string.delete_all, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int failed = 0;
                        for (ImageStore.Item item : new ArrayList<ImageStore.Item>(items)) {
                            if (deleteUri(item.uri) != DELETE_OK) failed++;
                            thumbs.remove(item.key);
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

    // ---- 名前変更 ----

    private void showRenameDialog(final ImageStore.Item item) {
        final String ext = ImageStore.extensionOf(item.name);
        String base = item.name.substring(0, item.name.length() - ext.length());
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setSingleLine(true);
        input.setText(base);
        input.setSelection(base.length());
        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.rename_title)
                .setMessage(ext.length() > 0 ? "（" + ext + "）" : null)
                .setView(input)
                .setPositiveButton(R.string.rename_ok, null)
                .setNegativeButton(R.string.cancel, null)
                .create();
        dialog.setOnShowListener(new DialogInterface.OnShowListener() {
            @Override
            public void onShow(DialogInterface d) {
                // 入力に問題があるときはダイアログを閉じずにメッセージだけ出す
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                        .setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                if (tryRename(item, input.getText().toString(), ext)) {
                                    dialog.dismiss();
                                }
                            }
                        });
            }
        });
        dialog.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dialog.show();
    }

    /** @return ダイアログを閉じてよければ true */
    private boolean tryRename(ImageStore.Item item, String typed, String ext) {
        String base = typed.trim();
        if (ext.length() > 0 && base.toLowerCase(Locale.getDefault())
                .endsWith(ext.toLowerCase(Locale.getDefault()))) {
            base = base.substring(0, base.length() - ext.length()).trim();
        }
        if (base.length() == 0) {
            Toast.makeText(this, R.string.rename_empty, Toast.LENGTH_SHORT).show();
            return false;
        }
        if (!base.equals(ImageStore.sanitize(base)) || base.startsWith(".")) {
            Toast.makeText(this, R.string.rename_invalid, Toast.LENGTH_SHORT).show();
            return false;
        }
        String newName = base + ext;
        if (newName.equals(item.name)) return true; // 変更なし
        for (ImageStore.Item other : allItems) {
            if (other != item && other.type == item.type && other.name.equalsIgnoreCase(newName)) {
                Toast.makeText(this, R.string.rename_exists, Toast.LENGTH_SHORT).show();
                return false;
            }
        }
        performRename(item, newName);
        return true;
    }

    private void performRename(ImageStore.Item item, String newName) {
        int result;
        try {
            result = ImageStore.rename(this, item, newName);
        } catch (SecurityException e) {
            if (Build.VERSION.SDK_INT >= 29 && requestRenameAccess(item, newName, e)) {
                return; // ユーザーの許可を待つ（結果は onActivityResult で処理）
            }
            result = ImageStore.RENAME_FAILED;
        }
        finishRename(result);
    }

    private void finishRename(int result) {
        if (result == ImageStore.RENAME_EXISTS) {
            Toast.makeText(this, R.string.rename_exists, Toast.LENGTH_SHORT).show();
        } else if (result != ImageStore.RENAME_OK) {
            Toast.makeText(this, R.string.rename_failed, Toast.LENGTH_SHORT).show();
        }
        refresh();
    }

    @TargetApi(29)
    private boolean requestRenameAccess(ImageStore.Item item, String newName, SecurityException e) {
        if (!(e instanceof RecoverableSecurityException)) return false;
        try {
            IntentSender sender = ((RecoverableSecurityException) e)
                    .getUserAction().getActionIntent().getIntentSender();
            pendingRenameItem = item;
            pendingRenameName = newName;
            startIntentSenderForResult(sender, REQ_RENAME_ACCESS, null, 0, 0, 0);
            return true;
        } catch (IntentSender.SendIntentException ex) {
            pendingRenameItem = null;
            pendingRenameName = null;
            return false;
        }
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
        } else if (requestCode == REQ_RENAME_ACCESS) {
            ImageStore.Item item = pendingRenameItem;
            String newName = pendingRenameName;
            pendingRenameItem = null;
            pendingRenameName = null;
            if (resultCode == RESULT_OK && item != null && newName != null) {
                int result;
                try {
                    result = ImageStore.rename(this, item, newName);
                } catch (SecurityException e) {
                    result = ImageStore.RENAME_FAILED;
                }
                finishRename(result);
            } else {
                refresh();
            }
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
            return items.get(position).key;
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
                    getString(item.isWbd() ? R.string.type_wbd : R.string.type_png) + "  ·  "
                            + dateFormat.format(new Date(item.dateMs)) + "  ·  "
                            + Formatter.formatShortFileSize(DownloadsActivity.this, item.size));
            float density = getResources().getDisplayMetrics().density;
            thumbs.load(item.key, item.uri, item.isWbd(), thumb, (int) (72 * density));
            row.findViewById(R.id.share).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    shareImage(item);
                }
            });
            row.findViewById(R.id.rename).setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showRenameDialog(item);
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
