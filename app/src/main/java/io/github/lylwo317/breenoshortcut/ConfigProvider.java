package io.github.lylwo317.breenoshortcut;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/**
 * 跨进程配置提供者，向小布助手进程只读暴露本应用保存的配置 JSON。
 */
public class ConfigProvider extends ContentProvider {
    /**
     * 初始化 ContentProvider，无额外初始化操作。
     *
     * @return 始终返回 {@code true}
     */
    @Override
    public boolean onCreate() {
        return true;
    }

    /**
     * 查询当前配置，返回仅包含 {@code json} 列的单行游标。
     */
    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        MatrixCursor cursor = new MatrixCursor(new String[]{"json"});
        if (getContext() != null) {
            cursor.addRow(new Object[]{ConfigStore.loadRawLocal(getContext())});
        }
        return cursor;
    }

    /**
     * 返回数据的 MIME 类型（JSON）。
     */
    @Override
    public String getType(Uri uri) {
        return "application/json";
    }

    /**
     * 只读 Provider，不支持插入操作。
     */
    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    /**
     * 只读 Provider，不支持删除操作。
     */
    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    /**
     * 只读 Provider，不支持更新操作。
     */
    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
