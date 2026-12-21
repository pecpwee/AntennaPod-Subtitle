package de.danoeh.antennapod.ui.screen.playback.audio;

import android.content.Context;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.ui.common.Converter;
import de.danoeh.antennapod.ui.screen.playback.audio.StudyNotebookStore.Note;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

final class StudyNotebookExport {
    enum Format {
        MARKDOWN("md", "text/markdown"),
        CSV("csv", "text/csv"),
        ANKI("tsv", "text/tab-separated-values");

        final String extension;
        final String mime;

        Format(String extension, String mime) {
            this.extension = extension;
            this.mime = mime;
        }
    }

    private StudyNotebookExport() {
    }

    static void write(Context context, Writer output, List<Note> notes, Format format) throws IOException {
        if (format == Format.CSV) {
            output.write(csv(context.getResources().getStringArray(R.array.study_notebook_csv_columns)));
        } else if (format == Format.ANKI) {
            output.write("#separator:tab\n#html:true\n");
        } else {
            output.write("# " + context.getString(R.string.study_notebook) + "\n\n");
        }
        for (Note note : notes) {
            String time = time(note.audioMs());
            String source = context.getString(R.string.study_notebook_source, note.podcast(), note.episode(), time);
            switch (format) {
                case CSV -> output.write(csv(note.podcast(), note.episode(), time, note.sentence(),
                        note.translation(), note.explanation(), note.vocabulary()));
                case ANKI -> output.write(card(note.sentence(), note.translation(), note.explanation(),
                        note.vocabulary(), source));
                case MARKDOWN -> {
                    output.write("## " + markdown(note.episode().replace('\n', ' ').replace('\r', ' ')) + "\n\n");
                    output.write(markdown(source) + "\n\n");
                    output.write(markdown(note.sentence()) + "\n\n");
                    section(context, output, R.string.study_notebook_translation, note.translation());
                    section(context, output, R.string.study_notebook_explanation, note.explanation());
                    section(context, output, R.string.study_notebook_vocabulary, note.vocabulary());
                }
                default -> throw new IllegalArgumentException();
            }
        }
    }

    private static void section(Context context, Writer output, int label, String value) throws IOException {
        if (!value.isEmpty()) {
            output.write("**" + context.getString(label) + "**\n\n" + markdown(value) + "\n\n");
        }
    }

    static String time(long positionMs) {
        return Converter.getDurationStringLong((int) Math.max(0L, Math.min(Integer.MAX_VALUE, positionMs)));
    }

    static String csv(String... values) {
        StringBuilder row = new StringBuilder();
        for (String value : values) {
            if (row.length() > 0) {
                row.append(',');
            }
            String trimmed = value.trim();
            boolean formula = (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0)
                    || value.startsWith("\t") || value.startsWith("\r") || value.startsWith("\n");
            row.append('"');
            if (formula) {
                row.append('\'');
            }
            row.append(value.replace("\"", "\"\"")).append('"');
        }
        return row.append("\r\n").toString();
    }

    static String card(String sentence, String... fields) {
        List<String> back = new ArrayList<>();
        for (String field : fields) {
            if (!field.isEmpty()) {
                back.add(html(field));
            }
        }
        return html(sentence) + "\t" + String.join("<br><br>", back) + "\n";
    }

    private static String html(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("\r\n", "\n").replace("\r", "\n")
                .replace("\t", " ").replace("\n", "<br>");
    }

    static String markdown(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\\", "\\\\").replace("`", "\\`").replace("*", "\\*").replace("_", "\\_")
                .replace("[", "\\[").replace("]", "\\]").replace("#", "\\#").replace("!", "\\!")
                .replace("|", "\\|").replace("-", "\\-");
    }
}
