package com.mrmcclean.betapt.bots;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;

import java.io.*;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * Per-world save state for bots (positions, inventories, homes, towns, active jobs, blueprints, and progression).
 * Saved automatically inside the world's folder (classicbots-state.properties) every ~10 seconds, on bot commands,
 * on world switch, and on JVM shutdown so quitting and reloading resumes bots where they were instead of respawning
 * fresh bots on top of the player.
 */
final class BotState {
    private BotState() {}

    static final class Snapshot {
        String name = "Bot", owner = "";
        double x, y, z;
        float yaw, pitch;
        int health = 20;
        boolean hasHome;
        int homeX, homeY, homeZ;
        String inv = "";
        String mode = "AUTO", job = "NONE", after = "NONE";
        String wantLabel = "";
        int wantCraft, wantCount;
        boolean deliverHome, ordered, townLeft;
        int tx, ty, tz;
        String planName = "";
        int planW, planX, planY, planZ, planF, planIdx;
        boolean hasFarm;
        int farmX, farmY, farmZ;
        String chores = "", guideDone = "", routineMade = "", lastReport = "";
        int routineStep, routineHouses;
        boolean inTown;
        int townX, townY, townZ, quarryX = Integer.MIN_VALUE, quarryZ;
        long townDay;
        String townJob = "BUILDER", townPlots = "";
        int loadedChecks;
    }

    private static volatile World activeWorld;
    private static volatile File activeFile;
    private static boolean hasFile;
    private static boolean hookInstalled;
    private static final Map<String, Snapshot> pending = new LinkedHashMap<>();
    private static final Map<String, Snapshot> lastWritten = new LinkedHashMap<>();
    private static int tickCount;

    static boolean active() { return !BotTest.ON && !Bots.otherTest(); }

    private static void installHook() {
        if (hookInstalled) return;
        hookInstalled = true;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                File f = activeFile;
                if (f != null && hasFile) writeFile(f, new ArrayList<>(lastWritten.values()));
            } catch (Throwable ignored) {}
        }, "ClassicBots-SaveState"));
    }

    static File stateFile(World w) {
        if (w == null) return null;
        int dim = 0;
        try { if (w.dimension != null) dim = w.dimension.id; } catch (Throwable ignored) {}
        String suffix = dim == 0 ? "" : ("-dim" + dim);
        File dir = saveDir(w);
        if (dir != null) return new File(dir, "classicbots-state" + suffix + ".properties");
        String key = "world-" + w.getSeed() + suffix;
        return new File(new File("classicbots-state"), key.replaceAll("[^A-Za-z0-9._-]", "_") + ".properties");
    }

    private static File saveDir(Object world) {
        if (world == null) return null;
        try {
            for (Class<?> c = world.getClass(); c != null && c != Object.class; c = c.getSuperclass())
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    Object v = f.get(world);
                    if (v instanceof File && new File((File) v, "level.dat").isFile()) return (File) v;
                    if (v != null && !(v instanceof File) && !v.getClass().getName().startsWith("java.") && !v.getClass().isArray()) {
                        for (Class<?> s = v.getClass(); s != null && s != Object.class; s = s.getSuperclass())
                            for (Field g : s.getDeclaredFields()) {
                                if (g.getType() != File.class || Modifier.isStatic(g.getModifiers())) continue;
                                g.setAccessible(true);
                                Object d = g.get(v);
                                if (d instanceof File && new File((File) d, "level.dat").isFile()) return (File) d;
                            }
                    }
                }
        } catch (Throwable ignored) {}
        return null;
    }

    /** Switches tracking to a new world (flushing the previous world's state first) and loads its saved bots. */
    static synchronized void onWorld(World w) {
        if (w == null || w.isRemote || !active()) return;
        if (w == activeWorld) return;
        installHook();
        if (activeWorld != null && activeFile != null && hasFile) save(activeWorld);
        activeWorld = w;
        activeFile = stateFile(w);
        pending.clear();
        lastWritten.clear();
        hasFile = activeFile != null && activeFile.isFile();
        tickCount = 0;
        if (hasFile) {
            for (Snapshot s : readFile(activeFile)) {
                String k = s.name.toLowerCase(Locale.ROOT);
                pending.put(k, s);
                lastWritten.put(k, s);
            }
            Bots.log("Loaded bot save state (" + pending.size() + " bots) from " + activeFile.getName());
        }
    }

    /** Returns true if this world already has a saved bot state file (so autoSpawn will not duplicate bots). */
    static synchronized boolean reconcile(World w, PlayerEntity p) {
        if (w == null || w.isRemote || !active()) return false;
        onWorld(w);
        if (!hasFile) return false;
        // Mark any bots already loaded natively from chunk NBT
        for (BotEntity b : Bots.bots(w)) pending.remove(b.botName().toLowerCase(Locale.ROOT));
        // Restore any missing bots whose chunk is currently loaded; distant ones remain in pending
        Iterator<Map.Entry<String, Snapshot>> it = pending.entrySet().iterator();
        int restored = 0;
        while (it.hasNext()) {
            Snapshot s = it.next().getValue();
            int bx = MathHelper.floor(s.x), by = Math.max(1, Math.min(125, MathHelper.floor(s.y))), bz = MathHelper.floor(s.z);
            if (w.isPosLoaded(bx, by, bz)) {
                spawnFromSnapshot(w, s);
                it.remove();
                restored++;
            }
        }
        if (restored > 0) Bots.log("Restored " + restored + " bots from save state (" + pending.size() + " in unloaded chunks)");
        save(w);
        return true;
    }

    static synchronized void tick(World w) {
        if (w == null || w.isRemote || !active()) return;
        if (w != activeWorld) onWorld(w);
        tickCount++;
        if (tickCount % 40 == 0 && !pending.isEmpty()) {
            Set<String> loaded = new HashSet<>();
            for (BotEntity b : Bots.bots(w)) loaded.add(b.botName().toLowerCase(Locale.ROOT));
            Iterator<Map.Entry<String, Snapshot>> it = pending.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Snapshot> e = it.next();
                if (loaded.contains(e.getKey())) { it.remove(); continue; }
                Snapshot s = e.getValue();
                int bx = MathHelper.floor(s.x), by = Math.max(1, Math.min(125, MathHelper.floor(s.y))), bz = MathHelper.floor(s.z);
                if (w.isPosLoaded(bx, by, bz)) {
                    if (++s.loadedChecks >= 2) {
                        spawnFromSnapshot(w, s);
                        it.remove();
                    }
                } else s.loadedChecks = 0;
            }
        }
        if (tickCount % 200 == 0) {
            if (hasFile || !Bots.bots(w).isEmpty()) save(w);
        }
    }

    static synchronized int save(World w) {
        if (w == null || w.isRemote || !active()) return 0;
        if (w != activeWorld) onWorld(w);
        if (activeFile == null) return 0;
        Map<String, Snapshot> all = new LinkedHashMap<>();
        for (Map.Entry<String, Snapshot> e : pending.entrySet()) all.put(e.getKey(), e.getValue());
        for (BotEntity b : Bots.bots(w)) {
            Snapshot s = capture(b);
            all.put(s.name.toLowerCase(Locale.ROOT), s);
        }
        lastWritten.clear();
        lastWritten.putAll(all);
        hasFile = true;
        writeFile(activeFile, new ArrayList<>(all.values()));
        return all.size();
    }

    static synchronized boolean removePending(World w, String name) {
        if (name == null) return false;
        boolean rem = pending.remove(name.toLowerCase(Locale.ROOT)) != null;
        if (w != null) save(w);
        return rem;
    }

    static synchronized boolean tpPending(World w, PlayerEntity p, String name) {
        if (w == null || p == null || name == null) return false;
        Snapshot s = pending.remove(name.toLowerCase(Locale.ROOT));
        if (s == null) return false;
        s.x = p.x; s.y = p.y - p.standingEyeHeight + 0.1; s.z = p.z; s.yaw = p.yaw; s.pitch = 0;
        spawnFromSnapshot(w, s);
        save(w);
        return true;
    }

    static synchronized List<String> pendingSummary() {
        List<String> out = new ArrayList<>();
        for (Snapshot s : pending.values()) {
            out.add(s.name + " (" + s.owner + ", unloaded chunk) at " + (int) s.x + ", " + (int) s.y + ", " + (int) s.z + ": " + s.mode.toLowerCase(Locale.ROOT) + (s.job.equals("NONE") ? "" : " / " + s.job.toLowerCase(Locale.ROOT)));
        }
        return out;
    }

    private static BotEntity spawnFromSnapshot(World w, Snapshot s) {
        BotEntity b = Bots.factory.apply(w);
        apply(b, s);
        w.spawnEntity(b);
        return b;
    }

    static Snapshot capture(BotEntity b) {
        Snapshot s = new Snapshot();
        s.name = b.botName();
        s.owner = b.owner == null ? "" : b.owner;
        s.x = b.x; s.y = b.y; s.z = b.z;
        s.yaw = b.yaw; s.pitch = b.pitch;
        s.health = Math.max(1, b.health);
        s.hasHome = b.hasHome;
        s.homeX = b.homeX; s.homeY = b.homeY; s.homeZ = b.homeZ;
        StringBuilder inv = new StringBuilder();
        for (int i = 0; i < b.inv.length; i++) {
            ItemStack st = b.inv[i];
            if (st == null || st.count <= 0) continue;
            if (inv.length() > 0) inv.append(',');
            inv.append(i).append(':').append(st.itemId).append(':').append(st.count).append(':').append(st.getDamage());
        }
        s.inv = inv.toString();
        Brain br = b.brain;
        s.mode = br.mode.name();
        s.job = br.job.name();
        s.after = br.after.name();
        if (br.want != null) { s.wantLabel = br.want.label; s.wantCraft = br.want.craft; s.wantCount = br.wantCount; }
        s.deliverHome = br.deliverToHome;
        s.ordered = br.ordered;
        s.townLeft = br.townLeft;
        s.tx = br.tx; s.ty = br.ty; s.tz = br.tz;
        if (br.plan != null) {
            s.planName = br.plan.name; s.planW = br.plan.width;
            s.planX = br.planX; s.planY = br.planY; s.planZ = br.planZ; s.planF = br.planF; s.planIdx = br.planIndex;
        }
        s.hasFarm = br.hasFarm; s.farmX = br.farmX; s.farmY = br.farmY; s.farmZ = br.farmZ;
        StringBuilder ch = new StringBuilder();
        for (Brain.Chore c : br.chores) {
            if (ch.length() > 0) ch.append(';');
            ch.append(c.what.replace(';', ' ').replace('=', ' ')).append('=').append(c.count);
        }
        s.chores = ch.toString();
        StringBuilder gd = new StringBuilder(); for (int i : br.guideDone) gd.append(gd.length() == 0 ? "" : ",").append(i);
        s.guideDone = gd.toString();
        s.routineStep = br.routineStep;
        s.routineHouses = br.routineHouses;
        StringBuilder rm = new StringBuilder(); for (int i : br.routineMade) rm.append(rm.length() == 0 ? "" : ",").append(i);
        s.routineMade = rm.toString();
        s.lastReport = br.lastReport == null ? "" : br.lastReport;
        if (br.town != null) {
            s.inTown = true;
            s.townX = br.town.x; s.townY = br.town.y; s.townZ = br.town.z;
            s.townDay = br.town.d.day0;
            s.townJob = br.town.job.name();
            s.quarryX = br.town.d.quarryX; s.quarryZ = br.town.d.quarryZ;
            StringBuilder tp = new StringBuilder();
            for (int[] pl : br.town.d.plots) for (int v : pl) tp.append(v).append(',');
            s.townPlots = tp.toString();
        }
        return s;
    }

    static void apply(BotEntity b, Snapshot s) {
        b.setBotName(s.name);
        b.owner = s.owner;
        b.setPositionAndAngles(s.x, s.y, s.z, s.yaw, s.pitch);
        b.health = Math.max(1, Math.min(20, s.health));
        b.hasHome = s.hasHome;
        b.homeX = s.homeX; b.homeY = s.homeY; b.homeZ = s.homeZ;
        Arrays.fill(b.inv, null);
        if (!s.inv.isEmpty()) {
            for (String part : s.inv.split(",")) {
                String[] f = part.split(":");
                if (f.length < 3) continue;
                try {
                    int slot = Integer.parseInt(f[0]), id = Integer.parseInt(f[1]), cnt = Integer.parseInt(f[2]);
                    int dmg = f.length > 3 ? Integer.parseInt(f[3]) : 0;
                    if (slot >= 0 && slot < b.inv.length && cnt > 0) b.inv[slot] = new ItemStack(id, cnt, dmg);
                } catch (Exception ignored) {}
            }
        }
        Brain br = b.brain;
        try { br.mode = Brain.Mode.valueOf(s.mode); } catch (Exception e) { br.mode = Brain.Mode.AUTO; }
        try { br.job = Brain.Job.valueOf(s.job); } catch (Exception e) { br.job = Brain.Job.NONE; }
        try { br.after = Brain.Job.valueOf(s.after); } catch (Exception e) { br.after = Brain.Job.NONE; }
        br.want = s.wantCraft > 0 ? Want.forItem(s.wantCraft) : (s.wantLabel.isEmpty() ? null : Want.of(s.wantLabel));
        br.wantCount = s.wantCount;
        br.deliverToHome = s.deliverHome;
        br.ordered = s.ordered;
        br.townLeft = s.townLeft;
        br.tx = s.tx; br.ty = s.ty; br.tz = s.tz;
        if (!s.planName.isEmpty()) {
            br.plan = Blueprint.of(s.planName, s.planW);
            br.planX = s.planX; br.planY = s.planY; br.planZ = s.planZ; br.planF = s.planF; br.planIndex = s.planIdx;
        } else br.plan = null;
        if ((br.job == Brain.Job.GATHER || br.job == Brain.Job.HUNT) && br.want == null) br.job = Brain.Job.NONE;
        if (br.job == Brain.Job.BUILD && br.plan == null) br.job = Brain.Job.NONE;
        br.hasFarm = s.hasFarm; br.farmX = s.farmX; br.farmY = s.farmY; br.farmZ = s.farmZ;
        br.chores.clear();
        if (!s.chores.isEmpty()) {
            for (String item : s.chores.split(";")) {
                int eq = item.lastIndexOf('=');
                if (eq > 0) try { br.chores.add(new Brain.Chore(item.substring(0, eq), Integer.parseInt(item.substring(eq + 1)))); } catch (Exception ignored) {}
            }
        }
        br.guideDone.clear();
        for (String v : s.guideDone.split(",")) try { if (!v.trim().isEmpty()) br.guideDone.add(Integer.parseInt(v.trim())); } catch (Exception ignored) {}
        br.routineStep = s.routineStep;
        br.routineHouses = s.routineHouses;
        br.routineMade.clear();
        for (String v : s.routineMade.split(",")) try { if (!v.trim().isEmpty()) br.routineMade.add(Integer.parseInt(v.trim())); } catch (Exception ignored) {}
        br.lastReport = s.lastReport;
        if (s.inTown) {
            Town.Data d = Town.data(s.townX, s.townY, s.townZ, s.townDay);
            if (d.quarryX == Integer.MIN_VALUE && s.quarryX != Integer.MIN_VALUE) { d.quarryX = s.quarryX; d.quarryZ = s.quarryZ; }
            if (d.plots.isEmpty() && !s.townPlots.isEmpty()) {
                String[] v = s.townPlots.split(",");
                for (int i = 0; i + 7 <= v.length; i += 7) {
                    try { int[] pl = new int[7]; for (int k = 0; k < 7; k++) pl[k] = Integer.parseInt(v[i + k].trim()); d.plots.add(pl); } catch (Exception ignored) {}
                }
            }
            Town.Job tj;
            try { tj = Town.Job.valueOf(s.townJob); } catch (Exception e) { tj = Town.Job.BUILDER; }
            br.town = new Town.Member(d, tj);
        } else br.town = null;
        br.equipBest();
    }

    private static void writeFile(File f, List<Snapshot> list) {
        try {
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            Properties p = new Properties();
            p.setProperty("version", "1");
            p.setProperty("count", Integer.toString(list.size()));
            for (int i = 0; i < list.size(); i++) {
                Snapshot s = list.get(i);
                String k = "bot." + i + ".";
                p.setProperty(k + "name", s.name);
                p.setProperty(k + "owner", s.owner);
                p.setProperty(k + "x", Double.toString(s.x));
                p.setProperty(k + "y", Double.toString(s.y));
                p.setProperty(k + "z", Double.toString(s.z));
                p.setProperty(k + "yaw", Float.toString(s.yaw));
                p.setProperty(k + "pitch", Float.toString(s.pitch));
                p.setProperty(k + "health", Integer.toString(s.health));
                p.setProperty(k + "hasHome", Boolean.toString(s.hasHome));
                p.setProperty(k + "homeX", Integer.toString(s.homeX));
                p.setProperty(k + "homeY", Integer.toString(s.homeY));
                p.setProperty(k + "homeZ", Integer.toString(s.homeZ));
                p.setProperty(k + "inv", s.inv);
                p.setProperty(k + "mode", s.mode);
                p.setProperty(k + "job", s.job);
                p.setProperty(k + "after", s.after);
                p.setProperty(k + "wantLabel", s.wantLabel);
                p.setProperty(k + "wantCraft", Integer.toString(s.wantCraft));
                p.setProperty(k + "wantCount", Integer.toString(s.wantCount));
                p.setProperty(k + "deliverHome", Boolean.toString(s.deliverHome));
                p.setProperty(k + "ordered", Boolean.toString(s.ordered));
                p.setProperty(k + "townLeft", Boolean.toString(s.townLeft));
                p.setProperty(k + "tx", Integer.toString(s.tx));
                p.setProperty(k + "ty", Integer.toString(s.ty));
                p.setProperty(k + "tz", Integer.toString(s.tz));
                p.setProperty(k + "planName", s.planName);
                p.setProperty(k + "planW", Integer.toString(s.planW));
                p.setProperty(k + "planX", Integer.toString(s.planX));
                p.setProperty(k + "planY", Integer.toString(s.planY));
                p.setProperty(k + "planZ", Integer.toString(s.planZ));
                p.setProperty(k + "planF", Integer.toString(s.planF));
                p.setProperty(k + "planIdx", Integer.toString(s.planIdx));
                p.setProperty(k + "hasFarm", Boolean.toString(s.hasFarm));
                p.setProperty(k + "farmX", Integer.toString(s.farmX));
                p.setProperty(k + "farmY", Integer.toString(s.farmY));
                p.setProperty(k + "farmZ", Integer.toString(s.farmZ));
                p.setProperty(k + "chores", s.chores);
                p.setProperty(k + "guideDone", s.guideDone);
                p.setProperty(k + "routineStep", Integer.toString(s.routineStep));
                p.setProperty(k + "routineHouses", Integer.toString(s.routineHouses));
                p.setProperty(k + "routineMade", s.routineMade);
                p.setProperty(k + "lastReport", s.lastReport);
                p.setProperty(k + "inTown", Boolean.toString(s.inTown));
                if (s.inTown) {
                    p.setProperty(k + "townX", Integer.toString(s.townX));
                    p.setProperty(k + "townY", Integer.toString(s.townY));
                    p.setProperty(k + "townZ", Integer.toString(s.townZ));
                    p.setProperty(k + "townDay", Long.toString(s.townDay));
                    p.setProperty(k + "townJob", s.townJob);
                    p.setProperty(k + "townPlots", s.townPlots);
                    p.setProperty(k + "quarryX", Integer.toString(s.quarryX));
                    p.setProperty(k + "quarryZ", Integer.toString(s.quarryZ));
                }
            }
            File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                p.store(out, "ClassicBots per-world bot save state");
            }
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Throwable ignored) {}
    }

    private static List<Snapshot> readFile(File f) {
        List<Snapshot> out = new ArrayList<>();
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(f)) { p.load(in); } catch (Throwable e) { return out; }
        int n = pi(p, "count", 0);
        for (int i = 0; i < n; i++) {
            String k = "bot." + i + ".";
            Snapshot s = new Snapshot();
            s.name = p.getProperty(k + "name", "Bot");
            s.owner = p.getProperty(k + "owner", "");
            s.x = pd(p, k + "x", 0); s.y = pd(p, k + "y", 64); s.z = pd(p, k + "z", 0);
            s.yaw = (float) pd(p, k + "yaw", 0); s.pitch = (float) pd(p, k + "pitch", 0);
            s.health = pi(p, k + "health", 20);
            s.hasHome = pb(p, k + "hasHome", false);
            s.homeX = pi(p, k + "homeX", 0); s.homeY = pi(p, k + "homeY", 64); s.homeZ = pi(p, k + "homeZ", 0);
            s.inv = p.getProperty(k + "inv", "");
            s.mode = p.getProperty(k + "mode", "AUTO");
            s.job = p.getProperty(k + "job", "NONE");
            s.after = p.getProperty(k + "after", "NONE");
            s.wantLabel = p.getProperty(k + "wantLabel", "");
            s.wantCraft = pi(p, k + "wantCraft", 0);
            s.wantCount = pi(p, k + "wantCount", 0);
            s.deliverHome = pb(p, k + "deliverHome", false);
            s.ordered = pb(p, k + "ordered", false);
            s.townLeft = pb(p, k + "townLeft", false);
            s.tx = pi(p, k + "tx", 0); s.ty = pi(p, k + "ty", 0); s.tz = pi(p, k + "tz", 0);
            s.planName = p.getProperty(k + "planName", "");
            s.planW = pi(p, k + "planW", 5);
            s.planX = pi(p, k + "planX", 0); s.planY = pi(p, k + "planY", 0); s.planZ = pi(p, k + "planZ", 0);
            s.planF = pi(p, k + "planF", 0); s.planIdx = pi(p, k + "planIdx", 0);
            s.hasFarm = pb(p, k + "hasFarm", false);
            s.farmX = pi(p, k + "farmX", 0); s.farmY = pi(p, k + "farmY", 0); s.farmZ = pi(p, k + "farmZ", 0);
            s.chores = p.getProperty(k + "chores", "");
            s.guideDone = p.getProperty(k + "guideDone", "");
            s.routineStep = pi(p, k + "routineStep", 0);
            s.routineHouses = pi(p, k + "routineHouses", 0);
            s.routineMade = p.getProperty(k + "routineMade", "");
            s.lastReport = p.getProperty(k + "lastReport", "");
            s.inTown = pb(p, k + "inTown", false);
            if (s.inTown) {
                s.townX = pi(p, k + "townX", 0); s.townY = pi(p, k + "townY", 64); s.townZ = pi(p, k + "townZ", 0);
                s.townDay = pl(p, k + "townDay", 0);
                s.townJob = p.getProperty(k + "townJob", "BUILDER");
                s.townPlots = p.getProperty(k + "townPlots", "");
                s.quarryX = pi(p, k + "quarryX", Integer.MIN_VALUE);
                s.quarryZ = pi(p, k + "quarryZ", 0);
            }
            out.add(s);
        }
        return out;
    }

    private static int pi(Properties p, String k, int d) { try { return Integer.parseInt(p.getProperty(k, "").trim()); } catch (Exception e) { return d; } }
    private static long pl(Properties p, String k, long d) { try { return Long.parseLong(p.getProperty(k, "").trim()); } catch (Exception e) { return d; } }
    private static double pd(Properties p, String k, double d) { try { return Double.parseDouble(p.getProperty(k, "").trim()); } catch (Exception e) { return d; } }
    private static boolean pb(Properties p, String k, boolean d) { String v = p.getProperty(k); return v == null ? d : Boolean.parseBoolean(v.trim()); }
}
