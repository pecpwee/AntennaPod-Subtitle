package de.danoeh.antennapod.localasr;

import android.content.Context;
import de.danoeh.antennapod.R;
import androidx.core.util.Supplier;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.ByteString;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.TimeUnit;

public final class LocalAsrModel {
    public enum Variant {
        BASE("ggml-base.en-q5_1.bin", 59721011,
                "4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f",
                R.string.study_model_base),
        SMALL("ggml-small.en-q5_1.bin", 190098681,
                "bfdff4894dcb76bbf647d56263ea2a96645423f1669176f4844a1bf8e478ad30",
                R.string.study_model_small);

        public final String fileName;
        final long size;
        final String sha256;
        public final int label;

        Variant(String fileName, long size, String sha256, int label) {
            this.fileName = fileName;
            this.size = size;
            this.sha256 = sha256;
            this.label = label;
        }

        public long sizeMb() {
            return Math.round(size / 1_000_000.0);
        }

        public String downloadNotice(Context context) {
            return context.getString(R.string.study_model_notice, context.getString(label), sizeMb());
        }

        File file(Context context) {
            return new File(context.getNoBackupFilesDir(), fileName);
        }
    }

    private static final String URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/"
            + "f281eb45af861ab5e5297d23694b7d46e090c02c/";
    private volatile Call call;

    interface Progress {
        void update(int percent);
    }

    void cancel() {
        Call active = call;
        if (active != null) {
            active.cancel();
        }
    }

    File prepare(Context context, Variant variant, boolean approved, Supplier<Boolean> stopped,
            Supplier<Boolean> downloadAllowed, Progress progress) throws IOException {
        File target = variant.file(context);
        if (target.length() == variant.size) {
            try (FileInputStream input = new FileInputStream(target)) {
                if (verified(variant, input, null, stopped, progress)) {
                    return target;
                }
            }
            if (!target.delete()) {
                throw new IOException();
            }
        }
        if (!approved || stopped.get() || !downloadAllowed.get()) {
            throw new IOException();
        }
        OkHttpClient client = new OkHttpClient.Builder().followSslRedirects(false)
                .callTimeout(variant == Variant.SMALL ? 7 : 4, TimeUnit.MINUTES)
                .readTimeout(30, TimeUnit.SECONDS)
                .addNetworkInterceptor(chain -> {
                    String host = chain.request().url().host();
                    if (!downloadAllowed.get() || !chain.request().url().isHttps() || !("huggingface.co".equals(host)
                            || host.endsWith(".huggingface.co") || host.endsWith(".hf.co"))) {
                        throw new IOException();
                    }
                    return chain.proceed(chain.request());
                }).build();
        call = client.newCall(new Request.Builder().url(URL + variant.fileName).build());
        File temporary = new File(target.getParentFile(), variant.fileName + ".part");
        try {
            if (stopped.get()) {
                throw new InterruptedIOException();
            }
            try (Response response = call.execute()) {
                ResponseBody body = response.body();
                if (response.code() != 200 || body == null
                        || (body.contentLength() >= 0 && body.contentLength() != variant.size)) {
                    throw new IOException();
                }
                try (FileOutputStream output = new FileOutputStream(temporary)) {
                    if (!verified(variant, body.byteStream(), output, () -> stopped.get() || !downloadAllowed.get(),
                            progress)) {
                        throw new IOException();
                    }
                    output.getFD().sync();
                }
            }
            if (stopped.get() || !temporary.renameTo(target)) {
                throw new IOException();
            }
            return target;
        } finally {
            call = null;
            if (temporary.exists()) {
                temporary.delete();
            }
        }
    }

    static boolean verified(Variant variant, InputStream input, FileOutputStream output,
            Supplier<Boolean> stopped, Progress progress) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IOException(error);
        }
        byte[] buffer = new byte[65536];
        long total = 0;
        int percent = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (stopped.get()) {
                throw new InterruptedIOException();
            }
            total += count;
            if (total > variant.size) {
                return false;
            }
            digest.update(buffer, 0, count);
            if (output != null) {
                output.write(buffer, 0, count);
                int next = (int) (total * 100 / variant.size);
                if (next >= percent + 2) {
                    progress.update(next);
                    percent = next;
                }
            }
        }
        return total == variant.size && variant.sha256.equals(ByteString.of(digest.digest()).hex());
    }
}
