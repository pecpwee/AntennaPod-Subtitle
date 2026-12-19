package de.danoeh.antennapod.localasr;

import android.content.Context;
import android.net.Uri;
import android.os.Process;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import de.danoeh.antennapod.localasr.LocalCueAssembler.Cue;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public final class LocalAsrWorker extends Worker {
    private static final Semaphore LANE = new Semaphore(1);
    private static final long CORE_MS = 24000;
    private static final long PADDING_MS = 3000;
    private final LocalAsrModel model = new LocalAsrModel();
    private long deadline;
    private String error = "audio";

    public LocalAsrWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }

    @Override
    public void onStopped() {
        model.cancel();
    }

    @NonNull
    @Override
    public Result doWork() {
        if (!LocalAsrWork.supported()) {
            return failure("unsupported");
        }
        if (!LANE.tryAcquire()) {
            return Result.retry();
        }
        int priority = Process.getThreadPriority(Process.myTid());
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            deadline = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(8);
            return generate();
        } catch (IOException | RuntimeException exception) {
            return cancelled() ? Result.retry() : failure(error);
        } catch (LinkageError unavailable) {
            return failure("unsupported");
        } finally {
            LANE.release();
            Process.setThreadPriority(priority);
        }
    }

    private boolean cancelled() {
        return isStopped() || Thread.currentThread().isInterrupted() || SystemClock.elapsedRealtime() >= deadline;
    }

    private static Result failure(String reason) {
        return Result.failure(new Data.Builder().putString("error", reason).build());
    }

    private void progress(String stage, int percent, long coveredMs) {
        setProgressAsync(new Data.Builder().putString("stage", stage).putInt("percent", percent)
                .putLong("coveredMs", coveredMs).build());
    }

    private FeedMedia currentAudio() throws IOException {
        FeedMedia media = DBReader.getFeedMedia(getInputData().getLong(LocalAsrWork.MEDIA, 0));
        if (!LocalAsrWork.canGenerate(media)
                || !LocalAsrWork.source(media).equals(getInputData().getString(LocalAsrWork.SOURCE))) {
            throw new IOException();
        }
        return media;
    }

    private Result generate() throws IOException {
        FeedMedia media = currentAudio();
        Context context = getApplicationContext();
        String fingerprint = GeneratedTranscriptStore.fingerprint(context, media);
        GeneratedTranscriptStore.Snapshot previous = GeneratedTranscriptStore.read(context, media);
        String path = media.getLocalFileUrl();
        try (LocalAudioDecoder decoder = path.startsWith("/") ? new LocalAudioDecoder(new File(path))
                : new LocalAudioDecoder(context, Uri.parse(path))) {
            long duration = decoder.durationMs();
            long covered = 0;
            List<Cue> cues = new ArrayList<>();
            if (previous != null && previous.fingerprint.equals(fingerprint)
                    && LocalAsrModel.NAME.equals(previous.model) && previous.coveredMs <= duration) {
                if (previous.complete && previous.coveredMs == duration) {
                    return previous.transcript.getSegmentCount() > 0 ? Result.success() : failure("empty");
                }
                if (!previous.complete && previous.coveredMs < duration) {
                    covered = previous.coveredMs;
                    restore(cues, previous.transcript.getCues());
                }
            }
            error = "model";
            if (LocalAsrWork.modelReady(context)) {
                progress("audio", (int) (covered * 100 / duration), covered);
            } else {
                progress("model", 0, covered);
            }
            long checkpoint = covered;
            File weights = model.prepare(context, getInputData().getBoolean(LocalAsrWork.DOWNLOAD, false),
                    this::cancelled, percent -> progress("model", percent, checkpoint));
            if (cancelled()) {
                return Result.retry();
            }
            error = "engine";
            progress("audio", (int) (covered * 100 / duration), covered);
            try (WhisperEngine engine = new WhisperEngine(weights)) {
                while (covered < duration) {
                    if (cancelled()) {
                        return Result.retry();
                    }
                    long end = Math.min(covered + CORE_MS, duration);
                    cues = transcribe(decoder, engine, cues, covered, end);
                    if (cancelled()) {
                        return Result.retry();
                    }
                    if (end == duration && cues.isEmpty()) {
                        return failure("empty");
                    }
                    error = "audio";
                    currentAudio();
                    if (end == duration && !fingerprint.equals(GeneratedTranscriptStore.fingerprint(context, media))) {
                        return failure("audio");
                    }
                    if (cancelled()) {
                        return Result.retry();
                    }
                    error = "storage";
                    GeneratedTranscriptStore.write(context, media, fingerprint, LocalAsrModel.NAME, segments(cues),
                            end, end == duration);
                    covered = end;
                    progress("audio", (int) (covered * 100 / duration), covered);
                }
            }
        }
        return Result.success();
    }

    private List<Cue> transcribe(LocalAudioDecoder decoder, WhisperEngine engine, List<Cue> cues,
                                long start, long end) throws IOException {
        error = "audio";
        long window = Math.max(0, start - PADDING_MS);
        int length = (int) (Math.min(end + PADDING_MS, decoder.durationMs()) - window);
        float[] samples = decoder.read(window, length, this::cancelled);
        if (samples.length == 0 || samples.length < (length - 150) * 16) {
            throw new IOException();
        }
        if (silent(samples)) {
            return cues;
        }
        error = "engine";
        List<Cue> local = new ArrayList<>();
        for (WhisperEngine.Segment segment : engine.transcribe(samples, this::cancelled)) {
            local.add(new Cue(segment.startMs, segment.endMs, segment.text));
        }
        return LocalCueAssembler.append(cues, local, window, start, end, decoder.durationMs());
    }

    static boolean silent(float[] samples) {
        for (float sample : samples) {
            if (Math.abs(sample) > 1f / 32768f) {
                return false;
            }
        }
        return true;
    }

    private static void restore(List<Cue> cues, Transcript transcript) {
        for (int i = 0; i < transcript.getSegmentCount(); i++) {
            TranscriptSegment segment = transcript.getSegmentAt(i);
            cues.add(new Cue(segment.getStartTime(), segment.getEndTime(), segment.getWords()));
        }
    }

    private static List<TranscriptSegment> segments(List<Cue> cues) {
        List<TranscriptSegment> result = new ArrayList<>(cues.size());
        for (Cue cue : cues) {
            result.add(new TranscriptSegment(cue.startMs, cue.endMs, cue.text, null));
        }
        return result;
    }
}
