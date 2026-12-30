package uz.pricemonitor.render;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * Draws the bot's Telegram profile picture (1024×1024 PNG, same dark/green style as the cards) to preview/bot-avatar.png.
 * Telegram shows it as a circle, so everything important stays inside the inscribed circle.
 * Upload it with @BotFather → /setuserpic.
 */
public final class BotAvatar {
    private static final int S = 1024;
    private static final Color GREEN = new Color(0x34D399), GREEN_DEEP = new Color(0x059669);

    public static void main(String[] args) throws Exception {
        File out = new File(args.length > 0 ? args[0] : "preview/bot-avatar.png");
        out.getAbsoluteFile().getParentFile().mkdirs();
        ImageIO.write(render(), "png", out);
        System.out.println("Wrote " + out.getAbsolutePath());
    }

    static BufferedImage render() {
        BufferedImage img = new BufferedImage(S, S, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        // Background: near-black with a soft green glow behind the tag.
        g.setPaint(new RadialGradientPaint(new Point2D.Float(S * 0.5f, S * 0.45f), S * 0.75f,
                new float[]{0f, 0.55f, 1f}, new Color[]{new Color(0x18181F), new Color(0x0E0E12), new Color(0x060608)}));
        g.fillRect(0, 0, S, S);
        g.setPaint(new RadialGradientPaint(new Point2D.Float(S * 0.5f, S * 0.47f), S * 0.36f,
                new float[]{0f, 1f}, new Color[]{new Color(52, 211, 153, 60), new Color(52, 211, 153, 0)}));
        g.fillRect(0, 0, S, S);

        // Faint falling price line behind everything.
        Path2D line = new Path2D.Float();
        float[][] pts = {{150, 360}, {290, 400}, {390, 380}, {520, 520}, {640, 500}, {760, 640}, {880, 700}};
        line.moveTo(pts[0][0], pts[0][1]);
        for (int i = 1; i < pts.length; i++) line.lineTo(pts[i][0], pts[i][1]);
        g.setStroke(new BasicStroke(18, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(new Color(52, 211, 153, 45));
        g.draw(line);

        // Price tag, tilted.
        AffineTransform base = g.getTransform();
        g.rotate(Math.toRadians(-18), S / 2.0, S / 2.0);
        float w = 470, h = 560, x = (S - w) / 2f, y = (S - h) / 2f + 40;
        Path2D tag = new Path2D.Float();
        float notch = 150, r = 56;
        tag.moveTo(x + w / 2, y - 40);                 // tip
        tag.lineTo(x + w, y + notch - 40);
        tag.lineTo(x + w, y + h - r);
        tag.quadTo(x + w, y + h, x + w - r, y + h);
        tag.lineTo(x + r, y + h);
        tag.quadTo(x, y + h, x, y + h - r);
        tag.lineTo(x, y + notch - 40);
        tag.closePath();
        Area tagArea = new Area(tag);
        tagArea.subtract(new Area(new Ellipse2D.Float(x + w / 2 - 38, y + 92, 76, 76))); // string hole

        // Shadow, body gradient, rim.
        g.setColor(new Color(0, 0, 0, 120));
        g.fill(AffineTransform.getTranslateInstance(14, 22).createTransformedShape(tagArea));
        g.setPaint(new GradientPaint(x, y, GREEN, x + w, y + h, GREEN_DEEP));
        g.fill(tagArea);
        g.setStroke(new BasicStroke(6));
        g.setColor(new Color(255, 255, 255, 50));
        g.draw(tagArea);

        g.setTransform(base);

        // Upright down arrow on the tag ("price went down"), drawn after un-rotating so it reads straight.
        float cx = 478, top = 505, tipY = 800;
        g.setColor(new Color(0x0B1F17));
        g.setStroke(new BasicStroke(60, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Line2D.Float(cx, top, cx, tipY - 20));
        Path2D head = new Path2D.Float();
        head.moveTo(cx - 115, tipY - 125);
        head.lineTo(cx, tipY - 10);
        head.lineTo(cx + 115, tipY - 125);
        g.draw(head);

        // Small "%" coin at the lower right, clear of the arrow and inside the circle crop.
        float cr = 84, ccx = 730, ccy = 742;
        g.setColor(new Color(0, 0, 0, 110));
        g.fill(new Ellipse2D.Float(ccx - cr + 8, ccy - cr + 12, cr * 2, cr * 2));
        g.setColor(new Color(0xF5F5F7));
        g.fill(new Ellipse2D.Float(ccx - cr, ccy - cr, cr * 2, cr * 2));
        g.setColor(GREEN_DEEP);
        g.setFont(Fonts.get(Fonts.Weight.EXTRABOLD, 108f));
        FontMetrics fm = g.getFontMetrics();
        String pct = "%";
        g.drawString(pct, ccx - fm.stringWidth(pct) / 2f, ccy + (fm.getAscent() - fm.getDescent()) / 2f);

        g.dispose();
        return img;
    }

    private BotAvatar() {}
}
