package de.danoeh.antennapod.playback.service;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import androidx.annotation.RequiresApi;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.MaybeEmitter;

import java.util.Locale;

@RequiresApi(Build.VERSION_CODES.O)
final class HeadsetSpeech extends UtteranceProgressListener {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final MaybeEmitter<Boolean> result;
    private AudioFocusRequest focus;
    private TextToSpeech speech;

    private HeadsetSpeech(Context context, MaybeEmitter<Boolean> result) {
        audio = context.getSystemService(AudioManager.class);
        this.result = result;
    }

    static Maybe<Boolean> read(Context context, String text) {
        return Maybe.create(result -> {
            HeadsetSpeech reader = new HeadsetSpeech(context, result);
            result.setCancellable(reader::release);
            reader.initialize(context, text);
        });
    }

    private void initialize(Context context, String text) {
        try {
            speech = new TextToSpeech(context, status -> main.post(() -> speak(status, text)));
        } catch (RuntimeException unavailable) {
            result.onSuccess(false);
        }
    }

    private void speak(int status, String text) {
        if (result.isDisposed()) {
            return;
        }
        try {
            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build();
            if (status != TextToSpeech.SUCCESS || audio == null
                    || speech.setLanguage(Locale.SIMPLIFIED_CHINESE) < TextToSpeech.LANG_AVAILABLE
                    || speech.setAudioAttributes(attributes) != TextToSpeech.SUCCESS
                    || speech.setOnUtteranceProgressListener(this) != TextToSpeech.SUCCESS
                    || !requestFocus(attributes)
                    || speech.speak(text, TextToSpeech.QUEUE_FLUSH, null, "explanation") != TextToSpeech.SUCCESS) {
                result.onSuccess(false);
            }
        } catch (RuntimeException unavailable) {
            result.onSuccess(false);
        }
    }

    private boolean requestFocus(AudioAttributes attributes) {
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0) {
                        result.onSuccess(true);
                    }
                }, main)
                .build();
        return audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    @Override
    public void onStart(String id) {
    }

    @Override
    public void onDone(String id) {
        main.post(() -> result.onSuccess(true));
    }

    @Override
    public void onError(String id) {
        main.post(() -> result.onSuccess(false));
    }

    private void release() {
        if (speech != null) {
            speech.stop();
            speech.shutdown();
        }
        if (focus != null) {
            audio.abandonAudioFocusRequest(focus);
        }
    }
}
