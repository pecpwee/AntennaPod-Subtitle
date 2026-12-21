package de.danoeh.antennapod.localasr;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Process;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;
import androidx.work.Data;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import de.danoeh.antennapod.localasr.LocalAsrModel.Variant;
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
    static final Semaphore LANE = new Semaphore(1);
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
            Variant variant = LocalAsrWork.modelFor(getInputData().getString(LocalAsrWork.MODEL));
            if (getInputData().getBoolean(LocalAsrWork.MODEL_ONLY, false)) {
                return prepareModel(variant, true, 0) == null || cancelled() ? Result.retry() : Result.success();
            }
            return generate(variant);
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

    private Result generate(Variant variant) throws IOException {
        FeedMedia media = currentAudio();
        Context context = getApplicationContext();
        long epoch = getInputData().getLong(LocalAsrWork.EPOCH, 0);
        if (epoch != GeneratedTranscriptStore.epoch(context, media.getId())) {
            return failure("audio");
        }
        String fingerprint = GeneratedTranscriptStore.verifiedFingerprint(context, media);
        GeneratedTranscriptStore.Snapshot live = GeneratedTranscriptStore.read(context, media);
        String path = media.getLocalFileUrl();
        try (LocalAudioDecoder decoder = path.startsWith("/") ? new LocalAudioDecoder(new File(path))
                : new LocalAudioDecoder(context, Uri.parse(path))) {
            long duration = decoder.durationMs();
            long covered = 0;
            List<Cue> cues = new ArrayList<>();
            boolean force = getInputData().getBoolean(LocalAsrWork.FORCE, false);
            if (!force && live != null && live.complete && live.fingerprint.equals(fingerprint)
                    && live.coveredMs == duration) {
                if (live.transcript.getSegmentCount() == 0) {
                    return failure("empty");
                }
                LocalAsrWork.notifyCompleted(media);
                return Result.success();
            }
            boolean hasOldTrack = live != null || GeneratedTranscriptStore.hasCheckpoint(context, media.getId());
            String draft = force || (hasOldTrack && !compatible(live, fingerprint, duration, variant))
                    ? "replacement" : "";
            GeneratedTranscriptStore.Snapshot previous = draft.isEmpty() ? live
                    : GeneratedTranscriptStore.readCheckpoint(context, media, draft);
            error = "storage";
            boolean resume = compatible(previous, fingerprint, duration, variant);
            GeneratedTranscriptStore.discardOtherDrafts(context, media.getId(), epoch, resume ? draft : "");
            if (resume) {
                covered = previous.coveredMs;
                restore(cues, previous.transcript.getCues());
            }
            if (LocalAsrWork.modelReady(context, variant)) {
                progress("audio", (int) (covered * 100 / duration), covered);
            }
            File weights = prepareModel(variant, getInputData().getBoolean(LocalAsrWork.DOWNLOAD, false), covered);
            if (weights == null || cancelled()) {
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
                    int firstNew = cues.size();
                    transcribe(decoder, engine, cues, covered, end);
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
                    GeneratedTranscriptStore.appendCheckpoint(context, media, epoch, draft, fingerprint,
                            variant.fileName, segments(cues.subList(firstNew, cues.size())), end, end == duration);
                    covered = end;
                    progress("audio", (int) (covered * 100 / duration), covered);
                }
            }
        }
        LocalAsrWork.notifyCompleted(media);
        return Result.success();
    }

    private File prepareModel(Variant variant, boolean download, long covered) throws IOException {
        error = "model";
        Context context = getApplicationContext();
        if (!LocalAsrWork.modelReady(context, variant)) {
            if (download && shouldWaitForWifi(context)) {
                progress("wifi", 0, covered);
                return null;
            }
            progress("model", 0, covered);
        }
        try {
            return model.prepare(context, variant, download, this::cancelled, () -> !shouldWaitForWifi(context),
                    percent -> progress("model", percent, covered));
        } catch (IOException cause) {
            if (download && !LocalAsrWork.modelReady(context, variant)
                    && !cancelled() && shouldWaitForWifi(context)) {
                progress("wifi", 0, covered);
                return null;
            }
            throw cause;
        }
    }

    private static boolean compatible(GeneratedTranscriptStore.Snapshot track, String fingerprint, long duration,
            Variant variant) {
        return track != null && track.fingerprint.equals(fingerprint) && variant.fileName.equals(track.model)
                && (track.complete ? track.coveredMs == duration : track.coveredMs < duration);
    }

    private static boolean shouldWaitForWifi(Context context) {
        if (!PreferenceManager.getDefaultSharedPreferences(context).getBoolean("prefStudyWifiOnly", true)) {
            return false;
        }
        ConnectivityManager network = context.getSystemService(ConnectivityManager.class);
        return network == null || network.getActiveNetwork() == null || network.isActiveNetworkMetered();
    }

    private void transcribe(LocalAudioDecoder decoder, WhisperEngine engine, List<Cue> cues,
                                long start, long end) throws IOException {
        error = "audio";
        long window = Math.max(0, start - PADDING_MS);
        int length = (int) (Math.min(end + PADDING_MS, decoder.durationMs()) - window);
        float[] samples = decoder.read(window, length, this::cancelled);
        if (samples.length == 0 || samples.length < (length - 150) * 16) {
            throw new IOException();
        }
        if (silent(samples)) {
            return;
        }
        error = "engine";
        List<Cue> local = new ArrayList<>();
        for (WhisperEngine.Segment segment : engine.transcribe(samples, this::cancelled)) {
            local.add(new Cue(segment.startMs, segment.endMs, segment.text));
        }
        LocalCueAssembler.appendInPlace(cues, local, window, start, end, decoder.durationMs());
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
