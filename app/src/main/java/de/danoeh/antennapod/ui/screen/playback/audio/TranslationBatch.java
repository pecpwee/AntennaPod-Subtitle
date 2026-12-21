package de.danoeh.antennapod.ui.screen.playback.audio;

import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import okio.ByteString;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class TranslationBatch {
    private static final int MAX_LINES = 5;
    private static final int MAX_LINE_CHARS = 3000;
    private static final int MAX_BATCH_CHARS = 6000;

    final List<String> lines = new ArrayList<>(MAX_LINES);
    final List<String> scopes = new ArrayList<>(MAX_LINES);
    final List<Integer> positions = new ArrayList<>(MAX_LINES);
    int end;

    static TranslationBatch at(Transcript cues, int start, int limit, Set<Integer> skip) {
        TranslationBatch batch = new TranslationBatch();
        int chars = 0;
        int size = Math.min(limit, cues.getSegmentCount());
        for (batch.end = start; batch.end < size && batch.lines.size() < MAX_LINES; batch.end++) {
            String text = cues.getSegmentAt(batch.end).getWords();
            if (skip.contains(batch.end) || !supported(text)) {
                continue;
            }
            if (chars + text.length() > MAX_BATCH_CHARS) {
                break;
            }
            batch.positions.add(batch.end);
            batch.scopes.add(scope(cues, batch.end));
            batch.lines.add(text);
            chars += text.length();
        }
        return batch;
    }

    static boolean supported(String text) {
        return text != null && text.length() <= MAX_LINE_CHARS && !text.trim().isEmpty();
    }

    static String scope(Transcript cues, int index) {
        TranscriptSegment cue = cues.getSegmentAt(index);
        String before = index == 0 ? "" : contextDigest(cues.getSegmentAt(index - 1));
        String after = index + 1 == cues.getSegmentCount() ? "" : contextDigest(cues.getSegmentAt(index + 1));
        return cue.getStartTime() + ":" + cue.getEndTime() + ":" + before + ":" + after;
    }

    private static String contextDigest(TranscriptSegment cue) {
        return ByteString.encodeUtf8(String.valueOf(cue.getWords())).sha256().hex();
    }
}
