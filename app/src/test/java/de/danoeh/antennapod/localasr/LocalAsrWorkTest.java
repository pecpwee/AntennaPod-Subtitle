package de.danoeh.antennapod.localasr;

import android.content.Context;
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
        File target = LocalAsrModel.file(context);
        try (RandomAccessFile output = new RandomAccessFile(target, "rw")) {
            output.setLength(LocalAsrModel.SIZE);
        }
        assertTrue(LocalAsrWork.modelReady(context));
        assertThrows(IOException.class, () -> new LocalAsrModel().prepare(context, false, () -> false,
                percent -> { }));
        assertFalse(target.exists());
        assertFalse(LocalAsrWork.modelReady(context));
    }

    @Test
    public void onlyDigitalSilenceSkipsRecognition() {
        assertTrue(LocalAsrWorker.silent(new float[]{0, 1f / 32768f, -1f / 32768f}));
        assertFalse(LocalAsrWorker.silent(new float[]{0, 0, -2f / 32768f}));
    }

    @Test
    public void shortOrCancelledReadsAreNeverAccepted() throws IOException {
        assertFalse(LocalAsrModel.verified(new ByteArrayInputStream(new byte[12]), null, () -> false,
                percent -> { }));
        assertThrows(InterruptedIOException.class, () ->
                LocalAsrModel.verified(new ByteArrayInputStream(new byte[128]), null, () -> true, percent -> { }));
    }
}
