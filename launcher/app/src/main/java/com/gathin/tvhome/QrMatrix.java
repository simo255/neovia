package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.Color;
import java.nio.charset.StandardCharsets;

/** Minimal pure-Java QR code encoder (ISO/IEC 18004, Byte mode, ECC level L, versions 1–10). */
final class QrMatrix {
    // Data codewords, EC codewords per block, and number of blocks (group 1) for ECC level L.
    // Versions 1–10 cover up to 271 UTF-8 bytes (enough for Nuvio TV login URLs).
    private static final int[] TOTAL_DATA = {0, 19, 34, 55, 80, 108, 136, 156, 194, 232, 274};
    private static final int[] EC_PER_BLOCK = {0, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18};
    private static final int[] BLOCKS_G1 = {0, 1, 1, 1, 1, 1, 2, 2, 2, 2, 2};
    private static final int[] BLOCKS_G2 = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2};
    private static final int[] DATA_G1 = {0, 19, 34, 55, 80, 108, 68, 78, 97, 116, 68};
    private static final int[] DATA_G2 = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 69};
    private static final int[][] ALIGN = {
            {}, {}, {6, 18}, {6, 22}, {6, 26}, {6, 30}, {6, 34},
            {6, 22, 38}, {6, 24, 42}, {6, 26, 46}, {6, 28, 50}
    };
    private static final int[] EXP = new int[512];
    private static final int[] LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            EXP[i + 255] = x;
            LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11d;
        }
    }

    private QrMatrix() { }

    static boolean[][] encode(String text) {
        if (text == null || text.isEmpty()) throw new IllegalArgumentException("Empty QR input");
        byte[] payload = text.getBytes(StandardCharsets.UTF_8);
        int version = pickVersion(payload.length);
        int size = 17 + version * 4;

        byte[] data = buildDataCodewords(payload, version);
        byte[] full = interleaveWithEc(data, version);

        boolean[][] modules = new boolean[size][size];
        boolean[][] reserved = new boolean[size][size];
        placeFunctionPatterns(modules, reserved, version, size);
        placeDataBits(modules, reserved, full, size);

        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] best = null;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] candidate = copy(modules);
            applyMask(candidate, reserved, mask, size);
            writeFormatBits(candidate, mask, size);
            int p = penalty(candidate, size);
            if (p < bestPenalty) { bestPenalty = p; bestMask = mask; best = candidate; }
        }
        if (version >= 7) writeVersionBits(best, version, size);
        return best;
    }

    static Bitmap toBitmap(String text, int sizePx) {
        boolean[][] matrix = encode(text);
        int n = matrix.length;
        int quiet = 4;
        int total = n + quiet * 2;
        int scale = Math.max(1, sizePx / total);
        int dim = total * scale;
        int[] pixels = new int[dim * dim];
        java.util.Arrays.fill(pixels, Color.WHITE);
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                if (!matrix[r][c]) continue;
                int y0 = (r + quiet) * scale;
                int x0 = (c + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int rowOffset = (y0 + dy) * dim + x0;
                    for (int dx = 0; dx < scale; dx++) pixels[rowOffset + dx] = Color.BLACK;
                }
            }
        }
        return Bitmap.createBitmap(pixels, dim, dim, Bitmap.Config.ARGB_8888);
    }

    private static int pickVersion(int byteLen) {
        for (int v = 1; v <= 10; v++) {
            int countBits = v <= 9 ? 8 : 16;
            int neededBytes = (4 + countBits + byteLen * 8 + 7) / 8;
            if (neededBytes <= TOTAL_DATA[v]) return v;
        }
        throw new IllegalArgumentException("QR input too long: " + byteLen + " bytes");
    }

    private static byte[] buildDataCodewords(byte[] payload, int version) {
        int cap = TOTAL_DATA[version];
        int totalBits = cap * 8;
        int[] bits = new int[totalBits + 16];
        int pos = 0;
        pos = appendBits(bits, pos, 0b0100, 4); // Byte mode
        pos = appendBits(bits, pos, payload.length, version <= 9 ? 8 : 16);
        for (byte b : payload) pos = appendBits(bits, pos, b & 0xff, 8);
        int terminator = Math.min(4, totalBits - pos);
        pos = appendBits(bits, pos, 0, terminator);
        while ((pos & 7) != 0) bits[pos++] = 0;
        byte[] out = new byte[cap];
        int idx = 0;
        for (int i = 0; i < pos; i += 8) {
            int val = 0;
            for (int b = 0; b < 8; b++) val = (val << 1) | bits[i + b];
            out[idx++] = (byte) val;
        }
        int[] pad = {0xec, 0x11};
        for (int p = 0; idx < cap; p++) out[idx++] = (byte) pad[p & 1];
        return out;
    }

    private static int appendBits(int[] bits, int pos, int value, int count) {
        for (int i = count - 1; i >= 0; i--) bits[pos++] = (value >>> i) & 1;
        return pos;
    }

    private static byte[] interleaveWithEc(byte[] data, int version) {
        int g1 = BLOCKS_G1[version], g2 = BLOCKS_G2[version];
        int d1 = DATA_G1[version], d2 = DATA_G2[version];
        int ecLen = EC_PER_BLOCK[version];
        int totalBlocks = g1 + g2;
        byte[][] blocks = new byte[totalBlocks][];
        byte[][] ecs = new byte[totalBlocks][];
        int offset = 0;
        for (int i = 0; i < totalBlocks; i++) {
            int len = i < g1 ? d1 : d2;
            blocks[i] = new byte[len];
            System.arraycopy(data, offset, blocks[i], 0, len);
            offset += len;
            ecs[i] = rsEncode(blocks[i], ecLen);
        }
        int maxData = Math.max(d1, d2);
        byte[] out = new byte[data.length + totalBlocks * ecLen];
        int p = 0;
        for (int i = 0; i < maxData; i++) {
            for (int b = 0; b < totalBlocks; b++) if (i < blocks[b].length) out[p++] = blocks[b][i];
        }
        for (int i = 0; i < ecLen; i++) {
            for (int b = 0; b < totalBlocks; b++) out[p++] = ecs[b][i];
        }
        return out;
    }

    private static byte[] rsEncode(byte[] data, int ecLen) {
        int[] gen = {1};
        for (int i = 0; i < ecLen; i++) {
            int[] next = new int[gen.length + 1];
            int factor = EXP[i];
            for (int j = 0; j < gen.length; j++) {
                next[j] ^= gen[j];
                next[j + 1] ^= gfMul(gen[j], factor);
            }
            gen = next;
        }
        int[] rem = new int[ecLen];
        for (byte b : data) {
            int coef = (b & 0xff) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecLen - 1);
            rem[ecLen - 1] = 0;
            for (int j = 0; j < ecLen; j++) rem[j] ^= gfMul(gen[j + 1], coef);
        }
        byte[] out = new byte[ecLen];
        for (int i = 0; i < ecLen; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static int gfMul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return EXP[LOG[a] + LOG[b]];
    }

    private static void placeFunctionPatterns(boolean[][] m, boolean[][] res, int version, int size) {
        placeFinder(m, res, 0, 0, size);
        placeFinder(m, res, size - 7, 0, size);
        placeFinder(m, res, 0, size - 7, size);

        // Timing patterns
        for (int i = 8; i < size - 8; i++) {
            boolean dark = (i & 1) == 0;
            setFunc(m, res, 6, i, dark);
            setFunc(m, res, i, 6, dark);
        }

        // Alignment patterns
        int[] pos = ALIGN[version];
        for (int r : pos) {
            for (int c : pos) {
                if ((r == 6 && c == 6) || (r == 6 && c == size - 7) || (r == size - 7 && c == 6)) continue;
                for (int dr = -2; dr <= 2; dr++) {
                    for (int dc = -2; dc <= 2; dc++) {
                        int d = Math.max(Math.abs(dr), Math.abs(dc));
                        setFunc(m, res, r + dr, c + dc, d != 1);
                    }
                }
            }
        }

        // Reserve format info strips
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                res[8][i] = true;
                res[i][8] = true;
            }
        }
        for (int i = 0; i < 8; i++) res[8][size - 1 - i] = true;
        for (int i = 0; i < 7; i++) res[size - 1 - i][8] = true;
        // Dark module
        setFunc(m, res, size - 8, 8, true);

        // Reserve version info for v7+
        if (version >= 7) {
            for (int i = 0; i < 6; i++) {
                for (int j = 0; j < 3; j++) {
                    res[size - 11 + j][i] = true;
                    res[i][size - 11 + j] = true;
                }
            }
        }
    }

    private static void placeFinder(boolean[][] m, boolean[][] res, int row, int col, int size) {
        for (int dr = -1; dr <= 7; dr++) {
            for (int dc = -1; dc <= 7; dc++) {
                int r = row + dr, c = col + dc;
                if (r < 0 || r >= size || c < 0 || c >= size) continue;
                boolean dark = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6
                        && (dr == 0 || dr == 6 || dc == 0 || dc == 6
                        || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4));
                setFunc(m, res, r, c, dark);
            }
        }
    }

    private static void setFunc(boolean[][] m, boolean[][] res, int r, int c, boolean dark) {
        m[r][c] = dark;
        res[r][c] = true;
    }

    private static void placeDataBits(boolean[][] m, boolean[][] res, byte[] data, int size) {
        int bitIdx = 0;
        int totalBits = data.length * 8;
        boolean up = true;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int step = 0; step < size; step++) {
                int r = up ? size - 1 - step : step;
                for (int j = 0; j < 2; j++) {
                    int c = right - j;
                    if (res[r][c]) continue;
                    boolean dark = bitIdx < totalBits && ((data[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1) != 0;
                    m[r][c] = dark;
                    bitIdx++;
                }
            }
            up = !up;
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] res, int mask, int size) {
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (res[r][c]) continue;
                boolean flip;
                switch (mask) {
                    case 0: flip = ((r + c) & 1) == 0; break;
                    case 1: flip = (r & 1) == 0; break;
                    case 2: flip = (c % 3) == 0; break;
                    case 3: flip = ((r + c) % 3) == 0; break;
                    case 4: flip = (((r / 2) + (c / 3)) & 1) == 0; break;
                    case 5: flip = ((r * c) % 2 + (r * c) % 3) == 0; break;
                    case 6: flip = (((r * c) % 2 + (r * c) % 3) & 1) == 0; break;
                    default: flip = (((r + c) % 2 + (r * c) % 3) & 1) == 0; break;
                }
                if (flip) m[r][c] = !m[r][c];
            }
        }
    }

    private static void writeFormatBits(boolean[][] m, int mask, int size) {
        // ECC level L = 01
        int data = (0b01 << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ (((rem >>> 9) & 1) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;

        // First copy (around top-left finder): bit 14 (MSB) at (8,0) .. bit 0 (LSB) at (0,8)
        for (int i = 0; i <= 5; i++) m[8][i] = bit(bits, 14 - i);
        m[8][7] = bit(bits, 8);
        m[8][8] = bit(bits, 7);
        m[7][8] = bit(bits, 6);
        for (int i = 0; i <= 5; i++) m[5 - i][8] = bit(bits, 5 - i);

        // Second copy: bottom-left vertical (bits 14..8, 7 modules, preserving dark module at size-8,8)
        for (int i = 0; i < 7; i++) m[size - 1 - i][8] = bit(bits, 14 - i);
        // Top-right horizontal (bits 7..0, 8 modules)
        for (int i = 0; i < 8; i++) m[8][size - 8 + i] = bit(bits, 7 - i);
    }

    private static void writeVersionBits(boolean[][] m, int version, int size) {
        int rem = version;
        for (int i = 0; i < 12; i++) rem = (rem << 1) ^ (((rem >>> 11) & 1) * 0x1f25);
        int bits = (version << 12) | rem;
        for (int i = 0; i < 18; i++) {
            boolean dark = bit(bits, i);
            int a = size - 11 + (i % 3);
            int b = i / 3;
            m[a][b] = dark;
            m[b][a] = dark;
        }
    }

    private static boolean bit(int value, int index) {
        return ((value >>> index) & 1) != 0;
    }

    private static boolean[][] copy(boolean[][] src) {
        boolean[][] out = new boolean[src.length][];
        for (int i = 0; i < src.length; i++) out[i] = src[i].clone();
        return out;
    }

    private static int penalty(boolean[][] m, int size) {
        int score = 0;
        // Rule 1: runs of 5+ same color
        for (int r = 0; r < size; r++) {
            int run = 1;
            for (int c = 1; c < size; c++) {
                if (m[r][c] == m[r][c - 1]) {
                    run++;
                    if (run == 5) score += 3;
                    else if (run > 5) score++;
                } else run = 1;
            }
        }
        for (int c = 0; c < size; c++) {
            int run = 1;
            for (int r = 1; r < size; r++) {
                if (m[r][c] == m[r - 1][c]) {
                    run++;
                    if (run == 5) score += 3;
                    else if (run > 5) score++;
                } else run = 1;
            }
        }
        // Rule 2: 2x2 blocks
        for (int r = 0; r < size - 1; r++) {
            for (int c = 0; c < size - 1; c++) {
                boolean v = m[r][c];
                if (v == m[r][c + 1] && v == m[r + 1][c] && v == m[r + 1][c + 1]) score += 3;
            }
        }
        // Rule 4: dark balance
        int dark = 0;
        for (int r = 0; r < size; r++) for (int c = 0; c < size; c++) if (m[r][c]) dark++;
        int total = size * size;
        int k = Math.abs(dark * 20 - total * 10) / total;
        score += k * 10;
        return score;
    }
}
