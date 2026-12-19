package de.danoeh.antennapod.localasr;

import androidx.annotation.Keep;
import androidx.core.util.Supplier;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

@Keep
public final class WhisperEngine implements AutoCloseable {
    private static final int SAMPLE_RATE = 16000;
    private long handle;

    public WhisperEngine(File model) throws IOException {
        if (!model.isFile() || !model.canRead()) {
            throw new IOException("Whisper model unavailable");
        }
        try {
            System.loadLibrary("podcast_whisper");
            handle = openModel(model.getAbsolutePath());
        } catch (LinkageError error) {
            throw new IOException("Whisper engine unavailable", error);
        }
        if (handle == 0) {
            throw new IOException("Whisper model cannot be loaded");
        }
    }

    public synchronized List<Segment> transcribe(float[] mono16k, Supplier<Boolean> cancelled) throws IOException {
        if (handle == 0 || mono16k.length > 60 * SAMPLE_RATE) {
            throw new IOException("Engine closed or audio chunk too large");
        }
        Output output = new Output(cancelled, mono16k.length * 1000L / SAMPLE_RATE);
        if (output.shouldCancel()) {
            throw new InterruptedIOException();
        }
        if (mono16k.length > 0) {
            boolean success = decode(handle, mono16k, output);
            if (output.shouldCancel()) {
                throw new InterruptedIOException();
            }
            if (!success) {
                throw new IOException("Whisper inference failed");
            }
        }
        return output.segments;
    }

    @Override
    public synchronized void close() {
        if (handle != 0) {
            releaseModel(handle);
            handle = 0;
        }
    }

    private static native long openModel(String path);
    private static native boolean decode(long model, float[] samples, Output output);
    private static native void releaseModel(long model);

    @Keep
    private static final class Output {
        final List<Segment> segments = new ArrayList<>();
        private final Supplier<Boolean> cancelled;
        private final long durationMs;
        private boolean stopped;

        Output(Supplier<Boolean> cancelled, long durationMs) {
            this.cancelled = cancelled;
            this.durationMs = durationMs;
        }

        boolean shouldCancel() {
            stopped = stopped || Thread.currentThread().isInterrupted() || Boolean.TRUE.equals(cancelled.get());
            return stopped;
        }

        void append(long startMs, long endMs, byte[] utf8) {
            String text = new String(utf8, StandardCharsets.UTF_8).trim();
            long end = Math.min(endMs, durationMs);
            if (!text.isEmpty() && startMs >= 0 && startMs < end) {
                segments.add(new Segment(startMs, end, text));
            }
        }
    }

    public static final class Segment {
        public final long startMs;
        public final long endMs;
        public final String text;

        public Segment(long startMs, long endMs, String text) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.text = text;
        }
    }
}
