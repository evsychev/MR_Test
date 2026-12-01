package org.example.ui;

import org.example.banner.BannerLibrary;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** Modal input and rendering share one layout. SQLite futures are polled on the XR thread. */
final class BannerDeletionDialog {
    private enum Screen { CLOSED, LOADING, LIST, CONFIRM_ONE, CONFIRM_ALL, DELETING, ERROR }
    private static final int PAGE_SIZE = 5;
    private static final Color TEXT = new Color(235, 240, 245);
    private final Rectangle panel, cancel, confirm, previous, next;
    private final Rectangle[] rows = new Rectangle[PAGE_SIZE];
    private Screen screen = Screen.CLOSED;
    private List<BannerLibrary.Saved> items = List.of();
    private CompletableFuture<List<BannerLibrary.Saved>> loading;
    private CompletableFuture<Void> deletion;
    private BannerLibrary.Saved selected;
    private int page;

    BannerDeletionDialog(PanelUiLayout layout) {
        int width = layout.logicalWidth - 100;
        panel = new Rectangle(50, (layout.pixelHeight - 660) / 2, width, 660);
        int left = panel.x + 28;
        int inner = width - 56;
        for (int i = 0; i < PAGE_SIZE; i++) rows[i] = new Rectangle(left, panel.y + 92 + i * 78, inner, 72);
        int footer = panel.y + panel.height - 82;
        int half = (inner - 12) / 2;
        cancel = new Rectangle(left, footer, half, 56);
        confirm = new Rectangle(left + half + 12, footer, half, 56);
        previous = new Rectangle(left, footer - 74, 80, 52);
        next = new Rectangle(left + inner - 80, previous.y, 80, 52);
    }

    boolean open() { return screen != Screen.CLOSED; }

    void open(boolean all, BannerLibrary library) {
        page = 0;
        selected = null;
        items = List.of();
        if (all) screen = Screen.CONFIRM_ALL;
        else {
            loading = library.listSaved();
            screen = Screen.LOADING;
        }
    }

    boolean poll() {
        try {
            if (screen == Screen.LOADING && loading.isDone()) {
                items = loading.join();
                screen = Screen.LIST;
                return true;
            }
            if (screen == Screen.DELETING && deletion.isDone()) {
                deletion.join();
                screen = Screen.CLOSED;
                return true;
            }
        } catch (CompletionException failure) {
            screen = Screen.ERROR;
            return true;
        }
        return false;
    }

    private boolean confirming() { return screen == Screen.CONFIRM_ALL || screen == Screen.CONFIRM_ONE; }

    String targetAt(int x, int y) {
        if (screen != Screen.DELETING && cancel.contains(x, y)) return "delete-cancel";
        if (confirming() && confirm.contains(x, y)) return "delete-confirm";
        if (screen == Screen.LIST) {
            if (page > 0 && previous.contains(x, y)) return "delete-prev";
            if ((page + 1) * PAGE_SIZE < items.size() && next.contains(x, y)) return "delete-next";
            for (int i = 0; i < PAGE_SIZE && page * PAGE_SIZE + i < items.size(); i++)
                if (rows[i].contains(x, y)) return "delete-row-" + i;
        }
        return "delete-dialog";
    }

    void activate(String target, BannerLibrary library) {
        switch (target) {
            case "delete-cancel" -> screen = Screen.CLOSED;
            case "delete-prev" -> page--;
            case "delete-next" -> page++;
            case "delete-confirm" -> {
                if (!confirming()) return;
                deletion = screen == Screen.CONFIRM_ALL ? library.deleteAll() : library.deleteOne(selected);
                screen = Screen.DELETING;
            }
            default -> {
                if (screen == Screen.LIST && target.startsWith("delete-row-")) {
                    int row = Integer.parseInt(target.substring("delete-row-".length()));
                    selected = items.get(page * PAGE_SIZE + row);
                    screen = Screen.CONFIRM_ONE;
                }
            }
        }
    }

    void draw(Graphics2D g, String hovered) {
        g.setColor(new Color(29, 33, 38));
        g.fillRoundRect(panel.x, panel.y, panel.width, panel.height, 24, 24);
        g.setColor(TEXT);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 28));
        String title = Messages.text(screen == Screen.CONFIRM_ALL ? "banner.deleteAllTitle" : "banner.manageTitle");
        g.drawString(PanelText.fit(g, title, panel.width - 56), panel.x + 28, panel.y + 54);
        if (screen == Screen.LIST) {
            for (int i = 0; i < PAGE_SIZE && page * PAGE_SIZE + i < items.size(); i++) {
                drawItem(g, rows[i], items.get(page * PAGE_SIZE + i), hovered.equals("delete-row-" + i));
            }
            if (page > 0) button(g, previous, "‹", hovered.equals("delete-prev"));
            if ((page + 1) * PAGE_SIZE < items.size()) button(g, next, "›", hovered.equals("delete-next"));
        }
        String info = switch (screen) {
            case LOADING -> "banner.loading";
            case DELETING -> "banner.deleting";
            case ERROR -> "banner.deleteError";
            case CONFIRM_ALL -> "banner.deleteAllWarning";
            case CONFIRM_ONE -> "banner.deleteOneWarning";
            case LIST -> items.isEmpty() ? "banner.none" : "";
            default -> "";
        };
        if (!info.isEmpty()) {
            g.setColor(TEXT);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 22));
            String message = Messages.text(info);
            // Wrap the warning so that its scope remains readable on narrower panels.
            int y = rows[0].y + 24;
            String line = "";
            for (String word : message.split(" ")) {
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && g.getFontMetrics().stringWidth(candidate) > rows[0].width) {
                    g.drawString(line, rows[0].x, y);
                    y += 30;
                    line = word;
                } else line = candidate;
            }
            g.drawString(line, rows[0].x, y);
        }
        if (screen == Screen.CONFIRM_ONE) drawItem(g, rows[2], selected, false);
        if (screen != Screen.DELETING) button(g, cancel, Messages.text("banner.dismiss"), hovered.equals("delete-cancel"));
        if (confirming()) button(g, confirm, Messages.text("banner.confirmDelete"), hovered.equals("delete-confirm"));
    }

    private static void drawItem(Graphics2D g, Rectangle r, BannerLibrary.Saved item, boolean hover) {
        background(g, r, hover);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 21));
        g.drawString(PanelText.fit(g, item.payload(), r.width - 24), r.x + 12, r.y + 29);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 17));
        String location = Messages.format("banner.location", item.id().substring(0, Math.min(8, item.id().length())),
                item.x(), item.y(), item.z(), item.space(), item.tile());
        g.drawString(PanelText.fit(g, location, r.width - 24), r.x + 12, r.y + 56);
    }

    static void button(Graphics2D g, Rectangle r, String label, boolean hover) {
        background(g, r, hover);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 20));
        label = PanelText.fit(g, label, r.width - 14);
        g.drawString(label, r.x + (r.width - g.getFontMetrics().stringWidth(label)) / 2, r.y + r.height / 2 + 7);
    }

    private static void background(Graphics2D g, Rectangle r, boolean hover) {
        g.setColor(hover ? new Color(61, 110, 165) : new Color(60, 67, 76));
        g.fillRoundRect(r.x, r.y, r.width, r.height, 12, 12);
        g.setColor(TEXT);
    }
}
