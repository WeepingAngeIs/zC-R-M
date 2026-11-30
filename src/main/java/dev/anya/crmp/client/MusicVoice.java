package dev.anya.crmp.client;

import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;

/** One non-positional streaming voice. The controller always stops it before starting another. */
final class MusicVoice extends AbstractTickableSoundInstance {
    MusicVoice(ResourceLocation sound) {
        super(SoundEvent.createVariableRangeEvent(sound), SoundSource.MUSIC, RandomSource.create());
        this.relative = true;
        this.attenuation = Attenuation.NONE;
        this.looping = false;
        this.delay = 0;
        this.volume = 0.0001f;
        this.pitch = 1;
    }
    @Override public void tick() {}
    @Override public boolean canStartSilent() { return true; }
    void gain(float value) { volume = Math.max(0, value); }
    void finish() { stop(); }
}
