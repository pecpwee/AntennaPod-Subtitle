package de.danoeh.antennapod.ui.preferences;

import android.content.Context;
import android.view.LayoutInflater;
import android.widget.EditText;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.net.common.learning.LearningAiSettings;
import de.danoeh.antennapod.ui.preferences.databinding.LearningAiDialogBinding;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

public final class LearningAiDialog {
    private final Context context;
    private final LearningAiSettings settings;
    private final LearningAiDialogBinding fields;
    private final AlertDialog dialog;
    private Disposable work;

    private LearningAiDialog(Context context, Runnable onSaved, Runnable onReset) {
        this.context = context;
        settings = LearningAiSettings.load(context);
        fields = LearningAiDialogBinding.inflate(LayoutInflater.from(context));
        fields.baseUrl.setText(settings.baseUrl);
        fields.model.setText(settings.model);
        fields.explanationModel.setText(settings.explanationModel);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.pref_learning_ai_title)
                .setView(fields.getRoot())
                .setPositiveButton(R.string.pref_learning_ai_save, null)
                .setNegativeButton(R.string.cancel_label, null);
        if (settings.configured()) {
            fields.keyField.setHelperText(context.getString(R.string.pref_learning_ai_keep));
            builder.setNeutralButton(R.string.reset, null);
        }
        dialog = builder.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> save(onSaved));
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> confirmReset(onReset));
        dialog.setOnDismissListener(ignored -> {
            if (work != null) {
                work.dispose();
            }
            fields.apiKey.setText("");
        });
    }

    public static void show(Context context) {
        show(context, () -> { });
    }

    public static void show(Context context, Runnable onSaved) {
        show(context, onSaved, () -> { });
    }

    public static void show(Context context, Runnable onSaved, Runnable onReset) {
        new LearningAiDialog(context, onSaved, onReset);
    }

    private void save(Runnable onSaved) {
        String base = LearningAiSettings.normalizeBaseUrl(value(fields.baseUrl));
        String model = value(fields.model);
        String override = value(fields.explanationModel);
        String key = value(fields.apiKey);
        if (base == null) {
            error(fields.baseUrl, R.string.pref_learning_ai_invalid_url);
        } else if (!LearningAiSettings.validModel(model)) {
            error(fields.model, R.string.pref_learning_ai_invalid_model);
        } else if (!override.isEmpty() && !LearningAiSettings.validModel(override)) {
            error(fields.explanationModel, R.string.pref_learning_ai_invalid_model);
        } else if (!settings.acceptsKey(base, key)) {
            error(fields.apiKey, R.string.pref_learning_ai_invalid_key);
        } else {
            persist(Completable.fromAction(() -> settings.save(context, base, model, override, key)), onSaved);
        }
    }

    private void confirmReset(Runnable onReset) {
        new MaterialAlertDialogBuilder(context)
                .setMessage(R.string.pref_learning_ai_reset)
                .setPositiveButton(R.string.reset, (ignored, which) -> persist(Completable.fromAction(() -> {
                    settings.reset(context);
                    PreferenceManager.getDefaultSharedPreferences(context).edit()
                            .putBoolean("prefLearningHeadset", false).apply();
                }), onReset))
                .setNegativeButton(R.string.cancel_label, null)
                .show();
    }

    private void persist(Completable action, Runnable onSuccess) {
        setBusy(true);
        work = action.subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    if (dialog.isShowing()) {
                        dialog.dismiss();
                        onSuccess.run();
                    }
                }, failure -> {
                    setBusy(false);
                    error(fields.apiKey, R.string.pref_learning_ai_failed);
                });
    }

    private void setBusy(boolean busy) {
        dialog.setCancelable(!busy);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!busy);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(!busy);
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(!busy);
    }

    private static String value(EditText field) {
        return field.getText().toString().trim();
    }

    private void error(EditText field, int message) {
        field.setError(context.getString(message));
        field.requestFocus();
    }
}
