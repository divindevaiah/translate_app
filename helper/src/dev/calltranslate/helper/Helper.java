package dev.calltranslate.helper;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Looper;

import com.genymobile.scrcpy.FakeContext;
import com.genymobile.scrcpy.Workarounds;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.SecureRandom;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Runs as the shell user (started with app_process over adb), because only the shell may read
 * call audio. Streams the OTHER person's voice as 16 kHz mono 16-bit PCM to the app over
 * 127.0.0.1, after the app proves it knows the shared key (HMAC challenge, key never sent).
 *
 * Sources measured on a Galaxy S23, Android 16 (RouteProbe, 2026-12-13):
 * phone call (mode IN_CALL) = VOICE_DOWNLINK; WhatsApp (mode IN_COMMUNICATION) = audio-policy
 * copy of USAGE_VOICE_COMMUNICATION playback. All other sources gave zeros there.
 */
public final class Helper {
    static final int PORT = 47123;
    static final int RATE = 16000;
    static final int POLICY_RATE = 48000;

    private Helper() {
    }

    public static void main(String[] args) throws Exception {
        // Key from the environment (the app's self-start; /proc/<pid>/environ is readable by the shell user only)
        // or from a file (start-helper.sh on the PC).
        String env = System.getenv("CALLTRANSLATE_KEY");
        byte[] key = hex(env != null ? env.trim()
                : new String(Files.readAllBytes(Paths.get(args[0])), StandardCharsets.US_ASCII).trim());
        // Workarounds builds an ActivityThread, which needs a main Looper (as in JemRec's probes).
        Looper.prepare();
        Field mainLooper = Looper.class.getDeclaredField("sMainLooper");
        mainLooper.setAccessible(true);
        mainLooper.set(null, Looper.myLooper());
        Workarounds.apply();
        AudioManager audio = (AudioManager) FakeContext.get().getSystemService(Context.AUDIO_SERVICE);
        Object[] policy = registerPolicy();

        // Explicit address: Android's InetAddress.getLoopbackAddress() is ::1.
        try (ServerSocket server = new ServerSocket(PORT, 1, InetAddress.getByName("127.0.0.1"))) {
            log("listening on 127.0.0.1:" + PORT);
            while (true) {
                try (Socket client = server.accept()) {
                    client.setSoTimeout(5000);
                    if (!authenticate(client, key)) {
                        log("client rejected: wrong key");
                        continue;
                    }
                    client.setSoTimeout(0);
                    stream(client.getOutputStream(), audio, policy);
                } catch (IOException e) {
                    log("client gone: " + e.getMessage());
                }
            }
        }
    }

    static boolean authenticate(Socket client, byte[] key) throws IOException {
        byte[] nonce = new byte[32];
        new SecureRandom().nextBytes(nonce);
        client.getOutputStream().write(nonce);
        byte[] answer = new byte[32];
        new DataInputStream(client.getInputStream()).readFully(answer);
        return MessageDigest.isEqual(hmac(key, nonce), answer);
    }

    @SuppressLint({"WrongConstant", "MissingPermission"})
    static void stream(OutputStream out, AudioManager audio, Object[] policy) throws Exception {
        int mode = audio.getMode();
        AudioRecord record;
        if (mode == AudioManager.MODE_IN_CALL) {
            record = new AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_DOWNLINK)
                    .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                    .setBufferSizeInBytes(RATE * 2)
                    .setContext(FakeContext.get())
                    .build();
        } else if (mode == AudioManager.MODE_IN_COMMUNICATION) {
            record = (AudioRecord) policy[0].getClass().getMethod("createAudioRecordSink", policy[1].getClass())
                    .invoke(policy[0], policy[1]);
        } else {
            log("no call (audio mode " + mode + ")");
            return;
        }
        try {
            int channels = record.getChannelCount();
            int rate = record.getSampleRate();
            if (rate % RATE != 0) {
                log("unsupported rate " + rate);
                return;
            }
            int step = rate / RATE;
            record.startRecording();
            log("streaming: audio mode " + mode + ", " + rate + " Hz x" + channels);
            short[] in = new short[rate / 10 * channels]; // 0.1 s
            byte[] pcm = new byte[RATE / 10 * 2];
            while (audio.getMode() == mode) {
                int n = record.read(in, 0, in.length);
                if (n < 0) {
                    log("read error " + n);
                    return;
                }
                // shortcut: averaging `step` frames is a crude low-pass; fine for speech, use a real resampler for music.
                int frames = n / channels;
                int m = 0;
                for (int f = 0; f + step <= frames; f += step) {
                    int sum = 0;
                    for (int i = f * channels; i < (f + step) * channels; i++) {
                        sum += in[i];
                    }
                    int v = sum / (step * channels);
                    pcm[m++] = (byte) v;
                    pcm[m++] = (byte) (v >> 8);
                }
                out.write(pcm, 0, m);
            }
            log("call over");
        } finally {
            record.stop();
            record.release();
        }
    }

    /**
     * Copy of every player's USAGE_VOICE_COMMUNICATION audio, still played to the user
     * (adapted from JemRec's VoipProbe.Policy). Returns {AudioPolicy, AudioMix}.
     */
    @SuppressLint("PrivateApi")
    static Object[] registerPolicy() throws Exception {
        Class<?> ruleClass = Class.forName("android.media.audiopolicy.AudioMixingRule");
        Class<?> ruleBuilderClass = Class.forName("android.media.audiopolicy.AudioMixingRule$Builder");
        Object ruleBuilder = ruleBuilderClass.getConstructor().newInstance();
        ruleBuilderClass.getMethod("setTargetMixRole", int.class)
                .invoke(ruleBuilder, ruleClass.getField("MIX_ROLE_PLAYERS").getInt(null));
        AudioAttributes voice = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build();
        ruleBuilderClass.getMethod("addMixRule", int.class, Object.class)
                .invoke(ruleBuilder, ruleClass.getField("RULE_MATCH_ATTRIBUTE_USAGE").getInt(null), voice);
        ruleBuilderClass.getMethod("voiceCommunicationCaptureAllowed", boolean.class).invoke(ruleBuilder, true);
        Object rule = ruleBuilderClass.getMethod("build").invoke(ruleBuilder);

        Class<?> mixClass = Class.forName("android.media.audiopolicy.AudioMix");
        Class<?> mixBuilderClass = Class.forName("android.media.audiopolicy.AudioMix$Builder");
        Object mixBuilder = mixBuilderClass.getConstructor(ruleClass).newInstance(rule);
        mixBuilderClass.getMethod("setFormat", AudioFormat.class).invoke(mixBuilder, new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(POLICY_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build());
        // Copied AND still played: the user must still hear the call.
        mixBuilderClass.getMethod("setRouteFlags", int.class)
                .invoke(mixBuilder, mixClass.getField("ROUTE_FLAG_LOOP_BACK_RENDER").getInt(null));
        Object mix = mixBuilderClass.getMethod("build").invoke(mixBuilder);

        Class<?> policyClass = Class.forName("android.media.audiopolicy.AudioPolicy");
        Class<?> policyBuilderClass = Class.forName("android.media.audiopolicy.AudioPolicy$Builder");
        Object policyBuilder = policyBuilderClass.getConstructor(Context.class).newInstance(FakeContext.get());
        policyBuilderClass.getMethod("addMix", mixClass).invoke(policyBuilder, mix);
        Object policy = policyBuilderClass.getMethod("build").invoke(policyBuilder);

        Method register = AudioManager.class.getDeclaredMethod("registerAudioPolicyStatic", policyClass);
        register.setAccessible(true);
        int result = (int) register.invoke(null, policy);
        if (result != 0) {
            throw new IllegalStateException("registerAudioPolicyStatic returned " + result);
        }
        log("policy registered");
        return new Object[] {policy, mix};
    }

    static byte[] hmac(byte[] key, byte[] message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(message);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] hex(String s) {
        if (s.length() != 64) {
            throw new IllegalArgumentException("key must be 64 hex characters");
        }
        byte[] b = new byte[32];
        for (int i = 0; i < 32; i++) {
            b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return b;
    }

    static void log(String msg) {
        System.out.println(new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)
                .format(new java.util.Date()) + " " + msg);
    }
}
