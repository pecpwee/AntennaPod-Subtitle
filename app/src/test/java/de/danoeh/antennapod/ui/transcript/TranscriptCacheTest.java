package de.danoeh.antennapod.ui.transcript;

import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

@RunWith(RobolectricTestRunner.class)
public class TranscriptCacheTest {
    private static final String URL = "https://example.org/test?token=private";
    private static final String VTT = "WEBVTT\n\n00:01.000 --> 00:02.000\nWelcome.\n";
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void downloadedCacheRequiresExactSourceAndHidesUrl() throws IOException {
        File audio = folder.newFile("one.mp3");
        FeedMedia media = episode(audio, "text/vtt", URL);
        TranscriptUtils.storeTranscript(media, VTT);
        File cache = new File(media.getTranscriptFileUrl());
        assertFalse(new String(Files.readAllBytes(cache.toPath()), StandardCharsets.UTF_8).contains("private"));
        Transcript parsed = TranscriptUtils.loadTranscript(media, false);
        assertEquals("Welcome.", parsed.getCues().getSegmentAt(0).getWords());
        assertSame(parsed, media.getTranscript());
        assertNull(TranscriptUtils.loadStoredTranscript(episode(audio, "text/vtt", URL + "2")));
        assertNull(TranscriptUtils.loadStoredTranscript(episode(audio, "application/srt", URL)));
        assertNull(TranscriptUtils.loadTranscript(episode(audio, "text/plain", URL), false));
    }

    @Test
    public void legacyLocalFileWorksOfflineButRejectsIncompatibleFormat() throws IOException {
        File audio = folder.newFile("two.mp3");
        FeedMedia media = episode(audio, "text/vtt", URL);
        File cache = new File(media.getTranscriptFileUrl());
        Files.write(cache.toPath(), VTT.getBytes(StandardCharsets.UTF_8));
        assertEquals(0, TranscriptUtils.loadTranscript(media, false).getCues().findActiveSegmentIndex(1300));
        assertNull(TranscriptUtils.loadStoredTranscript(episode(audio, "application/srt", URL)));
        assertEquals(VTT, new String(Files.readAllBytes(cache.toPath()), StandardCharsets.UTF_8));
    }

    private static FeedMedia episode(File audio, String type, String url) {
        FeedItem item = new FeedItem();
        item.setTranscriptUrl(type, url);
        FeedMedia media = new FeedMedia(item, "https://example.org/audio.mp3", 100, "audio/mpeg");
        media.setLocalFileUrl(audio.getAbsolutePath());
        return media;
    }
}
