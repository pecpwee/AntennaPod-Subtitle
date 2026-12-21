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
import java.util.ArrayList;
import java.util.List;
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
        int source = StudySettings.source(context, media.getId());
        try {
            Transcript publisher = source == StudySettings.GENERATED ? null : loadTranscript(media, forceRefresh);
            if (publisher != null && publisher.getCues().getSegmentCount() > 0) {
                return publisher;
            }
        } catch (SocketTimeoutException | RuntimeException error) {
            Log.d(TAG, "Publisher transcript unavailable");
        }
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException();
        }
        if (source == StudySettings.PUBLISHER) {
            return null;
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
        if (!forceRefresh && media.getTranscript() != null && !isGenerated(media.getTranscript())) {
            return media.getTranscript();
        }
        if (!media.hasTranscript()) {
            return null;
        }
        List<String> sources = sources(media);
        if (!forceRefresh) {
            Transcript stored = loadStoredTranscript(media);
            if (stored != null && stored.getCues().getSegmentCount() > 0) {
                media.setTranscript(stored);
                return stored;
            }
        }
        for (String source : sources) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException();
            }
            int split = source.indexOf('\t');
            String type = source.substring(0, split);
            String url = source.substring(split + 1);
            try {
                String data = loadTranscriptFromUrl(url, forceRefresh);
                Transcript result = TranscriptParser.parse(data, type);
                if (result == null || result.getCues().getSegmentCount() == 0) {
                    continue;
                }
                if (!media.hasTranscript() || !sources.equals(sources(media))) {
                    return null;
                }
                if (media.localFileAvailable() && media.fileExists()) {
                    storeTranscript(media, data, source);
                }
                media.setTranscript(result);
                return result;
            } catch (SocketTimeoutException | RuntimeException error) {
                Log.d(TAG, "Publisher source unavailable");
            }
        }
        return null;
    }

    private static List<String> sources(FeedMedia media) {
        List<String> sources = new ArrayList<>();
        sources.add(media.getItem().getTranscriptType() + "\t" + media.getItem().getTranscriptUrl());
        sources.addAll(media.getItem().getTranscriptAlternatives());
        return sources;
    }

    private static String sourceHeader(String source) {
        return SOURCE_HEADER + ByteString.encodeUtf8(source.replace('\t', '\n')).sha256().hex() + "\n";
    }

    static synchronized Transcript loadStoredTranscript(FeedMedia media) {
        if (!media.hasTranscript() || media.getTranscriptFileUrl() == null) {
            return null;
        }
        AtomicFile file = new AtomicFile(new File(media.getTranscriptFileUrl()));
        try {
            String data = new String(file.readFully(), StandardCharsets.UTF_8);
            if (data.startsWith(SOURCE_HEADER)) {
                for (String source : sources(media)) {
                    String header = sourceHeader(source);
                    if (data.startsWith(header)) {
                        return TranscriptParser.parse(data.substring(header.length()), source.substring(0, source.indexOf('\t')));
                    }
                }
                return null;
            }
            return TranscriptParser.parse(data, media.getItem().getTranscriptType());
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    public static synchronized void storeTranscript(FeedMedia media, String transcript) {
        if (media.hasTranscript()) {
            storeTranscript(media, transcript, sources(media).get(0));
        }
    }

    private static synchronized void storeTranscript(FeedMedia media, String transcript, String source) {
        if (!media.hasTranscript() || media.getTranscriptFileUrl() == null || StringUtils.isBlank(transcript)) {
            return;
        }
        AtomicFile file = new AtomicFile(new File(media.getTranscriptFileUrl()));
        FileOutputStream ostream = null;
        try {
            ostream = file.startWrite();
            ostream.write(sourceHeader(source).getBytes(StandardCharsets.UTF_8));
            ostream.write(transcript.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(ostream);
        } catch (IOException e) {
            file.failWrite(ostream);
            Log.w(TAG, "Could not save downloaded transcript");
        }
    }
}
