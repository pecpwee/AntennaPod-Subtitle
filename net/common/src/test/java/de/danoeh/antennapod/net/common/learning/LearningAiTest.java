package de.danoeh.antennapod.net.common.learning;

import android.content.Context;
import android.content.SharedPreferences;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class LearningAiTest {
    private static final String BASE = "https://provider.test/v1";
    private static final String ENDPOINT = BASE + "/chat/completions";
    private static final String KEY = "test-only-token";
    private Context context;
    private SharedPreferences preferences;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        preferences = context.getSharedPreferences("subtitle_ai", Context.MODE_PRIVATE);
        preferences.edit().clear().commit();
    }

    @Test
    public void unconfiguredRequestsFailClosedAndOversizeInputIsRejected() throws Exception {
        assertFalse(LearningAi.isConfigured(context));
        assertThrows(IOException.class, () -> LearningAi.translate(context, "Never send"));
        assertThrows(IOException.class, () -> LearningAi.explain(context, "Never send"));
        assertThrows(IOException.class, () -> LearningAi.validatedLines(List.of(" ")));
        assertThrows(IOException.class, () -> LearningAi.validatedLines(List.of("a", "b", "c", "d", "e", "f", "g")));
        assertThrows(IOException.class, () -> LearningAi.validatedLines(List.of("x".repeat(3001))));
        assertThrows(IOException.class, () -> LearningAi.validatedLines(List.of("a".repeat(3000),
                "b".repeat(3000), "c")));
        assertEquals(List.of("Try it."), LearningAi.validatedLines(List.of(" Try it. ")));
    }

    @Test
    public void providerRequiresHttpsAndKeyCannotMigrate() {
        assertEquals(BASE, LearningAiSettings.normalizeBaseUrl(BASE + "/"));
        assertEquals(BASE, LearningAiSettings.normalizeBaseUrl(ENDPOINT));
        for (String invalid : List.of("http://provider.test", "https://us:pw@provider.test", BASE + "?key=foo",
                BASE + "#foo", "file:///example", "https://example.test:99999", "https://a b", "https://")) {
            assertNull(invalid, LearningAiSettings.normalizeBaseUrl(invalid));
        }
        LearningAiSettings route = fakeRoute("version");
        assertTrue(route.acceptsKey(BASE, ""));
        assertFalse(route.acceptsKey("https://other.test/v1", ""));
        assertTrue(route.acceptsKey("https://other.test/v1", KEY));
        assertFalse(route.acceptsKey(BASE, "first\r\nother"));
    }

    @Test
    public void compatibleTransportAlignsByIdAndKeepsCredentialsOutOfThePrompt() throws Exception {
        Request request = SubtitleCompletion.buildRequest(ENDPOINT, "translator", KEY, false,
                List.of("This is one.", "And two."));
        assertEquals(ENDPOINT, request.url().toString());
        assertEquals("Bearer " + KEY, request.header("Authorization"));
        Buffer output = new Buffer();
        request.body().writeTo(output);
        String body = output.readUtf8();
        assertFalse(body.contains(KEY));
        JSONObject json = new JSONObject(body);
        assertEquals("translator", json.getString("model"));
        JSONArray sent = new JSONArray(json.getJSONArray("messages").getJSONObject(1).getString("content"));
        assertEquals(2, sent.length());
        assertEquals(1, sent.getJSONObject(1).getInt("id"));
        assertEquals("And two.", sent.getJSONObject(1).getString("text"));
        String reply = answer("[{\"id\":1,\"text\":\"二\"},{\"id\":0,\"text\":\"一\"}]");
        assertEquals(List.of("一", "二"), SubtitleCompletion.execute(mock(200, reply), request, false, 2));
    }

    @Test
    public void explanationOnlySendsSelectedLineAndReturnsSpokenText() throws Exception {
        Request request = SubtitleCompletion.buildRequest(ENDPOINT, "teacher", KEY, true, List.of("Piece of cake."));
        Buffer output = new Buffer();
        request.body().writeTo(output);
        JSONObject envelope = new JSONObject(output.readUtf8());
        assertEquals("teacher", envelope.getString("model"));
        String prompt = envelope.getJSONArray("messages").getJSONObject(1).getString("content");
        assertEquals("Piece of cake.", new JSONObject(prompt).getString("text"));
        String spoken = "这件事很简单。Piece of cake 是小菜一碟。";
        assertEquals(List.of(spoken), SubtitleCompletion.execute(mock(200, answer(spoken)), request, true, 1));
    }

    @Test
    public void contextualExplanationKeepsTargetAndSurroundingLinesSeparate() throws Exception {
        Request request = SubtitleCompletion.buildRequest(ENDPOINT, "teacher", KEY, true, List.of("That's wild."),
                List.of("He crossed the ocean.", "In a canoe."), List.of("It took three months."));
        Buffer output = new Buffer();
        request.body().writeTo(output);
        JSONObject message = new JSONObject(output.readUtf8()).getJSONArray("messages").getJSONObject(1);
        JSONObject prompt = new JSONObject(message.getString("content"));
        assertEquals("That's wild.", prompt.getString("text"));
        assertEquals("In a canoe.", prompt.getJSONArray("before").getString(1));
        assertEquals("It took three months.", prompt.getJSONArray("after").getString(0));
    }

    @Test
    public void partialMalformedAndDuplicateTranslationsAreNeverPairedWithTheWrongSource() throws Exception {
        String valid = "{\"id\":0,\"text\":\"一\"}";
        for (String second : List.of(valid, "{\"id\":2,\"text\":\"x\"}", "{\"id\":1,\"text\":null}",
                "{\"id\":1,\"text\":\"  \"}", "{\"id\":\"1\",\"text\":\"x\"}")) {
            String reply = answer("[" + valid + "," + second + "]");
            assertThrows(IOException.class, () -> SubtitleCompletion.readResponse(reply, false, 2));
        }
        assertThrows(IOException.class, () -> SubtitleCompletion.readResponse(answer("[" + valid + "]"), false, 2));
        assertThrows(IOException.class, () -> SubtitleCompletion.readResponse(answer("bad"), false, 1));
        String cut = answer("incomplete").replace("\"stop\"", "\"length\"");
        assertThrows(IOException.class, () -> SubtitleCompletion.readResponse(cut, true, 1));
    }

    @Test
    public void transportRejectsErrorsAndOversizeContentWithoutEchoingSecrets() throws Exception {
        Request request = SubtitleCompletion.buildRequest(ENDPOINT, "test-model", KEY, true, List.of("Hi."));
        for (int code : List.of(302, 401, 429, 503)) {
            IOException error = assertThrows(IOException.class, () ->
                    SubtitleCompletion.execute(mock(code, "sensitive " + KEY), request, true, 1));
            assertFalse(error.toString().contains(KEY));
        }
        String large = answer("OK") + " ".repeat(65536);
        assertThrows(IOException.class, () -> SubtitleCompletion.execute(mock(200, large), request, true, 1));
    }

    @Test
    public void interruptCancelsTheNetworkCall() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch cancelled = new CountDownLatch(1);
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            started.countDown();
            try {
                new CountDownLatch(1).await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                if (chain.call().isCanceled()) {
                    cancelled.countDown();
                }
            }
            throw new IOException();
        }).build();
        Request request = SubtitleCompletion.buildRequest(ENDPOINT, "test", KEY, true, List.of("Hi."));
        AtomicReference<IOException> error = new AtomicReference<>();
        Thread waiter = new Thread(() -> {
            try {
                SubtitleCompletion.execute(client, request, true, 1);
            } catch (IOException failure) {
                error.set(failure);
            }
        });
        waiter.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        waiter.interrupt();
        waiter.join(3000);
        assertTrue(error.get() instanceof InterruptedIOException);
        assertTrue(cancelled.await(3, TimeUnit.SECONDS));
    }

    @Test
    public void mixedCachedAndNewResultsSurviveRepeatAndStayScopedToSettingsAndOperation() throws Exception {
        LearningAiSettings first = fakeRoute("first");
        AtomicInteger count = new AtomicInteger();
        LearningAi.Completion provider = (settings, explain, lines) -> {
            count.incrementAndGet();
            assertEquals(1, lines.size());
            return List.of((explain ? "explain:" : "zh:") + lines.get(0));
        };
        assertEquals(List.of("zh:a"), LearningAi.lookup(context, List.of("a"), false, first, provider));
        assertEquals(List.of("zh:a", "zh:b", "zh:b"),
                LearningAi.lookup(context, List.of("a", "b", "b"), false, first, provider));
        assertEquals(List.of("zh:b", "zh:a"), LearningAi.lookup(context, List.of("b", "a"), false, first, provider));
        assertEquals(2, count.get());
        assertEquals(List.of("explain:a"), LearningAi.lookup(context, List.of("a"), true, first, provider));
        LearningAiSettings next = fakeRoute("second");
        assertEquals(List.of("zh:a"), LearningAi.lookup(context, List.of("a"), false, next, provider));
        assertEquals(4, count.get());
        next.reset(context);
        assertFalse(LearningAi.isConfigured(context));
        assertNull(LearningAiCache.read(context, LearningAiCache.digest(first.revision, false, "a")));
    }

    @Test
    public void revokedConfigurationDiscardsInFlightTranslation() {
        LearningAiSettings settings = fakeRoute("old");
        assertThrows(IOException.class, () -> LearningAi.lookup(context, List.of("cue"), false, settings,
                (route, explain, texts) -> {
                    fakeRoute("new");
                    return List.of("late translation");
                }));
        assertNull(LearningAiCache.read(context, LearningAiCache.digest(settings.revision, false, "cue")));
    }

    @Test
    public void savedEpisodeTranslationsAreScopedAndSurviveClearingTheRequestCache() throws Exception {
        LearningAiSettings settings = fakeRoute("offline");
        long episode = 42;
        String version = LearningAi.offlineVersion(context, episode);
        assertFalse(LearningAi.contextEnabled(context));
        assertFalse(LearningAi.hasOffline(context, episode));
        List<String> voices = List.of("cheering", "nausea");
        List<String> words = List.of("That's sick.", "That's sick.");
        AtomicInteger requests = new AtomicInteger();
        LearningAi.Completion provider = (route, explain, lines) -> {
            requests.incrementAndGet();
            assertEquals(words, lines);
            return List.of("太酷了。", "真恶心。");
        };
        assertEquals(List.of("太酷了。", "真恶心。"), LearningAi.translateEpisode(context, episode, voices,
                words, settings.revision, version, () -> true, provider));
        LearningAi.markOfflineReady(context, episode, "source", settings.revision, version);
        LearningAiCache.clear(context);
        assertTrue(LearningAi.offlineReady(context, episode, "source"));
        assertFalse(LearningAi.offlineReady(context, episode, "other"));
        assertTrue(LearningAi.hasOffline(context, episode));
        assertFalse(LearningAi.hasOffline(context, 43));
        assertEquals(List.of("太酷了。", "真恶心。"), LearningAi.translateEpisode(context, episode,
                voices, words, null, null, () -> true, provider));
        assertEquals(1, requests.get());
        LearningAi.deleteOffline(context, episode);
        assertFalse(LearningAi.hasOffline(context, episode));
        assertFalse(LearningAi.offlineReady(context, episode, "source"));
        assertThrows(InterruptedIOException.class,
                () -> LearningAi.markOfflineReady(context, episode, "source", settings.revision, version));
    }

    @Test
    public void resetDisablesAutomaticTranslationAndRejectsAnAlreadyQueuedJob() throws Exception {
        LearningAiSettings settings = fakeRoute("offline");
        LearningAiSettings.studyPreferences(context).edit().putBoolean("prefStudyAutoTranslate", true).apply();
        String version = LearningAi.offlineVersion(context, 1);
        settings.reset(context);
        assertFalse(LearningAiSettings.studyPreferences(context).getBoolean("prefStudyAutoTranslate", true));
        assertThrows(InterruptedIOException.class,
                () -> LearningAi.markOfflineReady(context, 1, "source", settings.revision, version));
    }

    private LearningAiSettings fakeRoute(String revision) {
        preferences.edit().putString("base", BASE).putString("model", "test")
                .putString("key", "encrypted-placeholder").putString("revision", revision).commit();
        return LearningAiSettings.load(context);
    }

    private static OkHttpClient mock(int code, String raw) {
        return new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder().request(chain.request())
                .protocol(Protocol.HTTP_1_1).code(code).message("Mock")
                .body(ResponseBody.create(raw, MediaType.get("application/json"))).build()).build();
    }

    private static String answer(String content) throws JSONException {
        JSONObject message = new JSONObject().put("role", "assistant").put("content", content);
        JSONObject choice = new JSONObject().put("message", message).put("finish_reason", "stop");
        return new JSONObject().put("choices", new JSONArray().put(choice)).toString();
    }
}
