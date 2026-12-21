package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import de.danoeh.antennapod.ui.screen.playback.audio.StudyNotebookExport.Format;
import de.danoeh.antennapod.ui.screen.playback.audio.StudyNotebookStore.Note;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.StringWriter;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class StudyNotebookTest {
    @Test
    public void updatedSentenceKeepsIdentityAndSourceTimeAcrossReopen() {
        Context context = RuntimeEnvironment.getApplication();
        Note first = note(12, 41, 1300, "original", "first translation");
        Note updated = note(12, 41, 1600, "original", "updated translation");
        Note otherPodcast = note(13, 44, 2100, "other sentence", "");
        long id;
        try (StudyNotebookStore store = new StudyNotebookStore(context)) {
            store.save(first);
            id = store.find(first.mediaId(), first.cueMs(), first.sentence()).id();
            store.save(updated);
            store.save(otherPodcast);
        }
        try (StudyNotebookStore store = new StudyNotebookStore(context)) {
            assertEquals(2, store.list(-1).size());
            assertEquals(1, store.list(12).size());
            Note found = store.list(12).get(0);
            assertEquals(id, found.id());
            assertEquals(1600L, found.audioMs());
            assertEquals("updated translation", found.translation());
            assertEquals("example word", found.vocabulary());
            store.delete(id);
            assertNull(store.find(first.mediaId(), first.cueMs(), first.sentence()));
            assertEquals(1, store.list(13).size());
        }
    }

    @Test
    public void exportedTextRetainsDataAndEscapesFormatCharacters() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Note note = note(12, 41, 2000, "<hello>, \"friend\"\nHow are you?", "你好");
        StringWriter markdown = new StringWriter();
        StringWriter csv = new StringWriter();
        StringWriter anki = new StringWriter();

        StudyNotebookExport.write(context, markdown, List.of(note), Format.MARKDOWN);
        StudyNotebookExport.write(context, csv, List.of(note), Format.CSV);
        StudyNotebookExport.write(context, anki, List.of(note), Format.ANKI);

        assertTrue(markdown.toString().contains("&lt;hello&gt;"));
        assertTrue(markdown.toString().contains("你好"));
        assertTrue(csv.toString().contains("\"<hello>, \"\"friend\"\"\nHow are you?\""));
        assertTrue(anki.toString().contains("#separator:tab\n#html:true\n"));
        assertTrue(anki.toString().contains("&lt;hello&gt;, &quot;friend&quot;<br>How are you?\t你好"));
        assertFalse(anki.toString().contains("<hello>"));
        assertEquals("\"'  =1+1\",\"first, second\"\r\n", StudyNotebookExport.csv("  =1+1", "first, second"));
    }

    private static Note note(long feedId, long mediaId, long audioMs, String sentence, String translation) {
        return new Note(0L, feedId, mediaId, 1000L, audioMs, "Podcast title", "Episode title", sentence,
                translation, "Context", "example word");
    }
}
