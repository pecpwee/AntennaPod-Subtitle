package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.recyclerview.widget.RecyclerView;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.databinding.StudyLineBinding;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import de.danoeh.antennapod.net.common.learning.LearningAi;
import de.danoeh.antennapod.ui.common.Converter;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.functions.BiFunction;
import io.reactivex.rxjava3.schedulers.Schedulers;

import java.util.List;
import java.util.concurrent.TimeUnit;

final class StudyLineAdapter extends RecyclerView.Adapter<StudyLineAdapter.Holder> {
    private static final int PREFETCH_LINES = 20;
    private Transcript cues;
    private final StudyPanel panel;
    private final BiFunction<Context, List<String>, List<String>> translator;
    private final long mediaId;
    private final LruCache<Integer, String> translations = new LruCache<>(128);
    private int active = -1;
    private int anchor = -1;
    private long offsetMs;
    private TranslationBatch pendingBatch;
    private Disposable pending;

    StudyLineAdapter(Transcript cues, StudyPanel panel, BiFunction<Context, List<String>, List<String>> translator) {
        this(cues, panel, translator, 0);
    }

    StudyLineAdapter(Transcript cues, StudyPanel panel, long mediaId) {
        this(cues, panel, null, mediaId);
    }

    private StudyLineAdapter(Transcript cues, StudyPanel panel, BiFunction<Context, List<String>, List<String>> translator,
            long mediaId) {
        this.translator = translator;
        this.mediaId = mediaId;
        this.cues = cues;
        this.panel = panel;
    }

    void setOffset(long offsetMs) {
        if (this.offsetMs != offsetMs) {
            this.offsetMs = offsetMs;
            notifyItemRangeChanged(0, getItemCount());
        }
    }

    String translationAt(int index) {
        return translations.get(index);
    }

    @Override
    public int getItemCount() {
        return cues.getSegmentCount();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        return new Holder(StudyLineBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        StudyLineBinding row = holder.row;
        TranscriptSegment cue = cues.getSegmentAt(position);
        Context context = row.getRoot().getContext();
        row.getRoot().setActivated(position == active);
        row.original.setText(cue.getWords());
        String translation = translations.get(position);
        if (translation == null && pendingBatch != null && pendingBatch.positions.contains(position)) {
            translation = context.getString(R.string.study_translating);
        }
        row.translation.setText(translation);
        row.translation.setVisibility(translation == null ? View.GONE : View.VISIBLE);
        String time = Converter.getDurationStringLong((int) Math.max(0, cue.getStartTime() + offsetMs));
        String text = translation == null ? cue.getWords() : cue.getWords() + "\n" + translation;
        row.getRoot().setContentDescription(context.getString(R.string.study_replay_line, time, text));
        row.getRoot().setOnClickListener(v -> panel.playFrom(cue));
        row.getRoot().setOnLongClickListener(v -> {
            panel.explain(cue);
            return true;
        });
        ViewCompat.replaceAccessibilityAction(row.getRoot(), AccessibilityActionCompat.ACTION_LONG_CLICK,
                context.getString(R.string.study_explain_line), (v, args) -> v.performLongClick());
    }

    boolean appendCues(Transcript next) {
        int count = getItemCount();
        if (next.getSegmentCount() < count) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            TranscriptSegment before = cues.getSegmentAt(i);
            TranscriptSegment after = next.getSegmentAt(i);
            if (before.getStartTime() != after.getStartTime() || before.getEndTime() != after.getEndTime()
                    || !before.getWords().equals(after.getWords())) {
                return false;
            }
        }
        cues = next;
        if (getItemCount() > count) {
            if (count > 0 && translations.remove(count - 1) != null) {
                notifyItemChanged(count - 1);
            }
            notifyItemRangeInserted(count, getItemCount() - count);
        }
        return true;
    }

    void highlight(int index) {
        if (index == active) {
            return;
        }
        if (active >= 0) {
            notifyItemChanged(active);
        }
        active = index;
        if (index >= 0) {
            notifyItemChanged(index);
        }
    }

    void translate(Context context, int position) {
        if (anchor >= 0 && Math.abs(position - anchor) >= PREFETCH_LINES) {
            cancel();
        }
        anchor = position;
        prefetch(context);
    }

    private void prefetch(Context context) {
        if (pending != null) {
            return;
        }
        TranslationBatch batch = TranslationBatch.at(cues, anchor, anchor + PREFETCH_LINES,
                translations.snapshot().keySet());
        if (batch.lines.isEmpty()) {
            return;
        }
        pendingBatch = batch;
        updateRows(batch);
        pending = Single.timer(150, TimeUnit.MILLISECONDS, Schedulers.io())
                .map(ignored -> translator != null ? translator.apply(context, batch.lines)
                        : LearningAi.translateEpisode(context, mediaId, batch.scopes, batch.lines))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(results -> {
                    for (int i = 0; i < results.size(); i++) {
                        int position = batch.positions.get(i);
                        if (batch.scopes.get(i).equals(TranslationBatch.scope(cues, position))) {
                            translations.put(position, results.get(i));
                        }
                    }
                    clearPending();
                    prefetch(context);
                }, error -> {
                    clearPending();
                    panel.showTranslationError();
                });
    }

    private void clearPending() {
        TranslationBatch batch = pendingBatch;
        pending = null;
        pendingBatch = null;
        updateRows(batch);
    }

    private void updateRows(TranslationBatch batch) {
        for (int position : batch.positions) {
            notifyItemChanged(position);
        }
    }

    private void cancel() {
        if (pending != null) {
            pending.dispose();
            clearPending();
        }
    }

    void clearTranslations() {
        cancel();
        anchor = -1;
        translations.evictAll();
        notifyItemRangeChanged(0, getItemCount());
    }

    static final class Holder extends RecyclerView.ViewHolder {
        private final StudyLineBinding row;

        Holder(StudyLineBinding row) {
            super(row.getRoot());
            this.row = row;
        }
    }
}
