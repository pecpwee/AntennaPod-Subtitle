package de.danoeh.antennapod.localasr;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import androidx.core.util.Supplier;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

public final class LocalAudioDecoder implements AutoCloseable {
    private static final long PREROLL_US = 250_000;
    private static final int MAX_WINDOW_MS = 300_000;
    private final MediaExtractor extractor = new MediaExtractor();
    private final MediaFormat format;
    private final long durationMs;
    private MediaCodec codec;
    private boolean closed;

    public LocalAudioDecoder(File file) throws IOException {
        this(source -> {
            try (FileInputStream stream = new FileInputStream(file)) {
                source.setDataSource(stream.getFD());
            }
        });
    }

    public LocalAudioDecoder(Context context, Uri uri) throws IOException {
        this(source -> {
            if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                    && !ContentResolver.SCHEME_FILE.equals(uri.getScheme())) {
                throw new IOException();
            }
            try (AssetFileDescriptor descriptor = context.getContentResolver().openAssetFileDescriptor(uri, "r")) {
                if (descriptor == null) {
                    throw new IOException();
                }
                if (descriptor.getDeclaredLength() < 0) {
                    source.setDataSource(descriptor.getFileDescriptor());
                } else {
                    source.setDataSource(descriptor.getFileDescriptor(), descriptor.getStartOffset(),
                            descriptor.getDeclaredLength());
                }
            }
        });
    }

    private interface Source {
        void open(MediaExtractor extractor) throws IOException;
    }

    private LocalAudioDecoder(Source source) throws IOException {
        try {
            source.open(extractor);
            format = selectAudio();
            long durationUs = format.getLong(MediaFormat.KEY_DURATION);
            if (durationUs <= 0 || durationUs > Long.MAX_VALUE - 1_000_000) {
                throw new IOException();
            }
            durationMs = (durationUs + 999) / 1000;
        } catch (IOException | RuntimeException error) {
            extractor.release();
            throw new IOException(error);
        }
    }

    private MediaFormat selectAudio() throws IOException {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat track = extractor.getTrackFormat(i);
            String mime = track.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/") && track.containsKey(MediaFormat.KEY_DURATION)) {
                extractor.selectTrack(i);
                return track;
            }
        }
        throw new IOException();
    }

    public long durationMs() {
        return durationMs;
    }

    public float[] read(long startMs, int lengthMs, Supplier<Boolean> cancelled) throws IOException {
        if (closed || startMs < 0 || lengthMs < 0 || lengthMs > MAX_WINDOW_MS) {
            throw new IOException();
        }
        checkCancelled(cancelled);
        if (lengthMs == 0 || startMs >= durationMs) {
            return new float[0];
        }
        int windowMs = (int) Math.min(lengthMs, durationMs - startMs);
        long startUs = startMs * 1000;
        try {
            extractor.seekTo(Math.max(0, startUs - PREROLL_US), MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            checkCancelled(cancelled);
            PcmWindow window = new PcmWindow(startUs, windowMs);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (MediaFormat.MIMETYPE_AUDIO_RAW.equals(mime)) {
                return readRaw(window, cancelled);
            }
            if (codec == null) {
                codec = MediaCodec.createDecoderByType(mime);
                codec.configure(format, null, null, 0);
                codec.start();
            } else {
                codec.flush();
            }
            return decode(codec, window, cancelled);
        } catch (RuntimeException error) {
            throw new IOException(error);
        }
    }

    private float[] readRaw(PcmWindow window, Supplier<Boolean> cancelled) throws IOException {
        ByteBuffer data = ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.nativeOrder());
        while (!window.full()) {
            checkCancelled(cancelled);
            long timeUs = extractor.getSampleTime();
            if (timeUs == -1 || timeUs >= window.endUs) {
                break;
            }
            data.clear();
            int size = readPacket(data);
            data.limit(size).position(0);
            window.append(data, timeUs, format, cancelled);
            extractor.advance();
        }
        return window.samples();
    }

    private float[] decode(MediaCodec codec, PcmWindow window, Supplier<Boolean> cancelled) throws IOException {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        boolean draining = false;
        MediaFormat pcm = null;
        long lastOutput = SystemClock.elapsedRealtime();
        while (!window.full()) {
            checkCancelled(cancelled);
            int input = draining ? -1 : codec.dequeueInputBuffer(0);
            if (input >= 0) {
                draining = feed(codec, input, window.endUs + PREROLL_US);
            }
            int output = codec.dequeueOutputBuffer(info, input < 0 ? 5_000 : 0);
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                pcm = codec.getOutputFormat();
            } else if (output >= 0) {
                try {
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        if (pcm == null) {
                            pcm = codec.getOutputFormat(output);
                        }
                        ByteBuffer data = codec.getOutputBuffer(output);
                        if (data == null) {
                            throw new IOException();
                        }
                        data.limit(info.offset + info.size).position(info.offset);
                        double before = window.covered;
                        window.append(data.order(ByteOrder.nativeOrder()), info.presentationTimeUs, pcm, cancelled);
                        if (window.covered > before) {
                            lastOutput = SystemClock.elapsedRealtime();
                        }
                    }
                } finally {
                    codec.releaseOutputBuffer(output, false);
                }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    break;
                }
            }
            if (SystemClock.elapsedRealtime() - lastOutput > 15_000) {
                throw new IOException();
            }
        }
        checkCancelled(cancelled);
        return window.samples();
    }

    private boolean feed(MediaCodec codec, int input, long limitUs) throws IOException {
        long timeUs = extractor.getSampleTime();
        if (timeUs == -1 || timeUs >= limitUs) {
            codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            return true;
        }
        int size = readPacket(codec.getInputBuffer(input));
        codec.queueInputBuffer(input, 0, size, timeUs, 0);
        extractor.advance();
        return false;
    }

    private int readPacket(ByteBuffer data) throws IOException {
        if (data == null || (extractor.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) {
            throw new IOException();
        }
        int size = extractor.readSampleData(data, 0);
        if (size <= 0) {
            throw new IOException();
        }
        return size;
    }

    private static void checkCancelled(Supplier<Boolean> cancelled) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || Boolean.TRUE.equals(cancelled.get())) {
            throw new InterruptedIOException();
        }
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            try {
                if (codec != null) {
                    codec.release();
                }
            } finally {
                extractor.release();
            }
        }
    }

    static final class PcmWindow {
        private static final int SAMPLE_RATE = 16_000;
        private final long startUs;
        private final long endUs;
        private final float[] samples;
        private double covered;

        PcmWindow(long startUs, int lengthMs) {
            this.startUs = startUs;
            endUs = startUs + lengthMs * 1000L;
            samples = new float[lengthMs * (SAMPLE_RATE / 1000)];
        }

        boolean full() {
            return covered >= samples.length;
        }

        float[] samples() {
            return full() ? samples : Arrays.copyOf(samples, (int) Math.ceil(covered - 1e-6));
        }

        void append(ByteBuffer pcm, long ptsUs, MediaFormat info, Supplier<Boolean> cancelled) throws IOException {
            int encoding = Build.VERSION.SDK_INT >= 24 && info.containsKey(MediaFormat.KEY_PCM_ENCODING)
                    ? info.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
            append(pcm, ptsUs, info.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    info.getInteger(MediaFormat.KEY_CHANNEL_COUNT), encoding, cancelled);
        }

        void append(ByteBuffer pcm, long ptsUs, int rate, int channels, int encoding,
                Supplier<Boolean> cancelled) throws IOException {
            boolean floating = encoding == AudioFormat.ENCODING_PCM_FLOAT;
            if (rate < 1000 || rate > 768000 || channels < 1 || channels > 32
                    || (!floating && encoding != AudioFormat.ENCODING_PCM_16BIT)
                    || pcm.remaining() % (channels * (floating ? 4 : 2)) != 0) {
                throw new IOException();
            }
            double start = (ptsUs - startUs) * (SAMPLE_RATE / 1_000_000.0);
            double step = SAMPLE_RATE / (double) rate;
            int frame = 0;
            while (pcm.hasRemaining() && !full()) {
                if ((frame & 4095) == 0) {
                    checkCancelled(cancelled);
                }
                float sum = 0;
                for (int channel = 0; channel < channels; channel++) {
                    sum += floating ? pcm.getFloat() : pcm.getShort() / 32768f;
                }
                double left = Math.max(covered, start + frame * step);
                double right = Math.min(samples.length, start + (++frame) * step);
                if (right > left) {
                    float mono = Float.isNaN(sum) ? 0 : Math.max(-1, Math.min(1, sum / channels));
                    while (left < right) {
                        int index = (int) left;
                        double next = Math.min(right, index + 1);
                        samples[index] += mono * (float) (next - left);
                        left = next;
                    }
                    covered = right;
                }
            }
        }
    }
}
