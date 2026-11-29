package com.mrmcclean.betapt.bots;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;

import java.util.*;

/**
 * Real-world furnace smelting, Beta Modpack machine automation (IC2 generators, macerators, electric furnaces,
 * BuildCraft engines), and multi-step GOAP prerequisite checks for independent bots.
 */
public final class MachineRunner {
    private MachineRunner() {}

    /** Raw items that can be smelted in a vanilla furnace or electric furnace/macerator. */
    private static boolean isSmeltable(int id) {
        if (id == 15 || id == 14 || id == 12 || id == 319 || id == 349) return true; // iron/gold ore, sand, raw pork, raw fish
        if (id > 96 && id < 256) {
            String k = Bots.key(id);
            return k.contains("ore") && (k.contains("copper") || k.contains("tin") || k.contains("iron") || k.contains("gold") || k.contains("uranium"));
        }
        return false;
    }

    private static boolean isFuel(int id) { return id == 263 || id == 5 || id == 17; } // coal, planks, logs

    private static boolean isProcessorBlock(int id) {
        if (id == 61 || id == 62) return true; // vanilla furnace
        if (id > 96 && id < 256) {
            String k = Bots.key(id);
            return k.contains("macerator") || k.contains("furnace") || k.contains("extractor") || k.contains("compressor");
        }
        return false;
    }

    private static boolean isPowerBlock(int id) {
        if (id <= 96 || id >= 256) return false;
        String k = Bots.key(id);
        return k.contains("generator") || k.contains("engine") || k.contains("batbox");
    }

    /** True if the bot carries any raw ore/food worth smelting or fueling at its base machines. */
    static boolean hasWork(Brain br) {
        if (!br.b.hasHome) return false;
        boolean hasInput = false, hasFuel = false;
        for (ItemStack s : br.b.inv) {
            if (s == null) continue;
            if (isSmeltable(s.itemId)) hasInput = true;
            if (isFuel(s.itemId)) hasFuel = true;
        }
        int[] mach = findBaseMachine(br.b, true);
        if (mach != null && hasInput && hasFuel) return true;
        int[] gen = findBaseMachine(br.b, false);
        if (gen != null && hasFuel) return true;
        // Also check if a base furnace/machine already has finished output waiting to be collected
        return hasOutputWaiting(br.b);
    }

    static int[] findBaseMachine(BotEntity b, boolean processor) {
        if (!b.hasHome) return null;
        World w = b.world;
        int[] best = null;
        double bestD = Double.MAX_VALUE;
        for (int dy = -3; dy <= 4; dy++) for (int dx = -10; dx <= 10; dx++) for (int dz = -10; dz <= 10; dz++) {
            int x = b.homeX + dx, y = b.homeY + dy, z = b.homeZ + dz;
            if (y < 1 || y > 125) continue;
            int id = w.getBlockId(x, y, z);
            if (processor ? !isProcessorBlock(id) : !isPowerBlock(id)) continue;
            BlockEntity be = w.getBlockEntity(x, y, z);
            if (!(be instanceof Inventory)) continue;
            double d = dx * dx + dy * dy * 2 + dz * dz;
            if (d < bestD) { bestD = d; best = new int[]{x, y, z}; }
        }
        return best;
    }

    private static boolean hasOutputWaiting(BotEntity b) {
        if (!b.hasHome) return false;
        World w = b.world;
        for (int dy = -3; dy <= 4; dy++) for (int dx = -10; dx <= 10; dx++) for (int dz = -10; dz <= 10; dz++) {
            int x = b.homeX + dx, y = b.homeY + dy, z = b.homeZ + dz;
            if (y < 1 || y > 125) continue;
            int id = w.getBlockId(x, y, z);
            if (!isProcessorBlock(id)) continue;
            BlockEntity be = w.getBlockEntity(x, y, z);
            if (!(be instanceof Inventory)) continue;
            Inventory inv = (Inventory) be;
            if (inv.size() >= 3 && inv.getStack(2) != null) return true;
        }
        return false;
    }

    /**
     * Runs one real-world machine/furnace servicing pass when the bot is near its base:
     * collects finished outputs from slot 2, loads raw ores/food into slot 0, and fuels furnaces/generators.
     * Returns a short status note if anything was loaded or collected, else null.
     */
    static String serviceAtHome(Brain br) {
        BotEntity b = br.b;
        if (!b.hasHome || b.getDistance(b.homeX + 0.5, b.homeY, b.homeZ + 0.5) > 12) return null;
        World w = b.world;
        int collected = 0, loaded = 0, fueled = 0;
        for (int dy = -3; dy <= 4; dy++) for (int dx = -10; dx <= 10; dx++) for (int dz = -10; dz <= 10; dz++) {
            int x = b.homeX + dx, y = b.homeY + dy, z = b.homeZ + dz;
            if (y < 1 || y > 125) continue;
            int id = w.getBlockId(x, y, z);
            boolean proc = isProcessorBlock(id), pow = isPowerBlock(id);
            if (!proc && !pow) continue;
            BlockEntity be = w.getBlockEntity(x, y, z);
            if (!(be instanceof Inventory)) continue;
            Inventory inv = (Inventory) be;
            if (proc && inv.size() >= 3) {
                // 1. Collect finished smelted/macerated output from slot 2
                ItemStack out = inv.getStack(2);
                if (out != null && out.count > 0) {
                    collected += out.count;
                    b.add(out.copy());
                    inv.setStack(2, null);
                }
                // 2. Load raw ore/food into input slot 0
                ItemStack in0 = inv.getStack(0);
                for (int i = 0; i < b.inv.length; i++) {
                    ItemStack s = b.inv[i];
                    if (s == null || !isSmeltable(s.itemId)) continue;
                    if (in0 == null) {
                        int move = Math.min(s.count, 16);
                        inv.setStack(0, new ItemStack(s.itemId, move, s.getDamage()));
                        s.count -= move; if (s.count <= 0) b.inv[i] = null;
                        loaded += move; in0 = inv.getStack(0);
                        break;
                    } else if (in0.itemId == s.itemId && in0.count < 32) {
                        int move = Math.min(s.count, 32 - in0.count);
                        in0.count += move; s.count -= move; if (s.count <= 0) b.inv[i] = null;
                        loaded += move;
                        break;
                    }
                }
                // 3. Load fuel into slot 1 for furnaces
                if (inv.getStack(0) != null && (id == 61 || id == 62)) {
                    ItemStack fuel = inv.getStack(1);
                    if (fuel == null || fuel.count < 4) {
                        int fid = b.count(263) > 0 ? 263 : b.count(5) >= 4 ? 5 : 0;
                        if (fid != 0) {
                            int wantFuel = Math.min(b.count(fid), 8);
                            if (fuel == null) { inv.setStack(1, new ItemStack(fid, wantFuel, 0)); b.take(fid, wantFuel); fueled += wantFuel; }
                            else if (fuel.itemId == fid) { int m = Math.min(wantFuel, 16 - fuel.count); fuel.count += m; b.take(fid, m); fueled += m; }
                        }
                    }
                }
                inv.markDirty();
            } else if (pow && inv.size() >= 1) {
                // Fuel IC2 generator / BC engine in slot 0
                ItemStack fuel = inv.getStack(0);
                if (fuel == null || fuel.count < 4) {
                    int fid = b.count(263) > 0 ? 263 : b.count(5) >= 4 ? 5 : 0;
                    if (fid != 0) {
                        int wantFuel = Math.min(b.count(fid), 8);
                        if (fuel == null) { inv.setStack(0, new ItemStack(fid, wantFuel, 0)); b.take(fid, wantFuel); fueled += wantFuel; inv.markDirty(); }
                        else if (fuel.itemId == fid) { int m = Math.min(wantFuel, 16 - fuel.count); fuel.count += m; b.take(fid, m); fueled += m; inv.markDirty(); }
                    }
                }
            }
        }
        if (collected == 0 && loaded == 0 && fueled == 0) return null;
        List<String> parts = new ArrayList<>();
        if (collected > 0) parts.add("collected " + collected + " smelted items");
        if (loaded > 0) parts.add("loaded " + loaded + " raw materials");
        if (fueled > 0) parts.add("added " + fueled + " fuel");
        return "Serviced base machines: " + String.join(", ", parts) + ".";
    }

    /**
     * Lightweight GOAP prerequisite check: before chasing a high-tier goal (diamonds, obsidian, iron tools, machines),
     * returns a prerequisite Want to gather first if a required tool/ingredient is missing, else null.
     */
    static Want prerequisiteFor(Brain br, Want target) {
        if (target == null) return null;
        String lbl = target.label.toLowerCase(Locale.ROOT);
        int tier = br.bestPickTier();
        if ((lbl.contains("diamond") || lbl.contains("gold") || lbl.contains("redstone")) && tier < 4) {
            if (br.b.count(265) < 3) return Want.of("iron");
        }
        if (lbl.contains("obsidian") && tier < 5) {
            if (br.b.count(264) < 3) return tier < 4 ? Want.of("iron") : Want.of("diamond");
        }
        if (lbl.contains("iron") && tier < 3) {
            if (br.b.count(4) < 3) return Want.of("cobblestone");
        }
        return null;
    }
}
