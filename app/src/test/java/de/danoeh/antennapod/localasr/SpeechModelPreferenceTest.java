package de.danoeh.antennapod.localasr;

import android.content.Context;
import android.view.View;
import android.widget.TextView;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceViewHolder;
import androidx.work.Configuration;
import androidx.work.WorkManager;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.localasr.LocalAsrModel.Variant;
import de.danoeh.antennapod.storage.preferences.UserPreferences;
import de.danoeh.antennapod.ui.preferences.databinding.SpeechModelPreferenceBinding;
import de.danoeh.antennapod.ui.preferences.preference.SpeechModelPreference;
import de.danoeh.antennapod.ui.screen.preferences.PreferenceActivity;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowBuild;
import org.robolectric.shadows.ShadowDialog;

import java.io.IOException;
import java.io.RandomAccessFile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(qualifiers = "zh-rCN-w375dp-h820dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SpeechModelPreferenceTest {
    @Test
    public void downloadAndSelectionAreSeparateActions() throws IOException {
        Context context = RuntimeEnvironment.getApplication();
        ShadowBuild.setSupportedAbis(new String[]{"arm64-v8a"});
        UserPreferences.init(context);
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, new Configuration.Builder().build());
        }
        try (var activity = Robolectric.buildActivity(PreferenceActivity.class).setup()) {
            PreferenceActivity screen = activity.get();
            PreferenceFragmentCompat playback = screen.openScreen(R.xml.preferences_playback);
            screen.getSupportFragmentManager().executePendingTransactions();
            assertEquals("英文字幕模型", playback.getPreferenceScreen().getPreference(0).getTitle());
            SpeechModelPreference base = playback.findPreference("prefStudyModelBase");
            SpeechModelPreference small = playback.findPreference("prefStudyModelSmall");
            assertTrue(base.getSummary().toString().contains("60 MB"));
            assertTrue(small.getSummary().toString().contains("190 MB"));
            SpeechModelPreferenceBinding card = SpeechModelPreferenceBinding.inflate(screen.getLayoutInflater());
            PreferenceViewHolder holder = PreferenceViewHolder.createInstanceForTests(card.getRoot());
            base.onBindViewHolder(holder);
            assertEquals("已选中 · 未下载", card.status.getText());
            assertEquals(View.VISIBLE, card.check.getVisibility());
            small.onBindViewHolder(holder);
            assertEquals(View.GONE, card.check.getVisibility());
            assertEquals("下载", card.action.getText());
            assertFalse(card.action.isClickable());
            card.getRoot().performClick();
            TextView message = ShadowDialog.getLatestDialog().findViewById(android.R.id.message);
            assertTrue(message.getText().toString().contains("Whisper Small.en（约 190 MB）"));
            ShadowDialog.getLatestDialog().dismiss();
            assertEquals(Variant.BASE, LocalAsrWork.selectedModel(context));
            small.display(false, screen.getString(R.string.study_downloading_model, 47), R.string.cancel_label, 47);
            small.onBindViewHolder(holder);
            assertEquals(47, card.progress.getProgress());
            assertEquals("取消", card.action.getText());
            for (Variant variant : Variant.values()) {
                try (RandomAccessFile model = new RandomAccessFile(variant.file(context), "rw")) {
                    model.setLength(variant.size);
                }
            }
            activity.pause().stop().restart().resume();
            small.onBindViewHolder(holder);
            assertEquals("选用", card.action.getText());
            assertEquals(View.GONE, card.progress.getVisibility());
            card.getRoot().performClick();
            assertEquals(Variant.SMALL, LocalAsrWork.selectedModel(context));
            small.onBindViewHolder(holder);
            assertEquals("已选中 · 已下载", card.status.getText());
            assertEquals(View.GONE, card.action.getVisibility());
            assertFalse(card.getRoot().isClickable());
            base.onBindViewHolder(holder);
            assertEquals("选用", card.action.getText());
            playback.findPreference("prefStudyAutoGenerate").performClick();
            message = ShadowDialog.getLatestDialog().findViewById(android.R.id.message);
            assertTrue(message.getText().toString().contains("190 MB"));
            ShadowDialog.getLatestDialog().dismiss();
        }
    }
}
