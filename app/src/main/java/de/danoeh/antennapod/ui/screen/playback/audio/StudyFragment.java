package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.preference.PreferenceManager;
import androidx.work.WorkInfo;
import com.google.android.material.button.MaterialButton;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.activity.MainActivity;
import de.danoeh.antennapod.databinding.StudyAudioRowBinding;
import de.danoeh.antennapod.databinding.StudyFragmentBinding;
import de.danoeh.antennapod.event.FeedItemEvent;
import de.danoeh.antennapod.event.FeedListUpdateEvent;
import de.danoeh.antennapod.event.PlayerStatusEvent;
import de.danoeh.antennapod.event.playback.PlaybackPositionEvent;
import de.danoeh.antennapod.localasr.LocalAsrWork;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SortOrder;
import de.danoeh.antennapod.model.playback.MediaType;
import de.danoeh.antennapod.playback.service.PlaybackServiceStarter;
import de.danoeh.antennapod.playback.service.PlaybackStatus;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.ui.appstartintent.MainActivityStarter;
import de.danoeh.antennapod.ui.common.Converter;
import de.danoeh.antennapod.ui.preferences.LearningAiDialog;
import de.danoeh.antennapod.ui.screen.AddFeedFragment;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import de.danoeh.antennapod.ui.transcript.StudySettings;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class StudyFragment extends Fragment {
    private static final String MEDIA = "media";
    private StudyFragmentBinding binding;
    private Disposable loading;
    private final Set<Long> generating = new HashSet<>();
    private final Set<Long> translating = new HashSet<>();
    private long featuredId;

    public static StudyFragment forEpisode(long id) {
        StudyFragment fragment = new StudyFragment();
        Bundle args = new Bundle();
        args.putLong(MEDIA, id);
        fragment.setArguments(args);
        return fragment;
    }

    @NonNull
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle state) {
        binding = StudyFragmentBinding.inflate(inflater, container, false);
        ((MainActivity) requireActivity()).setupToolbarToggle(binding.toolbar, true);
        binding.card.setVisibility(View.GONE);
        binding.heading.setVisibility(View.GONE);
        binding.notebook.setOnClickListener(v -> StudyNotebook.show(requireContext()));
        binding.tasks.setOnClickListener(v -> StudyLibrary.manage(requireContext(), this::refresh));
        binding.aiSettings.setOnClickListener(v -> LearningAiDialog.show(requireContext(), this::refresh, this::refresh));
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle state) {
        LocalAsrWork.observeQueue(requireContext()).observe(getViewLifecycleOwner(), tasks -> update(tasks, generating));
        EpisodeTranslation.observeQueue(requireContext()).observe(getViewLifecycleOwner(),
                tasks -> update(tasks, translating));
    }

    private void update(List<WorkInfo> tasks, Set<Long> active) {
        Set<Long> next = new HashSet<>();
        for (WorkInfo task : tasks) {
            if (!task.getState().isFinished()) {
                next.add(active == generating ? LocalAsrWork.mediaId(task) : EpisodeTranslation.mediaId(task));
            }
        }
        if (!next.equals(active)) {
            active.clear();
            active.addAll(next);
            refresh();
        }
        int count = generating.size() + translating.size();
        binding.tasks.setText(count == 0 ? getString(R.string.study_storage)
                : getString(R.string.study_tasks_active, count));
    }

    @Override
    public void onStart() {
        super.onStart();
        EventBus.getDefault().register(this);
        refresh();
    }

    @Override
    public void onStop() {
        EventBus.getDefault().unregister(this);
        if (loading != null) {
            loading.dispose();
        }
        super.onStop();
    }

    @Override
    public void onDestroyView() {
        if (loading != null) {
            loading.dispose();
        }
        binding = null;
        super.onDestroyView();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onEpisodes(FeedItemEvent event) {
        refresh();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onSubscriptions(FeedListUpdateEvent event) {
        refresh();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onPlayer(PlayerStatusEvent event) {
        if (getArguments() == null && featuredId != PlaybackPreferences.getCurrentlyPlayingFeedMediaId()) {
            refresh();
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onPosition(PlaybackPositionEvent event) {
        if (featuredId > 0 && featuredId == PlaybackPreferences.getCurrentlyPlayingFeedMediaId()) {
            progress(event.getPosition(), event.getDuration());
        }
    }

    private void refresh() {
        if (binding == null || !isAdded()) {
            return;
        }
        if (loading != null) {
            loading.dispose();
        }
        long id = getArguments() == null ? PlaybackPreferences.getCurrentlyPlayingFeedMediaId()
                : getArguments().getLong(MEDIA);
        Context app = requireContext().getApplicationContext();
        loading = Single.fromCallable(() -> episodes(app, id)).subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread()).subscribe(this::render, error -> {
                    empty();
                    binding.detail.setText(R.string.study_manage_failed);
                    binding.start.setText(R.string.retry_label);
                    binding.start.setOnClickListener(v -> refresh());
                });
    }

    private static List<Episode> episodes(Context context, long id) {
        Map<Long, FeedMedia> audio = new LinkedHashMap<>();
        if (id > 0) {
            add(audio, DBReader.getFeedMedia(id));
        }
        for (FeedItem item : DBReader.getEpisodes(0, 4, new FeedItemFilter(FeedItemFilter.IS_IN_HISTORY,
                FeedItemFilter.INCLUDE_ALL_FEED_STATES), SortOrder.COMPLETION_DATE_NEW_OLD)) {
            add(audio, item.getMedia());
        }
        for (FeedItem item : DBReader.getEpisodes(0, 16, new FeedItemFilter(FeedItemFilter.HAS_MEDIA),
                SortOrder.DATE_NEW_OLD)) {
            add(audio, item.getMedia());
        }
        List<Episode> episodes = new ArrayList<>();
        for (FeedMedia media : audio.values()) {
            boolean subtitles = media.hasTranscript() || GeneratedTranscriptStore.has(context, media);
            episodes.add(new Episode(media, subtitles, EpisodeTranslation.ready(context, media)));
        }
        int first = !episodes.isEmpty() && episodes.get(0).media.getId() == id ? 1 : 0;
        episodes.subList(first, episodes.size()).sort((a, b) -> Integer.compare(b.priority(), a.priority()));
        return episodes.subList(0, Math.min(6, episodes.size()));
    }

    private static void add(Map<Long, FeedMedia> audio, FeedMedia media) {
        if (media != null && media.getId() > 0 && media.getMediaType() == MediaType.AUDIO) {
            audio.putIfAbsent(media.getId(), media);
        }
    }

    private void empty() {
        featuredId = 0;
        binding.card.setVisibility(View.VISIBLE);
        binding.eyebrow.setText(R.string.study_today);
        binding.detail.setVisibility(View.VISIBLE);
        binding.title.setText(R.string.study_first_title);
        binding.detail.setText(R.string.study_first_hint);
        binding.start.setText(R.string.add_feed_label);
        binding.start.setIconResource(R.drawable.ic_add);
        binding.start.setOnClickListener(v -> ((MainActivity) requireActivity()).loadChildFragment(new AddFeedFragment()));
        binding.tools.setVisibility(View.GONE);
        binding.progress.setVisibility(View.GONE);
        binding.prepare.setVisibility(View.GONE);
        binding.heading.setVisibility(View.GONE);
        binding.rows.removeAllViews();
    }

    private void render(List<Episode> episodes) {
        if (episodes.isEmpty()) {
            empty();
            return;
        }
        Episode first = episodes.get(0);
        FeedMedia media = first.media;
        featuredId = media.getId();
        binding.card.setVisibility(View.VISIBLE);
        binding.title.setText(media.getEpisodeTitle());
        binding.eyebrow.setText(getString(R.string.study_episode_status, media.getFeedTitle(), getString(status(first))));
        binding.tools.setVisibility(View.VISIBLE);
        binding.tools.setOnClickListener(v -> StudyLibrary.show(requireContext(), media, null, this::refresh));
        progress(media.getPosition(), media.getDuration());
        binding.start.setIconResource(R.drawable.ic_play_24dp);
        binding.start.setText(media.getPosition() > 0 ? R.string.study_continue : R.string.study_start);
        binding.start.setOnClickListener(v -> listen(media, false));
        action(binding.prepare, first);
        binding.rows.removeAllViews();
        binding.heading.setVisibility(episodes.size() > 1 ? View.VISIBLE : View.GONE);
        for (int i = 1; i < episodes.size(); i++) {
            Episode episode = episodes.get(i);
            StudyAudioRowBinding row = StudyAudioRowBinding.inflate(getLayoutInflater(), binding.rows, false);
            row.title.setText(episode.media.getEpisodeTitle());
            row.status.setText(status(episode));
            row.getRoot().setOnClickListener(v -> listen(episode.media, false));
            action(row.action, episode);
            binding.rows.addView(row.getRoot());
        }
    }

    private void progress(int position, int duration) {
        binding.progress.setVisibility(duration > 0 ? View.VISIBLE : View.GONE);
        binding.detail.setVisibility(duration > 0 ? View.VISIBLE : View.GONE);
        if (duration > 0) {
            binding.progress.setMax(duration);
            binding.progress.setProgress(Math.max(0, position));
            binding.detail.setText(getString(R.string.study_progress, Converter.getDurationStringLong(Math.max(0, position)),
                    Converter.getDurationStringLong(duration)));
        }
    }

    private int status(Episode episode) {
        return episode.bilingual ? R.string.study_offline_ready
                : episode.subtitles ? R.string.study_timed : R.string.study_no_captions;
    }

    private void action(MaterialButton button, Episode episode) {
        FeedMedia media = episode.media;
        long id = media.getId();
        button.setVisibility(View.VISIBLE);
        if (generating.contains(id) || translating.contains(id)) {
            button.setText(R.string.study_see_tasks);
            button.setOnClickListener(v -> StudyLibrary.manage(requireContext(), this::refresh));
        } else if (StudyLibrary.requested(PreferenceManager.getDefaultSharedPreferences(requireContext()), media)) {
            button.setText(R.string.study_download_wait);
            button.setOnClickListener(v -> StudyLibrary.show(requireContext(), media, null, this::refresh));
        } else if (episode.bilingual) {
            button.setText(button == binding.prepare ? R.string.study_open_bilingual : R.string.study_bilingual);
            button.setOnClickListener(v -> listen(media, true));
        } else if (episode.subtitles) {
            button.setText(button == binding.prepare ? R.string.study_prepare_translation : R.string.study_translate);
            button.setOnClickListener(v -> EpisodeTranslation.show(requireContext(), media));
        } else if (LocalAsrWork.canGenerate(media) || (LocalAsrWork.supported() && !media.isDownloaded()
                && media.getDownloadUrl() != null)) {
            button.setText(R.string.study_generate);
            button.setOnClickListener(v -> StudyLibrary.generate(requireContext(), Collections.singletonList(media),
                    false, this::refresh));
        } else {
            button.setVisibility(View.GONE);
        }
    }

    private void listen(FeedMedia media, boolean bilingual) {
        if (bilingual) {
            StudySettings.setBilingual(requireContext(), media.getId(), true);
        }
        if (!PlaybackStatus.isCurrentlyPlaying(media)) {
            new PlaybackServiceStarter(requireContext(), media).start();
        }
        new MainActivityStarter(requireContext()).withOpenPlayer().start();
    }

    private record Episode(FeedMedia media, boolean subtitles, boolean bilingual) {
        int priority() {
            return bilingual ? 3 : subtitles ? 2 : media.localFileAvailable() ? 1 : 0;
        }
    }
}
