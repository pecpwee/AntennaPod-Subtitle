package de.danoeh.antennapod.ui.episodeslist;

import android.view.View;
import android.widget.ImageView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

@RunWith(RobolectricTestRunner.class)
public class EpisodeTranscriptBadgeTest {
    private ActivityController<AppCompatActivity> controller;
    private AppCompatActivity activity;
    private RecyclerView parent;

    @Before
    public void setUp() {
        controller = Robolectric.buildActivity(AppCompatActivity.class);
        activity = controller.get();
        activity.setTheme(R.style.Theme_AntennaPod_Light_NoTitle);
        controller.setup();
        parent = new RecyclerView(activity);
        parent.setLayoutManager(new LinearLayoutManager(activity));
    }

    @After
    public void tearDown() {
        controller.pause().stop().destroy();
    }

    @Test
    public void listSeparatesTimedFromPlainAndResetsRecycledAndLoadingRows() {
        FeedItem timed = episode(1, "text/plain");
        timed.setTranscriptUrl("text/vtt", "https://example.org/timed.vtt");
        EpisodeItemListAdapter adapter = new EpisodeItemListAdapter(activity);
        adapter.updateItems(Arrays.asList(timed, episode(2, "text/plain"), episode(3, null)));
        adapter.setDummyViews(1);
        EpisodeItemViewHolder holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0));
        View separator = holder.itemView.findViewById(R.id.separatorIcons);

        adapter.onBindViewHolder(holder, 0);
        assertBadge(holder, R.string.episode_timed_captions);
        assertEquals(View.VISIBLE, separator.getVisibility());
        adapter.onBindViewHolder(holder, 1);
        assertBadge(holder, R.string.episode_plain_transcript);
        adapter.onBindViewHolder(holder, 2);
        assertNoBadge(holder);
        assertEquals(View.GONE, separator.getVisibility());
        adapter.onBindViewHolder(holder, 0);
        adapter.onBindViewHolder(holder, 3);
        assertNoBadge(holder);
    }

    @Test
    public void generatedBadgeTracksAudioAndPublisherPriority() throws IOException {
        FeedItem item = episode(5, null);
        FeedMedia media = item.getMedia();
        File file = new File(activity.getCacheDir(), "lesson.mp3");
        Files.write(file.toPath(), new byte[]{1, 2, 3});
        media.setLocalFileUrl(file.getAbsolutePath());
        String digest = GeneratedTranscriptStore.fingerprint(activity, media);
        GeneratedTranscriptStore.write(activity, media, digest, "base",
                Collections.singletonList(new TranscriptSegment(0, 1000, "Hello.", null)), 1000, true);
        HorizontalItemViewHolder holder = new HorizontalItemViewHolder(activity, parent);
        holder.bind(item);
        assertBadge(holder, R.string.episode_transcript_badge_generated);
        Files.write(file.toPath(), new byte[]{1, 2, 3, 4});
        holder.bind(item);
        assertNoBadge(holder);
        item.setTranscriptUrl("text/vtt", "https://example.org/captions.vtt");
        holder.bind(item);
        assertBadge(holder, R.string.episode_timed_captions);
    }

    @Test
    public void homeCardNeverShowsPreviousEpisodesCaptions() {
        HorizontalItemViewHolder holder = new HorizontalItemViewHolder(activity, parent);
        holder.bind(episode(1, "application/json"));
        assertBadge(holder, R.string.episode_timed_captions);
        holder.bind(episode(2, "text/html"));
        assertNoBadge(holder);
        holder.bind(episode(3, "text/plain"));
        assertBadge(holder, R.string.episode_plain_transcript);
        holder.bind(episode(4, "application/x-subrip"));
        assertBadge(holder, R.string.episode_timed_captions);
        holder.bindDummy();
        assertNoBadge(holder);
    }

    private FeedItem episode(long id, String mime) {
        Feed feed = new Feed("https://example.org/feed", null, "Show");
        FeedItem episode = new FeedItem(id, "Episode", null, null, new Date(), FeedItem.UNPLAYED, feed);
        FeedMedia media = new FeedMedia(episode, "https://example.org/audio.mp3", 123456, "audio/mpeg");
        media.setId(id);
        media.setHasEmbeddedPicture(false);
        episode.setMedia(media);
        if (mime != null) {
            episode.setTranscriptUrl(mime, "https://example.org/transcript");
        }
        return episode;
    }

    private void assertBadge(RecyclerView.ViewHolder holder, int label) {
        ImageView badge = holder.itemView.findViewById(R.id.transcriptBadge);
        assertEquals(View.VISIBLE, badge.getVisibility());
        assertNotNull(badge.getDrawable());
        assertEquals(activity.getString(label), badge.getContentDescription());
    }

    private void assertNoBadge(RecyclerView.ViewHolder holder) {
        ImageView badge = holder.itemView.findViewById(R.id.transcriptBadge);
        assertEquals(View.GONE, badge.getVisibility());
        assertNull(badge.getDrawable());
        assertNull(badge.getContentDescription());
    }
}
