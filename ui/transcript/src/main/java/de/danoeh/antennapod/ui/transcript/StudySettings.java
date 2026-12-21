package de.danoeh.antennapod.ui.transcript;

import android.content.Context;
import android.content.SharedPreferences;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.net.common.learning.LearningAi;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

public final class StudySettings {
    public static final int AUTO = 0;
    public static final int PUBLISHER = 1;
    public static final int GENERATED = 2;

    private StudySettings() {
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("study_tracks", Context.MODE_PRIVATE);
    }

    public static int source(Context context, long id) {
        return preferences(context).getInt("source." + id, AUTO);
    }

    public static void select(Context context, long id, int choice) {
        preferences(context).edit().putInt("source." + id, choice).apply();
    }

    public static long offset(Context context, long id) {
        return preferences(context).getLong("offset." + id, 0);
    }

    public static void setOffset(Context context, long id, long ms) {
        preferences(context).edit().putLong("offset." + id, ms).apply();
    }

    public static boolean bilingual(Context context, long id) {
        String revision = LearningAi.configurationRevision(context);
        return revision != null && revision.equals(preferences(context).getString("bilingual." + id, null));
    }

    public static void setBilingual(Context context, long id, boolean value) {
        preferences(context).edit().putString("bilingual." + id,
                value ? LearningAi.configurationRevision(context) : null).apply();
    }

    public static void forget(Context context, long id) {
        preferences(context).edit().remove("source." + id).remove("offset." + id)
                .remove("bilingual." + id).apply();
    }

    public static boolean beyondCoverage(Transcript track, long time) {
        return TranscriptUtils.isGenerated(track) && !TranscriptUtils.isGeneratedComplete(track)
                && time >= TranscriptUtils.generatedCoverageMs(track);
    }

    public static int recent(Transcript track, long time) {
        return beyondCoverage(track, time) ? -1 : track.getCues().findRecentSegmentIndex(time);
    }

    public static String explain(Context context, long id, Transcript cues, int index) throws IOException {
        String text = cues.getSegmentAt(index).getWords();
        List<String> before = new ArrayList<>();
        List<String> after = new ArrayList<>();
        if (!LearningAi.contextEnabled(context)) {
            return LearningAi.explain(context, id, text, before, after);
        }
        for (int i = Math.max(0, index - 2); i < index; i++) {
            before.add(cues.getSegmentAt(i).getWords());
        }
        if (index + 1 < cues.getSegmentCount()) {
            after.add(cues.getSegmentAt(index + 1).getWords());
        }
        return LearningAi.explain(context, id, text, before, after);
    }
}
