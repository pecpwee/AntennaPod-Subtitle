package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import android.database.sqlite.SQLiteException;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.work.Data;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import de.danoeh.antennapod.event.FeedItemEvent;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.net.common.learning.LearningAi;
import de.danoeh.antennapod.storage.database.DBReader;
import org.greenrobot.eventbus.EventBus;

import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class EpisodeTranslationWorker extends Worker {
    private final Context context;
    private final long mediaId;
    private final String revision;
    private final String version;
    private final boolean wifiOnly;
    private long deadline;

    public EpisodeTranslationWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
        this.context = context.getApplicationContext();
        Data data = getInputData();
        mediaId = data.getLong(EpisodeTranslation.MEDIA, 0);
        revision = data.getString(EpisodeTranslation.REVISION);
        version = data.getString(EpisodeTranslation.VERSION);
        wifiOnly = data.getBoolean(EpisodeTranslation.WIFI, true);
    }

    @NonNull
    @Override
    public Result doWork() {
        if (revision == null || version == null || !configured()) {
            return failure("configuration");
        }
        deadline = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(8);
        if (!canContinue()) {
            return Result.retry();
        }
        try {
            return translate();
        } catch (SQLiteException | IllegalStateException error) {
            return failure("storage");
        } catch (IOException error) {
            if (!configured()) {
                return failure("configuration");
            }
            return !canContinue() || getRunAttemptCount() < 2 ? Result.retry() : failure("network");
        }
    }

    private Result translate() throws IOException {
        FeedMedia media = DBReader.getFeedMedia(mediaId);
        if (media == null) {
            return failure("transcript");
        }
        String stamp = EpisodeTranslation.stamp(context, media, revision);
        String enqueuedSource = getInputData().getString(EpisodeTranslation.SOURCE);
        if (enqueuedSource != null && !enqueuedSource.isEmpty() && !enqueuedSource.equals(stamp)) {
            return failure("transcript");
        }
        Transcript cues = EpisodeTranslation.loadComplete(context, media);
        if (cues == null) {
            return getInputData().getBoolean(EpisodeTranslation.WAIT, false) && generationPending()
                    ? Result.retry() : failure("transcript");
        }
        int total = cues.getSegmentCount();
        int saved = 0;
        int progress = -1;
        for (int index = 0; index < total;) {
            if (!canContinue()) {
                return Result.retry();
            }
            if (!sameSource(stamp)) {
                return failure("transcript");
            }
            TranslationBatch batch = TranslationBatch.at(cues, index, total, Collections.emptySet());
            if (!batch.lines.isEmpty()) {
                LearningAi.translateEpisode(context, mediaId, batch.scopes, batch.lines,
                        revision, version, this::canContinue);
                saved += batch.lines.size();
            }
            index = batch.end;
            int percent = (int) (index * 100L / total);
            if (percent > progress) {
                setProgressAsync(progress(percent, saved, total).build());
                progress = percent;
            }
        }
        if (saved == 0 || !sameSource(stamp)) {
            return failure("transcript");
        }
        if (!canContinue()) {
            return Result.retry();
        }
        LearningAi.markOfflineReady(context, mediaId, stamp, revision, version);
        if (media.getItem() != null) {
            EventBus.getDefault().post(new FeedItemEvent(Collections.singletonList(media.getItem()), false));
        }
        return Result.success(progress(100, saved, total).build());
    }

    private boolean sameSource(String stamp) {
        FeedMedia current = DBReader.getFeedMedia(mediaId);
        return current != null && stamp.equals(EpisodeTranslation.stamp(context, current, revision));
    }

    private boolean configured() {
        return revision.equals(LearningAi.configurationRevision(context))
                && version.equals(LearningAi.offlineVersion(context, mediaId));
    }

    private boolean canContinue() {
        return !isStopped() && !Thread.currentThread().isInterrupted() && SystemClock.elapsedRealtime() < deadline
                && (!wifiOnly || EpisodeTranslation.wifiConnected(context));
    }

    private boolean generationPending() throws IOException {
        try {
            for (WorkInfo item : WorkManager.getInstance(context).getWorkInfosForUniqueWork("local-asr:" + mediaId)
                    .get(5, TimeUnit.SECONDS)) {
                if (!item.getState().isFinished()) {
                    return true;
                }
            }
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException(e);
        }
    }

    private static Data.Builder progress(int percent, int done, int total) {
        return new Data.Builder().putInt("percent", percent).putInt("done", done).putInt("total", total);
    }

    private static Result failure(String reason) {
        return Result.failure(new Data.Builder().putString("error", reason).build());
    }
}
