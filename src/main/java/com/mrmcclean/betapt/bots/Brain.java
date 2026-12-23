package com.mrmcclean.betapt.bots;

import net.minecraft.block.Block;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.Monster;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.FoodItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.util.math.MathHelper;

import java.util.*;

/**
 * What a bot does. Modes say what it does when it has nothing else to do (follow its owner, stay, guard, keep
 * house); jobs are errands (gather 16 iron, hunt, put things away, go home, fetch its things after fainting).
 * Fighting comes first, then eating, then the job, then the mode. Chores are standing errands checked once a minute:
 * "keep me stocked with 32 coal" keeps 32 coal in the home chest.
 */
public class Brain {
    public enum Mode { FOLLOW, STAY, GUARD, HOME, AUTO } // AUTO: on its own (the default): its own home, the guide, routines, a town
    public enum Job { NONE, GATHER, HUNT, DELIVER, DEPOSIT, GO_HOME, COME, EXPLORE, RECOVER, BUILD, FARM }

    final BotEntity b;
    public Mode mode = Mode.AUTO;
    /** Called off a town (/bot town stop): no town is founded for it by itself again. */
    boolean townLeft;
    public Job job = Job.NONE;
    Want want;
    int wantCount, jobTicks, idle, eatCooldown, attackCooldown, choreTimer = 600, thinkTimer;
    boolean deliverToHome;
    int[] target;          // block being mined
    float digProgress;
    int tx, ty, tz;        // job spot (explore, recover, come)
    /** After a gather started for something else (materials for a build, wood for a hoe): go back to this. */
    Job after = Job.NONE;
    // building: the plan, where it goes (front-left corner, facing) and how far along it is
    Blueprint plan;
    int planX, planY, planZ, planF, planIndex, planShort, outTicks;
    // farming: the middle of a 9 x 9 field, tended every half minute or so when there's work
    boolean hasFarm;
    int farmX, farmY, farmZ, farmCursor, farmTimer = 400, harvested, planted, farmWalk, farmLast = -1;
    private final Set<Integer> farmSkip = new HashSet<>();
    // mining: which way the staircase goes
    private int mineDir = -1, mineTurns, mineWalk;
    LivingEntity enemy;
    int enemyTicks;
    /** Its town and job there (Town, optional), or null. */
    Town.Member town;
    /** The progression guide's steps this bot has done itself (Guide.work), its tries at the current one, a rest between. */
    final Set<Integer> guideDone = new HashSet<>();
    int guideTries, guideRest;
    /** Infinite progression (Guide.routine): the next routine, and houses it has added by home. */
    int routineStep, routineHouses;
    int homeSpreadTries, pendingPlaceId;
    Personality personality;
    boolean hasShelter;
    int shelterX, shelterY, shelterZ;
    int mineTorchSteps, tradeCooldown, baseLightCooldown, bridgeCooldown;
    final Deque<String> diary = new ArrayDeque<>();
    final Map<String, Integer> failCounts = new HashMap<>();
    final Set<Integer> routineMade = new HashSet<>();

    Personality personality() {
        if (personality == null) personality = Personality.forName(b.botName());
        return personality;
    }

    void remember(String note) {
        if (note == null || note.isEmpty()) return;
        if (!diary.isEmpty() && note.equals(diary.peekLast())) return;
        diary.addLast(note);
        while (diary.size() > 12) diary.removeFirst();
    }

    void noteFailure(String key, String why) {
        failCounts.merge(key, 1, Integer::sum);
        remember("Failed: " + why);
    }

    String diaryLine() {
        if (diary.isEmpty()) return "Nothing recorded in my diary yet (I'm a " + personality().archetype.label + ").";
        List<String> recent = new ArrayList<>(diary);
        int from = Math.max(0, recent.size() - 4);
        return "Recent diary (" + personality().archetype.label + "): " + String.join("; ", recent.subList(from, recent.size())) + ".";
    }

    String stateForPlanner() {
        StringBuilder sb = new StringBuilder();
        sb.append("Health: ").append(b.health).append("/20, Time: ").append(Town.night(b.world) ? "night" : "day");
        sb.append(", Base: ").append(b.hasHome ? (b.homeX + "," + b.homeZ + " (" + routineHouses + " buildings, farm=" + hasFarm + ", chest=" + (homeChest() != null) + ")") : "none");
        sb.append(", PvP: ").append(BotConfig.pvpMode);
        sb.append("\nInventory: ").append(inventoryLine());
        if (!diary.isEmpty()) {
            List<String> d = new ArrayList<>(diary);
            sb.append("\nRecent diary: ").append(String.join(" | ", d.subList(Math.max(0, d.size() - 4), d.size())));
        }
        return sb.toString();
    }
    /** Until when what it says counts as a reply (you spoke to it): botChat=replies lets only those through. Lines said in chat. */
    int replyUntil, spoken;
    /** Working on something you asked for: what it says about it (done, can't find any) counts as a reply too. */
    boolean ordered;
    private int orderTick = -1;
    final List<Chore> chores = new ArrayList<>();
    final PureAiMotor.State pureAi = new PureAiMotor.State();
    String lastReport = "";
    private final Random rnd = new Random();

    static final class Chore { final String what; final int count; Chore(String w, int c) { what = w; count = c; } }

    Brain(BotEntity b) { this.b = b; }

    // ------------------------------------------------------------------ the loop

    void tick() {
        if (ordered && job == Job.NONE && b.age > replyUntil) ordered = false; // the order is done: quiet again
        if (attackCooldown > 0) attackCooldown--;
        if (eatCooldown > 0) eatCooldown--;
        if (tradeCooldown > 0) tradeCooldown--;
        if (baseLightCooldown > 0) baseLightCooldown--;
        if (bridgeCooldown > 0) bridgeCooldown--;
        b.pickUp();
        doors();
        Guide.watch(this); // the owner's progress: says so when a step is done (progression guide, on by default)
        if (survive()) return; // first, before fighting or work (AltoClef's survival chain outranks every task)
        if (BotConfig.pureAiMode && PureAiMotor.tick(this)) return;
        PlayerEntity owner = Bots.player(b.world, b.owner);
        if (fight(owner)) return;
        if (b.health < 16 && eatCooldown == 0) eat();
        if (job != Job.NONE) {
            if ((job == Job.EXPLORE || job == Job.GO_HOME) && b.inWaterNow() && bridgeCooldown == 0) tryRiverBridge();
            jobTicks++; runJob(owner); return;
        }
        if (Town.tick(this)) return; // town work (optional feature, off unless towns=true)
        if (--choreTimer <= 0) { choreTimer = 1200; if (startChore()) return; }
        if (hasFarm && --farmTimer <= 0) {
            farmTimer = 600;
            if (b.getDistance(farmX + 0.5, farmY, farmZ + 0.5) < 64 && nextFarmWork(false) != null) { harvested = planted = 0; startJob(Job.FARM); return; }
        }
        if (mode == Mode.AUTO && (town == null || !BotConfig.towns)) {
            bakeBread();
            if (b.age % 120 == 0) craftArmour();
            if (b.hasHome && b.age % 200 == 0) {
                String svc = MachineRunner.serviceAtHome(this);
                if (svc != null) remember(svc);
            }
            if (b.hasHome && b.age % 80 == 0) {
                if (freeSlots() <= 4 && homeChest() != null) { startJob(Job.DEPOSIT); return; }
                if (b.health < 16 && !hasFood() && Guide.exists(319)) {
                    Want fw = Want.of("food");
                    if (fw != null) { want = fw; wantCount = b.count(fw.items) + 4; deliverToHome = false; after = Job.GO_HOME; startJob(Job.HUNT); return; }
                }
            }
        }
        if (Guide.work(this)) return; // nothing to do for you: its own next guide step (progression guide, on by default)
        switch (mode) {
            case FOLLOW:
                if (owner == null) { if (b.hasHome) goHomeQuietly(); return; }
                double d = b.getDistance(owner);
                if (d > 48 && owner.onGround) { b.setPositionAndAngles(owner.x + rnd.nextInt(3) - 1, owner.y, owner.z + rnd.nextInt(3) - 1, b.yaw, 0); return; }
                if (d > 4) b.walkTo(owner.x, owner.y, owner.z, 3);
                else { b.stopMoving(); b.face(owner.x, owner.y + 1.5, owner.z); }
                break;
            case STAY:
                b.stopMoving();
                if (owner != null && b.getDistance(owner) < 8) b.face(owner.x, owner.y + 1.5, owner.z);
                break;
            case GUARD:
                if (owner != null && b.getDistance(owner) > 6) b.walkTo(owner.x, owner.y, owner.z, 4); else b.stopMoving();
                break;
            case HOME:
                goHomeQuietly();
                break;
            case AUTO: // independent player: spread out to claim its own dry base, then build, farm, mine, craft & expand
                if (!b.hasHome) {
                    if (b.onGround && !b.inWaterNow() && b.age > 100) claimIndependentHome(owner);
                } else goHomeQuietly();
                break;
        }
    }

    private void goHomeQuietly() {
        if (!b.hasHome) { b.stopMoving(); return; }
        // At night, shelter inside our built hut/house and close the door behind us like a real player
        if (Town.night(b.world) && hasShelter) {
            if (b.getDistance(shelterX + 0.5, shelterY, shelterZ + 0.5) > 2.2) {
                b.walkTo(shelterX + 0.5, shelterY, shelterZ + 0.5, 1.5);
            } else {
                b.stopMoving();
                closeNearbyDoor();
            }
            return;
        }
        if (b.inWaterNow() || b.getDistance(b.homeX + 0.5, b.homeY, b.homeZ + 0.5) > 6) {
            b.walkTo(b.homeX + 0.5, b.homeY, b.homeZ + 0.5, b.inWaterNow() ? 1.5 : 4);
        } else if (++idle % 200 == 0) {
            int wx = b.homeX + rnd.nextInt(9) - 4, wz = b.homeZ + rnd.nextInt(9) - 4;
            int wy = Town.groundYNear(b.world, wx, b.homeY, wz);
            if (Town.solidGround(b.world, wx, wy - 1, wz)) b.walkTo(wx + 0.5, wy, wz + 0.5, 1.5);
        }
    }

    // ------------------------------------------------------------------ staying alive

    private int[] safeSpot;

    /**
     * Reflexes that outrank everything (the idea of AltoClef's world survival chain, MIT): out of lava or fire to the
     * nearest safe floor (water first), up for air before drowning, and out of a block it got stuck inside.
     */
    private boolean survive() {
        int x = MathHelper.floor(b.x), y = MathHelper.floor(b.boundingBox.minY + 0.01), z = MathHelper.floor(b.z);
        if (b.inWall()) { // a block in its head (sand fell on it, it pillared into a ceiling): break it
            int hy = MathHelper.floor(b.y + b.getEyeHeight());
            if (b.world.getBlockId(x, hy, z) != 0) { b.stopMoving(); b.face(x + 0.5, hy + 0.5, z + 0.5); dig(x, hy, z); return true; }
        }
        boolean burning = b.burning(), drowning = b.isSubmergedInWater() && b.airLeft() < 120;
        if (!burning && !drowning) { safeSpot = null; return false; }
        if (safeSpot == null || b.age % 20 == 0) safeSpot = refuge(x, y, z, burning);
        if (drowning && safeSpot == null) { // nowhere better in reach: straight up, digging out if a block is over its head
            int hy = MathHelper.floor(b.y + b.getEyeHeight()) + 1;
            if (Bots.block(b.world.getBlockId(x, hy, z)) != null && Bots.block(b.world.getBlockId(x, hy, z)).material.blocksMovement()) dig(x, hy, z);
            b.holdJump();
            return true;
        }
        if (safeSpot == null) return false;
        if (b.walkTo(safeSpot[0] + 0.5, safeSpot[1], safeSpot[2] + 0.5, 0.6)) safeSpot = null;
        b.holdJump();
        return true;
    }

    /** The nearest spot within 8 blocks: water when burning, else air at head height with a floor, away from lava and fire. */
    private int[] refuge(int x, int y, int z, boolean burning) {
        int[] best = null; double bd = Double.MAX_VALUE;
        for (int dx = -8; dx <= 8; dx++) for (int dz = -8; dz <= 8; dz++) for (int dy = -3; dy <= 4; dy++) {
            int px = x + dx, py = y + dy, pz = z + dz;
            int feet = b.world.getBlockId(px, py, pz), head = b.world.getBlockId(px, py + 1, pz);
            double d = dx * dx + dz * dz + dy * dy * 2;
            if (burning && Nav.water(feet)) d -= 40; // water puts the fire out
            else {
                if (Nav.water(head) || !air(px, py, pz) || !air(px, py + 1, pz) || !solid(px, py - 1, pz)) continue;
                if (burning && (Nav.lava(feet) || feet == 51 || liquidNext(px, py, pz) && !Nav.water(b.world.getBlockId(px + 1, py, pz)))) continue;
            }
            if (Nav.lava(b.world.getBlockId(px, py - 1, pz)) || Nav.lava(b.world.getBlockId(px + 1, py, pz)) || Nav.lava(b.world.getBlockId(px - 1, py, pz)) || Nav.lava(b.world.getBlockId(px, py, pz + 1)) || Nav.lava(b.world.getBlockId(px, py, pz - 1))) continue;
            if (d < bd) { bd = d; best = new int[]{px, py, pz}; }
        }
        return best;
    }

    // ------------------------------------------------------------------ fighting

    private boolean fight(PlayerEntity owner) {
        if (enemy != null && (enemy.dead || enemy.health <= 0 || b.getDistance(enemy) > 24 || ++enemyTicks > 600)) enemy = null;
        if (enemy != null && enemy instanceof PlayerEntity && (!"all".equals(BotConfig.pvpMode) || BotConfig.invulnerable)) enemy = null;
        if (enemy != null && enemy instanceof BotEntity && "off".equals(BotConfig.pvpMode)) enemy = null;
        if (enemy == null && b.age % 10 == 0) {
            boolean pvpBots = "bots".equals(BotConfig.pvpMode) || "all".equals(BotConfig.pvpMode);
            boolean pvpPlayers = "all".equals(BotConfig.pvpMode) && !BotConfig.invulnerable;
            double r = mode == Mode.GUARD ? 14 : (pvpBots ? 16 : 7);
            double best = r * r;
            for (Object o : b.world.collectEntitiesByClass(LivingEntity.class, b.boundingBox.expand(r, 5, r))) {
                LivingEntity e = (LivingEntity) o;
                if (e == b || e.dead || e.health <= 0) continue;
                boolean hostile = (e instanceof Monster)
                        || (pvpBots && e instanceof BotEntity)
                        || (pvpPlayers && e instanceof PlayerEntity);
                if (!hostile) continue;
                double d = b.getSquaredDistance(e);
                if (d < best && (b.see(e) || mode == Mode.GUARD || d < 4 * 4)) { best = d; enemy = e; enemyTicks = 0; }
            }
            // anything going for the owner (when not in FFA PvP against the player)
            if (enemy == null && owner != null && !pvpPlayers && b.getDistance(owner) < 16)
                for (Object o : b.world.collectEntitiesByClass(LivingEntity.class, owner.boundingBox.expand(6, 3, 6)))
                    if (o instanceof Monster && !((LivingEntity) o).dead) { enemy = (LivingEntity) o; enemyTicks = 0; break; }
        }
        if (enemy == null) return false;
        if (b.health <= 5 && !hasFood()) { // tactical retreat when critically low
            double ax = b.x - (enemy.x - b.x), az = b.z - (enemy.z - b.z);
            b.walkTo(ax, b.y, az, 1);
            return true;
        }
        equipWeapon();
        double d = b.getDistance(enemy);
        boolean isCreeper = enemy instanceof net.minecraft.entity.mob.CreeperEntity;
        boolean isSkeleton = enemy instanceof net.minecraft.entity.mob.SkeletonEntity;
        if (isCreeper && d < 3.6 && attackCooldown > 4) {
            // Creeper kiting: backpedal after a swing so it cancels fuse instead of blowing up in our face
            double dx = b.x - enemy.x, dz = b.z - enemy.z;
            double len = Math.max(0.1, Math.hypot(dx, dz));
            b.walkTo(b.x + dx / len * 4.5, b.y, b.z + dz / len * 4.5, 0.8);
            b.face(enemy.x, enemy.y + Names.eye(enemy), enemy.z);
            return true;
        }
        if (isSkeleton && d > 2.8 && d < 12.0) {
            // Skeleton strafing: angle sideways while closing in so arrows miss
            double dx = enemy.x - b.x, dz = enemy.z - b.z;
            double len = Math.max(0.1, Math.hypot(dx, dz));
            double side = ((b.age / 20) % 2 == 0) ? 1.0 : -1.0;
            double gx = enemy.x + (-dz / len) * side * 2.2, gz = enemy.z + (dx / len) * side * 2.2;
            b.walkTo(gx, enemy.y, gz, 1.4);
        } else if (d > 2.3) {
            if (b.walkTo(enemy.x, enemy.y, enemy.z, 1.8)) b.walkTo(enemy.x, enemy.y, enemy.z, 0.5);
        } else b.stopMoving();
        b.face(enemy.x, enemy.y + Names.eye(enemy), enemy.z);
        if (d < 3.0 && attackCooldown == 0) {
            ItemStack w = held();
            int dmg = w != null ? w.getAttackDamage(enemy) : 1;
            b.swing();
            if (enemy.damage(b, dmg) && w != null) { w.damage(toolKind(w) == 3 ? 1 : 2, b); tidyBroken(); }
            attackCooldown = 12;
        }
        return true;
    }

    void attackedBy(LivingEntity e) {
        if (e instanceof PlayerEntity) {
            if ("all".equals(BotConfig.pvpMode) && !BotConfig.invulnerable) {
                enemy = e; enemyTicks = 0;
                remember("Fought " + ((PlayerEntity) e).name + " in PvP");
                return;
            }
            if (!((PlayerEntity) e).name.equals(b.owner)) say("Hey! Cut it out.");
            return;
        }
        if (e instanceof BotEntity) {
            if (!"off".equals(BotConfig.pvpMode)) {
                enemy = e; enemyTicks = 0;
                remember("Fought " + ((BotEntity) e).botName() + " in PvP");
            }
            return;
        }
        enemy = e; enemyTicks = 0;
    }

    boolean ownerCanHurt() { return "all".equals(BotConfig.pvpMode); }

    boolean thrownByOwner(ItemEntity e) {
        PlayerEntity o = Bots.player(b.world, b.owner);
        return o != null && e.getDistance(o) < 2.5;
    }

    // ------------------------------------------------------------------ eating

    private boolean hasFood() { for (ItemStack s : b.inv) if (BotEntity.isFood(s)) return true; return false; }

    private void eat() {
        for (int i = 0; i < b.inv.length; i++) {
            ItemStack s = b.inv[i];
            if (!BotEntity.isFood(s)) continue;
            b.heal(((FoodItem) Item.ITEMS[s.itemId]).getHealthRestored());
            if (s.itemId == 282) b.inv[i] = new ItemStack(Item.BOWL); // stew: the bowl stays
            else if (--s.count <= 0) b.inv[i] = null;
            b.world.playSound(b, "random.eat", 0.5F, 1.0F);
            eatCooldown = 60;
            return;
        }
    }

    // ------------------------------------------------------------------ orders

    /** A player told this bot something. Returns true if it was an order it understood. */
    public boolean order(PlayerEntity from, Orders.Order o, String text) {
        replyUntil = b.age + 20 * 30; // what it says next is a reply (30 s: a model-worded answer can take 20)
        orderTick = b.age; // a job it starts now is this order: what it says about it is a reply, however long it takes
        after = Job.NONE; // a new order: nothing left over from its own guide work (that would send its haul home, not to you)
        String who = from != null ? from.name : b.owner;
        switch (o.kind) {
            case AUTO: mode = Mode.AUTO; job = Job.NONE; ack(who, text, "Right, I'll get on with things myself. Call me when you need me."); return true;
            case FOLLOW: mode = Mode.FOLLOW; job = Job.NONE; ack(who, text, "Right behind you."); return true;
            case STAY: mode = Mode.STAY; job = Job.NONE; b.stopMoving(); ack(who, text, "I'll wait here."); return true;
            case COME:
                if (from == null) return false;
                job = Job.COME; jobTicks = 0; tx = MathHelper.floor(from.x); ty = MathHelper.floor(from.y); tz = MathHelper.floor(from.z);
                ack(who, text, "Coming."); return true;
            case GUARD: mode = Mode.GUARD; job = Job.NONE; ack(who, text, "I've got your back."); return true;
            case HOME_SET: setHome(from); return true;
            case HOME_GO:
                if (!b.hasHome) { say("I don't have a home yet. Say \"set up a base here\" where you want it."); return true; }
                mode = Mode.HOME; startJob(Job.GO_HOME); ack(who, text, "Heading home."); return true;
            case GATHER: {
                Want w = Want.of(o.what);
                if (BotEntity.DEBUG) Bots.log("debug order " + o + " -> " + (w == null ? "nothing" : w.label + " items " + w.items + " mine " + w.mine.size() + " blocks, craft " + w.craft + ", smelt " + w.smeltFrom) + "; recipe lookup " + Recipes.find(o.what) + ", recipes " + Recipes.count());
                if (w == null) { say("I don't know how to get " + o.what + "."); return true; }
                want = w; wantCount = Math.min(o.count, 64 * 20); deliverToHome = false;
                stack.clear(); resumeJob = Job.NONE; // a new order: errands left over from the last one are dropped
                startJob(w.food() ? Job.HUNT : Job.GATHER);
                ack(who, text, "On it: " + wantCount + " " + w.label + ".");
                return true;
            }
            case HUNT: want = Want.of("food"); wantCount = o.count; deliverToHome = false; startJob(Job.HUNT); ack(who, text, "Going hunting."); return true;
            case CHORE: {
                Want w = o.what == null ? null : Want.of(o.what);
                if (w == null) { say("Keep you stocked with what?"); return true; }
                if (!b.hasHome) { say("I need a home with a chest first. Say \"set up a base here\"."); return true; }
                chores.removeIf(c -> c.what.equals(w.label));
                chores.add(new Chore(w.label, o.count));
                choreTimer = 20;
                ack(who, text, "I'll keep " + o.count + " " + w.label + " in the chest at home.");
                return true;
            }
            case CHORES_CLEAR: chores.clear(); ack(who, text, "No more chores."); return true;
            case INVENTORY: say(inventoryLine()); return true;
            case GIVE: {
                if (from == null) return false;
                Want w = Want.of(o.what);
                int given = 0;
                if (w != null) for (int id : w.items) given += b.giveTo(from, id, o.count > 0 ? o.count - given : 64 * 36);
                say(given > 0 ? "Here you go." : "I don't have any " + o.what + ".");
                return true;
            }
            case GIVE_ALL:
                if (from == null) return false;
                for (ItemStack s : b.stacks()) b.giveTo(from, s.itemId, s.count);
                b.hold(null); say("That's everything."); return true;
            case DEPOSIT:
                if (!b.hasHome) { say("I don't have a home chest yet."); return true; }
                startJob(Job.DEPOSIT); ack(who, text, "Putting things away."); return true;
            case EXPLORE: {
                double a = rnd.nextDouble() * Math.PI * 2;
                tx = MathHelper.floor(b.x + Math.cos(a) * 64); tz = MathHelper.floor(b.z + Math.sin(a) * 64); ty = b.world.getTopY(tx, tz);
                startJob(Job.EXPLORE); ack(who, text, "I'll have a look around."); return true;
            }
            case STATUS: ack(who, text, statusLine()); return true;
            case NEXT: say(from == null ? "Ask me in the game." : Guide.nextLine(from)); return true;
            case GUIDE_HELP: {
                if (from == null || !BotConfig.progressionGuide) { say("The progression guide is off (/bot guide on)."); return true; }
                Want w = Guide.fetchFor(from);
                if (w == null) { say("That step isn't something I can fetch: " + Guide.nextLine(from)); return true; }
                want = w; wantCount = Guide.need(from); deliverToHome = false;
                startJob(w.food() ? Job.HUNT : Job.GATHER);
                ack(who, text, "On it: getting you " + wantCount + " " + w.label + ".");
                return true;
            }
            case CRAFT_TOOLS: craftTools(true); say(toolsLine()); return true;
            case BUILD: {
                if (from == null) return false;
                Blueprint p = Blueprint.of(o.what, o.count);
                if (p == null) { say("I can build " + Blueprint.names() + "."); return true; }
                int f = MathHelper.floor(from.yaw * 4.0F / 360.0F + 0.5D) & 3;
                int px = MathHelper.floor(from.x), py = MathHelper.floor(from.boundingBox.minY + 0.01), pz = MathHelper.floor(from.z);
                // centred on where they look, starting 2 blocks in front of them
                int[] o0 = Blueprint.place(new int[]{-(p.width / 2), 0, 2, 0}, px, py, pz, f);
                plan = p; planX = o0[0]; planY = o0[1]; planZ = o0[2]; planF = f; planIndex = 0; planShort = 0;
                StringBuilder need = new StringBuilder();
                for (Map.Entry<Integer, Integer> e : p.needs().entrySet()) { if (need.length() > 0) need.append(", "); need.append(e.getValue()).append(' ').append(Bots.name(e.getKey())); }
                startJob(Job.BUILD);
                ack(who, text, "Building a " + p.name + " in front of you. It takes " + need + "; I'll get what I'm missing.");
                return true;
            }
            case FARM:
                if (from == null) return false;
                farmX = MathHelper.floor(from.x); farmY = MathHelper.floor(from.boundingBox.minY + 0.01); farmZ = MathHelper.floor(from.z);
                hasFarm = true; harvested = planted = 0; farmTimer = 600;
                startJob(Job.FARM);
                ack(who, text, "I'll farm the 9 by 9 around here: till it, plant seeds and harvest the wheat when it's ripe.");
                return true;
            case FARM_STOP:
                hasFarm = false;
                if (job == Job.FARM) endJob(null);
                ack(who, text, "I'll leave the farm be.");
                return true;
            case UNSTUCK:
                b.unstickNow();
                ack(who, text, "Working my way out.");
                return true;
            case TOWN_STATUS:
                if (!BotConfig.towns) { say("Bot towns are off. Say \"/bot town on\" first."); return true; }
                say(Town.status(b.world, Bots.bots(b.world)));
                return true;
            case TOWN_START: {
                if (!BotConfig.towns) { say("Bot towns are off. Say \"/bot town on\" first."); return true; }
                if (from == null) return false;
                List<BotEntity> mine = new ArrayList<>();
                for (BotEntity be : Bots.bots(b.world)) if (be.owner.equals(from.name) || BotConfig.anyoneCommands) mine.add(be);
                if (mine.isEmpty()) { say("No bots of yours here."); return true; }
                say(Town.found(from, mine));
                return true;
            }
            case TOWN_STOP:
                for (BotEntity be : Bots.bots(b.world)) if (from == null || be.owner.equals(from.name) || BotConfig.anyoneCommands) { Town.leave(be); be.brain.townLeft = true; }
                ack(who, text, "Okay, we'll stop working on the town (its buildings stay).");
                return true;
            case TOWN_JOB: {
                if (!BotConfig.towns) { say("Bot towns are off. Say \"/bot town on\" first."); return true; }
                if (town == null) { say("I'm not in a town yet. Say \"start a town\" or \"/bot town start\"."); return true; }
                try {
                    Town.Job tj = Town.Job.valueOf(o.what.toUpperCase(Locale.ROOT));
                    town.job = tj;
                    job = Job.NONE; after = Job.NONE; plan = null;
                    ack(who, text, "Got it, I'm the town's " + o.what + " now.");
                } catch (Exception e) {
                    say("Town jobs are builder, farmer, miner, trader or guard.");
                }
                return true;
            }
            default: return false;
        }
    }

    void startJob(Job j) { ordered = b.age == orderTick || ordered && job != Job.NONE; job = j; jobTicks = 0; target = null; digProgress = 0; skip.clear(); looks = 0; if (j == Job.FARM) farmSkip.clear(); }

    private void endJob(String report) { job = Job.NONE; target = null; after = Job.NONE; b.stopMoving(); if (report != null) say(report); ordered = false; }

    private void setHome(PlayerEntity from) {
        b.hasHome = true;
        int hx = MathHelper.floor(b.x), hy = MathHelper.floor(b.boundingBox.minY + 0.01), hz = MathHelper.floor(b.z);
        int[] dry = Town.nearestDryGround(b.world, hx, hy, hz, 8);
        if (dry != null) { b.homeX = dry[0]; b.homeY = dry[1]; b.homeZ = dry[2]; }
        else { b.homeX = hx; b.homeY = hy; b.homeZ = hz; }
        if (mode != Mode.AUTO) mode = Mode.HOME; // a bot on its own keeps house as part of that
        int[] c = findNear(new int[]{54}, b.homeX, b.homeY, b.homeZ, 6, false);
        if (c == null) {
            if (b.count(54) == 0 && b.count(5) < 8 && b.count(17) >= 2) craft(5, 4, new int[]{17, 1});
            if (b.count(54) == 0 && b.count(5) >= 8) craft(54, 1, new int[]{5, 8});
            if (b.count(54) > 0) {
                int[] spot = freeSpotNear(b.homeX, b.homeY, b.homeZ);
                if (spot != null) {
                    b.world.setBlock(spot[0], spot[1], spot[2], 54); Names.placed(b.world, spot[0], spot[1], spot[2], 54);
                    if (b.world.getBlockId(spot[0], spot[1], spot[2]) == 54) { b.take(54, 1); say("Base set. I put a chest here for our things."); return; } // only said once it is really there
                }
            }
            say(b.count(54) > 0 ? "Base set, but there's no flat spot for the chest right here." : "Base set. I'll need a chest here: give me one, or 8 planks and I'll make it.");
            return;
        }
        say("Base set, next to the chest.");
    }

    // ------------------------------------------------------------------ jobs

    private void runJob(PlayerEntity owner) {
        switch (job) {
            case COME:
                if (b.walkTo(tx + 0.5, ty, tz + 0.5, 2.5) || jobTicks > 2400) endJob(null); // 2 minutes: 45 s ran out on 60 blocks over hills
                break;
            case GO_HOME:
                if (b.walkTo(b.homeX + 0.5, b.homeY, b.homeZ + 0.5, 2.5) || jobTicks > 3000) {
                    onArriveHome();
                    endJob(null);
                }
                break;
            case EXPLORE:
                if (b.walkTo(tx + 0.5, ty, tz + 0.5, 3) || jobTicks > 2400) { endJob(seen()); }
                break;
            case RECOVER:
                if (b.walkTo(tx + 0.5, ty, tz + 0.5, 1.5) || jobTicks > 3600) {
                    endJob(jobTicks > 3600 ? "I couldn't get back to my things." : "Got my things back.");
                    if (resumeJob != Job.NONE && want != null) { Job r = resumeJob; resumeJob = Job.NONE; startJob(r); craftTools(false); }
                }
                break;
            case GATHER: gather(owner); break;
            case HUNT: hunt(owner); break;
            case DELIVER: deliver(owner); break;
            case DEPOSIT: deposit(); break;
            case BUILD: build(); break;
            case FARM: farm(); break;
            default: job = Job.NONE;
        }
    }

    private void gather(PlayerEntity owner) {
        int have = b.count(want.items);
        if (have >= wantCount || b.freeSlots() == 0) { done(have); return; }
        // a side errand (wood or cobblestone for a pickaxe) ends as soon as it isn't needed: the pickaxe got made from
        // what it already carries, or what the errand was for is in hand (a bot with 32 cobblestone and 3 sticks kept
        // looking for wood)
        if (!stack.isEmpty() && jobTicks % 20 == 0) {
            craftTools(false);
            Object[] parent = stack.peek();
            boolean met = b.count(((Want) parent[0]).items) >= (Integer) parent[1];
            boolean forTools = ((Want) parent[0]).craft == 0; // a part for something to craft ends when the part is in hand
            if (met || forTools && (want.label.equals("wood") && pickTier() >= 1 || want.label.equals("cobblestone") && pickTier() >= 3)) { done(have); return; }
        }
        // something made at the crafting grid (any recipe, modded too): make it from what it carries, else go and get
        // the first raw thing that's short (logs for planks for a chest), then come back and try again
        if (want.craft != 0) {
            if (jobTicks % 20 != 1) return;
            Recipes.make(b, want.craft, wantCount);
            have = b.count(want.items);
            if (have >= wantCount) { done(have); return; }
            int[] m = Recipes.missing(b, want.craft, wantCount);
            Want part = m == null ? null : Want.forItem(m[0]);
            if (BotEntity.DEBUG) Bots.log("debug craft " + want.label + " (" + want.craft + ") x" + wantCount + ": have " + have + ", short " + (m == null ? "nothing" : m[1] + " " + Bots.name(m[0]) + " (" + m[0] + ")") + ", part " + (part == null ? "-" : part.label + (part.craft != 0 ? " (craft)" : "")) + ", free slots " + b.freeSlots());
            if (part == null || part.craft != 0 || stack.size() > 6) { endJob("I don't know how to get what " + want.label + " takes" + (m == null ? "" : " (" + Bots.name(m[0]) + ")") + "."); return; }
            subGoal(part, m[1]);
            if (part.food()) job = Job.HUNT; // wool, leather, string: from animals
            return;
        }
        if (want.smeltFrom != 0 && b.count(want.smeltFrom) > 0 && smelt()) return;
        // what it broke dropped out of its reach (down a hole, over an edge, 4 blocks off): go and pick it up first
        ItemEntity loot = dropNear(want.items, 8);
        if (loot != null) {
            if (loot != lootFor) { lootFor = loot; lootTicks = 0; }
            if (++lootTicks > 200) lootSkip.add(loot); // 10 s and still not there: it can't be reached
            else { b.walkTo(loot.x, loot.y, loot.z, 0.5); return; }
        }
        if (jobTicks > 20 * 60 * 6 && after != Job.NONE) { Job a = after; after = Job.NONE; startJob(a); return; }
        if (jobTicks > 20 * 60 * 6) { endJob("I only found " + have + " " + want.label + ". " + (have > 0 ? "Bringing them." : "")); if (have > 0) startDeliver(); return; }
        if (target != null && !want.mine.contains(b.world.getBlockId(target[0], target[1], target[2]))) target = null;
        if (target == null && jobTicks % 20 == 1) {
            target = findNear(toArray(want.mine), MathHelper.floor(b.x), MathHelper.floor(b.y), MathHelper.floor(b.z), 28, true);
            // a tree: start at the bottom of the trunk, which it can walk up to (the crown is often out of reach)
            if (target != null && b.world.getBlockId(target[0], target[1], target[2]) == 17)
                while (target[1] > 1 && b.world.getBlockId(target[0], target[1] - 1, target[2]) == 17 && !skip.contains(key(target[0], target[1] - 1, target[2]))) target[1]--;
            if (target == null) { // look further away
                if (jobTicks % 400 == 1) pickLookSpot();
                exploring = true;
            } else exploring = false;
        }
        if (target == null && want.underground && pickTier() > 0) {
            // ores: none in sight from up here, so dig down to where they are (a staircase, then a tunnel)
            if (mineWalk > 0) { if (--mineWalk == 0 || b.walkTo(tx + 0.5, ty, tz + 0.5, 3)) mineWalk = 0; return; }
            if (staircase()) return;
            // no way down from here (its own field, water, a drop all round): walk off a way, then try again
            // (one step now and then toward a far look spot took it up a hill instead)
            int a0 = rnd.nextInt(4);
            for (int k = 0; k < 4; k++) {
                int d = (a0 + k) & 3, x = MathHelper.floor(b.x) + (d == 0 ? 12 : d == 2 ? -12 : 0), z = MathHelper.floor(b.z) + (d == 1 ? 12 : d == 3 ? -12 : 0);
                int y = b.world.getTopY(x, z), top = b.world.getBlockId(x, y - 1, z);
                if (y <= 1 || top >= 8 && top <= 11 || top == 59 || top == 60) continue;
                tx = x; ty = y; tz = z; mineWalk = 160; mineDir = d == 0 ? 3 : d == 1 ? 0 : d == 2 ? 1 : 2;
                return;
            }
        }
        if (target == null && want.underground && pickTier() == 0) {
            craftTools(false);
            if (pickTier() == 0 && b.count(17) + b.count(5) / 4 < 2) { subGoal("wood", 3); return; }
        }
        if (target == null) {
            // none in sight: keep walking out to look (every tick, not just when it looks around)
            if (exploring && b.walkTo(tx + 0.5, ty, tz + 0.5, 3)) jobTicks = jobTicks / 400 * 400; // there: pick a new way at the next look
            return;
        }
        Block blk = Bots.block(b.world.getBlockId(target[0], target[1], target[2]));
        if (blk != null && !blk.material.isHandHarvestable() && !canHarvest(blk)) {
            craftTools(false);
            if (!canHarvest(blk)) {
                if (needsPick(blk) && b.count(4) < 3 && !want.label.equals("cobblestone")) { subGoal("cobblestone", 3 - b.count(4)); return; }
                if (b.count(17) + b.count(5) / 4 < 2 && !want.label.equals("wood")) { subGoal("wood", 3); return; }
                endJob("I need a better pickaxe for " + want.label + ".");
                return;
            }
        }
        mineAt(target);
    }

    private ItemEntity lootFor;
    private int lootTicks;
    private final Set<ItemEntity> lootSkip = Collections.newSetFromMap(new WeakHashMap<>());

    /** The nearest of these items on the ground within r blocks (not one it gave up on), or null. */
    private ItemEntity dropNear(Set<Integer> ids, double r) {
        ItemEntity best = null;
        double bd = r;
        for (Object o : b.world.collectEntitiesByClass(ItemEntity.class, b.boundingBox.expand(r, 4, r))) {
            ItemEntity e = (ItemEntity) o;
            if (e.dead || e.stack == null || !ids.contains(e.stack.itemId) || lootSkip.contains(e)) continue;
            double dd = b.getDistance(e);
            if (dd < bd) { bd = dd; best = e; }
        }
        return best;
    }
    private int looks;

    /**
     * Where to walk to look when nothing's in sight: a spot on dry land (a random way 40 blocks out kept a bot by the
     * sea swimming back and forth for minutes), a little further out each time it comes up empty.
     */
    private void pickLookSpot() {
        int dist = Math.min(40 + 20 * looks++, 120);
        for (int k = 0; k < 16; k++) {
            double a = rnd.nextDouble() * Math.PI * 2;
            int x = MathHelper.floor(b.x + Math.cos(a) * dist), z = MathHelper.floor(b.z + Math.sin(a) * dist);
            int y = b.world.getTopY(x, z);
            tx = x; tz = z; ty = y; // the last try stays if every way is water (an island)
            if (y <= 1) continue; // not loaded yet
            int top = b.world.getBlockId(x, y - 1, z);
            if (top >= 8 && top <= 11) continue; // water or lava
            return;
        }
    }
    private final Deque<Object[]> stack = new ArrayDeque<>();

    /** Get something needed first (cobblestone for a pickaxe), then carry on. */
    private void subGoal(String what, int n) { subGoal(Want.of(what), n); }

    private void subGoal(Want w, int n) {
        Want parent = want;
        stack.push(new Object[]{want, wantCount, deliverToHome});
        want = w; wantCount = Math.max(n, 1);
        target = null; jobTicks = 0;
        say("Need " + want.label + (parent != null && parent.craft != 0 ? " for the " + parent.label : " for tools") + " first.");
    }

    private void done(int have) {
        if (!stack.isEmpty()) {
            Object[] s = stack.pop();
            want = (Want) s[0]; wantCount = (Integer) s[1]; deliverToHome = (Boolean) s[2];
            craftTools(false); target = null; jobTicks = 0;
            return;
        }
        if (after != Job.NONE) { Job a = after; after = Job.NONE; startJob(a); return; }
        startDeliver();
    }

    private boolean teleportTo(PlayerEntity o) {
        // never into water or lava with them (it would drown there, wake up, and be pulled back in)
        int x = MathHelper.floor(o.x), y = MathHelper.floor(o.y - o.standingEyeHeight + 0.1), z = MathHelper.floor(o.z);
        for (int dy = 0; dy <= 1; dy++) { int id = b.world.getBlockId(x, y + dy, z); if (id >= 8 && id <= 11) return false; }
        b.setPositionAndAngles(o.x, o.y - o.standingEyeHeight + 0.1, o.z, b.yaw, 0);
        return true;
    }

    private void startDeliver() { job = Job.DELIVER; jobTicks = 0; }

    private void deliver(PlayerEntity owner) {
        if (deliverToHome || owner == null) { startJob(Job.DEPOSIT); return; }
        // close enough to toss it over, or walked a while: hand it over (thrown if not right next to them)
        if (b.walkTo(owner.x, owner.y, owner.z, 2.5) || (b.getDistance(owner) < 6 && jobTicks > 200) || (jobTicks > 1200 && (owner.onGround || jobTicks > 1800) && teleportTo(owner))) {
            int n = 0;
            for (int id : want.items) n += b.giveTo(owner, id, b.count(id));
            endJob(n > 0 ? "Here's " + n + " " + want.label + "." : null);
        } else if (jobTicks > 2400) { startJob(Job.DEPOSIT); }
    }

    private void hunt(PlayerEntity owner) {
        int have = b.count(want.items);
        if (have >= wantCount && !stack.isEmpty()) { done(have); job = Job.GATHER; return; } // a part for something to make
        if (have >= wantCount || jobTicks > 20 * 60 * 4) { if (have == 0) endJob("Couldn't find any animals for " + want.label + "."); else startDeliver(); return; }
        LivingEntity prey = null;
        double best = 32 * 32;
        for (Object o : b.world.collectEntitiesByClass(LivingEntity.class, b.boundingBox.expand(32, 8, 32))) {
            LivingEntity e = (LivingEntity) o;
            if (e.dead || e.health <= 0 || e instanceof PlayerEntity || e instanceof BotEntity) continue;
            if (!want.prey(kind(e))) continue;
            double d = b.getSquaredDistance(e);
            if (d < best) { best = d; prey = e; }
        }
        if (prey == null) {
            if (jobTicks % 400 == 1) pickLookSpot();
            b.walkTo(tx + 0.5, ty, tz + 0.5, 3);
            return;
        }
        equipWeapon();
        double d = b.getDistance(prey);
        if (d > 2.2) {
            if (b.walkTo(prey.x, prey.y, prey.z, 1.8)) b.walkTo(prey.x, prey.y, prey.z, 0.5);
        } else b.stopMoving();
        b.face(prey.x, prey.y + 0.5, prey.z);
        if (d < 3.0 && attackCooldown == 0) { ItemStack w = held(); b.swing(); prey.damage(b, w != null ? w.getAttackDamage(prey) : 1); attackCooldown = 12; }
    }

    /** What kind of animal (Minecraft's classes carry obfuscated names at runtime, so the vanilla ones are checked by type). */
    static String kind(Entity e) {
        if (e instanceof net.minecraft.entity.passive.PigEntity) return "pig";
        if (e instanceof net.minecraft.entity.passive.SheepEntity) return "sheep";
        if (e instanceof net.minecraft.entity.passive.CowEntity) return "cow";
        if (e instanceof net.minecraft.entity.passive.ChickenEntity) return "chicken";
        if (e instanceof net.minecraft.entity.mob.SpiderEntity) return "spider";
        if (e instanceof net.minecraft.entity.mob.SkeletonEntity) return "skeleton";
        if (e instanceof net.minecraft.entity.mob.CreeperEntity) return "creeper";
        if (e instanceof net.minecraft.entity.mob.SlimeEntity) return "slime";
        if (e instanceof net.minecraft.entity.mob.ZombieEntity) return "zombie";
        return e.getClass().getSimpleName().toLowerCase(Locale.ROOT);
    }

    private void deposit() {
        int[] chest = homeChestWithRoom();
        if (chest == null) chest = homeChest();
        if (chest == null) {
            if (!placeHomeChestNow()) { endJob("There's no chest at home."); return; }
            chest = homeChest();
            if (chest == null) { endJob("There's no chest at home."); return; }
        }
        if (!b.walkTo(chest[0] + 0.5, chest[1], chest[2] + 0.5, 2.5)) { if (jobTicks > 3000) endJob("I can't reach the chest at home."); return; }
        BlockEntity be = b.world.getBlockEntity(chest[0], chest[1], chest[2]);
        if (!(be instanceof Inventory)) { endJob("The chest at home is gone."); return; }
        Inventory c = (Inventory) be;
        Set<ItemStack> keep = keepers();
        int moved = 0;
        boolean leftover = false;
        for (int i = 0; i < b.inv.length; i++) {
            ItemStack s = b.inv[i];
            if (s == null || keep.contains(s)) continue;
            int before = s.count;
            for (int k = 0; k < c.size() && s.count > 0; k++) {
                ItemStack t = c.getStack(k);
                if (t == null) { c.setStack(k, s.copy()); s.count = 0; }
                else if (t.itemId == s.itemId && t.getDamage() == s.getDamage() && t.count < t.getMaxCount()) { int m = Math.min(s.count, t.getMaxCount() - t.count); t.count += m; s.count -= m; }
            }
            moved += before - s.count;
            if (s.count <= 0) b.inv[i] = null;
            else leftover = true;
        }
        c.markDirty();
        if (leftover && Bots.block(54) != null) placeHomeChestNow();
        endJob(moved > 0 ? "Put " + moved + " things in the chest." : null);
    }

    /** Tools, a weapon, hoe, armour, some food, seeds and torches stay in the pockets. */
    private Set<ItemStack> keepers() {
        Set<ItemStack> k = Collections.newSetFromMap(new IdentityHashMap<>());
        ItemStack[] best = new ItemStack[4];
        ItemStack bestHoe = null;
        int food = 0, torches = 0, seeds = 0;
        for (ItemStack s : b.inv) {
            if (s == null) continue;
            int kind = toolKind(s);
            if (kind >= 0 && (best[kind] == null || toolTier(s) > toolTier(best[kind]))) best[kind] = s;
            if (s.itemId >= 290 && s.itemId <= 294 && (bestHoe == null || s.itemId > bestHoe.itemId)) bestHoe = s;
            if (s.itemId >= 298 && s.itemId <= 317) k.add(s); // armour
            if (BotEntity.isFood(s) && food < 8) { k.add(s); food += s.count; }
            if (s.itemId == 50 && torches < 16) { k.add(s); torches += s.count; }
            if (s.itemId == 295 && seeds < 16) { k.add(s); seeds += s.count; }
        }
        for (ItemStack s : best) if (s != null) k.add(s);
        if (bestHoe != null) k.add(bestHoe);
        return k;
    }

    private boolean startChore() {
        if (chores.isEmpty() || !b.hasHome) return false;
        int[] chest = homeChest();
        if (chest == null) return false;
        BlockEntity be = b.world.getBlockEntity(chest[0], chest[1], chest[2]);
        if (!(be instanceof Inventory)) return false;
        Inventory c = (Inventory) be;
        for (Chore ch : chores) {
            Want w = Want.of(ch.what);
            if (w == null) continue;
            int n = 0;
            for (int k = 0; k < c.size(); k++) { ItemStack t = c.getStack(k); if (t != null && w.items.contains(t.itemId)) n += t.count; }
            if (n < ch.count) {
                want = w; wantCount = Math.min(ch.count - n, 64 * 10); deliverToHome = true;
                startJob(w.food() ? Job.HUNT : Job.GATHER);
                say("The chest is low on " + w.label + " (" + n + "/" + ch.count + "). Getting more.");
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ mining

    private void mineAt(int[] t) {
        double cx = t[0] + 0.5, cy = t[1] + 0.5, cz = t[2] + 0.5;
        double ex = b.x, ey = b.y + Names.eye(b), ez = b.z;
        double d2 = (cx - ex) * (cx - ex) + (cy - ey) * (cy - ey) + (cz - ez) * (cz - ez);
        if (BotEntity.DEBUG && b.age % 40 == 0) Bots.log("debug mine " + t[0] + " " + t[1] + " " + t[2] + " id " + b.world.getBlockId(t[0], t[1], t[2]) + " dist " + Math.round(Math.sqrt(d2) * 10) / 10.0 + " progress " + digProgress + " stand " + java.util.Arrays.toString(standNear(t)));
        long k = key(t[0], t[1], t[2]);
        if (k != reachKey) { reachKey = k; reachTicks = 0; }
        if (d2 > 4.6 * 4.6) {
            // out of reach for 10 s (a log high in the crown with leaves all around): another one will do
            boolean ore = want != null && want.underground;
            if (++reachTicks > (ore ? 900 : 200)) {
                // a tree: the whole crown is likely just as unreachable, so leave the blocks around it too
                if (!ore) for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) for (int dy = -8; dy <= 8; dy++) skip.add(key(t[0] + dx, t[1] + dy, t[2] + dz));
                skip.add(k);
                target = null; reachTicks = 0; b.stopMoving(); return;
            }
            int[] stand = standNear(t);
            if (stand == null && ore && tunnelToward(t)) return; // inside the rock: dig over to it
            if (stand != null) b.walkTo(stand[0] + 0.5, stand[1], stand[2] + 0.5, 0.8);
            else b.walkTo(cx, t[1], cz, 2.5);
            return;
        }
        b.stopMoving();
        b.face(cx, cy, cz);
        if (dig(t[0], t[1], t[2])) {
            // still there after breaking it (another mod's block that won't come out this way): leave it
            if (b.world.getBlockId(t[0], t[1], t[2]) != 0) skip.add(key(t[0], t[1], t[2]));
            target = null;
        }
    }

    /** How long breaking this block would take with the best tool carried (ticks), negative if it may not be broken. */
    double digTicks(int x, int y, int z, int id) {
        if (!mayBreak(x, y, z, id)) return -1;
        Block blk = Bots.block(id);
        if (blk == null || blk.getHardness() < 0) return -1;
        float hard = blk.getHardness();
        if (hard == 0) return 1;
        float best = 1; boolean ok = blk.material.isHandHarvestable();
        for (ItemStack s : b.inv) if (s != null) { best = Math.max(best, s.getMiningSpeedMultiplier(blk)); if (s.isSuitableFor(blk)) ok = true; }
        return ok ? hard * 30 / best : hard * 100;
    }

    /** One tick of breaking a block; true when it's broken (its drops go on the ground to be picked up). */
    boolean dig(int x, int y, int z) {
        int id = b.world.getBlockId(x, y, z);
        if (id == 0) { digProgress = 0; return true; }
        Block blk = Bots.block(id);
        if (blk == null || blk.getHardness() < 0 || !mayBreak(x, y, z, id)) { digProgress = 0; return true; }
        equipFor(blk);
        ItemStack h = held();
        float speed = h != null ? h.getMiningSpeedMultiplier(blk) : 1;
        if (b.isSubmergedInWater()) speed /= 5;
        boolean ok = blk.material.isHandHarvestable() || (h != null && h.isSuitableFor(blk));
        float hard = blk.getHardness();
        digProgress += hard == 0 ? 1 : ok ? speed / hard / 30F : 1F / hard / 100F;
        if (b.age % 5 == 0) b.swing();
        if (b.age % 4 == 0) Names.digging(b.world, x, y, z, id); // the tap a player's digging makes
        if (digProgress < 1) return false;
        digProgress = 0;
        int meta = b.world.getBlockMeta(x, y, z);
        Names.breakEffect(b.world, x, y, z, id, meta);
        if (b.world.setBlock(x, y, z, 0)) {
            if (ok) blk.dropStacks(b.world, x, y, z, meta);
            blk.onBreak(b.world, x, y, z);
            if (h != null && toolKind(h) >= 0) { h.damage(1, b); tidyBroken(); }
            if (isTimberLog(id)) fellTree(x, y, z, id);
        }
        return true;
    }

    // ------------------------------------------------------------------ verified bot timber

    private static boolean eeTimberChecked;
    private static Class<?> eeTimberClass;

    private static Class<?> eeTimber() {
        if (!eeTimberChecked) {
            eeTimberChecked = true;
            try { eeTimberClass = Class.forName("com.mrmcclean.eebalance.Timber"); } catch (Throwable ignored) {}
        }
        return eeTimberClass;
    }

    private boolean isTimberLog(int id) {
        if (id == 17) return true;
        if (id == 5 || id <= 0) return false;
        Class<?> tc = eeTimber();
        if (tc != null) {
            try { return (Boolean) tc.getMethod("isLog", int.class).invoke(null, id); } catch (Throwable ignored) {}
        }
        String k = Bots.key(id);
        return (k.contains("log") || k.contains("rubber_wood") || k.contains("trunk")) && !k.contains("plank");
    }

    private boolean isTimberLeaves(int id) {
        if (id == 18) return true;
        Block blk = Bots.block(id);
        if (blk != null && blk.material == net.minecraft.block.material.Material.LEAVES) return true;
        return Bots.key(id).contains("leaves");
    }

    private boolean isTreeSoil(int id) {
        if (id == 2 || id == 3 || id == 12 || id == 13 || id == 60) return true;
        String k = Bots.key(id);
        return k.contains("dirt") || k.contains("grass") || k.contains("soil") || k.contains("moss");
    }

    private boolean timberAllowed(int id, Block blk) {
        if (!BotConfig.timber) return false;
        Class<?> tc = eeTimber();
        if (tc != null) {
            try {
                if (!tc.getField("enabled").getBoolean(null)) return false;
                boolean isVanilla = id == 17;
                if (isVanilla && !tc.getField("vanilla").getBoolean(null)) return false;
                if (!isVanilla && !tc.getField("modded").getBoolean(null)) return false;
                if (tc.getField("needsAxe").getBoolean(null) && !hasAxe(blk)) return false;
            } catch (Throwable ignored) {}
        }
        return true;
    }

    private boolean timberNeedsAxe() {
        Class<?> tc = eeTimber();
        if (tc != null) {
            try { return tc.getField("needsAxe").getBoolean(null); } catch (Throwable ignored) {}
        }
        return false;
    }

    private boolean hasAxe(Block blk) {
        ItemStack h = held();
        return h != null && (toolKind(h) == 1 || blk != null && h.getMiningSpeedMultiplier(blk) > 1.5F);
    }

    /**
     * Fells the rest of a verified natural tree after its bottom log was chopped. Verifies natural soil under
     * the trunk base, zero adjacent built blocks, a real leaf canopy on top, and reasonable tree size so
     * cabins, town houses, bridges, and log walls are never touched.
     */
    private void fellTree(int x, int y, int z, int id) {
        Block blk = Bots.block(id);
        if (blk == null || !timberAllowed(id, blk)) return;
        // 1. Trunk base must rest on natural soil (not cobblestone, planks, or built foundations)
        int baseY = y;
        for (int i = 0; i < 4 && baseY > 2 && b.world.getBlockId(x, baseY - 1, z) == id; i++) baseY--;
        if (!isTreeSoil(b.world.getBlockId(x, baseY - 1, z))) return;

        // 2. BFS connected logs of the same kind upward, checking bounds, protection, built neighbours, and leaves
        List<int[]> logs = new ArrayList<>();
        Set<Long> seen = new HashSet<>();
        ArrayDeque<int[]> q = new ArrayDeque<>();
        q.add(new int[]{x, y, z});
        seen.add(key(x, y, z));
        int leaves = 0, maxLogY = y, maxLeafY = Integer.MIN_VALUE;
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        while (!q.isEmpty()) {
            int[] c = q.poll();
            for (int[] d : dirs) {
                int nid = b.world.getBlockId(c[0] + d[0], c[1] + d[1], c[2] + d[2]);
                if (nid != 0 && nid != id && (BUILT.contains(nid) || b.world.getBlockEntity(c[0] + d[0], c[1] + d[1], c[2] + d[2]) != null)) return;
            }
            for (int dx = -1; dx <= 1; dx++)
                for (int dy = 0; dy <= 1; dy++)
                    for (int dz = -1; dz <= 1; dz++) {
                        int nx = c[0] + dx, ny = c[1] + dy, nz = c[2] + dz;
                        if (ny < y || ny > y + 32 || ny > 126 || Math.abs(nx - x) > 8 || Math.abs(nz - z) > 8) continue;
                        if (!seen.add(key(nx, ny, nz))) continue;
                        int nid = b.world.getBlockId(nx, ny, nz);
                        if (nid == id) {
                            if (logs.size() >= 128 || !mayBreak(nx, ny, nz, nid)) return;
                            logs.add(new int[]{nx, ny, nz});
                            q.add(new int[]{nx, ny, nz});
                            if (ny > maxLogY) maxLogY = ny;
                        } else if (isTimberLeaves(nid)) {
                            leaves++;
                            if (ny > maxLeafY) maxLeafY = ny;
                        }
                    }
        }
        // 3. Require a real leaf canopy (>= 6 leaves and at least one at or above the top log)
        if (logs.isEmpty() || leaves < 6 || maxLeafY < maxLogY) return;

        boolean needAxe = timberNeedsAxe();
        int done = 0;
        for (int[] l : logs) {
            if (needAxe && !hasAxe(blk)) break;
            if (b.world.getBlockId(l[0], l[1], l[2]) != id || !mayBreak(l[0], l[1], l[2], id)) continue;
            int m = b.world.getBlockMeta(l[0], l[1], l[2]);
            if (done < 10) Names.breakEffect(b.world, l[0], l[1], l[2], id, m);
            if (b.world.setBlock(l[0], l[1], l[2], 0)) {
                blk.dropStacks(b.world, l[0], l[1], l[2], m);
                blk.onBreak(b.world, l[0], l[1], l[2]);
                ItemStack h = held();
                if (h != null && toolKind(h) >= 0) { h.damage(1, b); tidyBroken(); }
                done++;
            }
        }
        // 4. Drop orphaned leaves around the felled trunk (keep any leaves supported by a neighbouring tree)
        Set<Long> checked = new HashSet<>();
        for (int[] l : logs)
            for (int dx = -4; dx <= 4; dx++) for (int dy = -2; dy <= 4; dy++) for (int dz = -4; dz <= 4; dz++) {
                int lx = l[0] + dx, ly = l[1] + dy, lz = l[2] + dz;
                if (ly < 1 || ly > 126 || !checked.add(key(lx, ly, lz))) continue;
                int lid = b.world.getBlockId(lx, ly, lz);
                if (!isTimberLeaves(lid) || logNear(lx, ly, lz)) continue;
                int lm = b.world.getBlockMeta(lx, ly, lz);
                b.world.setBlock(lx, ly, lz, 0);
                Block lb = Bots.block(lid);
                if (lb != null) lb.dropStacks(b.world, lx, ly, lz, lm);
            }
    }

    private boolean logNear(int x, int y, int z) {
        for (int dx = -4; dx <= 4; dx++) for (int dy = -4; dy <= 4; dy++) for (int dz = -4; dz <= 4; dz++) {
            int nid = b.world.getBlockId(x + dx, y + dy, z + dz);
            if (nid != 0 && isTimberLog(nid)) return true;
        }
        return false;
    }

    private static final Set<Integer> BUILT = new HashSet<>(Arrays.asList(4, 5, 20, 22, 23, 24, 25, 26, 27, 28, 29, 33, 34, 35, 41, 42, 43, 44, 45, 47, 50, 53, 54, 55, 57, 58, 61, 62, 63, 64, 65, 66, 67, 68, 69, 70, 71, 72, 75, 76, 77, 85, 89, 91, 92, 93, 94, 96));

    /** Natural blocks only (unless allowGrief), and never one holding a block entity (chests, machines). Cobblestone is fine underground. */
    boolean mayBreak(int x, int y, int z, int id) {
        if (b.world.getBlockEntity(x, y, z) != null) return false;
        if (Town.protects(x, y, z, id)) return false; // a bot town's own blocks (optional feature)
        if (protectsBotBase(x, y, z, id)) return false; // another independent bot's base buildings/chest/farm
        if (BotConfig.allowGrief) return true;
        if (id == 4 && (y < b.world.getTopY(x, z) - 3 || want != null && want.mine.contains(4) && !nearBuilt(x, y, z))) return true;
        return id > 0 && !BUILT.contains(id) && (id <= 96 || Bots.block(id) == null || natural(id));
    }

    /** Keeps independent bots from breaking structures, chests, torches or farms around any bot's base. */
    private boolean protectsBotBase(int x, int y, int z, int id) {
        if (id != 4 && id != 5 && id != 17 && id != 50 && id != 54 && id != 58 && id != 60 && id != 61 && id != 64 && id != 26) return false;
        for (BotEntity o : Bots.bots(b.world)) {
            if (!o.hasHome) continue;
            if (Math.abs(x - o.homeX) <= 22 && Math.abs(z - o.homeZ) <= 22 && Math.abs(y - o.homeY) <= 12) return true;
        }
        return false;
    }

    /** Modded blocks: ores and stone-like blocks are natural, anything else counts as built. */
    private boolean natural(int id) {
        String k = Bots.key(id);
        return k.contains("ore") || k.contains("stone") || k.contains("dirt") || k.contains("log") || k.contains("leaves") || k.contains("rock") || k.contains("rubber") || k.contains("sand") || k.contains("grass");
    }

    private boolean nearBuilt(int x, int y, int z) {
        for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++) for (int dz = -1; dz <= 1; dz++) {
            int id = b.world.getBlockId(x + dx, y + dy, z + dz);
            if (id == 5 || id == 20 || id == 35 || id == 45 || id == 54 || id == 58 || id == 61 || id == 50) return true;
        }
        return false;
    }

    /** Stuck on the way somewhere: break through (feet, head, and step down toward a lower target), or pillar up. */
    private int stuckCount;
    private final Set<Long> skip = new HashSet<>();
    private long reachKey; private int reachTicks; private boolean exploring;
    void progress() { stuckCount = 0; }

    void stuck(double gx, double gy, double gz) {
        int x = MathHelper.floor(b.x), y = MathHelper.floor(b.boundingBox.minY), z = MathHelper.floor(b.z);
        if (++stuckCount >= 3) { // the third time here without getting anywhere: give up on this way
            stuckCount = 0;
            PlayerEntity o = Bots.player(b.world, b.owner);
            if ((job == Job.NONE && mode == Mode.FOLLOW || job == Job.DELIVER) && o != null && o.onGround && teleportTo(o)) return;
            if (target != null) { skip.add(key(target[0], target[1], target[2])); target = null; return; }
            if (job == Job.RECOVER || job == Job.COME) {
                boolean rec = job == Job.RECOVER;
                endJob(rec ? "I can't reach my things from here." : null);
                // the errand it was on still stands: carry on with it (a knock-out mid-way dropped the order)
                if (rec && resumeJob != Job.NONE && want != null) { Job r = resumeJob; resumeJob = Job.NONE; startJob(r); craftTools(false); say("Back to the " + want.label + "."); }
                return;
            }
        }
        double dx = gx - b.x, dz = gz - b.z;
        int sx = Math.abs(dx) > Math.abs(dz) ? (dx > 0 ? 1 : -1) : 0, sz = sx == 0 ? (dz > 0 ? 1 : -1) : 0;
        openNearbyDoor();
        // boxed in on all 4 sides in a 1x1 pit: pillar straight up if we have blocks and headroom
        if (!Nav.water(b.world.getBlockId(x, y, z)) && solid(x + 1, y, z) && solid(x - 1, y, z) && solid(x, y, z + 1) && solid(x, y, z - 1)) {
            if (pillar(x, y, z)) return;
        }
        int[][] cand = gy < y - 1 ? new int[][]{{x + sx, y + 1, z + sz}, {x + sx, y, z + sz}, {x + sx, y - 1, z + sz}} : new int[][]{{x + sx, y + 1, z + sz}, {x + sx, y, z + sz}};
        if (gy > y + 2 && Math.abs(dx) < 2 && Math.abs(dz) < 2) { pillar(x, y, z); return; }
        if ((gy > y || b.world.getBlockId(x, y + 2, z) == 18) && Bots.block(b.world.getBlockId(x, y + 2, z)) != null && Bots.block(b.world.getBlockId(x, y + 2, z)).material.blocksMovement() && !liquidNext(x, y + 2, z))
            for (int i = 0; i < 400 && !dig(x, y + 2, z); i++) { } // a step up with no room over its head to jump, or low leaves overhead
        if (BotEntity.DEBUG) Bots.log("debug stuck " + b.botName() + " at " + x + " " + y + " " + z + " toward " + (int) Math.floor(gx) + " " + (int) Math.floor(gy) + " " + (int) Math.floor(gz) + ": blocks ahead " + b.world.getBlockId(x + sx, y - 1, z + sz) + " " + b.world.getBlockId(x + sx, y, z + sz) + " " + b.world.getBlockId(x + sx, y + 1, z + sz) + " " + b.world.getBlockId(x + sx, y + 2, z + sz) + ", over its head " + b.world.getBlockId(x, y + 2, z));
        if (gy < y - 1 && Math.abs(dx) < 0.8 && Math.abs(dz) < 0.8) { // straight below: dig down, never into lava or water
            int below = b.world.getBlockId(x, y - 1, z), under = b.world.getBlockId(x, y - 2, z);
            if (below != 0 && !liquidNext(x, y - 1, z) && !(under >= 8 && under <= 11)) {
                for (int i = 0; i < 400 && !dig(x, y - 1, z); i++) { }
                b.setPosition(x + 0.5, b.y, z + 0.5);
            }
            return;
        }
        for (int[] c : cand) {
            int id = b.world.getBlockId(c[0], c[1], c[2]);
            if (id == 0 || Bots.block(id) == null || !Bots.block(id).material.blocksMovement()) continue;
            if (liquidNext(c[0], c[1], c[2])) continue;
            int above = b.world.getBlockId(c[0], c[1] + 1, c[2]);
            if (above == 12 || above == 13) continue; // sand or gravel would fall in
            for (int i = 0; i < 400 && !dig(c[0], c[1], c[2]); i++) { /* a stuck bot digs at full effort: done over ticks would be nicer, this keeps it simple */ }
        }
    }

    /** Jump and put a block where the feet were; false if it can't (no blocks, no room over its head, or nothing to put one in). */
    boolean pillar(int x, int y, int z) {
        int block = b.count(3) > 0 ? 3 : b.count(4) > 0 ? 4 : 0;
        int at = b.world.getBlockId(x, y, z);
        if (block == 0 || b.world.getBlockId(x, y + 2, z) != 0) return false;
        if (at != 0 && (Nav.water(at) || Bots.block(at) == null || Bots.block(at).material.blocksMovement())) return false; // nothing to put a block in: no hop (it bounced up and down)
        b.setPosition(b.x, b.y + 1.1, b.z);
        b.world.setBlock(x, y, z, block); Names.placed(b.world, x, y, z, block); b.take(block, 1);
        return true;
    }

    private boolean liquidNext(int x, int y, int z) {
        int[][] n = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] d : n) { int id = b.world.getBlockId(x + d[0], y + d[1], z + d[2]); if (id >= 8 && id <= 11) return true; }
        return false;
    }

    /** An air spot with a floor next to the block (or the block's top), where the bot can stand and reach it. */
    private int[] standNear(int[] t) {
        int[][] d = {{1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}, {1, -1, 0}, {-1, -1, 0}, {0, -1, 1}, {0, -1, -1}, {0, 1, 0}};
        for (int[] o : d) {
            int x = t[0] + o[0], y = t[1] + o[1], z = t[2] + o[2];
            if (air(x, y, z) && air(x, y + 1, z) && solid(x, y - 1, z)) return new int[]{x, y, z};
        }
        return null;
    }

    boolean air(int x, int y, int z) { int id = b.world.getBlockId(x, y, z); return id == 0 || Bots.block(id) == null || !Bots.block(id).material.blocksMovement(); }
    boolean solid(int x, int y, int z) { int id = b.world.getBlockId(x, y, z); return id != 0 && Bots.block(id) != null && Bots.block(id).material.blocksMovement(); }

    /** The nearest block of these kinds; exposed ones (air beside them) count as much closer. */
    int[] findNear(int[] ids, int cx, int cy, int cz, int r, boolean preferExposed) {
        boolean[] want = new boolean[Math.max(256, Block.BLOCKS.length)];
        for (int i : ids) if (i > 0 && i < want.length) want[i] = true;
        int[] best = null;
        double bestD = Double.MAX_VALUE;
        for (int dy = -r / 2; dy <= r / 2; dy++) {
            int y = cy + dy;
            if (y < 1 || y > 126) continue;
            for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                int x = cx + dx, z = cz + dz;
                int id = b.world.getBlockId(x, y, z);
                if (id <= 0 || id >= want.length || !want[id]) continue;
                double d = dx * dx + dy * dy * 2.0 + dz * dz;
                if (preferExposed && !(air(x + 1, y, z) || air(x - 1, y, z) || air(x, y + 1, z) || air(x, y, z + 1) || air(x, y, z - 1))) d = d * 2 + 100;
                if (preferExposed && liquidNext(x, y, z)) continue;
                if (preferExposed && !mayBreak(x, y, z, id)) continue;
                if (!skip.isEmpty() && skip.contains(key(x, y, z))) continue;
                if (d < bestD) { bestD = d; best = new int[]{x, y, z}; }
            }
        }
        return best;
    }

    int[] homeChest() { return b.hasHome ? findNear(new int[]{54}, b.homeX, b.homeY, b.homeZ, 8, false) : null; }

    /** Finds a chest near home that still has free space, or null. */
    private int[] homeChestWithRoom() {
        if (!b.hasHome) return null;
        for (int r = 1; r <= 8; r++)
            for (int dy = -3; dy <= 3; dy++)
                for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int px = b.homeX + dx, py = b.homeY + dy, pz = b.homeZ + dz;
                    if (py < 1 || py > 125 || b.world.getBlockId(px, py, pz) != 54) continue;
                    BlockEntity be = b.world.getBlockEntity(px, py, pz);
                    if (!(be instanceof Inventory)) continue;
                    Inventory c = (Inventory) be;
                    for (int k = 0; k < c.size(); k++) if (c.getStack(k) == null) return new int[]{px, py, pz};
                }
        return null;
    }

    int freeSlots() { int n = 0; for (ItemStack s : b.inv) if (s == null) n++; return n; }

    void bakeBread() {
        if (!Guide.exists(297)) return;
        while (b.count(296) >= 3) if (!craft(297, 1, new int[]{296, 3})) break;
    }

    /** True if (x, z) is too close to another bot's claimed base or (early on) the player's spawn area. */
    private boolean tooCrowdedHome(int x, int z, PlayerEntity owner) {
        for (BotEntity o : Bots.bots(b.world)) {
            if (o == b || !o.hasHome) continue;
            if (Math.hypot(x - o.homeX, z - o.homeZ) < 28) return true;
        }
        return owner != null && homeSpreadTries < 2 && Math.hypot(x - owner.x, z - owner.z) < 22;
    }

    /** Independent bots spread out in different directions to claim their own dry base instead of stacking at spawn. */
    private void claimIndependentHome(PlayerEntity owner) {
        int hx = MathHelper.floor(b.x), hz = MathHelper.floor(b.z);
        if (homeSpreadTries < 3 && tooCrowdedHome(hx, hz, owner)) {
            double baseAngle = (Math.abs(b.botName().hashCode()) % 360) * Math.PI / 180.0 + homeSpreadTries * 1.9;
            homeSpreadTries++;
            for (int k = 0; k < 8; k++) {
                double a = baseAngle + k * (Math.PI / 4.0);
                int dist = 36 + (Math.abs(b.botName().hashCode()) % 18);
                int gx = hx + (int) Math.round(Math.cos(a) * dist);
                int gz = hz + (int) Math.round(Math.sin(a) * dist);
                int gy = Town.groundY(b.world, gx, gz);
                if (gy <= 2 || !Town.solidGround(b.world, gx, gy - 1, gz)) continue;
                if (tooCrowdedHome(gx, gz, owner)) continue;
                tx = gx; ty = gy; tz = gz;
                startJob(Job.EXPLORE);
                say("Heading out to find a spot for my own base.");
                return;
            }
        }
        setHome(null);
    }

    /** Places a chest near home right now if the bot already carries a chest, planks or logs. */
    boolean placeHomeChestNow() {
        if (!b.hasHome || Bots.block(54) == null) return false;
        if (b.count(54) == 0 && b.count(5) < 8 && b.count(17) >= 2) craft(5, 4, new int[]{17, 1});
        if (b.count(54) == 0 && b.count(5) < 8 && b.count(17) >= 1) craft(5, 4, new int[]{17, 1});
        if (b.count(54) == 0 && b.count(5) >= 8) craft(54, 1, new int[]{5, 8});
        if (b.count(54) <= 0) return false;
        int[] spot = freeSpotNear(b.homeX, b.homeY, b.homeZ);
        if (spot == null) return false;
        b.world.setBlock(spot[0], spot[1], spot[2], 54); Names.placed(b.world, spot[0], spot[1], spot[2], 54);
        if (b.world.getBlockId(spot[0], spot[1], spot[2]) == 54) { b.take(54, 1); return true; }
        return false;
    }

    /** Ensures an independent bot has a storage chest at home (gathers wood first if needed). */
    boolean ensureHomeChest() {
        if (!b.hasHome || Bots.block(54) == null || homeChest() != null) return false;
        if (b.getDistance(b.homeX + 0.5, b.homeY, b.homeZ + 0.5) <= 6 && placeHomeChestNow()) return true;
        if (b.count(54) > 0 || b.count(5) >= 8 || b.count(17) >= 2) {
            startJob(Job.GO_HOME);
            return true;
        }
        Want w = Want.of("wood");
        if (w == null) return false;
        want = w; wantCount = b.count(w.items) + 4; deliverToHome = false; after = Job.GO_HOME;
        startJob(Job.GATHER);
        return true;
    }

    /** Places a crafted utility or modded machine block onto dry ground at the bot's base. */
    boolean placeAtBase(int id) {
        if (!b.hasHome || id <= 0 || id >= 256 || b.count(id) <= 0 || Bots.block(id) == null) return false;
        if (id <= 4 || id == 12 || id == 13 || id == 17 || id == 18 || natural(id)) return false;
        int[] spot = freeSpotNear(b.homeX, b.homeY, b.homeZ);
        if (spot == null) return false;
        b.world.setBlock(spot[0], spot[1], spot[2], id); Names.placed(b.world, spot[0], spot[1], spot[2], id);
        if (b.world.getBlockId(spot[0], spot[1], spot[2]) == id) { b.take(id, 1); return true; }
        return false;
    }

    /** Runs when an independent bot arrives home: puts down a starter chest, services furnaces/machines, places crafted base blocks, bakes bread. */
    private void onArriveHome() {
        bakeBread();
        craftArmour();
        if (homeChest() == null) placeHomeChestNow();
        String svc = MachineRunner.serviceAtHome(this);
        if (svc != null) remember(svc);
        if (pendingPlaceId > 0) {
            if (placeAtBase(pendingPlaceId)) remember("Placed " + Bots.name(pendingPlaceId) + " at base");
            pendingPlaceId = 0;
        }
        // Also place any functional vanilla/modded block sitting in inventory (table, furnace, machines, iron chests)
        if (mode == Mode.AUTO && (town == null || !BotConfig.towns)) {
            if (b.count(58) > 0 && findNear(new int[]{58}, b.homeX, b.homeY, b.homeZ, 8, false) == null) placeAtBase(58);
            if (b.count(61) > 0 && findNear(new int[]{61}, b.homeX, b.homeY, b.homeZ, 8, false) == null) placeAtBase(61);
            for (ItemStack s : b.inv) {
                if (s == null || s.itemId <= 96 || s.itemId >= 256) continue;
                if (Bots.block(s.itemId) != null && !natural(s.itemId) && findNear(new int[]{s.itemId}, b.homeX, b.homeY, b.homeZ, 10, false) == null) {
                    if (placeAtBase(s.itemId)) { remember("Placed " + Bots.name(s.itemId) + " at base"); break; }
                }
            }
            if (baseLightCooldown <= 0) { baseLightCooldown = 1200; lightBasePerimeter(); }
        }
    }

    /** Checks if a blueprint footprint at (ox, oy, oz, facing) sits on dry land within maxDiff elevation. */
    private boolean flatFootprint(Blueprint p, int ox, int oy, int oz, int f, int maxDiff) {
        for (int[] pb : p.blocks) {
            if (pb[1] != 0) continue;
            int[] q = Blueprint.place(pb, ox, oy, oz, f);
            int top = Town.groundY(b.world, q[0], q[2]);
            int below = b.world.getBlockId(q[0], top - 1, q[2]);
            if (Math.abs(top - oy) > maxDiff || (below >= 8 && below <= 11)) return false;
            int at = b.world.getBlockId(q[0], oy, q[2]);
            if (!replaceable(at) && !mayBreak(q[0], oy, q[2], at)) return false;
        }
        return true;
    }

    /** Picks a flat, dry, non-overlapping plot around home and starts building a structure for the bot's base. */
    boolean startBaseBuild(Blueprint p, boolean isStarter) {
        if (p == null || !b.hasHome) return false;
        int[][] offsets = isStarter
                ? new int[][]{{2, 2}, {-6, 2}, {2, -6}, {-6, -6}, {6, 0}, {-8, 0}, {0, 6}, {0, -8}}
                : new int[][]{{10, 0}, {-14, 0}, {0, 10}, {0, -14}, {12, 12}, {-14, 12}, {12, -14}, {-14, -14}, {20, 4}, {-22, 4}, {4, 20}, {4, -22}};
        int startIdx = isStarter ? 0 : (routineHouses * 3) % offsets.length;
        for (int pass = 0; pass < 2; pass++) {
            int maxDiff = pass == 0 ? 1 : 3;
            for (int k = 0; k < offsets.length; k++) {
                int[] off = offsets[(startIdx + k) % offsets.length];
                int ox = b.homeX + off[0], oz = b.homeZ + off[1];
                int oy = Town.groundY(b.world, ox, oz);
                if (oy <= 2 || Math.abs(oy - b.homeY) > 6) continue;
                int f = k & 3;
                if (hasFarm && Math.hypot(ox - farmX, oz - farmZ) < 9) continue;
                boolean otherBase = false;
                for (BotEntity o : Bots.bots(b.world))
                    if (o != b && o.hasHome && Math.hypot(ox - o.homeX, oz - o.homeZ) < 16) { otherBase = true; break; }
                if (otherBase) continue;
                if (!flatFootprint(p, ox, oy, oz, f, maxDiff)) continue;
                plan = p; planX = ox; planY = oy; planZ = oz; planF = f; planIndex = 0; planShort = 0;
                routineHouses++;
                startJob(Job.BUILD);
                return true;
            }
        }
        return false;
    }

    /** Finds a grassy dry patch near the bot's home and starts its own 9x9 wheat farm. */
    boolean startPersonalFarm() {
        if (!b.hasHome || hasFarm || Bots.block(59) == null || Bots.block(60) == null) return false;
        int[][] dirs = {{0, 10}, {10, 0}, {0, -10}, {-10, 0}, {8, 8}, {-8, 8}, {8, -8}, {-8, -8}, {0, 14}, {14, 0}};
        int bestSoil = 0;
        int[] best = null;
        for (int[] d : dirs) {
            int fx = b.homeX + d[0], fz = b.homeZ + d[1];
            int fy = Town.groundY(b.world, fx, fz);
            if (fy <= 2 || Math.abs(fy - b.homeY) > 5) continue;
            int soil = 0;
            for (int dx = -4; dx <= 4; dx++) for (int dz = -4; dz <= 4; dz++) {
                int sy = Town.groundY(b.world, fx + dx, fz + dz) - 1;
                int id = b.world.getBlockId(fx + dx, sy, fz + dz);
                if (Math.abs(sy + 1 - fy) <= 2 && (id == 2 || id == 3 || id == 60)) soil++;
            }
            if (soil > bestSoil) { bestSoil = soil; best = new int[]{fx, fy, fz}; }
        }
        if (best == null || bestSoil < 16) return false;
        hasFarm = true; farmX = best[0]; farmY = best[1]; farmZ = best[2];
        farmCursor = 0; farmSkip.clear(); harvested = planted = 0;
        layBasePath(b.homeX, b.homeZ, farmX, farmZ);
        remember("Started personal farm at " + farmX + " " + farmZ);
        startJob(Job.FARM);
        return true;
    }

    /** Auto-crafts iron and diamond armour pieces when the bot has spare ingots/diamonds. */
    void craftArmour() {
        if (Guide.exists(307) && b.count(307) == 0 && b.count(311) == 0 && b.count(265) >= 8) {
            if (craft(307, 1, new int[]{265, 8})) remember("Crafted iron chestplate");
        }
        if (Guide.exists(306) && b.count(306) == 0 && b.count(310) == 0 && b.count(265) >= 5) {
            if (craft(306, 1, new int[]{265, 5})) remember("Crafted iron helmet");
        }
        if (Guide.exists(308) && b.count(308) == 0 && b.count(312) == 0 && b.count(265) >= 7) {
            if (craft(308, 1, new int[]{265, 7})) remember("Crafted iron leggings");
        }
        if (Guide.exists(309) && b.count(309) == 0 && b.count(313) == 0 && b.count(265) >= 4) {
            if (craft(309, 1, new int[]{265, 4})) remember("Crafted iron boots");
        }
        if (Guide.exists(311) && b.count(311) == 0 && b.count(264) >= 8) {
            if (craft(311, 1, new int[]{264, 8})) remember("Crafted diamond chestplate");
        }
    }

    /** Places a torch in underground branch mines when carrying coal+sticks or torches. */
    private void placeMineTorch(int x, int y, int z) {
        if (Bots.block(50) == null) return;
        if (b.count(50) == 0 && b.count(263) >= 1 && b.count(280) >= 1) craft(50, 4, new int[]{263, 1, 280, 1});
        if (b.count(50) <= 0) return;
        if (b.world.getBlockId(x, y, z) == 0 && solid(x, y - 1, z)) {
            b.world.setBlock(x, y, z, 50, 5); Names.placed(b.world, x, y, z, 50);
            b.take(50, 1);
        }
    }

    /** Closes any open wooden door within 2 blocks (used when sheltering indoors at night). */
    private void closeNearbyDoor() {
        int bx = MathHelper.floor(b.x), by = MathHelper.floor(b.boundingBox.minY + 0.01), bz = MathHelper.floor(b.z);
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
            int x = bx + dx, z = bz + dz;
            if (b.world.getBlockId(x, by, z) != 64) continue;
            int m = b.world.getBlockMeta(x, by, z);
            if ((m & 4) != 0) {
                b.world.setBlockMeta(x, by, z, m ^ 4);
                if (b.world.getBlockId(x, by + 1, z) == 64) b.world.setBlockMeta(x, by + 1, z, b.world.getBlockMeta(x, by + 1, z) ^ 4);
            }
        }
    }

    /** Places a stepping stone/dirt block when crossing rivers during exploring or returning home. */
    private void tryRiverBridge() {
        bridgeCooldown = 14;
        int mat = b.count(4) > 2 ? 4 : b.count(3) > 2 ? 3 : 0;
        if (mat == 0) return;
        int x = MathHelper.floor(b.x), y = MathHelper.floor(b.boundingBox.minY), z = MathHelper.floor(b.z);
        if (Nav.water(b.world.getBlockId(x, y, z)) && b.world.getBlockId(x, y + 1, z) == 0) {
            b.world.setBlock(x, y, z, mat); Names.placed(b.world, x, y, z, mat);
            b.take(mat, 1);
            b.setPosition(x + 0.5, y + 1.1, z + 0.5);
        }
    }

    /** Called after a blueprint finishes: records shelter interior, lays connecting path, lights perimeter, places sign. */
    private void onBuildFinished(Blueprint p, int ox, int oy, int oz, int f) {
        remember("Built " + p.name + " at " + ox + " " + oz);
        if (p.width >= 5 && p.depth >= 5) {
            int[] mid = Blueprint.place(new int[]{p.width / 2, 0, p.depth / 2, 0}, ox, oy, oz, f);
            if (!hasShelter) {
                hasShelter = true;
                shelterX = mid[0]; shelterY = mid[1]; shelterZ = mid[2];
                int[] signSpot = Blueprint.place(new int[]{Math.max(0, p.doorX - 1), 0, -1, 0}, ox, oy, oz, f);
                placeBaseSign(signSpot[0], signSpot[1], signSpot[2]);
            }
            if (p.doorX >= 0 && b.hasHome) {
                int[] doorW = Blueprint.place(new int[]{p.doorX, 0, Math.max(0, p.doorZ) - 1, 0}, ox, oy, oz, f);
                layBasePath(b.homeX, b.homeZ, doorW[0], doorW[2]);
            }
        }
        lightBasePerimeter();
    }

    /** Lays a clean cobblestone walking path between two points at the bot's base (uses carried cobblestone). */
    private void layBasePath(int x0, int z0, int x1, int z1) {
        int steps = Math.min(36, Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0)));
        if (steps < 2 || b.count(4) < 4) return;
        for (int i = 1; i < steps && b.count(4) > 0; i++) {
            int x = x0 + (x1 - x0) * i / steps;
            int z = z0 + (z1 - z0) * i / steps;
            int y = Town.groundY(b.world, x, z) - 1;
            if (y < 2 || y > 124) continue;
            int id = b.world.getBlockId(x, y, z);
            if (id == 2 || id == 3 || id == 12) {
                b.world.setBlock(x, y, z, 4); Names.placed(b.world, x, y, z, 4);
                b.take(4, 1);
            }
        }
    }

    /** Places perimeter torches around home to keep hostile mobs away from the bot's base at night. */
    void lightBasePerimeter() {
        if (!b.hasHome || Bots.block(50) == null) return;
        if (b.count(50) < 4) craftTools(false);
        if (b.count(50) <= 0) return;
        int[][] ring = {{6, 0}, {-6, 0}, {0, 6}, {0, -6}, {6, 6}, {-6, 6}, {6, -6}, {-6, -6}, {12, 0}, {-12, 0}, {0, 12}, {0, -12}};
        int placed = 0;
        for (int[] off : ring) {
            if (b.count(50) <= 0 || placed >= 4) break;
            int x = b.homeX + off[0], z = b.homeZ + off[1];
            int y = Town.groundY(b.world, x, z);
            if (y <= 2 || Math.abs(y - b.homeY) > 6) continue;
            if (findNear(new int[]{50}, x, y, z, 5, false) != null) continue;
            if (b.world.getBlockId(x, y, z) == 0 && Town.solidGround(b.world, x, y - 1, z) && !liquidNext(x, y, z)) {
                b.world.setBlock(x, y, z, 50, 5); Names.placed(b.world, x, y, z, 50);
                b.take(50, 1);
                placed++;
            }
        }
    }

    /** Places a standing sign naming the bot's base if sign blocks exist and the spot is free. */
    private void placeBaseSign(int x, int y, int z) {
        if (Bots.block(63) == null) return;
        int gy = Town.groundYNear(b.world, x, y, z);
        if (b.world.getBlockId(x, gy, z) != 0 || !Town.solidGround(b.world, x, gy - 1, z)) return;
        b.world.setBlock(x, gy, z, 63, 0); Names.placed(b.world, x, gy, z, 63);
        BlockEntity be = b.world.getBlockEntity(x, gy, z);
        if (be instanceof net.minecraft.block.entity.SignBlockEntity) {
            net.minecraft.block.entity.SignBlockEntity sb = (net.minecraft.block.entity.SignBlockEntity) be;
            sb.texts[0] = b.botName() + "'s";
            sb.texts[1] = "Base";
            sb.texts[2] = personality().archetype.label;
            sb.markDirty();
        }
    }

    /**
     * Independent bot-to-bot trading & base visits: checks nearby bots for complementary surplus items,
     * swaps them directly when close (or walks over to visit), and logs the trade in both diaries.
     */
    boolean trySocialTrade() {
        tradeCooldown = 2400; // once every 2 minutes
        BotEntity best = null;
        double bestD = 96;
        for (BotEntity o : Bots.bots(b.world)) {
            if (o == b || o.dead) continue;
            double d = b.getDistance(o);
            if (d < bestD) { bestD = d; best = o; }
        }
        if (best == null) return false;
        int myOffer = 0, theirOffer = 0;
        for (int id : personality().preferredOffers()) if (b.count(id) >= 6 && best.count(id) < 4) { myOffer = id; break; }
        for (int id : best.brain.personality().preferredOffers()) if (id != myOffer && best.count(id) >= 6 && b.count(id) < 4) { theirOffer = id; break; }
        if (myOffer == 0 || theirOffer == 0) return false;
        if (bestD <= 10) {
            int amtA = Math.min(4, b.count(myOffer) / 2);
            int amtB = Math.min(4, best.count(theirOffer) / 2);
            if (amtA > 0 && amtB > 0) {
                b.take(myOffer, amtA); best.add(new ItemStack(myOffer, amtA, 0));
                best.take(theirOffer, amtB); b.add(new ItemStack(theirOffer, amtB, 0));
                String line = "Traded " + amtA + " " + Bots.name(myOffer) + " for " + amtB + " " + Bots.name(theirOffer) + " with " + best.botName();
                remember(line);
                best.brain.remember("Traded " + amtB + " " + Bots.name(theirOffer) + " for " + amtA + " " + Bots.name(myOffer) + " with " + b.botName());
                say(line + ".");
                return true;
            }
            return false;
        }
        // Walk over to visit the other bot
        tx = MathHelper.floor(best.x); ty = MathHelper.floor(best.boundingBox.minY + 0.01); tz = MathHelper.floor(best.z);
        startJob(Job.COME);
        remember("Visited " + best.botName() + " to trade");
        return true;
    }

    /** Executes an action chosen by {@link ModelPlanner} (including Ollama-designed custom blueprints). */
    boolean executeLlmPlan(ModelPlanner.Plan p) {
        if (p == null) return false;
        if (p.reason != null && !p.reason.isEmpty()) remember("Plan (" + p.action + "): " + p.reason);
        switch (p.action) {
            case "mine": {
                Want w = Want.of("ores");
                if (w == null) return false;
                want = w; wantCount = b.count(w.items) + 8; deliverToHome = b.hasHome && homeChest() != null; after = Job.GO_HOME;
                startJob(Job.GATHER); return true;
            }
            case "wood": {
                Want w = Want.of("wood");
                if (w == null) return false;
                want = w; wantCount = b.count(w.items) + 16; deliverToHome = b.hasHome && homeChest() != null; after = Job.GO_HOME;
                startJob(Job.GATHER); return true;
            }
            case "farm":
                if (hasFarm) { harvested = planted = 0; startJob(Job.FARM); return true; }
                return startPersonalFarm();
            case "hunt": {
                Want w = Want.of("food");
                if (w == null) return false;
                want = w; wantCount = b.count(w.items) + 4; deliverToHome = false; after = Job.GO_HOME;
                startJob(Job.HUNT); return true;
            }
            case "smelt":
                if (b.hasHome && MachineRunner.hasWork(this)) { startJob(Job.GO_HOME); return true; }
                return false;
            case "trade":
                return "off".equals(BotConfig.pvpMode) && trySocialTrade();
            case "organize":
                if (b.hasHome && homeChest() != null) { startJob(Job.DEPOSIT); return true; }
                return false;
            case "shelter":
                if (b.hasHome) { startJob(Job.GO_HOME); return true; }
                return false;
            case "custombuild":
                if (p.customPlan != null && b.hasHome && routineHouses < 10) {
                    if (startBaseBuild(p.customPlan, false)) {
                        remember("Building custom " + p.customPlan.name);
                        return true;
                    }
                }
                return false;
            case "build": {
                String kind = p.arg.isEmpty() ? personality().nextBuildKind(routineHouses) : p.arg;
                Blueprint bp = Blueprint.of(kind, kind.equals("wall") ? 11 : 0);
                return bp != null && b.hasHome && routineHouses < 10 && startBaseBuild(bp, routineHouses == 0);
            }
            case "explore": {
                double a = rnd.nextDouble() * Math.PI * 2;
                tx = MathHelper.floor(b.x + Math.cos(a) * 64); tz = MathHelper.floor(b.z + Math.sin(a) * 64); ty = b.world.getTopY(tx, tz);
                startJob(Job.EXPLORE); return true;
            }
            default: return false;
        }
    }

    private int[] freeSpotNear(int x, int y, int z) {
        // next to it first, then a step up or down, then two blocks out (it may be standing in a pit it dug)
        for (int r = 1; r <= 5; r++) // out to 5 and 3 up or down: after mining it may stand in its own staircase
            for (int dy : new int[]{0, 1, -1, 2, -2, 3, -3})
                for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int px = x + dx, py = y + dy, pz = z + dz;
                    if (b.world.getBlockId(px, py, pz) != 0 || !Town.solidGround(b.world, px, py - 1, pz) || liquidNext(px, py, pz)) continue;
                    // not where its own body is (it stands across block edges): a block there puts it inside the block
                    if (px + 1 > b.boundingBox.minX && px < b.boundingBox.maxX && pz + 1 > b.boundingBox.minZ && pz < b.boundingBox.maxZ && py + 1 > b.boundingBox.minY && py < b.boundingBox.maxY) continue;
                    return new int[]{px, py, pz};
                }
        if (BotEntity.DEBUG) Bots.log("debug no chest spot near " + x + " " + y + " " + z);
        return null;
    }

    // ------------------------------------------------------------------ tools, crafting, smelting

    ItemStack held() { return b.heldStack; }

    private static int toolKind(ItemStack s) {
        switch (s.itemId) {
            case 270: case 274: case 257: case 285: case 278: return 0; // pickaxes
            case 271: case 275: case 258: case 286: case 279: return 1; // axes
            case 269: case 273: case 256: case 284: case 277: return 2; // shovels
            case 268: case 272: case 267: case 283: case 276: return 3; // swords
            default: return -1;
        }
    }

    private static int toolTier(ItemStack s) {
        switch (s.itemId) {
            case 270: case 271: case 269: case 268: return 1;
            case 285: case 286: case 284: case 283: return 2;
            case 274: case 275: case 273: case 272: return 3;
            case 257: case 258: case 256: case 267: return 4;
            case 278: case 279: case 277: case 276: return 5;
            default: return 0;
        }
    }

    private boolean needsPick(Block blk) { return blk.material == net.minecraft.block.material.Material.STONE || blk.material == net.minecraft.block.material.Material.METAL; }

    private boolean canHarvest(Block blk) {
        for (ItemStack s : b.inv) if (s != null && s.isSuitableFor(blk)) return true;
        return false;
    }

    void equipFor(Block blk) {
        ItemStack best = null;
        float bs = 1;
        for (ItemStack s : b.inv) if (s != null) { float v = s.getMiningSpeedMultiplier(blk); if (v > bs || (v == bs && best != null && s.isSuitableFor(blk) && !best.isSuitableFor(blk))) { bs = v; best = s; } }
        if (best == null) for (ItemStack s : b.inv) if (s != null && s.isSuitableFor(blk)) { best = s; break; }
        setHeld(best);
    }

    void equipWeapon() {
        ItemStack best = null;
        int bd = 1;
        for (ItemStack s : b.inv) if (s != null) { int v = s.getAttackDamage(b); if (v > bd) { bd = v; best = s; } }
        setHeld(best);
    }

    public void equipBest() { equipWeapon(); }

    private void setHeld(ItemStack s) { b.heldStack = s; b.hold(s); }

    private void tidyBroken() {
        for (int i = 0; i < b.inv.length; i++) if (b.inv[i] != null && b.inv[i].count <= 0) { if (b.inv[i] == b.heldStack) setHeld(null); b.inv[i] = null; }
    }

    /** Hand crafting without a table window: the bot just knows the recipes for its own tools. */
    boolean craft(int out, int outCount, int[] needs) {
        for (int i = 0; i < needs.length; i += 2) if (b.count(needs[i]) < needs[i + 1]) return false;
        for (int i = 0; i < needs.length; i += 2) b.take(needs[i], needs[i + 1]);
        b.add(new ItemStack(out, outCount, 0));
        return true;
    }

    /** Planks, sticks, then the best pickaxe, axe and sword it can make (wood, stone, iron, diamond). */
    void craftTools(boolean tell) {
        if (b.count(17) > 0 && b.count(5) < 12) craft(5, 4, new int[]{17, 1});
        if (b.count(17) > 0 && b.count(5) < 12) craft(5, 4, new int[]{17, 1});
        if (b.count(280) < 4 && b.count(5) >= 2) craft(280, 4, new int[]{5, 2});
        int[][] mats = {{264, 278, 279, 276}, {265, 257, 258, 267}, {4, 274, 275, 272}, {5, 270, 271, 268}};
        boolean[] got = new boolean[3];
        for (ItemStack s : b.inv) if (s != null) { int k = toolKind(s); if (k == 0) got[0] = true; if (k == 1) got[1] = true; if (k == 3) got[2] = true; }
        int bestPick = 0;
        for (ItemStack s : b.inv) if (s != null && toolKind(s) == 0) bestPick = Math.max(bestPick, toolTier(s));
        for (int[] m : mats) {
            int tier = m[0] == 264 ? 5 : m[0] == 265 ? 4 : m[0] == 4 ? 3 : 1;
            if (tier > bestPick && b.count(280) >= 2 && craft(m[1], 1, new int[]{m[0], 3, 280, 2})) { bestPick = tier; got[0] = true; }
            if (!got[1] && b.count(280) >= 2 && craft(m[2], 1, new int[]{m[0], 3, 280, 2})) got[1] = true;
            if (!got[2] && b.count(280) >= 1 && craft(m[3], 1, new int[]{m[0], 2, 280, 1})) got[2] = true;
        }
        if (b.count(263) > 0 && b.count(280) > 0 && b.count(50) < 8) craft(50, 4, new int[]{263, 1, 280, 1});
        equipWeapon();
    }

    /** Smelt ore it carries at a furnace within 16 blocks (or one it builds from 8 cobblestone), with its own fuel. */
    private boolean smelt() {
        int[] f = findNear(new int[]{61, 62}, MathHelper.floor(b.x), MathHelper.floor(b.y), MathHelper.floor(b.z), 16, false);
        if (f == null && b.count(4) >= 8) {
            int[] spot = freeSpotNear(MathHelper.floor(b.x), MathHelper.floor(b.boundingBox.minY), MathHelper.floor(b.z));
            if (spot != null) { b.take(4, 8); b.world.setBlock(spot[0], spot[1], spot[2], 61); Names.placed(b.world, spot[0], spot[1], spot[2], 61); f = spot; say("Built a furnace."); }
        }
        if (f == null) return false;
        int fuel = b.count(263) * 8 + b.count(5) * 3 / 2 + b.count(17) * 3 / 2;
        if (fuel <= 0) return false;
        if (!b.walkTo(f[0] + 0.5, f[1], f[2] + 0.5, 2.5)) return true;
        if (jobTicks % 40 != 0) return true; // two seconds an item
        if (b.take(want.smeltFrom, 1) == 1) {
            if (b.count(263) > 0 && rnd.nextInt(8) == 0) b.take(263, 1);
            else if (b.count(263) == 0 && rnd.nextInt(3) < 2) { if (b.take(5, 1) == 0) b.take(17, 1); }
            b.add(new ItemStack(want.smeltTo, 1, 0));
        }
        return true;
    }

    // ------------------------------------------------------------------ fainting

    private Job resumeJob = Job.NONE;

    void fainted(int x, int y, int z, boolean hadThings) {
        enemy = null; target = null;
        // an errand cut short (gathering, hunting) carries on once its things are back
        if (job == Job.GATHER || job == Job.HUNT || job == Job.DELIVER || job == Job.DEPOSIT) resumeJob = job;
        boolean wet = false;
        for (int dy = -1; dy <= 1; dy++) { int id = b.world.getBlockId(x, y + dy, z); if (id >= 8 && id <= 11) wet = true; }
        // nothing to go back for (it carried nothing, or its things went into water): straight back to the errand, as a player would
        Job errand = resumeJob == Job.DELIVER ? Job.GATHER : resumeJob == Job.DEPOSIT ? Job.NONE : resumeJob; // its haul is gone: get it again
        if (wet) { hadThings = false; resumeJob = Job.NONE; job = Job.NONE; if (errand != Job.NONE && want != null) startJob(errand);
            say("Ouch, I got knocked out in the water. My things are gone, I'm not going back in." + (job != Job.NONE ? " Back to the " + want.label + "." : "")); return; }
        if (hadThings) { tx = x; ty = y; tz = z; startJob(Job.RECOVER); say("Ouch, I got knocked out. Going back for my things at " + x + ", " + y + ", " + z + "."); }
        else if (errand != Job.NONE && want != null) { resumeJob = Job.NONE; startJob(errand); say("Ouch, I got knocked out. Back to the " + want.label + "."); }
        else { resumeJob = Job.NONE; job = Job.NONE; say("Ouch, I got knocked out."); }
    }

    // ------------------------------------------------------------------ talking

    public void say(String text) {
        if (text == null || text.isEmpty()) return;
        lastReport = text;
        // botChat: replies (the default: only within 30 s of you speaking to it, or about an order of yours), all, off
        if (BotConfig.botChat.equals("off") || BotConfig.botChat.equals("replies") && b.age > replyUntil && !ordered) { Bots.log("(quiet) <" + b.botName() + "> " + text); return; }
        spoken++;
        Bots.broadcast(b.world, "<" + b.botName() + "> " + text);
    }

    /** Acknowledge an order: the model words it if it's running, else the plain line. */
    private void ack(String who, String asked, String plain) {
        if (!Model.ready()) { say(plain); return; }
        Model.ask(persona(), who + " said to you: \"" + asked + "\". You will do this: " + plain + " Reply in one short, friendly sentence, no quotes. You haven't done it yet: say you will, never that you already have or that you're handing it over now.", this::say, () -> say(plain));
    }

    /** Chat that isn't an order: the model answers (and may turn it into an order), or a plain reply. */
    public void chat(PlayerEntity from, String text) {
        replyUntil = b.age + 20 * 30; // what it says next is a reply (30 s: a model-worded answer can take 20)
        String who = from != null ? from.name : "someone";
        if (!Model.ready()) { say(plainReply(text)); return; }
        Model.ask(persona() + " If the player wants you to do something, start your reply with ORDER: and the request in plain words"
                        + " (like ORDER: bring me 16 coal), then a newline and a short reply. Things you can do: follow, stay, come here, guard,"
                        + " gather or mine any block, hunt for food, set up a base, go home, put things away, keep the chest stocked, give items, explore,"
                        + " start a town, stop the town, town status, be the town builder/farmer/miner/trader/guard, get unstuck.",
                who + " says: \"" + text + "\"\nYou carry: " + inventoryLine() + "\nYou're doing: " + statusLine(),
                a -> {
                    String reply = a;
                    if (a.toUpperCase(Locale.ROOT).startsWith("ORDER:")) {
                        String[] parts = a.split("(?<=\\S)\\s{2,}|\\. ", 2);
                        String req = parts[0].substring(6).trim();
                        Orders.Order o = Orders.parse(req);
                        if (o.kind != Orders.Kind.NONE && (from == null || from.name.equals(b.owner) || BotConfig.anyoneCommands)) { order(from, o, req); return; }
                        reply = parts.length > 1 ? parts[1] : plainReply(text);
                    }
                    say(reply);
                }, () -> say(plainReply(text)));
    }

    private String persona() {
        return "You are " + b.botName() + ", an independent " + personality().archetype.label + " player in Minecraft Beta 1.7.3 (" + personality().archetype.trait + "). Talk like a casual"
                + " player in chat: short, plain, no emoji, no quotes, never mention being an AI or a model. One sentence, under 15 words.";
    }

    private String plainReply(String text) {
        String t = text.toLowerCase(Locale.ROOT);
        if (t.contains("diary") || t.contains("memory") || t.contains("remember") || t.contains("what did you find")) return diaryLine();
        if (t.contains("who are you") || t.contains("personality") || t.contains("archetype")) return "I'm " + b.botName() + ", a " + personality().archetype.label + " (" + personality().archetype.trait + ").";
        if (t.contains("hi") || t.contains("hello") || t.contains("hey")) return "Hey!";
        if (t.contains("thank")) return "Anytime.";
        if (t.contains("?")) return "Not sure. Say \"/bot help\" for what I can do.";
        return "Okay.";
    }

    public String statusLine() {
        String s;
        switch (job) {
            case GATHER: s = "getting " + wantCount + " " + want.label + " (" + b.count(want.items) + " so far)"; break;
            case HUNT: s = "hunting for " + want.label; break;
            case DELIVER: s = "bringing you " + want.label; break;
            case DEPOSIT: s = "putting things away"; break;
            case GO_HOME: s = "heading home"; break;
            case EXPLORE: s = "exploring"; break;
            case RECOVER: s = "going back for my things"; break;
            case COME: s = "coming over"; break;
            case BUILD: s = plan == null ? "building" : "building a " + plan.name + " (" + planIndex * 100 / Math.max(1, plan.blocks.size()) + "% done)"; break;
            case FARM: s = "tending the farm"; break;
            default: s = mode == Mode.FOLLOW ? "following you" : mode == Mode.STAY ? "waiting here" : mode == Mode.GUARD ? "on guard" : mode == Mode.AUTO ? "getting on with things myself" : "keeping house";
        }
        return "I'm " + s + (town != null && BotConfig.towns ? " (town " + town.job.name().toLowerCase(Locale.ROOT) + ")" : "") + ", health " + b.health + "/20" + (chores.isEmpty() ? "" : ", " + chores.size() + " chore" + (chores.size() > 1 ? "s" : "")) + ".";
    }

    String inventoryLine() {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (ItemStack s : b.inv) if (s != null) m.merge(Bots.name(s.itemId), s.count, Integer::sum);
        if (m.isEmpty()) return "nothing";
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : m.entrySet()) { if (sb.length() > 70) { sb.append(", ..."); break; } if (sb.length() > 0) sb.append(", "); sb.append(e.getValue()).append(' ').append(e.getKey()); }
        return sb.toString();
    }

    private String toolsLine() {
        StringBuilder sb = new StringBuilder();
        for (ItemStack s : b.inv) if (s != null && toolKind(s) >= 0) { if (sb.length() > 0) sb.append(", "); sb.append(Bots.name(s.itemId)); }
        return sb.length() == 0 ? "I couldn't make any tools. I need wood (and cobblestone or iron for better ones)." : "I have: " + sb + ".";
    }

    private String seen() {
        Map<String, Integer> found = new LinkedHashMap<>();
        int x0 = MathHelper.floor(b.x), y0 = MathHelper.floor(b.y), z0 = MathHelper.floor(b.z);
        for (int dx = -12; dx <= 12; dx++) for (int dy = -10; dy <= 6; dy++) for (int dz = -12; dz <= 12; dz++) {
            int id = b.world.getBlockId(x0 + dx, y0 + dy, z0 + dz);
            if (id == 14 || id == 15 || id == 16 || id == 56 || id == 73 || id == 21 || id == 54 || id == 52 || id == 49 || (id > 96 && id < 256 && Bots.key(id).contains("ore")))
                found.merge(Bots.name(id), 1, Integer::sum);
        }
        if (!found.isEmpty()) remember("Spotted " + String.join(", ", found.keySet()) + " near " + x0 + " " + z0);
        return "Back from exploring" + (found.isEmpty() ? ", nothing special nearby." : ". Spotted: " + String.join(", ", found.keySet()) + ".");
    }

    // ------------------------------------------------------------------ building

    /** Blocks it may build into: air, water, and plants or snow in the way. */
    private boolean replaceable(int id) { return id == 0 || (id >= 8 && id <= 11) || id == 31 || id == 32 || id == 37 || id == 38 || id == 78 || id == 6; }

    private int planLeft(int id) {
        int n = 0;
        for (int i = planIndex; i < plan.blocks.size(); i++) if (plan.blocks.get(i)[3] == id) n++;
        return n;
    }

    private void build() {
        if (plan == null) { endJob(null); return; }
        // past what's already right (an earlier visit, or the ground was already clear there)
        while (planIndex < plan.blocks.size()) {
            int[] pb = plan.blocks.get(planIndex);
            int[] w = Blueprint.place(pb, planX, planY, planZ, planF);
            int id = b.world.getBlockId(w[0], w[1], w[2]);
            if (pb[3] == 0 ? replaceable(id) || !mayBreak(w[0], w[1], w[2], id) : id == pb[3]) planIndex++;
            else break;
        }
        if (planIndex >= plan.blocks.size()) {
            String n = plan.name;
            Blueprint donePlan = plan;
            int bx = planX, by = planY, bz = planZ, bf = planF;
            String in = furnish(donePlan, bx, by, bz, bf);
            plan = null;
            onBuildFinished(donePlan, bx, by, bz, bf);
            endJob("Finished the " + n + "." + in);
            return;
        }
        int[] pb = plan.blocks.get(planIndex);
        int[] w = Blueprint.place(pb, planX, planY, planZ, planF);
        int id = pb[3];
        // materials: planks from its logs (keeping the logs the plan itself needs), else go and get some
        if (id != 0 && b.count(id) == 0) {
            if (id == Blueprint.PLANKS && b.count(17) > planLeft(Blueprint.LOG)) { craft(5, 4, new int[]{17, 1}); return; }
            if (++planShort > 4) { String n = plan.name; int pct = planIndex * 100 / plan.blocks.size(); plan = null; endJob("I keep coming back without enough " + Bots.name(id) + ". The " + n + " is " + pct + "% done; say it again and I'll carry on."); return; }
            int need = Math.min(planLeft(id), 192);
            String what = id == Blueprint.STONE ? "cobblestone" : "wood";
            int n = id == Blueprint.PLANKS ? (need + 3) / 4 + planLeft(Blueprint.LOG) : need;
            want = Want.of(what); wantCount = b.count(want.items) + n; deliverToHome = false;
            Job keep = Job.BUILD;
            startJob(Job.GATHER); after = keep;
            say("Getting " + n + " " + want.label + " for the " + plan.name + ".");
            return;
        }
        double cx = w[0] + 0.5, cy = w[1] + 0.5, cz = w[2] + 0.5;
        int fx = MathHelper.floor(b.x), fy = MathHelper.floor(b.boundingBox.minY + 0.01), fz = MathHelper.floor(b.z);
        int[] c0 = Blueprint.place(new int[]{0, 0, 0, 0}, planX, planY, planZ, planF), c1 = Blueprint.place(new int[]{plan.width - 1, 0, plan.depth - 1, 0}, planX, planY, planZ, planF);
        boolean inside = fx >= Math.min(c0[0], c1[0]) && fx <= Math.max(c0[0], c1[0]) && fz >= Math.min(c0[2], c1[2]) && fz <= Math.max(c0[2], c1[2]);
        if (id != 0 && (pb[1] >= 2 && inside && plan.width <= 7 || w[0] == fx && w[2] == fz && (w[1] == fy || w[1] == fy + 1))) {
            // in the way, or about to roof itself in: out of the front, where whoever asked was standing
            int[] out = Blueprint.place(new int[]{plan.width / 2, 0, -3, 0}, planX, planY, planZ, planF);
            boolean onSpot = w[0] == fx && w[2] == fz;
            if ((inside || onSpot) && ++outTicks < 200) {
                if (b.walkTo(out[0] + 0.5, out[1], out[2] + 0.5, 1.5)) outTicks = 0;
                return;
            }
            if (onSpot) { outTicks = 0; plan.blocks.add(plan.blocks.remove(planIndex)); return; } // can't get off it: that block later
        }
        double h = Math.sqrt((cx - b.x) * (cx - b.x) + (cz - b.z) * (cz - b.z)), up = cy - b.boundingBox.minY;
        // reach: 6 blocks out, and up to 9 above its feet (a builder's reach, generous next to a player's 4.5, so a hut goes up from one spot outside)
        if (h > 6.5 || up > 9.5 || up < -3) {
            // walk to a spot it can stand on near that block (the block's own column is often wall below it)
            int[] st = standFor(w[0], w[2]);
            if (st != null) b.walkTo(st[0] + 0.5, st[1], st[2] + 0.5, 0.6);
            else b.walkTo(cx, Math.min(b.y, w[1]), cz, 3.0);
            if (++farReach > 600) { farReach = 0; plan.blocks.add(plan.blocks.remove(planIndex)); } // can't get near it: later
            return;
        }
        farReach = 0;
        b.stopMoving();
        b.face(cx, cy, cz);
        if (b.age % 3 != 0) return; // about 7 blocks a second
        int there = b.world.getBlockId(w[0], w[1], w[2]);
        if (id == 0 || !replaceable(there)) {
            // clear the spot first (natural blocks only: it never breaks what someone built)
            if (!mayBreak(w[0], w[1], w[2], there)) { planIndex++; return; }
            boolean broke = false;
            for (int i = 0; i < 6 && !(broke = dig(w[0], w[1], w[2])); i++) { }
            if (broke && !replaceable(b.world.getBlockId(w[0], w[1], w[2]))) planIndex++; // it won't come out: build around it
            return;
        }
        b.world.setBlock(w[0], w[1], w[2], id); Names.placed(b.world, w[0], w[1], w[2], id);
        b.take(id, 1);
        b.swing();
        planIndex++; planShort = 0;
    }

    private int farReach;

    /**
     * Puts what the settings ask for into a hut or house it has just built (Path Tracer > Effects > Bots...): a door in
     * the doorway, a torch, a chest and a furnace in the corners, a bed, each from what it carries or can make
     * there. Returns " Put in a door, a torch." or "".
     */
    private String furnish(Blueprint p, int ox, int oy, int oz, int f) {
        List<String> did = new ArrayList<>();
        int w = p.width, d = p.depth;
        if (BotConfig.houseDoor && p.doorX >= 0) {
            int[] dp = Blueprint.place(new int[]{p.doorX, 0, p.doorZ, 0}, ox, oy, oz, f);
            if (b.count(324) == 0 && b.count(5) >= 6) craft(324, 1, new int[]{5, 6});
            if (b.count(324) > 0 && b.world.getBlockId(dp[0], dp[1], dp[2]) == 0 && b.world.getBlockId(dp[0], dp[1] + 1, dp[2]) == 0) {
                int m = new int[]{1, 0, 3, 2}[f & 3]; // the panel along the wall
                b.world.setBlock(dp[0], dp[1], dp[2], 64, m); Names.placed(b.world, dp[0], dp[1], dp[2], 64); b.world.setBlock(dp[0], dp[1] + 1, dp[2], 64, m | 8);
                b.take(324, 1); did.add("a door");
            }
        }
        if (w >= 5 && d >= 5) { // inside: the corners, the middle row kept free from the door
            craftTools(false); // torches, if it has coal
            int[] torch = Blueprint.place(new int[]{1, 0, 1, 0}, ox, oy, oz, f), chest = Blueprint.place(new int[]{1, 0, d - 2, 0}, ox, oy, oz, f),
                    furnace = Blueprint.place(new int[]{w - 2, 0, d - 2, 0}, ox, oy, oz, f);
            if (BotConfig.houseTorches && b.count(50) > 0 && free(torch)) { b.world.setBlock(torch[0], torch[1], torch[2], 50, 5); Names.placed(b.world, torch[0], torch[1], torch[2], 50); b.take(50, 1); did.add("a torch"); }
            if (BotConfig.houseChest && homeChest() == null) {
                if (b.count(54) == 0 && b.count(5) >= 8) craft(54, 1, new int[]{5, 8});
                if (b.count(54) > 0 && free(chest)) { b.world.setBlock(chest[0], chest[1], chest[2], 54, 0); Names.placed(b.world, chest[0], chest[1], chest[2], 54); b.take(54, 1); did.add("a chest"); }
            }
            if (BotConfig.houseFurnace) {
                if (b.count(61) == 0 && b.count(4) >= 8) craft(61, 1, new int[]{4, 8});
                if (b.count(61) > 0 && free(furnace)) { b.world.setBlock(furnace[0], furnace[1], furnace[2], 61, 0); Names.placed(b.world, furnace[0], furnace[1], furnace[2], 61); b.take(61, 1); did.add("a furnace"); }
            }
        // a bed along the right-hand wall, its head to the back (Beta: 3 wool and 3 planks make one)
        if (BotConfig.houseBed && w >= 5 && d >= 5) {
            int[] foot = Blueprint.place(new int[]{w - 2, 0, 1, 0}, ox, oy, oz, f), head = Blueprint.place(new int[]{w - 2, 0, 2, 0}, ox, oy, oz, f);
            if (b.count(355) == 0 && b.count(35) >= 3 && b.count(5) >= 3) craft(355, 1, new int[]{35, 3, 5, 3});
            if (b.count(355) > 0 && free(foot) && free(head)) {
                b.world.setBlock(foot[0], foot[1], foot[2], 26, f & 3); Names.placed(b.world, foot[0], foot[1], foot[2], 26); b.world.setBlock(head[0], head[1], head[2], 26, (f & 3) | 8);
                b.take(355, 1); did.add("a bed");
            }
        }        }
        return did.isEmpty() ? "" : " Put in " + String.join(", ", did) + ".";
    }

    /** Air with solid non-leaf ground under it (never puts chests, torches or beds floating on grass or leaves). */
    private boolean free(int[] p) {
        int below = b.world.getBlockId(p[0], p[1] - 1, p[2]);
        return b.world.getBlockId(p[0], p[1], p[2]) == 0 && solid(p[0], p[1] - 1, p[2]) && below != 18;
    }

    private int[] openDoor;

    /** A closed wooden door it walks up to gets opened, and closed again once it's 3 blocks past. */
    private void doors() {
        if (openDoor != null && Math.abs(b.x - openDoor[0] - 0.5) + Math.abs(b.z - openDoor[2] - 0.5) > 3) { door(openDoor, false); openDoor = null; }
        if (!b.walkedLast || b.age % 3 != 0) return;
        openNearbyDoor();
    }

    /** Opens any closed wooden door within 1 block of the bot's body right away. */
    void openNearbyDoor() {
        int fx = MathHelper.floor(b.x), fy = MathHelper.floor(b.boundingBox.minY + 0.01), fz = MathHelper.floor(b.z);
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) for (int dy = 0; dy <= 1; dy++) {
            if (b.world.getBlockId(fx + dx, fy + dy, fz + dz) != 64) continue;
            int[] p = {fx + dx, fy + dy, fz + dz};
            if ((b.world.getBlockMeta(p[0], p[1], p[2]) & 8) != 0) { p[1]--; if (b.world.getBlockId(p[0], p[1], p[2]) != 64) continue; } // the top half (mid-jump): the bottom half holds open or shut
            if ((b.world.getBlockMeta(p[0], p[1], p[2]) & 4) != 0) continue; // open already
            if (openDoor != null) door(openDoor, false);
            door(p, true); openDoor = p;
            return;
        }
    }

    private void door(int[] p, boolean open) {
        if (b.world.getBlockId(p[0], p[1], p[2]) != 64) return;
        int m = b.world.getBlockMeta(p[0], p[1], p[2]), n = open ? m | 4 : m & ~4;
        b.world.setBlock(p[0], p[1], p[2], 64, n);
        if (b.world.getBlockId(p[0], p[1] + 1, p[2]) == 64) b.world.setBlock(p[0], p[1] + 1, p[2], 64, n | 8);
    }

    /** The nearest place to stand (air for feet and head, something under) within 3 blocks of a column, around the plan's ground level. */
    private int[] standFor(int x, int z) {
        int[] best = null; double bd = 1e9;
        for (int dx = -3; dx <= 3; dx++) for (int dz = -3; dz <= 3; dz++) {
            if (dx == 0 && dz == 0) continue;
            for (int y = planY - 2; y <= planY + 2; y++) {
                int px = x + dx, pz = z + dz;
                if (!air(px, y, pz) || !air(px, y + 1, pz) || !solid(px, y - 1, pz)) continue;
                double d = (px + 0.5 - b.x) * (px + 0.5 - b.x) + (pz + 0.5 - b.z) * (pz + 0.5 - b.z) + (dx * dx + dz * dz) * 4;
                if (d < bd) { bd = d; best = new int[]{px, y, pz}; }
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ farming

    private boolean hasHoe() { for (ItemStack s : b.inv) if (s != null && s.itemId >= 290 && s.itemId <= 294) return true; return false; }

    /** The soil block of a farm column: grass, dirt or farmland near the farm's level, with room above. */
    private int soilY(int x, int z) {
        for (int y = farmY + 1; y >= farmY - 3; y--) {
            int id = b.world.getBlockId(x, y, z);
            if (id == 2 || id == 3 || id == 60) {
                // open to the sky (no roof over it: inside a hut isn't the field)
                for (int yy = y + 2; yy <= y + 6; yy++) { int a = b.world.getBlockId(x, yy, z); if (a != 0 && !replaceable(a) && a != 18) return Integer.MIN_VALUE; }
                return y;
            }
            if (id != 0 && !replaceable(id) && id != 59) return Integer.MIN_VALUE; // rock or something built
        }
        return Integer.MIN_VALUE;
    }

    /** The next thing to do on the farm: {x, y, z, what} (1 clear a plant, 2 till, 3 plant, 4 harvest), or null. */
    private int[] nextFarmWork(boolean move) {
        for (int k = 0; k < 81; k++) {
            int i = (farmCursor + k) % 81, x = farmX - 4 + i % 9, z = farmZ - 4 + i / 9;
            if (farmSkip.contains(i)) continue;
            int y = soilY(x, z);
            if (y == Integer.MIN_VALUE) continue;
            int soil = b.world.getBlockId(x, y, z), above = b.world.getBlockId(x, y + 1, z);
            int what = 0;
            if (above == 59) { if (b.world.getBlockMeta(x, y + 1, z) >= 7) what = 4; }
            else if (above == 31 || above == 32 || above == 37 || above == 38 || above == 78) what = 1;
            else if (above != 0) continue;
            else if (soil == 2 || soil == 3) what = 2;
            else if (soil == 60 && b.count(295) > 0) what = 3;
            if (what == 0) continue;
            if (move) farmCursor = i;
            return new int[]{x, y, z, what};
        }
        return null;
    }

    private void farm() {
        if (!hasFarm) { endJob(null); return; }
        if (!hasHoe()) {
            craftTools(false);
            if (b.count(280) >= 2 && !craft(291, 1, new int[]{4, 2, 280, 2})) craft(290, 1, new int[]{5, 2, 280, 2});
            if (!hasHoe()) {
                if (b.count(17) + b.count(5) / 4 >= 2) return; // crafting next tick
                want = Want.of("wood"); wantCount = b.count(want.items) + 3; deliverToHome = false;
                startJob(Job.GATHER); after = Job.FARM;
                say("Getting some wood for a hoe.");
                return;
            }
        }
        int[] w = nextFarmWork(true);
        if (w == null || jobTicks > 20 * 60 * 4) {
            bakeBread();
            String r = harvested > 0 ? "Harvested " + harvested + " wheat" + (planted > 0 ? " and replanted." : ".") : planted > 0 ? "Planted " + planted + " seeds." : null;
            if (b.count(295) == 0 && w == null && harvested == 0 && planted == 0 && countFarmland() > 0 && countCrops() == 0) r = "The field is tilled, but I have no seeds. Tilling grass turns some up; give me some if you have them.";
            if (w == null && harvested == 0 && planted == 0 && countFarmland() == 0 && countCrops() == 0) r = "There's no grass or dirt here I can till (sand, water or stone). Try a grassy spot."; // said, not silent
            endJob(r);
            if (b.hasHome && (b.count(296) >= 12 || b.count(297) >= 8)) startJob(Job.DEPOSIT);
            return;
        }
        double cx = w[0] + 0.5, cz = w[2] + 0.5;
        if (BotEntity.DEBUG && b.age % 40 == 0) Bots.log("debug farm " + w[0] + " " + w[1] + " " + w[2] + " do " + w[3] + " farm at " + farmX + " " + farmY + " " + farmZ + " seeds " + b.count(295));
        if (farmCursor != farmLast) { farmLast = farmCursor; farmWalk = 0; }
        if (Math.sqrt((cx - b.x) * (cx - b.x) + (cz - b.z) * (cz - b.z)) > 3.5 || Math.abs(w[1] + 1 - b.boundingBox.minY) > 3) {
            if (++farmWalk > 300) { farmSkip.add(farmCursor); return; } // can't get there (fenced off, up a cliff): leave that square
            b.walkTo(cx, w[1] + 1, cz, 2.0);
            return;
        }
        b.stopMoving();
        b.face(cx, w[1] + 1, cz);
        if (b.age % 4 != 0) return;
        b.swing();
        switch (w[3]) {
            case 1: b.world.setBlock(w[0], w[1] + 1, w[2], 0); if (rnd.nextInt(8) == 0) b.add(new ItemStack(295, 1, 0)); break;
            case 2: b.world.setBlock(w[0], w[1], w[2], 60); Names.placed(b.world, w[0], w[1], w[2], 60); if (rnd.nextInt(6) == 0) b.add(new ItemStack(295, 1, 0)); break; // tilled grass turns up seeds now and then
            case 3: b.world.setBlock(w[0], w[1] + 1, w[2], 59); Names.placed(b.world, w[0], w[1] + 1, w[2], 59); b.take(295, 1); planted++; break;
            case 4:
                b.world.setBlock(w[0], w[1] + 1, w[2], 0);
                b.add(new ItemStack(296, 1, 0)); b.add(new ItemStack(295, 1 + rnd.nextInt(3), 0)); harvested++;
                break;
        }
    }

    int countFarmland() { int n = 0; for (int i = 0; i < 81; i++) { int x = farmX - 4 + i % 9, z = farmZ - 4 + i / 9, y = soilY(x, z); if (y != Integer.MIN_VALUE && b.world.getBlockId(x, y, z) == 60) n++; } return n; }
    int countCrops() { int n = 0; for (int i = 0; i < 81; i++) { int x = farmX - 4 + i % 9, z = farmZ - 4 + i / 9, y = soilY(x, z); if (y != Integer.MIN_VALUE && b.world.getBlockId(x, y + 1, z) == 59) n++; } return n; }

    // ------------------------------------------------------------------ mining down

    private int pickTier() { int t = 0; for (ItemStack s : b.inv) if (s != null && toolKind(s) == 0) t = Math.max(t, toolTier(s)); return t; }

    /**
     * Down to where the ores are: a staircase (one down for each one forward) to y 12, then a straight tunnel.
     * It turns away from water, lava, drops and anything it may not break. False if boxed in on all sides.
     */
    private boolean staircase() {
        int x = MathHelper.floor(b.x), y = MathHelper.floor(b.boundingBox.minY + 0.01), z = MathHelper.floor(b.z);
        if (mineDir < 0) mineDir = MathHelper.floor(b.yaw * 4.0F / 360.0F + 0.5D) & 3;
        int dx = mineDir == 1 ? -1 : mineDir == 3 ? 1 : 0, dz = mineDir == 0 ? 1 : mineDir == 2 ? -1 : 0;
        int fx = x + dx, fz = z + dz, fy = y > 12 ? y - 1 : y;
        int floor = b.world.getBlockId(fx, fy - 1, fz);
        boolean bad = floor == 0 || (floor >= 8 && floor <= 11);
        for (int yy = fy; yy <= y + 1 && !bad; yy++) {
            int id = b.world.getBlockId(fx, yy, fz);
            if ((id >= 8 && id <= 11) || liquidNext(fx, yy, fz) || (id != 0 && !mayBreak(fx, yy, fz, id))) bad = true;
            int over = b.world.getBlockId(fx, yy + 1, fz);
            if (id != 0 && (over == 12 || over == 13)) bad = true; // sand or gravel would come down on it
        }
        if (bad) {
            mineDir = (mineDir + 1) & 3;
            if (++mineTurns > 4) { mineTurns = 0; return false; }
            return true;
        }
        mineTurns = 0;
        for (int yy = y + 1; yy >= fy; yy--) {
            int id = b.world.getBlockId(fx, yy, fz);
            if (id != 0 && Bots.block(id) != null && Bots.block(id).material.blocksMovement()) {
                b.stopMoving();
                b.face(fx + 0.5, yy + 0.5, fz + 0.5);
                dig(fx, yy, fz);
                return true;
            }
        }
        b.walkTo(fx + 0.5, fy, fz + 0.5, 0.35);
        if (y <= 48 && ++mineTorchSteps >= 8) {
            mineTorchSteps = 0;
            placeMineTorch(x, y, z);
        }
        return true;
    }

    int bestPickTier() { return pickTier(); }

    /** Dig a way through the rock to a block it can't stand next to (an ore inside the stone). */
    private int tunnelX, tunnelZ, tunnelStill;
    private boolean tunnelToward(int[] t) {
        int x = MathHelper.floor(b.x), y = MathHelper.floor(b.boundingBox.minY + 0.01), z = MathHelper.floor(b.z);
        if (x == tunnelX && z == tunnelZ) { if (++tunnelStill > 160) { tunnelStill = 0; return false; } } else { tunnelX = x; tunnelZ = z; tunnelStill = 0; }
        int ddx = t[0] - x, ddy = t[1] - y, ddz = t[2] - z;
        int sx = 0, sz = 0;
        if (Math.abs(ddx) >= Math.abs(ddz) && ddx != 0) sx = Integer.signum(ddx); else if (ddz != 0) sz = Integer.signum(ddz);
        if (sx == 0 && sz == 0) return false; // right above or below: mineAt's reach covers it, or stuck() digs down
        int fy = ddy < -1 ? y - 1 : ddy > 1 ? y + 1 : y;
        for (int yy = Math.max(y + 1, fy + 1); yy >= Math.min(y, fy); yy--) {
            int id = b.world.getBlockId(x + sx, yy, z + sz);
            if (id == 0 || Bots.block(id) == null || !Bots.block(id).material.blocksMovement()) continue;
            if ((id >= 8 && id <= 11) || liquidNext(x + sx, yy, z + sz) || !mayBreak(x + sx, yy, z + sz, id)) return false;
            int over = b.world.getBlockId(x + sx, yy + 1, z + sz);
            if (over == 12 || over == 13) return false; // sand or gravel would come down on it
            if (x + sx == t[0] && yy == t[1] && z + sz == t[2]) return false; // that's the ore itself: mineAt digs it
            b.stopMoving();
            b.face(x + sx + 0.5, yy + 0.5, z + sz + 0.5);
            dig(x + sx, yy, z + sz);
            return true;
        }
        if (fy > y && b.world.getBlockId(x, y + 2, z) != 0) { dig(x, y + 2, z); return true; } // room to step up
        b.walkTo(x + sx + 0.5, fy, z + sz + 0.5, 0.35);
        return true;
    }

    // ------------------------------------------------------------------ saving

    void write(NbtCompound n) {
        n.putString("Mode", mode.name());
        n.putString("Job", job.name());
        n.putString("After", after.name());
        if (want != null) {
            n.putString("WantLabel", want.label);
            n.putInt("WantCraft", want.craft);
            n.putInt("WantCount", wantCount);
        }
        n.putBoolean("DeliverHome", deliverToHome);
        n.putBoolean("Ordered", ordered);
        n.putInt("JobTX", tx); n.putInt("JobTY", ty); n.putInt("JobTZ", tz);
        if (plan != null) {
            n.putString("PlanName", plan.name);
            n.putInt("PlanW", plan.width);
            n.putInt("PlanX", planX); n.putInt("PlanY", planY); n.putInt("PlanZ", planZ);
            n.putInt("PlanF", planF); n.putInt("PlanIdx", planIndex);
        }
        NbtList l = new NbtList();
        for (Chore c : chores) { NbtCompound t = new NbtCompound(); t.putString("What", c.what); t.putInt("Count", c.count); l.add(t); }
        n.put("Chores", l);
        n.putBoolean("HasFarm", hasFarm);
        if (hasFarm) { n.putInt("FarmX", farmX); n.putInt("FarmY", farmY); n.putInt("FarmZ", farmZ); }
        n.putBoolean("HasShelter", hasShelter);
        if (hasShelter) { n.putInt("ShelterX", shelterX); n.putInt("ShelterY", shelterY); n.putInt("ShelterZ", shelterZ); }
        if (!diary.isEmpty()) n.putString("Diary", String.join("||", diary));
        Town.write(this, n);
        StringBuilder gd = new StringBuilder(); for (int i : guideDone) gd.append(gd.length() == 0 ? "" : ",").append(i);
        n.putString("GuideDone", gd.toString());
        n.putInt("RoutineStep", routineStep);
        n.putInt("RoutineHouses", routineHouses);
        n.putBoolean("AutoV1", true); n.putBoolean("TownLeft", townLeft);
        StringBuilder rm = new StringBuilder(); for (int i : routineMade) rm.append(rm.length() == 0 ? "" : ",").append(i);
        n.putString("RoutineMade", rm.toString());
        if (lastReport != null && !lastReport.isEmpty()) n.putString("LastReport", lastReport);
    }

    void read(NbtCompound n) {
        try { mode = Mode.valueOf(n.getString("Mode")); } catch (Exception e) { mode = Mode.AUTO; }
        if (!n.getBoolean("AutoV1") && mode == Mode.FOLLOW) mode = Mode.AUTO; // saved before bots worked on their own: they do now
        townLeft = n.getBoolean("TownLeft");
        try { String j = n.getString("Job"); job = j.isEmpty() ? Job.NONE : Job.valueOf(j); } catch (Exception e) { job = Job.NONE; }
        try { String a = n.getString("After"); after = a.isEmpty() ? Job.NONE : Job.valueOf(a); } catch (Exception e) { after = Job.NONE; }
        String wl = n.getString("WantLabel");
        int wc = n.getInt("WantCraft");
        want = wc > 0 ? Want.forItem(wc) : (wl.isEmpty() ? null : Want.of(wl));
        wantCount = n.getInt("WantCount");
        deliverToHome = n.getBoolean("DeliverHome");
        ordered = n.getBoolean("Ordered");
        tx = n.getInt("JobTX"); ty = n.getInt("JobTY"); tz = n.getInt("JobTZ");
        String pn = n.getString("PlanName");
        if (!pn.isEmpty()) {
            plan = Blueprint.of(pn, n.getInt("PlanW"));
            planX = n.getInt("PlanX"); planY = n.getInt("PlanY"); planZ = n.getInt("PlanZ");
            planF = n.getInt("PlanF"); planIndex = n.getInt("PlanIdx");
        } else { plan = null; }
        if ((job == Job.GATHER || job == Job.HUNT) && want == null) job = Job.NONE;
        if (job == Job.BUILD && plan == null) job = Job.NONE;
        chores.clear();
        NbtList l = n.getList("Chores");
        for (int i = 0; l != null && i < l.size(); i++) { NbtCompound t = (NbtCompound) l.get(i); chores.add(new Chore(t.getString("What"), t.getInt("Count"))); }
        hasFarm = n.getBoolean("HasFarm");
        if (hasFarm) { farmX = n.getInt("FarmX"); farmY = n.getInt("FarmY"); farmZ = n.getInt("FarmZ"); }
        hasShelter = n.getBoolean("HasShelter");
        if (hasShelter) { shelterX = n.getInt("ShelterX"); shelterY = n.getInt("ShelterY"); shelterZ = n.getInt("ShelterZ"); }
        diary.clear();
        String dstr = n.getString("Diary");
        if (dstr != null && !dstr.isEmpty()) for (String s : dstr.split("\\|\\|")) if (!s.isEmpty()) diary.addLast(s);
        Town.read(this, n);
        guideDone.clear();
        for (String v : n.getString("GuideDone").split(",")) try { if (!v.trim().isEmpty()) guideDone.add(Integer.parseInt(v.trim())); } catch (Exception ignored) {}
        routineStep = n.getInt("RoutineStep");
        routineHouses = n.getInt("RoutineHouses");
        routineMade.clear();
        for (String v : n.getString("RoutineMade").split(",")) try { if (!v.trim().isEmpty()) routineMade.add(Integer.parseInt(v.trim())); } catch (Exception ignored) {}
        lastReport = n.getString("LastReport");
    }

    private static long key(int x, int y, int z) { return ((long) x & 0x3FFFFFF) << 38 | ((long) y & 0xFFF) << 26 | ((long) z & 0x3FFFFFF); }

    private static int[] toArray(Set<Integer> s) { int[] a = new int[s.size()]; int i = 0; for (int v : s) a[i++] = v; return a; }
}
