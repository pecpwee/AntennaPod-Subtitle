package de.danoeh.antennapod.net.common.learning;

import android.content.Context;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

public final class LearningAi {
    private static final ReentrantLock TRANSLATION = new ReentrantLock();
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

    private static List<String> request(Context context, List<String> cues, boolean explain) throws IOException {
        List<String> lines = validatedLines(cues);
        LearningAiSettings settings = LearningAiSettings.load(context);
        if (!settings.configured()) {
            throw new IOException("Subtitle AI not configured");
        }
        ReentrantLock lock = explain ? EXPLANATION : TRANSLATION;
        try {
            lock.lockInterruptibly();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException();
        }
        try {
            return lookup(context, lines, explain, settings, SubtitleCompletion::complete);
        } finally {
            lock.unlock();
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
        List<String> answers = new ArrayList<>();
        List<String> misses = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (String text : lines) {
            String key = LearningAiCache.digest(settings.revision, explain, text);
            String answer = LearningAiCache.read(context, key);
            if (answer == null && !keys.contains(key)) {
                misses.add(text);
                keys.add(key);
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
            LearningAiCache.write(context, keys, translated);
        }
        for (int i = 0; i < lines.size(); i++) {
            if (answers.get(i) == null) {
                answers.set(i, translated.get(misses.indexOf(lines.get(i))));
            }
        }
        return answers;
    }

    interface Completion {
        List<String> complete(LearningAiSettings settings, boolean explain, List<String> lines) throws IOException;
    }
}
