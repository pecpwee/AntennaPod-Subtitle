package de.danoeh.antennapod.playback.service;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRouter;
import android.os.Build;
import android.os.Process;
import android.view.KeyEvent;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.session.MediaSession;
import androidx.preference.PreferenceManager;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.net.common.learning.LearningAi;
import de.danoeh.antennapod.ui.appstartintent.MediaButtonStarter;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import de.danoeh.antennapod.ui.transcript.StudySettings;
import de.danoeh.antennapod.ui.transcript.TranscriptUtils;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

final class HeadsetLearning implements Player.Listener, SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String ENABLED = "prefLearningHeadset";
    private static final String TRIGGER = "prefLearningHeadsetTrigger";
    private static final String PREVIOUS = "previous";
    private static final String PAUSE = "pause";
    private final Context context;
    private final AudioManager audioManager;
    private final Player player;
    private final SharedPreferences preferences;
    private Disposable request;
    private boolean pausing;
    private final BroadcastReceiver disconnect = new BroadcastReceiver() {
        @Override
        public void onReceive(Context receiverContext, Intent intent) {
            cancel();
        }
    };

    HeadsetLearning(Context context, Player player) {
        this(context, player, context.getApplicationContext().getSystemService(AudioManager.class));
    }

    HeadsetLearning(Context context, Player player, AudioManager audioManager) {
        this.context = context.getApplicationContext();
        this.player = player;
        this.audioManager = audioManager;
        preferences = PreferenceManager.getDefaultSharedPreferences(this.context);
    }

    boolean onMediaButton(MediaSession.ControllerInfo controller, Intent intent, @Nullable FeedMedia media) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !preferences.getBoolean(ENABLED, false)
                || !Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())
                || intent.hasExtra(MediaButtonStarter.EXTRA_MEDIA_BUTTON_SOURCE)) {
            return false;
        }
        KeyEvent key = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_KEY_EVENT, KeyEvent.class);
        if (key == null || key.getAction() != KeyEvent.ACTION_DOWN || key.getRepeatCount() != 0
                || key.isCanceled() || !isSystemButton(controller)) {
            return false;
        }
        return trigger(key.getKeyCode(), media);
    }

    boolean onTransport(@Nullable MediaSession.ControllerInfo controller, int code, @Nullable FeedMedia media) {
        if (pausing || Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !preferences.getBoolean(ENABLED, false)
                || controller == null || controller.getUid() == Process.myUid()
                || !controller.isTrusted() || controller.getUid() < 0
                || (isPauseKey(code) && !"com.android.bluetooth".equals(controller.getPackageName()))) {
            return false;
        }
        return trigger(code, media);
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private boolean trigger(int code, @Nullable FeedMedia media) {
        boolean pauseTrigger = usesPauseTrigger();
        if (pauseTrigger ? (!isPauseKey(code) || !player.isPlaying() || !hasBluetoothMediaOutput())
                : code != KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
            return false;
        }
        if (request != null && !request.isDisposed()) {
            return true;
        }
        if (media == null || !player.isPlaying() || !matches(media)
                || (!media.hasTranscript() && media.getTranscript() == null
                && !GeneratedTranscriptStore.has(context, media)) || !LearningAi.isConfigured(context)) {
            return false;
        }
        long position = player.getCurrentPosition() - StudySettings.offset(context, media.getId());
        pausing = true;
        try {
            player.pause();
        } finally {
            pausing = false;
        }
        if (!player.getPlayWhenReady()) {
            explain(media, position, pauseTrigger);
        }
        return true;
    }

    private boolean usesPauseTrigger() {
        return PAUSE.equals(preferences.getString(TRIGGER, PREVIOUS));
    }

    private static boolean isPauseKey(int code) {
        return code == KeyEvent.KEYCODE_MEDIA_PAUSE || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                || code == KeyEvent.KEYCODE_HEADSETHOOK;
    }

    private boolean hasBluetoothMediaOutput() {
        if (audioManager == null) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AudioAttributes media = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
            return audioManager.getAudioDevicesForAttributes(media).stream().anyMatch(HeadsetLearning::isBluetoothMedia);
        }
        return selectedBluetoothRoute(context.getSystemService(MediaRouter.class));
    }

    static boolean selectedBluetoothRoute(MediaRouter router) {
        MediaRouter.RouteInfo route = router == null ? null : router.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO);
        return route != null && route.getDeviceType() == MediaRouter.RouteInfo.DEVICE_TYPE_BLUETOOTH;
    }

    private static boolean isBluetoothMedia(AudioDeviceInfo output) {
        int type = output.getType();
        return type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLE_HEADSET
                || type == AudioDeviceInfo.TYPE_BLE_SPEAKER || type == AudioDeviceInfo.TYPE_HEARING_AID;
    }

    private boolean isSystemButton(MediaSession.ControllerInfo controller) {
        int uid = controller.getUid();
        return controller.getControllerVersion() == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION
                && uid >= 0 && uid != Process.myUid()
                && (uid == Process.SYSTEM_UID || context.checkPermission(Manifest.permission.MEDIA_CONTENT_CONTROL,
                        -1, uid) == PackageManager.PERMISSION_GRANTED);
    }

    private boolean matches(FeedMedia media) {
        MediaItem current = player.getCurrentMediaItem();
        return current != null && current.mediaId.equals(String.valueOf(media.getId()))
                && player.getDeviceInfo().playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL;
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private void explain(FeedMedia media, long position, boolean pauseTrigger) {
        ContextCompat.registerReceiver(context, disconnect, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED);
        player.addListener(this);
        preferences.registerOnSharedPreferenceChangeListener(this);
        request = background(() -> TranscriptUtils.loadForStudy(context, media, false))
                .<Boolean>flatMap(transcript -> {
                    if (!stillPaused(media, pauseTrigger)) {
                        return Maybe.empty();
                    }
                    if (StudySettings.beyondCoverage(transcript, position)) {
                        show(R.string.study_not_ready);
                        return Maybe.just(true);
                    }
                    Transcript cues = transcript.getCues();
                    int index = StudySettings.recent(transcript, position);
                    if (index < 0) {
                        return Maybe.empty();
                    }
                    return background(() -> StudySettings.explain(context, media.getId(), cues, index))
                            .flatMap(text -> stillPaused(media, pauseTrigger)
                                    ? HeadsetSpeech.read(context, text) : Maybe.empty());
                })
                .timeout(90, TimeUnit.SECONDS, AndroidSchedulers.mainThread())
                .doFinally(this::detach)
                .subscribe(success -> {
                    if (!success) {
                        show(R.string.learning_headset_voice_error);
                    }
                }, error -> show(R.string.learning_headset_error), () -> {
                    if (stillPaused(media, pauseTrigger)) {
                        show(R.string.learning_headset_no_cue);
                    }
                });
    }

    private static <T> Maybe<T> background(Callable<T> task) {
        return Maybe.<T>create(emitter -> {
            try {
                T result = task.call();
                if (result == null) {
                    throw new IOException();
                }
                emitter.onSuccess(result);
            } catch (Exception error) {
                emitter.tryOnError(error);
            }
        }).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread());
    }

    private boolean stillPaused(FeedMedia media, boolean pauseTrigger) {
        return matches(media) && !player.getPlayWhenReady()
                && preferences.getBoolean(ENABLED, false) && pauseTrigger == usesPauseTrigger()
                && (!pauseTrigger || hasBluetoothMediaOutput()) && LearningAi.isConfigured(context);
    }

    @Override
    public void onEvents(@NonNull Player source, @NonNull Player.Events events) {
        if (source.getPlayWhenReady() || source.getPlaybackState() == Player.STATE_IDLE
                || source.getPlaybackState() == Player.STATE_ENDED || events.containsAny(
                Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_DEVICE_INFO_CHANGED, Player.EVENT_PLAYER_ERROR)) {
            cancel();
        }
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, @Nullable String key) {
        if (TRIGGER.equals(key) || !prefs.getBoolean(ENABLED, false)) {
            cancel();
        }
    }

    void cancel() {
        if (request != null) {
            request.dispose();
        }
    }

    private void detach() {
        preferences.unregisterOnSharedPreferenceChangeListener(this);
        player.removeListener(this);
        context.unregisterReceiver(disconnect);
        request = null;
    }

    private void show(int message) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show();
    }
}
