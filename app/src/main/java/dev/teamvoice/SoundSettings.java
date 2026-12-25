package dev.teamvoice;

import android.content.SharedPreferences;

final class SoundSettings {
    final int mode, threshold, gain, volume;
    final boolean echo, noise, agc;
    final String output, input;

    SoundSettings(SharedPreferences p) {
        mode = p.getInt("mode", VoiceGate.VOICE);
        threshold = p.getInt("threshold", -40);
        gain = p.getInt("gain", 100);
        volume = p.getInt("volume", 90);
        echo = p.getBoolean("echo", true);
        noise = p.getBoolean("noise", true);
        agc = p.getBoolean("agc", false);
        input = p.getString("input", "");
        output = p.getString("output", p.getBoolean("speaker", false) ? "speaker" : "");
    }
}
