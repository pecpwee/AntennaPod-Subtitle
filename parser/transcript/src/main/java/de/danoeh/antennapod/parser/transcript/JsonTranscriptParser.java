package de.danoeh.antennapod.parser.transcript;

import org.apache.commons.lang3.StringUtils;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.jsoup.internal.StringUtil;

import java.util.HashSet;
import java.util.Set;

import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;

public class JsonTranscriptParser {
    public static Transcript parse(String jsonStr) {
        try {
            Transcript cues = new Transcript();
            Transcript transcript = new Transcript(cues);
            TranscriptSegment cue = null;
            boolean previousWasWord = false;
            long startTime = -1L;
            long endTime = -1L;
            long segmentStartTime = -1L;
            long segmentEndTime = -1L;
            long duration = 0L;
            String speaker = "";
            String prevSpeaker = "";
            String segmentBody = "";
            JSONArray objSegments = new JSONObject(jsonStr).getJSONArray("segments");
            Set<String> speakers = new HashSet<>();

            for (int i = 0; i < objSegments.length(); i++) {
                JSONObject jsonObject = objSegments.optJSONObject(i);
                if (jsonObject == null || jsonObject.isNull("body")) {
                    continue;
                }
                String body = jsonObject.optString("body").trim();
                long start = Math.round(jsonObject.optDouble("startTime", -1) * 1000);
                long end = Math.round(jsonObject.optDouble("endTime", -1) * 1000);
                if (start < 0 || start <= startTime || end <= start || StringUtils.isBlank(body)) {
                    continue;
                }
                segmentEndTime = endTime;
                startTime = start;
                endTime = end;
                if (segmentStartTime == -1L) {
                    segmentStartTime = startTime;
                }
                duration += endTime - startTime;

                prevSpeaker = speaker;
                speaker = jsonObject.optString("speaker");
                speakers.add(speaker);
                if (StringUtils.isEmpty(speaker) && StringUtils.isNotEmpty(prevSpeaker)) {
                    speaker = prevSpeaker;
                }
                boolean word = !StringUtils.containsWhitespace(body);
                if (cue != null && previousWasWord && word && speaker.equals(cue.getSpeaker())
                        && startTime - cue.getEndTime() <= 1000 && startTime >= cue.getEndTime()
                        && endTime - cue.getStartTime() <= TranscriptParser.MAX_SPAN
                        && !StringUtils.endsWithAny(cue.getWords(), ".", "!", "?")) {
                    cue.append(endTime, body);
                } else {
                    if (cue != null) {
                        cues.addSegment(cue);
                    }
                    cue = new TranscriptSegment(startTime, endTime, body, speaker);
                }
                previousWasWord = word;
                if (!prevSpeaker.equals(speaker)) {
                    if (StringUtils.isNotEmpty(segmentBody)) {
                        segmentBody = StringUtils.trim(segmentBody);
                        transcript.addSegment(new TranscriptSegment(segmentStartTime,
                                segmentEndTime,
                                segmentBody,
                                prevSpeaker));
                        segmentStartTime = startTime;
                        segmentBody = body.toString();
                        duration = 0L;
                        continue;
                    }
                }

                segmentBody += " " + body;

                if (duration >= TranscriptParser.MIN_SPAN) {
                    // Look ahead and make sure the next segment does not start with an alphanumeric character
                    JSONObject next = objSegments.optJSONObject(i + 1);
                    if (next != null) {
                        String nextSegmentFirstChar = StringUtils.left(next.optString("body"), 1);
                        if (!StringUtils.isAlphanumeric(nextSegmentFirstChar)
                                && (duration < TranscriptParser.MAX_SPAN)) {
                            continue;
                        }
                    }
                    segmentBody = StringUtils.trim(segmentBody);
                    transcript.addSegment(new TranscriptSegment(segmentStartTime, endTime, segmentBody, speaker));
                    duration = 0L;
                    segmentBody = "";
                    segmentStartTime = -1L;
                }
            }

            if (cue != null) {
                cues.addSegment(cue);
            }
            if (!StringUtil.isBlank(segmentBody)) {
                segmentBody = StringUtils.trim(segmentBody);
                transcript.addSegment(new TranscriptSegment(segmentStartTime, endTime, segmentBody, speaker));
            }

            if (transcript.getSegmentCount() > 0) {
                transcript.setSpeakers(speakers);
                return transcript;
            } else {
                return null;
            }

        } catch (JSONException e) {
            e.printStackTrace();
        }
        return null;
    }
}
