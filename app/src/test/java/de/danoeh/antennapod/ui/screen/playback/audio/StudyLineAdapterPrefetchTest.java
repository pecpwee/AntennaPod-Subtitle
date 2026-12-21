package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import de.danoeh.antennapod.model.feed.Transcript;
import de.danoeh.antennapod.model.feed.TranscriptSegment;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
public class StudyLineAdapterPrefetchTest {
    private final TestScheduler scheduler = new TestScheduler();
    private final List<String> firstLines = new ArrayList<>();
    private StudyLineAdapter adapter;
    private Context context;

    @Before
    public void setUp() {
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> scheduler);
        RxJavaPlugins.setIoSchedulerHandler(ignored -> scheduler);
        context = RuntimeEnvironment.getApplication();
        Transcript cues = new Transcript();
        for (int i = 0; i < 30; i++) {
            cues.addSegment(new TranscriptSegment(i * 100L, (i + 1) * 100L, "Line " + i, null));
        }
        adapter = new StudyLineAdapter(cues, null, (unused, lines) -> {
            firstLines.add(lines.get(0));
            return lines;
        });
    }

    @After
    public void tearDown() {
        adapter.clearTranslations();
        RxAndroidPlugins.setMainThreadSchedulerHandler(null);
        RxJavaPlugins.setIoSchedulerHandler(null);
    }

    @Test
    public void crossingTheBatchDuringPlaybackKeepsTheOriginalRequest() {
        adapter.translate(context, 0);
        adapter.translate(context, 5);
        scheduler.advanceTimeBy(150, TimeUnit.MILLISECONDS);
        assertEquals(List.of("Line 0"), firstLines);
        assertEquals("Line 0", adapter.translationAt(0));
        scheduler.advanceTimeBy(150, TimeUnit.MILLISECONDS);
        assertEquals(List.of("Line 0", "Line 5"), firstLines);
    }

    @Test
    public void largeSeekCancelsAndPrioritizesTheNewPosition() {
        adapter.translate(context, 0);
        adapter.translate(context, 24);
        scheduler.advanceTimeBy(150, TimeUnit.MILLISECONDS);
        assertEquals(List.of("Line 24"), firstLines);
    }
}
