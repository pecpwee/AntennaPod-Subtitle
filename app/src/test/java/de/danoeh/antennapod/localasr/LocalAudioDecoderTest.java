package de.danoeh.antennapod.localasr;

import android.media.AudioFormat;
import de.danoeh.antennapod.localasr.LocalAudioDecoder.PcmWindow;
import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LocalAudioDecoderTest {
    @Test
    public void stereoDownmixClipsPrerollAndLastFrameAtRequestedTimestamps() throws IOException {
        PcmWindow window = new PcmWindow(2_000_000, 1);
        ByteBuffer stereo = ByteBuffer.allocate(4 * 96).order(ByteOrder.nativeOrder());
        for (int frame = 0; frame < 96; frame++) {
            stereo.putShort((short) (frame < 24 || frame >= 72 ? -32768 : 16384));
            stereo.putShort((short) 0);
        }
        stereo.flip();
        window.append(stereo, 1_999_500, 48_000, 2, AudioFormat.ENCODING_PCM_16BIT, () -> false);
        assertTrue(window.full());
        assertEquals(16, window.samples().length);
        for (float sample : window.samples()) {
            assertEquals(0.25f, sample, 0.00001f);
        }
    }

    @Test
    public void gapStaysOnTheAudioTimelineAndEndIsNotPadded() throws IOException {
        PcmWindow window = new PcmWindow(3_600_000_000L, 100);
        window.append(floats(0.75f), 3_600_000_000L, 8000, 1, AudioFormat.ENCODING_PCM_FLOAT, () -> false);
        window.append(floats(-2, Float.NaN), 3_600_000_250L, 8000, 1, AudioFormat.ENCODING_PCM_FLOAT, () -> false);
        assertArrayEquals(new float[]{0.75f, 0.75f, 0, 0, -1, -1, 0, 0}, window.samples(), 0f);
    }

    @Test
    public void overlappingBuffersDoNotDuplicateSpeech() throws IOException {
        PcmWindow window = new PcmWindow(0, 20);
        window.append(floats(1, 1, 1, 1), 0, 16_000, 1, AudioFormat.ENCODING_PCM_FLOAT, () -> false);
        window.append(floats(-1, -1, -1), 125, 16_000, 1, AudioFormat.ENCODING_PCM_FLOAT, () -> false);
        assertArrayEquals(new float[]{1, 1, 1, 1, -1}, window.samples(), 0f);
    }

    @Test
    public void fractionalRateDoesNotAccumulateDriftAtBufferBoundaries() throws IOException {
        PcmWindow window = new PcmWindow(0, 1000);
        for (int frame = 0; frame < 44_100; frame += 1024) {
            int count = Math.min(44_100 - frame, 1024);
            ByteBuffer audio = ByteBuffer.allocate(count * 2).order(ByteOrder.nativeOrder());
            while (audio.hasRemaining()) {
                audio.putShort((short) 16384);
            }
            audio.flip();
            window.append(audio, frame * 1_000_000L / 44_100, 44_100, 1, AudioFormat.ENCODING_PCM_16BIT,
                    () -> false);
        }
        assertEquals(16_000, window.samples().length);
        for (float sample : window.samples()) {
            assertEquals(0.5f, sample, 0.01f);
        }
    }

    @Test(expected = InterruptedIOException.class)
    public void canStopDuringDecoding() throws IOException {
        new PcmWindow(0, 100).append(floats(1), 0, 16_000, 1, AudioFormat.ENCODING_PCM_FLOAT, () -> true);
    }

    @Test(expected = IOException.class)
    public void malformedPartialFrameFailsRatherThanReportingSilence() throws IOException {
        new PcmWindow(0, 100).append(floats(1), 0, 16_000, 2, AudioFormat.ENCODING_PCM_FLOAT, () -> false);
    }

    private ByteBuffer floats(float... values) {
        ByteBuffer buffer = ByteBuffer.allocate(4 * values.length).order(ByteOrder.nativeOrder());
        for (float value : values) {
            buffer.putFloat(value);
        }
        buffer.flip();
        return buffer;
    }
}
