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
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import de.danoeh.antennapod.ui.transcript.TranscriptUtils;
import de.danoeh.antennapod.ui.transcript.StudySettings;
import de.danoeh.antennapod.ui.common.Converter;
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
    private final StudyPractice practice;
    private int source;
    private long offset;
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
        practice = new StudyPractice(binding);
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
            if (!isCurrent()) {
                return;
            }
            boolean requested = binding.bilingual.isChecked();
            StudySettings.setBilingual(context, media.getId(), false);
            stopTranslating();
            if (requested) {
                withAi(() -> {
                    StudySettings.setBilingual(context, media.getId(), true);
                    binding.bilingual.setChecked(true);
                    translateVisible();
                });
            }
        });
        binding.practice.setOnClickListener(v -> {
            if (isCurrent() && cues != null) {
                int index = selectedLine();
                if (index >= 0) {
                    practice.show(index);
                }
            }
        });
        binding.save.setOnClickListener(v -> saveSentence(selectedLine()));
        binding.settings.setOnClickListener(v -> {
            if (isCurrent()) {
                FeedMedia episode = media;
                int index = selectedLine();
                Runnable save = index < 0 ? null : () -> {
                    if (episode == media) {
                        saveSentence(index);
                    }
                };
                StudyLibrary.show(context, episode, save, () -> refresh(episode));
            }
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

    private void saveSentence(int index) {
        if (isCurrent() && adapter != null && index >= 0 && index < adapter.getItemCount()) {
            StudyNotebook.save(context, media, cues.getSegmentAt(index), offset, adapter.translationAt(index), null);
        }
    }

    private int selectedLine() {
        if (cues == null) {
            return -1;
        }
        if (following && StudySettings.beyondCoverage(cues, position - offset)) {
            return -1;
        }
        int visible = layout.findFirstVisibleItemPosition();
        return !following && visible >= 0 ? visible : recent >= 0 ? recent : anchor;
    }

    private void refresh(FeedMedia episode) {
        if (isCurrent() && media == episode) {
            MediaController player = controller;
            long time = position;
            clear();
            bind(episode, player);
            setPosition(time);
        }
    }

    void bind(FeedMedia next, MediaController player) {
        if (next == null || next.getItem() == null
                || next.getId() != PlaybackPreferences.getCurrentlyPlayingFeedMediaId()) {
            clear();
            return;
        }
        int selected = StudySettings.source(context, next.getId());
        long delay = StudySettings.offset(context, next.getId());
        if (media == null || media.getId() != next.getId() || selected != source || delay != offset
                || (generated && !GeneratedTranscriptStore.has(context, next))
                || !media.getItem().getTranscriptAlternatives().equals(next.getItem().getTranscriptAlternatives())
                || media.getDownloadDate() != next.getDownloadDate()
                || !TextUtils.equals(media.getLocalFileUrl(), next.getLocalFileUrl())
                || !TextUtils.equals(media.getItem().getTranscriptUrl(), next.getItem().getTranscriptUrl())
                || !TextUtils.equals(media.getItem().getTranscriptType(), next.getItem().getTranscriptType())) {
            clear();
            media = next;
            position = media.getPosition();
            source = selected;
            offset = delay;
            cover = source == StudySettings.GENERATED || !media.hasTranscript();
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
        if (!media.hasTranscript() || source == StudySettings.GENERATED
                || (source == StudySettings.AUTO && loadFailed && (cover || generated))) {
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
            prepareStudy();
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
        if (source == StudySettings.GENERATED) {
            source = StudySettings.PUBLISHER;
            StudySettings.select(context, media.getId(), source);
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
        binding.practice.setEnabled(false);
        binding.save.setEnabled(false);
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
            practice.bind(media, controller, cues, offset);
            setPosition(position);
            translateVisible();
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
        adapter = new StudyLineAdapter(cues, this, media.getId());
        adapter.setOffset(offset);
        binding.lines.setAdapter(adapter);
        prepareStudy();
        readClock();
        setPosition(position);
        followAudio();
    }

    private void prepareStudy() {
        practice.bind(media, controller, cues, offset);
        binding.practice.setEnabled(true);
        binding.bilingual.setEnabled(true);
        if (binding.bilingual.isChecked() && !StudySettings.bilingual(context, media.getId())) {
            stopTranslating();
        }
        if (!cover && !binding.bilingual.isChecked() && StudySettings.bilingual(context, media.getId())) {
            binding.bilingual.setChecked(true);
            translateVisible();
        }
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
        practice.position(position);
        long adjusted = position - offset;
        boolean waiting = StudySettings.beyondCoverage(cues, adjusted);
        binding.practice.setEnabled(!waiting || !following);
        if (waiting && binding.coverage.getVisibility() != View.VISIBLE) {
            binding.coverage.setVisibility(View.VISIBLE);
        } else if (!waiting) {
            binding.coverage.setVisibility(View.GONE);
        }
        if (waiting) {
            String timecode = Converter.getDurationStringLong((int) TranscriptUtils.generatedCoverageMs(cues));
            String hint = context.getString(R.string.study_coverage, timecode);
            if (!TextUtils.equals(binding.coverage.getText(), hint)) {
                binding.coverage.setText(hint);
            }
        }
        int active = waiting ? -1 : cues.findActiveSegmentIndex(adjusted);
        int latest = active < 0 ? StudySettings.recent(cues, adjusted) : active;
        if (latest != recent) {
            recent = latest;
            binding.explain.setEnabled(!following || recent >= 0);
        }
        adapter.highlight(active);
        int line = active >= 0 ? active : cues.findSegmentIndexBefore(adjusted);
        if (anchor != line) {
            anchor = line;
            followAudio();
        }
        binding.save.setEnabled(selectedLine() >= 0);
    }

    private void setFollowing(boolean enabled) {
        following = enabled;
        binding.save.setEnabled(selectedLine() >= 0);
        binding.explain.setText(enabled ? R.string.study_explain : R.string.transcript_follow_audio_label);
        binding.explain.setEnabled(!enabled || recent >= 0);
        binding.practice.setEnabled(cues != null && (!enabled || !StudySettings.beyondCoverage(cues, position - offset)));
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
            practice.stop();
            practice.bind(media, controller, cues, offset);
            long start = Math.max(0, cue.getStartTime() + offset);
            setPosition(start);
            followAudio();
            new PlaybackServiceStarter(context, media).withStartPosition(start).start();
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
        practice.stop();
        practice.bind(media, controller, cues, offset);
        FeedMedia episode = media;
        PlaybackController.bindToMedia3Service(context, player -> {
            if (episode == media && isCurrent() && player.getCurrentMediaItem() != null
                    && String.valueOf(episode.getId()).equals(player.getCurrentMediaItem().mediaId)) {
                player.pause();
            }
        });
        withAi(() -> showExplanation(cue));
    }

    private static int indexOf(Transcript lines, TranscriptSegment cue) {
        for (int i = lines.findSegmentIndexBefore(cue.getStartTime()); i >= 0; i--) {
            if (lines.getSegmentAt(i) == cue) {
                return i;
            }
            if (lines.getSegmentAt(i).getStartTime() < cue.getStartTime()) {
                break;
            }
        }
        return -1;
    }

    private void showExplanation(TranscriptSegment cue) {
        if (explanation != null) {
            explanation.dismiss();
        }
        String text = cue.getWords() + "\n\n";
        FeedMedia episode = media;
        Transcript lines = cues;
        int index = indexOf(lines, cue);
        if (index < 0) {
            return;
        }
        String translation = adapter.translationAt(index);
        String[] savedAnswer = {null};
        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.study_explain_line)
                .setMessage(text + context.getString(R.string.study_explaining))
                .setPositiveButton(R.string.close_label, null)
                .setNegativeButton(R.string.study_notebook_save, (d, which) -> {
                    if (isCurrent() && media == episode) {
                        StudyNotebook.save(context, episode, cue, offset, translation, savedAnswer[0]);
                    }
                })
                .setNeutralButton(R.string.retry_label, (d, which) -> withAi(() -> showExplanation(cue)))
                .show();
        explanation = dialog;
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setVisibility(View.GONE);
        Context app = context.getApplicationContext();
        Disposable request = Single.fromCallable(() -> StudySettings.explain(app, episode.getId(), lines, index))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(answer -> {
                    savedAnswer[0] = answer;
                    dialog.setMessage(text + answer);
                }, error -> {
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
        practice.stop();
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
        practice.stop();
        binding.coverage.setVisibility(View.GONE);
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
