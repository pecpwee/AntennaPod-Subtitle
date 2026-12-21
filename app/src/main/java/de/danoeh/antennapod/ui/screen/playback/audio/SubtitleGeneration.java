package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.Observer;
import androidx.work.WorkInfo;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.actionbutton.DownloadActionButton;
import de.danoeh.antennapod.databinding.StudyPanelBinding;
import de.danoeh.antennapod.localasr.LocalAsrModel.Variant;
import de.danoeh.antennapod.localasr.LocalAsrWork;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.net.download.serviceinterface.DownloadServiceInterface;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.ui.common.Converter;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

final class SubtitleGeneration {
    private final Context context;
    private final StudyPanelBinding binding;
    private final StudyPanel panel;
    private final Observer<WorkInfo> observer = this::workChanged;
    private FeedMedia media;
    private LiveData<WorkInfo> work;
    private WorkInfo info;
    private Disposable reading;
    private GeneratedTranscriptStore.Snapshot snapshot;
    private AlertDialog consent;
    private boolean cover;

    SubtitleGeneration(StudyPanelBinding binding, StudyPanel panel) {
        this.binding = binding;
        this.panel = panel;
        context = binding.getRoot().getContext();
    }

    void bind(FeedMedia episode, boolean showCover) {
        cover = showCover;
        if (media != episode) {
            stop();
            media = episode;
            if (LocalAsrWork.canGenerate(media)) {
                work = LocalAsrWork.observe(context, media);
                work.observeForever(observer);
                if (reading == null) {
                    readCheckpoint();
                }
            }
        }
        render();
    }

    private void workChanged(WorkInfo next) {
        info = next;
        if (next != null && (next.getState().isFinished()
                || next.getProgress().getLong("coveredMs", 0) > (snapshot == null ? 0 : snapshot.coveredMs))) {
            readCheckpoint();
        }
        render();
    }

    private boolean current() {
        return media != null && media.getId() == PlaybackPreferences.getCurrentlyPlayingFeedMediaId();
    }

    private void readCheckpoint() {
        if (reading != null) {
            reading.dispose();
        }
        FeedMedia episode = media;
        reading = Maybe.fromCallable(() -> GeneratedTranscriptStore.read(context, episode))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (current() && media == episode) {
                        snapshot = result;
                        if (result.transcript.getSegmentCount() > 0) {
                            panel.generated(result.transcript);
                        }
                        render();
                    }
                }, error -> show(context.getString(R.string.study_generate_failed), R.string.retry_label));
    }

    void render() {
        if (!current()) {
            return;
        }
        if (!LocalAsrWork.supported()) {
            show(context.getString(R.string.study_unsupported), 0);
        } else if (!LocalAsrWork.canGenerate(media)) {
            showDownload();
        } else if (info != null && !info.getState().isFinished()) {
            int percent = info.getProgress().getInt("percent", 0);
            if ("wifi".equals(info.getProgress().getString("stage"))) {
                show(context.getString(R.string.study_model_waiting), R.string.cancel_label);
                return;
            }
            int title = "model".equals(info.getProgress().getString("stage"))
                    ? R.string.study_downloading_model : R.string.study_generating;
            show(info.getState() == WorkInfo.State.RUNNING ? context.getString(title, percent)
                    : context.getString(R.string.queued_label), R.string.cancel_label);
        } else if (info != null && info.getState() == WorkInfo.State.FAILED
                && (snapshot == null || !snapshot.complete)) {
            show(context.getString(errorText(info.getOutputData().getString("error"))), R.string.retry_label);
        } else if (snapshot != null && snapshot.complete && snapshot.transcript.getSegmentCount() > 0) {
            binding.generationPanel.setVisibility(cover ? View.GONE : View.VISIBLE);
            if (!cover) {
                show(context.getString(R.string.study_generated), 0);
            }
        } else if (snapshot != null && snapshot.coveredMs > 0) {
            String time = Converter.getDurationStringLong((int) snapshot.coveredMs);
            show(context.getString(R.string.study_partial, time), R.string.study_resume);
        } else {
            show(context.getString(R.string.study_generate_hint), R.string.study_generate);
        }
    }

    private void showDownload() {
        DownloadServiceInterface downloads = DownloadServiceInterface.get();
        if (media.isDownloaded() || TextUtils.isEmpty(media.getDownloadUrl())) {
            show(context.getString(R.string.study_audio_failed), 0);
        } else if (downloads != null && downloads.isDownloadingEpisode(media.getDownloadUrl())) {
            int percent = downloads.getProgress(media.getDownloadUrl());
            show(percent < 0 ? context.getString(R.string.download_pending)
                    : context.getString(R.string.study_downloading_episode, percent), 0);
        } else {
            show(null, R.string.study_download_episode);
        }
    }

    static int errorText(String reason) {
        if ("model".equals(reason)) {
            return R.string.study_model_failed;
        } else if ("audio".equals(reason)) {
            return R.string.study_audio_failed;
        } else if ("storage".equals(reason)) {
            return R.string.study_storage_failed;
        } else if ("empty".equals(reason)) {
            return R.string.study_no_speech;
        } else if ("unsupported".equals(reason)) {
            return R.string.study_unsupported;
        }
        return R.string.study_generate_failed;
    }

    private void show(String message, int action) {
        binding.generationPanel.setVisibility(View.VISIBLE);
        binding.generationStatus.setVisibility(message == null ? View.GONE : View.VISIBLE);
        binding.generationStatus.setText(message);
        binding.generationAction.setVisibility(action == 0 ? View.GONE : View.VISIBLE);
        if (action != 0) {
            binding.generationAction.setText(action);
            binding.generationAction.setOnClickListener(v -> run(action));
        }
    }

    private void run(int action) {
        if (!current()) {
            return;
        }
        if (action == R.string.study_download_episode) {
            new DownloadActionButton(media.getItem()).onClick(context);
        } else if (action == R.string.cancel_label) {
            LocalAsrWork.cancel(context, media);
        } else if (consent == null) {
            Variant variant = LocalAsrWork.selectedModel(context);
            if (LocalAsrWork.modelReady(context, variant)) {
                LocalAsrWork.start(context, media, variant, false);
                return;
            }
            FeedMedia target = media;
            consent = new MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.study_download_model)
                    .setMessage(variant.downloadNotice(context))
                    .setNegativeButton(R.string.cancel_label, null)
                    .setPositiveButton(R.string.download_label, (dialog, which) -> {
                        if (current() && target == media) {
                            LocalAsrWork.start(context, target, variant, true);
                        }
                    })
                    .show();
            consent.setOnDismissListener(dialog -> {
                if (consent == dialog) {
                    consent = null;
                }
            });
        }
    }

    void stop() {
        if (work != null) {
            work.removeObserver(observer);
            work = null;
        }
        if (reading != null) {
            reading.dispose();
            reading = null;
        }
        if (consent != null) {
            consent.dismiss();
            consent = null;
        }
        media = null;
        info = null;
        snapshot = null;
        binding.generationPanel.setVisibility(View.GONE);
    }
}
