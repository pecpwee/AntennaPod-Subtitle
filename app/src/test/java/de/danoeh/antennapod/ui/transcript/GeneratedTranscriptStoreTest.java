package de.danoeh.antennapod.ui.transcript;

import android.content.Context;
import android.net.Uri;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class GeneratedTranscriptStoreTest {
    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();
    private final FeedItem episode = new FeedItem();
    private final FeedMedia media = new FeedMedia(episode, "https://example.org/audio", 100, "audio/mpeg");
    private Context context;
    private File audio;
    private String fingerprint;

    @Before
    public void setUp() throws IOException {
        context = RuntimeEnvironment.getApplication();
        audio = folder.newFile("podcast.mp3");
        Files.write(audio.toPath(), "abc".getBytes(StandardCharsets.UTF_8));
        media.setLocalFileUrl(audio.getAbsolutePath());
        media.setId(9);
        fingerprint = GeneratedTranscriptStore.fingerprint(context, media);
    }

    @Test
    public void silentCheckpointAndResumeNeverMutatePublisherTrack() throws IOException {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", fingerprint);
        GeneratedTranscriptStore.write(context, media, fingerprint, "base", Collections.emptyList(), 1000, false);
        assertFalse(GeneratedTranscriptStore.has(context, media));
        assertEquals(1000L, GeneratedTranscriptStore.read(context, media).coveredMs);
        assertNull(TranscriptUtils.loadForStudy(context, media, false));
        GeneratedTranscriptStore.append(context, media, fingerprint, "base",
                Collections.singletonList(new TranscriptSegment(1000, 2000, "Hello.", "Pat")), 2200, false);
        assertTrue(GeneratedTranscriptStore.has(context, media));
        Transcript partial = TranscriptUtils.loadForStudy(context, media, false);
        assertTrue(TranscriptUtils.isGenerated(partial));
        assertFalse(TranscriptUtils.isGeneratedComplete(partial));
        assertEquals(2200L, TranscriptUtils.generatedCoverageMs(partial));
        assertEquals("Hello.", partial.getCues().getSegmentAt(0).getWords());
        assertEquals("Pat", partial.getCues().getSegmentAt(0).getSpeaker());
        assertFalse(media.hasTranscript());
        assertNull(media.getTranscript());
        episode.setTranscriptUrl("text/plain", "https://example.org/plain");
        GeneratedTranscriptStore.append(context, media, fingerprint, "base",
                Collections.singletonList(new TranscriptSegment(2400, 3000, "Yes.", null)), 3100, true);
        Transcript full = TranscriptUtils.loadForStudy(context, media, false);
        assertTrue(TranscriptUtils.isGeneratedComplete(full));
        assertEquals(2, full.getSegmentCount());
        assertEquals("Yes.", full.getSegmentAt(1).getWords());
        assertTrue(episode.hasPlainTranscript());
        assertNull(TranscriptUtils.loadTranscript(media, false));
        assertNull(media.getTranscript());
    }

    @Test
    public void publisherCaptionsTakePriorityWithoutOverwritingGeneratedTrack() throws IOException {
        GeneratedTranscriptStore.write(context, media, fingerprint, "base",
                Collections.singletonList(new TranscriptSegment(0, 1000, "Auto", null)), 1000, true);
        episode.setTranscriptUrl("text/vtt", "https://example.org/transcript.vtt");
        TranscriptUtils.storeTranscript(media, "WEBVTT\n\n00:00.000 --> 00:01.000\nPublisher\n");
        Transcript publisher = TranscriptUtils.loadForStudy(context, media, false);
        assertFalse(TranscriptUtils.isGenerated(publisher));
        assertEquals("Publisher", publisher.getCues().getSegmentAt(0).getWords());
        assertEquals("Auto", GeneratedTranscriptStore.read(context, media).transcript.getSegmentAt(0).getWords());
    }

    @Test
    public void staleWritesAndBadCheckpointsDoNotReplaceUsableSubtitles() throws IOException {
        GeneratedTranscriptStore.write(context, media, fingerprint, "base",
                Collections.singletonList(new TranscriptSegment(20, 1000, "Good", null)), 1000, false);
        assertThrows(IOException.class, () -> GeneratedTranscriptStore.append(context, media, fingerprint,
                "other", Collections.emptyList(), 1500, false));
        assertThrows(IOException.class, () -> GeneratedTranscriptStore.write(context, media, fingerprint, "base",
                Collections.singletonList(new TranscriptSegment(500, 200, "Bad", null)), 1500, true));
        assertEquals("Good", GeneratedTranscriptStore.read(context, media).transcript.getSegmentAt(0).getWords());
        Files.write(audio.toPath(), "different ad".getBytes(StandardCharsets.UTF_8));
        assertFalse(GeneratedTranscriptStore.has(context, media));
        assertNull(GeneratedTranscriptStore.read(context, media));
        assertThrows(IOException.class, () -> GeneratedTranscriptStore.write(context, media, fingerprint,
                "base", Collections.emptyList(), 2000, true));
        assertNull(TranscriptUtils.loadForStudy(context, media, false));
    }

    @Test
    public void fileUriAndLookaheadPreserveBoundaryCueOnlyForPartialTrack() throws IOException {
        media.setLocalFileUrl(Uri.fromFile(audio).toString());
        TranscriptSegment sentence = new TranscriptSegment(950, 1800, "Here", null);
        GeneratedTranscriptStore.write(context, media, fingerprint, "base",
                Collections.singletonList(sentence), 1000, false);
        assertTrue(GeneratedTranscriptStore.has(context, media));
        assertEquals(1800L, GeneratedTranscriptStore.read(context, media).transcript.getSegmentAt(0).getEndTime());
        assertThrows(IOException.class, () -> GeneratedTranscriptStore.write(context, media, fingerprint, "base",
                Collections.singletonList(sentence), 1000, true));
    }

    @Test
    public void verifiedTrackReindexesWhenTheSameAudioMoves() throws IOException {
        GeneratedTranscriptStore.write(context, media, fingerprint, "base",
                Collections.singletonList(new TranscriptSegment(10, 1000, "Auto", null)), 1000, true);
        assertTrue(GeneratedTranscriptStore.read(context, media).complete);
        File moved = new File(folder.getRoot(), "renamed.mp3");
        Files.move(audio.toPath(), moved.toPath());
        media.setLocalFileUrl(moved.getAbsolutePath());
        assertFalse(GeneratedTranscriptStore.has(context, media));
        assertTrue(GeneratedTranscriptStore.read(context, media).complete);
        assertTrue(GeneratedTranscriptStore.has(context, media));
    }

    @Test
    public void canceledLoadDoesNotFallThroughToGeneratedSubtitles() throws IOException {
        GeneratedTranscriptStore.write(context, media, fingerprint, "base",
                Collections.singletonList(new TranscriptSegment(10, 1000, "Auto", null)), 1000, true);
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedIOException.class, () -> TranscriptUtils.loadForStudy(context, media, false));
        } finally {
            Thread.interrupted();
        }
    }
}
