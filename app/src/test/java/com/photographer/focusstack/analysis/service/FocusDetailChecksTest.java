package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusStudy.Box;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class FocusDetailChecksTest {
    @Test
    void distinguishIncompleteFromLateDetail(@TempDir Path dir) throws Exception {
        FocusPilotDemo.run(dir);
        var rows = FocusPilot.read(dir.resolve("detail-advice.json"), FocusDetailChecks.Comparison[].class);
        assertEquals(3, rows.length);
        assertEquals(1, rows[0].tile().first());
        assertEquals("EARLY", rows[0].tile().outcome());
        assertEquals(3, rows[0].detail().first());
        assertEquals("ON_TIME", rows[0].detail().outcome());
        assertEquals("FALSE_STOP", rows[1].tile().outcome());
        assertNull(rows[1].detail().first());
        assertEquals("CORRECT_ABSTENTION", rows[1].detail().outcome());
        assertNull(rows[2].expected());
        assertEquals("FALSE_STOP", rows[2].detail().outcome());
        assertEquals(List.of(false, false, true), rows[0].vertical().covered());
        assertEquals("CORRECT_ABSTENTION", rows[1].vertical().outcome());
        assertEquals("CORRECT_ABSTENTION", rows[2].vertical().outcome());
    }

    @Test
    void changingTheSuffixCannotChangeEarlierAdvice() throws Exception {
        var flat = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        var lines = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x += 2) lines.setRGB(x, y, 0xffffff);
        for (var box : List.of(new Box(0, 0, 64, 64), new Box(40, 16, 16, 32))) {
            var a = FocusDetailChecks.replay(List.of(flat, flat, lines), box, 3);
            var b = FocusDetailChecks.replay(List.of(flat, flat, flat), box, null);
            assertEquals(a.covered().subList(0, 2), b.covered().subList(0, 2));
            assertNotEquals(a.covered().getLast(), b.covered().getLast());
            assertEquals("MISSED", FocusDetailChecks.replay(List.of(flat, flat), box, 1).outcome());
        }
    }

    @Test
    void scoreAlignedFullAndReducedStacksAgainstKnownEdges() {
        var rows = FocusDetailChecks.edges();
        assertEquals(20, rows.size());
        for (var row : rows) {
            assertTrue(Double.isFinite(row.lostContrast()));
            if (row.method().equals("ADAPTIVE")) {
                assertEquals(0, row.splitScore(), 1e-8);
                assertTrue(row.lostContrast() < (row.indices().size() == 3 ? .7 : 1), row::toString);
            }
            if (row.method().equals("clean")) {
                assertEquals(0, row.splitScore(), 1e-8);
                assertEquals(0, row.lostContrast(), 1e-8);
            } else if (row.method().equals("doubled")) {
                assertEquals(.5, row.splitScore(), 1e-8);
            } else if (row.indices().size() == 2) assertTrue(row.lostContrast() > .5);
        }
    }
}
