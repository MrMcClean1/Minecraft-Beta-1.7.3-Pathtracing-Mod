package com.mrmcclean.betapt.bots;

import net.minecraft.client.render.entity.UndeadEntityRenderer;
import net.minecraft.client.render.entity.model.BipedEntityModel;
import net.minecraft.entity.LivingEntity;

/** A bot looks like a player (the default skin, holding its tool) with its name over its head. */
public class BotRenderer extends UndeadEntityRenderer {
    public BotRenderer() { super(new BipedEntityModel(), 0.5F); }

    /** Names drawn so far (the bot test checks the switch with it). */
    public static int tagsDrawn;

    @Override
    protected void renderNameTag(LivingEntity e, double x, double y, double z) {
        if (e instanceof BotEntity && BotConfig.nametags) { this.renderNameTag(e, ((BotEntity) e).botName(), x, y, z, 64); tagsDrawn++; } // nametags=true by default
    }
}
