package app.ui.account;

import app.billing.*;
import app.character.CharacterActivityListener;
import app.service.*;
import app.voice.VoiceProfileRegistry;
import app.voice.model.*;
import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static app.ui.account.AccountFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class AccountQueriesTest {
    @Test void costsAndFundingUseSeparateConciseSpeechThroughTheExistingSpeechController() throws Exception {
        var service = new AccountFixtures(); var bubbles = new ArrayList<String>(); var spoken = new LinkedBlockingQueue<String>();
        var speech = speech(spoken, new LinkedBlockingQueue<>());
        var queries = edt(() -> new AccountQueries(service, () -> speech, CharacterActivityListener.NONE, bubbles::add, value -> {}));
        try {
            edt(queries::costs).get(3,TimeUnit.SECONDS); assertTrue(spoken.poll(3,TimeUnit.SECONDS).contains("0.1美元"));
            edt(queries::balance).get(3,TimeUnit.SECONDS); String balance = spoken.poll(3,TimeUnit.SECONDS);
            assertTrue(balance.contains("8.9美元")); assertFalse(balance.contains("0.1美元"));
            edt(() -> queries.sync(new java.math.BigDecimal("4.99"))).get(3,TimeUnit.SECONDS);
            assertTrue(spoken.poll(3,TimeUnit.SECONDS).contains("采购费")); assertEquals(3,service.queries.get());
        } finally { edt(() -> { queries.close(); return null; }); speech.close(); }
    }
    @Test void overviewQueriesOnceAndFeedbackWaitsForItsOwnedSpeechToFinish() throws Exception {
        var service = new AccountFixtures(); var spoken = new LinkedBlockingQueue<String>();
        var audio = new LinkedBlockingQueue<CompletableFuture<Void>>(); var speech = speech(spoken, audio);
        var feedback = new AtomicInteger();
        var queries = edt(() -> new AccountQueries(service, () -> speech, CharacterActivityListener.NONE,
                value -> {}, value -> {}, feedback::incrementAndGet));
        try {
            edt(queries::overview).get(3, TimeUnit.SECONDS);
            assertEquals(1, service.queries.get());
            String text = spoken.poll(3, TimeUnit.SECONDS);
            assertNotNull(text); assertTrue(text.contains("0.1美元")); assertTrue(text.contains("8.9美元"));
            var playing = audio.poll(3, TimeUnit.SECONDS); assertNotNull(playing); assertEquals(0, feedback.get());
            playing.complete(null); await(() -> feedback.get() == 1);
            edt(queries::overview).get(3, TimeUnit.SECONDS);
            var superseded = audio.poll(3, TimeUnit.SECONDS); assertNotNull(superseded);
            speech.speakFullText("较新的对话。");
            superseded.complete(null); edt(() -> null); assertEquals(1, feedback.get());
            var foreground = audio.poll(3, TimeUnit.SECONDS); assertNotNull(foreground);
            edt(() -> { queries.close(); return null; }); assertFalse(foreground.isCancelled());
            foreground.complete(null); edt(() -> null); assertEquals(1, feedback.get());
        } finally { edt(() -> { queries.close(); return null; }); speech.close(); }
    }

    @Test void closingTheAccountOwnerSuppressesTheCompletionCueOfItsPlayingReport() throws Exception {
        var service=new AccountFixtures();var audio=new LinkedBlockingQueue<CompletableFuture<Void>>();
        var speech=speech(new LinkedBlockingQueue<>(),audio);var cues=new AtomicInteger();
        var queries=edt(()->new AccountQueries(service,()->speech,CharacterActivityListener.NONE,value->{},value->{},cues::incrementAndGet));
        try {
            edt(queries::overview).get(3,TimeUnit.SECONDS);var playing=audio.poll(3,TimeUnit.SECONDS);assertNotNull(playing);
            edt(()->{queries.close();return null;});playing.complete(null);edt(()->null);assertEquals(0,cues.get());
        }finally{edt(()->{queries.close();return null;});speech.close();}
    }

    @Test void errorsHaveAnIndependentPresentationRouteForVoiceOnlyWorkbenchReports() throws Exception {
        var service=new AccountFixtures();var errors=new ArrayList<String>();var normal=new ArrayList<String>();
        var queries=edt(()->new AccountQueries(service,()->null,CharacterActivityListener.NONE,normal::add,value->{},()->{},errors::add));
        try {
            edt(queries::overview).get(3,TimeUnit.SECONDS);assertTrue(errors.isEmpty());
            assertTrue(normal.getLast().contains("0.1美元"));assertTrue(normal.getLast().contains("8.9美元"));
            service.responses.add(CompletableFuture.failedFuture(new BalanceException("missing",BalanceException.Action.CONFIGURE_OPENAI_ADMIN)));
            assertThrows(ExecutionException.class,()->edt(queries::overview).get(3,TimeUnit.SECONDS));
            assertEquals(1,errors.size());assertTrue(errors.getFirst().contains("账户管理"));
            assertFalse(normal.getLast().contains("账户管理"));
        }finally{edt(()->{queries.close();return null;});}
    }

    @Test void duplicateQueriesAndLateResultsCannotEscapeCancellationOrClose() throws Exception {
        var service = new AccountFixtures(); var pending = new CompletableFuture<BalanceReport>() { public boolean cancel(boolean value) { return false; } }; service.responses.add(pending);
        var bubbles = new ArrayList<String>(); var thinking = new AtomicInteger();
        var activity = new CharacterActivityListener() { public Runnable thinkingStarted() { thinking.incrementAndGet(); return thinking::decrementAndGet; } };
        var queries = edt(() -> new AccountQueries(service, () -> null, activity, bubbles::add, value -> {}));
        var first = edt(queries::costs); var second = edt(queries::balance); assertTrue(second.isCompletedExceptionally()); assertEquals(1,service.queries.get());
        edt(() -> { assertEquals(1,thinking.get()); queries.close(); return null; }); assertTrue(first.isCancelled()); assertEquals(0,thinking.get());
        int messages = bubbles.size(); pending.complete(service.report()); edt(() -> null); assertEquals(messages,bubbles.size()); assertEquals(1,service.closes.get());
    }
    @Test void aDelayedAccountReplyAndClosingItNeverInterruptNewerForegroundSpeech() throws Exception {
        var service = new AccountFixtures(); var response = new CompletableFuture<BalanceReport>(); service.responses.add(response);
        var spoken = new LinkedBlockingQueue<String>(); var audio = new LinkedBlockingQueue<CompletableFuture<Void>>(); var speech = speech(spoken,audio);
        var bubbles = new ArrayList<String>(); var queries = edt(() -> new AccountQueries(service, () -> speech, CharacterActivityListener.NONE,bubbles::add,value -> {}));
        try {
            var request = edt(queries::costs); speech.speakFullText("后来的对话。"); assertEquals("后来的对话。",spoken.poll(3,TimeUnit.SECONDS));
            var foreground = audio.poll(3,TimeUnit.SECONDS); response.complete(service.report()); request.get(3,TimeUnit.SECONDS);
            assertNull(spoken.poll(100,TimeUnit.MILLISECONDS)); assertEquals(1,bubbles.size());
            edt(() -> { queries.close(); return null; }); assertFalse(foreground.isCancelled()); foreground.complete(null);
        } finally { edt(() -> { queries.close(); return null; }); speech.close(); }
    }
    @Test void missingCredentialDirectsTheUserToManagementInsteadOfTreatingItAsZeroBalance() throws Exception {
        var service = new AccountFixtures(); service.responses.add(CompletableFuture.failedFuture(new BalanceException("请配置 Admin key",BalanceException.Action.CONFIGURE_OPENAI_ADMIN)));
        var bubbles = new ArrayList<String>();var queries = edt(() -> new AccountQueries(service,()->null,CharacterActivityListener.NONE,bubbles::add,value -> {}));
        try { assertThrows(ExecutionException.class,()->edt(queries::balance).get(3,TimeUnit.SECONDS)); assertTrue(bubbles.getLast().contains("账户管理")); assertFalse(bubbles.getLast().contains("0.0")); }
        finally { edt(() -> { queries.close();return null; }); }
    }
    @Test void lowFundsUseTeasingAndEmptyFundsKeepTheExistingNeutralAnchor() throws Exception {
        var service=new AccountFixtures();service.funds=new java.math.BigDecimal("4.99");
        var teasing=new VoiceProfile("teasing",Path.of("unused.wav"),"示例","zh");
        var neutral=new VoiceProfile("neutral",Path.of("unused.wav"),"示例","zh");
        var serious=new VoiceProfile("serious",Path.of("unused.wav"),"示例","zh");
        var used=new LinkedBlockingQueue<VoiceProfile>();
        var speech=new ChatSpeechController(new AssistantSpeechService(){
            public CompletableFuture<Void> speak(String text,VoiceProfile profile){used.add(profile);return CompletableFuture.completedFuture(null);}
            public void stop(){}
        },new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,neutral,SpeechEmotion.TEASING,teasing,SpeechEmotion.SERIOUS,serious),message->{},true),true,message->{});
        var queries=edt(()->new AccountQueries(service,()->speech,CharacterActivityListener.NONE,value->{},value->{}));
        try {
            edt(queries::balance).get(3,TimeUnit.SECONDS);assertSame(teasing,used.poll(3,TimeUnit.SECONDS));
            service.funds=java.math.BigDecimal.ZERO;edt(queries::balance).get(3,TimeUnit.SECONDS);assertSame(neutral,used.poll(3,TimeUnit.SECONDS)); // Existing VoiceProfileRegistry maps SERIOUS to the neutral anchor.
        }finally{edt(()->{queries.close();return null;});speech.close();}
    }
    static ChatSpeechController speech(BlockingQueue<String> spoken, BlockingQueue<CompletableFuture<Void>> audio) {
        var registry = new VoiceProfileRegistry(Map.of(SpeechEmotion.NEUTRAL,new VoiceProfile("fixture",Path.of("unused.wav"),"示例","zh")), message -> {},true);
        return new ChatSpeechController(new AssistantSpeechService() {
            public CompletableFuture<Void> speak(String text,VoiceProfile profile) { spoken.add(text);var future=new CompletableFuture<Void>();audio.add(future);return future; }
            public void stop() { }
        },registry,true,message -> {});
    }
}
