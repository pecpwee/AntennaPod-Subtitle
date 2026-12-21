package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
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
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.event.FeedItemEvent;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.net.common.learning.LearningAi;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.ui.preferences.LearningAiDialog;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import de.danoeh.antennapod.ui.transcript.StudySettings;
import de.danoeh.antennapod.ui.transcript.TranscriptUtils;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import okio.ByteString;
import org.greenrobot.eventbus.EventBus;

import java.io.InterruptedIOException;
import java.math.BigDecimal;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public final class EpisodeTranslation {
    static final String TAG = "episode-translation";
    static final String MEDIA = "mediaId";
    static final String WIFI = "wifiOnly";
    static final String WAIT = "waitForGenerated";
    static final String REVISION = "revision";
    static final String VERSION = "version";
    static final String SOURCE = "source";
    private static final String TITLE = "episode-translation-title:";
    private static final String CREATED = "episode-translation-created:";
    private static final String COST = "prefStudyTranslationCost";

    private EpisodeTranslation() {
    }

    public static void show(Context context, FeedMedia episode) {
        show(context, Collections.singletonList(episode));
    }

    public static void show(Context context, List<FeedMedia> media) {
        if (!LearningAi.isConfigured(context)) {
            LearningAiDialog.show(context, () -> show(context, media));
            return;
        }
        AlertDialog loading = new MaterialAlertDialogBuilder(context)
                .setMessage(R.string.study_translation_estimating)
                .setNegativeButton(R.string.cancel_label, null)
                .show();
        Context app = context.getApplicationContext();
        Disposable task = Single.fromCallable(() -> estimate(app, media))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(estimate -> {
                    if (loading.isShowing()) {
                        loading.dismiss();
                        confirm(context, estimate);
                    }
                }, error -> {
                    if (loading.isShowing()) {
                        loading.dismiss();
                        Toast.makeText(context, R.string.study_translation_unavailable, Toast.LENGTH_SHORT).show();
                    }
                });
        loading.setOnDismissListener(dialog -> task.dispose());
    }

    private static Estimate estimate(Context context, List<FeedMedia> episodes) throws InterruptedIOException {
        Set<Long> seen = new HashSet<>();
        List<FeedMedia> eligible = new ArrayList<>();
        int requests = 0;
        int skippedEpisodes = 0;
        int skippedLines = 0;
        for (FeedMedia media : episodes) {
            if (media == null || media.getId() <= 0 || !seen.add(media.getId())) {
                continue;
            }
            if (ready(context, media)) {
                continue;
            }
            Transcript cues = loadComplete(context, media);
            if (cues == null) {
                skippedEpisodes++;
                continue;
            }
            int batches = 0;
            int translated = 0;
            for (int position = 0; position < cues.getSegmentCount();) {
                TranslationBatch batch = TranslationBatch.at(cues, position, cues.getSegmentCount(),
                        Collections.emptySet());
                if (!batch.lines.isEmpty()) {
                    batches++;
                    translated += batch.lines.size();
                }
                position = batch.end;
            }
            if (batches > 0) {
                requests += batches;
                eligible.add(media);
            } else {
                skippedEpisodes++;
            }
            skippedLines += cues.getSegmentCount() - translated;
        }
        return new Estimate(eligible, requests, skippedEpisodes, skippedLines);
    }

    private static void confirm(Context context, Estimate estimate) {
        if (estimate.media().isEmpty()) {
            new MaterialAlertDialogBuilder(context).setMessage(estimate.skippedEpisodes() > 0
                            ? R.string.study_translation_need_subtitles : R.string.study_translation_already_saved)
                    .setPositiveButton(R.string.close_label, null).show();
            return;
        }
        var preferences = PreferenceManager.getDefaultSharedPreferences(context);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (24 * context.getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding / 2, padding, 0);
        TextView summary = new TextView(context);
        summary.setText(context.getString(R.string.study_translation_request_estimate, estimate.media().size(),
                estimate.requests(), estimate.skippedEpisodes(), estimate.skippedLines()));
        content.addView(summary);
        EditText cost = new EditText(context);
        cost.setSingleLine();
        cost.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        cost.setHint(R.string.study_translation_cost_per_request);
        String savedCost = preferences.getString(COST, "");
        cost.setText(savedCost);
        content.addView(cost);
        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.study_translation_download)
                .setView(content)
                .setPositiveButton(R.string.confirm_label, null)
                .setNegativeButton(R.string.cancel_label, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String input = cost.getText().toString().trim();
            if (input.isEmpty()) {
                schedule(context, estimate.media());
                dialog.dismiss();
                return;
            }
            try {
                char decimal = DecimalFormatSymbols.getInstance().getDecimalSeparator();
                BigDecimal price = new BigDecimal(input.replace(decimal, '.'));
                if (price.signum() < 0 || price.scale() < 0 || price.scale() > 6
                        || price.compareTo(BigDecimal.valueOf(1000000)) > 0) {
                    throw new NumberFormatException();
                }
                preferences.edit().putString(COST, input).apply();
                dialog.dismiss();
                BigDecimal maximum = price.multiply(BigDecimal.valueOf(estimate.requests()));
                NumberFormat format = NumberFormat.getNumberInstance();
                format.setMaximumFractionDigits(6);
                new MaterialAlertDialogBuilder(context)
                        .setMessage(context.getString(R.string.study_translation_cost_estimate, format.format(maximum)))
                        .setPositiveButton(R.string.study_translation_download, (d, which) ->
                                schedule(context, estimate.media()))
                        .setNegativeButton(R.string.cancel_label, null).show();
            } catch (NumberFormatException e) {
                cost.setError(context.getString(R.string.study_translation_invalid_cost));
            }
        });
    }

    private static void schedule(Context context, List<FeedMedia> media) {
        var preferences = PreferenceManager.getDefaultSharedPreferences(context);
        boolean wifi = preferences.getBoolean("prefStudyWifiOnly", true);
        boolean charging = preferences.getBoolean("prefStudyCharging", false);
        boolean queued = false;
        for (FeedMedia episode : media) {
            queued |= enqueue(context, episode, wifi, charging, false);
        }
        Toast.makeText(context, queued ? R.string.queued_label : R.string.study_translation_unavailable,
                Toast.LENGTH_SHORT).show();
    }

    public static boolean enqueue(Context context, FeedMedia media, boolean wifiOnly, boolean charging,
            boolean waitForGenerated) {
        String revision = LearningAi.configurationRevision(context);
        if (media == null || media.getId() <= 0 || revision == null || ready(context, media)) {
            return false;
        }
        long id = media.getId();
        String title = media.getEpisodeTitle();
        if (title == null) {
            title = "";
        }
        Data input = new Data.Builder().putLong(MEDIA, id).putBoolean(WIFI, wifiOnly)
                .putBoolean(WAIT, waitForGenerated).putString(REVISION, revision)
                .putString(SOURCE, waitForGenerated ? "" : stamp(context, media, revision))
                .putString(VERSION, LearningAi.offlineVersion(context, id)).build();
        Constraints.Builder constraints = new Constraints.Builder().setRequiresStorageNotLow(true)
                .setRequiresCharging(charging);
        if (wifiOnly && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            NetworkRequest network = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
            constraints.setRequiredNetworkRequest(network, NetworkType.UNMETERED);
        } else {
            constraints.setRequiredNetworkType(wifiOnly ? NetworkType.UNMETERED : NetworkType.CONNECTED);
        }
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(EpisodeTranslationWorker.class)
                .addTag(TAG).addTag(workName(id)).addTag(TITLE + title.substring(0, Math.min(title.length(), 200)))
                .addTag(CREATED + System.currentTimeMillis())
                .setInputData(input).setConstraints(constraints.build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS).build();
        WorkManager.getInstance(context).enqueueUniqueWork(workName(id), ExistingWorkPolicy.KEEP, request);
        PreferenceManager.getDefaultSharedPreferences(context).edit()
                .putBoolean("prefStudyTranslationTask." + id, true).apply();
        return true;
    }

    public static LiveData<List<WorkInfo>> observeQueue(Context context) {
        MediatorLiveData<List<WorkInfo>> queue = new MediatorLiveData<>();
        queue.addSource(WorkManager.getInstance(context).getWorkInfosByTagLiveData(TAG), tasks -> {
            Map<Long, WorkInfo> latest = new LinkedHashMap<>();
            for (WorkInfo task : tasks) {
                long mediaId = mediaId(task);
                WorkInfo previous = latest.get(mediaId);
                if (previous == null || (!task.getState().isFinished() && previous.getState().isFinished())
                        || (task.getState().isFinished() == previous.getState().isFinished()
                        && created(task) > created(previous))) {
                    latest.put(mediaId, task);
                }
            }
            queue.setValue(new ArrayList<>(latest.values()));
        });
        return queue;
    }

    private static long created(WorkInfo info) {
        for (String tag : info.getTags()) {
            if (tag.startsWith(CREATED)) {
                return Long.parseLong(tag.substring(CREATED.length()));
            }
        }
        return 0;
    }

    public static long mediaId(WorkInfo info) {
        for (String tag : info.getTags()) {
            if (tag.startsWith(TAG + ":")) {
                return Long.parseLong(tag.substring(TAG.length() + 1));
            }
        }
        return 0;
    }

    public static String episodeTitle(WorkInfo info) {
        for (String tag : info.getTags()) {
            if (tag.startsWith(TITLE)) {
                return tag.substring(TITLE.length());
            }
        }
        return "";
    }

    public static void cancel(Context context, long mediaId) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(mediaId));
    }

    public static boolean delete(Context context, long mediaId) {
        return delete(context, mediaId, true);
    }

    public static boolean delete(Context context, long mediaId, boolean notify) {
        try {
            LearningAi.deleteOffline(context, mediaId);
            cancel(context, mediaId);
            PreferenceManager.getDefaultSharedPreferences(context).edit()
                    .remove("prefStudyTranslationTask." + mediaId).apply();
            if (notify) {
                FeedMedia media = DBReader.getFeedMedia(mediaId);
                if (media != null && media.getItem() != null) {
                    EventBus.getDefault().post(new FeedItemEvent(Collections.singletonList(media.getItem()), false));
                }
            }
            return true;
        } catch (RuntimeException error) {
            return false;
        }
    }

    public static boolean clear(Context context) {
        try {
            LearningAi.clearOffline(context);
            WorkManager.getInstance(context).cancelAllWorkByTag(TAG);
            EventBus.getDefault().post(new FeedItemEvent(Collections.<FeedItem>emptyList(), false));
            return true;
        } catch (RuntimeException error) {
            return false;
        }
    }

    public static long bytes(Context context) {
        return LearningAi.offlineBytes(context);
    }

    public static boolean hasSaved(Context context, long mediaId) {
        return LearningAi.hasOffline(context, mediaId);
    }

    public static boolean ready(Context context, FeedMedia media) {
        if (media == null || !LearningAi.hasOfflineCompletion(context, media.getId())) {
            return false;
        }
        String revision = LearningAi.configurationRevision(context);
        return revision != null
                && LearningAi.offlineReady(context, media.getId(), stamp(context, media, revision));
    }

    static String stamp(Context context, FeedMedia media, String revision) {
        FeedItem item = media.getItem();
        return ByteString.encodeUtf8(revision + "\n" + StudySettings.source(context, media.getId()) + "\n"
                + media.getLocalFileUrl() + "\n" + media.getDownloadDate() + "\n"
                + GeneratedTranscriptStore.revision(context, media.getId()) + "\n"
                + (item == null ? "" : item.getTranscriptType() + "\n" + item.getTranscriptUrl()
                + "\n" + item.getTranscriptAlternatives())).sha256().hex();
    }

    static boolean wifiConnected(Context context) {
        ConnectivityManager network = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities capabilities = network == null ? null
                : network.getNetworkCapabilities(network.getActiveNetwork());
        return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
    }

    static Transcript loadComplete(Context context, FeedMedia media) throws InterruptedIOException {
        Transcript transcript = TranscriptUtils.loadForStudy(context, media, false);
        if (transcript == null || (TranscriptUtils.isGenerated(transcript)
                && !TranscriptUtils.isGeneratedComplete(transcript))) {
            return null;
        }
        Transcript cues = transcript.getCues();
        return cues.getSegmentCount() == 0 ? null : cues;
    }

    private static String workName(long id) {
        return TAG + ":" + id;
    }

    private record Estimate(List<FeedMedia> media, int requests, int skippedEpisodes, int skippedLines) { }
}
