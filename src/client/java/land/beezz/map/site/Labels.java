package land.beezz.map.site;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Names of seas, forests, rivers… that the site's admins painted on the map (/api/map/labels, the site's atlas/labels.js).
 * Drawn as on the site: italic letters with serifs, spaced, bowed a little along the area, in faded ink, over the part
 * of the map nobody has opened yet too. Each name is drawn once into a small picture per size step, then only placed.
 */
public final class Labels {
    private static final int CELL = 8;
    private static final double SPACING = .18, BEND = .06;
    private static final int[] STEPS = {24, 48, 96, 192}; // the sizes the pictures are made in, window pixels

    public record Label(String id, String world, String kind, String name, double cx, double cz, double ang, double along, double across) {
        boolean water() {
            return "sea".equals(kind) || "river".equals(kind);
        }
    }

    public static volatile List<Label> items = List.of();
    private static final Map<String, Icons.Pic> pics = new HashMap<>();
    private static final Map<String, Double> widths = new HashMap<>();

    private Labels() {}

    static void load() throws Exception {
        String s = Api.text("/api/map/labels");
        if (s == null) throw new IllegalStateException("no labels");
        List<Label> out = new ArrayList<>();
        for (JsonElement e : JsonParser.parseString(s).getAsJsonObject().getAsJsonArray("items")) {
            JsonObject o = e.getAsJsonObject();
            JsonArray c = o.getAsJsonArray("cells");
            int[] cells = new int[c.size()];
            for (int i = 0; i < cells.length; i++) cells[i] = c.get(i).getAsInt();
            Label l = layout(o.get("id").getAsString(), o.get("world").getAsString(), o.get("kind").getAsString(), o.get("name").getAsString(), cells);
            if (l != null) out.add(l);
        }
        items = List.copyOf(out);
    }

    /** Where the name goes: the middle of the painted cells, along their longest direction (within ±28° of level). */
    public static Label layout(String id, String world, String kind, String name, int[] cells) {
        int n = cells.length / 2;
        if (n == 0) return null;
        double sx = 0, sz = 0;
        Set<Long> has = new HashSet<>();
        for (int i = 0; i < n; i++) {
            sx += (cells[2 * i] + .5) * CELL;
            sz += (cells[2 * i + 1] + .5) * CELL;
            has.add(((long) cells[2 * i] << 32) | (cells[2 * i + 1] & 0xFFFFFFFFL));
        }
        double cx = sx / n, cz = sz / n, xx = 0, zz = 0, xz = 0;
        for (int i = 0; i < n; i++) {
            double x = (cells[2 * i] + .5) * CELL - cx, z = (cells[2 * i + 1] + .5) * CELL - cz;
            xx += x * x;
            zz += z * z;
            xz += x * z;
        }
        double ang = .5 * Math.atan2(2 * xz, xx - zz);
        if (ang > Math.PI / 2) ang -= Math.PI;
        if (ang < -Math.PI / 2) ang += Math.PI;
        double lim = Math.toRadians(28);
        ang = Math.abs(ang) > Math.toRadians(45) ? 0 : Math.max(-lim, Math.min(lim, ang));
        double dx = Math.cos(ang), dz = Math.sin(ang);
        double[] along = new double[n], across = new double[n];
        double best = Double.MAX_VALUE, bx = cx, bz = cz;
        for (int i = 0; i < n; i++) {
            double x = (cells[2 * i] + .5) * CELL, z = (cells[2 * i + 1] + .5) * CELL;
            along[i] = (x - cx) * dx + (z - cz) * dz;
            across[i] = -(x - cx) * dz + (z - cz) * dx;
            double d = (x - cx) * (x - cx) + (z - cz) * (z - cz);
            if (d < best) {
                best = d;
                bx = x;
                bz = z;
            }
        }
        java.util.Arrays.sort(along);
        java.util.Arrays.sort(across);
        double len = q(along, .95) - q(along, .05) + CELL, wid = q(across, .95) - q(across, .05) + CELL;
        // the mean cell for a blob; for a bent river (the mean off the water), the painted cell nearest to it
        long mid = ((long) Math.floorDiv((int) Math.floor(cx), CELL) << 32) | (Math.floorDiv((int) Math.floor(cz), CELL) & 0xFFFFFFFFL);
        if (!has.contains(mid)) {
            cx = bx;
            cz = bz;
        }
        return new Label(id, world, kind, name, cx, cz, ang, len, wid);
    }

    private static double q(double[] a, double t) {
        return a[Math.min(a.length - 1, Math.max(0, (int) Math.floor(a.length * t)))];
    }

    private static Font font(float px) {
        return new Font(Font.SERIF, Font.ITALIC, 1).deriveFont(px);
    }

    private static final FontRenderContext FRC = new FontRenderContext(null, true, true);

    /** The name's width at 100 px, spacing included. */
    static double width100(String name) {
        return widths.computeIfAbsent(name, k -> {
            Font f = font(100);
            double t = 0;
            for (int i = 0; i < k.length(); ) {
                int cp = k.codePointAt(i);
                t += f.getStringBounds(new String(Character.toChars(cp)), FRC).getWidth() + SPACING * 100;
                i += Character.charCount(cp);
            }
            return t - SPACING * 100;
        });
    }

    /** The name drawn into a picture: halo and ink, the letters on a bowed line. */
    static Icons.Pic pic(Label l, double px, boolean dark) {
        int step = STEPS[STEPS.length - 1];
        for (int s : STEPS) if (s >= px) {
            step = s;
            break;
        }
        String key = l.id + "|" + l.name + "|" + l.kind + "|" + step + "|" + dark;
        Icons.Pic p = pics.get(key);
        if (p != null) return p;
        if (pics.size() > 120) clear();
        Font f = font(step);
        double total = width100(l.name) * step / 100;
        int w = (int) Math.ceil(total + step), h = (int) Math.ceil(step * 2.2 + BEND * total);
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        List<Shape> letters = new ArrayList<>();
        double bend = BEND * total, u = -total / 2;
        for (int i = 0; i < l.name.length(); ) {
            int cp = l.name.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            i += Character.charCount(cp);
            double cw = f.getStringBounds(ch, FRC).getWidth();
            double uc = u + cw / 2, t = 2 * uc / total;
            double y = -bend * (1 - t * t), dy = 8 * bend * uc / (total * total);
            GlyphVector gv = f.createGlyphVector(FRC, ch);
            AffineTransform at = new AffineTransform();
            at.translate(w / 2.0 + uc, h / 2.0 + y);
            at.rotate(Math.atan(dy));
            at.translate(-cw / 2, step * .33); // the letter's middle on the line
            letters.add(at.createTransformedShape(gv.getOutline()));
            u += cw + SPACING * step;
        }
        // on water the ink alone reads well; over trees and stone a paper halo keeps it legible
        Color halo = dark ? new Color(10, 14, 20, (int) (255 * .25)) : new Color(240, 226, 190, (int) (255 * (l.water() ? .1 : .4)));
        g.setColor(halo);
        g.setStroke(new BasicStroke((float) Math.max(1.5, step * (l.water() ? .07 : .2)), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (Shape s : letters) g.draw(s);
        int ink = ink(l.kind, dark);
        g.setColor(new Color(ink >> 16 & 255, ink >> 8 & 255, ink & 255, (int) (255 * .62)));
        for (Shape s : letters) g.fill(s);
        g.dispose();
        NativeImage ni = new NativeImage(w, h, false);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) ni.setPixel(x, y, img.getRGB(x, y));
        Identifier id = Identifier.fromNamespaceAndPath("beezzmap", "label/" + Integer.toHexString(key.hashCode()) + "_" + pics.size());
        Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(() -> "beezzmap label " + l.name, ni));
        p = new Icons.Pic(id, w, h);
        pics.put(key, p);
        // the picture's pixels per window pixel of the text size: kept in the record's sizes, read by the caller
        return p;
    }

    /** The size step a picture was made in, for scaling it. */
    static int step(double px) {
        for (int s : STEPS) if (s >= px) return s;
        return STEPS[STEPS.length - 1];
    }

    private static int ink(String kind, boolean dark) {
        if (dark) return switch (kind) {
            case "sea", "river" -> 0xBFE0F5;
            case "forest" -> 0xD4E8B0;
            case "mountain" -> 0xE7D8C0;
            default -> 0xF0DCC0;
        };
        return switch (kind) {
            case "sea", "river" -> 0x24506E;
            case "forest" -> 0x22260F;
            case "mountain" -> 0x3A2A1A;
            default -> 0x3E2510;
        };
    }

    /** How many name pictures are made (for the tests). */
    public static int pictures() {
        return pics.size();
    }

    /** The pictures go (the theme changed, or too many sizes piled up). */
    public static void clear() {
        for (Icons.Pic p : pics.values()) Minecraft.getInstance().getTextureManager().release(p.id());
        pics.clear();
    }
}
