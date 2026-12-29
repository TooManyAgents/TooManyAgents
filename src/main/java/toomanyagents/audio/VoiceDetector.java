package toomanyagents.audio;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;

/**
 * Tells a voice from typing, breathing and other noise: Silero VAD 6.3 (https://github.com/snakers4/silero-vad), a neural
 * network small enough to work out here, so no native library is needed. It takes 32 ms of sound at a time and remembers
 * what it heard before. Its spectrum goes through four convolutions, a recurrent (LSTM) layer and one last sum.
 * silero_vad.bin holds the weights of silero_vad_16k_op15.onnx as little-endian floats, in the order the constructor
 * reads them.
 */
final class VoiceDetector {
    // The network hears 16 kHz, in frames that start with the end of the one before.
    private static final int FRAME = 512, CONTEXT = 64;
    private static final int WINDOW = 256, HOP = 128, BINS = WINDOW / 2 + 1, WINDOWS = 4, MEMORY = 128;
    private static final float[] COS = new float[WINDOW], SIN = new float[WINDOW], HANN = new float[WINDOW];
    static {
        for (int i = 0; i < WINDOW; i++) {
            COS[i] = (float) Math.cos(2 * Math.PI * i / WINDOW);
            SIN[i] = (float) Math.sin(2 * Math.PI * i / WINDOW);
            HANN[i] = 0.5F - 0.5F * COS[i];
        }
    }

    /** A convolution over three neighbours in time, dropping what is below zero. */
    private record Convolution(int from, int to, int stride, float[] weights, float[] bias) {
        float[][] apply(float[][] in) {
            var out = new float[(in.length - 1) / stride + 1][to];
            for (int time = 0; time < out.length; time++) for (int o = 0; o < to; o++) {
                float sum = bias[o];
                for (int k = 0; k < 3; k++) {
                    int at = time * stride + k - 1;
                    if (at < 0 || at >= in.length) continue;
                    for (int i = 0, w = o * from * 3 + k; i < from; i++, w += 3) sum += in[at][i] * weights[w];
                }
                out[time][o] = Math.max(0, sum);
            }
            return out;
        }
    }

    private final Convolution[] convolutions;
    private final float[] inputWeights, memoryWeights, inputBias, memoryBias, lastWeights;
    private final float lastBias;

    private final Downsampler slower = new Downsampler();
    // The frame being filled: the end of the one before, what is new, and the same end mirrored.
    private final float[] frame = new float[CONTEXT + FRAME + CONTEXT];
    private int filled;
    private final float[] hidden = new float[MEMORY], cell = new float[MEMORY];
    private float voice;

    VoiceDetector() {
        FloatBuffer weights;
        try (var file = VoiceDetector.class.getResourceAsStream("/too_many_agents/silero_vad.bin")) {
            weights = ByteBuffer.wrap(file.readAllBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
        convolutions = new Convolution[] {convolution(weights, BINS, 128, 1), convolution(weights, 128, 64, 2), convolution(weights, 64, 64, 2), convolution(weights, 64, MEMORY, 1)};
        inputWeights = take(weights, 4 * MEMORY * MEMORY);
        memoryWeights = take(weights, 4 * MEMORY * MEMORY);
        inputBias = take(weights, 4 * MEMORY);
        memoryBias = take(weights, 4 * MEMORY);
        lastWeights = take(weights, MEMORY);
        lastBias = weights.get();
    }

    private static Convolution convolution(FloatBuffer weights, int from, int to, int stride) {
        return new Convolution(from, to, stride, take(weights, to * from * 3), take(weights, to));
    }

    private static float[] take(FloatBuffer weights, int count) {
        var taken = new float[count];
        weights.get(taken);
        return taken;
    }

    /** Hears more 16-bit mono PCM at 48 kHz, and says how likely the latest of it is a voice, 0 to 1. */
    float hear(byte[] pcm) {
        for (float sample : slower.hear(pcm)) {
            frame[CONTEXT + filled++] = sample;
            if (filled == FRAME) { voice = judge(); filled = 0; }
        }
        return voice;
    }

    /** Forgets what it heard, for sound that doesn't follow on from it. */
    void reset() {
        for (var state : new float[][] {frame, hidden, cell}) Arrays.fill(state, 0);
        slower.reset();
        filled = 0;
        voice = 0;
    }

    private float judge() {
        int end = CONTEXT + FRAME;
        for (int i = 0; i < CONTEXT; i++) frame[end + i] = frame[end - 2 - i];
        var values = spectrum();
        System.arraycopy(frame, FRAME, frame, 0, CONTEXT);
        for (var convolution : convolutions) values = convolution.apply(values);
        remember(values[0]);
        float sum = lastBias;
        for (int i = 0; i < MEMORY; i++) sum += Math.max(0, hidden[i]) * lastWeights[i];
        return sigmoid(sum);
    }

    /** How strong each frequency is, in each of the frame's overlapping windows. */
    private float[][] spectrum() {
        var strengths = new float[WINDOWS][BINS];
        for (int window = 0; window < WINDOWS; window++) for (int bin = 0; bin < BINS; bin++) {
            float real = 0, imaginary = 0;
            for (int i = 0; i < WINDOW; i++) {
                float sample = frame[window * HOP + i] * HANN[i];
                int angle = bin * i % WINDOW;
                real += sample * COS[angle];
                imaginary += sample * SIN[angle];
            }
            strengths[window][bin] = (float) Math.sqrt(real * real + imaginary * imaginary);
        }
        return strengths;
    }

    /** The recurrent layer: its gates choose what to take in, what to keep and what to give. */
    private void remember(float[] input) {
        var gates = new float[4 * MEMORY];
        for (int g = 0; g < gates.length; g++) {
            float sum = inputBias[g] + memoryBias[g];
            for (int i = 0, w = g * MEMORY; i < MEMORY; i++, w++) sum += input[i] * inputWeights[w] + hidden[i] * memoryWeights[w];
            gates[g] = sum;
        }
        for (int i = 0; i < MEMORY; i++) {
            float take = sigmoid(gates[i]), keep = sigmoid(gates[MEMORY + i]), fresh = (float) Math.tanh(gates[2 * MEMORY + i]), give = sigmoid(gates[3 * MEMORY + i]);
            cell[i] = keep * cell[i] + take * fresh;
            hidden[i] = give * (float) Math.tanh(cell[i]);
        }
    }

    private static float sigmoid(float x) { return (float) (1 / (1 + Math.exp(-x))); }
}
