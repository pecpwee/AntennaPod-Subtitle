package de.danoeh.antennapod.localasr;

import android.content.Context;
import android.os.Build;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import de.danoeh.antennapod.model.feed.FeedMedia;
import okio.ByteString;

import java.util.concurrent.TimeUnit;

public final class LocalAsrWork {
    static final String MEDIA = "mediaId";
    static final String SOURCE = "source";
    static final String DOWNLOAD = "allowModelDownload";

    private LocalAsrWork() {
    }

    public static boolean supported() {
        for (String abi : Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equals(abi) || "x86_64".equals(abi)) {
                return true;
            }
        }
        return false;
    }

    public static boolean canGenerate(FeedMedia media) {
        if (media == null || media.getId() <= 0 || !media.localFileAvailable() || !supported()) {
            return false;
        }
        String path = media.getLocalFileUrl();
        return path.startsWith("/") || path.startsWith("content://") || path.startsWith("file:///");
    }

    public static boolean modelReady(Context context) {
        return LocalAsrModel.file(context).length() == LocalAsrModel.SIZE;
    }

    static String source(FeedMedia media) {
        return ByteString.encodeUtf8(media.getLocalFileUrl() + "\n" + media.getDownloadDate()).sha256().hex();
    }

    private static String name(FeedMedia media) {
        return "local-asr:" + media.getId();
    }

    public static void start(Context context, FeedMedia media, boolean allowModelDownload) {
        if (!canGenerate(media)) {
            return;
        }
        Data input = new Data.Builder().putLong(MEDIA, media.getId())
                .putString(SOURCE, source(media)).putBoolean(DOWNLOAD, allowModelDownload).build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(LocalAsrWorker.class)
                .setInputData(input)
                .setConstraints(new Constraints.Builder().setRequiresStorageNotLow(true).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .build();
        WorkManager.getInstance(context).enqueueUniqueWork(name(media), ExistingWorkPolicy.KEEP, request);
    }

    public static LiveData<WorkInfo> observe(Context context, FeedMedia media) {
        MediatorLiveData<WorkInfo> result = new MediatorLiveData<>();
        result.addSource(WorkManager.getInstance(context).getWorkInfosForUniqueWorkLiveData(name(media)), infos -> {
            for (WorkInfo info : infos) {
                if (!info.getState().isFinished()) {
                    result.setValue(info);
                    return;
                }
            }
            result.setValue(infos.isEmpty() ? null : infos.get(0));
        });
        return result;
    }

    public static void cancel(Context context, FeedMedia media) {
        WorkManager.getInstance(context).cancelUniqueWork(name(media));
    }
}
