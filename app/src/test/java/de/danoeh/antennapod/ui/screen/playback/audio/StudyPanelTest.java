package de.danoeh.antennapod.ui.screen.playback.audio;

import android.app.Dialog;
import android.content.Context;
import android.net.Uri;
import android.view.View;
import androidx.appcompat.app.AppCompatActivity;
import androidx.preference.PreferenceManager;
import androidx.work.Configuration;
import androidx.work.WorkManager;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.databinding.CoverFragmentBinding;
import de.danoeh.antennapod.databinding.StudyLineBinding;
import de.danoeh.antennapod.databinding.StudyPanelBinding;
import de.danoeh.antennapod.event.StudyMediaEvent;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import de.danoeh.antennapod.ui.transcript.StudySettings;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowBuild;
import org.robolectric.shadows.ShadowDialog;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class StudyPanelTest {
    private ActivityController<AppCompatActivity> activity;
    private StudyPanel panel;
    private StudyPanelBinding binding;
    private final TestScheduler scheduler = new TestScheduler();

    @Before
    public void setUp() {
        ShadowBuild.setSupportedAbis(new String[]{"arm64-v8a"});
        activity = Robolectric.buildActivity(AppCompatActivity.class);
        activity.get().setTheme(R.style.Theme_AntennaPod_Light_NoTitle);
        activity.setup();
        PlaybackPreferences.init(activity.get());
        binding = CoverFragmentBinding.inflate(activity.get().getLayoutInflater()).studyPanel;
        panel = new StudyPanel(binding);
        RxJavaPlugins.setIoSchedulerHandler(s -> scheduler);
        RxAndroidPlugins.setMainThreadSchedulerHandler(s -> scheduler);
    }

    @After
    public void tearDown() {
        panel.clear();
        RxAndroidPlugins.setMainThreadSchedulerHandler(null);
        RxJavaPlugins.setIoSchedulerHandler(null);
        PlaybackPreferences.writeNoMediaPlaying();
        activity.pause().stop().destroy();
    }

    @Test
    public void publisherLinesFollowRawPositionWithNoFutureOrStaleHighlight() {
        panel.bind(episode(1, "text/vtt"), null);
        scheduler.triggerActions();
        StudyLineAdapter adapter = (StudyLineAdapter) binding.lines.getAdapter();
        assertEquals(2, adapter.getItemCount());
        assertEquals(View.GONE, binding.generationPanel.getVisibility());
        assertFalse(binding.bilingual.isChecked());
        assertFalse(binding.explain.isEnabled());
        StudyLineAdapter.Holder holder = adapter.onCreateViewHolder(binding.lines, 0);
        panel.setPosition(1000);
        adapter.onBindViewHolder(holder, 0);
        assertTrue(holder.itemView.isActivated());
        assertTrue(binding.explain.isEnabled());
        panel.setPosition(2000);
        adapter.onBindViewHolder(holder, 0);
        assertFalse(holder.itemView.isActivated());
        assertTrue(binding.explain.isEnabled());
        panel.setPosition(3500);
        adapter.onBindViewHolder(holder, 1);
        assertTrue(holder.itemView.isActivated());
        panel.setPosition(9500);
        assertFalse(binding.explain.isEnabled());
        panel.setPosition(10);
        adapter.onBindViewHolder(holder, 0);
        assertFalse(holder.itemView.isActivated());
        binding.cover.performClick();
        assertEquals(View.GONE, binding.lesson.getVisibility());
        binding.showCaptions.performClick();
        assertEquals(View.VISIBLE, binding.lesson.getVisibility());
    }

    @Test
    public void offsetRebindsSameEpisodeAndChangesHighlightTiming() {
        FeedMedia local = episode(1, "text/vtt");
        panel.bind(local, null);
        scheduler.triggerActions();
        panel.setPosition(1200);
        assertTrue(binding.explain.isEnabled());
        StudySettings.setOffset(activity.get(), local.getId(), 800);
        panel.bind(local, null);
        scheduler.triggerActions();
        panel.setPosition(1200);
        assertFalse(binding.explain.isEnabled());
        panel.setPosition(1800);
        assertTrue(binding.explain.isEnabled());
    }

    @Test
    public void explicitGeneratedTrackAndPublisherAreBothReachable() throws IOException {
        FeedMedia local = downloaded(8, "text/vtt");
        String hash = GeneratedTranscriptStore.fingerprint(activity.get(), local);
        GeneratedTranscriptStore.write(activity.get(), local, hash, "base",
                Collections.singletonList(new TranscriptSegment(0, 1000, "Local", null)), 1200, true);
        StudySettings.select(activity.get(), 8, StudySettings.GENERATED);
        panel.bind(local, null);
        scheduler.triggerActions();
        assertEquals(1, binding.lines.getAdapter().getItemCount());
        binding.cover.performClick();
        binding.showCaptions.performClick();
        scheduler.triggerActions();
        assertEquals(2, binding.lines.getAdapter().getItemCount());
        assertEquals(StudySettings.PUBLISHER, StudySettings.source(activity.get(), 8));
    }

    @Test
    public void switchingToPlainOrMissingTranscriptDisposesPendingLoad() {
        panel.bind(episode(1, "text/vtt"), null);
        assertEquals(View.VISIBLE, binding.loading.getVisibility());
        panel.bind(episode(2, "text/plain"), null);
        scheduler.triggerActions();
        assertNull(binding.lines.getAdapter());
        assertEquals(View.GONE, binding.lesson.getVisibility());
        assertEquals(View.VISIBLE, binding.showCaptions.getVisibility());
        assertEquals(activity.get().getString(R.string.episode_plain_transcript), binding.showCaptions.getText());
        panel.bind(episode(3, null), null);
        assertEquals(View.VISIBLE, binding.getRoot().getVisibility());
        assertEquals(View.GONE, binding.showCaptions.getVisibility());
        assertEquals(View.VISIBLE, binding.generationPanel.getVisibility());
        assertEquals(activity.get().getString(R.string.study_download_episode), binding.generationAction.getText());
    }

    @Test
    public void modelDownloadRequiresConfirmationAndSwitchingEpisodeDismissesIt() throws IOException {
        FeedMedia local = downloaded(1, null);
        panel.bind(local, null);
        scheduler.triggerActions();
        assertEquals(activity.get().getString(R.string.study_generate), binding.generationAction.getText());
        binding.generationAction.performClick();
        Dialog dialog = ShadowDialog.getLatestDialog();
        assertTrue(dialog.isShowing());
        panel.bind(episode(2, null), null);
        assertFalse(dialog.isShowing());
        assertEquals(activity.get().getString(R.string.study_download_episode), binding.generationAction.getText());
    }

    @Test
    public void generatedPartialOpensWithResumeAndRetainsPublisherLink() throws IOException {
        FeedMedia local = downloaded(2, "text/plain");
        String hash = GeneratedTranscriptStore.fingerprint(activity.get(), local);
        GeneratedTranscriptStore.write(activity.get(), local, hash, "base",
                Collections.singletonList(new TranscriptSegment(0, 1000, "One", null)), 1200, false);
        panel.bind(local, null);
        scheduler.triggerActions();
        assertEquals(View.VISIBLE, binding.lesson.getVisibility());
        assertEquals(activity.get().getString(R.string.study_resume), binding.generationAction.getText());
        assertEquals(1, binding.lines.getAdapter().getItemCount());
        assertNull(local.getTranscript());
        panel.setPosition(1200);
        assertFalse(binding.explain.isEnabled());
        assertEquals(View.VISIBLE, binding.coverage.getVisibility());
        panel.setPosition(300);
        assertEquals(View.GONE, binding.coverage.getVisibility());
        assertTrue(binding.explain.isEnabled());
        binding.cover.performClick();
        assertEquals(View.VISIBLE, binding.showCaptions.getVisibility());
        assertEquals(View.VISIBLE, binding.showGenerated.getVisibility());
        binding.showGenerated.performClick();
        assertEquals(View.VISIBLE, binding.lesson.getVisibility());
        panel.stop();
        GeneratedTranscriptStore.append(activity.get(), local, hash, "base",
                Collections.singletonList(new TranscriptSegment(1300, 2000, "Two", null)), 2000, true);
        panel.bind(local, null);
        scheduler.triggerActions();
        assertEquals(2, binding.lines.getAdapter().getItemCount());
        assertEquals(View.GONE, binding.generationAction.getVisibility());
        assertEquals(activity.get().getString(R.string.study_generated), binding.generationStatus.getText());
        assertNull(local.getTranscript());
    }

    @Test
    public void keepingSubtitlesDuringFileRemovalDoesNotKeepThemAfterEpisodeDeletion() throws IOException {
        FeedMedia local = downloaded(9, null);
        Context context = activity.get();
        StudyLibrary library = new StudyLibrary(context);
        GeneratedTranscriptStore.write(context, local, GeneratedTranscriptStore.fingerprint(context, local), "base",
                Collections.singletonList(new TranscriptSegment(0, 1000, "One", null)), 1200, true);
        StudySettings.setOffset(context, 9, 800);
        PreferenceManager.getDefaultSharedPreferences(context).edit().putBoolean("prefStudyKeep", true).apply();
        library.onStudyMedia(new StudyMediaEvent(local, StudyMediaEvent.Action.FILE_REMOVED));
        assertTrue(GeneratedTranscriptStore.hasCheckpoint(context, 9));
        assertEquals(800, StudySettings.offset(context, 9));
        library.onStudyMedia(new StudyMediaEvent(local, StudyMediaEvent.Action.EPISODE_REMOVED));
        assertFalse(GeneratedTranscriptStore.hasCheckpoint(context, 9));
        assertEquals(0, StudySettings.offset(context, 9));
    }

    @Test
    public void defaultDownloadIsLocalOnlyAndRemovingFileDiscardsPartialTrack() throws IOException {
        FeedMedia local = downloaded(12, null);
        Context context = activity.get();
        StudyLibrary library = new StudyLibrary(context);
        library.onStudyMedia(new StudyMediaEvent(local, StudyMediaEvent.Action.DOWNLOADED));
        assertFalse(PreferenceManager.getDefaultSharedPreferences(context).contains("prefStudyGenerationTask.12"));
        assertFalse(PreferenceManager.getDefaultSharedPreferences(context).contains("prefStudyTranslationTask.12"));
        GeneratedTranscriptStore.write(context, local, GeneratedTranscriptStore.fingerprint(context, local), "base",
                Collections.singletonList(new TranscriptSegment(0, 1000, "One", null)), 1200, false);
        library.onStudyMedia(new StudyMediaEvent(local, StudyMediaEvent.Action.FILE_REMOVED));
        assertFalse(GeneratedTranscriptStore.hasCheckpoint(context, 12));
    }

    @Test
    public void bilingualChoiceSurvivesReopeningOnlyForSameEpisodeAndProvider() {
        Context context = activity.get();
        var settings = context.getSharedPreferences("subtitle_ai", Context.MODE_PRIVATE);
        settings.edit().putString("base", "https://example.org/v1").putString("model", "test")
                .putString("key", "placeholder").putString("revision", "original").apply();
        StudySettings.setBilingual(context, 1, true);
        panel.bind(episode(1, "text/vtt"), null);
        scheduler.triggerActions();
        assertTrue(binding.bilingual.isChecked());
        panel.stop();
        panel.bind(episode(2, "text/vtt"), null);
        scheduler.triggerActions();
        assertFalse(binding.bilingual.isChecked());
        panel.bind(episode(1, "text/vtt"), null);
        scheduler.triggerActions();
        assertTrue(binding.bilingual.isChecked());
        panel.clear();
        settings.edit().putString("revision", "replacement").apply();
        panel.bind(episode(1, "text/vtt"), null);
        scheduler.triggerActions();
        assertFalse(binding.bilingual.isChecked());
    }

    @Test
    public void generatedCheckpointsExtendOnlyAMatchingTimeline() {
        Transcript original = episode(1, "text/vtt").getTranscript().getCues();
        StudyLineAdapter adapter = new StudyLineAdapter(original, panel, (context, lines) -> lines);
        Transcript next = new Transcript();
        next.addSegment(original.getSegmentAt(0));
        next.addSegment(original.getSegmentAt(1));
        next.addSegment(new TranscriptSegment(5000, 6000, "After", null));
        assertTrue(adapter.appendCues(next));
        assertEquals(3, adapter.getItemCount());
        assertFalse(adapter.appendCues(original));
        Transcript other = new Transcript();
        other.addSegment(new TranscriptSegment(1000, 2000, "Changed", null));
        other.addSegment(original.getSegmentAt(1));
        other.addSegment(next.getSegmentAt(2));
        assertFalse(adapter.appendCues(other));
    }

    private FeedMedia downloaded(long id, String type) throws IOException {
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(activity.get(), new Configuration.Builder().build());
        }
        FeedMedia local = episode(id, type);
        File audio = File.createTempFile("asr", ".mp3", activity.get().getCacheDir());
        Files.write(audio.toPath(), new byte[]{1, 2, 3});
        local.setLocalFileUrl(Uri.fromFile(audio).toString());
        local.setDownloaded(true, 12345);
        return local;
    }

    @Test
    public void invalidTranscriptLeavesCoverAndRetryVisible() {
        FeedMedia media = episode(1, "text/vtt");
        media.setTranscript(new Transcript());
        panel.bind(media, null);
        scheduler.triggerActions();
        assertEquals(View.GONE, binding.lesson.getVisibility());
        assertEquals(View.VISIBLE, binding.showCaptions.getVisibility());
        assertEquals(activity.get().getString(R.string.study_load_error), binding.showCaptions.getText());
    }

    @Test
    public void translationMatchesRecycledRowsAndDisablingCancelsPendingRequest() {
        Transcript cues = episode(1, "text/vtt").getTranscript().getCues();
        AtomicInteger requests = new AtomicInteger();
        StudyLineAdapter adapter = new StudyLineAdapter(cues, panel, (context, lines) -> {
            requests.incrementAndGet();
            return Arrays.asList("你好", "再见");
        });
        StudyLineAdapter.Holder holder = adapter.onCreateViewHolder(binding.lines, 0);
        StudyLineBinding row = StudyLineBinding.bind(holder.itemView);
        adapter.translate(activity.get(), 0);
        adapter.translate(activity.get(), 1);
        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);
        assertEquals(1, requests.get());
        adapter.onBindViewHolder(holder, 1);
        assertEquals("Bye", row.original.getText().toString());
        assertEquals("再见", row.translation.getText().toString());
        adapter.onBindViewHolder(holder, 0);
        assertEquals("Hello", row.original.getText().toString());
        assertEquals("你好", row.translation.getText().toString());
        adapter.clearTranslations();
        adapter.translate(activity.get(), 0);
        adapter.clearTranslations();
        scheduler.advanceTimeBy(1, TimeUnit.SECONDS);
        assertEquals(1, requests.get());
        adapter.onBindViewHolder(holder, 0);
        assertEquals(View.GONE, row.translation.getVisibility());
    }

    private FeedMedia episode(long id, String type) {
        Feed feed = new Feed("https://example.org/feed", null, "Podcast");
        FeedItem item = new FeedItem(id, "Episode", null, null, new Date(), FeedItem.UNPLAYED, feed);
        FeedMedia media = new FeedMedia(item, "https://example.org/episode", 30000, "audio/mpeg");
        media.setId(id);
        item.setMedia(media);
        if (type != null) {
            item.setTranscriptUrl(type, "https://example.org/captions");
        }
        if (item.hasTranscript()) {
            Transcript raw = new Transcript();
            raw.addSegment(new TranscriptSegment(1000, 2000, "Hello", ""));
            raw.addSegment(new TranscriptSegment(3000, 4000, "Bye", ""));
            Transcript prose = new Transcript(raw);
            prose.addSegment(new TranscriptSegment(1000, 4000, "Hello Bye", ""));
            media.setTranscript(prose);
        }
        PlaybackPreferences.writeMediaPlaying(media);
        return media;
    }
}
