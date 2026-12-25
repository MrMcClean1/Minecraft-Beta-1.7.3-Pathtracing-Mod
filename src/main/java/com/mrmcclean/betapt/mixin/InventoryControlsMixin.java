package com.mrmcclean.betapt.mixin;

import com.mrmcclean.betapt.inv.InvControls;
import net.minecraft.block.entity.FurnaceBlockEntity;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.inventory.CraftingInventory;
import net.minecraft.item.ArmorItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.recipe.SmeltingRecipeManager;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.CraftingResultSlot;
import net.minecraft.screen.slot.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Modern inventory controls in Beta's inventory screens (InvControls; config/inventorycontrols.properties), single
 * player. Off on a server (items moved here wouldn't reach it) and where InventoryTweaks StationAPI is installed
 * (the modpack: it does the same there, on servers too).
 */
@Mixin(HandledScreen.class)
public abstract class InventoryControlsMixin extends Screen implements InvControls.Menu {
    @Shadow protected int backgroundWidth;
    @Shadow protected int backgroundHeight;
    @Shadow public ScreenHandler handler;
    @Shadow private Slot getSlotAt(int x, int y) { return null; }

    private int betapt$mx, betapt$my;
    private static Boolean betapt$other;

    private boolean betapt$on() {
        if (betapt$other == null) betapt$other = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("inventorytweaks");
        if (betapt$other || minecraft == null || minecraft.world == null || minecraft.world.isRemote) return false;
        return InvControls.on(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().toFile());
    }

    @Inject(method = "mouseClicked", at = @At("HEAD"), cancellable = true)
    private void betapt$click(int x, int y, int button, CallbackInfo ci) {
        if (betapt$on() && InvControls.mouseDown(this, x, y, button)) { ci.cancel(); return; }
        // SMP packet-safe Ctrl+Shift+Click move-all-matching for standalone Beta 1.7.3 multiplayer
        if (button == 0 && !Boolean.TRUE.equals(betapt$other) && minecraft != null && minecraft.world != null
                && minecraft.world.isRemote && InvControls.on(net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().toFile())
                && InvControls.moveAllMatching && !InvControls.busy()) {
            boolean sh = org.lwjgl.input.Keyboard.isKeyDown(42) || org.lwjgl.input.Keyboard.isKeyDown(54);
            boolean ct = org.lwjgl.input.Keyboard.isKeyDown(29) || org.lwjgl.input.Keyboard.isKeyDown(157);
            if (sh && ct) {
                Slot hovered = getSlotAt(x, y);
                if (hovered != null && hovered.getStack() != null && !isResult(hovered) && !isGrid(hovered)) {
                    ItemStack ref = hovered.getStack();
                    int refId = ref.itemId, refDmg = ref.getDamage();
                    boolean fromPlayer = playerIndex(hovered) >= 0;
                    for (Object o : handler.slots) {
                        Slot s = (Slot) o;
                        if (isResult(s) || isGrid(s)) continue;
                        if ((playerIndex(s) >= 0) != fromPlayer) continue;
                        if (fromPlayer && playerIndex(s) >= 36) continue;
                        ItemStack st = s.getStack();
                        if (st != null && st.itemId == refId && st.getDamage() == refDmg) {
                            minecraft.interactionManager.clickSlot(handler.syncId, s.id, 0, true, minecraft.player);
                        }
                    }
                    ci.cancel();
                }
            }
        }
    }

    @Inject(method = "mouseReleased", at = @At("HEAD"))
    private void betapt$release(int x, int y, int button, CallbackInfo ci) {
        if (betapt$on()) InvControls.mouseUp(this, x, y, button);
    }

    @Inject(method = "render", at = @At("HEAD"))
    private void betapt$render(int x, int y, float delta, CallbackInfo ci) {
        betapt$mx = x; betapt$my = y;
        if (betapt$on()) InvControls.mouseAt(this, x, y);
    }

    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void betapt$key(char c, int code, CallbackInfo ci) {
        if (betapt$on() && InvControls.keyDown(this, code, betapt$mx, betapt$my)) ci.cancel();
    }

    private PlayerInventory betapt$inv() { return minecraft.player.inventory; }

    @Override public List<?> slots() { return handler.slots; }
    @Override public Object slotAt(int x, int y) { return getSlotAt(x, y); }
    @Override public int[] slotPos(Object slot) {
        Slot s = (Slot) slot;
        return new int[]{(width - backgroundWidth) / 2 + s.x + 8, (height - backgroundHeight) / 2 + s.y + 8};
    }
    @Override public void vanillaClick(Object slot, int button) {
        minecraft.interactionManager.clickSlot(handler.syncId, ((Slot) slot).id, button, false, minecraft.player);
    }
    @Override public ItemStack cursor() { return betapt$inv().getCursorStack(); }
    @Override public void setCursor(ItemStack s) { betapt$inv().setCursorStack(s); }
    @Override public ItemStack get(Object slot) { return ((Slot) slot).getStack(); }
    @Override public void set(Object slot, ItemStack s) { ((Slot) slot).setStack(s); }
    @Override public boolean allowed(Object slot, ItemStack s) { return ((Slot) slot).canInsert(s); }
    @Override public int limit(Object slot, ItemStack s) { return Math.min(s.getMaxCount(), ((Slot) slot).getMaxItemCount()); }
    @Override public int maxSize(ItemStack s) { return s.getMaxCount(); }
    @Override public ItemStack copy(ItemStack s, int size) { ItemStack c = s.copy(); c.count = size; return c; }
    @Override public int playerIndex(Object slot) { Slot s = (Slot) slot; return ((SlotInvAccessor) s).betapt$inventory() == betapt$inv() ? ((SlotInvAccessor) s).betapt$index() : -1; }
    @Override public ItemStack playerItem(int i) { return betapt$inv().getStack(i); }
    @Override public void setPlayerItem(int i, ItemStack s) { betapt$inv().setStack(i, s); }
    @Override public boolean isResult(Object slot) { Slot s = (Slot) slot; return s instanceof CraftingResultSlot || (((SlotInvAccessor) s).betapt$inventory() instanceof FurnaceBlockEntity && ((SlotInvAccessor) s).betapt$index() == 2); }
    @Override public boolean isGrid(Object slot) { return ((SlotInvAccessor) slot).betapt$inventory() instanceof CraftingInventory; }
    @Override public int furnaceSlot(Object slot) { Slot s = (Slot) slot; return ((SlotInvAccessor) s).betapt$inventory() instanceof FurnaceBlockEntity ? ((SlotInvAccessor) s).betapt$index() : -1; }
    @Override public boolean smelts(ItemStack s) { return SmeltingRecipeManager.getInstance().craft(s.itemId) != null; }
    @Override public boolean isFuel(ItemStack s) {
        for (Object o : handler.slots) if (((SlotInvAccessor) o).betapt$inventory() instanceof FurnaceBlockEntity f) return ((FurnaceFuelInvoker) f).betapt$getFuelTime(s) > 0;
        return false;
    }
    @Override public int armorType(ItemStack s) {
        Item i = s.itemId >= 0 && s.itemId < Item.ITEMS.length ? Item.ITEMS[s.itemId] : null;
        return i instanceof ArmorItem a ? a.equipmentSlot : -1;
    }
}
