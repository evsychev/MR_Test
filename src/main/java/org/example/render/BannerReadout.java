package org.example.render;

import java.awt.Color;
import java.awt.Font;
import java.awt.RenderingHints;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.text.AttributedString;
import java.util.ArrayList;

/** A single compound quad keeps the QR at its original scale, with a text card directly above it. */
public final class BannerReadout {
    public static final int SIDE = 2 * QrAtlas.TILE;
    public static final int ATLAS_Y = QrAtlas.ROWS * QrAtlas.TILE;
    private static final int STRIDE = QrAtlas.COLUMNS * QrAtlas.TILE;
    private static final int PAD = 14;
    private static final int GAP = 10;
    private final BufferedImage card = new BufferedImage(SIDE, QrAtlas.TILE, BufferedImage.TYPE_INT_ARGB_PRE);
    private String payload;

    private void draw(String value) {
        var graphics = card.createGraphics();
        try {
            graphics.setBackground(new Color(0, true));
            graphics.clearRect(0, 0, card.getWidth(), card.getHeight());
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            var lines = new ArrayList<TextLayout>();
            float height;
            String content = value.replaceAll("\\s+", " ");
            int fontSize = 26;
            do {
                lines.clear();
                height = 0;
                var text = new AttributedString(content);
                text.addAttribute(TextAttribute.FONT, new Font(Font.SANS_SERIF, Font.PLAIN, fontSize--));
                var wrapper = new LineBreakMeasurer(text.getIterator(), graphics.getFontRenderContext());
                while (wrapper.getPosition() < content.length()) {
                    var line = wrapper.nextLayout(SIDE - 2 * PAD);
                    height += line.getAscent() + line.getDescent() + line.getLeading();
                    lines.add(line);
                }
            } while (height > card.getHeight() - GAP - 2 * PAD && fontSize > 0);
            int top = card.getHeight() - GAP - 2 * PAD - (int) Math.ceil(height);
            graphics.setColor(new Color(33, 38, 45, 245));
            graphics.fillRoundRect(0, top, SIDE, card.getHeight() - GAP - top, 18, 18);
            graphics.setColor(Color.WHITE);
            float baseline = top + PAD;
            for (var line : lines) {
                baseline += line.getAscent();
                line.draw(graphics, PAD, baseline);
                baseline += line.getDescent() + line.getLeading();
            }
            payload = value;
        } finally {
            graphics.dispose();
        }
    }

    /** Writes the card and copies the already occlusion-masked QR into the bottom half. */
    public void compose(ByteBuffer atlas, int slot, String value, BannerOcclusion cardMask) {
        if (!value.equals(payload)) draw(value);
        int[] argb = ((DataBufferInt) card.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < QrAtlas.TILE; y++) {
            int offset = ((ATLAS_Y + y) * STRIDE) * 4;
            for (int x = 0; x < SIDE; x++) {
                int color = cardMask.coveredTexel(x / 2, y) ? 0 : argb[y * SIDE + x];
                atlas.put(offset++, (byte) (color >> 16));
                atlas.put(offset++, (byte) (color >> 8));
                atlas.put(offset++, (byte) color);
                atlas.put(offset++, (byte) (color >>> 24));
            }
            int source = ((slot / QrAtlas.COLUMNS * QrAtlas.TILE + y) * STRIDE
                    + slot % QrAtlas.COLUMNS * QrAtlas.TILE) * 4;
            int dest = ((ATLAS_Y + QrAtlas.TILE + y) * STRIDE + QrAtlas.TILE / 2) * 4;
            atlas.put(dest, atlas, source, QrAtlas.TILE * 4);
        }
        cardMask.markUploaded();
    }
}
