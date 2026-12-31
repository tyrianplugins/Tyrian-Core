package com.tyrianplugins.tyrian.budly;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/**
 * A small neural network that judges two seconds of aiming. It was trained by scripts/budly-ai/train.py on the aim of real
 * players and of cheats, and runs on this server: nothing is sent anywhere.
 */
final class Brain {

    static final int CHANNELS = 7;
    static final int TICKS = 40;

    /** One layer that looks at a few neighbouring ticks. */
    private record Layer(int in, int out, int width, int stride, float[] weights, float[] bias) {

        float[][] apply(final float[][] input) {
            final int length = (input[0].length - this.width) / this.stride + 1;
            final float[][] output = new float[this.out][length];
            for (int o = 0; o < this.out; o++) {
                for (int t = 0; t < length; t++) {
                    float sum = this.bias[o];
                    for (int i = 0; i < this.in; i++) {
                        final float[] row = input[i];
                        final int offset = (o * this.in + i) * this.width;
                        for (int k = 0; k < this.width; k++) {
                            sum += this.weights[offset + k] * row[t * this.stride + k];
                        }
                    }
                    output[o][t] = Math.max(0, sum);
                }
            }
            return output;
        }
    }

    private final Layer[] layers;
    private final float[] middle;
    private final float[] middleBias;
    private final float[] last;
    private final float lastBias;

    private Brain(final FloatBuffer data) {
        this.layers = new Layer[]{layer(data, CHANNELS, 24, 5, 1), layer(data, 24, 32, 5, 2), layer(data, 32, 32, 3, 2)};
        this.middle = floats(data, 64 * 32);
        this.middleBias = floats(data, 32);
        this.last = floats(data, 32);
        this.lastBias = data.get();
        if (data.hasRemaining()) {
            throw new IllegalArgumentException("The network has another shape");
        }
    }

    static Brain load() throws IOException {
        try (InputStream in = Brain.class.getResourceAsStream("/tyrian/budly-aim.bin")) {
            if (in == null) {
                throw new IOException("budly-aim.bin is missing");
            }
            return new Brain(ByteBuffer.wrap(in.readAllBytes()).asFloatBuffer());
        }
    }

    private static float[] floats(final FloatBuffer data, final int count) {
        final float[] result = new float[count];
        data.get(result);
        return result;
    }

    private static Layer layer(final FloatBuffer data, final int in, final int out, final int width, final int stride) {
        return new Layer(in, out, width, stride, floats(data, in * out * width), floats(data, out));
    }

    /** Above 0: more like a cheat. Below 0: more like a person. */
    float judge(final float[][] window) {
        float[][] values = window;
        for (final Layer layer : this.layers) {
            values = layer.apply(values);
        }
        final float[] summary = new float[64];
        for (int i = 0; i < 32; i++) {
            float sum = 0;
            float highest = 0;
            for (final float value : values[i]) {
                sum += value;
                highest = Math.max(highest, value);
            }
            summary[i] = sum / values[i].length;
            summary[32 + i] = highest;
        }
        float result = this.lastBias;
        for (int i = 0; i < 32; i++) {
            float sum = this.middleBias[i];
            for (int k = 0; k < 64; k++) {
                sum += this.middle[i * 64 + k] * summary[k];
            }
            result += this.last[i] * Math.max(0, sum);
        }
        return result;
    }
}
