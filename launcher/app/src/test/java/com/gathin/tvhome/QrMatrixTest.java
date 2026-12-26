package com.gathin.tvhome;

import org.junit.Test;
import static org.junit.Assert.*;

public class QrMatrixTest {
    @Test public void encodesNuvioTvLoginUrlWithValidFinderPatterns() {
        String url = "https://nuvio.tv/tv-login?code=ABCD1234";
        boolean[][] m = QrMatrix.encode(url);
        int size = m.length;
        assertTrue(size >= 21 && (size - 17) % 4 == 0);
        for (boolean[] row : m) assertEquals(size, row.length);

        // Top-left 7x7 finder outer border must be dark and inner 5x5 border light
        assertTrue(m[0][0] && m[0][6] && m[6][0] && m[6][6]);
        assertFalse(m[1][1] || m[1][5] || m[5][1] || m[5][5]);
        assertTrue(m[3][3]);
        // Top-right and bottom-left finder centers
        assertTrue(m[3][size - 4]);
        assertTrue(m[size - 4][3]);
        // Dark module
        assertTrue(m[size - 8][8]);
        // Both format-info copies must match bit-for-bit (ISO/IEC 18004, MSB->LSB)
        for (int i = 0; i <= 5; i++) assertEquals(m[8][i], m[size - 1 - i][8]);
        assertEquals(m[8][7], m[size - 7][8]);
        assertEquals(m[8][8], m[8][size - 8]);
        assertEquals(m[7][8], m[8][size - 7]);
        for (int i = 0; i <= 5; i++) assertEquals(m[5 - i][8], m[8][size - 6 + i]);
    }

    @Test public void handlesLongerUrlsUpToVersion10() {
        StringBuilder v9 = new StringBuilder("https://nuvio.tv/tv-login?code=");
        for (int i = 0; i < 180; i++) v9.append('A');
        assertEquals(53, QrMatrix.encode(v9.toString()).length); // Version 9 -> 17 + 4*9 = 53

        StringBuilder v10 = new StringBuilder("https://nuvio.tv/tv-login?code=");
        for (int i = 0; i < 210; i++) v10.append('A');
        assertEquals(57, QrMatrix.encode(v10.toString()).length); // Version 10 -> 17 + 4*10 = 57
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsEmptyInput() {
        QrMatrix.encode("");
    }
}
