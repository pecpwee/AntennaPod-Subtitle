package de.danoeh.antennapod.ui.screen.playback.audio;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.ui.screen.playback.audio.StudyNotebookExport.Format;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.schedulers.Schedulers;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

public final class StudyNotebookExportDialog extends DialogFragment {
    static final String TAG = "StudyNotebookExportDialog";
    static final String FEED = "feed";
    static final String FORMAT = "format";
    private boolean launched;
    private final ActivityResultLauncher<Intent> destination =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                Intent data = result.getData();
                if (result.getResultCode() == Activity.RESULT_OK && data != null && data.getData() != null) {
                    export(data.getData());
                }
                dismissAllowingStateLoss();
            });

    @Override
    public void onCreate(@Nullable Bundle state) {
        super.onCreate(state);
        launched = state != null && state.getBoolean("launched");
        setShowsDialog(false);
    }

    @Override
    public void onStart() {
        super.onStart();
        if (!launched) {
            launched = true;
            Format format = format();
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(format.mime)
                    .putExtra(Intent.EXTRA_TITLE, "antennapod-study-notebook." + format.extension);
            try {
                destination.launch(intent);
            } catch (RuntimeException unavailable) {
                Toast.makeText(requireContext(), R.string.study_notebook_export_error, Toast.LENGTH_SHORT).show();
                dismissAllowingStateLoss();
            }
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("launched", launched);
    }

    private Format format() {
        int value = requireArguments().getInt(FORMAT);
        return Format.values()[value];
    }

    private void export(Uri path) {
        Context app = requireContext().getApplicationContext();
        Format format = format();
        long feedId = requireArguments().getLong(FEED, -1L);
        Completable.fromAction(() -> {
            try (StudyNotebookStore store = new StudyNotebookStore(app);
                 Writer writer = openWriter(app, path)) {
                StudyNotebookExport.write(app, writer, store.list(feedId), format);
            }
        }).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> Toast.makeText(app, R.string.study_notebook_exported, Toast.LENGTH_SHORT).show(),
                        error -> Toast.makeText(app, R.string.study_notebook_export_error, Toast.LENGTH_SHORT).show());
    }

    private static Writer openWriter(Context context, Uri path) throws IOException {
        OutputStream stream = context.getContentResolver().openOutputStream(path, "wt");
        if (stream == null) {
            throw new IOException();
        }
        return new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8));
    }
}
