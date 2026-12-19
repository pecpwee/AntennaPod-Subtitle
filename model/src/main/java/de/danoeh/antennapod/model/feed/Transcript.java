package de.danoeh.antennapod.model.feed;

import java.util.ArrayList;
import java.util.Set;

public class Transcript {
    private static final long RECENT_GRACE_MS = 5000L;
    private Set<String> speakers;
    private final ArrayList<TranscriptSegment> segments = new ArrayList<>();
    private final Transcript cues;
    private long longestDuration;

    public Transcript() {
        this(null);
    }

    public Transcript(Transcript cues) {
        this.cues = cues;
    }

    public Transcript getCues() {
        return cues == null ? this : cues;
    }

    public void addSegment(TranscriptSegment segment) {
        if ((!segments.isEmpty() && segments.get(segments.size() - 1).getStartTime() >= segment.getStartTime())) {
            throw new IllegalArgumentException("Segments must be added in sorted order");
        }
        segments.add(segment);
        longestDuration = Math.max(longestDuration, segment.getEndTime() - segment.getStartTime());
    }

    public int findActiveSegmentIndex(long positionMs) {
        return findSegmentIndex(positionMs, 0L);
    }

    public int findRecentSegmentIndex(long positionMs) {
        return findSegmentIndex(positionMs, RECENT_GRACE_MS);
    }

    private int findSegmentIndex(long positionMs, long graceMs) {
        if (segments.isEmpty() || positionMs < segments.get(0).getStartTime()) {
            return -1;
        }
        int recent = -1;
        for (int i = findSegmentIndexBefore(positionMs); i >= 0; i--) {
            TranscriptSegment segment = segments.get(i);
            long start = segment.getStartTime();
            long end = segment.getEndTime();
            if (start < 0 || positionMs - start - longestDuration > graceMs) {
                break;
            }
            if (end <= start || segment.getWords() == null || segment.getWords().trim().isEmpty()) {
                continue;
            }
            if (positionMs < end) {
                return i;
            }
            if (graceMs > 0 && positionMs - end <= graceMs
                    && (recent < 0 || end > segments.get(recent).getEndTime())) {
                recent = i;
            }
        }
        return recent;
    }

    public int findSegmentIndexBefore(long time) {
        int a = 0;
        int b = segments.size() - 1;
        while (a < b) {
            int pivot = (a + b + 1) / 2;
            if (segments.get(pivot).getStartTime() > time) {
                b = pivot - 1;
            } else {
                a = pivot;
            }
        }
        return a;
    }

    public TranscriptSegment getSegmentAt(int index) {
        return segments.get(index);
    }

    public TranscriptSegment getSegmentAtTime(long time) {
        return getSegmentAt(findSegmentIndexBefore(time));
    }

    public Set<String> getSpeakers() {
        return speakers;
    }

    public void setSpeakers(Set<String> speakers) {
        this.speakers = speakers;
        if (cues != null) {
            cues.setSpeakers(speakers);
        }
    }

    public int getSegmentCount() {
        return segments.size();
    }
}
