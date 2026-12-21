package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.ComponentName;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.LayoutInflater;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.media3.common.C;
import androidx.media3.common.DeviceInfo;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.common.util.concurrent.ListenableFuture;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.databinding.StudyPanelBinding;
import de.danoeh.antennapod.databinding.StudyPracticeBinding;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import de.danoeh.antennapod.playback.base.MediaItemAdapter;
import de.danoeh.antennapod.playback.service.Media3PlaybackService;
import de.danoeh.antennapod.storage.preferences.PlaybackPreferences;

import java.util.AbstractList;
import java.util.Objects;
import java.util.concurrent.ExecutionException;

final class StudyPractice implements Player.Listener {
    private static final int[] REPEATS = {1, 2, 3, 5, -1};
    private static final int[] GAPS_MS = {0, 1000, 2000, 3000};
    private static final float SLOW_SPEED = 0.8f;
    private static final long SEEK_TOLERANCE_MS = 100;
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable clock = this::tick;
    private final Runnable resume = this::resumeAfterGap;
    private FeedMedia media;
    private MediaController panelController;
    private Transcript cues;
    private long offsetMs;
    private AlertDialog dialog;
    private ListenableFuture<MediaController> future;
    private MediaController controller;
    private PlaybackParameters originalParameters;
    private PlaybackParameters practiceParameters;
    private int activeIndex = -1;
    private int activeEnd = -1;
    private int repeatSelection = 1;
    private int gapSelection;
    private boolean pauseAtEnd = true;
    private boolean slow;
    private int remaining;
    private int gapMs;
    private boolean stopAfterCue;
    private boolean slowCue;
    private boolean waiting;
    private boolean finishing;
    private boolean starting;
    private boolean loadingEpisode;
    private boolean seekPending;
    private long seekDeadlineMs;
    private long startMs;
    private long endMs;

    StudyPractice(StudyPanelBinding binding) {
        context = binding.getRoot().getContext();
    }

    void bind(FeedMedia episode, MediaController player, Transcript transcript, long offset) {
        if (media != null && (episode == null || episode.getId() != media.getId()
                || offsetMs != offset || !sameCue(cues, transcript, activeIndex)
                || !sameCue(cues, transcript, activeEnd))) {
            stop();
        }
        media = episode;
        panelController = player;
        cues = transcript;
        offsetMs = offset;
    }

    private static boolean sameCue(Transcript before, Transcript after, int index) {
        if (before == after || index < 0) {
            return true;
        }
        if (before == null || after == null || index >= before.getSegmentCount() || index >= after.getSegmentCount()) {
            return false;
        }
        TranscriptSegment a = before.getSegmentAt(index);
        TranscriptSegment b = after.getSegmentAt(index);
        return a.getStartTime() == b.getStartTime() && a.getEndTime() == b.getEndTime()
                && Objects.equals(a.getWords(), b.getWords());
    }

    void show(int selectedIndex) {
        if (!isCurrent() || cues == null || cues.getSegmentCount() == 0) {
            return;
        }
        if (dialog != null) {
            dialog.dismiss();
        }
        int index = activeIndex >= 0 ? activeIndex : Math.max(0, Math.min(selectedIndex, cues.getSegmentCount() - 1));
        StudyPracticeBinding fields = StudyPracticeBinding.inflate(LayoutInflater.from(context));
        fields.sentence.setText(cues.getSegmentAt(index).getWords());
        fields.previous.setEnabled(index > 0);
        fields.next.setEnabled(index + 1 < cues.getSegmentCount());
        fields.previous.setOnClickListener(v -> playRange(index - 1, index - 1, false));
        fields.replay.setOnClickListener(v -> playRange(index, index, false));
        fields.next.setOnClickListener(v -> playRange(index + 1, index + 1, false));
        Transcript choices = cues;
        ArrayAdapter<String> range = new ArrayAdapter<>(context, android.R.layout.simple_spinner_item,
                new AbstractList<String>() {
                    @Override
                    public int size() {
                        return choices.getSegmentCount() - index;
                    }

                    @Override
                    public String get(int position) {
                        if (position == 0) {
                            return context.getString(R.string.study_practice_current);
                        }
                        return choices.getSegmentAt(index + position).getWords();
                    }
                });
        range.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        fields.lastSentence.setAdapter(range);
        fields.lastSentence.setSelection(Math.max(0, activeEnd - index));
        setup(fields.repeats, R.array.study_practice_repeat_options, repeatSelection);
        setup(fields.gap, R.array.study_practice_gap_options, gapSelection);
        fields.pauseAtEnd.setChecked(pauseAtEnd);
        fields.slow.setChecked(slow);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.study_practice)
                .setView(fields.getRoot())
                .setPositiveButton(R.string.study_practice_start, (d, which) -> {
                    repeatSelection = fields.repeats.getSelectedItemPosition();
                    gapSelection = fields.gap.getSelectedItemPosition();
                    pauseAtEnd = fields.pauseAtEnd.isChecked();
                    slow = fields.slow.isChecked();
                    playRange(index, index + fields.lastSentence.getSelectedItemPosition(), true);
                })
                .setNegativeButton(R.string.close_label, null);
        if (activeIndex >= 0) {
            builder.setNeutralButton(R.string.study_practice_stop, (d, which) -> endPractice());
        }
        AlertDialog practiceDialog = builder.show();
        dialog = practiceDialog;
        practiceDialog.setOnDismissListener(ignored -> {
            if (dialog == practiceDialog) {
                dialog = null;
            }
        });
    }

    private void setup(Spinner field, int options, int selection) {
        ArrayAdapter<CharSequence> adapter = ArrayAdapter.createFromResource(context, options,
                android.R.layout.simple_spinner_item);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        field.setAdapter(adapter);
        field.setSelection(selection);
    }

    private void playRange(int index, int last, boolean practice) {
        if (dialog != null) {
            dialog.dismiss();
        }
        if (!isCurrent() || cues == null || index < 0 || last < index || last >= cues.getSegmentCount()) {
            return;
        }
        if (panelController != null
                && panelController.getDeviceInfo().playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) {
            unavailable();
            return;
        }
        endPractice();
        TranscriptSegment cue = cues.getSegmentAt(index);
        startMs = Math.max(0L, cue.getStartTime() + offsetMs);
        endMs = cue.getEndTime() + offsetMs;
        for (int i = index + 1; i <= last; i++) {
            endMs = Math.max(endMs, cues.getSegmentAt(i).getEndTime() + offsetMs);
        }
        if (endMs <= startMs) {
            unavailable();
            return;
        }
        activeIndex = index;
        activeEnd = last;
        remaining = practice ? REPEATS[repeatSelection] : 1;
        gapMs = practice ? GAPS_MS[gapSelection] : 0;
        stopAfterCue = practice && pauseAtEnd;
        slowCue = practice && slow;
        starting = true;
        SessionToken session = new SessionToken(context, new ComponentName(context, Media3PlaybackService.class));
        ListenableFuture<MediaController> connection = new MediaController.Builder(context, session)
                .setListener(new MediaController.Listener() {
                    @Override
                    public void onDisconnected(@NonNull MediaController player) {
                        if (controller == player) {
                            endPractice();
                        }
                    }
                }).buildAsync();
        future = connection;
        connection.addListener(() -> connected(connection), main::post);
    }

    private void connected(ListenableFuture<MediaController> connection) {
        if (future != connection) {
            return;
        }
        try {
            controller = connection.get();
        } catch (ExecutionException failure) {
            unavailable();
            return;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            unavailable();
            return;
        }
        if (!isCurrent() || controller.getDeviceInfo().playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE) {
            unavailable();
            return;
        }
        controller.addListener(this);
        MediaController player = controller;
        if (player.getCurrentMediaItem() == null && player.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM)) {
            loadingEpisode = true;
            seekDeadlineMs = SystemClock.uptimeMillis() + 30_000L;
            player.setMediaItem(MediaItemAdapter.fromMediaIdStub(media.getId()), startMs);
            player.prepare();
        }
        if (!loadingEpisode || player.getPlaybackState() == Player.STATE_READY) {
            beginPlayback();
        } else if (starting) {
            main.postDelayed(clock, 30_000L);
        }
    }

    private void beginPlayback() {
        if (controller == null || !starting) {
            return;
        }
        loadingEpisode = false;
        main.removeCallbacks(clock);
        if (!isLocalEpisode(controller) || !controller.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                || !controller.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
            unavailable();
            return;
        }
        long duration = controller.getDuration();
        if (duration != C.TIME_UNSET) {
            endMs = Math.min(endMs, duration);
        }
        if (endMs <= startMs) {
            unavailable();
            return;
        }
        if (slowCue && controller.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
            originalParameters = controller.getPlaybackParameters();
            if (originalParameters.speed > SLOW_SPEED) {
                practiceParameters = originalParameters.withSpeed(SLOW_SPEED);
                controller.setPlaybackParameters(practiceParameters);
            }
        }
        starting = false;
        seekAndPlay();
        if (!stopAfterCue && gapMs == 0 && remaining == 1 && practiceParameters == null) {
            endPractice();
        }
    }

    private void seekAndPlay() {
        seekPending = true;
        seekDeadlineMs = SystemClock.uptimeMillis() + 5_000L;
        controller.play();
        if (controller == null) {
            return;
        }
        controller.seekTo(startMs);
        schedule(20L);
    }

    void position(long rawMs) {
        if (controller != null && !starting && rawMs >= endMs) {
            tick();
        }
    }

    private void tick() {
        if (controller == null || waiting) {
            return;
        }
        if (starting) {
            if (SystemClock.uptimeMillis() >= seekDeadlineMs) {
                unavailable();
            }
            return;
        }
        if (!isCurrent() || !isLocalEpisode(controller)) {
            endPractice();
            return;
        }
        long position = controller.getCurrentPosition();
        if (seekPending) {
            if (Math.abs(position - startMs) <= SEEK_TOLERANCE_MS
                    || (position > startMs && position < endMs)) {
                seekPending = false;
            } else if (SystemClock.uptimeMillis() >= seekDeadlineMs) {
                endPractice();
                return;
            }
        }
        if (!controller.getPlayWhenReady()) {
            endPractice();
        } else if (!seekPending && position >= endMs) {
            completePass();
        } else if (controller.isPlaying()) {
            long delay = (long) ((endMs - position) / controller.getPlaybackParameters().speed);
            schedule(Math.max(12L, Math.min(100L, delay)));
        } else {
            schedule(100L);
        }
    }

    private void completePass() {
        if (remaining > 0 && --remaining == 0) {
            if (stopAfterCue) {
                controller.pause();
                endPractice();
            } else if (gapMs > 0) {
                finishing = true;
                pauseForGap();
            } else {
                endPractice();
            }
        } else if (gapMs > 0) {
            pauseForGap();
        } else {
            seekAndPlay();
        }
    }

    private void pauseForGap() {
        waiting = true;
        controller.pause();
        main.postDelayed(resume, gapMs);
    }

    private void resumeAfterGap() {
        if (controller != null && waiting && isCurrent() && isLocalEpisode(controller)) {
            waiting = false;
            if (finishing) {
                MediaController player = controller;
                seekPending = true;
                long position = player.getCurrentPosition();
                player.play();
                player.seekTo(position);
                endPractice();
            } else {
                seekAndPlay();
            }
        } else {
            endPractice();
        }
    }

    private void schedule(long delay) {
        main.removeCallbacks(clock);
        main.postDelayed(clock, delay);
    }

    @Override
    public void onPositionDiscontinuity(@NonNull Player.PositionInfo oldPosition,
                                        @NonNull Player.PositionInfo newPosition, int reason) {
        if (controller == null || starting || reason != Player.DISCONTINUITY_REASON_SEEK) {
            return;
        }
        if (seekPending && Math.abs(newPosition.positionMs - startMs) <= SEEK_TOLERANCE_MS) {
            seekPending = false;
        } else if (waiting || (!seekPending && newPosition.positionMs != startMs)) {
            endPractice();
        }
    }

    @Override
    public void onEvents(@NonNull Player player, @NonNull Player.Events events) {
        if (player != controller || starting && !loadingEpisode) {
            return;
        }
        if (starting) {
            if (player.getPlayerError() != null) {
                unavailable();
            } else if (player.getPlaybackState() == Player.STATE_READY) {
                beginPlayback();
            }
            return;
        }
        if (!isLocalEpisode(player) || player.getPlayerError() != null || player.getPlaybackState() == Player.STATE_IDLE
                || player.getPlaybackState() == Player.STATE_ENDED
                || (waiting && player.getPlayWhenReady())
                || (!waiting && !seekPending && !player.getPlayWhenReady())) {
            endPractice();
        } else if (player.isPlaying()) {
            schedule(12L);
        }
    }

    void stop() {
        if (dialog != null) {
            dialog.dismiss();
        }
        endPractice();
        media = null;
        cues = null;
        panelController = null;
    }

    private void endPractice() {
        main.removeCallbacks(clock);
        main.removeCallbacks(resume);
        MediaController player = controller;
        controller = null;
        if (player != null) {
            player.removeListener(this);
            if (practiceParameters != null && isLocalEpisode(player)
                    && player.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)
                    && player.getPlaybackParameters().equals(practiceParameters)) {
                player.setPlaybackParameters(originalParameters);
            }
        }
        if (future != null) {
            MediaController.releaseFuture(future);
            future = null;
        }
        activeIndex = -1;
        activeEnd = -1;
        originalParameters = null;
        practiceParameters = null;
        waiting = false;
        finishing = false;
        starting = false;
        loadingEpisode = false;
        seekPending = false;
    }

    private boolean isLocalEpisode(Player player) {
        MediaItem item = player.getCurrentMediaItem();
        return media != null && item != null && item.mediaId.equals(String.valueOf(media.getId()))
                && player.getDeviceInfo().playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL;
    }

    private boolean isCurrent() {
        return media != null && media.getId() == PlaybackPreferences.getCurrentlyPlayingFeedMediaId();
    }

    private void unavailable() {
        endPractice();
        Toast.makeText(context, R.string.study_practice_unavailable, Toast.LENGTH_SHORT).show();
    }
}
