package de.danoeh.antennapod.ui.screen.preferences;

import android.app.Activity;
import android.content.res.Resources;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.collection.ArrayMap;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;
import androidx.work.WorkInfo;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.localasr.LocalAsrModel.Variant;
import de.danoeh.antennapod.localasr.LocalAsrWork;
import de.danoeh.antennapod.net.common.learning.LearningAi;
import de.danoeh.antennapod.ui.screen.playback.audio.StudyLibrary;
import de.danoeh.antennapod.ui.screen.playback.audio.StudyNotebook;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import de.danoeh.antennapod.ui.preferences.LearningAiDialog;
import de.danoeh.antennapod.ui.preferences.preference.SpeechModelPreference;
import de.danoeh.antennapod.ui.preferences.screen.AnimatedPreferenceFragment;
import de.danoeh.antennapod.ui.screen.feed.preferences.SkipPreferenceDialog;
import de.danoeh.antennapod.ui.screen.playback.VariableSpeedDialog;

import java.util.EnumMap;
import java.util.Map;

public class PlaybackPreferencesFragment extends AnimatedPreferenceFragment {
    private static final String PREF_PLAYBACK_SPEED_LAUNCHER = "prefPlaybackSpeedLauncher";
    private static final String PREF_PLAYBACK_REWIND_DELTA_LAUNCHER = "prefPlaybackRewindDeltaLauncher";
    private static final String PREF_PLAYBACK_FAST_FORWARD_DELTA_LAUNCHER = "prefPlaybackFastForwardDeltaLauncher";
    private final Map<Variant, WorkInfo> modelDownloads = new EnumMap<>(Variant.class);

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        addPreferencesFromResource(R.xml.preferences_playback);

        setupPlaybackScreen();
        buildSmartMarkAsPlayedPreference();
    }

    @Override
    public void onStart() {
        super.onStart();
        ((PreferenceActivity) getActivity()).getSupportActionBar().setTitle(R.string.playback_pref);
        updateModelPreferences();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        for (Variant variant : Variant.values()) {
            SpeechModelPreference preference = modelPreference(variant);
            preference.setSummary(getString(variant == Variant.BASE
                    ? R.string.study_model_base_detail : R.string.study_model_small_detail, variant.sizeMb()));
            preference.setEnabled(LocalAsrWork.supported());
            preference.setOnPreferenceClickListener(clicked -> {
                handleModelClick(variant);
                return true;
            });
            if (preference.isEnabled()) {
                LocalAsrWork.observeModelDownload(requireContext(), variant).observe(getViewLifecycleOwner(), info -> {
                    modelDownloads.put(variant, info);
                    updateModelPreferences();
                });
            }
        }
    }

    private SpeechModelPreference modelPreference(Variant variant) {
        return requirePreference(variant == Variant.BASE ? "prefStudyModelBase" : "prefStudyModelSmall");
    }

    private void updateModelPreferences() {
        Variant selected = LocalAsrWork.selectedModel(requireContext());
        for (Variant variant : Variant.values()) {
            SpeechModelPreference preference = modelPreference(variant);
            WorkInfo info = modelDownloads.get(variant);
            boolean current = variant == selected;
            int progress = -1;
            int action;
            String status;
            if (!preference.isEnabled()) {
                preference.display(false, getString(R.string.study_unsupported), 0, -1);
                continue;
            } else if (info != null && !info.getState().isFinished()) {
                action = R.string.cancel_label;
                if ("wifi".equals(info.getProgress().getString("stage"))) {
                    status = getString(R.string.study_model_waiting);
                } else if (info.getState() == WorkInfo.State.RUNNING) {
                    progress = info.getProgress().getInt("percent", 0);
                    status = getString(R.string.study_downloading_model, progress);
                } else {
                    status = getString(R.string.study_model_pending);
                }
            } else if (LocalAsrWork.modelReady(requireContext(), variant)) {
                action = current ? 0 : R.string.study_model_use;
                status = getString(R.string.study_model_ready);
            } else if (info != null && info.getState() == WorkInfo.State.FAILED) {
                action = R.string.retry_label;
                status = getString(R.string.study_model_failed);
            } else {
                action = R.string.download_label;
                status = getString(R.string.study_model_missing);
            }
            preference.display(current, current ? getString(R.string.study_model_selected, status) : status,
                    action, progress);
        }
    }

    private void handleModelClick(Variant variant) {
        WorkInfo info = modelDownloads.get(variant);
        if (info != null && !info.getState().isFinished()) {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.cancel_download_label).setMessage(variant.label)
                    .setNegativeButton(R.string.close_label, null)
                    .setPositiveButton(R.string.confirm_label, (dialog, which) ->
                            LocalAsrWork.cancelModelDownload(requireContext(), variant)).show();
        } else if (LocalAsrWork.modelReady(requireContext(), variant)) {
            LocalAsrWork.selectModel(requireContext(), variant);
            updateModelPreferences();
        } else {
            new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.study_download_model).setMessage(variant.downloadNotice(requireContext()))
                    .setNegativeButton(R.string.cancel_label, null)
                    .setPositiveButton(R.string.download_label, (dialog, which) ->
                            LocalAsrWork.downloadModel(requireContext(), variant)).show();
        }
    }

    private void setupPlaybackScreen() {
        final Activity activity = getActivity();

        setupLearning();
        findPreference(PREF_PLAYBACK_SPEED_LAUNCHER).setOnPreferenceClickListener(preference -> {
            new VariableSpeedDialog().show(getChildFragmentManager(), null);
            return true;
        });
        findPreference(PREF_PLAYBACK_REWIND_DELTA_LAUNCHER).setOnPreferenceClickListener(preference -> {
            SkipPreferenceDialog.showSkipPreference(activity, SkipPreferenceDialog.SkipDirection.SKIP_REWIND, null);
            return true;
        });
        findPreference(PREF_PLAYBACK_FAST_FORWARD_DELTA_LAUNCHER).setOnPreferenceClickListener(preference -> {
            SkipPreferenceDialog.showSkipPreference(activity, SkipPreferenceDialog.SkipDirection.SKIP_FORWARD, null);
            return true;
        });
        if (Build.VERSION.SDK_INT >= 31) {
            findPreference(UserPreferences.PREF_UNPAUSE_ON_HEADSET_RECONNECT).setVisible(false);
            findPreference(UserPreferences.PREF_UNPAUSE_ON_BLUETOOTH_RECONNECT).setVisible(false);
        }

        buildEnqueueLocationPreference();
    }

    private void setupLearning() {
        SwitchPreferenceCompat headset = requirePreference("prefLearningHeadset");
        SwitchPreferenceCompat generate = requirePreference("prefStudyAutoGenerate");
        SwitchPreferenceCompat translate = requirePreference("prefStudyAutoTranslate");
        generate.setEnabled(LocalAsrWork.supported());
        confirmAutomatic(generate, R.string.study_auto_generate_notice, false);
        confirmAutomatic(translate, R.string.study_auto_translate_notice, true);
        requirePreference("prefStudyNotebook").setOnPreferenceClickListener(preference -> {
            StudyNotebook.show(requireContext());
            return true;
        });
        requirePreference("prefStudyStorage").setOnPreferenceClickListener(preference -> {
            StudyLibrary.manage(requireContext(), () -> {
                if (isAdded()) {
                    generate.setChecked(generate.getSharedPreferences().getBoolean(generate.getKey(), false));
                    updateModelPreferences();
                }
            });
            return true;
        });
        headset.setEnabled(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P);
        requirePreference("prefLearningAi").setOnPreferenceClickListener(preference -> {
            LearningAiDialog.show(requireContext(), () -> { }, () -> {
                headset.setChecked(false);
                translate.setChecked(false);
            });
            return true;
        });
        headset.setOnPreferenceChangeListener((preference, enabling) -> {
            if (!Boolean.TRUE.equals(enabling)) {
                return true;
            }
            Runnable confirm = () -> new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.pref_learning_headset_title)
                    .setMessage(R.string.pref_learning_headset_consent)
                    .setPositiveButton(R.string.confirm_label, (dialog, which) -> headset.setChecked(true))
                    .setNegativeButton(R.string.cancel_label, null)
                    .show();
            if (LearningAi.isConfigured(requireContext())) {
                confirm.run();
            } else {
                LearningAiDialog.show(requireContext(), confirm);
            }
            return false;
        });
    }

    private void confirmAutomatic(SwitchPreferenceCompat toggle, int notice, boolean needsAi) {
        toggle.setOnPreferenceChangeListener((preference, enabling) -> {
            if (!Boolean.TRUE.equals(enabling)) {
                return true;
            }
            Variant model = LocalAsrWork.selectedModel(requireContext());
            String message = needsAi ? getString(notice) : getString(notice, getString(model.label), model.sizeMb());
            Runnable confirm = () -> new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(toggle.getTitle()).setMessage(message)
                    .setPositiveButton(R.string.confirm_label, (dialog, which) -> toggle.setChecked(true))
                    .setNegativeButton(R.string.cancel_label, null).show();
            if (needsAi && !LearningAi.isConfigured(requireContext())) {
                LearningAiDialog.show(requireContext(), confirm);
            } else {
                confirm.run();
            }
            return false;
        });
    }

    private void buildEnqueueLocationPreference() {
        final Resources res = requireActivity().getResources();
        final Map<String, String> options = new ArrayMap<>();
        {
            String[] keys = res.getStringArray(R.array.enqueue_location_values);
            String[] values = res.getStringArray(R.array.enqueue_location_options);
            for (int i = 0; i < keys.length; i++) {
                options.put(keys[i], values[i]);
            }
        }

        ListPreference pref = requirePreference(UserPreferences.PREF_ENQUEUE_LOCATION);
        pref.setSummary(res.getString(R.string.pref_enqueue_location_sum, options.get(pref.getValue())));

        pref.setOnPreferenceChangeListener((preference, newValue) -> {
            if (!(newValue instanceof String)) {
                return false;
            }
            String newValStr = (String) newValue;
            pref.setSummary(res.getString(R.string.pref_enqueue_location_sum, options.get(newValStr)));
            return true;
        });
    }

    @NonNull
    private <T extends Preference> T requirePreference(@NonNull CharSequence key) {
        // Possibly put it to a common method in abstract base class
        T result = findPreference(key);
        if (result == null) {
            throw new IllegalArgumentException("Preference with key '" + key + "' is not found");

        }
        return result;
    }

    private void buildSmartMarkAsPlayedPreference() {
        final Resources res = getActivity().getResources();

        ListPreference pref = findPreference(UserPreferences.PREF_SMART_MARK_AS_PLAYED_SECS);
        String[] values = res.getStringArray(R.array.smart_mark_as_played_values);
        String[] entries = new String[values.length];
        for (int x = 0; x < values.length; x++) {
            if (x == 0) {
                entries[x] = res.getString(R.string.pref_smart_mark_as_played_disabled);
            } else {
                int v = Integer.parseInt(values[x]);
                if (v < 60) {
                    entries[x] = res.getQuantityString(R.plurals.time_seconds_quantified, v, v);
                } else {
                    v /= 60;
                    entries[x] = res.getQuantityString(R.plurals.time_minutes_quantified, v, v);
                }
            }
        }
        pref.setEntries(entries);
    }
}
