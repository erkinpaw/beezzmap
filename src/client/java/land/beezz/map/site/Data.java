package land.beezz.map.site;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * What the map knows about the server, kept in step with the site the same way its own page does it:
 * players every 2 s (Pl3xMap's settings.json), the public places every minute, the fog of war every 10 minutes
 * (scripts/map_fog.py rewrites it as often). Only while the map or the minimap is shown on BeezzLand.
 */
public final class Data {
    /** The worlds the site shows, in its order. */
    public static final List<String> KNOWN = List.of("world", "world_nether", "world_the_end", "world_minecraft_farm", "world_minecraft_farm_nether");

    public record World(String name, String renderer) {}
    public record Player(String name, String world, double x, double z) {}
    public record Point(String id, String name, String description, String world, String icon, int color, int x, int y, int z, String by,
                        List<String> shots, String status, long created) {}

    public static volatile List<World> worlds = List.of();
    public static volatile List<Player> players = List.of();
    public static volatile List<Point> points = List.of();
    /** world -> region "x_z" -> 128 bytes, a bit per chunk: someone has been there. */
    public static final Map<String, Map<String, byte[]>> fog = new HashMap<>();
    /** Pl3xMap's block index -> map colour (0x000000 = nothing to paint). */
    public static volatile int[] blockColor;

    public static volatile long syncedAt; // when players last came in
    public static volatile boolean down; // the last request failed
    public static volatile int fogVersion; // grows whenever new fog arrives, so the screen rebuilds its pictures

    public static final ExecutorService NET = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "BeezzMap net");
        t.setDaemon(true);
        return t;
    });
    /** The sync's own threads: it never waits behind the tiles (those have their pool in Tiles). */
    private static final ExecutorService SYNC = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "BeezzMap sync");
        t.setDaemon(true);
        return t;
    });

    /** One kind of data: asked again after every (ok) or retry (failed) ms, never twice at once. */
    private static final class Job {
        final long every, retry;
        final AtomicBoolean running = new AtomicBoolean();
        volatile long due;

        Job(long every, long retry) {
            this.every = every;
            this.retry = retry;
        }

        void run(Loader l) {
            if (System.currentTimeMillis() < due || !running.compareAndSet(false, true)) return;
            SYNC.execute(() -> {
                try {
                    l.load();
                    due = System.currentTimeMillis() + every;
                    down = false;
                } catch (Exception e) {
                    due = System.currentTimeMillis() + retry;
                    down = true;
                    land.beezz.map.BeezzMap.LOG.debug("BeezzMap sync failed", e);
                } finally {
                    running.set(false);
                }
            });
        }
    }

    private interface Loader {
        void load() throws Exception;
    }

    private static final Job palette = new Job(Long.MAX_VALUE / 4, 10_000);
    private static final Job settings = new Job(2000, 4000);
    private static final Job places = new Job(60_000, 15_000);
    private static final Map<String, Job> fogJobs = new java.util.concurrent.ConcurrentHashMap<>();

    private Data() {}

    /** Called every client tick while the map or the minimap shows BeezzLand. */
    public static void tick(String world) {
        if (blockColor == null) palette.run(Data::loadPalette);
        settings.run(Data::loadSettings);
        places.run(Data::loadPoints);
        if (world != null && KNOWN.contains(world)) {
            // the file is rewritten every 2 minutes; a failed try comes again in 15 s (no fog known = all closed)
            fogJobs.computeIfAbsent(world, w -> new Job(120_000, 15_000)).run(() -> loadFog(world));
        }
    }

    public static World world(String name) {
        for (World w : worlds) if (w.name.equals(name)) return w;
        return null;
    }

    private static void loadSettings() throws Exception {
        String s = Api.text("/map/tiles/settings.json");
        if (s == null) throw new IllegalStateException("no settings.json");
        JsonObject d = JsonParser.parseString(s).getAsJsonObject();
        List<Player> pl = new ArrayList<>();
        for (JsonElement e : arr(d, "players")) {
            JsonObject p = e.getAsJsonObject();
            if (!p.has("position") || !p.get("position").isJsonObject()) continue; // hidden with /map hide
            JsonObject pos = p.getAsJsonObject("position");
            pl.add(new Player(str(p, "name"), str(p, "world"), pos.get("x").getAsDouble(), pos.get("z").getAsDouble()));
        }
        pl.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
        players = List.copyOf(pl);
        if (worlds.isEmpty()) {
            List<World> ws = new ArrayList<>();
            for (JsonElement e : arr(d, "worldSettings")) {
                JsonObject w = e.getAsJsonObject();
                String name = str(w, "name");
                JsonArray r = arr(w, "renderers");
                if (KNOWN.contains(name) && !r.isEmpty()) ws.add(new World(name, str(r.get(0).getAsJsonObject(), "label")));
            }
            ws.sort((a, b) -> KNOWN.indexOf(a.name) - KNOWN.indexOf(b.name));
            worlds = List.copyOf(ws);
        }
        syncedAt = System.currentTimeMillis();
    }

    /** Forces the places to come again at the next tick (a marker was just sent). */
    public static void refreshPoints() {
        places.due = 0;
    }

    private static void loadPoints() throws Exception {
        // with the player's own site session the list also has their markers still waiting for the admin
        String s = Api.text("/api/map/points", Site.session());
        if (s == null) return;
        List<Point> out = new ArrayList<>();
        for (JsonElement e : arr(JsonParser.parseString(s).getAsJsonObject(), "points")) {
            JsonObject p = e.getAsJsonObject();
            String status = str(p, "status");
            if (!"ok".equals(status) && !"wait".equals(status)) continue;
            List<String> shots = new ArrayList<>();
            for (JsonElement sh : arr(p, "shots")) shots.add(sh.getAsString());
            out.add(new Point(str(p, "id"), str(p, "name"), str(p, "description"), str(p, "world"), str(p, "icon"),
                    p.has("color") ? p.get("color").getAsInt() : 0, num(p, "x"), num(p, "y"), num(p, "z"), str(p, "by"),
                    List.copyOf(shots), status, p.has("created") ? p.get("created").getAsLong() : 0));
        }
        points = List.copyOf(out);
    }

    private static void loadFog(String world) throws Exception {
        String s = Api.text("/atlas/fog/" + world + ".txt");
        Map<String, byte[]> regions = new HashMap<>();
        if (s != null) {
            JsonObject r = JsonParser.parseString(s).getAsJsonObject().getAsJsonObject("regions");
            for (Map.Entry<String, JsonElement> e : r.entrySet()) regions.put(e.getKey(), Base64.getDecoder().decode(e.getValue().getAsString()));
        }
        synchronized (fog) {
            fog.put(world, regions); // no file: nobody has been anywhere yet, all of it is fog
        }
        fogVersion++;
    }

    // opened in this game around the players (as BeezzCore does on the server): stays open, the site catches up in minutes
    private static final Map<String, Map<String, byte[]>> opened = new HashMap<>();

    /** Opens the chunks within 4 of this one for the rest of the game, as the server does around every player. */
    public static void openAround(String world, int chx, int chz) {
        synchronized (opened) {
            Map<String, byte[]> w = opened.computeIfAbsent(world, k -> new HashMap<>());
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int x = chx + dx, z = chz + dz, i = (x & 31) + 32 * (z & 31);
                    w.computeIfAbsent((x >> 5) + "_" + (z >> 5), k -> new byte[128])[i >> 3] |= (byte) (1 << (i & 7));
                }
            }
        }
    }

    /** The chunks of a region opened in this game around players (null: none), merged with the site's. */
    public static byte[] withOpened(String world, String region, byte[] site) {
        synchronized (opened) {
            Map<String, byte[]> w = opened.get(world);
            byte[] mine = w == null ? null : w.get(region);
            if (mine == null) return site;
            byte[] out = mine.clone();
            if (site != null) for (int i = 0; i < out.length && i < site.length; i++) out[i] |= site[i];
            return out;
        }
    }

    /** null: not loaded yet (then all of it is closed). */
    public static Map<String, byte[]> fogOf(String world) {
        synchronized (fog) {
            return fog.get(world);
        }
    }

    private static void loadPalette() throws Exception {
        // the colours of blocks, shipped with the mod; Pl3xMap's own numbering of blocks, from the site
        Map<String, Integer> byName = new HashMap<>();
        try (var in = Data.class.getResourceAsStream("/assets/beezzmap/colors.txt")) {
            for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] parts = line.trim().split(" ");
                int c = Integer.parseInt(parts[0], 16);
                for (int i = 1; i < parts.length; i++) byName.put("minecraft:" + parts[i], c);
            }
        }
        String s = Api.text("/map/tiles/blocks.gz");
        if (s == null) throw new IllegalStateException("no blocks.gz");
        int[] colors = new int[2048];
        java.util.Arrays.fill(colors, 0x707070);
        for (Map.Entry<String, JsonElement> e : JsonParser.parseString(s).getAsJsonObject().entrySet()) {
            Integer c = byName.get(e.getValue().getAsString());
            int i = Integer.parseInt(e.getKey());
            if (c != null && i >= 0 && i < colors.length) colors[i] = c;
        }
        blockColor = colors;
    }

    private static JsonArray arr(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : "";
    }

    private static int num(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsInt() : 0;
    }

    /** Was there a player near this chunk? Unknown regions are fog. */
    public static boolean seen(byte[] bits, int cx, int cz) {
        if (bits == null || cx < 0 || cz < 0 || cx >= 32 || cz >= 32) return false;
        int i = cx + cz * 32;
        return ((bits[i >> 3] >> (i & 7)) & 1) != 0;
    }
}
