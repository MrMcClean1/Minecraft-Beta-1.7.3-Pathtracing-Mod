package com.mrmcclean.betapt.inv;

import net.minecraft.block.Block;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.FurnaceBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * The modern inventory controls, tried in Beta's own screens (InvControls). Armed by the file
 * .minecraft/inventorycontrols-test/run (used up when read); writes inventorycontrols-test/report.txt and quits.
 * Keys and mouse buttons are held the way LWJGL reads them; clicks go through the screen's own mouseClicked.
 */
public final class InvTest {
    private InvTest() {}

    private static final File DIR = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("inventorycontrols-test").toFile();
    public static final boolean ON = arm();
    private static boolean arm() { File f = new File(DIR, "run"); return f.isFile() && f.delete(); }

    private static int step, wait, passed, failed;
    private static final StringBuilder report = new StringBuilder();
    static final int LOG = 17, PLANKS = 5, COBBLE = 4, IRON_ORE = 15, COAL = 263, HELMET = 306;

    private static void check(boolean ok, String s) {
        if (ok) passed++; else failed++;
        String line = (ok ? "PASS " : "FAIL ") + s;
        report.append(line).append('\n');
        System.out.println("INVTEST " + line);
    }

    static void hold(String field, int index, boolean down) {
        try {
            Class<?> c = field.equals("keyDownBuffer") ? org.lwjgl.input.Keyboard.class : org.lwjgl.input.Mouse.class;
            java.lang.reflect.Field f = c.getDeclaredField(field);
            f.setAccessible(true);
            ((ByteBuffer) f.get(null)).put(index, (byte) (down ? 1 : 0));
        } catch (Throwable t) { check(false, "couldn't hold " + field + " " + index + ": " + t); }
    }
    static void key(int code, boolean down) { hold("keyDownBuffer", code, down); }

    private static InvControls.Menu menu(Minecraft mc) { return mc.currentScreen instanceof InvControls.Menu m ? m : null; }

    /** A click as the mouse gives it: through the screen's own mouseClicked (and so the controls). */
    private static void click(Minecraft mc, Object slot, int button) {
        int[] at = menu(mc).slotPos(slot);
        ((com.mrmcclean.betapt.mixin.ScreenClickInvoker) mc.currentScreen).betapt$mouseClicked(at[0], at[1], button);
    }

    private static Object find(InvControls.Menu m, java.util.function.Predicate<Object> p) { for (Object s : m.slots()) if (p.test(s)) return s; return null; }

    static int count(InvControls.Menu m, int id) {
        int n = 0;
        for (int i = 0; i < 36; i++) { ItemStack s = m.playerItem(i); if (s != null && s.itemId == id) n += s.count; }
        if (m.cursor() != null && m.cursor().itemId == id) n += m.cursor().count;
        return n;
    }
    static int count(Inventory inv, int id) {
        int n = 0;
        for (int i = 0; i < inv.size(); i++) { ItemStack s = inv.getStack(i); if (s != null && s.itemId == id) n += s.count; }
        return n;
    }

    private static void clear(PlayerInventory inv) {
        for (int i = 0; i < inv.main.length; i++) inv.main[i] = null;
        for (int i = 0; i < inv.armor.length; i++) inv.armor[i] = null;
        inv.setCursorStack(null);
    }

    private static int[] spot(PlayerEntity p, int dx) { return new int[]{(int) Math.floor(p.x) + dx, (int) Math.floor(p.y) + 1, (int) Math.floor(p.z)}; }

    private static void craftCheck(Minecraft mc, int keyCode, String how, int wantPlanks, int wantLeft) {
        InvControls.Menu m = menu(mc);
        if (m == null) { check(false, how + ": the crafting table's screen isn't open (" + mc.currentScreen + ")"); return; }
        Object grid = find(m, m::isGrid), result = find(m, m::isResult);
        if (grid == null || result == null) { check(false, how + ": no grid or result slot"); return; }
        m.set(grid, new ItemStack(LOG, 20, 0));
        if (m.get(result) == null) { check(false, how + ": no planks in the result for the logs"); m.set(grid, null); return; }
        if (keyCode > 0) key(keyCode, true);
        try { click(mc, result, 0); } finally { if (keyCode > 0) key(keyCode, false); }
        int planks = count(m, PLANKS), left = m.get(grid) == null ? 0 : m.get(grid).count;
        check(planks == wantPlanks && left == wantLeft, how + ": " + planks + " planks made (want " + wantPlanks + "), " + left + " logs left in the grid (want " + wantLeft + ")");
        m.set(grid, null);
        clear(mc.player.inventory);
    }

    private static ChestBlockEntity chest;
    private static FurnaceBlockEntity furnace;

    public static void tick(Minecraft mc) {
        wait++;
        if (step == 0) {
            String sc = mc.currentScreen == null ? "" : mc.currentScreen.getClass().getName().toLowerCase();
            if (!(mc.currentScreen instanceof net.minecraft.client.gui.screen.TitleScreen) && !sc.contains("title") && !sc.contains("mainmenu")) return;
            if (wait < 40) return;
            try { com.mrmcclean.betapt.bots.TestQuiet.mute(mc.options); } catch (Throwable ignored) {}
            mc.interactionManager = new net.minecraft.client.SingleplayerInteractionManager(mc);
            mc.startGame("InvTest" + (System.currentTimeMillis() / 1000 % 100000), "InvTest", 4242L);
            step++; wait = 0;
            return;
        }
        PlayerEntity p = mc.player;
        if (p == null || mc.world == null) return;
        if (mc.currentScreen instanceof net.minecraft.client.gui.screen.GameMenuScreen) mc.setScreen(null);
        PlayerInventory inv = p.inventory;
        try {
            switch (step) {
                case 1 -> { if (wait > 100) { clear(inv); int[] s = spot(p, 1); mc.world.setBlock(s[0], s[1], s[2], Block.CRAFTING_TABLE.id); p.openCraftingScreen(s[0], s[1], s[2]); next(); } }
                case 2 -> { if (wait > 3) { craftCheck(mc, 42, "shift-click on the crafting result", 80, 0); next(); } }
                case 3 -> { if (wait > 3) { craftCheck(mc, 29, "ctrl-click on the crafting result", 64, 4); next(); } }
                case 4 -> { if (wait > 3) { InvControls.enabled = false; craftCheck(mc, 42, "switched off (enabled=false): Beta's own shift-click on the result", 4, 19); InvControls.enabled = true; mc.setScreen(null); next(); } }
                case 5 -> { if (wait > 3) { clear(inv); inv.main[4] = new ItemStack(LOG, 20, 0); int[] s = spot(p, -1); mc.world.setBlock(s[0], s[1], s[2], Block.CHEST.id); chest = (ChestBlockEntity) mc.world.getBlockEntity(s[0], s[1], s[2]); p.openChestScreen(chest); next(); } }
                case 6 -> {
                    if (wait < 4) return;
                    InvControls.Menu m = menu(mc);
                    Object hot = find(m, s -> m.playerIndex(s) == 4);
                    key(42, true); try { click(mc, hot, 0); } finally { key(42, false); }
                    check(count(chest, LOG) == 20 && count(m, LOG) == 0, "shift-click puts 20 logs into a chest (" + count(chest, LOG) + " in, " + count(m, LOG) + " left)");
                    Object in = find(m, s -> m.playerIndex(s) < 0 && m.get(s) != null);
                    if (in != null) { key(42, true); try { click(mc, in, 0); } finally { key(42, false); } }
                    check(count(chest, LOG) == 0 && count(m, LOG) == 20, "and shift-click takes them back out (" + count(m, LOG) + " with you)");
                    mc.setScreen(null); next();
                }
                case 7 -> { if (wait > 3) { clear(inv); inv.main[3] = new ItemStack(IRON_ORE, 20, 0); inv.main[5] = new ItemStack(COAL, 10, 0); int[] s = spot(p, 2); mc.world.setBlock(s[0], s[1], s[2], Block.FURNACE.id); furnace = (FurnaceBlockEntity) mc.world.getBlockEntity(s[0], s[1], s[2]); p.openFurnaceScreen(furnace); next(); } }
                case 8 -> {
                    if (wait < 4) return;
                    InvControls.Menu m = menu(mc);
                    for (int id : new int[]{3, 5}) { Object s = find(m, q -> m.playerIndex(q) == id); key(42, true); try { click(mc, s, 0); } finally { key(42, false); } }
                    ItemStack a = furnace.getStack(0), b = furnace.getStack(1);
                    check(a != null && a.itemId == IRON_ORE && a.count == 20 && b != null && b.itemId == COAL && b.count == 10,
                            "shift-click into a furnace: iron ore to be smelted (" + (a == null ? "none" : a.itemId + " x" + a.count) + "), coal as fuel (" + (b == null ? "none" : b.itemId + " x" + b.count) + ")");
                    mc.setScreen(null); next();
                }
                case 9 -> {
                    if (wait < 4) return;
                    clear(inv);
                    inv.main[2] = new ItemStack(COBBLE, 30, 0); inv.main[20] = new ItemStack(COBBLE, 5, 0); inv.main[6] = new ItemStack(HELMET, 1, 0);
                    mc.setScreen(new InventoryScreen(p));
                    next();
                }
                case 10 -> {
                    if (wait < 4) return;
                    InvControls.Menu m = menu(mc);
                    key(42, true);
                    try { click(mc, find(m, s -> m.playerIndex(s) == 2), 0); click(mc, find(m, s -> m.playerIndex(s) == 6), 0); }
                    finally { key(42, false); }
                    int main = 0; for (int i = 9; i < 36; i++) if (inv.main[i] != null && inv.main[i].itemId == COBBLE) main += inv.main[i].count;
                    check(inv.main[2] == null && main == 35, "shift-click moves a hotbar stack into the rest of your inventory (" + main + " cobblestone there)");
                    boolean worn = false; for (ItemStack s : inv.armor) if (s != null && s.itemId == HELMET) worn = true;
                    check(worn && inv.main[6] == null, "shift-click puts a helmet on");
                    Object five = find(m, s -> m.playerIndex(s) >= 9 && m.playerIndex(s) < 36 && m.get(s) != null && m.get(s).itemId == COBBLE);
                    int[] at = m.slotPos(five);
                    InvControls.keyDown(m, 2, at[0], at[1]);
                    check(inv.main[0] != null && inv.main[0].itemId == COBBLE, "key 1 over a stack moves it to the first hotbar slot");
                    next();
                }
                case 11 -> {
                    if (wait < 3) return;
                    InvControls.Menu m = menu(mc);
                    clear(inv);
                    List<Object> three = new ArrayList<>();
                    for (Object s : m.slots()) if (m.playerIndex(s) >= 9 && m.playerIndex(s) < 12) three.add(s);
                    m.setCursor(new ItemStack(COBBLE, 30, 0));
                    hold("buttons", 0, true);
                    click(mc, three.get(0), 0);
                    for (Object s : three) { int[] at = m.slotPos(s); InvControls.mouseAt(m, at[0], at[1]); }
                    hold("buttons", 0, false);
                    int[] end = m.slotPos(three.get(2));
                    InvControls.mouseUp(m, end[0], end[1], 0);
                    String got = sz(m.get(three.get(0))) + "/" + sz(m.get(three.get(1))) + "/" + sz(m.get(three.get(2)));
                    check(m.cursor() == null && got.equals("10/10/10"), "left-click + drag spreads 30 cobblestone over 3 slots (" + got + ")");
                    click(mc, three.get(0), 0);
                    click(mc, three.get(0), 0);
                    int inHand = m.cursor() == null ? 0 : m.cursor().count;
                    check(inHand == 30, "double-click gathers them back into your hand (" + inHand + ")");
                    m.setCursor(null);
                    mc.setScreen(null);
                    next();
                }
                case 12 -> {
                    String head = "Inventory controls test (Beta): " + passed + " passed, " + failed + " failed\n";
                    DIR.mkdirs();
                    Files.writeString(new File(DIR, "report.txt").toPath(), head + report);
                    System.out.println("INVTEST Done: " + passed + " passed, " + failed + " failed");
                    next();
                }
                case 13 -> { if (wait > 20) mc.scheduleStop(); }
                default -> {}
            }
        } catch (Throwable t) {
            check(false, "step " + step + " threw " + t);
            t.printStackTrace();
            next();
        }
    }

    private static String sz(ItemStack s) { return s == null ? "-" : "" + s.count; }
    private static void next() { step++; wait = 0; }
}
