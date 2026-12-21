package de.danoeh.antennapod.ui.screen.playback.audio;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Bundle;
import android.view.ActionMode;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.widget.Toast;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.util.Consumer;
import androidx.fragment.app.FragmentActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.databinding.StudyNotebookEditBinding;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import de.danoeh.antennapod.playback.service.PlaybackServiceStarter;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.ui.appstartintent.MainActivityStarter;
import de.danoeh.antennapod.ui.screen.playback.audio.StudyNotebookStore.Note;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.functions.Action;
import io.reactivex.rxjava3.schedulers.Schedulers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class StudyNotebook {
    private static final long ALL = -1L;

    private StudyNotebook() {
    }

    static void save(Context context, FeedMedia media, TranscriptSegment cue, long offsetMs,
                     @Nullable String translation, @Nullable String explanation) {
        if (media == null || media.getItem() == null || media.getId() <= 0
                || cue == null || cue.getWords() == null || cue.getWords().trim().isEmpty()) {
            return;
        }
        Context app = context.getApplicationContext();
        Single.fromCallable(() -> {
            try (StudyNotebookStore store = new StudyNotebookStore(app)) {
                Note existing = store.find(media.getId(), cue.getStartTime(), cue.getWords());
                return new Note(existing == null ? 0L : existing.id(), media.getItem().getFeedId(), media.getId(),
                        cue.getStartTime(), Math.max(0, cue.getStartTime() + offsetMs), text(media.getFeedTitle()),
                        text(media.getEpisodeTitle()), cue.getWords(),
                        fromResult(translation, existing == null ? "" : existing.translation()),
                        fromResult(explanation, existing == null ? "" : existing.explanation()),
                        existing == null ? "" : existing.vocabulary());
            }
        }).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(note -> editor(context, note, () -> { }), error -> failed(context));
    }

    public static void show(Context context) {
        load(context, ALL, notes -> {
            if (notes.isEmpty()) {
                showEntries(context, ALL, notes);
                return;
            }
            Map<Long, String> podcasts = new LinkedHashMap<>();
            for (Note note : notes) {
                podcasts.putIfAbsent(note.feedId(), note.podcast());
            }
            List<String> labels = new ArrayList<>();
            List<Long> filters = new ArrayList<>();
            labels.add(context.getString(R.string.study_notebook_all));
            filters.add(ALL);
            for (Map.Entry<Long, String> podcast : podcasts.entrySet()) {
                String title = podcast.getValue();
                labels.add(title.isEmpty() ? context.getString(R.string.download_log_title_unknown) : title);
                filters.add(podcast.getKey());
            }
            new MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.study_notebook)
                    .setItems(labels.toArray(new String[0]), (d, which) -> {
                        long feedId = filters.get(which);
                        if (feedId == ALL) {
                            showEntries(context, ALL, notes);
                        } else {
                            show(context, feedId);
                        }
                    })
                    .setNegativeButton(R.string.close_label, null)
                    .show();
        });
    }

    public static void show(Context context, long feedId) {
        load(context, feedId, notes -> showEntries(context, feedId, notes));
    }

    private static void load(Context context, long feedId, Consumer<List<Note>> callback) {
        Context app = context.getApplicationContext();
        Single.fromCallable(() -> {
            try (StudyNotebookStore store = new StudyNotebookStore(app)) {
                return store.list(feedId);
            }
        }).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(notes -> {
                    if (available(context)) {
                        callback.accept(notes);
                    }
                }, error -> failed(context));
    }

    private static void showEntries(Context context, long feedId, List<Note> notes) {
        String title = feedId != ALL && !notes.isEmpty() && !notes.get(0).podcast().isEmpty()
                ? notes.get(0).podcast() : context.getString(R.string.study_notebook);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setPositiveButton(R.string.close_label, null);
        if (notes.isEmpty()) {
            builder.setMessage(R.string.study_notebook_empty);
        } else {
            CharSequence[] labels = new CharSequence[notes.size()];
            for (int i = 0; i < notes.size(); i++) {
                Note note = notes.get(i);
                String line = note.sentence().replace('\n', ' ');
                if (line.length() > 100) {
                    line = context.getString(R.string.study_notebook_excerpt, line.substring(0, 100));
                }
                labels[i] = context.getString(R.string.study_notebook_preview, line, note.episode(),
                        StudyNotebookExport.time(note.audioMs()));
            }
            builder.setItems(labels, (d, which) -> details(context, feedId, notes.get(which)))
                    .setNegativeButton(R.string.study_notebook_export, (d, which) -> chooseExport(context, feedId))
                    .setNeutralButton(R.string.study_notebook_review, (d, which) -> review(context, notes, 0));
        }
        builder.show();
    }

    private static void details(Context context, long feedId, Note note) {
        new MaterialAlertDialogBuilder(context)
                .setTitle(note.episode())
                .setMessage(note.sentence() + "\n\n" + source(context, note) + answer(context, note))
                .setPositiveButton(R.string.study_notebook_listen, (d, which) -> play(context, note))
                .setNegativeButton(R.string.close_label, null)
                .setNeutralButton(R.string.study_notebook_manage, (d, which) -> manage(context, feedId, note))
                .show();
    }

    private static void manage(Context context, long feedId, Note note) {
        CharSequence[] choices = {context.getString(R.string.study_notebook_edit),
            context.getString(R.string.delete_label)};
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.study_notebook_manage)
                .setItems(choices, (d, which) -> {
                    if (which == 0) {
                        editor(context, note, () -> show(context, feedId));
                    } else {
                        new MaterialAlertDialogBuilder(context)
                                .setMessage(R.string.study_notebook_delete)
                                .setNegativeButton(R.string.cancel_label, null)
                                .setPositiveButton(R.string.delete_label, (ignored, clicked) -> {
                                    Context app = context.getApplicationContext();
                                    write(context, () -> {
                                        try (StudyNotebookStore store = new StudyNotebookStore(app)) {
                                            store.delete(note.id());
                                        }
                                    }, () -> show(context, feedId));
                                })
                                .show();
                    }
                })
                .setNegativeButton(R.string.close_label, null)
                .show();
    }

    private static void editor(Context context, Note note, Runnable onSaved) {
        if (!available(context)) {
            return;
        }
        StudyNotebookEditBinding fields = StudyNotebookEditBinding.inflate(LayoutInflater.from(context));
        fields.sentence.setText(note.sentence());
        fields.translation.setText(note.translation());
        fields.explanation.setText(note.explanation());
        fields.vocabulary.setText(note.vocabulary());
        addVocabularyAction(fields);
        AlertDialog editing = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.study_notebook_save)
                .setView(fields.getRoot())
                .setNegativeButton(R.string.cancel_label, null)
                .setPositiveButton(R.string.pref_learning_ai_save, null)
                .show();
        editing.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            button.setEnabled(false);
            Note edited = new Note(note.id(), note.feedId(), note.mediaId(), note.cueMs(), note.audioMs(),
                    note.podcast(), note.episode(), note.sentence(), String.valueOf(fields.translation.getText()),
                    String.valueOf(fields.explanation.getText()), String.valueOf(fields.vocabulary.getText()));
            Context app = context.getApplicationContext();
            Completable.fromAction(() -> {
                try (StudyNotebookStore store = new StudyNotebookStore(app)) {
                    store.save(edited);
                }
            }).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                    .subscribe(() -> {
                        if (editing.isShowing() && available(context)) {
                            editing.dismiss();
                            Toast.makeText(context, R.string.study_notebook_saved, Toast.LENGTH_SHORT).show();
                            onSaved.run();
                        }
                    }, error -> {
                        button.setEnabled(true);
                        failed(context);
                    });
        });
    }

    private static void addVocabularyAction(StudyNotebookEditBinding fields) {
        fields.sentence.setCustomSelectionActionModeCallback(new ActionMode.Callback() {
            private MenuItem addWord;

            @Override
            public boolean onCreateActionMode(ActionMode mode, Menu menu) {
                addWord = menu.add(R.string.study_notebook_add_word);
                return true;
            }

            @Override
            public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                return false;
            }

            @Override
            public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                if (item != addWord) {
                    return false;
                }
                int start = Math.min(fields.sentence.getSelectionStart(), fields.sentence.getSelectionEnd());
                int end = Math.max(fields.sentence.getSelectionStart(), fields.sentence.getSelectionEnd());
                if (start >= 0 && end > start) {
                    String word = fields.sentence.getText().subSequence(start, end).toString().trim();
                    if (!word.isEmpty()) {
                        if (fields.vocabulary.length() > 0) {
                            fields.vocabulary.append("\n");
                        }
                        fields.vocabulary.append(word);
                    }
                }
                mode.finish();
                return true;
            }

            @Override
            public void onDestroyActionMode(ActionMode mode) {
                addWord = null;
            }
        });
    }

    private static void write(Context context, Action change, Runnable onSuccess) {
        Completable.fromAction(change).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    if (available(context)) {
                        onSuccess.run();
                    }
                }, error -> failed(context));
    }

    private static void review(Context context, List<Note> notes, int index) {
        Note note = notes.get(index);
        String front = note.sentence() + "\n\n" + source(context, note);
        AlertDialog review = new MaterialAlertDialogBuilder(context)
                .setTitle(context.getString(R.string.study_notebook_card, index + 1, notes.size()))
                .setMessage(front)
                .setNegativeButton(R.string.close_label, null)
                .setPositiveButton(index + 1 == notes.size() ? R.string.study_notebook_finish
                        : R.string.study_notebook_next, (d, which) -> {
                    if (index + 1 < notes.size()) {
                        review(context, notes, index + 1);
                    }
                })
                .setNeutralButton(R.string.study_notebook_reveal, null)
                .show();
        review.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(button -> {
            String result = answer(context, note);
            review.setMessage(front + (result.isEmpty()
                    ? "\n\n" + context.getString(R.string.study_notebook_no_answer) : result));
            button.setEnabled(false);
        });
    }

    private static String source(Context context, Note note) {
        return context.getString(R.string.study_notebook_source, note.podcast(), note.episode(),
                StudyNotebookExport.time(note.audioMs()));
    }

    private static String answer(Context context, Note note) {
        return field(context, R.string.study_notebook_translation, note.translation())
                + field(context, R.string.study_notebook_explanation, note.explanation())
                + field(context, R.string.study_notebook_vocabulary, note.vocabulary());
    }

    private static String field(Context context, int label, String value) {
        return value.trim().isEmpty() ? "" : "\n\n" + context.getString(label) + "\n" + value;
    }

    private static void play(Context context, Note note) {
        Maybe.fromCallable(() -> DBReader.getFeedMedia(note.mediaId()))
                .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(media -> {
                    if (available(context) && media.getItem() != null && media.getItem().getFeedId() == note.feedId()) {
                        new PlaybackServiceStarter(context, media).withStartPosition(note.audioMs()).start();
                        new MainActivityStarter(context).withOpenPlayer().start();
                    } else {
                        unavailable(context);
                    }
                }, error -> unavailable(context), () -> unavailable(context));
    }

    private static void chooseExport(Context context, long feedId) {
        new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.study_notebook_export)
                .setItems(R.array.study_notebook_export_formats, (d, which) -> {
                    if (activity(context) instanceof FragmentActivity host
                            && !host.getSupportFragmentManager().isStateSaved()) {
                        StudyNotebookExportDialog picker = new StudyNotebookExportDialog();
                        Bundle args = new Bundle();
                        args.putLong(StudyNotebookExportDialog.FEED, feedId);
                        args.putInt(StudyNotebookExportDialog.FORMAT, which);
                        picker.setArguments(args);
                        picker.show(host.getSupportFragmentManager(), StudyNotebookExportDialog.TAG);
                    } else {
                        failed(context);
                    }
                })
                .setNegativeButton(R.string.cancel_label, null)
                .show();
    }

    private static String text(@Nullable String value) {
        return value == null ? "" : value;
    }

    private static String fromResult(@Nullable String value, String fallback) {
        return value != null && !value.trim().isEmpty() ? value : fallback;
    }

    private static boolean available(Context context) {
        Activity host = activity(context);
        return host != null && !host.isFinishing() && !host.isDestroyed();
    }

    @Nullable
    private static Activity activity(Context context) {
        while (context instanceof ContextWrapper wrapper) {
            if (context instanceof Activity host) {
                return host;
            }
            context = wrapper.getBaseContext();
        }
        return null;
    }

    private static void unavailable(Context context) {
        Toast.makeText(context, R.string.study_notebook_audio_unavailable, Toast.LENGTH_SHORT).show();
    }

    private static void failed(Context context) {
        Toast.makeText(context, R.string.study_notebook_error, Toast.LENGTH_SHORT).show();
    }
}
