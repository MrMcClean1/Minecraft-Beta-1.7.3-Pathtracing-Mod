package com.mrmcclean.betapt.bots.mixin;

import com.mrmcclean.betapt.bots.ChatWrap;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.Screen;
import org.lwjgl.input.Keyboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * The chat box takes a long line (a full order to a bot: up to ChatWrap.MAX_TYPED characters in single player; a
 * server takes the game's own 100) and shows it on as many lines as it needs, growing upward, instead of running
 * off the right edge.
 */
@Mixin(ChatScreen.class)
public abstract class ChatScreenMixin extends Screen implements ChatWrap.Keys {
    @Shadow protected String text;
    @Shadow private int focusedTicks;

    @Override public void classicbots$type(char c, int key) { this.keyPressed(c, key); }
    @Override public String classicbots$text() { String m = ChatWrap.mojangFixText(max()); return m != null ? m : this.text; }

    private int max() { return this.minecraft.world != null && this.minecraft.world.isRemote ? 100 : ChatWrap.MAX_TYPED; }

    @Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
    private void classicbots$longer(char c, int key, CallbackInfo ci) {
        if (key == Keyboard.KEY_ESCAPE || key == Keyboard.KEY_RETURN || key == Keyboard.KEY_BACK) return;
        int max = max();
        if (ChatWrap.mojangFixText(max) != null) return; // MojangFix's own edit box takes the keys (room made for max)
        if (this.text.length() >= 100 && this.text.length() < max && c >= ' ' && c < 127) { this.text = this.text + c; ci.cancel(); }
    }

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void classicbots$wrapped(int mouseX, int mouseY, float delta, CallbackInfo ci) {
        String m = ChatWrap.mojangFixText(max()), shown = m != null ? m : this.text;
        List<String> l = ChatWrap.wrap(this.textRenderer::getWidth, "> " + shown + (this.focusedTicks / 6 % 2 == 0 ? "_" : ""), this.width - 8);
        int top = this.height - 2 - 12 * l.size();
        this.fill(2, top, this.width - 2, this.height - 2, Integer.MIN_VALUE);
        for (int i = 0; i < l.size(); i++) this.drawTextWithShadow(this.textRenderer, l.get(i), 4, top + 2 + 12 * i, 14737632);
        ChatWrap.typedLines = l.size();
        if (ChatWrap.grabTo != null) ChatWrap.grab(this.minecraft.displayWidth, this.minecraft.displayHeight);
        ci.cancel();
    }
}
