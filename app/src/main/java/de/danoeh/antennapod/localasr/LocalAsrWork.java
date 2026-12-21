package de.danoeh.antennapod.localasr;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import androidx.core.util.Consumer;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.preference.PreferenceManager;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import de.danoeh.antennapod.localasr.LocalAsrModel.Variant;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import okio.ByteString;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public final class LocalAsrWork {
    static final String MEDIA = "mediaId";
    static final String SOURCE = "source";
    static final String DOWNLOAD = "allowModelDownload";
    static final String FORCE = "force";
    static final String EPOCH = "epoch";
    static final String MODEL = "model";
    static final String MODEL_ONLY = "modelOnly";
    private static final String MODEL_PREF = "prefStudyAsrModel";
    private static final String TAG = "local-asr";
    private static final String MEDIA_TAG = TAG + ":";
    private static final String TITLE_TAG = "asr-title:";
    private static final String CREATED_TAG = "asr-created:";
    private static volatile Consumer<FeedMedia> completed;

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

    public static Variant modelFor(String fileName) {
        return Variant.SMALL.fileName.equals(fileName) ? Variant.SMALL : Variant.BASE;
    }

    public static Variant selectedModel(Context context) {
        return modelFor(PreferenceManager.getDefaultSharedPreferences(context).getString(MODEL_PREF, null));
    }

    public static void selectModel(Context context, Variant variant) {
        if (modelReady(context, variant)) {
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .putString(MODEL_PREF, variant.fileName).apply();
        }
    }

    public static boolean modelReady(Context context, Variant variant) {
        return variant.file(context).length() == variant.size;
    }

    private static String modelDownloadName(Variant variant) {
        return "asr-model:" + variant.fileName;
    }

    public static void downloadModel(Context context, Variant variant) {
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(LocalAsrWorker.class)
                .setInputData(new Data.Builder().putString(MODEL, variant.fileName).putBoolean(MODEL_ONLY, true).build())
                .addTag(createdTag())
                .setConstraints(new Constraints.Builder().setRequiresStorageNotLow(true)
                        .setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .build();
        WorkManager.getInstance(context).enqueueUniqueWork(modelDownloadName(variant), ExistingWorkPolicy.KEEP, request);
    }

    public static void cancelModelDownload(Context context, Variant variant) {
        WorkManager.getInstance(context).cancelUniqueWork(modelDownloadName(variant));
    }

    public static LiveData<WorkInfo> observeModelDownload(Context context, Variant variant) {
        return observe(context, modelDownloadName(variant));
    }

    static String source(FeedMedia media) {
        return ByteString.encodeUtf8(media.getLocalFileUrl() + "\n" + media.getDownloadDate()).sha256().hex();
    }

    private static String name(FeedMedia media) {
        return name(media.getId());
    }

    private static String name(long mediaId) {
        return MEDIA_TAG + mediaId;
    }

    public static void start(Context context, FeedMedia media, Variant variant, boolean allowModelDownload) {
        boolean charging = PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean("prefStudyCharging", false);
        start(context, media, variant, allowModelDownload, false, charging);
    }

    public static void start(Context context, FeedMedia media, Variant variant, boolean allowModelDownload,
            boolean force, boolean charging) {
        if (!canGenerate(media)) {
            return;
        }
        Data input = new Data.Builder().putLong(MEDIA, media.getId())
                .putString(SOURCE, source(media)).putBoolean(DOWNLOAD, allowModelDownload).putBoolean(FORCE, force)
                .putString(MODEL, variant.fileName)
                .putLong(EPOCH, GeneratedTranscriptStore.epoch(context, media.getId())).build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(LocalAsrWorker.class)
                .setInputData(input)
                .addTag(TAG)
                .addTag(name(media))
                .addTag(TITLE_TAG + media.getEpisodeTitle())
                .addTag(createdTag())
                .setConstraints(new Constraints.Builder().setRequiresStorageNotLow(true)
                        .setRequiresCharging(charging).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .build();
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putBoolean("prefStudyGenerationTask." + media.getId(), true).apply();
        WorkManager.getInstance(context).enqueueUniqueWork(name(media), ExistingWorkPolicy.KEEP, request);
    }

    public static LiveData<WorkInfo> observe(Context context, FeedMedia media) {
        return observe(context, name(media));
    }

    private static String createdTag() {
        return CREATED_TAG + System.currentTimeMillis() + ":" + SystemClock.elapsedRealtimeNanos();
    }

    private static LiveData<WorkInfo> observe(Context context, String name) {
        MediatorLiveData<WorkInfo> result = new MediatorLiveData<>();
        result.addSource(WorkManager.getInstance(context).getWorkInfosForUniqueWorkLiveData(name), infos -> {
            WorkInfo latest = null;
            for (WorkInfo info : infos) {
                if (prefer(info, latest)) {
                    latest = info;
                }
            }
            result.setValue(latest);
        });
        return result;
    }

    public static void cancel(Context context, FeedMedia media) {
        cancel(context, media.getId());
    }

    public static void cancel(Context context, long mediaId) {
        WorkManager.getInstance(context).cancelUniqueWork(name(mediaId));
    }

    public static LiveData<List<WorkInfo>> observeQueue(Context context) {
        MediatorLiveData<List<WorkInfo>> result = new MediatorLiveData<>();
        result.addSource(WorkManager.getInstance(context).getWorkInfosByTagLiveData(TAG), infos -> {
            Map<Long, WorkInfo> latest = new LinkedHashMap<>();
            for (WorkInfo info : infos) {
                long id = mediaId(info);
                if (id > 0 && prefer(info, latest.get(id))) {
                    latest.put(id, info);
                }
            }
            result.setValue(new ArrayList<>(latest.values()));
        });
        return result;
    }

    private static boolean prefer(WorkInfo candidate, WorkInfo previous) {
        if (previous == null) {
            return true;
        }
        if (candidate.getState().isFinished() != previous.getState().isFinished()) {
            return !candidate.getState().isFinished();
        }
        return tag(candidate, CREATED_TAG).compareTo(tag(previous, CREATED_TAG)) > 0;
    }

    private static String tag(WorkInfo info, String prefix) {
        for (String tag : info.getTags()) {
            if (tag.startsWith(prefix)) {
                return tag.substring(prefix.length());
            }
        }
        return "";
    }

    public static long mediaId(WorkInfo info) {
        try {
            return Long.parseLong(tag(info, MEDIA_TAG));
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    public static String episodeTitle(WorkInfo info) {
        return tag(info, TITLE_TAG);
    }

    public static long modelBytes(Context context) {
        return Variant.BASE.file(context).length() + Variant.SMALL.file(context).length();
    }

    public static boolean deleteModel(Context context) {
        if (!LocalAsrWorker.LANE.tryAcquire()) {
            return false;
        }
        try {
            boolean deleted = true;
            for (Variant variant : Variant.values()) {
                File file = variant.file(context);
                deleted &= !file.exists() || file.delete();
            }
            if (deleted) {
                PreferenceManager.getDefaultSharedPreferences(context).edit().remove(MODEL_PREF).apply();
            }
            return deleted;
        } finally {
            LocalAsrWorker.LANE.release();
        }
    }

    public static boolean deleteTranscript(Context context, long mediaId) {
        cancel(context, mediaId);
        boolean deleted = GeneratedTranscriptStore.delete(context, mediaId);
        if (deleted) {
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .remove("prefStudyGenerationTask." + mediaId).apply();
        }
        return deleted;
    }

    public static void setOnCompleted(Consumer<FeedMedia> callback) {
        completed = callback;
    }

    static void notifyCompleted(FeedMedia media) {
        Consumer<FeedMedia> callback = completed;
        if (callback != null) {
            try {
                callback.accept(media);
            } catch (RuntimeException error) {
                Log.w(TAG, "Subtitle completion listener failed", error);
            }
        }
    }
}
