package de.danoeh.antennapod.net.common.learning;

import android.content.Context;
import org.json.JSONArray;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

public final class LearningAi {
    private static final ReentrantLock TRANSLATION = new ReentrantLock(true);
    private static final ReentrantLock EXPLANATION = new ReentrantLock();

    private LearningAi() {
    }

    public static boolean isConfigured(Context context) {
        return LearningAiSettings.load(context).configured();
    }

    public static String translate(Context context, String cue) throws IOException {
        return translate(context, Collections.singletonList(cue)).get(0);
    }

    public static List<String> translate(Context context, List<String> cues) throws IOException {
        return request(context, cues, false);
    }

    public static String explain(Context context, String cue) throws IOException {
        return request(context, Collections.singletonList(cue), true).get(0);
    }

    public static boolean contextEnabled(Context context) {
        return LearningAiSettings.studyPreferences(context).getBoolean("prefLearningExplainContext", false);
    }

    public static String explain(Context context, String cue, List<String> before, List<String> after)
            throws IOException {
        return explain(context, 0, cue, before, after);
    }

    public static String explain(Context context, long mediaId, String cue, List<String> before, List<String> after)
            throws IOException {
        String text = validatedLines(Collections.singletonList(cue)).get(0);
        List<String> left = contextLines(before.subList(Math.max(0, before.size() - 2), before.size()));
        List<String> right = contextLines(after.subList(0, Math.min(1, after.size())));
        LearningAiSettings settings = configured(context);
        String scope = "episode:" + mediaId + ":" + new JSONArray(left) + ":" + new JSONArray(right);
        acquire(EXPLANATION);
        try {
            return lookup(context, Collections.singletonList(text), Collections.singletonList(scope),
                    true, settings, (route, explain, lines) -> Collections.singletonList(
                            SubtitleCompletion.explain(route, text, left, right)), true).get(0);
        } finally {
            EXPLANATION.unlock();
        }
    }

    private static List<String> contextLines(List<String> lines) {
        List<String> context = new ArrayList<>(lines.size());
        for (String line : lines) {
            if (line != null && !line.trim().isEmpty()) {
                String text = line.trim();
                int length = Math.min(1000, text.length());
                if (length < text.length() && Character.isHighSurrogate(text.charAt(length - 1))) {
                    length--;
                }
                context.add(text.substring(0, length));
            }
        }
        return context;
    }

    public static String configurationRevision(Context context) {
        LearningAiSettings settings = LearningAiSettings.load(context);
        return settings.configured() ? settings.revision : null;
    }

    public static String offlineVersion(Context context, long mediaId) {
        return OfflineTranslations.version(context, mediaId);
    }

    public static long offlineBytes(Context context) {
        return OfflineTranslations.size(context);
    }

    public static boolean hasOffline(Context context, long mediaId) {
        synchronized (LearningAiSettings.class) {
            return OfflineTranslations.has(context, mediaId);
        }
    }

    public static void deleteOffline(Context context, long mediaId) {
        synchronized (LearningAiSettings.class) {
            OfflineTranslations.delete(context, mediaId);
        }
    }

    public static void clearOffline(Context context) {
        synchronized (LearningAiSettings.class) {
            OfflineTranslations.clear(context);
        }
    }

    public static boolean offlineReady(Context context, long mediaId, String stamp) {
        return OfflineTranslations.ready(context, mediaId, stamp);
    }

    public static boolean hasOfflineCompletion(Context context, long mediaId) {
        return OfflineTranslations.hasCompletion(context, mediaId);
    }

    public static void markOfflineReady(Context context, long mediaId, String stamp, String revision, String version)
            throws IOException {
        synchronized (LearningAiSettings.class) {
            requireOfflineJob(context, mediaId, revision, version);
            OfflineTranslations.markReady(context, mediaId, stamp);
        }
    }

    public static void requireOfflineJob(Context context, long mediaId, String revision, String version)
            throws IOException {
        if (!revision.equals(configurationRevision(context)) || !version.equals(offlineVersion(context, mediaId))) {
            throw new InterruptedIOException("Translation job settings changed");
        }
    }

    public static List<String> translateEpisode(Context context, long mediaId, List<String> scopes, List<String> lines)
            throws IOException {
        return translateEpisode(context, mediaId, scopes, lines, null, null, () -> true);
    }

    public static List<String> translateEpisode(Context context, long mediaId, List<String> scopes, List<String> lines,
            String revision, String version, ActiveJob active) throws IOException {
        return translateEpisode(context, mediaId, scopes, lines, revision, version, active,
                SubtitleCompletion::complete);
    }

    static List<String> translateEpisode(Context context, long mediaId, List<String> scopes, List<String> lines,
            String revision, String version, ActiveJob active, Completion provider) throws IOException {
        List<String> input = validatedLines(lines);
        LearningAiSettings settings = configured(context);
        List<String> keys = episodeKeys(settings, mediaId, scopes, input);
        acquire(TRANSLATION);
        try {
            List<String> answers;
            synchronized (LearningAiSettings.class) {
                if (revision != null) {
                    requireOfflineJob(context, mediaId, revision, version);
                }
                settings.requireCurrent(context);
                answers = OfflineTranslations.read(context, mediaId, keys);
            }
            List<String> misses = new ArrayList<>();
            List<String> missingScopes = new ArrayList<>();
            List<Integer> missingPositions = new ArrayList<>();
            for (int i = 0; i < answers.size(); i++) {
                if (answers.get(i) == null) {
                    misses.add(input.get(i));
                    missingScopes.add(mediaId + ":" + scopes.get(i));
                    missingPositions.add(i);
                }
            }
            if (!misses.isEmpty()) {
                if (!active.isActive()) {
                    throw new InterruptedIOException();
                }
                List<String> translated = lookup(context, misses, missingScopes, false,
                        settings, provider, revision == null);
                for (int i = 0; i < translated.size(); i++) {
                    answers.set(missingPositions.get(i), translated.get(i));
                }
                if (revision != null) {
                    synchronized (LearningAiSettings.class) {
                        requireOfflineJob(context, mediaId, revision, version);
                        if (!active.isActive() || Thread.currentThread().isInterrupted()) {
                            throw new InterruptedIOException();
                        }
                        OfflineTranslations.write(context, mediaId, keys, answers);
                    }
                }
            }
            return answers;
        } finally {
            TRANSLATION.unlock();
        }
    }

    private static List<String> episodeKeys(LearningAiSettings settings, long mediaId, List<String> scopes,
                                           List<String> lines) throws IOException {
        if (scopes.size() != lines.size()) {
            throw new IOException("Invalid translation scopes");
        }
        List<String> keys = new ArrayList<>(lines.size());
        for (int i = 0; i < lines.size(); i++) {
            keys.add(LearningAiCache.digest(settings.revision, false, scoped(mediaId + ":" + scopes.get(i),
                    lines.get(i))));
        }
        return keys;
    }

    private static List<String> request(Context context, List<String> cues, boolean explain) throws IOException {
        List<String> lines = validatedLines(cues);
        LearningAiSettings settings = configured(context);
        ReentrantLock lock = explain ? EXPLANATION : TRANSLATION;
        acquire(lock);
        try {
            return lookup(context, lines, explain, settings, SubtitleCompletion::complete);
        } finally {
            lock.unlock();
        }
    }

    private static LearningAiSettings configured(Context context) throws IOException {
        LearningAiSettings settings = LearningAiSettings.load(context);
        if (!settings.configured()) {
            throw new IOException("Subtitle AI not configured");
        }
        return settings;
    }

    private static void acquire(ReentrantLock lock) throws InterruptedIOException {
        try {
            lock.lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
    }

    static List<String> validatedLines(List<String> cues) throws IOException {
        if (cues == null || cues.isEmpty() || cues.size() > 6) {
            throw new IOException("Invalid batch size");
        }
        int total = 0;
        List<String> lines = new ArrayList<>(cues.size());
        for (String text : cues) {
            if (text == null || text.length() > 3000 || text.trim().isEmpty()) {
                throw new IOException("Invalid subtitle");
            }
            total += text.length();
            if (total > 6000) {
                throw new IOException("Subtitle batch too long");
            }
            lines.add(text.trim());
        }
        return lines;
    }

    static List<String> lookup(Context context, List<String> lines, boolean explain, LearningAiSettings settings,
                               Completion provider) throws IOException {
        return lookup(context, lines, Collections.nCopies(lines.size(), ""), explain, settings, provider, true);
    }

    private static List<String> lookup(Context context, List<String> lines, List<String> scopes, boolean explain,
                                       LearningAiSettings settings, Completion provider, boolean retain)
            throws IOException {
        List<String> answers = new ArrayList<>();
        List<String> misses = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        List<Integer> missingIndexes = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            String text = lines.get(i);
            String key = LearningAiCache.digest(settings.revision, explain, scoped(scopes.get(i), text));
            String answer = LearningAiCache.read(context, key);
            if (answer == null) {
                int index = keys.indexOf(key);
                if (index < 0) {
                    index = keys.size();
                    misses.add(text);
                    keys.add(key);
                }
                missingIndexes.add(index);
            } else {
                missingIndexes.add(-1);
            }
            answers.add(answer);
        }
        settings.requireCurrent(context);
        if (misses.isEmpty()) {
            return answers;
        }
        List<String> translated = provider.complete(settings, explain, misses);
        synchronized (LearningAiSettings.class) {
            settings.requireCurrent(context);
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException();
            }
            if (retain) {
                LearningAiCache.write(context, keys, translated);
            }
        }
        for (int i = 0; i < lines.size(); i++) {
            if (missingIndexes.get(i) >= 0) {
                answers.set(i, translated.get(missingIndexes.get(i)));
            }
        }
        return answers;
    }

    private static String scoped(String scope, String text) {
        return scope.isEmpty() ? text : scope.length() + ":" + scope + ":" + text;
    }

    interface Completion {
        List<String> complete(LearningAiSettings settings, boolean explain, List<String> lines) throws IOException;
    }

    @FunctionalInterface
    public interface ActiveJob {
        boolean isActive();
    }
}
