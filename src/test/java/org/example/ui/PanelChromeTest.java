package org.example.ui;

import java.awt.image.BufferedImage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PanelChromeTest {
    @Test void bothWindowStatesShowTheBarAndBothDiagonalsOfTheCross() {
        var layout = new PanelUiLayout(1024, 1536);
        for (boolean minimized : new boolean[]{false, true}) {
            float heightMeters = minimized ? AnchoredWindow.MINIMIZED_HEIGHT_METERS : AnchoredWindow.EXPANDED_HEIGHT_METERS;
            int height = Math.round(layout.logicalWidth * heightMeters / AnchoredWindow.DEFAULT_WIDTH_METERS);
            var image = new BufferedImage(layout.logicalWidth, height, BufferedImage.TYPE_INT_ARGB);
            var g = image.createGraphics();
            try {
                g.scale(1, (double) height / layout.pixelHeight);
                var chrome = new PanelChrome();
                if (minimized) chrome.drawMinimized(g, layout, AnchoredWindow.DEFAULT_WIDTH_METERS, "");
                else chrome.drawExpanded(g, layout, PanelPage.TECHNICAL_OBJECTS, "");
            } finally {
                g.dispose();
            }
            int y = minimized ? height / 2 : (int) layout.minimizeButton.getCenterY();
            int left = (int) layout.minimizeButton.getCenterX();
            int right = (int) layout.closeButton.getCenterX();
            assertTrue((image.getRGB(left - 12, y) & 255) > 160);
            for (int dx : new int[]{-9, 9}) {
                for (int dy : new int[]{-9, 9}) {
                    assertTrue((image.getRGB(right + dx, y + dy) & 255) > 160);
                }
            }
        }
    }
}
