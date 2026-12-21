package de.danoeh.antennapod.localasr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class LocalCueAssembler {
    private static final long PADDING_MS = 3000;
    private static final Pattern SPACE = Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]");
    private static final Pattern EDGE_PUNCTUATION = Pattern.compile("^\\p{P}+|\\p{P}+$");

    private LocalCueAssembler() {
    }

    public static final class Cue {
        public final long startMs;
        public final long endMs;
        public final String text;

        public Cue(long startMs, long endMs, String text) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.text = text;
        }
    }

    public static List<Cue> append(List<Cue> previous, List<Cue> local, long windowStartMs,
            long coreStartMs, long coreEndMs, long durationMs) {
        List<Cue> result = new ArrayList<>(previous);
        appendInPlace(result, local, windowStartMs, coreStartMs, coreEndMs, durationMs);
        return result;
    }

    static void appendInPlace(List<Cue> result, List<Cue> local, long windowStartMs,
            long coreStartMs, long coreEndMs, long durationMs) {
        if (windowStartMs < 0 || windowStartMs > coreStartMs || coreStartMs >= coreEndMs || durationMs <= coreStartMs) {
            throw new IllegalArgumentException("Invalid recognition window");
        }
        long limit = coreEndMs >= durationMs - PADDING_MS ? durationMs : coreEndMs + PADDING_MS;
        List<Cue> candidates = new ArrayList<>();
        for (Cue cue : local) {
            if (cue == null || cue.text == null || cue.startMs < 0 || cue.endMs <= cue.startMs
                    || cue.startMs >= limit - windowStartMs) {
                continue;
            }
            long start = windowStartMs + cue.startMs;
            long end = windowStartMs + Math.min(cue.endMs, limit - windowStartMs);
            if (end <= coreStartMs || start + (end - start) / 2 >= coreEndMs) {
                continue;
            }
            String text = SPACE.matcher(cue.text).replaceAll(" ").trim();
            if (WORD.matcher(text).find() && !"[BLANK_AUDIO]".equalsIgnoreCase(text)) {
                candidates.add(new Cue(start, end, text));
            }
        }
        Collections.sort(candidates, (a, b) -> a.startMs == b.startMs
                ? Long.compare(b.endMs, a.endMs) : Long.compare(a.startMs, b.startMs));
        for (Cue cue : candidates) {
            long lastEnd = result.isEmpty() ? 0 : result.get(result.size() - 1).endMs;
            if (cue.endMs <= lastEnd) {
                continue;
            }
            if (cue.startMs >= lastEnd) {
                result.add(cue);
            } else {
                String suffix = removeOverlap(result, cue);
                if (WORD.matcher(suffix).find()) {
                    result.add(new Cue(lastEnd, cue.endMs, suffix));
                }
            }
        }
    }

    private static String removeOverlap(List<Cue> result, Cue cue) {
        int first = result.size() - 1;
        while (first > 0 && result.get(first - 1).endMs > cue.startMs) {
            first--;
        }
        List<String> before = new ArrayList<>();
        for (int i = first; i < result.size(); i++) {
            before.addAll(words(result.get(i).text));
        }
        List<String> after = words(cue.text);
        for (int count = Math.min(before.size(), after.size()); count > 0; count--) {
            if (before.subList(before.size() - count, before.size()).equals(after.subList(0, count))) {
                if (count == after.size()) {
                    return "";
                }
                if (count > 1 || before.size() == 1) {
                    int offset = 0;
                    for (int i = 0; i < count; i++) {
                        offset = cue.text.indexOf(' ', offset) + 1;
                    }
                    return cue.text.substring(offset);
                }
            }
        }
        return cue.text;
    }

    private static List<String> words(String text) {
        List<String> words = new ArrayList<>();
        for (String token : text.toLowerCase(Locale.ROOT).split(" ")) {
            words.add(EDGE_PUNCTUATION.matcher(token).replaceAll(""));
        }
        return words;
    }
}
