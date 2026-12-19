package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import android.net.Uri;
import android.text.TextUtils;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.media3.session.MediaController;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.databinding.StudyPanelBinding;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import de.danoeh.antennapod.net.common.learning.LearningAi;
import de.danoeh.antennapod.playback.service.PlaybackController;
import de.danoeh.antennapod.playback.service.PlaybackServiceStarter;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.ui.common.IntentUtils;
import de.danoeh.antennapod.ui.preferences.LearningAiDialog;
import de.danoeh.antennapod.ui.transcript.TranscriptUtils;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

final class StudyPanel {
    private final StudyPanelBinding binding;
    private final Context context;
    private final LinearLayoutManager layout;
    private final SubtitleGeneration generation;
    private final Runnable clock = this::readClock;
    private FeedMedia media;
    private MediaController controller;
    private Disposable loading;
    private AlertDialog explanation;
    private Transcript cues;
    private StudyLineAdapter adapter;
    private long position;
    private int recent = -1;
    private int anchor = -1;
    private boolean following = true;
    private boolean cover;
    private boolean loadFailed;
    private boolean generated;
    private boolean keepCover;

    StudyPanel(StudyPanelBinding binding) {
        this.binding = binding;
        generation = new SubtitleGeneration(binding, this);
        context = binding.getRoot().getContext();
        layout = new LinearLayoutManager(context);
        binding.lines.setLayoutManager(layout);
        binding.lines.setItemAnimator(null);
        binding.lines.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView list, int state) {
                if (state == RecyclerView.SCROLL_STATE_DRAGGING) {
                    setFollowing(false);
                } else if (state == RecyclerView.SCROLL_STATE_IDLE && !following) {
                    translateVisible();
                }
            }
        });
        binding.cover.setOnClickListener(v -> {
            cover = true;
            keepCover = true;
            cancelWork();
            showPanel();
        });
        binding.showCaptions.setOnClickListener(v -> openCaptions());
        binding.showGenerated.setOnClickListener(v -> {
            if (isCurrent() && generated) {
                keepCover = false;
                cover = false;
                setFollowing(true);
                showPanel();
                followAudio();
            }
        });
        binding.bilingual.setOnClickListener(v -> {
            boolean requested = binding.bilingual.isChecked();
            stopTranslating();
            if (requested) {
                withAi(() -> {
                    binding.bilingual.setChecked(true);
                    translateVisible();
                });
            }
        });
        binding.settings.setOnClickListener(v -> {
            stopTranslating();
            LearningAiDialog.show(context);
        });
        binding.translationError.setOnClickListener(v -> withAi(() -> {
            binding.translationError.setVisibility(View.GONE);
            translateVisible();
        }));
        binding.explain.setOnClickListener(v -> {
            if (!following) {
                setFollowing(true);
                followAudio();
            } else if (recent >= 0) {
                explain(cues.getSegmentAt(recent));
            }
        });
    }

    void bind(FeedMedia next, MediaController player) {
        if (next == null || next.getItem() == null
                || next.getId() != PlaybackPreferences.getCurrentlyPlayingFeedMediaId()) {
            clear();
            return;
        }
        if (media == null || media.getId() != next.getId()
                || media.getDownloadDate() != next.getDownloadDate()
                || !TextUtils.equals(media.getLocalFileUrl(), next.getLocalFileUrl())
                || !TextUtils.equals(media.getItem().getTranscriptUrl(), next.getItem().getTranscriptUrl())
                || !TextUtils.equals(media.getItem().getTranscriptType(), next.getItem().getTranscriptType())) {
            clear();
            media = next;
            position = media.getPosition();
            cover = !media.hasTranscript();
        }
        controller = player;
        showPanel();
    }

    private void showPanel() {
        binding.getRoot().setVisibility(View.VISIBLE);
        boolean hasPublisher = media.hasTranscript() || media.getItem().hasPlainTranscript();
        binding.showCaptions.setVisibility(cover && hasPublisher ? View.VISIBLE : View.GONE);
        binding.showGenerated.setVisibility(cover && generated ? View.VISIBLE : View.GONE);
        binding.lesson.setVisibility(cover ? View.GONE : View.VISIBLE);
        if (!media.hasTranscript() || (loadFailed && (cover || generated))) {
            generation.bind(media, cover);
        } else {
            generation.stop();
        }
        if (cover) {
            if (media.getItem().hasPlainTranscript()) {
                binding.showCaptions.setText(R.string.episode_plain_transcript);
                binding.showCaptions.setIconResource(R.drawable.ic_episode_transcript);
            } else {
                binding.showCaptions.setText(loadFailed ? R.string.study_load_error : R.string.show_transcript);
                binding.showCaptions.setIconResource(loadFailed ? R.drawable.ic_refresh : R.drawable.transcript);
            }
            return;
        }
        if (cues == null && loading == null) {
            load();
        } else if (cues != null) {
            readClock();
            setPosition(position);
        }
    }

    private void openCaptions() {
        if (!isCurrent()) {
            return;
        }
        if (media.getItem().hasPlainTranscript()) {
            String url = media.getItem().getTranscriptUrl();
            if (!TextUtils.isEmpty(url)) {
                Uri uri = Uri.parse(url);
                if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                        && !TextUtils.isEmpty(uri.getHost()) && uri.getUserInfo() == null) {
                    IntentUtils.openInBrowser(context, url);
                }
            }
            return;
        }
        keepCover = false;
        cover = false;
        if (generated) {
            resetCues();
        }
        setFollowing(true);
        showPanel();
        followAudio();
    }

    private void load() {
        FeedMedia episode = media;
        boolean refresh = loadFailed;
        binding.loading.setVisibility(View.VISIBLE);
        binding.explain.setEnabled(false);
        binding.bilingual.setEnabled(false);
        loading = Maybe.fromCallable(() -> TranscriptUtils.loadTranscript(episode, refresh))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::showTranscript, error -> showTranscript(null), () -> showTranscript(null));
    }

    private void showTranscript(Transcript transcript) {
        loading = null;
        binding.loading.setVisibility(View.GONE);
        if (!isCurrent()) {
            clear();
            return;
        }
        loadFailed = transcript == null || transcript.getCues().getSegmentCount() == 0;
        if (loadFailed) {
            cover = true;
            showPanel();
            return;
        }
        generation.stop();
        displayCues(transcript);
    }

    void generated(Transcript transcript) {
        if (!isCurrent() || loading != null) {
            return;
        }
        if (generated && adapter.appendCues(transcript)) {
            cues = transcript;
            setPosition(position);
            return;
        }
        resetCues();
        generated = true;
        cover = keepCover;
        displayCues(transcript);
        showPanel();
    }

    private void displayCues(Transcript transcript) {
        cues = transcript.getCues();
        adapter = new StudyLineAdapter(cues, this, LearningAi::translate);
        binding.lines.setAdapter(adapter);
        binding.bilingual.setEnabled(true);
        readClock();
        setPosition(position);
        followAudio();
    }

    private boolean isCurrent() {
        return media != null && media.getId() == PlaybackPreferences.getCurrentlyPlayingFeedMediaId()
                && binding.getRoot().getVisibility() == View.VISIBLE;
    }

    private void readClock() {
        binding.lines.removeCallbacks(clock);
        if (controller == null || !isCurrent() || cover || controller.getCurrentMediaItem() == null
                || !String.valueOf(media.getId()).equals(controller.getCurrentMediaItem().mediaId)) {
            return;
        }
        setPosition(controller.getCurrentPosition());
        if (controller.isPlaying()) {
            binding.lines.postDelayed(clock, 150);
        }
    }

    void setPosition(long time) {
        if (media == null || time < 0) {
            return;
        }
        position = time;
        if (cover || cues == null || !isCurrent()) {
            return;
        }
        int active = cues.findActiveSegmentIndex(position);
        int latest = active < 0 ? cues.findRecentSegmentIndex(position) : active;
        if (latest != recent) {
            recent = latest;
            binding.explain.setEnabled(!following || recent >= 0);
        }
        adapter.highlight(active);
        int line = active >= 0 ? active : cues.findSegmentIndexBefore(position);
        if (anchor != line) {
            anchor = line;
            followAudio();
        }
    }

    private void setFollowing(boolean enabled) {
        following = enabled;
        binding.explain.setText(enabled ? R.string.study_explain : R.string.transcript_follow_audio_label);
        binding.explain.setEnabled(!enabled || recent >= 0);
    }

    private void followAudio() {
        if (anchor >= 0 && following) {
            layout.scrollToPositionWithOffset(anchor, binding.lines.getHeight() / 6);
            translateVisible();
        }
    }

    private void translateVisible() {
        if (adapter == null || cover || !binding.bilingual.isChecked() || !isCurrent()
                || binding.translationError.getVisibility() == View.VISIBLE) {
            return;
        }
        int index = following ? anchor : layout.findFirstVisibleItemPosition();
        if (index >= 0) {
            adapter.translate(context.getApplicationContext(), index);
        }
    }

    void showTranslationError() {
        binding.translationError.setVisibility(View.VISIBLE);
    }

    private void stopTranslating() {
        binding.bilingual.setChecked(false);
        binding.translationError.setVisibility(View.GONE);
        if (adapter != null) {
            adapter.clearTranslations();
        }
    }

    void playFrom(TranscriptSegment cue) {
        if (isCurrent()) {
            setFollowing(true);
            setPosition(cue.getStartTime());
            followAudio();
            new PlaybackServiceStarter(context, media).withStartPosition(cue.getStartTime()).start();
        }
    }

    private void withAi(Runnable action) {
        if (!isCurrent() || cover) {
            return;
        }
        if (LearningAi.isConfigured(context)) {
            action.run();
        } else {
            FeedMedia episode = media;
            LearningAiDialog.show(context, () -> {
                if (media == episode && isCurrent() && !cover) {
                    action.run();
                }
            });
        }
    }

    void explain(TranscriptSegment cue) {
        if (!isCurrent() || cover) {
            return;
        }
        FeedMedia episode = media;
        PlaybackController.bindToMedia3Service(context, player -> {
            if (episode == media && isCurrent() && player.getCurrentMediaItem() != null
                    && String.valueOf(episode.getId()).equals(player.getCurrentMediaItem().mediaId)) {
                player.pause();
            }
        });
        withAi(() -> showExplanation(cue));
    }

    private void showExplanation(TranscriptSegment cue) {
        if (explanation != null) {
            explanation.dismiss();
        }
        String text = cue.getWords() + "\n\n";
        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.study_explain_line)
                .setMessage(text + context.getString(R.string.study_explaining))
                .setPositiveButton(R.string.close_label, null)
                .setNeutralButton(R.string.retry_label, (d, which) -> withAi(() -> showExplanation(cue)))
                .show();
        explanation = dialog;
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(View.GONE);
        Context app = context.getApplicationContext();
        Disposable request = Single.fromCallable(() -> LearningAi.explain(app, cue.getWords()))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(answer -> dialog.setMessage(text + answer), error -> {
                    dialog.setMessage(text + context.getString(R.string.study_explain_error));
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(View.VISIBLE);
                });
        dialog.setOnDismissListener(d -> {
            request.dispose();
            if (explanation == dialog) {
                explanation = null;
            }
        });
    }

    void refreshDownload() {
        generation.render();
    }

    void stop() {
        controller = null;
        generation.stop();
        if (generated) {
            resetCues();
            cover = true;
        }
        if (binding.getRoot().getVisibility() == View.VISIBLE) {
            cancelWork();
            binding.getRoot().setVisibility(View.GONE);
        }
    }

    private void cancelWork() {
        binding.lines.removeCallbacks(clock);
        if (loading != null) {
            loading.dispose();
            loading = null;
            binding.loading.setVisibility(View.GONE);
        }
        if (explanation != null) {
            explanation.dismiss();
            explanation = null;
        }
        stopTranslating();
    }

    private void resetCues() {
        stopTranslating();
        binding.lines.setAdapter(null);
        cues = null;
        adapter = null;
        generated = false;
        recent = -1;
        anchor = -1;
        setFollowing(true);
    }

    void clear() {
        if (media != null) {
            stop();
            resetCues();
            media = null;
            loadFailed = false;
            keepCover = false;
        }
    }
}
