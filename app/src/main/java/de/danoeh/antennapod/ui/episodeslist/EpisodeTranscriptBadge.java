package de.danoeh.antennapod.ui.episodeslist;

import android.view.View;
import android.widget.ImageView;
import androidx.annotation.Nullable;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.ui.transcript.GeneratedTranscriptStore;
import de.danoeh.antennapod.ui.screen.playback.audio.EpisodeTranslation;

final class EpisodeTranscriptBadge {
    private EpisodeTranscriptBadge() {
    }

    static void bind(ImageView badge, @Nullable FeedItem item) {
        boolean timed = item != null && item.hasTranscript();
        boolean bilingual = item != null && item.getMedia() != null
                && EpisodeTranslation.ready(badge.getContext(), item.getMedia());
        boolean generated = !timed && item != null && GeneratedTranscriptStore.has(badge.getContext(), item.getMedia());
        if (!timed && !generated && (item == null || !item.hasPlainTranscript())) {
            badge.setVisibility(View.GONE);
            badge.setContentDescription(null);
            badge.setImageDrawable(null);
            return;
        }
        badge.setImageResource(timed || generated ? R.drawable.ic_episode_captions : R.drawable.ic_episode_transcript);
        int label = timed ? R.string.episode_timed_captions : R.string.episode_plain_transcript;
        badge.setContentDescription(badge.getContext().getString(bilingual ? R.string.study_offline_ready
                : generated ? R.string.episode_transcript_badge_generated : label));
        if (bilingual) {
            badge.setImageResource(R.drawable.ic_bilingual_ready);
        }
        badge.setVisibility(View.VISIBLE);
    }
}
