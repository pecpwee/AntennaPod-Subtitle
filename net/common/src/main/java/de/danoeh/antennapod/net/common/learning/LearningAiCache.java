package de.danoeh.antennapod.net.common.learning;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Base64;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

final class LearningAiCache extends SQLiteOpenHelper {
    private static final int MAX_ROWS = 2048;
    private static LearningAiCache instance;

    private LearningAiCache(Context context) {
        super(context, new File(context.getCacheDir(), "subtitle_ai.db").getPath(), null, 1);
    }

    private static synchronized LearningAiCache get(Context context) {
        if (instance == null) {
            instance = new LearningAiCache(context.getApplicationContext());
        }
        return instance;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE results (digest TEXT PRIMARY KEY, answer TEXT NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        db.execSQL("DROP TABLE IF EXISTS results");
        onCreate(db);
    }

    static String digest(String revision, boolean explain, String text) {
        try {
            String input = revision + (explain ? ":explain:" : ":translate:") + text;
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            return Base64.encodeToString(hash, Base64.NO_WRAP);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static String read(Context context, String digest) {
        try (Cursor result = get(context).getReadableDatabase().rawQuery(
                "SELECT answer FROM results WHERE digest=?", new String[]{digest})) {
            return result.moveToFirst() ? result.getString(0) : null;
        } catch (SQLiteException e) {
            return null;
        }
    }

    static void write(Context context, List<String> digests, List<String> answers) {
        try {
            SQLiteDatabase db = get(context).getWritableDatabase();
            db.beginTransaction();
            try {
                for (int i = 0; i < answers.size(); i++) {
                    db.execSQL("INSERT OR REPLACE INTO results(digest,answer) VALUES(?,?)",
                            new Object[]{digests.get(i), answers.get(i)});
                }
                db.execSQL("DELETE FROM results WHERE rowid <= "
                        + "(SELECT rowid FROM results ORDER BY rowid DESC LIMIT 1 OFFSET " + MAX_ROWS + ")");
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (SQLiteException expected) {
        }
    }

    static void clear(Context context) {
        get(context).getWritableDatabase().delete("results", null, null);
    }
}
