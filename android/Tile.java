package local.q13w.control;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

// flat obsidian launcher banner and icon
public class Tile {
    public static void main(String[] args) throws Exception {
        File outDir = new File(args[0]);
        outDir.mkdirs();
        draw(320, 180, true, new File(outDir, "banner.png"));
        draw(192, 192, false, new File(outDir, "icon.png"));
    }

    private static void draw(int w, int h, boolean banner, File file) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        g.setColor(new Color(0x11, 0x12, 0x14));
        g.fillRoundRect(0, 0, w, h, banner ? 20 : 36, banner ? 20 : 36);

        g.setColor(new Color(0x2A, 0x2D, 0x34));
        g.drawRoundRect(1, 1, w - 3, h - 3, banner ? 20 : 36, banner ? 20 : 36);

        g.setColor(new Color(0xF0, 0xF0, 0xF2));
        g.setFont(new Font("SansSerif", Font.BOLD, banner ? 40 : 44));
        String title = "q13w";
        int tw = g.getFontMetrics().stringWidth(title);
        int tx = (w - tw) / 2;
        int ty = banner ? h / 2 + 8 : h / 2 + 14;
        g.drawString(title, tx, ty);

        // minimal status dot
        g.setColor(new Color(0x34, 0xD3, 0x99));
        g.fillOval(tx + tw + 8, ty - (banner ? 26 : 30), banner ? 9 : 11, banner ? 9 : 11);

        if (banner) {
            g.setColor(new Color(0x7D, 0x82, 0x8C));
            g.setFont(new Font("Monospaced", Font.PLAIN, 14));
            String sub = "control · audio · tv";
            int sw = g.getFontMetrics().stringWidth(sub);
            g.drawString(sub, (w - sw) / 2, h / 2 + 38);
        }

        g.dispose();
        ImageIO.write(img, "png", file);
    }
}
