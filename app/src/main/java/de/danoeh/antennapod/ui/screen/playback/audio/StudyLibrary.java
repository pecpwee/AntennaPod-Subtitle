package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputType;
import android.util.Log;
import android.widget.EditText;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.PreferenceManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.actionbutton.DownloadActionButton;
import de.danoeh.antennapod.event.FeedItemEvent;
import de.danoeh.antennapod.event.StudyMediaEvent;
import de.danoeh.antennapod.localasr.LocalAsrModel.Variant;
import de.danoeh.antennapod.localasr.LocalAsrWork;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.playback.MediaType;
import de.danoeh.antennapod.net.common.learning.LearningAi;
import de.danoeh.antennapod.net.download.serviceinterface.DownloadServiceInterface;
import de.danoeh.antennapod.ui.preferences.LearningAiDialog;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import de.danoeh.antennapod.ui.transcript.StudySettings;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import okio.ByteString;
import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class StudyLibrary {
    private final Context context;
    private final SharedPreferences preferences;

    StudyLibrary(Context context) {
        this.context = context;
        preferences = PreferenceManager.getDefaultSharedPreferences(context);
    }

    public static void initialize(Context app) {
        StudyLibrary library = new StudyLibrary(app);
        EventBus.getDefault().register(library);
        LocalAsrWork.setOnCompleted(media -> {
            changed(media);
            library.translateAutomatically(media);
        });
    }

    private static void changed(FeedMedia media) {
        if (media.getItem() != null) {
            EventBus.getDefault().post(new FeedItemEvent(Collections.singletonList(media.getItem()), false));
        }
    }

    private void translateAutomatically(FeedMedia media) {
        if (preferences.getBoolean("prefStudyAutoTranslate", false) && LearningAi.isConfigured(context)) {
            EpisodeTranslation.enqueue(context, media, preferences.getBoolean("prefStudyWifiOnly", true),
                    preferences.getBoolean("prefStudyCharging", false), false);
        }
    }

    @Subscribe(threadMode = ThreadMode.POSTING)
    public void onStudyMedia(StudyMediaEvent event) {
        try {
            handle(event);
        } catch (RuntimeException error) {
            Log.w("StudyLibrary", "Could not update study tasks", error);
        }
    }

    private void handle(StudyMediaEvent event) {
        FeedMedia media = event.media();
        long id = media.getId();
        String key = pending(id);
        boolean requested = requested(preferences, media);
        Variant variant = requested ? LocalAsrWork.modelFor(preferences.getString(key + ".model", null))
                : LocalAsrWork.selectedModel(context);
        if (preferences.contains(key)) {
            preferences.edit().remove(key).remove(key + ".until").remove(key + ".model").apply();
        }
        if (event.action() != StudyMediaEvent.Action.DOWNLOADED) {
            boolean remove = event.action() == StudyMediaEvent.Action.EPISODE_REMOVED
                    || !preferences.getBoolean("prefStudyKeep", false);
            String generate = "prefStudyGenerationTask." + id;
            String translate = "prefStudyTranslationTask." + id;
            if (remove) {
                if (preferences.contains(generate) || GeneratedTranscriptStore.hasCheckpoint(context, id)) {
                    LocalAsrWork.deleteTranscript(context, id);
                }
                if (preferences.contains(translate) || EpisodeTranslation.hasSaved(context, id)) {
                    EpisodeTranslation.delete(context, id, false);
                }
                StudySettings.forget(context, id);
            } else {
                if (preferences.contains(generate)) {
                    LocalAsrWork.cancel(context, id);
                }
                if (preferences.contains(translate)) {
                    EpisodeTranslation.cancel(context, id);
                }
            }
            if (preferences.contains(generate) || preferences.contains(translate)) {
                preferences.edit().remove(generate).remove(translate).apply();
            }
            return;
        }
        boolean automatic = preferences.getBoolean("prefStudyAutoGenerate", false)
                && media.getMediaType() == MediaType.AUDIO && media.getTranscript() == null;
        if ((requested || automatic) && LocalAsrWork.canGenerate(media)) {
            if (requested) {
                StudySettings.select(context, id, StudySettings.GENERATED);
                changed(media);
            }
            LocalAsrWork.start(context, media, variant, true);
        } else if (media.hasTranscript() || GeneratedTranscriptStore.has(context, media)) {
            translateAutomatically(media);
        }
    }

    static boolean requested(SharedPreferences prefs, FeedMedia media) {
        String key = pending(media.getId());
        return media.getDownloadUrl() != null && prefs.contains(key)
                && requestId(media).equals(prefs.getString(key, null))
                && prefs.getLong(key + ".until", 0) >= System.currentTimeMillis();
    }

    private static String requestId(FeedMedia media) {
        return ByteString.encodeUtf8(media.getDownloadUrl()).sha256().hex();
    }

    private static String pending(long id) {
        return "prefStudyPending." + id;
    }

    public static void show(Context context, FeedMedia media, Runnable save, Runnable refresh) {
        long id = media.getId();
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        boolean local = GeneratedTranscriptStore.has(context, media);
        if (save != null) {
            labels.add(context.getString(R.string.study_notebook_save));
            actions.add(save);
        }
        labels.add(context.getString(R.string.study_source, sourceName(context, id)));
        actions.add(() -> selectSource(context, media, refresh));
        labels.add(context.getString(R.string.study_offset, StudySettings.offset(context, id)));
        actions.add(() -> offset(context, media, refresh));
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (requested(prefs, media)) {
            labels.add(context.getString(R.string.study_pending_download));
            actions.add(() -> {
                prefs.edit().remove(pending(id)).remove(pending(id) + ".until").remove(pending(id) + ".model").apply();
                Toast.makeText(context, R.string.study_pending_cancelled, Toast.LENGTH_SHORT).show();
            });
        } else if (LocalAsrWork.canGenerate(media)) {
            labels.add(context.getString(local ? R.string.study_regenerate : R.string.study_generate));
            actions.add(() -> generate(context, Collections.singletonList(media), local, refresh));
        } else if (!media.isDownloaded() && media.getDownloadUrl() != null && LocalAsrWork.supported()) {
            labels.add(context.getString(R.string.study_download_episode));
            actions.add(() -> new DownloadActionButton(media.getItem()).onClick(context));
        }
        if (media.hasTranscript() || local) {
            labels.add(context.getString(R.string.study_prepare_translation));
            actions.add(() -> EpisodeTranslation.show(context, media));
        }
        if (local || prefs.contains("prefStudyTranslationTask." + id)
                || prefs.contains("prefStudyGenerationTask." + id) || EpisodeTranslation.ready(context, media)) {
            labels.add(context.getString(R.string.study_delete_track));
            actions.add(() -> delete(context, media, refresh));
        }
        labels.add(context.getString(R.string.study_notebook));
        actions.add(() -> StudyNotebook.show(context, media.getItem().getFeedId()));
        labels.add(context.getString(R.string.study_storage));
        actions.add(() -> manage(context, refresh));
        labels.add(context.getString(R.string.pref_learning_ai_title));
        actions.add(() -> LearningAiDialog.show(context, refresh, refresh));
        new MaterialAlertDialogBuilder(context).setTitle(R.string.study_tools)
                .setItems(labels.toArray(new String[0]), (d, i) -> actions.get(i).run())
                .setNegativeButton(R.string.close_label, null).show();
    }

    private static String sourceName(Context context, long id) {
        String[] names = context.getResources().getStringArray(R.array.study_sources);
        return names[StudySettings.source(context, id)];
    }

    private static void selectSource(Context context, FeedMedia media, Runnable refresh) {
        long id = media.getId();
        new MaterialAlertDialogBuilder(context).setTitle(R.string.study_select_source)
                .setSingleChoiceItems(R.array.study_sources, StudySettings.source(context, id), (dialog, which) -> {
                    if (which == StudySettings.PUBLISHER && !media.hasTranscript()) {
                        Toast.makeText(context, R.string.no_transcript_label, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (which == StudySettings.GENERATED && !GeneratedTranscriptStore.has(context, media)) {
                        if (LocalAsrWork.canGenerate(media)) {
                            dialog.dismiss();
                            generate(context, Collections.singletonList(media), false, refresh);
                        } else {
                            Toast.makeText(context, R.string.study_download_episode, Toast.LENGTH_SHORT).show();
                        }
                        return;
                    }
                    dialog.dismiss();
                    StudySettings.select(context, id, which);
                    changed(media);
                    refresh.run();
                }).setNegativeButton(R.string.cancel_label, null).show();
    }

    private static void offset(Context context, FeedMedia media, Runnable refresh) {
        EditText ms = new EditText(context);
        ms.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        ms.setText(Long.toString(StudySettings.offset(context, media.getId())));
        ms.selectAll();
        AlertDialog dialog = new MaterialAlertDialogBuilder(context).setTitle(R.string.study_offset_title)
                .setMessage(R.string.study_offset_help).setView(ms)
                .setNegativeButton(R.string.cancel_label, null).setPositiveButton(R.string.pref_learning_ai_save, null)
                .setNeutralButton(R.string.reset, (d, w) -> {
                    StudySettings.setOffset(context, media.getId(), 0);
                    changed(media);
                    refresh.run();
                }).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                int value = Integer.parseInt(ms.getText().toString());
                if (value >= -600000 && value <= 600000) {
                    StudySettings.setOffset(context, media.getId(), value);
                    dialog.dismiss();
                    changed(media);
                    refresh.run();
                    return;
                }
            } catch (NumberFormatException ignored) {
            }
            ms.setError(context.getString(R.string.study_offset_help));
        });
    }

    public static void batch(Context context, List<FeedItem> items) {
        List<FeedMedia> audio = new ArrayList<>();
        List<FeedMedia> transcripts = new ArrayList<>();
        for (FeedItem item : items) {
            FeedMedia media = item.getMedia();
            if (media == null || media.getId() <= 0) {
                continue;
            }
            if (LocalAsrWork.canGenerate(media) || (!media.isDownloaded() && media.getDownloadUrl() != null
                    && LocalAsrWork.supported() && media.getMediaType() == MediaType.AUDIO)) {
                audio.add(media);
            }
            if (media.hasTranscript() || GeneratedTranscriptStore.has(context, media)) {
                transcripts.add(media);
            }
        }
        AlertDialog dialog = new MaterialAlertDialogBuilder(context).setTitle(R.string.study_tools)
                .setMessage(context.getString(R.string.study_batch, audio.size(), transcripts.size()))
                .setPositiveButton(R.string.study_generate, (d, w) -> generate(context, audio, false, () -> { }))
                .setNeutralButton(R.string.study_prepare_translation, (d, w) -> EpisodeTranslation.show(context, transcripts))
                .setNegativeButton(R.string.cancel_label, null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!audio.isEmpty());
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(!transcripts.isEmpty());
    }

    static void generate(Context context, List<FeedMedia> episodes, boolean force, Runnable refresh) {
        Variant variant = LocalAsrWork.selectedModel(context);
        boolean download = !LocalAsrWork.modelReady(context, variant);
        int remote = 0;
        for (FeedMedia media : episodes) {
            if (!media.localFileAvailable()) {
                remote++;
            }
        }
        String message = context.getString(R.string.study_batch_confirm, episodes.size(), remote);
        if (download) {
            message += "\n\n" + variant.downloadNotice(context);
        }
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        new MaterialAlertDialogBuilder(context).setTitle(force ? R.string.study_regenerate : R.string.study_generate)
                .setMessage(message).setNegativeButton(R.string.cancel_label, null)
                .setPositiveButton(R.string.confirm_label, (d, w) -> {
                    for (FeedMedia media : episodes) {
                        if (media.localFileAvailable()) {
                            StudySettings.select(context, media.getId(), StudySettings.GENERATED);
                            LocalAsrWork.start(context, media, variant, download, force,
                                    prefs.getBoolean("prefStudyCharging", false));
                            changed(media);
                        } else {
                            String key = pending(media.getId());
                            prefs.edit().putString(key, requestId(media))
                                    .putString(key + ".model", variant.fileName)
                                    .putLong(key + ".until", System.currentTimeMillis() + TimeUnit.DAYS.toMillis(7))
                                    .apply();
                            DownloadServiceInterface.get().download(context, media.getItem());
                        }
                    }
                    refresh.run();
                    Toast.makeText(context, R.string.queued_label, Toast.LENGTH_SHORT).show();
                }).show();
    }

    static void delete(Context context, FeedMedia media, Runnable refresh) {
        new MaterialAlertDialogBuilder(context).setMessage(R.string.study_delete_confirm)
                .setNegativeButton(R.string.cancel_label, null)
                .setPositiveButton(R.string.delete_label, (d, w) -> Single.fromCallable(() -> {
                    long id = media.getId();
                    boolean success = EpisodeTranslation.delete(context, id, false);
                    success &= LocalAsrWork.deleteTranscript(context, id);
                    StudySettings.select(context, id, StudySettings.AUTO);
                    StudySettings.setBilingual(context, id, false);
                    changed(media);
                    return success;
                }).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                        .subscribe(ok -> {
                            if (!ok) {
                                Toast.makeText(context, R.string.study_manage_failed, Toast.LENGTH_SHORT).show();
                            }
                            refresh.run();
                        }, error -> Toast.makeText(context, R.string.study_manage_failed, Toast.LENGTH_SHORT).show()))
                .show();
    }

    public static void manage(Context context, Runnable refresh) {
        new StudyManager(context).show(refresh);
    }
}
