package app.service;

import app.chat.model.AssistantReply;
import app.voice.VoiceProfileRegistry;
import app.voice.FishAudioConfig;
import app.voice.VoiceSynthesisClient;
import app.voice.model.TtsRequest;
import app.voice.model.TtsAudioResult;
import app.voice.model.SpeechEmotion;
import app.voice.model.VoiceProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ChatSpeechControllerTest {
    @TempDir
    Path tempDir;

    @Test
    void newQuestionStopsOwnSpeechAtSubmissionAndOnlyLatestMaySpeakOnce() throws Exception {
        var output = new FakeSpeechService();
        var controller = controller(output, true, new ArrayList<>());
        var session = controller.createSession();
        var answer = new AssistantReply("全文。", "最新。", SpeechEmotion.NEUTRAL);
        session.speak(answer);
        int stops = output.stopCount;
        var first = session.beginReply();
        assertEquals(stops + 1, output.stopCount);
        var latest = session.beginReply();
        first.accept(answer);
        assertEquals(1, output.spokenTexts.size());
        latest.accept(answer);
        latest.accept(answer);
        assertEquals(List.of("最新。", "最新。"), output.spokenTexts);
        var pending = session.beginReply();
        session.stop();
        pending.accept(answer);
        assertEquals(2, output.spokenTexts.size());
    }

    @Test
    void voiceModeTransitionsRevokeInFlightRepliesAndDoNotScheduleMutedOnes() throws Exception {
        var output = new FakeSpeechService();
        var controller = controller(output, true, new ArrayList<>());
        var session = controller.createSession();
        var answer = new AssistantReply("全文。", "已恢复。", SpeechEmotion.NEUTRAL);
        var beforeMute = session.beginReply();
        controller.setMuted(true);
        int stops = output.stopCount;
        var duringMute = session.beginReply();
        assertEquals(stops, output.stopCount);
        controller.setMuted(false);
        beforeMute.accept(answer);
        duringMute.accept(answer);
        var beforeOptOut = session.beginReply();
        controller.setAutoSpeakEnabled(false);
        var disabled = session.beginReply();
        controller.setAutoSpeakEnabled(true);
        disabled.accept(answer);
        beforeOptOut.accept(answer);
        assertTrue(output.spokenTexts.isEmpty());
        session.beginReply().accept(answer);
        assertEquals(List.of("已恢复。"), output.spokenTexts);
        var beforeClose = session.beginReply();
        controller.close();
        beforeClose.accept(answer);
        assertEquals(1, output.spokenTexts.size());
    }

    @Test
    void delayedOrRevokedAnswersDoNotCutOffOtherOwnersOrSuppressAllFutureReplies() throws Exception {
        var output = new FakeSpeechService();
        var controller = controller(output, true, new ArrayList<>());
        var chat = controller.createSession();
        var desktop = controller.createSession();
        var other = controller.createSession();
        var answer = new AssistantReply("全文。", "前台。", SpeechEmotion.NEUTRAL);
        var pending = chat.beginReply();
        desktop.speakDesktop("桌面提醒。", ChatSpeechController.DesktopSpeech.ANNOUNCEMENT);
        int stops = output.stopCount;
        pending.accept(answer);
        var revoked = chat.beginReply();
        chat.stop();
        revoked.accept(answer);
        assertEquals(stops, output.stopCount);
        assertEquals(List.of("桌面提醒。"), output.spokenTexts);
        var late = chat.beginReply();
        other.speak(answer);
        late.accept(answer);
        assertEquals(2, output.spokenTexts.size());
        var current = chat.beginReply();
        desktop.speakDesktop("短消息。", ChatSpeechController.DesktopSpeech.ANNOUNCEMENT);
        output.futures.getLast().complete(null);
        current.accept(answer);
        assertEquals(List.of("桌面提醒。", "前台。", "短消息。", "前台。"), output.spokenTexts);
    }

    @Test
    void aFailingStopDoesNotPreventSubmissionOrLeaveThePetTalking() throws Exception {
        var service = new FakeSpeechService();
        var warnings = new ArrayList<String>();
        var controller = controller(service, true, warnings);
        var session = controller.createSession();
        var events = new ArrayList<String>();
        controller.setSpeechLifecycleListener(listener(events));
        var answer = new AssistantReply("全文。", "朗读。", SpeechEmotion.NEUTRAL);
        session.speak(answer);
        service.failStop = true;
        var voice = session.beginReply();
        assertEquals(List.of("start", "finish"), events);
        assertDoesNotThrow(() -> voice.accept(answer));
        assertEquals(1, service.spokenTexts.size());
        assertFalse(warnings.isEmpty());
        service.failStop = false;
        session.beginReply().accept(answer);
        assertEquals(2, service.spokenTexts.size());
        service.futures.getFirst().completeExceptionally(new IOException("late"));
        assertEquals(List.of("start", "finish", "start"), events);
        service.futures.getLast().complete(null);
        assertEquals(List.of("start", "finish", "start", "finish"), events);
    }

    @Test
    void speechSessionsOnlyStopTheirOwnCurrentReply() throws Exception {
        FakeSpeechService service = new FakeSpeechService();
        var controller = controller(service, true, new ArrayList<>());
        var first = controller.createSession();
        var second = controller.createSession();
        var reply = new AssistantReply("正文。", "朗读。", SpeechEmotion.NEUTRAL);
        first.speak(reply);
        second.speak(reply);
        int stops = service.stopCount;
        first.stop();
        assertEquals(stops, service.stopCount);
        second.stop();
        assertEquals(stops + 1, service.stopCount);
        controller.speakAssistantReply(reply);
        first.stop();
        second.stop();
        assertEquals(stops + 2, service.stopCount);
        first.speak(reply);
        service.futures.getFirst().complete(null);
        first.stop();
        assertEquals(stops + 4, service.stopCount);
    }

    @Test
    void fishFactoryPreparesWithoutSynthesisAndCancelsTheFirstWholeReply() {
        Properties settings = new Properties();
        settings.setProperty("fish.apiKey", "synthetic-test-key");
        FishAudioConfig config = FishAudioConfig.fromProperties(settings);
        List<TtsRequest> requests = new ArrayList<>();
        List<CompletableFuture<Void>> downloads = new ArrayList<>();
        VoiceSynthesisClient client = new VoiceSynthesisClient() {
            public CompletableFuture<Void> checkAvailable() {
                throw new AssertionError("Hosted readiness must not call the provider");
            }
            public CompletableFuture<Void> initializeModels() { return CompletableFuture.completedFuture(null); }
            public CompletableFuture<TtsAudioResult> synthesize(TtsRequest request) {
                throw new AssertionError("Expected cancellable whole-WAV delivery");
            }
            public CompletableFuture<Void> synthesizeStream(TtsRequest request, Consumer<TtsAudioResult> sink) {
                requests.add(request);
                var pending = new CompletableFuture<Void>(); downloads.add(pending); return pending;
            }
        };
        VoiceAudioPlayer silentPlayer = new VoiceAudioPlayer() {
            public void play(Path path) { throw new AssertionError("No audio delivered"); }
            public CompletableFuture<Void> playAndWait(Path path) {
                throw new AssertionError("No audio delivered");
            }
            public void stop() { }
        };
        var controller = ChatSpeechController.fromFishConfig(config, client, silentPlayer, message -> { });
        controller.readyForSpeechFuture().join();
        assertTrue(requests.isEmpty());
        controller.speakStartupGreetingIfIdle("自动问候。");
        controller.speakStartupGreetingIfIdle("重复问候。").join();
        controller.speakBackgroundText("自动闲聊。");
        assertEquals(1, requests.size());
        assertEquals("自动问候。", requests.getFirst().getText());

        controller.speakAssistantReply(new AssistantReply("找到了？这回算它输啦。",
                "找到了？这回算它输啦。", SpeechEmotion.TEASING));
        assertEquals(2, requests.size());
        assertTrue(downloads.getFirst().isCancelled());
        assertEquals("找到了？这回算它输啦。", requests.getLast().getText());
        assertEquals(config.getVoiceProfile().getReferenceAudioPath(),
                requests.getLast().getVoiceProfile().getReferenceAudioPath());
        controller.stop();
        assertTrue(downloads.getLast().isCancelled());
    }

    @Test
    void fixedTouchUsesExplicitReuseRouteWhileOrdinaryChatAndTextStayUncached() throws Exception {
        FakeSpeechService service = new FakeSpeechService();
        VoiceProfile neutral = profile("neutral", "neutral.wav");
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL, neutral), message -> { });
        var controller = new ChatSpeechController(service, profiles, true, message -> { }, false, true);
        controller.speakFixedPhraseAsync("**别戳啦**，我在呢。");
        controller.speakAssistantReplyAsync(new AssistantReply("别戳啦，我在呢。", "别戳啦，我在呢。", SpeechEmotion.NEUTRAL));
        controller.speakFullTextAsync("别戳啦，我在呢。");
        controller.speakBackgroundText("后台闲聊。");
        assertEquals(List.of("别戳啦，我在呢。"), service.fixedTexts);
        assertEquals(List.of("别戳啦，我在呢。", "别戳啦，我在呢。"), service.spokenTexts);
        controller.setAutoSpeakEnabled(false);
        controller.speakFixedPhraseAsync("静音。").join();
        assertEquals(1, service.fixedTexts.size());
    }

    @Test
    void hostedPreviewKeepsFixedVoiceAndSkipsAutomaticBackgroundSpeech() {
        FakeSpeechService service = new FakeSpeechService();
        VoiceProfile hosted = new VoiceProfile("fish-closure", tempDir.resolve("hosted-reference"),
                "Hosted reference", "zh");
        VoiceProfile question = new VoiceProfile("other-voice", tempDir.resolve("other-reference"),
                "Other reference", "zh");
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL, hosted,
                SpeechEmotion.QUESTION, question), message -> { }, true);
        var controller = new ChatSpeechController(service, profiles, true, message -> { }, false, true);

        assertTrue(controller.usesHostedVoice());
        assertFalse(controller.usesLocalQwen());
        controller.speakStartupGreetingIfIdle("自动启动问候。");
        controller.speakBackgroundText("自动闲聊或提醒。");
        controller.createSession().speakDesktop("新的自动提醒。",ChatSpeechController.DesktopSpeech.REMINDER).join();
        assertEquals(List.of("自动启动问候。"), service.spokenTexts);

        controller.speakAssistantReply(new AssistantReply("找到啦？", "找到啦？", SpeechEmotion.QUESTION));
        controller.speakFullText("再看一眼。");
        assertEquals(List.of("自动启动问候。", "找到啦？", "再看一眼。"), service.spokenTexts);
        assertEquals(List.of(hosted, hosted, hosted), service.spokenProfiles);
    }

    @Test
    void hostedQuotaFailureKeepsUsefulProviderMessageWithoutLegacyBackendLabel() {
        FakeSpeechService service = new FakeSpeechService();
        service.failureMessage = "Fish API 额度不足（HTTP 402）";
        VoiceProfile hosted = new VoiceProfile("fish-closure", tempDir.resolve("hosted-reference"),
                "Hosted reference", "zh");
        var profiles = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL, hosted), message -> { }, true);
        List<String> warnings = new ArrayList<>();
        var controller = new ChatSpeechController(service, profiles, true, warnings::add, false, true);
        controller.speakFullText("测试。");
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().contains("额度不足"));
        assertFalse(warnings.getFirst().contains("GPT-SoVITS"));
    }

    @Test
    void localQwenKeepsOneSpeakerAnchorAcrossQuestionAndTeasingReplies() throws Exception {
        FakeSpeechService service=new FakeSpeechService();
        VoiceProfile neutral=profile("neutral","neutral.wav");
        VoiceProfile question=profile("question","question.wav");
        VoiceProfile teasing=profile("teasing","teasing.wav");
        var profiles=new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,neutral,
                SpeechEmotion.QUESTION,question,SpeechEmotion.TEASING,teasing),m -> { });
        var controller=new ChatSpeechController(service,profiles,true,m -> { },true);
        controller.speakAssistantReply(new AssistantReply("完成了。","完成了。",SpeechEmotion.NEUTRAL));
        controller.speakAssistantReply(new AssistantReply("这次选哪个？","这次选哪个？",SpeechEmotion.QUESTION));
        controller.speakAssistantReply(new AssistantReply("不是吧，又找到一个小机关？","不是吧，又找到一个小机关？",SpeechEmotion.TEASING));
        assertEquals(List.of("neutral","neutral","neutral"),service.spokenProfiles.stream().map(VoiceProfile::getId).toList());
        assertEquals(List.of("完成了。","这次选哪个？","不是吧，又找到一个小机关？"),service.spokenTexts);
    }

    @Test
    void speaksSanitizedReply() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());

        controller.speakText("**博士**，资料在这里：https://example.com");

        assertEquals(List.of("博士，资料在这里。"), speechService.spokenTexts);
        assertEquals(1, speechService.stopCount);
    }

    @Test
    void speaksAssistantReplySpeechTextOnlyOnce() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());
        AssistantReply reply = new AssistantReply(
                "第一句。第二句？第三句！",
                "第一句。第二句？第三句！",
                SpeechEmotion.NEUTRAL
        );

        controller.speakAssistantReply(reply);

        assertEquals(List.of("第一句。第二句？第三句！"), speechService.spokenTexts);
        assertEquals(1, speechService.spokenProfiles.size());
    }

    @Test
    void usesDominantEmotionProfile() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());

        controller.speakAssistantReply(new AssistantReply("真的？", "真的？", SpeechEmotion.QUESTION));

        assertEquals("question", speechService.spokenProfiles.getFirst().getId());
    }

    @Test
    void directBubbleQuestionUsesQuestionVoiceWithoutNeedingModelEmotionMetadata() throws Exception {
        FakeSpeechService speechService=new FakeSpeechService();
        ChatSpeechController controller=controller(speechService,true,new ArrayList<>());
        controller.speakFullText("博士，现在要不要先休息一下？");
        assertEquals("question",speechService.spokenProfiles.getFirst().getId());
        controller.speakFullText("我正在假装很忙，配合一下。");
        assertEquals("neutral",speechService.spokenProfiles.getLast().getId());
    }

    @Test
    void skipsEmptySanitizedReply() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());

        controller.speakAssistantReply("""
                ```java
                System.out.println("skip");
                ```
                https://example.com
                """);

        assertTrue(speechService.spokenTexts.isEmpty());
        assertEquals(0, speechService.stopCount);
    }

    @Test
    void menuMuteStopsPlaybackAndRejectsEveryRouteBeforeAnyRequest() throws Exception {
        var service = new FakeSpeechService();
        var controller = controller(service, true, new ArrayList<>());
        var coach = controller.createSession();
        var reply = new AssistantReply("解释。", "提示。", SpeechEmotion.NEUTRAL);
        var events = new ArrayList<String>();
        controller.setSpeechLifecycleListener(listener(events));
        coach.speak(reply);
        long old = controller.speechRequestVersion();
        int stops = service.stopCount;
        controller.setMuted(true);
        assertEquals(stops + 1, service.stopCount);
        assertEquals(List.of("start", "finish"), events);
        assertFalse(controller.isAutoSpeakEnabled());
        long silent = controller.speechRequestVersion();
        assertTrue(silent > old);
        controller.setMuted(true);
        controller.speakAssistantReplyAsync(reply).join();
        controller.speakFullTextAsync("定时提醒。").join();
        controller.speakFixedPhraseAsync("触碰。").join();
        controller.speakBackgroundText("休息。");
        controller.speakStartupGreetingIfIdle("你好。").join();
        coach.speak(reply).join();
        controller.createSession().speakIfUnchanged(reply, silent).join();
        assertEquals(silent, controller.speechRequestVersion());
        assertEquals(stops + 1, service.stopCount);
        assertTrue(service.fixedTexts.isEmpty());
        assertEquals(List.of("提示。"), service.spokenTexts);
        controller.setMuted(false);
        service.futures.getFirst().complete(null);
        coach.speakIfUnchanged(reply, old).join();
        assertEquals(List.of("start", "finish"), events);
        assertEquals(1, service.spokenTexts.size());
        controller.speakFullText("新提示。");
        assertEquals(List.of("提示。", "新提示。"), service.spokenTexts);
        assertEquals(1, service.warmUpCount);
        controller.close();
    }

    @Test
    void savedMuteSkipsPreparationAndRespectsExistingOptOut() throws Exception {
        var service = new FakeSpeechService();
        var controller = new ChatSpeechController(service, registry(), true, m -> {}, false, false, true);
        controller.readyForSpeechFuture().join();
        controller.speakStartupGreetingIfIdle("问候。").join();
        controller.speakFixedPhraseAsync("触碰。").join();
        assertEquals(0, service.warmUpCount);
        assertTrue(service.fixedTexts.isEmpty() && service.spokenTexts.isEmpty());
        controller.setMuted(false);
        assertEquals(1, service.warmUpCount);
        controller.setAutoSpeakEnabled(false);
        controller.setMuted(true);
        controller.setMuted(false);
        assertFalse(controller.isAutoSpeakEnabled());
        controller.speakTextAsync("不要强制打开。").join();
        assertTrue(service.spokenTexts.isEmpty());
        controller.close();
    }

    @Test
    void disabledAutoSpeakDoesNotCallTtsAndStopsCurrentSpeechWhenTurnedOff() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());

        controller.setAutoSpeakEnabled(false);
        controller.speakAssistantReply("博士，测试。");

        assertTrue(speechService.spokenTexts.isEmpty());
        assertEquals(1, speechService.stopCount);
    }

    @Test
    void newReplyStopsPreviousSpeechWithoutBlockingNewReply() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());

        controller.speakAssistantReply("第一条。");
        controller.speakAssistantReply("第二条。");

        assertEquals(List.of("第一条。", "第二条。"), speechService.spokenTexts);
        assertEquals(2, speechService.stopCount);
    }

    @Test
    void quietingDesktopAnnouncementsOnlyStopsTheirOwnSpeechAndMuteBlocksEveryKind() throws Exception {
        var service = new FakeSpeechService();
        var controller = controller(service,true,new ArrayList<>());
        var automatic = controller.createSession();
        automatic.speakDesktop("休息。",ChatSpeechController.DesktopSpeech.REMINDER);
        int active = service.stopCount;
        automatic.stop();
        assertEquals(active+1,service.stopCount);
        automatic.speakDesktop("速报。",ChatSpeechController.DesktopSpeech.ANNOUNCEMENT);
        controller.speakFullText("用户主动要求。");
        int foreground = service.stopCount;
        automatic.stop();
        automatic.speakDesktop("迟到的早安。",ChatSpeechController.DesktopSpeech.GREETING).join();
        assertEquals(foreground,service.stopCount);
        controller.setMuted(true);
        long silent = controller.speechRequestVersion();
        for (var kind : ChatSpeechController.DesktopSpeech.values()) automatic.speakDesktop("不得启动。",kind).join();
        assertEquals(silent,controller.speechRequestVersion());
        assertEquals(List.of("休息。","速报。","用户主动要求。"),service.spokenTexts);
        controller.close();
    }

    @Test
    void delayedStartupGreetingDoesNotStopASpeechRequestOrReplay() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());
        controller.speakFullText("博士，日常朗读。");
        controller.speakStartupGreetingIfIdle("后台启动问候。").join();

        assertEquals(List.of("博士，日常朗读。"), speechService.spokenTexts);
        assertEquals(1, speechService.stopCount);

        FakeSpeechService idleService = new FakeSpeechService();
        ChatSpeechController idleController = controller(idleService, true, new ArrayList<>());
        idleController.speakStartupGreetingIfIdle("启动问候。");
        idleController.speakStartupGreetingIfIdle("重复问候。").join();
        assertEquals(List.of("启动问候。"), idleService.spokenTexts);
    }

    @Test
    void repeatedSameFailureWarningsAreCollapsed() throws Exception {
        List<String> warnings = new ArrayList<>();
        FakeSpeechService speechService = new FakeSpeechService();
        speechService.failureMessage = "语音合成失败，HTTP 400: bad request";
        ChatSpeechController controller = controller(speechService, true, warnings);

        controller.speakAssistantReply("第一条。");
        controller.speakAssistantReply("第二条。");

        assertEquals(1, warnings.size());
    }

    @Test
    void ttsFailureDoesNotEscapeChatFlow() throws Exception {
        List<String> warnings = new ArrayList<>();
        FakeSpeechService speechService = new FakeSpeechService();
        speechService.failureMessage = "Connection refused";
        ChatSpeechController controller = controller(speechService, true, warnings);

        assertDoesNotThrow(() -> controller.speakAssistantReply(new AssistantReply(
                "文字已经显示。",
                "文字已经显示。",
                SpeechEmotion.NEUTRAL
        )));
    }

    @Test
    void speakTextAsyncReturnsFailedFutureWhenTtsFails() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        speechService.failureMessage = "Connection refused";
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());

        CompletableFuture<Void> speechFuture = controller.speakTextAsync("博士，启动问候测试。");

        assertTrue(speechFuture.isCompletedExceptionally());
    }

    @Test
    void fullTextSpeechKeepsDisplayedBubbleTextIntact() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());
        String bubbleText = "天气有点冷，出门记得加一件外套。".repeat(8) + "最后这句也应该被朗读。";

        controller.speakText(bubbleText);
        controller.speakFullText(bubbleText);

        assertEquals(2, speechService.spokenTexts.size());
        assertTrue(speechService.spokenTexts.getFirst()
                .codePointCount(0, speechService.spokenTexts.getFirst().length())
                <= SpeechTextSanitizer.MAX_SEGMENT_CODE_POINTS);
        assertFalse(speechService.spokenTexts.getFirst().contains("最后这句也应该被朗读。"));
        assertEquals(SpeechTextSanitizer.sanitizeFull(bubbleText), speechService.spokenTexts.getLast());
        assertTrue(speechService.spokenTexts.getLast().contains("最后这句也应该被朗读。"));
    }

    @Test
    void readyFutureCompletesAfterWarmup() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        CompletableFuture<Void> warmUpFuture = new CompletableFuture<>();
        speechService.warmUpFuture = warmUpFuture;

        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());

        assertEquals(1, speechService.warmUpCount);
        assertFalse(controller.readyForSpeechFuture().isDone());

        warmUpFuture.complete(null);

        assertTrue(controller.readyForSpeechFuture().isDone());
    }

    @Test
    void notifiesSpeechLifecycleAroundActiveSpeech() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        List<String> events = new ArrayList<>();
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());
        controller.setSpeechLifecycleListener(listener(events));

        controller.speakAssistantReply("第一条。");

        assertEquals(List.of("start"), events);

        speechService.futures.getFirst().complete(null);

        assertEquals(List.of("start", "finish"), events);
    }

    @Test
    void stopFinishesActiveSpeechLifecycle() throws Exception {
        FakeSpeechService speechService = new FakeSpeechService();
        List<String> events = new ArrayList<>();
        ChatSpeechController controller = controller(speechService, true, new ArrayList<>());
        controller.setSpeechLifecycleListener(listener(events));

        controller.speakAssistantReply("第一条。");
        controller.stop();

        assertEquals(List.of("start", "finish"), events);
    }

    @Test
    void bundledOnlySpeechUsesRealLifecycleAndTemporaryCleanupWithoutDynamicSuccess() throws Exception {
        var player = new RecordingPlayer();
        var warnings = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var events = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var unavailable = new app.voice.VoiceSynthesisException("Dynamic voice is not configured");
        var controller = ChatSpeechController.fromBundledVoice(true, player, warnings::add, unavailable, false);
        controller.setSpeechLifecycleListener(listener(events));
        controller.readyForSpeechFuture().get(3, java.util.concurrent.TimeUnit.SECONDS);
        var speech = controller.speakFixedPhraseAsync("别戳啦，我在呢。");
        Path audio = player.files.poll(3, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(audio != null && Files.size(audio) > 44);
        assertEquals(List.of("start"), events);
        player.finish();
        speech.get(3, java.util.concurrent.TimeUnit.SECONDS);
        assertFalse(Files.exists(audio));
        assertEquals(List.of("start", "finish"), events);
        assertTrue(warnings.isEmpty());

        var failed = controller.speakFullTextAsync("别戳啦，我在呢。");
        assertTrue(failed.isCompletedExceptionally());
        assertTrue(assertThrows(java.util.concurrent.CompletionException.class, failed::join)
                .getCause() == unavailable);
        assertTrue(player.files.isEmpty());
        assertTrue(warnings.getLast().contains("Dynamic voice is not configured"));
        assertTrue(controller.speakFixedPhraseAsync("未登记的固定文字。").isCompletedExceptionally());
        assertTrue(player.files.isEmpty());
    }

    @Test
    void bundledOnlySpeechHonorsInitialMuteStopReplacementAndUnmute() throws Exception {
        var player = new RecordingPlayer();
        var events = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var controller = ChatSpeechController.fromBundledVoice(false, player, message -> { },
                new app.voice.VoiceSynthesisException("No dynamic backend"), false);
        controller.setSpeechLifecycleListener(listener(events));
        controller.speakFixedPhraseAsync("别戳啦，我在呢。").join();
        assertTrue(player.files.isEmpty());
        assertTrue(events.isEmpty());
        controller.setAutoSpeakEnabled(true);
        var first = controller.speakFixedPhraseAsync("别戳啦，我在呢。");
        Path firstAudio = player.files.poll(3, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(firstAudio != null && Files.exists(firstAudio));
        var second = controller.speakFixedPhraseAsync("我正在假装很忙，配合一下。");
        Path secondAudio = player.files.poll(3, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(secondAudio != null && Files.exists(secondAudio));
        assertTrue(first.isCompletedExceptionally());
        assertFalse(Files.exists(firstAudio));
        controller.setAutoSpeakEnabled(false);
        assertTrue(second.isCompletedExceptionally());
        assertFalse(Files.exists(secondAudio));
        assertEquals(List.of("start", "finish"), events);
        controller.speakFixedPhraseAsync("别戳啦，我在呢。").join();
        assertTrue(player.files.isEmpty());
        controller.setAutoSpeakEnabled(true);
        var last = controller.speakFixedPhraseAsync("别戳啦，我在呢。");
        Path lastAudio = player.files.poll(3, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(lastAudio != null && Files.exists(lastAudio));
        controller.stop();
        assertTrue(last.isCompletedExceptionally());
        assertFalse(Files.exists(lastAudio));
        assertEquals(List.of("start", "finish", "start", "finish"), events);
    }

    @Test
    void selectedFishWithoutAKeyUsesOnlyItsExactDefaultIdentityAndPreservesMute() throws Exception {
        var settings = new Properties(); settings.setProperty("voice.autoSpeak", "false");
        var missing = assertThrows(FishAudioConfig.MissingApiKeyException.class,
                () -> FishAudioConfig.fromProperties(settings));
        var player = new RecordingPlayer();
        var controller = ChatSpeechController.fromMissingFishKey(missing, player, message -> { });
        assertFalse(controller.isAutoSpeakEnabled());
        assertTrue(controller.usesHostedVoice());
        controller.speakFixedPhraseAsync("别戳啦，我在呢。").join();
        assertTrue(player.files.isEmpty());
        controller.setAutoSpeakEnabled(true);
        var speaking = controller.speakFixedPhraseAsync("别戳啦，我在呢。");
        Path copy = player.files.poll(3, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(copy != null && Files.exists(copy));
        player.finish(); speaking.get(3, java.util.concurrent.TimeUnit.SECONDS);
        assertFalse(Files.exists(copy));
        assertTrue(controller.speakFullTextAsync("普通动态朗读。").isCompletedExceptionally());
        for (String[] changed : new String[][]{{"fish.model", "drama-3"},
                {"fish.referenceId", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}, {"fish.baseUrl", "https://example.invalid"}}) {
            var other = new Properties(); other.setProperty(changed[0], changed[1]);
            var error = assertThrows(FishAudioConfig.MissingApiKeyException.class,
                    () -> FishAudioConfig.fromProperties(other));
            var unavailable = ChatSpeechController.fromMissingFishKey(error, player, message -> { });
            assertTrue(unavailable.speakFixedPhraseAsync("别戳啦，我在呢。").isCompletedExceptionally());
            assertTrue(player.files.isEmpty());
        }
    }

    private static final class RecordingPlayer implements VoiceAudioPlayer {
        private final java.util.concurrent.BlockingQueue<Path> files = new java.util.concurrent.LinkedBlockingQueue<>();
        private CompletableFuture<Void> playback;
        @Override public void play(Path path) { playAndWait(path); }
        @Override public synchronized CompletableFuture<Void> playAndWait(Path path) {
            playback = new CompletableFuture<>(); files.add(path); return playback;
        }
        @Override public void stop() {
            CompletableFuture<Void> active;
            synchronized (this) { active = playback; playback = null; }
            if (active != null) active.cancel(true);
        }
        private void finish() {
            CompletableFuture<Void> active;
            synchronized (this) { active = playback; playback = null; }
            active.complete(null);
        }
    }

    private ChatSpeechController controller(
            FakeSpeechService speechService,
            boolean autoSpeakEnabled,
            List<String> warnings
    ) throws IOException {
        return new ChatSpeechController(
                speechService,
                registry(),
                autoSpeakEnabled,
                warnings::add
        );
    }

    private VoiceProfileRegistry registry() throws IOException {
        VoiceProfile neutral = profile("neutral", "neutral.wav");
        VoiceProfile question = profile("question", "question.wav");
        return new VoiceProfileRegistry(
                Map.of(
                        SpeechEmotion.NEUTRAL, neutral,
                        SpeechEmotion.QUESTION, question
                ),
                message -> {
                }
        );
    }

    private VoiceProfile profile(String id, String fileName) throws IOException {
        Path audioPath = tempDir.resolve(fileName);
        Files.write(audioPath, "RIFF".getBytes(StandardCharsets.US_ASCII));
        return new VoiceProfile(id, audioPath, "参考文本。", "zh");
    }

    private SpeechLifecycleListener listener(List<String> events) {
        return new SpeechLifecycleListener() {
            @Override
            public void onSpeechStarted() {
                events.add("start");
            }

            @Override
            public void onSpeechFinished() {
                events.add("finish");
            }
        };
    }

    private static final class FakeSpeechService implements AssistantSpeechService {
        private final List<String> spokenTexts = new ArrayList<>();
        private final List<String> fixedTexts = new ArrayList<>();
        private final List<VoiceProfile> spokenProfiles = new ArrayList<>();
        private final List<CompletableFuture<Void>> futures = new ArrayList<>();
        private CompletableFuture<Void> warmUpFuture = CompletableFuture.completedFuture(null);
        private int warmUpCount;
        private int stopCount;
        private String failureMessage;
        private boolean failStop;

        @Override
        public CompletableFuture<Void> warmUp(VoiceProfile profile) {
            warmUpCount++;
            return warmUpFuture;
        }

        @Override
        public CompletableFuture<Void> speak(String text, VoiceProfile profile) {
            spokenTexts.add(text);
            spokenProfiles.add(profile);
            return nextFuture();
        }

        @Override
        public CompletableFuture<Void> speakFixedPhrase(String text, VoiceProfile profile) {
            fixedTexts.add(text);
            return nextFuture();
        }

        private CompletableFuture<Void> nextFuture() {
            if (failureMessage != null) {
                return CompletableFuture.failedFuture(new RuntimeException(failureMessage));
            }

            CompletableFuture<Void> future = new CompletableFuture<>();
            futures.add(future);
            return future;
        }

        @Override
        public void stop() {
            stopCount++;
            if (failStop) throw new IllegalStateException("synthetic device unavailable");
        }
    }
}
