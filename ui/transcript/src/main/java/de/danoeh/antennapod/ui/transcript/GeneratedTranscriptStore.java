package de.danoeh.antennapod.ui.transcript;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.SQLException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;
import android.util.AtomicFile;
import android.util.LruCache;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import okio.ByteString;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class GeneratedTranscriptStore {
    private static final String VERSION = "AntennaPod-ASR/1";
    private static final String INDEX = "generatedTranscriptIndex";
    private static final String EPOCH = "generatedTranscriptEpoch";
    private static final String DATABASE = "generated-transcripts.db";
    private static final String LIVE = "";
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_SEGMENTS = 100000;
    private static final LruCache<String, String> VERIFIED = new LruCache<>(32);
    private static Checkpoints checkpoints;
    private static String checkpointsPath;

    private GeneratedTranscriptStore() {
    }

    public static final class Snapshot {
        public final String fingerprint;
        public final String model;
        public final long coveredMs;
        public final boolean complete;
        public final Transcript transcript;

        private Snapshot(String fingerprint, String model, GeneratedTranscript transcript) {
            this.fingerprint = fingerprint;
            this.model = model;
            this.coveredMs = transcript.coveredMs;
            this.complete = transcript.complete;
            this.transcript = transcript;
        }
    }

    static final class GeneratedTranscript extends Transcript {
        final long coveredMs;
        final boolean complete;

        GeneratedTranscript(long coveredMs, boolean complete) {
            this.coveredMs = coveredMs;
            this.complete = complete;
        }
    }

    private static AtomicFile track(Context context, long mediaId) {
        File directory = new File(context.getNoBackupFilesDir(), "generated-transcripts");
        return new AtomicFile(new File(directory, mediaId + ".asr"));
    }

    private static String audioPath(FeedMedia media) {
        String path = media.getLocalFileUrl();
        return path != null && path.startsWith("file://") ? Uri.parse(path).getPath() : path;
    }

    private static String hint(FeedMedia media) {
        String path = audioPath(media);
        if (path == null || path.isEmpty()) {
            return null;
        }
        String stamp = path + "\n" + media.getDownloadDate();
        if (!path.startsWith("content://")) {
            File file = new File(path);
            long size = file.length();
            if (size <= 0 || !file.isFile()) {
                return null;
            }
            stamp += ":" + size + ":" + file.lastModified();
        }
        return ByteString.encodeUtf8(stamp).sha256().hex();
    }

    public static boolean has(Context context, FeedMedia media) {
        if (media == null || media.getLocalFileUrl() == null) {
            return false;
        }
        String saved = context.getSharedPreferences(INDEX, Context.MODE_PRIVATE)
                .getString(String.valueOf(media.getId()), null);
        return saved != null && saved.equals(hint(media)) && (databaseFile(context).isFile()
                || track(context, media.getId()).getBaseFile().isFile());
    }

    public static String revision(Context context, long mediaId) {
        return context.getSharedPreferences(INDEX, Context.MODE_PRIVATE)
                .getString("revision:" + mediaId, "");
    }

    private static void updateIndex(Context context, FeedMedia media, boolean hasCues, boolean changed) {
        SharedPreferences index = context.getSharedPreferences(INDEX, Context.MODE_PRIVATE);
        String key = String.valueOf(media.getId());
        String value = hasCues ? hint(media) : null;
        if (!Objects.equals(value, index.getString(key, null)) || changed) {
            var edit = index.edit().putString(key, value);
            if (value == null) {
                edit.remove("revision:" + key);
            } else if (changed || revision(context, media.getId()).isEmpty()) {
                edit.putString("revision:" + key, UUID.randomUUID().toString());
            }
            edit.apply();
        }
    }

    private static String stamp(Context context, FeedMedia media) throws IOException {
        String quick = hint(media);
        if (quick == null) {
            throw new IOException("No local episode audio");
        }
        String path = audioPath(media);
        if (path == null) {
            throw new IOException("Episode removed");
        }
        StructStat stat;
        try {
            if (path.startsWith("content://")) {
                try (ParcelFileDescriptor descriptor = context.getContentResolver()
                        .openFileDescriptor(Uri.parse(path), "r")) {
                    if (descriptor == null || descriptor.getStatSize() <= 0) {
                        throw new IOException("Unverifiable local audio");
                    }
                    stat = Os.fstat(descriptor.getFileDescriptor());
                }
            } else {
                stat = Os.stat(path);
            }
        } catch (ErrnoException | SecurityException error) {
            throw new IOException(error);
        }
        if (stat == null) {
            throw new IOException("Unavailable local audio");
        }
        String identity = quick + ":" + stat.st_dev + ":" + stat.st_ino + ":" + stat.st_size
                + ":" + stat.st_mtime + ":" + stat.st_ctime;
        if (Build.VERSION.SDK_INT >= 27 && stat.st_mtim != null && stat.st_ctim != null) {
            identity += ":" + stat.st_mtim.tv_nsec + ":" + stat.st_ctim.tv_nsec;
        }
        return identity;
    }

    public static String fingerprint(Context context, FeedMedia media) throws IOException {
        String before = stamp(context, media);
        String path = audioPath(media);
        if (path == null) {
            throw new IOException("Episode removed");
        }
        try (InputStream input = path.startsWith("content://")
                ? context.getContentResolver().openInputStream(Uri.parse(path)) : new FileInputStream(path)) {
            if (input == null) {
                throw new IOException("Missing episode audio");
            }
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException();
                }
                hash.update(buffer, 0, count);
            }
            if (!before.equals(stamp(context, media))) {
                throw new IOException("Episode audio changed");
            }
            String digest = ByteString.of(hash.digest()).hex();
            VERIFIED.put(before, digest);
            return digest;
        } catch (NoSuchAlgorithmException | SecurityException error) {
            throw new IOException(error);
        }
    }

    public static String verifiedFingerprint(Context context, FeedMedia media) throws IOException {
        String digest = VERIFIED.get(stamp(context, media));
        return digest == null ? fingerprint(context, media) : digest;
    }

    private static boolean invalidTiming(long start, long end, long coveredMs, boolean complete) {
        return start < 0 || end <= start || end - coveredMs > (complete ? 0 : 3000);
    }

    private static File databaseFile(Context context) {
        return new File(context.getNoBackupFilesDir(), DATABASE);
    }

    private static SQLiteDatabase database(Context context) {
        String path = databaseFile(context).getPath();
        if (!path.equals(checkpointsPath)) {
            if (checkpoints != null) {
                checkpoints.close();
            }
            checkpoints = new Checkpoints(context.getApplicationContext(), path);
            checkpointsPath = path;
        }
        return checkpoints.getWritableDatabase();
    }

    public static synchronized Snapshot read(Context context, FeedMedia media) {
        Snapshot result = readCheckpoint(context, media, LIVE);
        if (media != null && !Thread.currentThread().isInterrupted()) {
            updateIndex(context, media, result != null && result.transcript.getSegmentCount() > 0, false);
        }
        return result;
    }

    public static synchronized Snapshot readCheckpoint(Context context, FeedMedia media, String draft) {
        if (media == null || media.getLocalFileUrl() == null) {
            return null;
        }
        try {
            if (databaseFile(context).isFile()) {
                SQLiteDatabase db = database(context);
                String[] key = key(media.getId(), draft);
                try (Cursor state = db.query("tracks", null, "media=? AND slot=?", key, null, null, null)) {
                    if (state.moveToFirst()) {
                        String digest = string(state, "fingerprint");
                        if (!digest.equals(verifiedFingerprint(context, media))) {
                            return null;
                        }
                        GeneratedTranscript transcript = new GeneratedTranscript(number(state, "covered"),
                                number(state, "complete") != 0);
                        List<TranscriptSegment> segments = new ArrayList<>();
                        try (Cursor rows = db.query("cues", null, "media=? AND slot=?", key, null, null, "start")) {
                            while (rows.moveToNext()) {
                                if (Thread.currentThread().isInterrupted()) {
                                    return null;
                                }
                                segments.add(new TranscriptSegment(number(rows, "start"), number(rows, "end"),
                                        string(rows, "words"), string(rows, "speaker")));
                            }
                        }
                        if (segments.size() != number(state, "count")) {
                            return null;
                        }
                        addSegments(transcript, segments);
                        return new Snapshot(digest, string(state, "model"), transcript);
                    }
                }
            }
            return LIVE.equals(draft) ? readLegacy(context, media) : null;
        } catch (IOException | IllegalArgumentException | SQLException | SecurityException error) {
            return null;
        }
    }

    private static Snapshot readLegacy(Context context, FeedMedia media) throws IOException {
        AtomicFile file = track(context, media.getId());
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(file.openRead()))) {
            if (file.getBaseFile().length() > MAX_BYTES || !VERSION.equals(input.readUTF())) {
                return null;
            }
            String digest = input.readUTF();
            if (!digest.equals(verifiedFingerprint(context, media))) {
                return null;
            }
            String model = input.readUTF();
            long coveredMs = input.readLong();
            GeneratedTranscript transcript = new GeneratedTranscript(coveredMs, input.readBoolean());
            int size = input.readInt();
            if (size < 0 || size > MAX_SEGMENTS || coveredMs < 0 || model.isEmpty()) {
                return null;
            }
            List<TranscriptSegment> segments = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                long start = input.readLong();
                long end = input.readLong();
                String words = input.readUTF();
                String speaker = input.readUTF();
                if (Thread.currentThread().isInterrupted()) {
                    throw new InterruptedIOException();
                }
                if (invalidTiming(start, end, coveredMs, transcript.complete) || words.trim().isEmpty()) {
                    return null;
                }
                segments.add(new TranscriptSegment(start, end, words, speaker));
            }
            addSegments(transcript, segments);
            return new Snapshot(digest, model, transcript);
        } catch (FileNotFoundException missing) {
            return null;
        }
    }

    private static void addSegments(GeneratedTranscript transcript, List<TranscriptSegment> segments) {
        Set<String> speakers = new HashSet<>();
        for (TranscriptSegment segment : segments) {
            if (segment.getSpeaker() != null && !segment.getSpeaker().isEmpty()) {
                speakers.add(segment.getSpeaker());
            }
            transcript.addSegment(segment);
        }
        transcript.setSpeakers(speakers);
    }

    private static String[] key(long mediaId, String draft) {
        return new String[]{String.valueOf(mediaId), draft};
    }

    private static String string(Cursor cursor, String column) {
        return cursor.getString(cursor.getColumnIndexOrThrow(column));
    }

    private static long number(Cursor cursor, String column) {
        return cursor.getLong(cursor.getColumnIndexOrThrow(column));
    }

    public static synchronized boolean hasCheckpoint(Context context, long mediaId) {
        if (track(context, mediaId).getBaseFile().isFile()) {
            return true;
        }
        if (!databaseFile(context).isFile()) {
            return false;
        }
        try (Cursor row = database(context).query("tracks", new String[]{"media"}, "media=?",
                new String[]{String.valueOf(mediaId)}, null, null, null, "1")) {
            return row.moveToFirst();
        }
    }

    public static synchronized long epoch(Context context, long mediaId) {
        return context.getSharedPreferences(EPOCH, Context.MODE_PRIVATE).getLong(String.valueOf(mediaId), 0);
    }

    public static synchronized boolean delete(Context context, long mediaId) {
        String id = String.valueOf(mediaId);
        if (!context.getSharedPreferences(EPOCH, Context.MODE_PRIVATE).edit()
                .putLong(id, epoch(context, mediaId) + 1).commit()) {
            return false;
        }
        AtomicFile legacy = track(context, mediaId);
        legacy.delete();
        if (legacy.getBaseFile().exists()) {
            return false;
        }
        if (databaseFile(context).isFile()) {
            SQLiteDatabase db = database(context);
            db.beginTransaction();
            try {
                db.delete("cues", "media=?", new String[]{id});
                db.delete("tracks", "media=?", new String[]{id});
                db.setTransactionSuccessful();
            } catch (SQLException error) {
                return false;
            } finally {
                db.endTransaction();
            }
        }
        return context.getSharedPreferences(INDEX, Context.MODE_PRIVATE).edit().remove(id)
                .remove("revision:" + id).commit();
    }

    public static synchronized Set<Long> storedMediaIds(Context context) {
        Set<Long> ids = new HashSet<>();
        if (databaseFile(context).isFile()) {
            try (Cursor rows = database(context).rawQuery("SELECT DISTINCT media FROM tracks", null)) {
                while (rows.moveToNext()) {
                    ids.add(rows.getLong(0));
                }
            }
        }
        File[] files = track(context, 0).getBaseFile().getParentFile().listFiles();
        if (files != null) {
            for (File file : files) {
                String filename = file.getName();
                if (filename.endsWith(".asr")) {
                    try {
                        ids.add(Long.parseLong(filename.substring(0, filename.length() - 4)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return ids;
    }

    public static synchronized long totalBytes(Context context) {
        File file = databaseFile(context);
        long size = file.length() + new File(file.getPath() + "-journal").length()
                + new File(file.getPath() + "-wal").length() + new File(file.getPath() + "-shm").length();
        File[] files = track(context, 0).getBaseFile().getParentFile().listFiles();
        if (files != null) {
            for (File legacy : files) {
                size += legacy.length();
            }
        }
        return size;
    }

    public static synchronized void discardOtherDrafts(Context context, long mediaId, long epoch, String draft)
            throws IOException {
        requireEpoch(context, mediaId, epoch);
        if (!databaseFile(context).isFile()) {
            return;
        }
        SQLiteDatabase db = database(context);
        db.beginTransaction();
        try {
            String[] args = key(mediaId, draft);
            String otherDrafts = "media=? AND slot<>? AND slot<>''";
            db.delete("cues", otherDrafts, args);
            db.delete("tracks", otherDrafts, args);
            db.setTransactionSuccessful();
        } catch (SQLException error) {
            throw new IOException(error);
        } finally {
            db.endTransaction();
        }
    }

    public static synchronized void write(Context context, FeedMedia media, String fingerprint, String model,
            List<TranscriptSegment> segments, long coveredMs, boolean complete) throws IOException {
        save(context, media, epoch(context, media.getId()), LIVE, fingerprint, model,
                segments, coveredMs, complete, false);
    }

    public static synchronized void append(Context context, FeedMedia media, String fingerprint, String model,
            List<TranscriptSegment> segments, long coveredMs, boolean complete) throws IOException {
        appendCheckpoint(context, media, epoch(context, media.getId()), LIVE, fingerprint, model,
                segments, coveredMs, complete);
    }

    public static synchronized void appendCheckpoint(Context context, FeedMedia media, long epoch, String draft,
            String fingerprint, String model, List<TranscriptSegment> segments, long coveredMs, boolean complete)
            throws IOException {
        save(context, media, epoch, draft, fingerprint, model, segments, coveredMs, complete, true);
    }

    private static void requireEpoch(Context context, long mediaId, long expected) throws IOException {
        if (Thread.currentThread().isInterrupted() || epoch(context, mediaId) != expected) {
            throw new InterruptedIOException("Subtitle generation interrupted");
        }
    }

    private static void save(Context context, FeedMedia media, long epoch, String draft, String fingerprint,
            String model, List<TranscriptSegment> segments, long coveredMs, boolean complete, boolean append)
            throws IOException {
        requireEpoch(context, media.getId(), epoch);
        if (coveredMs < 0 || model == null || model.isEmpty() || segments.size() > MAX_SEGMENTS
                || !verifiedFingerprint(context, media).equals(fingerprint)) {
            throw new IOException("Invalid subtitle checkpoint or changed audio");
        }
        String[] key = key(media.getId(), draft);
        boolean publish = LIVE.equals(draft) || complete;
        int count = 0;
        SQLiteDatabase db = database(context);
        db.beginTransaction();
        try {
            long bytes = 0;
            long lastStart = -1;
            long latestEnd = 0;
            if (append) {
                try (Cursor state = db.query("tracks", null, "media=? AND slot=?", key, null, null, null)) {
                    if (state.moveToFirst()) {
                        if (number(state, "complete") != 0 || !fingerprint.equals(string(state, "fingerprint"))
                                || !model.equals(string(state, "model")) || number(state, "covered") > coveredMs) {
                            throw new IOException("Incompatible subtitle checkpoint");
                        }
                        count = (int) number(state, "count");
                        bytes = number(state, "size");
                        lastStart = number(state, "last_start");
                        latestEnd = number(state, "latest_end");
                    } else if (LIVE.equals(draft)) {
                        Snapshot legacy = readLegacy(context, media);
                        if (legacy != null) {
                            if (legacy.complete || !model.equals(legacy.model) || legacy.coveredMs > coveredMs) {
                                throw new IOException("Incompatible subtitle checkpoint");
                            }
                            List<TranscriptSegment> combined = new ArrayList<>();
                            for (int i = 0; i < legacy.transcript.getSegmentCount(); i++) {
                                combined.add(legacy.transcript.getSegmentAt(i));
                            }
                            combined.addAll(segments);
                            segments = combined;
                        }
                    }
                }
            } else {
                db.delete("cues", "media=? AND slot=?", key);
            }
            if (count + segments.size() > MAX_SEGMENTS) {
                throw new IOException("Subtitle track exceeds segment limit");
            }
            for (TranscriptSegment line : segments) {
                long start = line.getStartTime();
                long end = line.getEndTime();
                String words = line.getWords();
                String speaker = line.getSpeaker();
                if (start <= lastStart || invalidTiming(start, end, coveredMs, complete)
                        || words == null || words.trim().isEmpty()) {
                    throw new IOException("Invalid subtitle timing or text");
                }
                bytes += 32L + words.getBytes(StandardCharsets.UTF_8).length
                        + (speaker == null ? 0 : speaker.getBytes(StandardCharsets.UTF_8).length);
                if (bytes > MAX_BYTES) {
                    throw new IOException("Subtitle track exceeds size limit");
                }
                lastStart = start;
                latestEnd = Math.max(latestEnd, end);
                ContentValues row = identity(media.getId(), draft);
                row.put("start", start);
                row.put("end", end);
                row.put("words", words);
                row.put("speaker", speaker);
                db.insertOrThrow("cues", null, row);
            }
            if (complete && latestEnd > coveredMs) {
                throw new IOException("Subtitle extends beyond audio");
            }
            count += segments.size();
            ContentValues state = identity(media.getId(), draft);
            state.put("fingerprint", fingerprint);
            state.put("model", model);
            state.put("covered", coveredMs);
            state.put("complete", complete ? 1 : 0);
            state.put("count", count);
            state.put("size", bytes);
            state.put("last_start", lastStart);
            state.put("latest_end", latestEnd);
            long row = db.replaceOrThrow("tracks", null, state);
            if (row < 0) {
                throw new IOException("Subtitle checkpoint could not be saved");
            }
            if (!LIVE.equals(draft) && complete) {
                String[] active = key(media.getId(), LIVE);
                db.delete("cues", "media=? AND slot=?", active);
                db.delete("tracks", "media=? AND slot=?", active);
                ContentValues slot = new ContentValues();
                slot.put("slot", LIVE);
                if (db.update("cues", slot, "media=? AND slot=?", key) != count
                        || db.update("tracks", slot, "media=? AND slot=?", key) != 1) {
                    throw new IOException("Subtitle checkpoint could not be published");
                }
            }
            if (!fingerprint.equals(verifiedFingerprint(context, media))) {
                throw new IOException("Episode audio changed");
            }
            requireEpoch(context, media.getId(), epoch);
            db.setTransactionSuccessful();
        } catch (SQLException error) {
            throw new IOException(error);
        } finally {
            db.endTransaction();
        }
        if (publish) {
            track(context, media.getId()).delete();
            updateIndex(context, media, count > 0, true);
        }
    }

    private static ContentValues identity(long mediaId, String slot) {
        ContentValues values = new ContentValues();
        values.put("media", mediaId);
        values.put("slot", slot);
        return values;
    }

    private static final class Checkpoints extends SQLiteOpenHelper {
        Checkpoints(Context context, String path) {
            super(context, path, null, 1);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            db.execSQL("PRAGMA auto_vacuum=FULL");
            db.execSQL("CREATE TABLE tracks (media INTEGER, slot TEXT, fingerprint TEXT, model TEXT,"
                    + " covered INTEGER, complete INTEGER, count INTEGER, size INTEGER,"
                    + " last_start INTEGER, latest_end INTEGER, PRIMARY KEY (media, slot))");
            db.execSQL("CREATE TABLE cues (media INTEGER, slot TEXT, start INTEGER, end INTEGER,"
                    + " words TEXT, speaker TEXT, PRIMARY KEY (media, slot, start))");
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        }
    }
}
