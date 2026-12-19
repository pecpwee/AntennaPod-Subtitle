package de.danoeh.antennapod.localasr;

import de.danoeh.antennapod.localasr.LocalCueAssembler.Cue;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class LocalCueAssemblerTest {
    private static final List<Cue> EMPTY = Collections.emptyList();

    @Test
    public void contextIsNotPublishedTwiceAndMidpointTiesBelongToTheNextWindow() {
        List<Cue> first = LocalCueAssembler.append(EMPTY, Arrays.asList(
                new Cue(21000, 22000, "Before"),
                new Cue(23000, 25000, "Across the boundary"),
                new Cue(25000, 26500, "After")), 0, 0, 24000, 50000);
        assertEquals(1, first.size());
        List<Cue> result = LocalCueAssembler.append(first, Arrays.asList(
                new Cue(0, 1000, "Before"),
                new Cue(2000, 4000, "Across the boundary"),
                new Cue(4000, 5500, "After")), 21000, 24000, 48000, 50000);
        assertEquals(3, result.size());
        assertSame(first.get(0), result.get(0));
        assertCue(result.get(1), 23000, 25000, "Across the boundary");
        assertCue(result.get(2), 25000, 26500, "After");
    }

    @Test
    public void shiftedOverlapDoesNotRepeatOrDropTheBoundaryLine() {
        List<Cue> first = LocalCueAssembler.append(EMPTY, Collections.singletonList(
                new Cue(22300, 24800, "Market open.")), 0, 0, 24000, 50000);
        List<Cue> result = LocalCueAssembler.append(first, Collections.singletonList(
                new Cue(2150, 4250, " MARKET   open! ")), 21000, 24000, 48000, 50000);
        assertEquals(1, result.size());
        assertCue(result.get(0), 22300, 24800, "Market open.");
        List<Cue> recovered = LocalCueAssembler.append(EMPTY, Collections.singletonList(
                new Cue(1200, 3900, "Not yet seen.")), 21000, 24000, 48000, 50000);
        assertCue(recovered.get(0), 22200, 24900, "Not yet seen.");
    }

    @Test
    public void repeatedPrefixAcrossTwoLinesIsRemovedWithoutLosingNewWordsOrFormatting() {
        List<Cue> previous = Arrays.asList(new Cue(20400, 22200, "Investors paid"),
                new Cue(22200, 24400, "a premium."));
        List<Cue> local = Arrays.asList(new Cue(400, 6300, "paid a premium, $3 Billion."),
                new Cue(6400, 8000, "$3 Billion."));
        List<Cue> result = LocalCueAssembler.append(previous, local, 21000, 24000, 48000, 50000);
        assertEquals(4, result.size());
        assertCue(result.get(2), 24400, 27300, "$3 Billion.");
        assertCue(result.get(3), 27400, 29000, "$3 Billion.");
        assertEquals(2, previous.size());
        List<Cue> retry = LocalCueAssembler.append(result, local, 21000, 24000, 48000, 50000);
        assertEquals(result, retry);
    }

    @Test
    public void silenceGapsAndExplicitRepeatedSpeechStayIntact() {
        List<Cue> result = LocalCueAssembler.append(EMPTY, Arrays.asList(
                new Cue(4000, 4500, "Yes."),
                new Cue(4500, 4900, "Yes."),
                new Cue(12000, 13000, "Yes.")), 0, 0, 24000, 30000);
        assertEquals(3, result.size());
        assertCue(result.get(1), 4500, 4900, "Yes.");
        assertCue(result.get(2), 12000, 13000, "Yes.");
        assertEquals(result, LocalCueAssembler.append(result, EMPTY, 21000, 24000, 30000, 30000));
    }

    @Test
    public void invalidOrBlankRowsAreExcludedAndTimestampsNeverOverflow() {
        List<Cue> rows = Arrays.asList(null, new Cue(10, 100, null),
                new Cue(10, 100, " \t\n\u00a0 "), new Cue(10, 100, "..."),
                new Cue(200, 500, "[BLANK_AUDIO]"), new Cue(-1, 1200, "negative"),
                new Cue(1500, 1500, "empty"), new Cue(2200, 1700, "reversed"),
                new Cue(Long.MAX_VALUE - 1, Long.MAX_VALUE, "overflow"),
                new Cue(3000, Long.MAX_VALUE, " Last\nphrase. "), new Cue(4000, 5000, "past end"));
        List<Cue> result = LocalCueAssembler.append(EMPTY, rows, 45000, 48000, 72000, 49000);
        assertEquals(1, result.size());
        assertCue(result.get(0), 48000, 49000, "Last phrase.");
        assertTrue(LocalCueAssembler.append(EMPTY, Collections.singletonList(
                new Cue(25000, Long.MAX_VALUE, "future")), 0, 0, 24000, 50000).isEmpty());
    }

    @Test
    public void unsortedAndOverlappingRowsBecomeStrictlyOrderedWithoutStretchingSilence() {
        List<Cue> rows = Arrays.asList(new Cue(1700, 3100, "Two"), new Cue(200, 1000, "One"),
                new Cue(200, 1800, "One."), new Cue(5200, 6000, "Three"));
        List<Cue> result = LocalCueAssembler.append(EMPTY, rows, 0, 0, 24000, 60000);
        assertEquals(3, result.size());
        assertCue(result.get(0), 200, 1800, "One.");
        assertCue(result.get(1), 1800, 3100, "Two");
        assertCue(result.get(2), 5200, 6000, "Three");
        assertEquals("Two", rows.get(0).text);
    }

    @Test
    public void longProgramUsesAbsoluteOffsetsNotElapsedSpeechOrIntArithmetic() {
        long core = 24000L * 100000;
        List<Cue> result = LocalCueAssembler.append(EMPTY, Collections.singletonList(
                new Cue(3200, 6000, "Late.")), core - 3000, core, core + 24000, core + 25000);
        assertCue(result.get(0), core + 200, core + 3000, "Late.");
    }

    @Test
    public void punctuationOnlyRemaindersNeverBecomeStudyCues() {
        List<Cue> first = Collections.singletonList(new Cue(22500, 24200, "Hello"));
        List<Cue> second = LocalCueAssembler.append(first, Collections.singletonList(
                new Cue(1700, 3400, "Hello !")), 21000, 24000, 48000, 50000);
        assertEquals(first, second);
    }

    @Test
    public void twoHoursOfSeamsDoNotAccumulateOffsetErrors() {
        List<Cue> result = EMPTY;
        long duration = 7200000;
        for (long start = 0; start < duration; start += 24000) {
            long window = Math.max(start - 3000, 0);
            long offset = start - window;
            result = LocalCueAssembler.append(result, Arrays.asList(
                    new Cue(offset - 1000, offset + 1000, "Boundary"),
                    new Cue(offset + 23000, offset + 25000, "Boundary")),
                    window, start, start + 24000, duration);
        }
        assertEquals(300, result.size());
        for (int i = 0; i < result.size(); i++) {
            long seam = (i + 1) * 24000L;
            assertCue(result.get(i), seam - 1000, Math.min(duration, seam + 1000), "Boundary");
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void invalidWindowIsNotTreatedAsASilentSuccess() {
        LocalCueAssembler.append(EMPTY, EMPTY, 25000, 24000, 48000, 50000);
    }

    private static void assertCue(Cue cue, long start, long end, String text) {
        assertEquals(start, cue.startMs);
        assertEquals(end, cue.endMs);
        assertEquals(text, cue.text);
    }
}
