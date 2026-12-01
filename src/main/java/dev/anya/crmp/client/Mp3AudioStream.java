package dev.anya.crmp.client;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.BitstreamException;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.JavaLayerException;
import javazoom.jl.decoder.SampleBuffer;
import net.minecraft.client.sounds.AudioStream;
import org.lwjgl.system.MemoryUtil;

import javax.sound.sampled.AudioFormat;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * A bounded, pure-Java MP3-to-PCM stream for already verified private local files.
 * JLayer remains an unmodified, separately replaceable Jar-in-Jar dependency.
 * No executable converter, network access, or soundtrack redistribution is involved.
 */
public final class Mp3AudioStream implements AudioStream {
    public static final String VALIDATION_CACHE_VERSION = "jlayer-1.0.1-pcm16-v1";
    private static final long MAX_FILE_BYTES = 32L * 1024 * 1024;
    private static final int MAX_TAG_BYTES = 1024 * 1024;
    private static final int MAX_READ_BYTES = 4 * 1024 * 1024;
    private static final int MAX_SECONDS = 300;
    private static final int[] MPEG1_BITRATES = {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0};
    private static final int[] MPEG2_BITRATES = {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0};
    private static final int[] SAMPLE_RATES = {44100, 48000, 32000};
    private static final AtomicLong VALIDATIONS = new AtomicLong();
    private static final AtomicLong PLAYBACK_STREAMS = new AtomicLong();
    private static final AtomicLong PLAYBACK_PCM_BYTES = new AtomicLong();
    private static final AtomicLong FAILURES = new AtomicLong();

    public record Validation(int sampleRate, int channels, long frames, double seconds) { }
    private record Structure(int sampleRate, int channels, int samplesPerFrame, long frames) { }

    private final InputStream input;
    private final Bitstream bitstream;
    private final Decoder decoder = new Decoder();
    private final BooleanSupplier cancelled;
    private final Structure structure;
    private final AudioFormat format;
    private final boolean playback;
    private short[] samples = new short[0];
    private int sampleOffset, sampleLength;
    private long decodedFrames, decodedSamples;
    private boolean eof, closed;

    /** Construction/first decoding belongs to the bounded audio worker, never a game tick. */
    public Mp3AudioStream(Path path, BooleanSupplier cancelled) throws IOException {
        this(path, cancelled, true);
    }

    private Mp3AudioStream(Path path, BooleanSupplier cancelled, boolean playback) throws IOException {
        this.cancelled = cancelled;
        this.playback = playback;
        this.structure = inspect(path, cancelled);
        this.format = new AudioFormat(structure.sampleRate(), 16, structure.channels(), true, false);
        this.input = new BufferedInputStream(Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
        Bitstream opened = null;
        try {
            opened = new Bitstream(input);
            this.bitstream = opened;
            if (!decodeFrame()) throw new IOException("MP3 contains no decodable audio");
            if (playback) PLAYBACK_STREAMS.incrementAndGet();
        } catch (IOException | RuntimeException failure) {
            if (opened != null) try { opened.close(); } catch (BitstreamException ignored) { }
            try { input.close(); } catch (IOException ignored) { }
            FAILURES.incrementAndGet();
            throw failure;
        }
    }

    /** Fully decode before activating a newly imported revision; no OpenAL/game state is accessed. */
    public static Validation validate(Path path, BooleanSupplier cancelled) throws IOException {
        VALIDATIONS.incrementAndGet();
        try (Mp3AudioStream stream = new Mp3AudioStream(path, cancelled, false)) {
            while (stream.decodeFrame()) { /* bounded frame-by-frame validation, no retained PCM */ }
            return new Validation(stream.structure.sampleRate(), stream.structure.channels(), stream.decodedFrames,
                    stream.decodedSamples / (double) (stream.structure.sampleRate() * stream.structure.channels()));
        }
    }

    public static Map<String, Object> diagnostics() {
        return Map.of("mp3ValidationPasses", VALIDATIONS.get(),
                "mp3PlaybackStreams", PLAYBACK_STREAMS.get(),
                "mp3PlaybackPcmBytes", PLAYBACK_PCM_BYTES.get(),
                "mp3Failures", FAILURES.get());
    }

    @Override public AudioFormat getFormat() { return format; }

    @Override public synchronized ByteBuffer read(int capacity) throws IOException {
        if (capacity < 0 || capacity > MAX_READ_BYTES) throw new IOException("MP3 PCM read exceeds the buffer limit");
        if (closed) throw new IOException("MP3 stream is closed");
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new IOException("MP3 playback was stopped");
        int frameBytes = structure.channels() * 2;
        int size = capacity - capacity % frameBytes;
        // SoundBuffer takes ownership of returned PCM. Use LWJGL's allocator,
        // never a GC-owned direct buffer whose cleaner could free it again.
        ByteBuffer result = MemoryUtil.memAlloc(size).order(ByteOrder.LITTLE_ENDIAN);
        boolean transferred = false;
        try {
            while (result.remaining() >= frameBytes) {
                if (sampleOffset >= sampleLength && !decodeFrame()) break;
                int count = Math.min(result.remaining() / 2, sampleLength - sampleOffset);
                count -= count % structure.channels();
                if (count <= 0) throw new IOException("MP3 decoder returned an incomplete PCM frame");
                for (int i = 0; i < count; i++) result.putShort(samples[sampleOffset++]);
            }
            result.flip();
            if (playback) PLAYBACK_PCM_BYTES.addAndGet(result.remaining());
            transferred = true;
            return result;
        } catch (CancellationException stopped) {
            // Minecraft's streaming pump handles IOExceptions, not unchecked cancellation.
            throw new IOException("MP3 playback was stopped", stopped);
        } finally {
            if (!transferred) MemoryUtil.memFree(result);
        }
    }

    private boolean decodeFrame() throws IOException {
        if (eof) return false;
        check(cancelled);
        try {
            Header header = bitstream.readFrame();
            if (header == null) {
                eof = true;
                if (decodedFrames != structure.frames()) throw new IOException("MP3 is truncated or the decoder skipped a damaged frame");
                return false;
            }
            try {
                if (header.layer() != 3 || header.frequency() != structure.sampleRate())
                    throw new IOException("MP3 layer or sample rate changes inside the track");
                var output = decoder.decodeFrame(header, bitstream);
                if (!(output instanceof SampleBuffer decoded)) throw new IOException("MP3 decoder did not return PCM samples");
                if (decoded.getChannelCount() != structure.channels() || decoded.getSampleFrequency() != structure.sampleRate())
                    throw new IOException("MP3 channel layout changes inside the track");
                samples = decoded.getBuffer();
                sampleOffset = 0;
                sampleLength = decoded.getBufferLength();
                if (sampleLength <= 0 || sampleLength > samples.length || sampleLength % structure.channels() != 0)
                    throw new IOException("MP3 decoder returned an invalid PCM frame");
                decodedFrames++;
                decodedSamples += sampleLength;
                if (decodedFrames > structure.frames() || decodedSamples > (long) structure.sampleRate() * structure.channels() * MAX_SECONDS)
                    throw new IOException("MP3 exceeds the five-minute decoded duration limit");
                return true;
            } finally { bitstream.closeFrame(); }
        } catch (JavaLayerException failure) {
            FAILURES.incrementAndGet();
            throw new IOException("MP3 contains a damaged or unsupported audio frame", failure);
        } catch (RuntimeException failure) {
            if (failure instanceof CancellationException) throw failure;
            FAILURES.incrementAndGet();
            throw new IOException("MP3 decoder rejected a damaged audio frame", failure);
        }
    }

    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        samples = new short[0];
        try { bitstream.close(); }
        catch (BitstreamException failure) { throw new IOException("Could not close MP3 stream", failure); }
        finally { input.close(); }
    }

    /**
     * Check the exact frame boundaries before JLayer can resynchronize past damaged input.
     * Standard MPEG-1/2/2.5 Layer III CBR/VBR and bounded ID3v2/ID3v1 tags are accepted.
     * Free-format frames and unrelated trailing payloads are deliberately rejected.
     */
    private static Structure inspect(Path path, BooleanSupplier cancelled) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("MP3 is not a regular local file");
        try (SeekableByteChannel channel = Files.newByteChannel(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long bytes = channel.size();
            if (bytes < 4 || bytes > MAX_FILE_BYTES) throw new IOException("MP3 is empty or exceeds 32 MiB");
            long position = 0;
            if (bytes >= 10) {
                byte[] tag = readAt(channel, 0, 10);
                if (tag[0] == 'I' && tag[1] == 'D' && tag[2] == '3') {
                    int version = tag[3] & 255;
                    if (version < 2 || version > 4) throw new IOException("Unsupported MP3 ID3 tag version");
                    long length = 0;
                    for (int i = 6; i < 10; i++) {
                        if ((tag[i] & 128) != 0) throw new IOException("Invalid MP3 ID3 tag size");
                        length = (length << 7) | tag[i];
                    }
                    if (length > MAX_TAG_BYTES) throw new IOException("MP3 metadata tag exceeds 1 MiB");
                    position = 10 + length + (version == 4 && (tag[5] & 16) != 0 ? 10 : 0);
                    if (position + 4 > bytes) throw new IOException("MP3 metadata is truncated or contains no audio");
                }
            }
            int sampleRate = 0, channels = 0, samplesPerFrame = 0;
            long frames = 0;
            while (position < bytes) {
                check(cancelled);
                long remaining = bytes - position;
                if (remaining == 128) {
                    byte[] tail = readAt(channel, position, 3);
                    if (tail[0] == 'T' && tail[1] == 'A' && tail[2] == 'G') { position = bytes; break; }
                }
                if (remaining < 4) throw new IOException("Truncated MP3 frame header");
                byte[] header = readAt(channel, position, 4);
                int word = (header[0] & 255) << 24 | (header[1] & 255) << 16 | (header[2] & 255) << 8 | header[3] & 255;
                int version = word >>> 19 & 3, layer = word >>> 17 & 3;
                int bitrateIndex = word >>> 12 & 15, frequencyIndex = word >>> 10 & 3;
                if ((word & 0xffe00000) != 0xffe00000 || version == 1 || layer != 1
                        || bitrateIndex == 0 || bitrateIndex == 15 || frequencyIndex == 3)
                    throw new IOException("Unsupported or damaged MP3 frame header");
                int rate = SAMPLE_RATES[frequencyIndex] / (version == 3 ? 1 : version == 2 ? 2 : 4);
                int count = (word >>> 6 & 3) == 3 ? 1 : 2;
                int perFrame = version == 3 ? 1152 : 576;
                int bitrate = (version == 3 ? MPEG1_BITRATES : MPEG2_BITRATES)[bitrateIndex];
                int frameBytes = (version == 3 ? 144000 : 72000) * bitrate / rate + (word >>> 9 & 1);
                if (frameBytes < 4 || frameBytes > remaining) throw new IOException("Truncated MP3 audio frame");
                if (frames == 0) { sampleRate = rate; channels = count; samplesPerFrame = perFrame; }
                if (sampleRate != rate || channels != count || samplesPerFrame != perFrame)
                    throw new IOException("MP3 stream format changes inside the track");
                frames++;
                if (frames * samplesPerFrame > (long) sampleRate * MAX_SECONDS)
                    throw new IOException("MP3 exceeds the five-minute duration limit");
                position += frameBytes;
            }
            if (frames == 0 || position != bytes) throw new IOException("MP3 contains no complete audio frames");
            return new Structure(sampleRate, channels, samplesPerFrame, frames);
        }
    }

    private static byte[] readAt(SeekableByteChannel channel, long offset, int count) throws IOException {
        channel.position(offset);
        ByteBuffer buffer = ByteBuffer.allocate(count);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) throw new IOException("Unexpected end of MP3 input");
        }
        return buffer.array();
    }

    private static void check(BooleanSupplier cancelled) {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean())
            throw new CancellationException("MP3 preparation was superseded");
    }
}
