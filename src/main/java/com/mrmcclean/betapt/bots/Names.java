package com.mrmcclean.betapt.bots;

import net.minecraft.block.Block;
import net.minecraft.item.Item;

import java.util.Locale;

/** Names for blocks and items, and the two block facts the bots need. Beta reads the game's own keys and names. */
public final class Names {
    private Names() {}

    /** Yaw counted as from Alpha on (0 faces +z); Classic 0.30's own Names has 180. */
    static final double YAW_OFFSET = 0;

    /** A block's or item's translation key, lowercase, without tile./item. and .name. */
    static String key(int id) {
        String k = null;
        if (id > 0 && id < Block.BLOCKS.length && Block.BLOCKS[id] != null) k = Block.BLOCKS[id].getTranslationKey();
        else if (id >= 256 && id < Item.ITEMS.length && Item.ITEMS[id] != null) k = Item.ITEMS[id].getTranslationKey();
        if (k == null) return "";
        k = k.replaceFirst("^(tile|item)\\.", "").replace(".name", "");
        return k.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
    }

    /** A bot put a block down: its sound, as a player's (sounds in classicbots.properties). */
    public static void placed(net.minecraft.world.World w, int x, int y, int z, int id) {
        net.minecraft.block.Block b = id > 0 && id < net.minecraft.block.Block.BLOCKS.length ? net.minecraft.block.Block.BLOCKS[id] : null;
        if (!BotConfig.sounds || w == null || b == null || b.soundGroup == null) return;
        w.playSound(x + 0.5, y + 0.5, z + 0.5, b.soundGroup.getSound(), (b.soundGroup.getVolume() + 1.0F) / 2.0F, b.soundGroup.getPitch() * 0.8F);
    }

    /** A bot hitting a block it's breaking: the tap a player's digging makes. */
    public static void digging(net.minecraft.world.World w, int x, int y, int z, int id) {
        net.minecraft.block.Block b = id > 0 && id < net.minecraft.block.Block.BLOCKS.length ? net.minecraft.block.Block.BLOCKS[id] : null;
        if (!BotConfig.sounds || w == null || b == null || b.soundGroup == null) return;
        w.playSound(x + 0.5, y + 0.5, z + 0.5, b.soundGroup.getSound(), (b.soundGroup.getVolume() + 1.0F) / 8.0F, b.soundGroup.getPitch() * 0.5F);
    }

    static void breakEffect(net.minecraft.world.World w, int x, int y, int z, int id, int meta) {
        // StationAPI reads this number its own way (a leaf block with meta 8 came out as id 2066 and threw): just the id there
        try { w.worldEvent(2001, x, y, z, id + (meta & 15) * 256); }
        catch (Throwable t) { try { w.worldEvent(2001, x, y, z, id); } catch (Throwable ignored) {} }
    }

    static void tell(net.minecraft.entity.player.PlayerEntity p, String msg) { p.sendMessage(msg); }

    public static float eye(net.minecraft.entity.Entity e) { return e.getEyeHeight(); }

    public static net.minecraft.world.World world(net.minecraft.entity.Entity e) { return e.world; }

    /** What players call it: the game's own name on a client, a tidied key on a server. */
    static String name(int id) {
        if (Bots.client()) try { String n = BotsClient.name(id); if (n != null && !n.isEmpty()) return n.toLowerCase(Locale.ROOT); } catch (Throwable ignored) {}
        return key(id);
    }
}
