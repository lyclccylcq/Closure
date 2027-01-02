package app.service;

import app.voice.GptSovitsClient;
import app.voice.GptSovitsConfig;
import app.voice.FishAudioClient;
import app.voice.FishAudioConfig;
import app.voice.VoiceProfileRegistry;
import app.voice.VoiceSynthesisClient;
import app.voice.VoiceSynthesisException;
import app.voice.model.FileTtsAudioResult;
import app.voice.model.TtsAudioResult;
import app.voice.model.TtsRequest;
import app.voice.model.VoiceProfile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * 文字转语音业务编排。
 * 负责初始化语音模型、编排合成和连续 PCM 或文件播放。
 */
public final class SpeechService implements AssistantSpeechService {
    private static final String WARMUP_TEXT = "工程部在线。";
    private static final int WARMUP_MAX_ATTEMPTS = 12;
    private static final long WARMUP_RETRY_DELAY_MILLIS = 5_000L;
    private static final int QWEN_WARMUP_MAX_ATTEMPTS = 60;
    private static final long QWEN_WARMUP_RETRY_DELAY_MILLIS = 2_000L;

    private final VoiceSynthesisClient ttsClient;
    private final VoiceAudioPlayer audioPlayerService;
    private final Throwable unavailableCause;
    private final Predicate<VoiceProfile> referenceAudioUsable;
    private final boolean serverWarmsProfiles;
    private final boolean hostedVoice;
    private CompletableFuture<Void> initializationFuture;
    private CompletableFuture<Void> serverWarmupFuture;
    private final SpeechTiming timing;
    private SpeechTiming.Turn activeTurn;
    private final Object transitions = new Object();
    private CompletableFuture<Void> activeSynthesisFuture;
    private long speechGeneration;
    private long warmupGeneration;
    private volatile boolean ready;
    private volatile boolean firstPlaybackCompleted;

    public SpeechService(VoiceSynthesisClient ttsClient, VoiceAudioPlayer audioPlayerService) {
        this(ttsClient, audioPlayerService, false);
    }

    SpeechService(VoiceSynthesisClient ttsClient, VoiceAudioPlayer audioPlayerService, boolean serverWarmsProfiles) {
        this(ttsClient, audioPlayerService, profile -> Files.isRegularFile(profile.getReferenceAudioPath()),
                serverWarmsProfiles);
    }

    private SpeechService(
            VoiceSynthesisClient ttsClient,
            VoiceAudioPlayer audioPlayerService,
            Predicate<VoiceProfile> referenceAudioUsable,
            boolean serverWarmsProfiles
    ) {
        this(ttsClient, audioPlayerService, referenceAudioUsable, serverWarmsProfiles, false);
    }

    private SpeechService(
            VoiceSynthesisClient ttsClient,
            VoiceAudioPlayer audioPlayerService,
            Predicate<VoiceProfile> referenceAudioUsable,
            boolean serverWarmsProfiles,
            boolean hostedVoice
    ) {
        this(ttsClient, audioPlayerService, referenceAudioUsable, serverWarmsProfiles, hostedVoice,
                SpeechTiming.fromEnvironment());
    }

    SpeechService(VoiceSynthesisClient client, VoiceAudioPlayer player, SpeechTiming timing) {
        this(client, player, profile -> Files.isRegularFile(profile.getReferenceAudioPath()), false, false, timing);
    }

    private SpeechService(VoiceSynthesisClient ttsClient, VoiceAudioPlayer audioPlayerService,
                          Predicate<VoiceProfile> referenceAudioUsable, boolean serverWarmsProfiles,
                          boolean hostedVoice, SpeechTiming timing) {
        this.timing = Objects.requireNonNull(timing, "timing");
        this.ttsClient = Objects.requireNonNull(ttsClient, "ttsClient");
        this.audioPlayerService = Objects.requireNonNull(audioPlayerService, "audioPlayerService");
        this.referenceAudioUsable = Objects.requireNonNull(referenceAudioUsable, "referenceAudioUsable");
        this.serverWarmsProfiles = serverWarmsProfiles;
        this.hostedVoice = hostedVoice;
        unavailableCause = null;
    }

    public SpeechService(
            VoiceSynthesisClient ttsClient,
            VoiceAudioPlayer audioPlayerService,
            VoiceProfileRegistry voiceProfileRegistry
    ) {
        this(ttsClient, audioPlayerService, voiceProfileRegistry, false);
    }

    SpeechService(
            VoiceSynthesisClient ttsClient,
            VoiceAudioPlayer audioPlayerService,
            VoiceProfileRegistry voiceProfileRegistry,
            boolean serverWarmsProfiles
    ) {
        this(ttsClient, audioPlayerService,
                Objects.requireNonNull(voiceProfileRegistry, "voiceProfileRegistry")::isReferenceAudioUsable,
                serverWarmsProfiles);
    }

    private SpeechService(Throwable unavailableCause) {
        timing = SpeechTiming.fromEnvironment();
        ttsClient = null;
        audioPlayerService = new AudioPlayerService();
        this.unavailableCause = Objects.requireNonNull(unavailableCause, "unavailableCause");
        referenceAudioUsable = profile -> false;
        serverWarmsProfiles = false;
        hostedVoice = false;
    }

    /** Hosted references need no local WAV or billable synthesis during readiness. */
    static SpeechService forHostedVoice(VoiceSynthesisClient client, VoiceAudioPlayer player) {
        return forHostedVoice(client, player, SpeechTiming.fromEnvironment());
    }

    static SpeechService forHostedVoice(VoiceSynthesisClient client, VoiceAudioPlayer player, SpeechTiming timing) {
        return new SpeechService(client, player, profile -> profile != null, false, true, timing);
    }

    /** Use the same checked configuration throughout a manual audition, including its model ID. */
    public static SpeechService forFish(FishAudioConfig config) {
        return forHostedVoice(new FishAudioClient(config), new AudioPlayerService());
    }

    public static SpeechService fromEnvironment() {
        try {
            if (FishAudioConfig.isSelected()) {
                return forFish(FishAudioConfig.fromEnvironment());
            }
            GptSovitsConfig config = GptSovitsConfig.fromEnvironment();
            return new SpeechService(
                    new GptSovitsClient(config),
                    new AudioPlayerService(),
                    VoiceProfileRegistry.fromConfig(config, message -> System.out.println("语音服务警告：" + message)),
                    config.isQwenTts()
            );
        } catch (RuntimeException exception) {
            return new SpeechService(exception);
        }
    }

    @Override
    public synchronized CompletableFuture<Void> warmUp(VoiceProfile profile) {
        if (hostedVoice) {
            Objects.requireNonNull(profile, "profile");
            return initializeOnce().thenRun(() -> ready = true);
        }
        return serverWarmsProfiles ? awaitServerWarmup(profile) : warmUp(profile, 1, warmupGeneration);
    }

    @Override
    public synchronized void cancelWarmUp() {
        warmupGeneration++;
        if (serverWarmupFuture != null && !serverWarmupFuture.isDone()) serverWarmupFuture = null;
    }

    private synchronized CompletableFuture<Void> awaitServerWarmup(VoiceProfile profile) {
        if (serverWarmupFuture == null || serverWarmupFuture.isCompletedExceptionally()) {
            serverWarmupFuture = warmUp(profile, 1, warmupGeneration);
        }
        return serverWarmupFuture;
    }

    public boolean isReady() {
        return ready;
    }

    @Override
    public CompletableFuture<Void> speak(String text, VoiceProfile profile) {
        return speak(text, profile, false, null);
    }

    @Override
    public CompletableFuture<Void> speak(String text, VoiceProfile profile, SpeechDiagnostics.Trace trace) {
        return speak(text, profile, false, trace);
    }

    @Override
    public CompletableFuture<Void> speakFixedPhrase(String text, VoiceProfile profile) {
        return speak(text, profile, true, null);
    }

    private CompletableFuture<Void> speak(String text, VoiceProfile profile, boolean fixedPhrase,
                                          SpeechDiagnostics.Trace trace) {
        String speechText = SpeechTextSanitizer.sanitizeFull(text);
        if (speechText.isBlank()) {
            if (trace != null) trace.ended(SpeechTiming.Outcome.STOPPED, -1);
            return CompletableFuture.completedFuture(null);
        }

        var turn = timing.begin(trace);
        long generation = replace(turn);
        try {
            // Publish completion only after retiring the turn. A caller may immediately speak again.
            return prepare(speechText, profile, fixedPhrase, generation, turn)
                    .whenComplete((unused, error) -> complete(generation, turn, error == null))
                    .copy();
        } catch (RuntimeException failure) {
            complete(generation, turn, false);
            throw failure;
        }
    }

    private CompletableFuture<Void> prepare(String speechText, VoiceProfile profile, boolean fixedPhrase,
                                            long generation, SpeechTiming.Turn turn) {
        if (unavailableCause != null) {
            return CompletableFuture.failedFuture(new VoiceSynthesisException(
                    "语音服务不可用：" + unavailableCause.getMessage(),
                    unavailableCause
            ));
        }
        Objects.requireNonNull(profile, "profile");
        if (!referenceAudioUsable.test(profile)) {
            return CompletableFuture.failedFuture(new VoiceSynthesisException(
                    "参考音频不存在：" + profile.getReferenceAudioPath()
            ));
        }

        PlaybackQueue playback = new PlaybackQueue(generation, turn);
        CompletableFuture<Void> readiness = serverWarmsProfiles ? awaitServerWarmup(profile) : initializeOnce();
        return readiness
                .thenCompose(unused -> {
                    if (!isCurrentSpeech(generation)) return CompletableFuture.completedFuture(null);
                    TtsRequest request = new TtsRequest(speechText, "zh", profile, profile.getSpeedFactor());
                    if (serverWarmsProfiles && !firstPlaybackCompleted) {
                        // Leave the callback attached so a superseded render can discard its WAV.
                        return ttsClient.synthesize(request).thenAccept(playback::accept)
                                .thenCompose(done -> playback.finished())
                                .thenRun(() -> completeFirstPlayback(generation));
                    }
                    if (!fixedPhrase && !hostedVoice && !serverWarmsProfiles
                            && !ttsClient.supportsStreaming() && ttsClient.supportsSentenceSynthesis()) {
                        List<String> groups = SpeechSentences.plan(speechText);
                        if (groups.size() > 1) return playback.synthesizeSentences(groups, profile);
                    }
                    boolean pcm = !fixedPhrase && ttsClient.supportsPcmStreaming() && playback.openPcm();
                    if (!isCurrentSpeech(generation)) return CompletableFuture.completedFuture(null);
                    if (hostedVoice && !fixedPhrase) turn.requesting();
                    CompletableFuture<Void> synthesis;
                    if (pcm) synthesis = ttsClient.synthesizePcm(request, playback::acceptPcm);
                    else if (fixedPhrase) synthesis = ttsClient.synthesizeFixedPhraseStream(request, playback::accept);
                    else synthesis = ttsClient.synthesizeStream(request, audio -> {
                        // The hosted WAV is complete before opening JavaFX, which can block on first use.
                        if (hostedVoice) turn.downloaded();
                        playback.accept(audio);
                    });
                    if (pcm || ttsClient.supportsStreaming() || hostedVoice) rememberSynthesis(generation, synthesis);
                    return synthesis.thenCompose(done -> {
                        if (hostedVoice && pcm) turn.downloaded();
                        return playback.finished();
                    });
                }).whenComplete((done, error) -> {
                    // Also covers providers that emit one or more fragments and then throw
                    // before returning their synthesis future.
                    if (error != null) playback.abort();
                });
    }

    private synchronized CompletableFuture<Void> warmUp(VoiceProfile profile, int attempt, long token) {
        if (token != warmupGeneration) return CompletableFuture.failedFuture(new CancellationException());
        if (unavailableCause != null) {
            return CompletableFuture.failedFuture(new VoiceSynthesisException(
                    "语音服务不可用：" + unavailableCause.getMessage(),
                    unavailableCause
            ));
        }
        Objects.requireNonNull(profile, "profile");
        if (!referenceAudioUsable.test(profile)) {
            return CompletableFuture.failedFuture(new VoiceSynthesisException(
                    "参考音频不存在：" + profile.getReferenceAudioPath()
            ));
        }

        CompletableFuture<Void> warming = ttsClient.checkAvailable();
        if (!serverWarmsProfiles) {
            warming = warming.thenCompose(unused -> {
                synchronized (this) {
                    if (token != warmupGeneration) return CompletableFuture.failedFuture(new CancellationException());
                    return initializeOnce();
                }
            }).thenCompose(unused -> {
                synchronized (this) {
                    if (token != warmupGeneration) return CompletableFuture.failedFuture(new CancellationException());
                    return ttsClient.synthesize(new TtsRequest(WARMUP_TEXT, "zh", profile, profile.getSpeedFactor()))
                            .thenAccept(this::deleteAudioResult);
                }
            });
        }
        return warming.handle((unused, error) -> {
                    synchronized (this) {
                        if (token != warmupGeneration)
                            return CompletableFuture.<Void>failedFuture(new CancellationException());
                        if (error == null) ready = true;
                    }
                    if (error == null) {
                        return CompletableFuture.<Void>completedFuture(null);
                    }
                    if (shouldRetryWarmUp(attempt)) {
                        return delayedWarmUp(profile, attempt + 1, token);
                    }
                    return CompletableFuture.<Void>failedFuture(unwrapCompletion(error));
                })
                .thenCompose(future -> future);
    }

    @Override
    public void stop() { replace(null); }

    private void rememberSynthesis(long generation, CompletableFuture<Void> synthesis) {
        boolean superseded;
        synchronized (this) {
            superseded = speechGeneration != generation;
            if (!superseded) activeSynthesisFuture = synthesis;
        }
        // Cancellation can invoke provider/playback callbacks; never call them under this monitor.
        if (superseded) synthesis.cancel(true);
        synthesis.whenComplete((unused, error) -> {
            synchronized (this) {
                if (activeSynthesisFuture == synthesis) activeSynthesisFuture = null;
            }
        });
    }

    /** Download can continue while earlier fragments play; only one fragment plays at a time. */
    private final class PlaybackQueue {
        private final long generation;
        private CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);
        private VoiceAudioStream stream;
        private final SpeechTiming.Turn turn;
        private boolean streamChecked;
        private volatile boolean sealed;

        private PlaybackQueue(long generation, SpeechTiming.Turn turn) {
            this.generation = generation;
            this.turn = turn;
        }

        private CompletableFuture<Void> synthesizeSentences(List<String> groups, VoiceProfile profile) {
            var result = new CompletableFuture<Void>();
            rememberSynthesis(generation, result);
            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
            for (String text : groups) {
                chain = chain.thenCompose(done -> {
                    CompletableFuture<TtsAudioResult> next;
                    synchronized (SpeechService.this) {
                        if (result.isDone() || !isCurrentSpeech(generation)) {
                            return CompletableFuture.failedFuture(new CancellationException());
                        }
                        next = ttsClient.synthesize(new TtsRequest(text, "zh", profile, profile.getSpeedFactor()));
                    }
                    // The producer may finish after a stop. Leave this listener attached to
                    // clean up the WAV even when the public result has already been cancelled.
                    return next.thenAccept(audio -> {
                        accept(audio);
                        tail.whenComplete((played, failure) -> {
                            if (failure != null) result.completeExceptionally(failure);
                        });
                    });
                });
            }
            chain.thenCompose(done -> finished()).whenComplete((done, error) -> {
                if (error == null) result.complete(null);
                else result.completeExceptionally(error);
            });
            return result;
        }

        /** Negotiate before sending anything. A file-only player still gets one WAV request. */
        private boolean openPcm() {
            synchronized (SpeechService.this) {
                if (!isCurrentSpeech(generation)) return false;
                var candidate = audioPlayerService.openStream(turn);
                if (candidate instanceof VoiceAudioStream.Pcm pcm) {
                    stream = pcm;
                    turn.output(true);
                    return true;
                }
                if (candidate != null) candidate.cancel();
                return false;
            }
        }

        private synchronized CompletableFuture<Void> acceptPcm(byte[] samples, int sampleRate) {
            if (sealed || !isCurrentSpeech(generation)) {
                return CompletableFuture.failedFuture(new CancellationException());
            }
            turn.received();
            tail = ((VoiceAudioStream.Pcm) stream).appendPcm(samples, sampleRate);
            return tail;
        }

        private synchronized void accept(TtsAudioResult audio) {
            synchronized (SpeechService.this) {
                if (sealed || !isCurrentSpeech(generation)) {
                    deleteAudioResult(audio);
                    return;
                }
                turn.received();
                if (!streamChecked) {
                    streamChecked = true;
                    try {
                        if (ttsClient.supportsStreaming()) stream = audioPlayerService.openStream(turn);
                        turn.output(stream != null);
                    } catch (RuntimeException failure) {
                        sealed = true;
                        deleteAudioResult(audio);
                        throw failure;
                    }
                }
            }
            tail = tail.thenCompose(unused -> appendAndDelete(audio))
                    // Also delete queued fragments if an earlier playback fails or is stopped.
                    .whenComplete((unused, error) -> deleteAudioResult(audio));
        }

        private void abort() {
            sealed = true;
            stopPlaybackIfCurrent(generation);
        }

        private synchronized CompletableFuture<Void> finished() {
            sealed = true;
            return tail.thenCompose(unused->stream==null ? CompletableFuture.completedFuture(null) : stream.finish());
        }

        private CompletableFuture<Void> appendAndDelete(TtsAudioResult audio){
            if(stream==null) return playAndDelete(generation, audio, turn);
            if(!isCurrentSpeech(generation)){deleteAudioResult(audio);return CompletableFuture.completedFuture(null);}
            if(audio instanceof FileTtsAudioResult file){
                return stream.append(file.getAudioFile()).whenComplete((unused,error)->deleteTempAudio(file.getAudioFile()));
            }
            return CompletableFuture.failedFuture(new VoiceSynthesisException("暂不支持的流式音频结果类型"));
        }
    }

    private synchronized CompletableFuture<Void> initializeOnce() {
        CompletableFuture<Void> currentInitializationFuture = initializationFuture;
        if (initializationFuture == null || initializationFuture.isCompletedExceptionally()) {
            currentInitializationFuture = ttsClient.initializeModels();
            initializationFuture = currentInitializationFuture;
            CompletableFuture<Void> trackedInitializationFuture = currentInitializationFuture;
            currentInitializationFuture.whenComplete((unused, error) -> {
                if (error != null) {
                    clearFailedInitialization(trackedInitializationFuture);
                }
            });
        }

        return currentInitializationFuture;
    }

    private synchronized void clearFailedInitialization(CompletableFuture<Void> failedInitializationFuture) {
        if (initializationFuture == failedInitializationFuture) {
            initializationFuture = null;
        }
    }

    private CompletableFuture<Void> delayedWarmUp(VoiceProfile profile, int attempt, long token) {
        long delayMillis = serverWarmsProfiles ? QWEN_WARMUP_RETRY_DELAY_MILLIS : WARMUP_RETRY_DELAY_MILLIS;
        return CompletableFuture
                .runAsync(
                        () -> {
                        },
                        CompletableFuture.delayedExecutor(delayMillis, TimeUnit.MILLISECONDS)
                )
                .thenCompose(unused -> warmUp(profile, attempt, token));
    }

    private boolean shouldRetryWarmUp(int attempt) {
        return attempt < (serverWarmsProfiles ? QWEN_WARMUP_MAX_ATTEMPTS : WARMUP_MAX_ATTEMPTS)
                && (initializationFuture == null || !initializationFuture.isCompletedExceptionally());
    }

    private synchronized CompletableFuture<Void> playAndDelete(long generation, TtsAudioResult audioResult,
                                                              SpeechTiming.Turn turn) {
        if (!isCurrentSpeech(generation)) {
            deleteAudioResult(audioResult);
            return CompletableFuture.completedFuture(null);
        }

        if (audioResult instanceof FileTtsAudioResult fileResult) {
            Path audioFile = fileResult.getAudioFile();
            return audioPlayerService.playAndWait(audioFile, turn)
                    .whenComplete((unused, error) -> deleteTempAudio(audioFile));
        }

        return CompletableFuture.failedFuture(new VoiceSynthesisException("暂不支持的 TTS 音频结果类型"));
    }

    private void deleteAudioResult(TtsAudioResult audioResult) {
        if (audioResult instanceof FileTtsAudioResult fileResult) {
            deleteTempAudio(fileResult.getAudioFile());
        }
    }

    private void deleteTempAudio(Path audioFile) {
        if (audioFile == null) {
            return;
        }

        try {
            Files.deleteIfExists(audioFile);
        } catch (IOException exception) {
            System.out.println("删除临时语音失败：" + exception.getMessage());
        }
    }

    /** Invalidate before any synchronous completion from a player or provider cancellation. */
    private long replace(SpeechTiming.Turn next) {
        synchronized (transitions) {
            CompletableFuture<Void> synthesis;
            SpeechTiming.Turn previous;
            long generation;
            synchronized (this) {
                generation = ++speechGeneration;
                previous = activeTurn;
                if (previous != null) previous.stopping();
                activeTurn = next;
                synthesis = activeSynthesisFuture;
                activeSynthesisFuture = null;
            }
            try {
                var stopped = audioPlayerService.stopAndWait();
                if (previous != null) stopped.whenComplete((unused, error) -> previous.stopped(error == null));
            } catch (RuntimeException failure) {
                if (previous != null) previous.stopped(false);
                if (next != null) complete(generation, next, false);
                throw failure;
            } finally {
                if (synthesis != null) synthesis.cancel(true);
            }
            return generation;
        }
    }

    private synchronized boolean isCurrentSpeech(long generation) {
        return speechGeneration == generation && activeTurn != null;
    }

    private synchronized void completeFirstPlayback(long generation) {
        if (speechGeneration == generation) firstPlaybackCompleted = true;
    }

    private synchronized void stopPlaybackIfCurrent(long generation) {
        if (speechGeneration == generation) audioPlayerService.stop();
    }

    private void complete(long generation, SpeechTiming.Turn turn, boolean success) {
        synchronized (this) {
            if (speechGeneration != generation || activeTurn != turn) return;
            activeTurn = null;
        }
        turn.complete(success);
    }

    private boolean isCancellation(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof CancellationException) {
                return true;
            }
            current = current.getCause();
        }

        return false;
    }

    private Throwable unwrapCompletion(Throwable error) {
        Throwable current = error;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }

        return current == null ? new VoiceSynthesisException("未知语音错误") : current;
    }

    private String safeMessage(Throwable error) {
        Throwable current = unwrapCompletion(error);

        String message = current == null ? null : current.getMessage();
        if (message == null || message.isBlank()) {
            return current == null ? "unknown" : current.getClass().getSimpleName();
        }

        return message;
    }
}
