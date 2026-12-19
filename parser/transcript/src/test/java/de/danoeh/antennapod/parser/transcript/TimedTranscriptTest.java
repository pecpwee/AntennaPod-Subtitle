package de.danoeh.antennapod.parser.transcript;

import de.danoeh.antennapod.model.feed.Transcript;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

@RunWith(RobolectricTestRunner.class)
public class TimedTranscriptTest {
    @Test
    public void vttKeepsOriginalTimingAlongsideMergedDialog() {
        Transcript transcript = TranscriptParser.parse("""
                WEBVTT

                00:01.000 --> 00:02.000
                <v Alex>First <i>one.</i>

                00:03.200 --> 00:04.000 align:start
                Second one.
                """, "TEXT/VTT; charset=utf-8");
        assertEquals(1, transcript.getSegmentCount());
        assertEquals("First one. Second one.", transcript.getSegmentAt(0).getWords());
        Transcript cues = transcript.getCues();
        assertEquals(2, cues.getSegmentCount());
        assertEquals("First one.", cues.getSegmentAt(0).getWords());
        assertEquals("Alex", cues.getSegmentAt(1).getSpeaker());
        assertEquals(-1, cues.findActiveSegmentIndex(500));
        assertEquals(-1, cues.findActiveSegmentIndex(2300));
        assertEquals(0, cues.findRecentSegmentIndex(2300));
        assertEquals(1, cues.findActiveSegmentIndex(3200));
    }

    @Test
    public void srtKeepsBothShortLinesAndIgnoresTruncatedCue() {
        Transcript transcript = TranscriptParser.parse("""
                1
                00:00:00,000 --> 00:00:01,000
                Alex: Hello.

                2
                00:00:20,000 --> 00:00:21,000
                <i>Let's go.</i>

                3
                00:00:22,000 --> 00:00:23,000
                """, "application/x-subrip");
        Transcript cues = transcript.getCues();
        assertEquals(2, cues.getSegmentCount());
        assertEquals("Hello.", cues.getSegmentAt(0).getWords());
        assertEquals("Let's go.", cues.getSegmentAt(1).getWords());
        assertEquals(-1, cues.findRecentSegmentIndex(15000));
        assertEquals(1, cues.findActiveSegmentIndex(20500));
        assertEquals(-1, cues.findActiveSegmentIndex(21000));
        assertEquals(21000, transcript.getSegmentAt(0).getEndTime());
    }

    @Test
    public void jsonGroupsWordsNotSentencesOrLongGaps() {
        Transcript transcript = TranscriptParser.parse("""
                {"segments":[
                    {"startTime":1.001, "endTime":1.5, "body":"Welcome"},
                    {"startTime":1.6, "endTime":2, "body":"back."},
                    {"startTime":2.1, "endTime":2.5, "body":"Now"},
                    {"startTime":20, "endTime":21, "body":"listen"},
                    {"startTime":21, "endTime":22, "body":"How are you?"},
                    {"startTime":22, "endTime":23, "body":"I'm good."},
                    {"startTime":22, "endTime":22, "body":"bad"},
                    {"startTime":25, "endTime":26, "body":""}
                ]}
                """, "application/json");
        Transcript cues = transcript.getCues();
        assertEquals(5, cues.getSegmentCount());
        assertEquals(1001, cues.getSegmentAt(0).getStartTime());
        assertEquals("Welcome back.", cues.getSegmentAt(0).getWords());
        assertEquals("Now", cues.getSegmentAt(1).getWords());
        assertEquals(-1, cues.findRecentSegmentIndex(15000));
        assertEquals("How are you?", cues.getSegmentAt(3).getWords());
        assertEquals("I'm good.", cues.getSegmentAt(4).getWords());
    }

    @Test
    public void noUsableTimingNeverInventsACue() {
        assertNull(TranscriptParser.parse("just text", "text/plain"));
        assertNull(TranscriptParser.parse("00:02.000 --> 00:01.000\ninvalid", "text/vtt"));
        assertNull(TranscriptParser.parse("00:00:00,000 --> 00:00:02,000", "application/srt"));
        assertNull(TranscriptParser.parse("{\"segments\":[{\"startTime\":1,\"body\":\"missing end\"}]}",
                "application/json"));
    }
}
