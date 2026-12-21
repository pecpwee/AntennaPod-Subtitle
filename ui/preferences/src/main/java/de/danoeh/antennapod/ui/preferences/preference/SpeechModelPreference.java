package de.danoeh.antennapod.ui.preferences.preference;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;
import com.google.android.material.color.MaterialColors;
import de.danoeh.antennapod.ui.preferences.R;
import de.danoeh.antennapod.ui.preferences.databinding.SpeechModelPreferenceBinding;

public class SpeechModelPreference extends Preference {
    private record State(boolean selected, String status, int action, int progress) { }

    private State state;

    public SpeechModelPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        setLayoutResource(R.layout.speech_model_preference);
    }

    public void display(boolean selected, String status, int action, int progress) {
        State next = new State(selected, status, action, progress);
        if (!next.equals(state)) {
            state = next;
            setSelectable(action != 0);
            notifyChanged();
        }
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        holder.setDividerAllowedAbove(false);
        holder.setDividerAllowedBelow(false);
        if (state == null) {
            return;
        }
        SpeechModelPreferenceBinding binding = SpeechModelPreferenceBinding.bind(holder.itemView);
        int primary = MaterialColors.getColor(holder.itemView, R.attr.colorPrimary);
        int surface = MaterialColors.getColor(holder.itemView, R.attr.colorSurface);
        int outline = MaterialColors.getColor(holder.itemView, R.attr.colorOutline);
        binding.getRoot().setCardBackgroundColor(state.selected ? MaterialColors.layer(surface, primary, 0.08f) : surface);
        binding.getRoot().setStrokeColor(state.selected ? primary : MaterialColors.layer(surface, outline, 0.32f));
        binding.check.setVisibility(state.selected ? View.VISIBLE : View.GONE);
        binding.status.setText(state.status);
        binding.action.setVisibility(state.action != 0 ? View.VISIBLE : View.GONE);
        if (state.action != 0) {
            binding.action.setText(state.action);
        }
        binding.progress.setVisibility(state.progress >= 0 ? View.VISIBLE : View.GONE);
        binding.progress.setProgressCompat(Math.max(0, state.progress), false);
    }
}
