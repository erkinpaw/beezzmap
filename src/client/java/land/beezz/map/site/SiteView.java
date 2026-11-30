package land.beezz.map.site;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import java.util.Map;

/**
 * The site's map in a rectangle of window pixels (the big map: the whole window; the minimap: its square). Draws
 * Pl3xMap's tiles painted the site's way and the fog of war; the caller has already scaled the pose to window pixels.
 */
public final class SiteView {
    public static final int MAX_OUT = 3; // Pl3xMap's zoom levels 0..3 on BeezzLand

    public String world = "world";
    public double cx, cz, s = 1; // the block in the middle; window pixels per block
    public double x0, y0, w, h; // the rectangle, window pixels
    public int alpha = 255;

    public double sx(double x) {
        return (x - cx) * s + x0 + w / 2;
    }

    public double sz(double z) {
        return (z - cz) * s + y0 + h / 2;
    }

    public double bx(double px) {
        return (px - x0 - w / 2) / s + cx;
    }

    public double bz(double py) {
        return (py - y0 - h / 2) / s + cz;
    }

    private int want() {
        return Math.max(0, Math.min(MAX_OUT, (int) Math.ceil(Math.log(1 / s) / Math.log(2) - 0.001)));
    }

    public void drawTiles(GuiGraphicsExtractor g) {
        Data.World dw = Data.world(world);
        if (dw == null) return;
        int want = want();
        if (alpha >= 255) for (int n = MAX_OUT; n > want; n--) drawLevel(g, dw, n, n == MAX_OUT); // coarse ones first: never an empty hole
        drawLevel(g, dw, want, true);
    }

    /**
     * May the mod's own picture show at this block? Only where the site has no tile at all (a 404: nobody's map there
     * yet). While a site tile loads, or after it was dropped from memory, the site's coarser picture shows instead:
     * otherwise the mod's other design blinks through.
     */
    public boolean localAllowed(double bx, double bz) {
        Data.World dw = Data.world(world);
        if (dw == null) return true;
        int n = want();
        double size = Tiles.SIZE << n;
        return Tiles.missing(Tiles.get(Site.tileTheme(), dw.name(), dw.renderer(), MAX_OUT, n, (int) Math.floor(bx / size), (int) Math.floor(bz / size), false));
    }

    private void drawLevel(GuiGraphicsExtractor g, Data.World dw, int n, boolean load) {
        double size = Tiles.SIZE << n;
        for (int tx = (int) Math.floor(bx(x0) / size); tx <= Math.floor(bx(x0 + w) / size); tx++) {
            for (int tz = (int) Math.floor(bz(y0) / size); tz <= Math.floor(bz(y0 + h) / size); tz++) {
                Tiles.Tile t = Tiles.get(Site.tileTheme(), dw.name(), dw.renderer(), MAX_OUT, n, tx, tz, load);
                if (t == null || t.tex == null) continue;
                // whole pixels, or thin seams show between the tiles
                int l = (int) Math.round(sx(tx * size)), tp = (int) Math.round(sz(tz * size));
                int r = (int) Math.round(sx((tx + 1) * size)), b = (int) Math.round(sz((tz + 1) * size));
                pic(g, t.tex, l, tp, r, b, Tiles.SIZE);
            }
        }
    }

    private void pic(GuiGraphicsExtractor g, Identifier id, int l, int t, int r, int b, int size) {
        if (alpha >= 255) g.blit(id, l, t, r, b, 0, 1, 0, 1);
        else g.blit(RenderPipelines.GUI_TEXTURED, id, l, t, 0, 0, r - l, b - t, size, size, size, size, alpha << 24 | 0xFFFFFF);
    }

    /** The names painted on the site's map, over everything: a sea nobody has sailed yet still shows its name. */
    public void drawLabels(GuiGraphicsExtractor g, boolean dark) {
        org.joml.Matrix3x2fStack pose = g.pose();
        for (Labels.Label l : Labels.items) {
            if (!l.world().equals(world)) continue;
            double sizeB = Math.min(100 * l.along() * .6 / Labels.width100(l.name()), l.across() * ("river".equals(l.kind()) ? 1.3 : .45));
            double px = Math.min(sizeB * s, 240);
            if (px < 14) continue; // too far out to read: the map stays clean
            double cx = sx(l.cx()), cy = sz(l.cz());
            if (cx < x0 - 600 || cy < y0 - 300 || cx > x0 + w + 600 || cy > y0 + h + 300) continue;
            Icons.Pic p = Labels.pic(l, px, dark);
            double k = px / Labels.step(px);
            float pw = (float) (p.w() * k), ph = (float) (p.h() * k);
            pose.pushMatrix();
            pose.translate((float) cx, (float) cy);
            pose.rotate((float) l.ang());
            pose.scale(pw / p.w(), ph / p.h());
            int col = (alpha & 255) << 24 | 0xFFFFFF;
            g.blit(RenderPipelines.GUI_TEXTURED, p.id(), -p.w() / 2, -p.h() / 2, 0, 0, p.w(), p.h(), p.w(), p.h(), p.w(), p.h(), col);
            pose.popMatrix();
        }
    }

    /** extraOpen: chunks open right now although the fog file doesn't know it yet (players standing there). */
    public void drawFog(GuiGraphicsExtractor g, int color, Iterable<double[]> extraOpen) {
        Map<String, byte[]> fog = Data.fogOf(world);
        if (fog == null) fog = Map.of(); // not loaded (yet): all of it is fog, but for the players standing there
        if (alpha < 255) color = (((color >>> 24) * alpha / 255) << 24) | (color & 0xFFFFFF);
        for (double[] p : extraOpen) Data.openAround(world, (int) Math.floor(p[0]) >> 4, (int) Math.floor(p[1]) >> 4);
        for (int rx = (int) Math.floor(bx(x0) / 512); rx <= Math.floor(bx(x0 + w) / 512); rx++) {
            for (int rz = (int) Math.floor(bz(y0) / 512); rz <= Math.floor(bz(y0 + h) / 512); rz++) {
                int l = (int) Math.round(sx(rx * 512.0)), t = (int) Math.round(sz(rz * 512.0));
                int r = (int) Math.round(sx((rx + 1) * 512.0)), b = (int) Math.round(sz((rz + 1) * 512.0));
                String key = rx + "_" + rz;
                byte[] site = fog.get(key);
                byte[] bits = Data.withOpened(world, key, site);
                if (bits != site) key = key + "@" + java.util.Arrays.hashCode(bits);
                if (bits == null) g.fill(l, t, r, b, color);
                else g.blit(Icons.fog(world, Site.tileTheme(), key, bits, color).id(), l, t, r, b, 0, 1, 0, 1);
            }
        }
    }
}
