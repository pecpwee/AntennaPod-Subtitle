package de.danoeh.antennapod.ui.screen.playback.audio;

import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

public class TranslationBatchTest {
    @Test
    public void batchSkipsOversizedRowsAndRespectsTheCharacterLimit() {
        Transcript cues = cues("a".repeat(3001), "b".repeat(3000), "c".repeat(3000), "d");
        TranslationBatch first = TranslationBatch.at(cues, 0, cues.getSegmentCount(), Collections.emptySet());
        assertEquals(List.of(1, 2), first.positions);
        assertEquals(3, first.end);
        TranslationBatch rest = TranslationBatch.at(cues, first.end, cues.getSegmentCount(), Collections.emptySet());
        assertEquals(List.of(3), rest.positions);
        assertEquals(4, rest.end);
    }

    @Test
    public void matchingWordsFromDifferentSurroundingLinesHaveDifferentScopes() {
        Transcript first = cues("Singing", "Same words", "Applause");
        Transcript second = cues("Speaking", "Same words", "Applause");
        assertNotEquals(TranslationBatch.scope(first, 1), TranslationBatch.scope(second, 1));
    }

    private static Transcript cues(String... words) {
        Transcript transcript = new Transcript();
        for (int i = 0; i < words.length; i++) {
            transcript.addSegment(new TranscriptSegment(i * 1000L, (i + 1) * 1000L, words[i], null));
        }
        return transcript;
    }
}
