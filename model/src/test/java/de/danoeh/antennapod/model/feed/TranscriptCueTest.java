package de.danoeh.antennapod.model.feed;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class TranscriptCueTest {
    @Test
    public void displayIsHalfOpenAndExplanationHasShortGraceButNeverLooksAhead() {
        Transcript cues = new Transcript();
        assertEquals(-1, cues.findActiveSegmentIndex(0));
        assertEquals(-1, cues.findRecentSegmentIndex(0));
        cues.addSegment(new TranscriptSegment(1000, 2000, "First", ""));
        cues.addSegment(new TranscriptSegment(2000, 3000, "Second", ""));
        cues.addSegment(new TranscriptSegment(9000, 9500, "Third", ""));
        assertEquals(-1, cues.findActiveSegmentIndex(-1));
        assertEquals(-1, cues.findRecentSegmentIndex(999));
        assertEquals(0, cues.findActiveSegmentIndex(1000));
        assertEquals(0, cues.findActiveSegmentIndex(1999));
        assertEquals(1, cues.findActiveSegmentIndex(2000));
        assertEquals(-1, cues.findActiveSegmentIndex(3000));
        assertEquals(1, cues.findRecentSegmentIndex(3000));
        assertEquals(1, cues.findRecentSegmentIndex(8000));
        assertEquals(-1, cues.findRecentSegmentIndex(8001));
        assertEquals(-1, cues.findActiveSegmentIndex(9500));
        assertEquals(-1, cues.findRecentSegmentIndex(Long.MAX_VALUE));
        assertEquals(0, cues.findActiveSegmentIndex(1000));
        assertSame(cues, cues.getCues());
    }

    @Test
    public void nestedCueGivesWayToStillActiveSpeakerAndLatestEndWinsInGap() {
        Transcript cues = new Transcript();
        cues.addSegment(new TranscriptSegment(100, 9000, "First", "Guest"));
        cues.addSegment(new TranscriptSegment(4000, 5000, "Second", "Host"));
        cues.addSegment(new TranscriptSegment(5001, 6000, "   ", ""));
        assertEquals(1, cues.findActiveSegmentIndex(4000));
        assertEquals(0, cues.findActiveSegmentIndex(5000));
        assertEquals(0, cues.findRecentSegmentIndex(5100));
        assertEquals(0, cues.findRecentSegmentIndex(9000));
        assertEquals(-1, cues.findActiveSegmentIndex(9000));
    }

    @Test
    public void timedBeatsTextAndInvalidOrMissingSourcesAreNotBadged() {
        FeedItem item = new FeedItem();
        item.setTranscriptUrl("application/json", "  ");
        item.setTranscriptUrl("text/vtt", "file:///private.vtt");
        item.setTranscriptUrl("text/vtt", "not a url");
        item.setTranscriptUrl("text/html", "https://example.org/transcript");
        assertFalse(item.hasTranscript());
        assertFalse(item.hasPlainTranscript());
        item.setTranscriptUrl("TEXT/PLAIN; charset=utf-8", "https://example.org/plain");
        assertFalse(item.hasTranscript());
        assertTrue(item.hasPlainTranscript());
        item.setTranscriptUrl(" TEXT/VTT ; charset=UTF-8 ", " https://example.org/captions ");
        item.setTranscriptUrl("text/plain", "https://example.org/other");
        assertTrue(item.hasTranscript());
        assertFalse(item.hasPlainTranscript());
        assertEquals("text/vtt", item.getTranscriptType());
        assertEquals("https://example.org/captions", item.getTranscriptUrl());
    }

    @Test
    public void databaseConstructorChecksLegacyTypesAndSourceChangeClearsMemory() {
        FeedItem item = stored("application/x-subrip", "https://example.org/one");
        assertTrue(item.hasTranscript());
        assertEquals("application/srt", item.getTranscriptType());
        Transcript parsed = new Transcript();
        item.setTranscript(parsed);
        item.updateFromOther(stored("application/srt", "https://example.org/one"));
        assertSame(parsed, item.getTranscript());
        item.updateFromOther(stored("application/srt", "https://example.org/two"));
        assertNull(item.getTranscript());
        assertEquals("https://example.org/two", item.getTranscriptUrl());
        item.setTranscript(parsed);
        item.updateFromOther(stored("text/plain", "https://example.org/two"));
        assertNull(item.getTranscript());
        assertTrue(item.hasPlainTranscript());
        assertFalse(item.hasTranscript());
        assertFalse(stored(null, "https://example.org/a").hasTranscript());
        assertFalse(stored("text/html", "https://example.org/a").hasTranscript());
        assertFalse(stored("text/vtt", "  ").hasTranscript());
        assertTrue(stored("application/json", "https://example.org/a").hasTranscript());
    }

    private static FeedItem stored(String type, String url) {
        return new FeedItem(5, "Sample", null, null, null, 2, false, null,
                FeedItem.UNPLAYED, null, false, null, type, url, null);
    }
}
