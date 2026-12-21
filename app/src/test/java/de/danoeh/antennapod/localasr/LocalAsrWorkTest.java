package de.danoeh.antennapod.localasr;

import android.content.Context;
import de.danoeh.antennapod.localasr.LocalAsrModel.Variant;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowBuild;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class LocalAsrWorkTest {
    @Test
    public void onlyPersistedCompletedLocalMediaAreEligible() {
        ShadowBuild.setSupportedAbis(new String[]{"arm64-v8a"});
        FeedMedia audio = new FeedMedia(new FeedItem(), "https://example.org/file.mp3", 1, "audio/mpeg");
        audio.setLocalFileUrl("/tmp/file.mp3");
        assertFalse(LocalAsrWork.canGenerate(audio));
        audio.setId(1);
        assertFalse(LocalAsrWork.canGenerate(audio));
        audio.setDownloaded(true, 1);
        assertTrue(LocalAsrWork.canGenerate(audio));
        String before = LocalAsrWork.source(audio);
        audio.setDownloaded(true, 2);
        assertNotEquals(before, LocalAsrWork.source(audio));
        audio.setLocalFileUrl("content://example.org/media/1");
        assertTrue(LocalAsrWork.canGenerate(audio));
        audio.setLocalFileUrl("file:///storage/episode.mp3");
        assertTrue(LocalAsrWork.canGenerate(audio));
        audio.setLocalFileUrl("https://example.org/file.mp3");
        assertFalse(LocalAsrWork.canGenerate(audio));
        ShadowBuild.setSupportedAbis(new String[]{"armeabi-v7a", "x86"});
        assertFalse(LocalAsrWork.supported());
    }

    @Test
    public void exactSizeDoesNotBypassDigestAndNoConsentNeverRedownloads() throws IOException {
        Context context = RuntimeEnvironment.getApplication();
        File target = Variant.BASE.file(context);
        try (RandomAccessFile output = new RandomAccessFile(target, "rw")) {
            output.setLength(Variant.BASE.size);
        }
        assertTrue(LocalAsrWork.modelReady(context, Variant.BASE));
        assertThrows(IOException.class, () -> new LocalAsrModel().prepare(context, Variant.BASE, false,
                () -> false, () -> true, percent -> { }));
        assertFalse(target.exists());
        assertFalse(LocalAsrWork.modelReady(context, Variant.BASE));
    }

    @Test
    public void modelsAreSelectedIndependentlyOfTheirCachedFiles() throws IOException {
        Context context = RuntimeEnvironment.getApplication();
        assertEquals(Variant.BASE, LocalAsrWork.selectedModel(context));
        assertEquals(Variant.BASE, LocalAsrWork.modelFor(null));
        LocalAsrWork.selectModel(context, Variant.SMALL);
        assertEquals(Variant.BASE, LocalAsrWork.selectedModel(context));
        for (Variant variant : Variant.values()) {
            try (RandomAccessFile output = new RandomAccessFile(variant.file(context), "rw")) {
                output.setLength(variant.size);
            }
        }
        LocalAsrWork.selectModel(context, Variant.SMALL);
        assertEquals(Variant.SMALL, LocalAsrWork.selectedModel(context));
        assertEquals(Variant.SMALL, LocalAsrWork.modelFor(Variant.SMALL.fileName));
        assertTrue(LocalAsrWork.modelReady(context, Variant.BASE));
        LocalAsrWork.selectModel(context, Variant.BASE);
        assertEquals(Variant.BASE, LocalAsrWork.selectedModel(context));
        assertTrue(LocalAsrWork.modelReady(context, Variant.SMALL));
        assertEquals(Variant.BASE.size + Variant.SMALL.size, LocalAsrWork.modelBytes(context));
        assertTrue(LocalAsrWork.deleteModel(context));
        assertEquals(0, LocalAsrWork.modelBytes(context));
    }

    @Test
    public void onlyDigitalSilenceSkipsRecognition() {
        assertTrue(LocalAsrWorker.silent(new float[]{0, 1f / 32768f, -1f / 32768f}));
        assertFalse(LocalAsrWorker.silent(new float[]{0, 0, -2f / 32768f}));
    }

    @Test
    public void shortOrCancelledReadsAreNeverAccepted() throws IOException {
        assertFalse(LocalAsrModel.verified(Variant.BASE, new ByteArrayInputStream(new byte[12]), null, () -> false,
                percent -> { }));
        assertThrows(InterruptedIOException.class, () ->
                LocalAsrModel.verified(Variant.SMALL, new ByteArrayInputStream(new byte[128]), null, () -> true,
                        percent -> { }));
    }
}
