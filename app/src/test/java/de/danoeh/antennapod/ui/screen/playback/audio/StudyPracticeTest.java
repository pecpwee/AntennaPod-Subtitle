package de.danoeh.antennapod.ui.screen.playback.audio;

import android.app.Dialog;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.databinding.StudyPanelBinding;
import de.danoeh.antennapod.model.feed.Feed;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowDialog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class StudyPracticeTest {
    @Test
    public void practiceShowsSelectedCueAndClosesWhenEpisodeChanges() {
        try (ActivityController<AppCompatActivity> activity = Robolectric.buildActivity(AppCompatActivity.class)) {
            AppCompatActivity host = activity.get();
            host.setTheme(R.style.Theme_AntennaPod_Light_NoTitle);
            activity.setup();
            PlaybackPreferences.init(host);
            StudyPractice practice = new StudyPractice(StudyPanelBinding.inflate(host.getLayoutInflater()));
            FeedMedia first = episode(7001);
            FeedMedia next = episode(7002);
            Transcript cues = new Transcript();
            cues.addSegment(new TranscriptSegment(1000, 2100, "First sentence", null));
            cues.addSegment(new TranscriptSegment(2300, 4100, "Last sentence", null));
            try {
                PlaybackPreferences.writeMediaPlaying(first);
                practice.bind(first, null, cues, 500L);
                practice.show(0);
                Spinner range = ShadowDialog.getLatestDialog().findViewById(R.id.lastSentence);
                assertEquals(2, range.getCount());
                assertEquals("Last sentence", range.getItemAtPosition(1));
                practice.show(1);
                Dialog dialog = ShadowDialog.getLatestDialog();
                TextView sentence = dialog.findViewById(R.id.sentence);
                assertEquals("Last sentence", sentence.getText().toString());
                assertTrue(dialog.findViewById(R.id.previous).isEnabled());
                assertFalse(dialog.findViewById(R.id.next).isEnabled());

                PlaybackPreferences.writeMediaPlaying(next);
                practice.bind(next, null, cues, 0L);
                assertFalse(dialog.isShowing());
            } finally {
                practice.stop();
                PlaybackPreferences.writeNoMediaPlaying();
            }
        }
    }

    private static FeedMedia episode(long id) {
        FeedItem item = new FeedItem();
        item.setFeed(new Feed("https://example.org/feed", null, "Test show"));
        FeedMedia media = new FeedMedia(item, "https://example.org/lesson.mp3", 1, "audio/mpeg");
        media.setId(id);
        return media;
    }
}
