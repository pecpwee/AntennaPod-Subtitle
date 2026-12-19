package de.danoeh.antennapod.ui.transcript;

import android.content.Context;
import android.content.SharedPreferences;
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
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.lang.ref.WeakReference;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class GeneratedTranscriptStore {
    private static final String VERSION = "AntennaPod-ASR/1";
    private static final String INDEX = "generatedTranscriptIndex";
    private static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_SEGMENTS = 100000;
    private static WeakReference<Snapshot> last = new WeakReference<>(null);
    private static String lastKey;
    private static final LruCache<String, String> VERIFIED = new LruCache<>(32);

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

    private static AtomicFile track(Context context, FeedMedia media) {
        File directory = new File(context.getNoBackupFilesDir(), "generated-transcripts");
        return new AtomicFile(new File(directory, media.getId() + ".asr"));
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
        return saved != null && saved.equals(hint(media)) && track(context, media).getBaseFile().exists();
    }

    private static void updateIndex(Context context, FeedMedia media, boolean hasCues) {
        SharedPreferences index = context.getSharedPreferences(INDEX, Context.MODE_PRIVATE);
        String key = String.valueOf(media.getId());
        String value = hasCues ? hint(media) : null;
        if (!Objects.equals(value, index.getString(key, null))) {
            index.edit().putString(key, value).apply();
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

    private static String verified(Context context, FeedMedia media) throws IOException {
        String digest = VERIFIED.get(stamp(context, media));
        return digest == null ? fingerprint(context, media) : digest;
    }

    private static boolean invalidTiming(long start, long end, long coveredMs, boolean complete) {
        return start < 0 || end <= start || end - coveredMs > (complete ? 0 : 3000);
    }

    public static synchronized Snapshot read(Context context, FeedMedia media) {
        if (media == null || media.getLocalFileUrl() == null) {
            return null;
        }
        AtomicFile file = track(context, media);
        try (DataInputStream input = new DataInputStream(new BufferedInputStream(file.openRead()))) {
            File base = file.getBaseFile();
            if (base.length() > MAX_BYTES || !VERSION.equals(input.readUTF())) {
                return null;
            }
            String digest = input.readUTF();
            if (!digest.equals(verified(context, media))) {
                updateIndex(context, media, false);
                return null;
            }
            String key = base.getPath() + ":" + base.lastModified() + ":" + base.length() + ":" + digest;
            Snapshot cached = last.get();
            if (cached != null && key.equals(lastKey)) {
                updateIndex(context, media, cached.transcript.getSegmentCount() > 0);
                return cached;
            }
            String model = input.readUTF();
            long coveredMs = input.readLong();
            GeneratedTranscript transcript = new GeneratedTranscript(coveredMs, input.readBoolean());
            int size = input.readInt();
            if (size < 0 || size > MAX_SEGMENTS || coveredMs < 0 || model.isEmpty()) {
                return null;
            }
            Set<String> speakers = new HashSet<>();
            for (int i = 0; i < size; i++) {
                long start = input.readLong();
                long end = input.readLong();
                String words = input.readUTF();
                String speaker = input.readUTF();
                if (invalidTiming(start, end, coveredMs, transcript.complete) || words.trim().isEmpty()) {
                    return null;
                }
                if (!speaker.isEmpty()) {
                    speakers.add(speaker);
                }
                transcript.addSegment(new TranscriptSegment(start, end, words, speaker));
            }
            transcript.setSpeakers(speakers);
            Snapshot result = new Snapshot(digest, model, transcript);
            last = new WeakReference<>(result);
            lastKey = key;
            updateIndex(context, media, size > 0);
            return result;
        } catch (IOException | IllegalArgumentException | SecurityException error) {
            return null;
        }
    }

    public static synchronized void write(Context context, FeedMedia media, String fingerprint, String model,
            List<TranscriptSegment> segments, long coveredMs, boolean complete) throws IOException {
        if (coveredMs < 0 || model == null || model.isEmpty() || segments.size() > MAX_SEGMENTS
                || !verified(context, media).equals(fingerprint)) {
            throw new IOException("Invalid subtitle checkpoint or changed audio");
        }
        AtomicFile file = track(context, media);
        FileOutputStream stream = file.startWrite();
        try {
            DataOutputStream output = new DataOutputStream(new BufferedOutputStream(stream));
            output.writeUTF(VERSION);
            output.writeUTF(fingerprint);
            output.writeUTF(model);
            output.writeLong(coveredMs);
            output.writeBoolean(complete);
            output.writeInt(segments.size());
            long previous = -1;
            for (TranscriptSegment line : segments) {
                long start = line.getStartTime();
                long end = line.getEndTime();
                if (start <= previous || invalidTiming(start, end, coveredMs, complete)
                        || line.getWords() == null || line.getWords().trim().isEmpty()) {
                    throw new IOException("Invalid subtitle timing or text");
                }
                previous = start;
                output.writeLong(start);
                output.writeLong(end);
                output.writeUTF(line.getWords());
                output.writeUTF(line.getSpeaker() == null ? "" : line.getSpeaker());
            }
            if (output.size() > MAX_BYTES) {
                throw new IOException("Subtitle track exceeds size limit");
            }
            output.flush();
            if (!fingerprint.equals(verified(context, media)) || Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Subtitle generation interrupted");
            }
            file.finishWrite(stream);
            last.clear();
        } catch (IOException | RuntimeException error) {
            file.failWrite(stream);
            throw error;
        }
        updateIndex(context, media, !segments.isEmpty());
    }

    public static synchronized void append(Context context, FeedMedia media, String fingerprint, String model,
            List<TranscriptSegment> segments, long coveredMs, boolean complete) throws IOException {
        Snapshot previous = read(context, media);
        List<TranscriptSegment> combined = new ArrayList<>();
        if (previous != null) {
            if (previous.complete || !previous.model.equals(model) || !previous.fingerprint.equals(fingerprint)
                    || previous.coveredMs > coveredMs) {
                throw new IOException("Incompatible subtitle checkpoint");
            }
            for (int i = 0; i < previous.transcript.getSegmentCount(); i++) {
                combined.add(previous.transcript.getSegmentAt(i));
            }
        }
        combined.addAll(segments);
        write(context, media, fingerprint, model, combined, coveredMs, complete);
    }
}
