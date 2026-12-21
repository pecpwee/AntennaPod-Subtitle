package de.danoeh.antennapod.net.common.learning;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

final class OfflineTranslations extends SQLiteOpenHelper {
    private static final String DATABASE = "episode-translations.db";
    private static OfflineTranslations instance;

    private OfflineTranslations(Context context) {
        super(context, file(context).getPath(), null, 1);
    }

    private static File file(Context context) {
        return new File(context.getNoBackupFilesDir(), DATABASE);
    }

    private static synchronized OfflineTranslations get(Context context) {
        if (instance == null) {
            instance = new OfflineTranslations(context.getApplicationContext());
        }
        return instance;
    }

    private static SharedPreferences index(Context context) {
        return context.getSharedPreferences("offlineTranslations", Context.MODE_PRIVATE);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE translations (media INTEGER NOT NULL, digest TEXT NOT NULL, answer TEXT NOT NULL,"
                + " PRIMARY KEY (media, digest))");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported translation database upgrade");
    }

    static String version(Context context, long mediaId) {
        SharedPreferences index = index(context);
        return index.getString("version", "") + ":" + index.getString("version:" + mediaId, "");
    }

    static boolean ready(Context context, long mediaId, String stamp) {
        return stamp.equals(index(context).getString("ready:" + mediaId, null));
    }

    static boolean hasCompletion(Context context, long mediaId) {
        return index(context).contains("ready:" + mediaId);
    }

    static void markReady(Context context, long mediaId, String stamp) {
        if (!index(context).edit().putString("ready:" + mediaId, stamp).commit()) {
            throw new IllegalStateException("Could not save translation completion");
        }
    }

    static boolean has(Context context, long mediaId) {
        if (!file(context).exists()) {
            return false;
        }
        try (Cursor rows = get(context).getReadableDatabase().rawQuery(
                "SELECT 1 FROM translations WHERE media=? LIMIT 1", new String[]{Long.toString(mediaId)})) {
            return rows.moveToFirst();
        }
    }

    static List<String> read(Context context, long mediaId, List<String> keys) {
        if (!file(context).exists()) {
            return new ArrayList<>(Collections.nCopies(keys.size(), null));
        }
        List<String> answers = new ArrayList<>(keys.size());
        SQLiteDatabase db = get(context).getReadableDatabase();
        for (String key : keys) {
            try (Cursor result = db.rawQuery("SELECT answer FROM translations WHERE media=? AND digest=?",
                    new String[]{Long.toString(mediaId), key})) {
                answers.add(result.moveToFirst() ? result.getString(0) : null);
            }
        }
        return answers;
    }

    static void write(Context context, long mediaId, List<String> keys, List<String> values) {
        SQLiteDatabase db = get(context).getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < keys.size(); i++) {
                ContentValues row = new ContentValues();
                row.put("media", mediaId);
                row.put("digest", keys.get(i));
                row.put("answer", values.get(i));
                db.replaceOrThrow("translations", null, row);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    static void delete(Context context, long mediaId) {
        index(context).edit().remove("ready:" + mediaId)
                .putString("version:" + mediaId, UUID.randomUUID().toString()).apply();
        if (file(context).exists()) {
            SQLiteDatabase db = get(context).getWritableDatabase();
            db.delete("translations", "media=?", new String[]{Long.toString(mediaId)});
        }
    }

    static synchronized void clear(Context context) {
        index(context).edit().clear().putString("version", UUID.randomUUID().toString()).apply();
        if (instance != null) {
            instance.close();
            instance = null;
        }
        if (file(context).exists() && !SQLiteDatabase.deleteDatabase(file(context))) {
            throw new IllegalStateException("Could not clear offline translations");
        }
    }

    static long size(Context context) {
        File db = file(context);
        return db.length() + new File(db.getPath() + "-wal").length()
                + new File(db.getPath() + "-journal").length();
    }
}
