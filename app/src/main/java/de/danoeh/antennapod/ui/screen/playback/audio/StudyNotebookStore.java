package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

final class StudyNotebookStore extends SQLiteOpenHelper {
    private static final String TABLE = "study_notes";
    private static final String[] FIELDS = {
        "_id", "feed_id", "media_id", "cue_ms", "audio_ms", "podcast", "episode", "sentence",
        "translation", "explanation", "vocabulary"
    };

    record Note(long id, long feedId, long mediaId, long cueMs, long audioMs,
                String podcast, String episode, String sentence, String translation, String explanation,
                String vocabulary) {
    }

    StudyNotebookStore(Context context) {
        super(context.getApplicationContext(), "study-notebook.db", null, 1);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE study_notes (_id INTEGER PRIMARY KEY, feed_id INTEGER NOT NULL, "
                + "media_id INTEGER NOT NULL, cue_ms INTEGER NOT NULL, audio_ms INTEGER NOT NULL, "
                + "podcast TEXT NOT NULL, episode TEXT NOT NULL, sentence TEXT NOT NULL, "
                + "translation TEXT NOT NULL, explanation TEXT NOT NULL, vocabulary TEXT NOT NULL, "
                + "UNIQUE (media_id, cue_ms, sentence))");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int from, int to) {
        throw new IllegalStateException();
    }

    @Nullable
    Note find(long mediaId, long cueMs, String sentence) {
        try (Cursor cursor = getReadableDatabase().query(TABLE, FIELDS,
                "media_id = ? AND cue_ms = ? AND sentence = ?",
                new String[]{String.valueOf(mediaId), String.valueOf(cueMs), sentence}, null, null, null)) {
            return cursor.moveToFirst() ? read(cursor) : null;
        }
    }

    List<Note> list(long feedId) {
        List<Note> results = new ArrayList<>();
        String filter = feedId < 0 ? null : "feed_id = ?";
        String[] args = feedId < 0 ? null : new String[]{String.valueOf(feedId)};
        try (Cursor cursor = getReadableDatabase().query(TABLE, FIELDS, filter, args,
                null, null, "_id DESC")) {
            while (cursor.moveToNext()) {
                results.add(read(cursor));
            }
        }
        return results;
    }

    void save(Note note) {
        SQLiteDatabase db = getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put("feed_id", note.feedId());
        values.put("media_id", note.mediaId());
        values.put("cue_ms", note.cueMs());
        values.put("audio_ms", note.audioMs());
        values.put("podcast", note.podcast());
        values.put("episode", note.episode());
        values.put("sentence", note.sentence());
        values.put("translation", note.translation());
        values.put("explanation", note.explanation());
        values.put("vocabulary", note.vocabulary());
        db.beginTransaction();
        try {
            int updated = db.update(TABLE, values, "media_id = ? AND cue_ms = ? AND sentence = ?",
                    new String[]{String.valueOf(note.mediaId()), String.valueOf(note.cueMs()), note.sentence()});
            if (updated == 0) {
                db.insertOrThrow(TABLE, null, values);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void delete(long id) {
        getWritableDatabase().delete(TABLE, "_id = ?", new String[]{String.valueOf(id)});
    }

    private static Note read(Cursor cursor) {
        return new Note(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2), cursor.getLong(3),
                cursor.getLong(4), cursor.getString(5), cursor.getString(6), cursor.getString(7),
                cursor.getString(8), cursor.getString(9), cursor.getString(10));
    }
}
