package dev.teamvoice;

/** One invocation per 20 ms of mono PCM. */
final class VoiceGate {
    static final int PTT = 0, VOICE = 1, OPEN = 2;
    private int tail;
    int level = -96;

    boolean accept(short[] pcm, float gain, int mode, int threshold,
                   boolean enabled, boolean whisper, boolean pressed) {
        long power = 0;
        for (int i = 0; i < pcm.length; i++) {
            int sample = Math.max(-32768, Math.min(32767, Math.round(pcm[i] * gain)));
            pcm[i] = (short) sample;
            power += sample * sample;
        }
        level = (int) Math.round(10 * Math.log10(Math.max(1.0, (double) power / pcm.length) / 1073741824.0));
        if (!enabled || whisper || mode != VOICE) {
            tail = 0;
            return enabled && (pressed || (!whisper && mode == OPEN));
        }
        if (level >= threshold) tail = 15;
        else if (tail > 0) tail--;
        return tail > 0;
    }
}
