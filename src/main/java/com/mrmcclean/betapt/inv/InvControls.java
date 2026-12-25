package com.mrmcclean.betapt.inv;

import net.minecraft.item.ItemStack;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * Modern inventory controls for the old games (single player; what Beta's InventoryTweaks StationAPI does there):
 *  - shift-click: a stack goes to the other side (chest and you, hotbar and the rest, armour onto you, the right
 *    furnace slot); on a crafting result, crafts all the grid can make into your inventory
 *  - ctrl-click on a crafting result: crafts one stack into your inventory
 *  - double-click: gathers that item from the screen into the stack in your hand
 *  - left-click + drag with a stack: spreads it evenly over the slots dragged across; right-click + drag: one each
 *  - a number key over a slot: swaps it with that hotbar slot
 * All on by default; config/inventorycontrols.properties switches each off (enabled=false: all of them).
 * A copy of Alpha PT's (ItemStack's count, itemId and getDamage() for its size, id and metadata). Alpha PT's is shared with Classic PT's Indev: the game's own screen, slots and stacks are reached only through
 * {@link Menu} (here only an ItemStack's size, id and metadata are used). A crafting result is always taken with the
 * game's own click, so the grid is used up as it normally is.
 */
public final class InvControls {
    private InvControls() {}

    /** The open inventory screen, as this game has it. Slots are the game's own slot objects. */
    public interface Menu {
        List<?> slots();
        Object slotAt(int x, int y);
        /** Where the slot's middle is on the screen (the mouse coordinates the screen gets). */
        int[] slotPos(Object slot);
        /** The game's own click on this slot (left 0, right 1). */
        void vanillaClick(Object slot, int button);
        ItemStack cursor();
        void setCursor(ItemStack s);
        ItemStack get(Object slot);
        /** Puts a stack (or null) in the slot and tells its inventory. */
        void set(Object slot, ItemStack s);
        boolean allowed(Object slot, ItemStack s);
        /** Most of this stack the slot holds (the item's and the inventory's limit). */
        int limit(Object slot, ItemStack s);
        int maxSize(ItemStack s);
        ItemStack copy(ItemStack s, int size);
        /** The slot's index in your inventory (0-8 hotbar, 9-35 the rest, 36 and up armour), or -1 if not yours. */
        int playerIndex(Object slot);
        /** Your inventory's own slots 0-35 (also those no screen slot shows). */
        ItemStack playerItem(int i);
        void setPlayerItem(int i, ItemStack s);
        boolean isResult(Object slot);
        /** The grid a crafting result comes from (never a target for shift-click). */
        boolean isGrid(Object slot);
        /** Furnace slots: 0 input, 1 fuel, 2 output; -1 not a furnace's. */
        int furnaceSlot(Object slot);
        boolean smelts(ItemStack s);
        boolean isFuel(ItemStack s);
        /** Armour slot (0 helmet .. 3 boots) the stack goes in, or -1. */
        int armorType(ItemStack s);
    }

    public static boolean enabled = true, shiftClick = true, craftAll = true, ctrlCraft = true, drag = true, doubleClick = true, numberKeys = true, sortInventory = true, moveAllMatching = true;
    private static boolean loaded;
    private static File lastConfigDir;

    public static void load(File configDir) {
        loaded = true;
        lastConfigDir = configDir;
        File f = new File(configDir, "inventorycontrols.properties");
        Properties p = new Properties();
        if (f.isFile()) try (FileInputStream in = new FileInputStream(f)) { p.load(in); } catch (Exception ignored) {}
        enabled = b(p, "enabled", enabled); shiftClick = b(p, "shiftClick", shiftClick); craftAll = b(p, "shiftClickCraftsAll", craftAll);
        ctrlCraft = b(p, "ctrlClickCraftsStack", ctrlCraft); drag = b(p, "dragToSpread", drag); doubleClick = b(p, "doubleClickGathers", doubleClick);
        numberKeys = b(p, "numberKeysToHotbar", numberKeys); sortInventory = b(p, "sortInventory", sortInventory); moveAllMatching = b(p, "moveAllMatching", moveAllMatching);
        save(configDir);
    }

    public static void save(File configDir) {
        if (configDir == null) configDir = lastConfigDir != null ? lastConfigDir : new File("config");
        lastConfigDir = configDir;
        File f = new File(configDir, "inventorycontrols.properties");
        Properties p = new Properties();
        p.setProperty("enabled", "" + enabled); p.setProperty("shiftClick", "" + shiftClick); p.setProperty("shiftClickCraftsAll", "" + craftAll);
        p.setProperty("ctrlClickCraftsStack", "" + ctrlCraft); p.setProperty("dragToSpread", "" + drag); p.setProperty("doubleClickGathers", "" + doubleClick);
        p.setProperty("numberKeysToHotbar", "" + numberKeys); p.setProperty("sortInventory", "" + sortInventory); p.setProperty("moveAllMatching", "" + moveAllMatching);
        if (f.getParentFile() != null) f.getParentFile().mkdirs();
        try (FileOutputStream out = new FileOutputStream(f)) { p.store(out, "Inventory Tweaks QoL controls (all on by default; enabled=false switches them all off)"); } catch (Exception ignored) {}
    }

    public static boolean toggle(File configDir) {
        if (!loaded) load(configDir);
        enabled = !enabled;
        save(configDir);
        return enabled;
    }

    public static void setEnabled(File configDir, boolean on) {
        if (!loaded) load(configDir);
        enabled = on;
        save(configDir);
    }

    private static boolean b(Properties p, String k, boolean d) { return Boolean.parseBoolean(p.getProperty(k, "" + d).trim()); }

    public static boolean on(File configDir) {
        if (!loaded) load(configDir);
        return enabled;
    }

    static boolean key(int code) { try { return org.lwjgl.input.Keyboard.isKeyDown(code); } catch (Throwable t) { return false; } }
    static boolean shift() { return key(42) || key(54); }
    static boolean ctrl() { return key(29) || key(157); }

    /** Inside the game's own click (ours don't run there). */
    private static boolean busy;
    public static boolean busy() { return busy; }
    private static void vanilla(Menu m, Object s, int button) {
        busy = true;
        try { m.vanillaClick(s, button); } finally { busy = false; }
    }

    // drag: the button held, the slots passed over
    private static int dragButton = -1;
    private static final List<Object> dragged = new ArrayList<>();
    private static long lastClick;
    private static Object lastSlot;

    /** A mouse button went down: true if handled here (the game's own click is skipped). */
    public static boolean mouseDown(Menu m, int x, int y, int button) {
        if (busy || !enabled || (button != 0 && button != 1 && button != 2)) return false;
        Object s = m.slotAt(x, y);
        if (s == null) return false;
        if (button == 2) {
            if (sortInventory && m.cursor() == null && !m.isResult(s) && !m.isGrid(s)) { sort(m, s); return true; }
            return false;
        }
        long now = System.currentTimeMillis();
        boolean dbl = button == 0 && s == lastSlot && now - lastClick < 300;
        lastClick = now; lastSlot = s;
        ItemStack cur = m.cursor(), here = m.get(s);
        if (m.isResult(s)) {
            if (cur != null || here == null) return false;
            if (button == 0 && shift() && craftAll) { craft(m, s, Integer.MAX_VALUE); return true; }
            if (button == 0 && ctrl() && ctrlCraft) { craft(m, s, m.maxSize(here)); return true; }
            return false;
        }
        if (button == 0 && shift() && ctrl() && moveAllMatching && here != null) { moveAll(m, s); return true; }
        if (button == 0 && shift() && shiftClick && here != null) { move(m, s); return true; }
        if (dbl && doubleClick && cur != null) { gather(m, cur); lastSlot = null; return true; }
        if (drag && cur != null && !shift()) {
            dragButton = button; dragged.clear(); dragged.add(s);
            return true; // placed on release (one slot: the game's own click then)
        }
        return false;
    }

    /** The mouse is over x, y (each frame): a drag passes over slots. */
    public static void mouseAt(Menu m, int x, int y) {
        if (dragButton < 0) return;
        boolean held;
        try { held = org.lwjgl.input.Mouse.isButtonDown(dragButton); } catch (Throwable t) { held = false; }
        Object s = m.slotAt(x, y);
        if (s != null && held && !dragged.contains(s) && !m.isResult(s) && fits(m, s, m.cursor())) dragged.add(s);
    }

    /** A mouse button came up: a drag ends. */
    public static void mouseUp(Menu m, int x, int y, int button) {
        if (dragButton < 0 || button != dragButton) return;
        int b = dragButton;
        dragButton = -1;
        List<Object> to = new ArrayList<>(dragged);
        dragged.clear();
        ItemStack held = m.cursor();
        if (held == null || to.isEmpty()) return;
        if (to.size() == 1) { vanilla(m, to.get(0), b); return; } // a plain click
        int each = b == 1 ? 1 : Math.max(1, held.count / to.size());
        for (Object s : to) {
            ItemStack cur = m.cursor();
            if (cur == null) break;
            ItemStack have = m.get(s);
            if (have != null && !same(have, cur)) continue;
            int n = Math.min(Math.min(each, m.limit(s, cur) - (have == null ? 0 : have.count)), cur.count);
            if (n <= 0) continue;
            if (have == null) m.set(s, m.copy(cur, n)); else { have.count += n; m.set(s, have); }
            cur.count -= n;
            if (cur.count <= 0) m.setCursor(null);
        }
    }

    /** A key in the screen: R sorts chest/inventory; number keys 1-9 swap with hotbar. True if handled. */
    public static boolean keyDown(Menu m, int code, int x, int y) {
        if (busy || !enabled) return false;
        if (code == 19 && sortInventory && m.cursor() == null) {
            Object s = m.slotAt(x, y);
            if (s != null && !m.isResult(s) && !m.isGrid(s)) { sort(m, s); return true; }
            return false;
        }
        if (!numberKeys || code < 2 || code > 10) return false;
        Object s = m.slotAt(x, y);
        if (s == null || m.isResult(s) || m.cursor() != null) return false;
        int bar = code - 2;
        if (m.playerIndex(s) == bar) return true;
        ItemStack a = m.get(s), h = m.playerItem(bar);
        if (h != null && !m.allowed(s, h)) return true;
        m.set(s, h); m.setPlayerItem(bar, a);
        return true;
    }

    // ------------------------------------------------------------------ the moves

    /** Takes the result with the game's own click and puts it in your inventory, until 'most' are made or it stops. */
    private static void craft(Menu m, Object result, int most) {
        ItemStack first = m.copy(m.get(result), m.get(result).count);
        int made = 0;
        for (int i = 0; i < 640 && made < most; i++) {
            ItemStack r = m.get(result);
            if (r == null || !same(r, first) || made + r.count > most && made > 0) break;
            if (!room(m, r)) break;
            vanilla(m, result, 0); // the game takes it into your hand and uses up the grid
            ItemStack got = m.cursor();
            if (got == null) break;
            made += got.count;
            intoPlayer(m, got);
            m.setCursor(got.count > 0 ? got : null);
            if (got.count > 0) break; // no room left: it stays in your hand
        }
    }

    /** Ctrl+Shift-click: moves all matching stacks of the clicked item from the same side across. */
    private static void moveAll(Menu m, Object from) {
        ItemStack ref = m.get(from);
        if (ref == null) return;
        ItemStack target = m.copy(ref, 1);
        boolean fromPlayer = m.playerIndex(from) >= 0;
        List<Object> sources = new ArrayList<>();
        for (Object s : m.slots()) {
            if (m.isResult(s) || m.isGrid(s)) continue;
            if ((m.playerIndex(s) >= 0) != fromPlayer) continue;
            if (fromPlayer && m.playerIndex(s) >= 36) continue;
            ItemStack st = m.get(s);
            if (st != null && same(st, target)) sources.add(s);
        }
        for (Object s : sources) {
            if (m.get(s) != null) move(m, s);
        }
    }

    /** Middle-click or R: merges partial stacks and sorts the hovered container or main player inventory (hotbar-safe). */
    private static void sort(Menu m, Object hovered) {
        boolean isPlayer = m.playerIndex(hovered) >= 0;
        if (!isPlayer && m.furnaceSlot(hovered) >= 0) return;
        List<Object> group = new ArrayList<>();
        for (Object s : m.slots()) {
            if (m.isResult(s) || m.isGrid(s)) continue;
            int pi = m.playerIndex(s);
            if (isPlayer) {
                if (pi >= 9 && pi < 36) group.add(s);
            } else {
                if (pi < 0 && m.furnaceSlot(s) < 0) group.add(s);
            }
        }
        if (group.size() < 2) return;
        List<ItemStack> items = new ArrayList<>();
        for (Object s : group) {
            ItemStack st = m.get(s);
            if (st == null || st.count <= 0) continue;
            ItemStack rem = m.copy(st, st.count);
            int max = m.limit(s, rem);
            for (ItemStack existing : items) {
                if (rem.count <= 0) break;
                if (same(existing, rem) && existing.count < max) {
                    int add = Math.min(max - existing.count, rem.count);
                    existing.count += add;
                    rem.count -= add;
                }
            }
            while (rem.count > 0) {
                int take = Math.min(max, rem.count);
                items.add(m.copy(rem, take));
                rem.count -= take;
            }
        }
        items.sort((a, b) -> {
            int c = Integer.compare(a.itemId, b.itemId);
            if (c != 0) return c;
            c = Integer.compare(a.getDamage(), b.getDamage());
            if (c != 0) return c;
            return Integer.compare(b.count, a.count);
        });
        for (int i = 0; i < group.size(); i++) {
            m.set(group.get(i), i < items.size() ? items.get(i) : null);
        }
    }

    /** Shift-click on a stack: to the other side of the screen. */
    private static void move(Menu m, Object from) {
        ItemStack st = m.get(from);
        int mine = m.playerIndex(from);
        List<Object> to = new ArrayList<>();
        if (mine >= 0) {
            if (m.armorType(st) >= 0 && mine < 36)
                for (Object s : m.slots()) if (m.playerIndex(s) >= 36 && m.get(s) == null && m.allowed(s, st)) { to.add(s); break; }
            if (to.isEmpty()) {
                boolean furnace = false, container = false;
                for (Object s : m.slots()) {
                    int f = m.furnaceSlot(s);
                    if (f >= 0) { furnace = true; if ((f == 0 && m.smelts(st)) || (f == 1 && m.isFuel(st) && !m.smelts(st))) to.add(s); }
                    else if (m.playerIndex(s) < 0 && !m.isResult(s) && !m.isGrid(s)) { container = true; to.add(s); }
                }
                if (!furnace && !container) // your own screen or a crafting table: hotbar and the rest swap
                    for (Object s : m.slots()) { int k = m.playerIndex(s); if (k >= 0 && k < 36 && (mine < 9 ? k >= 9 : k < 9)) to.add(s); }
            }
        } else {
            for (int pass = 0; pass < 2; pass++) // the rest of your inventory, then the hotbar
                for (Object s : m.slots()) { int k = m.playerIndex(s); if (k >= 0 && k < 36 && (pass == 0 ? k >= 9 : k < 9)) to.add(s); }
        }
        int before = st.count;
        put(m, st, to);
        if (st.count != before) m.set(from, st.count > 0 ? st : null);
    }

    /** Gathers this item from the screen's slots (not results) into the hand, up to a full stack. */
    private static void gather(Menu m, ItemStack hand) {
        int max = m.maxSize(hand);
        for (int pass = 0; pass < 2 && hand.count < max; pass++) // part stacks first, then full ones
            for (Object s : m.slots()) {
                ItemStack st = m.get(s);
                if (st == null || m.isResult(s) || !same(st, hand) || (pass == 0) == (st.count >= m.maxSize(st))) continue;
                int n = Math.min(max - hand.count, st.count);
                hand.count += n; st.count -= n;
                m.set(s, st.count > 0 ? st : null);
                if (hand.count >= max) break;
            }
        m.setCursor(hand);
    }

    /** Into these slots: onto the same item first, then empty ones. */
    private static void put(Menu m, ItemStack st, List<Object> to) {
        for (int pass = 0; pass < 2 && st.count > 0; pass++)
            for (Object s : to) {
                ItemStack have = m.get(s);
                if (pass == 0 ? (have == null || !same(have, st)) : have != null) continue;
                if (!m.allowed(s, st)) continue;
                int n = Math.min(m.limit(s, st) - (have == null ? 0 : have.count), st.count);
                if (n <= 0) continue;
                if (have == null) m.set(s, m.copy(st, n)); else { have.count += n; m.set(s, have); }
                st.count -= n;
                if (st.count <= 0) break;
            }
    }

    /** Into your inventory: onto the same item, then empty slots (the rest of the inventory, then the hotbar). */
    private static void intoPlayer(Menu m, ItemStack st) {
        int max = m.maxSize(st);
        for (int pass = 0; pass < 2 && st.count > 0; pass++)
            for (int k = 0; k < 36 && st.count > 0; k++) {
                int i = (k + 9) % 36;
                ItemStack have = m.playerItem(i);
                if (pass == 0 ? (have == null || !same(have, st)) : have != null) continue;
                int n = Math.min(max - (have == null ? 0 : have.count), st.count);
                if (n <= 0) continue;
                if (have == null) m.setPlayerItem(i, m.copy(st, n)); else { have.count += n; m.setPlayerItem(i, have); }
                st.count -= n;
            }
    }

    private static boolean room(Menu m, ItemStack st) {
        int left = st.count, max = m.maxSize(st);
        for (int i = 0; i < 36 && left > 0; i++) {
            ItemStack have = m.playerItem(i);
            if (have == null) left -= max;
            else if (same(have, st)) left -= max - have.count;
        }
        return left <= 0;
    }

    private static boolean fits(Menu m, Object s, ItemStack st) {
        if (st == null || !m.allowed(s, st)) return false;
        ItemStack have = m.get(s);
        return have == null || (same(have, st) && have.count < m.limit(s, st));
    }

    static boolean same(ItemStack a, ItemStack b) { return a != null && b != null && a.itemId == b.itemId && a.getDamage() == b.getDamage(); }

    /** The mouse button a drag is held with (-1: no drag). */
    public static int dragButton() { return dragButton; }

    /** For the test: the drag in progress. */
    public static int dragging() { return dragButton < 0 ? 0 : dragged.size(); }
}
