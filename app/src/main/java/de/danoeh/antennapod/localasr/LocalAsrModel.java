package de.danoeh.antennapod.localasr;

import android.content.Context;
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

final class LocalAsrModel {
    static final String NAME = "ggml-base.en-q5_1.bin";
    static final long SIZE = 59721011;
    private static final String SHA256 = "4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f";
    private static final String URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/"
            + "f281eb45af861ab5e5297d23694b7d46e090c02c/" + NAME;
    private volatile Call call;

    interface Progress {
        void update(int percent);
    }

    static File file(Context context) {
        return new File(context.getNoBackupFilesDir(), NAME);
    }

    void cancel() {
        Call active = call;
        if (active != null) {
            active.cancel();
        }
    }

    File prepare(Context context, boolean approved, Supplier<Boolean> stopped, Progress progress) throws IOException {
        File target = file(context);
        if (target.length() == SIZE) {
            try (FileInputStream input = new FileInputStream(target)) {
                if (verified(input, null, stopped, progress)) {
                    return target;
                }
            }
            if (!target.delete()) {
                throw new IOException();
            }
        }
        if (!approved || stopped.get()) {
            throw new IOException();
        }
        OkHttpClient client = new OkHttpClient.Builder().followSslRedirects(false)
                .callTimeout(4, TimeUnit.MINUTES).readTimeout(30, TimeUnit.SECONDS)
                .addNetworkInterceptor(chain -> {
                    String host = chain.request().url().host();
                    if (!chain.request().url().isHttps() || !("huggingface.co".equals(host)
                            || host.endsWith(".huggingface.co") || host.endsWith(".hf.co"))) {
                        throw new IOException();
                    }
                    return chain.proceed(chain.request());
                }).build();
        call = client.newCall(new Request.Builder().url(URL).build());
        File temporary = new File(context.getNoBackupFilesDir(), NAME + ".part");
        try {
            if (stopped.get()) {
                throw new InterruptedIOException();
            }
            try (Response response = call.execute()) {
                ResponseBody body = response.body();
                if (response.code() != 200 || body == null
                        || (body.contentLength() >= 0 && body.contentLength() != SIZE)) {
                    throw new IOException();
                }
                try (FileOutputStream output = new FileOutputStream(temporary)) {
                    if (!verified(body.byteStream(), output, stopped, progress)) {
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

    static boolean verified(InputStream input, FileOutputStream output, Supplier<Boolean> stopped, Progress progress)
            throws IOException {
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
            if (total > SIZE) {
                return false;
            }
            digest.update(buffer, 0, count);
            if (output != null) {
                output.write(buffer, 0, count);
                int next = (int) (total * 100 / SIZE);
                if (next >= percent + 2) {
                    progress.update(next);
                    percent = next;
                }
            }
        }
        return total == SIZE && SHA256.equals(ByteString.of(digest.digest()).hex());
    }
}
