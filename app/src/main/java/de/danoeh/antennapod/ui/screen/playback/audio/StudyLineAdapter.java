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
import de.danoeh.antennapod.ui.common.Converter;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.functions.BiFunction;
import io.reactivex.rxjava3.schedulers.Schedulers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

final class StudyLineAdapter extends RecyclerView.Adapter<StudyLineAdapter.Holder> {
    private static final int BATCH_SIZE = 5;
    private Transcript cues;
    private final StudyPanel panel;
    private final BiFunction<Context, List<String>, List<String>> translator;
    private final LruCache<Integer, String> translations = new LruCache<>(128);
    private int active = -1;
    private int anchor;
    private int pendingStart = -1;
    private int pendingCount;
    private Disposable pending;

    StudyLineAdapter(Transcript cues, StudyPanel panel, BiFunction<Context, List<String>, List<String>> translator) {
        this.translator = translator;
        this.cues = cues;
        this.panel = panel;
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
        if (translation == null && position >= pendingStart && position < pendingStart + pendingCount) {
            translation = context.getString(R.string.study_translating);
        }
        row.translation.setText(translation);
        row.translation.setVisibility(translation == null ? View.GONE : View.VISIBLE);
        String time = Converter.getDurationStringLong((int) cue.getStartTime());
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
        anchor = position;
        if (pending != null) {
            if ((position == pendingStart - 1 && translations.get(position) != null)
                    || (position >= pendingStart && position < pendingStart + pendingCount)) {
                return;
            }
            cancel();
        }
        int start = translations.get(anchor) == null ? anchor : anchor + 1;
        if (start >= getItemCount() || translations.get(start) != null) {
            return;
        }
        List<String> lines = batch(cues, start);
        if (lines.isEmpty()) {
            panel.showTranslationError();
            return;
        }
        pendingStart = start;
        pendingCount = lines.size();
        notifyItemRangeChanged(start, pendingCount);
        pending = Single.timer(150, TimeUnit.MILLISECONDS, Schedulers.io())
                .map(ignored -> translator.apply(context, lines))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(results -> {
                    for (int i = 0; i < results.size(); i++) {
                        translations.put(start + i, results.get(i));
                    }
                    clearPending();
                    if (anchor != start && anchor >= start + lines.size() - 1) {
                        translate(context, anchor);
                    }
                }, error -> {
                    clearPending();
                    panel.showTranslationError();
                });
    }

    static List<String> batch(Transcript cues, int start) {
        List<String> lines = new ArrayList<>(BATCH_SIZE);
        int chars = 0;
        for (int i = start; i < cues.getSegmentCount() && lines.size() < BATCH_SIZE; i++) {
            String text = cues.getSegmentAt(i).getWords();
            if (text == null || text.trim().isEmpty() || text.length() > 3000 || chars + text.length() > 6000) {
                break;
            }
            lines.add(text);
            chars += text.length();
        }
        return lines;
    }

    private void clearPending() {
        pending = null;
        notifyItemRangeChanged(pendingStart, pendingCount);
        pendingStart = -1;
        pendingCount = 0;
    }

    private void cancel() {
        if (pending != null) {
            pending.dispose();
            clearPending();
        }
    }

    void clearTranslations() {
        cancel();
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
