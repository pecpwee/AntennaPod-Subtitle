package de.danoeh.antennapod.playback.service;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRouter;
import android.os.Looper;
import android.os.Process;
import android.view.KeyEvent;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.MediaItem;
import androidx.media3.common.Player;
import androidx.media3.session.MediaSession;
import androidx.preference.PreferenceManager;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import de.danoeh.antennapod.net.common.learning.LearningAi;
import de.danoeh.antennapod.ui.appstartintent.MediaButtonStarter;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import de.danoeh.antennapod.ui.transcript.StudySettings;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
public class HeadsetLearningTest {
    private static final String KEY = "prefLearningHeadset";
    private static final String TRIGGER = "prefLearningHeadsetTrigger";
    private final AudioManager audio = mock(AudioManager.class);
    private final Player player = mock(Player.class);
    private final MediaSession.ControllerInfo caller = mock(MediaSession.ControllerInfo.class);
    private final FeedMedia media = new FeedMedia(new FeedItem(), "https://example.org/audio", 1, "audio/mpeg");
    private HeadsetLearning learning;
    private MockedStatic<LearningAi> ai;
    private MockedStatic<HeadsetSpeech> speech;
    private Context context;
    private SharedPreferences prefs;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        prefs = PreferenceManager.getDefaultSharedPreferences(context);
        prefs.edit().putBoolean(KEY, true).apply();
        when(caller.getUid()).thenReturn(Process.SYSTEM_UID);
        when(player.isPlaying()).thenReturn(true);
        when(player.getPlaybackState()).thenReturn(Player.STATE_READY);
        when(player.getCurrentMediaItem()).thenReturn(new MediaItem.Builder().setMediaId("7").build());
        when(player.getCurrentPosition()).thenReturn(3200L);
        when(player.getDeviceInfo()).thenReturn(new DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_LOCAL).build());
        media.setId(7);
        Transcript cues = new Transcript();
        cues.addSegment(new TranscriptSegment(1000, 2000, "First", null));
        cues.addSegment(new TranscriptSegment(2000, 3000, "Second", null));
        Transcript transcript = new Transcript(cues);
        transcript.addSegment(new TranscriptSegment(1000, 3000, "First Second", null));
        media.setTranscript(transcript);
        RxJavaPlugins.setIoSchedulerHandler(scheduler -> Schedulers.trampoline());
        ai = mockStatic(LearningAi.class);
        ai.when(() -> LearningAi.isConfigured(context)).thenReturn(true);
        ai.when(() -> LearningAi.explain(context, 7, "Second", Collections.emptyList(), Collections.emptyList())).thenReturn("Explanation");
        speech = mockStatic(HeadsetSpeech.class);
        speech.when(() -> HeadsetSpeech.read(context, "Explanation")).thenReturn(Maybe.just(true));
        learning = new HeadsetLearning(context, player, audio);
    }

    @After
    public void tearDown() {
        learning.cancel();
        speech.close();
        ai.close();
        RxJavaPlugins.reset();
    }

    @Test
    public void onlyTheRecentOriginalCueIsExplainedOnceAndPlaybackStaysPaused() {
        assertTrue(previous());
        assertTrue(previous());
        verify(player).pause();
        shadowOf(Looper.getMainLooper()).idle();
        ai.verify(() -> LearningAi.explain(context, 7, "Second", Collections.emptyList(), Collections.emptyList()));
        speech.verify(() -> HeadsetSpeech.read(context, "Explanation"));
        verify(player).removeListener(learning);
        verify(player, never()).play();
    }

    @Test
    public void disabledOrIneligibleKeysDoNotChangePlayback() {
        prefs.edit().remove(KEY).apply();
        assertFalse(previous());
        prefs.edit().putBoolean(KEY, true).apply();
        assertFalse(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), media));
        assertFalse(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_NEXT), media));
        assertFalse(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                .putExtra(MediaButtonStarter.EXTRA_MEDIA_BUTTON_SOURCE, MediaButtonStarter.MEDIA_BUTTON_SOURCE_WIDGET),
                media));
        assertFalse(learning.onMediaButton(caller, new Intent(Intent.ACTION_MEDIA_BUTTON)
                .putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS)),
                media));
        assertFalse(learning.onMediaButton(caller, new Intent(Intent.ACTION_MEDIA_BUTTON)
                .putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(0, 0, KeyEvent.ACTION_DOWN,
                        KeyEvent.KEYCODE_MEDIA_PREVIOUS, 1)), media));
        when(caller.getUid()).thenReturn(Process.myUid(), -1);
        assertFalse(previous());
        assertFalse(previous());
        verify(player, never()).pause();
        ai.verifyNoInteractions();
    }

    @Test
    public void bluetoothTogglePausesAndExplainsButLetsTheNextTapResume() {
        selectBluetoothPause();
        assertFalse(previous());
        assertFalse(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PLAY), media));
        assertTrue(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), media));
        when(player.isPlaying()).thenReturn(false);
        assertFalse(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), media));
        shadowOf(Looper.getMainLooper()).idle();
        verify(player).pause();
        ai.verify(() -> LearningAi.explain(context, 7, "Second", Collections.emptyList(), Collections.emptyList()));
        speech.verify(() -> HeadsetSpeech.read(context, "Explanation"));
        verify(player, never()).play();
    }

    @Test
    public void bluetoothExplicitPauseAndHeadsetHookAreSupported() {
        selectBluetoothPause();
        assertTrue(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PAUSE), media));
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_HEADSETHOOK), media));
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test
    public void pauseModeIgnoresSpeakerWidgetAndInAppEvents() {
        prefs.edit().putString(TRIGGER, "pause").apply();
        assertFalse(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), media));
        selectBluetoothPause();
        assertFalse(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PAUSE)
                .putExtra(MediaButtonStarter.EXTRA_MEDIA_BUTTON_SOURCE, MediaButtonStarter.MEDIA_BUTTON_SOURCE_WIDGET),
                media));
        when(caller.getUid()).thenReturn(Process.myUid());
        assertFalse(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PAUSE), media));
        verify(player, never()).pause();
        ai.verifyNoInteractions();
    }

    @Test
    public void changingTriggerStopsPendingSpeech() {
        selectBluetoothPause();
        AtomicBoolean stopped = new AtomicBoolean();
        speech.when(() -> HeadsetSpeech.read(context, "Explanation"))
                .thenReturn(Maybe.<Boolean>never().doOnDispose(() -> stopped.set(true)));
        assertTrue(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), media));
        shadowOf(Looper.getMainLooper()).idle();
        prefs.edit().putString(TRIGGER, "previous").apply();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(stopped.get());
    }

    @Test
    public void trustedRemoteTransportRespectsDelayAndDoesNotInterceptAppOrUntrustedControls() {
        StudySettings.setOffset(context, 7, 1600);
        assertFalse(learning.onTransport(caller, KeyEvent.KEYCODE_MEDIA_PREVIOUS, media));
        when(caller.isTrusted()).thenReturn(true);
        when(caller.getUid()).thenReturn(Process.myUid());
        assertFalse(learning.onTransport(caller, KeyEvent.KEYCODE_MEDIA_PREVIOUS, media));
        when(caller.getUid()).thenReturn(Process.SYSTEM_UID);
        ai.when(() -> LearningAi.explain(context, 7, "First", Collections.emptyList(), Collections.emptyList()))
                .thenReturn("Explanation");
        assertTrue(learning.onTransport(caller, KeyEvent.KEYCODE_MEDIA_PREVIOUS, media));
        shadowOf(Looper.getMainLooper()).idle();
        ai.verify(() -> LearningAi.explain(context, 7, "First", Collections.emptyList(), Collections.emptyList()));
        speech.verify(() -> HeadsetSpeech.read(context, "Explanation"));
    }

    @Test
    public void legacyRouteRequiresBluetoothToBeSelectedForAudio() {
        MediaRouter router = mock(MediaRouter.class);
        MediaRouter.RouteInfo route = mock(MediaRouter.RouteInfo.class);
        assertFalse(HeadsetLearning.selectedBluetoothRoute(router));
        when(router.getSelectedRoute(MediaRouter.ROUTE_TYPE_LIVE_AUDIO)).thenReturn(route);
        when(route.getDeviceType()).thenReturn(MediaRouter.RouteInfo.DEVICE_TYPE_SPEAKER);
        assertFalse(HeadsetLearning.selectedBluetoothRoute(router));
        when(route.getDeviceType()).thenReturn(MediaRouter.RouteInfo.DEVICE_TYPE_BLUETOOTH);
        assertTrue(HeadsetLearning.selectedBluetoothRoute(router));
    }

    @Test
    public void contextOptionUsesOriginalLinesAroundTheCurrentCue() {
        ai.when(() -> LearningAi.contextEnabled(context)).thenReturn(true);
        ai.when(() -> LearningAi.explain(context, 7, "Second", Collections.singletonList("First"),
                Collections.emptyList())).thenReturn("Explanation");
        assertTrue(previous());
        shadowOf(Looper.getMainLooper()).idle();
        ai.verify(() -> LearningAi.explain(context, 7, "Second", Collections.singletonList("First"),
                Collections.emptyList()));
        speech.verify(() -> HeadsetSpeech.read(context, "Explanation"));
    }

    @Test
    public void onlyBluetoothDirectPauseTriggersLearning() {
        selectBluetoothPause();
        when(caller.isTrusted()).thenReturn(true);
        assertFalse(learning.onTransport(caller, KeyEvent.KEYCODE_MEDIA_PAUSE, media));
        when(caller.getPackageName()).thenReturn("com.android.bluetooth");
        assertTrue(learning.onTransport(caller, KeyEvent.KEYCODE_MEDIA_PAUSE, media));
        shadowOf(Looper.getMainLooper()).idle();
        verify(player).pause();
    }

    @Test
    public void completedDownloadAddsLocalSubtitlesWithoutReplacingStreamingPosition() throws IOException {
        media.setTranscript(null);
        media.setPosition(3200);
        FeedMedia downloaded = new FeedMedia(new FeedItem(), media.getDownloadUrl(), 3, "audio/mpeg");
        downloaded.setId(7);
        File audioFile = new File(context.getCacheDir(), "downloaded.mp3");
        Files.write(audioFile.toPath(), new byte[]{3, 5, 8});
        downloaded.setLocalFileUrl(audioFile.getAbsolutePath());
        downloaded.setDownloaded(true, 5000);
        GeneratedTranscriptStore.write(context, downloaded, GeneratedTranscriptStore.fingerprint(context, downloaded),
                "base", Collections.singletonList(new TranscriptSegment(2100, 3500, "Second", null)), 4000, true);
        assertFalse(previous());
        Media3PlaybackService.updateStudyMedia(media, downloaded);
        assertEquals(3200, media.getPosition());
        assertEquals(5000, media.getDownloadDate());
        assertTrue(previous());
        shadowOf(Looper.getMainLooper()).idle();
        speech.verify(() -> HeadsetSpeech.read(context, "Explanation"));
    }

    private void selectBluetoothPause() {
        prefs.edit().putString(TRIGGER, "pause").apply();
        AudioDeviceInfo headphones = mock(AudioDeviceInfo.class);
        when(headphones.getType()).thenReturn(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP);
        when(audio.getAudioDevicesForAttributes(any())).thenReturn(Collections.singletonList(headphones));
        when(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)).thenReturn(new AudioDeviceInfo[]{headphones});
    }

    @Test
    public void wrongEpisodeCastUnconfiguredOrNoSubtitlesRemainUnchanged() {
        when(player.getDeviceInfo()).thenReturn(new DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE).build(),
                new DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_LOCAL).build());
        assertFalse(previous());
        media.setId(8);
        assertFalse(previous());
        media.setId(7);
        ai.when(() -> LearningAi.isConfigured(context)).thenReturn(false);
        assertFalse(previous());
        media.setTranscript(null);
        ai.when(() -> LearningAi.isConfigured(context)).thenReturn(true);
        assertFalse(previous());
        verify(player, never()).pause();
    }

    @Test
    public void generatedSubtitlesWorkWithoutPublisherAndNeverExplainPastCheckpoint() throws IOException {
        media.setTranscript(null);
        File audioFile = new File(context.getCacheDir(), "lesson.mp3");
        Files.write(audioFile.toPath(), new byte[]{1, 2, 3});
        media.setLocalFileUrl(audioFile.getAbsolutePath());
        String fingerprint = GeneratedTranscriptStore.fingerprint(context, media);
        GeneratedTranscriptStore.write(context, media, fingerprint, "base",
                Collections.singletonList(new TranscriptSegment(2100, 3000, "Second", null)), 3100, false);
        selectBluetoothPause();
        when(player.getCurrentPosition()).thenReturn(3100L);
        assertTrue(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PAUSE), media));
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(context.getString(R.string.study_not_ready), ShadowToast.getTextOfLatestToast());
        ai.verify(() -> LearningAi.explain(context, 7, "Second", Collections.emptyList(), Collections.emptyList()), never());
        when(player.getCurrentPosition()).thenReturn(2900L);
        assertTrue(learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PAUSE), media));
        shadowOf(Looper.getMainLooper()).idle();
        ai.verify(() -> LearningAi.explain(context, 7, "Second", Collections.emptyList(), Collections.emptyList()));
        speech.verify(() -> HeadsetSpeech.read(context, "Explanation"));
        assertFalse(media.hasTranscript());
        assertNull(media.getTranscript());
    }

    @Test
    public void noFutureOrStaleSubtitleIsSent() {
        when(player.getCurrentPosition()).thenReturn(500L, 9000L);
        assertTrue(previous());
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(previous());
        shadowOf(Looper.getMainLooper()).idle();
        ai.verify(() -> LearningAi.explain(context, 7, "Second", Collections.emptyList(), Collections.emptyList()), never());
        ai.verify(() -> LearningAi.explain(context, 7, "First", Collections.emptyList(), Collections.emptyList()), never());
        speech.verifyNoInteractions();
        assertEquals(context.getString(R.string.learning_headset_no_cue), ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void resumingBeforeTheAiTaskCancelsIt() {
        TestScheduler tasks = new TestScheduler();
        RxJavaPlugins.setIoSchedulerHandler(scheduler -> tasks);
        assertTrue(previous());
        tasks.triggerActions();
        shadowOf(Looper.getMainLooper()).idle();
        when(player.getPlayWhenReady()).thenReturn(true);
        learning.onEvents(player, mock(Player.Events.class));
        tasks.triggerActions();
        shadowOf(Looper.getMainLooper()).idle();
        ai.verify(() -> LearningAi.explain(context, 7, "Second", Collections.emptyList(), Collections.emptyList()), never());
        speech.verifyNoInteractions();
    }

    @Test
    public void disconnectAndSwitchingOffStopSpeech() {
        AtomicBoolean stopped = new AtomicBoolean();
        speech.when(() -> HeadsetSpeech.read(context, "Explanation"))
                .thenReturn(Maybe.<Boolean>never().doOnDispose(() -> stopped.set(true)));
        assertTrue(previous());
        shadowOf(Looper.getMainLooper()).idle();
        context.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(stopped.getAndSet(false));
        assertTrue(previous());
        shadowOf(Looper.getMainLooper()).idle();
        prefs.edit().putBoolean(KEY, false).apply();
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(stopped.get());
    }

    @Test
    public void errorsAreVisibleAndNeverRestartPlayback() {
        ai.when(() -> LearningAi.explain(context, 7, "Second", Collections.emptyList(), Collections.emptyList())).thenThrow(new IOException()).thenReturn("Explanation");
        speech.when(() -> HeadsetSpeech.read(context, "Explanation")).thenReturn(Maybe.just(false));
        assertTrue(previous());
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(context.getString(R.string.learning_headset_error), ShadowToast.getTextOfLatestToast());
        assertTrue(previous());
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(context.getString(R.string.learning_headset_voice_error), ShadowToast.getTextOfLatestToast());
        verify(player, never()).play();
    }

    private boolean previous() {
        return learning.onMediaButton(caller, button(KeyEvent.KEYCODE_MEDIA_PREVIOUS), media);
    }

    private Intent button(int code) {
        return new Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT,
                new KeyEvent(KeyEvent.ACTION_DOWN, code));
    }
}
