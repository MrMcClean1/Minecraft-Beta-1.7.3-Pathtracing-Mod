package com.mrmcclean.betapt.bots;

import net.minecraft.block.Block;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.Monster;
import net.minecraft.item.FoodItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.World;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 2-Tier Pure-AI Raw Motor Controller for Classic/Beta/Alpha bots.
 * Queries Ollama (minecraft-qwen:0.8b by default) asynchronously for low-level raw motor actions
 * (forward, strafe, dyaw, dpitch, jump, sneak, sprint, attack, use, hotbar, duration_ticks) using
 * VOXELS + TARGETS + HIST + NEXT + ENTITIES + HOTBAR, and falls back cleanly to scripted Brain
 * whenever Ollama is offline.
 */
public final class PureAiMotor {
    private static final ExecutorService POOL = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "ClassicBots-PureAI");
        t.setDaemon(true);
        return t;
    });

    private static final Pattern THINK_BLOCK = Pattern.compile("<think>.*?</think>", Pattern.DOTALL);
    private static final String SYSTEM_PROMPT =
            "You are a Pure-AI Minecraft agent outputting RAW MOTOR CONTROLS directly.\n"
            + "Voxel legend: .=air #=solid W=water L=lava O=ore T=log M=machine/chest H=hazard ?=unloaded.\n"
            + "Use TARGETS bearings (deg: +right, -left) to turn toward logs/ores/drops and walk to them;\n"
            + "use NEXT for your current progression objective; check HIST and if stuck or missing, turn >=40 deg and move!\n"
            + "Maximize verifiable survival and resource progress: attack=true only when looking at a target/mob,\n"
            + "jump over 1-block ledges, avoid lava/hazards, and use=true while holding food when HP is low.\n"
            + "Leave say=\"\" unless directly asked to speak. Output valid JSON matching the exact motor schema.";

    private static final String SCHEMA_JSON = "{"
            + "\"type\":\"object\","
            + "\"properties\":{"
            + "\"forward\":{\"type\":\"integer\",\"minimum\":-1,\"maximum\":1},"
            + "\"strafe\":{\"type\":\"integer\",\"minimum\":-1,\"maximum\":1},"
            + "\"dyaw\":{\"type\":\"number\",\"minimum\":-90,\"maximum\":90},"
            + "\"dpitch\":{\"type\":\"number\",\"minimum\":-45,\"maximum\":45},"
            + "\"jump\":{\"type\":\"boolean\"},"
            + "\"sneak\":{\"type\":\"boolean\"},"
            + "\"sprint\":{\"type\":\"boolean\"},"
            + "\"attack\":{\"type\":\"boolean\"},"
            + "\"use\":{\"type\":\"boolean\"},"
            + "\"hotbar\":{\"type\":\"integer\",\"minimum\":0,\"maximum\":8},"
            + "\"duration_ticks\":{\"type\":\"integer\",\"minimum\":4,\"maximum\":20},"
            + "\"say\":{\"type\":\"string\"}"
            + "},"
            + "\"required\":[\"forward\",\"strafe\",\"dyaw\",\"dpitch\",\"jump\",\"sneak\",\"sprint\",\"attack\",\"use\",\"hotbar\",\"duration_ticks\",\"say\"]"
            + "}";

    public static final class MotorAction {
        public final int forward, strafe, hotbar, durationTicks;
        public final float dyaw, dpitch;
        public final boolean jump, sneak, sprint, attack, use;
        public final String say;

        public MotorAction(int forward, int strafe, float dyaw, float dpitch, boolean jump, boolean sneak,
                           boolean sprint, boolean attack, boolean use, int hotbar, int durationTicks, String say) {
            this.forward = forward;
            this.strafe = strafe;
            this.dyaw = dyaw;
            this.dpitch = dpitch;
            this.jump = jump;
            this.sneak = sneak;
            this.sprint = sprint;
            this.attack = attack;
            this.use = use;
            this.hotbar = hotbar;
            this.durationTicks = durationTicks;
            this.say = say == null ? "" : say;
        }
    }

    public static final class State {
        public volatile boolean requestInFlight;
        public volatile MotorAction pendingAction;
        public volatile int offlineBackoffUntilAge;
        public MotorAction activeAction;
        public int ticksRemaining;
        public int totalChunkTicks = 10;
        public int nextDecisionAge;
        public double startX, startZ;
        public int startItemCount;
        public boolean chunkAttempted, chunkSucceeded;
        public double lastReward;
        public String lastOutcome = "neutral";
        public final ArrayDeque<String> recentHistory = new ArrayDeque<>(5);
        public String lastActionSig = "";
        public int consecutiveFails;

        void recordHistory(MotorAction act, String outcome, String reason) {
            if (act == null) return;
            StringBuilder s = new StringBuilder(24);
            if (act.forward > 0) s.append("fwd");
            else if (act.forward < 0) s.append("back");
            if (act.strafe != 0) s.append(act.strafe > 0 ? "+R" : "+L");
            if (Math.abs(act.dyaw) >= 10f) s.append(act.dyaw > 0 ? "+turnR" : "+turnL");
            if (act.jump) s.append("+jmp");
            if (act.attack) s.append("+atk");
            if (act.use) s.append("+use");
            if (s.length() == 0) s.append("wait");
            String sig = s.toString();
            boolean failed = "fail".equals(outcome);
            if (failed && sig.equals(lastActionSig)) consecutiveFails++;
            else if (failed) consecutiveFails = 1;
            else consecutiveFails = 0;
            lastActionSig = sig;
            if (recentHistory.size() >= 4) recentHistory.pollFirst();
            recentHistory.addLast(sig + "->" + reason);
        }
    }

    private PureAiMotor() {}

    private static boolean isLoaded(World w, int x, int y, int z) {
        return w.isPosLoaded(x, y, z);
    }

    public static boolean tick(Brain brain) {
        if (!BotConfig.pureAiMode || !BotConfig.modelOn || BotConfig.modelUrl == null || BotConfig.modelUrl.isEmpty()) {
            return false;
        }
        BotEntity b = brain.b;
        World w = b.world;
        if (w == null || w.isRemote) return false;
        State st = brain.pureAi;

        if (b.age < st.offlineBackoffUntilAge) return false;

        if (st.pendingAction != null) {
            st.activeAction = st.pendingAction;
            st.pendingAction = null;
            st.totalChunkTicks = Math.max(4, Math.min(20, st.activeAction.durationTicks));
            st.ticksRemaining = st.totalChunkTicks;
            st.chunkAttempted = false;
            st.chunkSucceeded = false;
            st.startX = b.x;
            st.startZ = b.z;
            st.startItemCount = totalItems(b);
        }

        if (!st.requestInFlight && st.ticksRemaining <= 2 && b.age >= st.nextDecisionAge) {
            st.requestInFlight = true;
            st.nextDecisionAge = b.age + Math.max(4, BotConfig.pureAiIntervalTicks);
            final String obs = buildObservation(brain, st);
            final String baseUrl = BotConfig.modelUrl.replaceAll("/+$", "");
            final String model = (BotConfig.pureAiModel != null && !BotConfig.pureAiModel.trim().isEmpty())
                    ? BotConfig.pureAiModel.trim() : BotConfig.model;
            final String botName = b.botName();
            final int ageAtStart = b.age;
            POOL.submit(() -> {
                double temp = st.consecutiveFails >= 2 ? 0.70 : 0.35;
                MotorAction act = queryOllama(baseUrl + "/api/chat", model, botName, obs, temp);
                if (act != null) {
                    if (st.consecutiveFails >= 2 && act.forward == 0 && act.strafe == 0 && Math.abs(act.dyaw) < 10f && !act.attack && !act.use) {
                        act = new MotorAction(1, 0, (ageAtStart & 1) == 0 ? 55f : -55f, 0f, true, false, false, false, false, act.hotbar, 12, "");
                    }
                    st.pendingAction = act;
                } else {
                    st.offlineBackoffUntilAge = ageAtStart + 200; // 10s backoff when Ollama offline
                }
                st.requestInFlight = false;
            });
        }

        if (st.activeAction == null || st.ticksRemaining <= 0) {
            return false;
        }

        applyMotorTick(brain, st);
        st.ticksRemaining--;
        if (st.ticksRemaining <= 0) {
            int gained = Math.max(0, totalItems(b) - st.startItemCount);
            double moved = Math.hypot(b.x - st.startX, b.z - st.startZ);
            double r = gained * 1.0 + (st.chunkSucceeded ? 0.5 : (st.chunkAttempted ? -0.35 : 0.0))
                    + (moved >= 1.0 ? 0.25 : (gained == 0 && !st.chunkSucceeded && moved < 0.15 ? -0.50 : 0.0));
            st.lastReward = Math.round(r * 100.0) / 100.0;
            st.lastOutcome = r >= 0.45 ? "win" : (r <= -0.35 ? "fail" : "neutral");
            String reason = gained > 0 ? "+gain" : (st.chunkSucceeded ? "+ok" : (st.chunkAttempted ? "-miss" : (moved >= 1.0 ? "+move" : "-stuck")));
            st.recordHistory(st.activeAction, st.lastOutcome, reason);
            st.activeAction = null;
        }
        return true;
    }

    private static void applyMotorTick(Brain brain, State st) {
        BotEntity b = brain.b;
        MotorAction act = st.activeAction;
        int denom = Math.max(1, st.totalChunkTicks);
        b.yaw = wrapDeg(b.yaw + (act.dyaw / denom));
        b.pitch = Math.max(-85f, Math.min(85f, b.pitch + (act.dpitch / denom)));
        int slot = Math.max(0, Math.min(8, act.hotbar));
        b.heldStack = b.inv[slot];
        b.hold(b.heldStack);

        float spd = act.sneak ? 0.45f : (act.sprint ? 1.15f : 0.95f);
        b.setRawMotor(act.forward * spd, act.strafe * spd, act.jump);

        if (st.ticksRemaining == st.totalChunkTicks) {
            if (act.attack) {
                st.chunkAttempted = true;
                if (performAttack(brain)) st.chunkSucceeded = true;
            }
            if (act.use) {
                st.chunkAttempted = true;
                if (performUse(b)) st.chunkSucceeded = true;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean performAttack(Brain brain) {
        BotEntity b = brain.b;
        World w = b.world;
        b.swing();
        double yawRad = Math.toRadians(b.yaw);
        double pitchRad = Math.toRadians(b.pitch);
        double lx = -Math.sin(yawRad) * Math.cos(pitchRad);
        double ly = -Math.sin(pitchRad);
        double lz = Math.cos(yawRad) * Math.cos(pitchRad);
        double ex = b.x, ey = b.y + 1.5, ez = b.z;

        // 1. Check nearby living entity in front within 3.5m
        Box box = Box.createCached(ex - 3.5, ey - 2.0, ez - 3.5, ex + 3.5, ey + 2.0, ez + 3.5);
        List<Entity> ents = w.getEntities(b, box);
        LivingEntity best = null;
        double bestD = Double.MAX_VALUE;
        for (Entity e : ents) {
            if (!(e instanceof LivingEntity) || !e.isAlive()) continue;
            double dx = e.x - ex, dy = (e.y + 0.8) - ey, dz = e.z - ez;
            double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (dist < 3.6 && dist > 0.05) {
                double dot = (dx * lx + dy * ly + dz * lz) / dist;
                if (dot > 0.55 && dist < bestD) { bestD = dist; best = (LivingEntity) e; }
            }
        }
        if (best != null) {
            ItemStack h = b.heldStack;
            int dmg = h != null ? Math.max(1, h.getAttackDamage(best)) : 1;
            best.damage(b, dmg);
            return true;
        }

        // 2. Raymarch 4.0m to break targeted solid block (loaded chunks only)
        for (double t = 0.6; t <= 4.0; t += 0.35) {
            int bx = MathHelper.floor(ex + lx * t);
            int by = MathHelper.floor(ey + ly * t);
            int bz = MathHelper.floor(ez + lz * t);
            if (by < 1 || by > 126 || !isLoaded(w, bx, by, bz)) return false;
            int id = w.getBlockId(bx, by, bz);
            if (id != 0 && id != 7 && id != 8 && id != 9 && id != 10 && id != 11) {
                brain.dig(bx, by, bz);
                return true;
            }
        }
        return false;
    }

    private static boolean performUse(BotEntity b) {
        ItemStack h = b.heldStack;
        if (h != null && h.getItem() instanceof FoodItem && b.health < 18) {
            int heal = ((FoodItem) h.getItem()).getHealthRestored();
            b.health = Math.min(20, b.health + Math.max(2, heal));
            h.count--;
            if (h.count <= 0) {
                for (int i = 0; i < b.inv.length; i++) {
                    if (b.inv[i] == h) { b.inv[i] = null; break; }
                }
                b.heldStack = null;
            }
            return true;
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static String buildObservation(Brain brain, State st) {
        BotEntity b = brain.b;
        World w = b.world;
        int fx = MathHelper.floor(b.x), fy = MathHelper.floor(b.boundingBox.minY + 0.01), fz = MathHelper.floor(b.z);
        float yaw = wrapDeg(b.yaw), pitch = Math.max(-90f, Math.min(90f, b.pitch));
        String goal = brain.job != Brain.Job.NONE ? brain.job.name().toLowerCase(Locale.ROOT) : "survive_gather";

        StringBuilder sb = new StringBuilder(600);
        sb.append("SELF pos=").append(fx).append(',').append(fy).append(',').append(fz)
                .append(" yaw=").append((int) yaw).append(" pitch=").append((int) pitch)
                .append(" hp=").append(b.health).append("/20 food=20")
                .append(" ground=").append(b.onGround ? 1 : 0)
                .append(" water=").append(b.isSubmergedInWater() ? 1 : 0)
                .append(" slot=0 held=").append(itemName(b.heldStack))
                .append(" goal=").append(goal)
                .append(" last_r=").append(String.format(Locale.ROOT, "%.2f", st.lastReward))
                .append("(").append(st.lastOutcome).append(")\n");

        // LOOK raymarch
        double yawRad = Math.toRadians(yaw), pitchRad = Math.toRadians(pitch);
        double lx = -Math.sin(yawRad) * Math.cos(pitchRad), ly = -Math.sin(pitchRad), lz = Math.cos(yawRad) * Math.cos(pitchRad);
        String lookStr = "air";
        for (double t = 0.6; t <= 4.5; t += 0.35) {
            int bx = MathHelper.floor(b.x + lx * t), by = MathHelper.floor(b.y + 1.5 + ly * t), bz = MathHelper.floor(b.z + lz * t);
            if (by < 1 || by > 126 || !isLoaded(w, bx, by, bz)) break;
            int id = w.getBlockId(bx, by, bz);
            if (id != 0) {
                lookStr = blockName(id) + "@" + String.format(Locale.ROOT, "%.1f", t);
                break;
            }
        }
        sb.append("LOOK ").append(lookStr).append('\n');
        sb.append("NEXT: ").append(goal).append('\n');

        if (!st.recentHistory.isEmpty()) {
            sb.append("HIST: ");
            int i = 0;
            for (String h : st.recentHistory) { if (i++ > 0) sb.append(" | "); sb.append(h); }
            if (st.consecutiveFails >= 2) sb.append(" !STUCK(turn>=45d&move)");
            sb.append('\n');
        }

        // 5x3x5 local voxel grid
        double fwdX = -Math.sin(yawRad), fwdZ = Math.cos(yawRad);
        double rightX = -fwdZ, rightZ = fwdX;
        sb.append("VOXELS(F+2..F-2 x R-2..R+2):\n");
        String[] layers = {"Y-1:", "Y+0:", "Y+1:"};
        for (int dy = -1; dy <= 1; dy++) {
            sb.append(layers[dy + 1]);
            for (int f = 2; f >= -2; f--) {
                if (f < 2) sb.append('/');
                for (int r = -2; r <= 2; r++) {
                    int wx = fx + (int) Math.round(fwdX * f + rightX * r);
                    int wy = fy + dy;
                    int wz = fz + (int) Math.round(fwdZ * f + rightZ * r);
                    if (wy < 0 || wy > 127 || !isLoaded(w, wx, wy, wz)) sb.append('?');
                    else sb.append(classifyId(w.getBlockId(wx, wy, wz)));
                }
            }
            sb.append('\n');
        }

        // Compass targets within radius 10
        String tgts = scanTargets(w, b, fx, fy, fz, yaw);
        if (!tgts.isEmpty()) sb.append("TARGETS:").append(tgts).append('\n');

        // Smart variable threat radar (incoming projectiles <=28m, mobs up to microAiLongRange with LOS)
        int scanR = Math.max(14, Math.min(80, BotConfig.microAiLongRange));
        int vertR = Math.min(32, Math.max(6, scanR / 2));
        Box ebox = Box.createCached(b.x - scanR, b.y - vertR, b.z - scanR, b.x + scanR, b.y + vertR, b.z + scanR);
        List<Entity> near = new ArrayList<>();
        for (Object o : w.getEntities(b, ebox)) {
            if (o instanceof Entity) {
                Entity e = (Entity) o;
                if (!e.isAlive()) continue;
                if (isIncomingProjectile(b, e)) { near.add(e); continue; }
                if (e instanceof ItemEntity) { if (b.getDistance(e) <= 14.0) near.add(e); continue; }
                if (e instanceof LivingEntity) {
                    double d = b.getDistance(e);
                    if (isLongRange(e)) { if (d <= BotConfig.microAiLongRange && (d <= BotConfig.microAiRangedRange || b.canSeeEntity(e))) near.add(e); }
                    else if (e instanceof Monster) {
                        String nm = e.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                        double r = (nm.contains("skeleton") || nm.contains("creeper") || nm.contains("ghast")) ? Math.max(14, BotConfig.microAiRangedRange) : Math.max(14, BotConfig.microAiCombatRange);
                        if (d <= r) near.add(e);
                    } else if (d <= 14.0) near.add(e);
                }
            }
        }
        near.sort(Comparator.comparingDouble(e -> {
            double d = b.getDistance(e);
            if (isIncomingProjectile(b, e)) return d * 0.05;
            if (isLongRange(e)) return d * 0.25;
            return d;
        }));
        sb.append("ENTITIES:");
        if (near.isEmpty()) sb.append(" none");
        else {
            int n = 0;
            for (Entity e : near) {
                if (n++ >= 6) break;
                double ex = e.x - b.x, ez = e.z - b.z;
                double d = Math.hypot(ex, ez);
                int rel = (int) wrapDeg((float) (Math.toDegrees(Math.atan2(-ex, ez)) - yaw));
                String tag = (isIncomingProjectile(b, e) || isLongRange(e)) ? "!!" : ((e instanceof Monster) ? "!" : (e instanceof ItemEntity ? "$" : ""));
                String nm = (e instanceof ItemEntity) ? ("drop:" + itemName(((ItemEntity) e).stack)) : e.getClass().getSimpleName().toLowerCase(Locale.ROOT);
                sb.append(' ').append(tag).append(nm).append('@').append(String.format(Locale.ROOT, "%.1f", d)).append('(').append(rel).append("d)");
            }
        }
        sb.append('\n');

        sb.append("HOTBAR:");
        for (int i = 0; i < 9 && i < b.inv.length; i++) {
            ItemStack s = b.inv[i];
            if (s != null && s.count > 0) sb.append(' ').append(i).append(':').append(s.count).append('x').append(itemName(s));
        }
        return sb.toString();
    }

    private static String scanTargets(World w, BotEntity b, int fx, int fy, int fz, float yaw) {
        int lx = 0, ly = 0, lz = 0, ox = 0, oy = 0, oz = 0, mx = 0, my = 0, mz = 0;
        int lid = 0, oid = 0, mid = 0;
        double dl = Double.MAX_VALUE, do2 = Double.MAX_VALUE, dm = Double.MAX_VALUE;
        for (int dy = -2; dy <= 3; dy++) {
            int wy = fy + dy;
            if (wy < 1 || wy > 126) continue;
            for (int dx = -10; dx <= 10; dx++) {
                int step = Math.abs(dx) > 6 ? 2 : 1;
                for (int dz = -10; dz <= 10; dz += step) {
                    if (dx == 0 && dz == 0 && dy == 0) continue;
                    int wx = fx + dx, wz = fz + dz;
                    if (!isLoaded(w, wx, wy, wz)) continue;
                    int id = w.getBlockId(wx, wy, wz);
                    if (id == 0) continue;
                    char c = classifyId(id);
                    if (c != 'T' && c != 'O' && c != 'M') continue;
                    double d2 = dx * dx + dy * dy + dz * dz;
                    if (c == 'T' && d2 < dl) { dl = d2; lx = wx; ly = wy; lz = wz; lid = id; }
                    else if (c == 'O' && d2 < do2) { do2 = d2; ox = wx; oy = wy; oz = wz; oid = id; }
                    else if (c == 'M' && d2 < dm) { dm = d2; mx = wx; my = wy; mz = wz; mid = id; }
                }
            }
        }
        StringBuilder out = new StringBuilder(96);
        if (lid != 0) out.append(bearing(blockName(lid), b, lx, lz, yaw, Math.sqrt(dl)));
        if (oid != 0) out.append(bearing(blockName(oid), b, ox, oz, yaw, Math.sqrt(do2)));
        if (mid != 0) out.append(bearing(blockName(mid), b, mx, mz, yaw, Math.sqrt(dm)));
        return out.toString();
    }

    private static String bearing(String name, BotEntity b, int tx, int tz, float yaw, double dist) {
        double ex = (tx + 0.5) - b.x, ez = (tz + 0.5) - b.z;
        int rel = (int) wrapDeg((float) (Math.toDegrees(Math.atan2(-ex, ez)) - yaw));
        return " " + name + "@" + String.format(Locale.ROOT, "%.1f", dist) + "m(" + (rel >= 0 ? "+" : "") + rel + "d)";
    }

    private static char classifyId(int id) {
        if (id == 0) return '.';
        if (id == 10 || id == 11) return 'L';
        if (id == 8 || id == 9) return 'W';
        if (id == 51 || id == 81) return 'H';
        if (id == 17) return 'T';
        if (id == 14 || id == 15 || id == 16 || id == 21 || id == 56 || id == 73 || id == 74) return 'O';
        if (id == 54 || id == 58 || id == 61 || id == 62) return 'M';
        Block blk = Bots.block(id);
        return (blk != null && blk.material.blocksMovement()) ? '#' : '.';
    }

    private static String blockName(int id) {
        switch (id) {
            case 17: return "oak_log";
            case 14: return "gold_ore";
            case 15: return "iron_ore";
            case 16: return "coal_ore";
            case 21: return "lapis_ore";
            case 56: return "diamond_ore";
            case 73: case 74: return "redstone_ore";
            case 54: return "chest";
            case 58: return "crafting_table";
            case 61: case 62: return "furnace";
            case 1: return "stone";
            case 4: return "cobblestone";
            case 2: case 3: return "dirt";
            default: return "block_" + id;
        }
    }

    private static String itemName(ItemStack s) {
        if (s == null || s.count <= 0) return "hand";
        return s.itemId < 256 ? blockName(s.itemId) : ("item_" + s.itemId);
    }

    private static int totalItems(BotEntity b) {
        int n = 0;
        for (ItemStack s : b.inv) if (s != null && s.count > 0) n += s.count;
        return n;
    }

    private static float wrapDeg(float d) {
        while (d >= 180f) d -= 360f;
        while (d < -180f) d += 360f;
        return d;
    }

    private static boolean isLongRange(Entity e) {
        String nm = e.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        return nm.contains("ghast") || nm.contains("blaze") || nm.contains("dragon") || nm.contains("wither");
    }

    private static boolean isIncomingProjectile(BotEntity b, Entity e) {
        if (!e.isAlive() || e.onGround) return false;
        String nm = e.getClass().getSimpleName().toLowerCase(Locale.ROOT);
        if (!nm.contains("arrow") && !nm.contains("fireball") && !nm.contains("projectile")) return false;
        double d = b.getDistance(e);
        if (d > 28.0 || d < 0.2) return false;
        double spd2 = e.velocityX * e.velocityX + e.velocityY * e.velocityY + e.velocityZ * e.velocityZ;
        if (spd2 < 0.004) return false;
        double tx = b.x - e.x, ty = (b.y + 1.2) - e.y, tz = b.z - e.z;
        double dot = (e.velocityX * tx + e.velocityY * ty + e.velocityZ * tz) / Math.sqrt(spd2 * (tx * tx + ty * ty + tz * tz) + 1e-6);
        return dot > 0.35;
    }

    private static MotorAction queryOllama(String endpointUrl, String model, String botName, String obs, double temperature) {
        HttpURLConnection conn = null;
        try {
            String body = "{"
                    + "\"model\":" + jsonStr(model) + ","
                    + "\"stream\":false,\"think\":false,\"keep_alive\":\"30m\","
                    + "\"messages\":["
                    + "{\"role\":\"system\",\"content\":" + jsonStr(SYSTEM_PROMPT + "\nAgent=" + botName) + "},"
                    + "{\"role\":\"user\",\"content\":" + jsonStr(obs) + "}"
                    + "],"
                    + "\"format\":" + SCHEMA_JSON + ","
                    + "\"options\":{\"temperature\":" + String.format(Locale.ROOT, "%.2f", temperature) + ",\"num_predict\":180,\"num_ctx\":2048}"
                    + "}";
            conn = (HttpURLConnection) new URL(endpointUrl).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(8000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) { os.write(bytes); }
            if (conn.getResponseCode() != 200) return null;
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            try (InputStream is = conn.getInputStream()) {
                int r;
                while ((r = is.read(buf)) > 0) baos.write(buf, 0, r);
            }
            return parseAction(new String(baos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static MotorAction parseAction(String raw) {
        try {
            // Unwrap outer Ollama response {"message":{"content":"..."}}
            Matcher mc = Pattern.compile("\"content\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(raw);
            String inner = mc.find() ? unescape(mc.group(1)) : raw;
            inner = THINK_BLOCK.matcher(inner).replaceAll("").trim();
            int f = inner.indexOf('{'), l = inner.lastIndexOf('}');
            if (f < 0 || l <= f) return null;
            String j = inner.substring(f, l + 1);
            int fwd = clampInt(readInt(j, "forward", 0), -1, 1);
            int str = clampInt(readInt(j, "strafe", 0), -1, 1);
            float dyaw = Math.max(-90f, Math.min(90f, readFloat(j, "dyaw", 0f)));
            float dpitch = Math.max(-45f, Math.min(45f, readFloat(j, "dpitch", 0f)));
            boolean jmp = readBool(j, "jump", false);
            boolean snk = readBool(j, "sneak", false);
            boolean spr = readBool(j, "sprint", false) && !snk;
            boolean atk = readBool(j, "attack", false);
            boolean use = readBool(j, "use", false);
            if (spr && fwd == 0 && str == 0 && !atk && !use) fwd = 1;
            int hb = clampInt(readInt(j, "hotbar", 0), 0, 8);
            int dur = clampInt(readInt(j, "duration_ticks", 10), 4, 20);
            return new MotorAction(fwd, str, dyaw, dpitch, jmp, snk, spr, atk, use, hb, dur, "");
        } catch (Exception e) {
            return null;
        }
    }

    private static int readInt(String j, String k, int d) {
        Matcher m = Pattern.compile("\"" + k + "\"\\s*:\\s*(-?\\d+)").matcher(j);
        return m.find() ? Integer.parseInt(m.group(1)) : d;
    }

    private static float readFloat(String j, String k, float d) {
        Matcher m = Pattern.compile("\"" + k + "\"\\s*:\\s*(-?\\d+(?:\\.\\d+)?)").matcher(j);
        return m.find() ? Float.parseFloat(m.group(1)) : d;
    }

    private static boolean readBool(String j, String k, boolean d) {
        Matcher m = Pattern.compile("\"" + k + "\"\\s*:\\s*(true|false)").matcher(j);
        return m.find() ? Boolean.parseBoolean(m.group(1)) : d;
    }

    private static int clampInt(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private static String jsonStr(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') sb.append("\\\"");
            else if (c == '\\') sb.append("\\\\");
            else if (c == '\n') sb.append("\\n");
            else if (c == '\r') sb.append("\\r");
            else if (c == '\t') sb.append("\\t");
            else if (c >= 32) sb.append(c);
        }
        sb.append('"');
        return sb.toString();
    }

    private static String unescape(String s) {
        return s.replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t").replace("\\\"", "\"").replace("\\\\", "\\");
    }
}
