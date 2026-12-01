package dev.anya.crmp.client;

import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.Sound;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.client.sounds.WeighedSoundEvents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.ConstantFloat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** One non-positional streaming voice. The controller always stops it before starting another. */
final class MusicVoice extends AbstractTickableSoundInstance {
    private static final ResourceLocation STREAM_ANCHOR = ResourceLocation.parse("crmp:explore");
    private static final ConcurrentLinkedQueue<Mp3AudioStream> STOPPED_STREAMS = new ConcurrentLinkedQueue<>();
    private static final ThreadPoolExecutor STREAM_OPEN = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(4), task -> { Thread thread = new Thread(task, "CRMP-mp3-stream"); thread.setDaemon(true); return thread; },
            new ThreadPoolExecutor.AbortPolicy()) {
        @Override protected void afterExecute(Runnable task, Throwable error) {
            super.afterExecute(task, error);
            Mp3AudioStream stream;
            while ((stream = STOPPED_STREAMS.poll()) != null)
                try { stream.close(); } catch (IOException | RuntimeException ignored) { }
        }
    };
    private final Path privateMp3;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicReference<Mp3AudioStream> openedStream = new AtomicReference<>();
    private volatile String streamError = "";

    MusicVoice(ResourceLocation sound) {
        this(sound, null);
    }

    MusicVoice(ResourceLocation sound, Path privateMp3) {
        super(SoundEvent.createVariableRangeEvent(sound), SoundSource.MUSIC, RandomSource.create());
        this.privateMp3 = privateMp3;
        this.relative = true;
        this.attenuation = Attenuation.NONE;
        this.looping = false;
        this.delay = 0;
        this.volume = 0.0001f;
        this.pitch = 1;
    }

    @Override public WeighedSoundEvents resolve(SoundManager manager) {
        if (privateMp3 == null) return super.resolve(manager);
        WeighedSoundEvents anchor = manager.getSoundEvent(STREAM_ANCHOR);
        if (anchor == null) return null;
        // A valid event supplies Minecraft's bookkeeping. The real imported ID is
        // retained on this instance, and the stream always comes from the MP3.
        // Force streaming so a pack override can never select the anchor's Ogg.
        this.sound = new Sound(getLocation().toString(), ConstantFloat.of(1), ConstantFloat.of(1),
                1, Sound.Type.FILE, true, false, 16);
        return anchor;
    }

    @Override public CompletableFuture<AudioStream> getStream(SoundBufferLibrary buffers, Sound sound, boolean looping) {
        if (privateMp3 == null) return buffers.getStream(sound.getPath(), looping);
        try {
            return CompletableFuture.<AudioStream>supplyAsync(() -> {
                try {
                    Mp3AudioStream stream = new Mp3AudioStream(privateMp3, cancelled::get);
                    closeAsync(openedStream.getAndSet(stream));
                    if (cancelled.get()) {
                        closeAsync(openedStream.getAndSet(null));
                        throw new CancellationException("MP3 voice was stopped before it opened");
                    }
                    return stream;
                } catch (IOException error) {
                    throw new CompletionException(error);
                }
            }, STREAM_OPEN).whenComplete((stream, error) -> {
                if (error != null && !cancelled.get()) {
                    streamError = "Private MP3 playback failed; reload the local songpack";
                    cancelled.set(true);
                }
            });
        } catch (RuntimeException error) {
            streamError = "Private MP3 playback queue is busy";
            return CompletableFuture.failedFuture(error);
        }
    }
    @Override public void tick() {}
    @Override public boolean canStartSilent() { return true; }
    void gain(float value) { volume = Math.max(0, value); }
    String streamError() { return streamError; }
    void finish() {
        cancelled.set(true);
        // SoundEngine may discard a deferred attach after its channel is released.
        // Retain and close that stream ourselves, without doing file IO on this tick.
        closeAsync(openedStream.getAndSet(null));
        stop();
    }

    private static void closeAsync(Mp3AudioStream stream) {
        if (stream == null) return;
        STOPPED_STREAMS.add(stream);
        try { STREAM_OPEN.execute(() -> { }); }
        catch (java.util.concurrent.RejectedExecutionException busy) {
            // A full queue already guarantees a worker task that drains closures.
        }
    }
}

