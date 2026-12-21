package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import android.text.format.Formatter;
import android.widget.ArrayAdapter;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.preference.PreferenceManager;
import androidx.work.WorkInfo;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.localasr.LocalAsrWork;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import de.danoeh.antennapod.ui.transcript.StudySettings;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

final class StudyManager {
    private final Context context;
    private final ArrayAdapter<String> rows;
    private final List<Runnable> actions = new ArrayList<>();
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private final SerialDisposable storageRead = new SerialDisposable();
    private final LiveData<List<WorkInfo>> generation;
    private final LiveData<List<WorkInfo>> translation;
    private final Observer<List<WorkInfo>> observer = ignored -> update();
    private int activeTasks;

    private void update() {
        int count = active(generation.getValue()) + active(translation.getValue());
        if (count < activeTasks) {
            refresh();
        }
        activeTasks = count;
        render();
    }

    private static int active(List<WorkInfo> tasks) {
        int count = 0;
        if (tasks != null) {
            for (WorkInfo info : tasks) {
                if (!info.getState().isFinished()) {
                    count++;
                }
            }
        }
        return count;
    }
    private Storage storage;
    private AlertDialog dialog;

    StudyManager(Context context) {
        this.context = context;
        rows = new ArrayAdapter<>(context, android.R.layout.simple_list_item_1);
        generation = LocalAsrWork.observeQueue(context);
        translation = EpisodeTranslation.observeQueue(context);
    }

    void show(Runnable onDismiss) {
        dialog = new MaterialAlertDialogBuilder(context).setTitle(R.string.study_storage)
                .setAdapter(rows, null).setNegativeButton(R.string.close_label, null).show();
        dialog.getListView().setOnItemClickListener((parent, view, position, id) -> actions.get(position).run());
        dialog.setOnDismissListener(d -> {
            generation.removeObserver(observer);
            translation.removeObserver(observer);
            storageRead.dispose();
            subscriptions.dispose();
            onDismiss.run();
        });
        generation.observeForever(observer);
        translation.observeForever(observer);
        refresh();
    }

    private void refresh() {
        if (storageRead.isDisposed()) {
            return;
        }
        storageRead.set(Single.fromCallable(() -> {
            List<FeedMedia> episodes = new ArrayList<>();
            List<Long> unused = new ArrayList<>();
            for (long id : GeneratedTranscriptStore.storedMediaIds(context)) {
                FeedMedia media = DBReader.getFeedMedia(id);
                if (missing(media)) {
                    unused.add(id);
                } else {
                    episodes.add(media);
                }
            }
            return new Storage(episodes, unused, size(GeneratedTranscriptStore.totalBytes(context)),
                    size(LocalAsrWork.modelBytes(context)), size(EpisodeTranslation.bytes(context)));
        }).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread()).subscribe(result -> {
            storage = result;
            render();
        }, error -> failed()));
    }

    private static boolean missing(FeedMedia media) {
        return media == null || !media.localFileAvailable()
                || (!media.getLocalFileUrl().startsWith("content://") && !media.getLocalFileUrl().startsWith("file://")
                && !media.fileExists());
    }

    private String size(long bytes) {
        return Formatter.formatFileSize(context, bytes);
    }

    private void add(String label, Runnable action) {
        rows.add(label);
        actions.add(action);
    }

    private void render() {
        rows.setNotifyOnChange(false);
        rows.clear();
        actions.clear();
        tasks(generation.getValue(), true);
        tasks(translation.getValue(), false);
        if (storage != null) {
            add(context.getString(R.string.study_tracks_size, storage.tracks, storage.unused.size()), () -> {
                if (storage.unused.isEmpty()) {
                    refresh();
                    return;
                }
                List<Long> unused = storage.unused;
                confirm(R.string.study_clear_unused, () -> {
                    boolean success = true;
                    for (long id : unused) {
                        FeedMedia media = DBReader.getFeedMedia(id);
                        if (missing(media)) {
                            success &= LocalAsrWork.deleteTranscript(context, id);
                            success &= EpisodeTranslation.delete(context, id);
                            StudySettings.forget(context, id);
                        }
                    }
                    return success;
                });
            });
            add(context.getString(R.string.study_translation_size, storage.translations),
                    () -> confirm(R.string.study_clear_translations, () -> EpisodeTranslation.clear(context)));
            add(context.getString(R.string.study_model_size, storage.model), () -> confirm(R.string.study_clear_model,
                    () -> {
                        if (!LocalAsrWork.deleteModel(context)) {
                            return false;
                        }
                        PreferenceManager.getDefaultSharedPreferences(context).edit()
                                .putBoolean("prefStudyAutoGenerate", false).apply();
                        return true;
                    }));
            for (FeedMedia media : storage.episodes) {
                add(context.getString(R.string.study_manage_track, media.getEpisodeTitle()),
                        () -> StudyLibrary.delete(context, media, this::refresh));
            }
        }
        rows.notifyDataSetChanged();
    }

    private void tasks(List<WorkInfo> tasks, boolean asr) {
        if (tasks == null) {
            return;
        }
        for (WorkInfo info : tasks) {
            boolean failed = info.getState() == WorkInfo.State.FAILED;
            long id = asr ? LocalAsrWork.mediaId(info) : EpisodeTranslation.mediaId(info);
            if (id <= 0 || (info.getState().isFinished() && !failed)) {
                continue;
            }
            String title = asr ? LocalAsrWork.episodeTitle(info) : EpisodeTranslation.episodeTitle(info);
            String type = context.getString(asr ? R.string.study_generate : R.string.study_prepare_translation);
            String state;
            if (failed) {
                String reason = info.getOutputData().getString("error");
                int label = asr ? SubtitleGeneration.errorText(reason) : switch (reason == null ? "" : reason) {
                    case "network" -> R.string.study_network_failed;
                    case "storage" -> R.string.study_storage_failed;
                    case "transcript" -> R.string.study_translation_need_subtitles;
                    default -> R.string.study_translation_unavailable;
                };
                state = context.getString(label) + " " + context.getString(R.string.study_queue_failed);
            } else if ("wifi".equals(info.getProgress().getString("stage"))) {
                state = context.getString(R.string.study_model_waiting);
            } else if (info.getState() == WorkInfo.State.RUNNING) {
                int percent = info.getProgress().getInt("percent", 0);
                state = context.getString("model".equals(info.getProgress().getString("stage"))
                        ? R.string.study_downloading_model : R.string.study_queue_running, percent);
            } else {
                state = context.getString(R.string.study_queue_waiting);
            }
            add(context.getString(R.string.study_queue_task, title, type, state), () -> {
                if (failed) {
                    subscriptions.add(Single.fromCallable(() -> DBReader.getFeedMedia(id))
                            .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                            .subscribe(media -> {
                                dialog.dismiss();
                                StudyLibrary.show(context, media, null, () -> { });
                            }, error -> failed()));
                } else {
                    confirm(R.string.study_cancel_task, () -> {
                        if (asr) {
                            LocalAsrWork.cancel(context, id);
                        } else {
                            EpisodeTranslation.cancel(context, id);
                        }
                        return true;
                    });
                }
            });
        }
    }

    private void confirm(int message, Callable<Boolean> action) {
        new MaterialAlertDialogBuilder(context).setMessage(message).setNegativeButton(R.string.cancel_label, null)
                .setPositiveButton(R.string.confirm_label, (d, w) -> subscriptions.add(Single.fromCallable(action)
                        .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread()).subscribe(ok -> {
                            if (!ok) {
                                failed();
                            }
                            refresh();
                        }, error -> failed()))).show();
    }

    private void failed() {
        Toast.makeText(context, R.string.study_manage_failed, Toast.LENGTH_LONG).show();
    }

    private record Storage(List<FeedMedia> episodes, List<Long> unused, String tracks, String model,
                           String translations) { }
}
