package de.danoeh.antennapod.ui.transcript;

import android.content.Context;
import android.util.AtomicFile;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.net.common.AntennapodHttpClient;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.parser.transcript.TranscriptParser;
import okhttp3.CacheControl;
import okhttp3.Request;
import okhttp3.Response;
import okio.ByteString;
import org.apache.commons.lang3.StringUtils;

public class TranscriptUtils {
    private static final String TAG = "Transcript";
    private static final String SOURCE_HEADER = "AntennaPod-Transcript/1 ";

    public static String loadTranscriptFromUrl(String url, boolean forceRefresh) throws InterruptedIOException {
        if (forceRefresh) {
            return loadTranscriptFromUrl(url, CacheControl.FORCE_NETWORK);
        }
        String str = loadTranscriptFromUrl(url, CacheControl.FORCE_CACHE);
        if (str == null || str.length() <= 1) {
            // Some publishers use one dummy transcript before actual transcript are available
            return loadTranscriptFromUrl(url, CacheControl.FORCE_NETWORK);
        }
        return str;
    }

    private static String loadTranscriptFromUrl(String url, CacheControl cacheControl) throws InterruptedIOException {
        StringBuilder str = new StringBuilder();
        Response response = null;

        try {
            Request request = new Request.Builder().url(url).cacheControl(cacheControl).build();
            response = AntennapodHttpClient.getHttpClient().newCall(request).execute();
            if (response.isSuccessful() && response.body() != null) {
                str.append(response.body().string());
            } else {
                Log.d(TAG, "Error downloading transcript: HTTP " + response.code());
            }
        } catch (InterruptedIOException e) {
            throw e;
        } catch (Exception e) {
            Log.d(TAG, "Transcript download failed");
            return null;
        } finally {
            if (response != null) {
                response.close();
            }
        }
        return str.toString();
    }

    public static Transcript loadForStudy(Context context, FeedMedia media, boolean forceRefresh)
            throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException();
        }
        try {
            Transcript publisher = loadTranscript(media, forceRefresh);
            if (publisher != null && publisher.getCues().getSegmentCount() > 0) {
                return publisher;
            }
        } catch (SocketTimeoutException | IllegalArgumentException error) {
            Log.d(TAG, "Publisher transcript unavailable");
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException();
        }
        GeneratedTranscriptStore.Snapshot generated = GeneratedTranscriptStore.read(context, media);
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException();
        }
        return generated == null || generated.transcript.getSegmentCount() == 0 ? null : generated.transcript;
    }

    public static boolean isGenerated(Transcript transcript) {
        return transcript instanceof GeneratedTranscriptStore.GeneratedTranscript;
    }

    public static boolean isGeneratedComplete(Transcript transcript) {
        return transcript instanceof GeneratedTranscriptStore.GeneratedTranscript generated && generated.complete;
    }

    public static long generatedCoverageMs(Transcript transcript) {
        return transcript instanceof GeneratedTranscriptStore.GeneratedTranscript generated ? generated.coveredMs : 0;
    }

    public static Transcript loadTranscript(FeedMedia media, Boolean forceRefresh) throws InterruptedIOException {
        if (!forceRefresh && media.getTranscript() != null) {
            return media.getTranscript();
        }
        if (!media.hasTranscript()) {
            return null;
        }
        String transcriptType = media.getItem().getTranscriptType();
        String transcriptUrl = media.getItem().getTranscriptUrl();
        Transcript result = forceRefresh ? null : loadStoredTranscript(media);
        String source = null;
        if (result == null) {
            source = loadTranscriptFromUrl(transcriptUrl, forceRefresh);
            result = TranscriptParser.parse(source, transcriptType);
        }
        if (result == null || media.getItem() == null || !transcriptType.equals(media.getItem().getTranscriptType())
                || !transcriptUrl.equals(media.getItem().getTranscriptUrl())) {
            return null;
        }
        if (source != null && media.localFileAvailable() && media.fileExists()) {
            storeTranscript(media, source);
        }
        media.setTranscript(result);
        return result;
    }

    private static String sourceHeader(FeedMedia media) {
        String source = media.getItem().getTranscriptType() + "\n" + media.getItem().getTranscriptUrl();
        return SOURCE_HEADER + ByteString.encodeUtf8(source).sha256().hex() + "\n";
    }

    static synchronized Transcript loadStoredTranscript(FeedMedia media) {
        if (!media.hasTranscript() || media.getTranscriptFileUrl() == null) {
            return null;
        }
        AtomicFile file = new AtomicFile(new File(media.getTranscriptFileUrl()));
        try {
            String data = new String(file.readFully(), StandardCharsets.UTF_8);
            if (data.startsWith(SOURCE_HEADER)) {
                String header = sourceHeader(media);
                if (!data.startsWith(header)) {
                    return null;
                }
                data = data.substring(header.length());
            }
            return TranscriptParser.parse(data, media.getItem().getTranscriptType());
        } catch (IOException e) {
            return null;
        }
    }

    public static synchronized void storeTranscript(FeedMedia media, String transcript) {
        if (!media.hasTranscript() || media.getTranscriptFileUrl() == null || StringUtils.isBlank(transcript)) {
            return;
        }
        AtomicFile file = new AtomicFile(new File(media.getTranscriptFileUrl()));
        FileOutputStream ostream = null;
        try {
            ostream = file.startWrite();
            ostream.write(sourceHeader(media).getBytes(StandardCharsets.UTF_8));
            ostream.write(transcript.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(ostream);
        } catch (IOException e) {
            file.failWrite(ostream);
            Log.w(TAG, "Could not save downloaded transcript");
        }
    }
}
