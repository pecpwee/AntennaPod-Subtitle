package de.danoeh.antennapod.event;

import de.danoeh.antennapod.model.feed.FeedMedia;

public record StudyMediaEvent(FeedMedia media, Action action) {
    public enum Action { DOWNLOADED, FILE_REMOVED, EPISODE_REMOVED }
}
