package com.photographer.focusstack.cr3.metadata;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class Cr3ColorDataTest {
    @Test
    void readsAsShotAndLevelsFromDifferentMakerNoteLayouts() {
        check(19, 71, 792, 2641, 1670, 2048, 14335);
        check(32, 85, 806, 1633, 1824, 512, 14008);
        check(33, 85, 806, 1483, 2583, 510, 14008);
        check(48, 105, 636, 1739, 1694, 512, 13036);
        check(65, 105, 656, 1833, 1683, 512, 11708);
    }

    private static void check(int version, int gain, int level, int red, int blue, int black, int white) {
        int[] words = new int[level + 6];
        words[0] = version;
        words[gain] = red;
        words[gain + 1] = 1024;
        words[gain + 2] = 1024;
        words[gain + 3] = blue;
        java.util.Arrays.fill(words, level, level + 4, black);
        words[level + 5] = white;
        var data = Cr3ColorData.fromWords(words);
        assertThat(data).isEqualTo(new Cr3ColorData(red, 1024, 1024, blue, black, black, black, black, white));
        assertThat(data.whiteBalanceMultipliers()).containsExactly(red / 1024.0, 1.0, blue / 1024.0);
        assertThat(Cr3ColorData.fromWords(java.util.Arrays.copyOf(words, level + 5))).isNull();
        words[level + 5] = black;
        assertThat(Cr3ColorData.fromWords(words)).isNull();
        words[level + 5] = white;
        words[0] = 999;
        assertThat(Cr3ColorData.fromWords(words)).isNull();
    }
}
