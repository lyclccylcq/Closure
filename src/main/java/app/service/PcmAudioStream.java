package app.service;

import javax.sound.sampled.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Play WAV fragments or raw PCM on one continuous, buffered output line. */
public final class PcmAudioStream implements VoiceAudioStream.Pcm {
    @FunctionalInterface
    interface LineFactory {
        SourceDataLine create(AudioFormat format) throws LineUnavailableException;
    }

    public record Snapshot(int lineOpens,int startEvents,int unexpectedStops,long framesWritten,
                           float sampleRate,long firstPlaybackNanos,boolean drained) { }

    private final LineFactory lines;
    private final VoiceAudioPlayer.Events events;
    private final ExecutorService writer=Executors.newSingleThreadExecutor(command->{
        Thread thread=new Thread(command,"closure-pcm-playback");
        thread.setDaemon(true);
        return thread;
    });
    private final Set<CompletableFuture<Void>> pending=ConcurrentHashMap.newKeySet();
    private final AtomicBoolean cancelled=new AtomicBoolean();
    private final AtomicInteger lineOpens=new AtomicInteger();
    private final AtomicInteger starts=new AtomicInteger();
    private final AtomicInteger unexpectedStops=new AtomicInteger();
    private final AtomicLong firstPlayback=new AtomicLong();
    private CompletableFuture<Void> tail=CompletableFuture.completedFuture(null);
    private CompletableFuture<Void> finished;
    private volatile SourceDataLine line;
    private volatile AudioFormat format;
    private volatile long framesWritten;
    private volatile boolean draining;
    private volatile boolean drained;
    private boolean started;
    private int prebufferBytes;

    public PcmAudioStream(){
        this(AudioSystem::getSourceDataLine);
    }

    PcmAudioStream(LineFactory lines){ this(lines, VoiceAudioPlayer.Events.NONE); }

    PcmAudioStream(VoiceAudioPlayer.Events events){ this(AudioSystem::getSourceDataLine, events); }

    PcmAudioStream(LineFactory lines, VoiceAudioPlayer.Events events) {
        this.lines=lines;
        this.events=events;
    }

    @Override
    public synchronized CompletableFuture<Void> append(Path wav){
        if(finished!=null) return CompletableFuture.failedFuture(new IllegalStateException("Speech stream already ended"));
        return enqueue(()->write(wav));
    }

    @Override
    public synchronized CompletableFuture<Void> appendPcm(byte[] samples, int sampleRate) {
        if (finished != null) return CompletableFuture.failedFuture(new IllegalStateException("Speech stream already ended"));
        if (samples.length == 0 || samples.length % 2 != 0 || sampleRate <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Expected complete PCM16 frames"));
        }
        return enqueue(() -> {
            prepareLine(new AudioFormat(sampleRate, 16, 1, true, false));
            writeSamples(samples, samples.length);
        });
    }

    @Override
    public synchronized CompletableFuture<Void> finish(){
        if(finished==null){
            finished=enqueue(()->{
                SourceDataLine current=line;
                if(current!=null){
                    draining=true;
                    if(!started){current.start();started=true;}
                    current.drain();
                    checkCancelled();
                    drained=true;
                }
                closeLine(false);
            });
            finished.whenComplete((unused,error)->writer.shutdown());
        }
        return finished;
    }

    @Override
    public void cancel(){
        if(!cancelled.compareAndSet(false,true)) return;
        for(var future:List.copyOf(pending)) future.cancel(false);
        try { closeLine(true); }
        finally { writer.shutdownNow(); }
    }

    public Snapshot snapshot(){
        AudioFormat current=format;
        return new Snapshot(lineOpens.get(),starts.get(),unexpectedStops.get(),framesWritten,
                current==null ? 0 : current.getSampleRate(),firstPlayback.get(),drained);
    }

    private CompletableFuture<Void> enqueue(IoAction action){
        if(cancelled.get()) return CompletableFuture.failedFuture(new CancellationException("Speech stopped"));
        tail=tail.thenRunAsync(()->{
            checkCancelled();
            try {
                action.run();
            } catch(CancellationException error){
                throw error;
            } catch(Exception error){
                throw new CompletionException(error);
            }
        },writer);
        CompletableFuture<Void> next=tail;
        pending.add(next);
        next.whenComplete((unused,error)->{
            pending.remove(next);
            if(error!=null && !cancelled.get()){
                try { closeLine(true); }
                finally { writer.shutdown(); }
            }
        });
        return next;
    }

    private void write(Path wav) throws Exception {
        try(AudioInputStream input=AudioSystem.getAudioInputStream(wav.toFile())){
            AudioFormat incoming=input.getFormat();
            if(!AudioFormat.Encoding.PCM_SIGNED.equals(incoming.getEncoding())
                    || incoming.getSampleSizeInBits()!=16 || incoming.isBigEndian()
                    || incoming.getFrameSize()<=0 || incoming.getSampleRate()<=0){
                throw new IOException("Expected little-endian PCM16 speech audio");
            }
            prepareLine(incoming);
            byte[] bytes=new byte[incoming.getFrameSize()*1024];
            int count;
            while((count=input.read(bytes))!=-1) writeSamples(bytes, count);
        }
    }

    private void prepareLine(AudioFormat incoming) throws IOException, LineUnavailableException {
        if (format == null) openLine(incoming);
        else if (!format.matches(incoming)) throw new IOException("Speech fragment format changed mid-stream");
    }

    private void writeSamples(byte[] bytes, int count) throws IOException {
        SourceDataLine current = line;
        checkCancelled();
        if (current == null) throw new CancellationException("Audio output closed");
        int frameSize = format.getFrameSize();
        // A write must fit even before start(), while the device cannot consume its buffer.
        int block = Math.max(frameSize, Math.min(frameSize * 1024, current.getBufferSize() / 2 / frameSize * frameSize));
        int offset = 0;
        while (offset < count) {
            checkCancelled();
            int copied = current.write(bytes, offset, Math.min(block, count - offset));
            checkCancelled();
            if (copied <= 0) throw new IOException("Audio output stopped accepting samples");
            offset += copied;
            framesWritten += copied / frameSize;
            if (!started && framesWritten * frameSize >= prebufferBytes) {
                current.start();
                started = true;
            }
        }
    }

    private void openLine(AudioFormat incoming) throws LineUnavailableException {
        checkCancelled();
        SourceDataLine created=lines.create(incoming);
        try {
            int bufferBytes=(int)incoming.getSampleRate()*incoming.getFrameSize();
            created.addLineListener(event->{
                if(event.getType()==LineEvent.Type.START){
                    starts.incrementAndGet();
                    firstPlayback.compareAndSet(0,System.nanoTime());
                    if (!cancelled.get() && !drained) events.started();
                } else if(event.getType()==LineEvent.Type.STOP && !draining && !cancelled.get()){
                    unexpectedStops.incrementAndGet();
                    events.paused();
                }
            });
            created.open(incoming,bufferBytes);
            synchronized(this){
                checkCancelled();
                format=incoming;
                prebufferBytes=Math.max(incoming.getFrameSize(),Math.min(
                        (int)(incoming.getSampleRate()*incoming.getFrameSize()*0.24),created.getBufferSize()/2));
                line=created;
                lineOpens.incrementAndGet();
            }
        } catch(RuntimeException | LineUnavailableException error){
            created.close();
            throw error;
        }
    }

    private void closeLine(boolean discard){
        SourceDataLine current;
        synchronized(this){current=line;line=null;}
        if(current==null) return;
        try {
            current.stop();
            if(discard) current.flush();
        } finally {
            current.close();
        }
    }

    private void checkCancelled(){
        if(cancelled.get()) throw new CancellationException("Speech stopped");
    }

    @FunctionalInterface
    private interface IoAction { void run() throws Exception; }
}
