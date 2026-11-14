package toomanyagents;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.stream.IntStream;

/**
 * Baseline JPEG for camera images and shared screens' pictures: the standard tables, chroma at half resolution, and a restart marker after each row
 * of 16-pixel blocks, so the rows are encoded in parallel and joined.
 */
public final class Jpeg {
    private Jpeg() {}

    private static final int[] ZIGZAG = {
        0, 1, 8, 16, 9, 2, 3, 10, 17, 24, 32, 25, 18, 11, 4, 5, 12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13, 6, 7, 14, 21, 28,
        35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51, 58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63};
    // The example tables of the standard's Annex K, in natural order.
    private static final int[] LUMA_QUANT = {
        16, 11, 10, 16, 24, 40, 51, 61, 12, 12, 14, 19, 26, 58, 60, 55, 14, 13, 16, 24, 40, 57, 69, 56, 14, 17, 22, 29, 51, 87, 80, 62,
        18, 22, 37, 56, 68, 109, 103, 77, 24, 35, 55, 64, 81, 104, 113, 92, 49, 64, 78, 87, 103, 121, 120, 101, 72, 92, 95, 98, 112, 100, 103, 99};
    private static final int[] CHROMA_QUANT = {
        17, 18, 24, 47, 99, 99, 99, 99, 18, 21, 26, 66, 99, 99, 99, 99, 24, 26, 56, 99, 99, 99, 99, 99, 47, 66, 99, 99, 99, 99, 99, 99,
        99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99};
    private static final int[] LUMA_DC_BITS = {0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0};
    private static final int[] CHROMA_DC_BITS = {0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0};
    private static final int[] DC_VALUES = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
    private static final int[] LUMA_AC_BITS = {0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d};
    private static final int[] LUMA_AC_VALUES = {
        0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07, 0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08,
        0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0, 0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28,
        0x29, 0x2a, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59,
        0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
        0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6,
        0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe1, 0xe2,
        0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9, 0xfa};
    private static final int[] CHROMA_AC_BITS = {0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77};
    private static final int[] CHROMA_AC_VALUES = {
        0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71, 0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91,
        0xa1, 0xb1, 0xc1, 0x09, 0x23, 0x33, 0x52, 0xf0, 0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16, 0x24, 0x34, 0xe1, 0x25, 0xf1, 0x17, 0x18, 0x19, 0x1a, 0x26,
        0x27, 0x28, 0x29, 0x2a, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58,
        0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69, 0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87,
        0x88, 0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4,
        0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda,
        0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9, 0xfa};
    // The float DCT leaves each coefficient scaled by these, per row and column.
    private static final float[] AAN = {1, 1.387039845F, 1.306562965F, 1.175875602F, 1, 0.785694958F, 0.541196100F, 0.275899379F};

    /** A Huffman table as codes and their lengths, by symbol. */
    private record Table(int[] codes, int[] lengths) {
        static Table of(int[] bits, int[] values) {
            int[] codes = new int[256], lengths = new int[256];
            int code = 0, k = 0;
            for (int length = 1; length <= 16; length++, code <<= 1) for (int i = 0; i < bits[length - 1]; i++, code++, k++) {
                codes[values[k]] = code;
                lengths[values[k]] = length;
            }
            return new Table(codes, lengths);
        }
    }

    private static final Table LUMA_DC = Table.of(LUMA_DC_BITS, DC_VALUES), LUMA_AC = Table.of(LUMA_AC_BITS, LUMA_AC_VALUES);
    private static final Table CHROMA_DC = Table.of(CHROMA_DC_BITS, DC_VALUES), CHROMA_AC = Table.of(CHROMA_AC_BITS, CHROMA_AC_VALUES);

    /** Encodes RGB pixels, row by row, at a quality from 1 to 100 scaled as libjpeg scales it. */
    public static byte[] encode(int[] rgb, int width, int height, int quality) {
        int[] luma = scaled(LUMA_QUANT, quality), chroma = scaled(CHROMA_QUANT, quality);
        float[] lumaDivisors = divisors(luma), chromaDivisors = divisors(chroma);
        int across = (width + 15) / 16, down = (height + 15) / 16;
        byte[][] rows = IntStream.range(0, down).parallel()
            .mapToObj(row -> row(rgb, width, height, row, across, lumaDivisors, chromaDivisors)).toArray(byte[][]::new);

        var out = new ByteArrayOutputStream(Arrays.stream(rows).mapToInt(r -> r.length + 2).sum() + 1024);
        marker(out, 0xD8);
        segment(out, 0xE0, new byte[] {'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1, 0, 1, 0, 0});
        var tables = new byte[130];
        for (int i = 0; i < 64; i++) {
            tables[1 + i] = (byte) luma[ZIGZAG[i]];
            tables[66 + i] = (byte) chroma[ZIGZAG[i]];
        }
        tables[65] = 1;
        segment(out, 0xDB, tables);
        segment(out, 0xC0, new byte[] {8, (byte) (height >> 8), (byte) height, (byte) (width >> 8), (byte) width, 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1});
        var huffman = new ByteArrayOutputStream();
        huffman(huffman, 0x00, LUMA_DC_BITS, DC_VALUES);
        huffman(huffman, 0x10, LUMA_AC_BITS, LUMA_AC_VALUES);
        huffman(huffman, 0x01, CHROMA_DC_BITS, DC_VALUES);
        huffman(huffman, 0x11, CHROMA_AC_BITS, CHROMA_AC_VALUES);
        segment(out, 0xC4, huffman.toByteArray());
        segment(out, 0xDD, new byte[] {(byte) (across >> 8), (byte) across});
        segment(out, 0xDA, new byte[] {3, 1, 0x00, 2, 0x11, 3, 0x11, 0, 63, 0});
        for (int row = 0; row < down; row++) {
            out.writeBytes(rows[row]);
            if (row + 1 < down) marker(out, 0xD0 + row % 8);
        }
        marker(out, 0xD9);
        return out.toByteArray();
    }

    private static int[] scaled(int[] base, int quality) {
        int scale = quality < 50 ? 5000 / quality : 200 - quality * 2;
        var table = new int[64];
        for (int i = 0; i < 64; i++) table[i] = Math.clamp((base[i] * scale + 50) / 100, 1, 255);
        return table;
    }

    private static float[] divisors(int[] table) {
        var divisors = new float[64];
        for (int i = 0; i < 64; i++) divisors[i] = 1 / (table[i] * AAN[i >> 3] * AAN[i & 7] * 8);
        return divisors;
    }

    /** One row of 16 by 16 blocks: four of brightness, then one each of the two colors, starting its predictions afresh. */
    private static byte[] row(int[] rgb, int width, int height, int row, int across, float[] lumaDivisors, float[] chromaDivisors) {
        var bits = new Bits(across * 512);
        float[] y = new float[256], cb = new float[64], cr = new float[64], block = new float[64];
        int[] previous = new int[3];
        for (int mcu = 0; mcu < across; mcu++) {
            Arrays.fill(cb, 0);
            Arrays.fill(cr, 0);
            for (int py = 0; py < 16; py++) for (int px = 0; px < 16; px++) {
                int p = rgb[Math.min(height - 1, row * 16 + py) * width + Math.min(width - 1, mcu * 16 + px)];
                float r = p >> 16 & 255, g = p >> 8 & 255, b = p & 255;
                y[py * 16 + px] = 0.299F * r + 0.587F * g + 0.114F * b - 128;
                int c = (py >> 1) * 8 + (px >> 1);
                cb[c] += (-0.168736F * r - 0.331264F * g + 0.5F * b) / 4;
                cr[c] += (0.5F * r - 0.418688F * g - 0.081312F * b) / 4;
            }
            for (int quarter = 0; quarter < 4; quarter++) {
                int ox = (quarter & 1) * 8, oy = (quarter >> 1) * 8;
                for (int i = 0; i < 64; i++) block[i] = y[(oy + (i >> 3)) * 16 + ox + (i & 7)];
                previous[0] = block(bits, block, lumaDivisors, previous[0], LUMA_DC, LUMA_AC);
            }
            previous[1] = block(bits, cb, chromaDivisors, previous[1], CHROMA_DC, CHROMA_AC);
            previous[2] = block(bits, cr, chromaDivisors, previous[2], CHROMA_DC, CHROMA_AC);
        }
        return bits.finish();
    }

    /** Transforms, quantizes and writes one 8 by 8 block; returns its DC value for the next block's prediction. */
    private static int block(Bits bits, float[] data, float[] divisors, int previous, Table dc, Table ac) {
        dct(data);
        var quantized = new int[64];
        // Rounded to nearest, halves away from zero.
        for (int i = 0; i < 64; i++) quantized[i] = (int) (data[i] * divisors[i] + 16384.5F) - 16384;
        int difference = quantized[0] - previous, size = size(difference);
        bits.write(dc.codes()[size], dc.lengths()[size]);
        if (size > 0) bits.write(difference < 0 ? difference - 1 : difference, size);
        int run = 0;
        for (int k = 1; k < 64; k++) {
            int value = quantized[ZIGZAG[k]];
            if (value == 0) { run++; continue; }
            for (; run > 15; run -= 16) bits.write(ac.codes()[0xF0], ac.lengths()[0xF0]);
            size = size(value);
            bits.write(ac.codes()[run << 4 | size], ac.lengths()[run << 4 | size]);
            bits.write(value < 0 ? value - 1 : value, size);
            run = 0;
        }
        if (run > 0) bits.write(ac.codes()[0], ac.lengths()[0]);
        return quantized[0];
    }

    private static int size(int value) { return 32 - Integer.numberOfLeadingZeros(Math.abs(value)); }

    /** The float forward DCT of libjpeg (Arai, Agui and Nakajima), in place, rows then columns. */
    private static void dct(float[] d) {
        for (int pass = 0; pass < 2; pass++) for (int line = 0; line < 8; line++) {
            int o = pass == 0 ? line * 8 : line, s = pass == 0 ? 1 : 8;
            float t0 = d[o] + d[o + 7 * s], t7 = d[o] - d[o + 7 * s], t1 = d[o + s] + d[o + 6 * s], t6 = d[o + s] - d[o + 6 * s];
            float t2 = d[o + 2 * s] + d[o + 5 * s], t5 = d[o + 2 * s] - d[o + 5 * s], t3 = d[o + 3 * s] + d[o + 4 * s], t4 = d[o + 3 * s] - d[o + 4 * s];
            float t10 = t0 + t3, t13 = t0 - t3, t11 = t1 + t2, t12 = t1 - t2;
            d[o] = t10 + t11;
            d[o + 4 * s] = t10 - t11;
            float z1 = (t12 + t13) * 0.707106781F;
            d[o + 2 * s] = t13 + z1;
            d[o + 6 * s] = t13 - z1;
            t10 = t4 + t5;
            t11 = t5 + t6;
            t12 = t6 + t7;
            float z5 = (t10 - t12) * 0.382683433F, z2 = 0.541196100F * t10 + z5, z4 = 1.306562965F * t12 + z5, z3 = t11 * 0.707106781F;
            float z11 = t7 + z3, z13 = t7 - z3;
            d[o + 5 * s] = z13 + z2;
            d[o + 3 * s] = z13 - z2;
            d[o + s] = z11 + z4;
            d[o + 7 * s] = z11 - z4;
        }
    }

    /** Entropy-coded bytes, with each 0xFF byte followed by a zero as markers require. */
    private static final class Bits {
        private byte[] bytes;
        private int size, count;
        private long buffer;

        Bits(int capacity) { bytes = new byte[capacity]; }

        void write(int value, int length) {
            buffer = buffer << length | value & (1L << length) - 1;
            count += length;
            while (count >= 8) {
                count -= 8;
                put((int) (buffer >> count) & 255);
            }
        }

        private void put(int value) {
            if (size + 2 > bytes.length) bytes = Arrays.copyOf(bytes, bytes.length * 2);
            bytes[size++] = (byte) value;
            if (value == 0xFF) bytes[size++] = 0;
        }

        /** Pads the last byte with ones. */
        byte[] finish() {
            if (count > 0) write((1 << (8 - count)) - 1, 8 - count);
            return Arrays.copyOf(bytes, size);
        }
    }

    private static void marker(ByteArrayOutputStream out, int code) {
        out.write(0xFF);
        out.write(code);
    }

    private static void segment(ByteArrayOutputStream out, int code, byte[] body) {
        marker(out, code);
        out.write(body.length + 2 >> 8);
        out.write(body.length + 2);
        out.writeBytes(body);
    }

    private static void huffman(ByteArrayOutputStream out, int id, int[] bits, int[] values) {
        out.write(id);
        for (int b : bits) out.write(b);
        for (int v : values) out.write(v);
    }
}
