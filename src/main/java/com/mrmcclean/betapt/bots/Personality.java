package com.mrmcclean.betapt.bots;

/**
 * Deterministic personality and survival playstyle per bot (derived from its name).
 * Gives each independent bot distinct priorities, building preferences, trade habits, and planner traits.
 */
public final class Personality {
    public enum Archetype {
        ARCHITECT("architect", "loves designing bases, houses, barns, towers, paths and walls",
                new String[]{"hut", "house", "barn", "watchtower", "greenhouse", "wall", "tower", "castle"}),
        MINER("miner", "loves deep branch mining, lighting tunnels, smelting ores and crafting armour",
                new String[]{"hut", "watchtower", "house", "tower", "wall", "house", "barn", "castle"}),
        FARMER("farmer", "loves wheat farming, greenhouses, barns, baking bread and trading food",
                new String[]{"hut", "barn", "greenhouse", "house", "wall", "house", "watchtower", "castle"}),
        EXPLORER("explorer", "loves scouting distant terrain, bridging rivers, mapping caves and building outposts",
                new String[]{"hut", "watchtower", "house", "barn", "tower", "wall", "greenhouse", "castle"}),
        TINKERER("tinkerer", "loves furnaces, smelting, crafting gear and running modded machines at base",
                new String[]{"hut", "house", "greenhouse", "tower", "barn", "wall", "watchtower", "castle"});

        public final String label, trait;
        public final String[] buildOrder;
        Archetype(String label, String trait, String[] buildOrder) {
            this.label = label; this.trait = trait; this.buildOrder = buildOrder;
        }
    }

    public final Archetype archetype;

    private Personality(Archetype archetype) { this.archetype = archetype; }

    public static Personality forName(String name) {
        int h = name == null ? 0 : Math.abs(name.toLowerCase(java.util.Locale.ROOT).hashCode());
        Archetype[] all = Archetype.values();
        return new Personality(all[h % all.length]);
    }

    public String nextBuildKind(int builtCount) {
        String[] order = archetype.buildOrder;
        return order[Math.min(Math.max(0, builtCount), order.length - 1)];
    }

    /** Picks a routine slot weighted toward this bot's playstyle while still covering all survival jobs. */
    public int pickRoutineSlot(int step) {
        int base = step % 8;
        if (base == 7) {
            switch (archetype) {
                case ARCHITECT: return 3; // extra base building
                case MINER: return 0;     // extra deep mining
                case FARMER: return 2;    // extra farming/food
                case EXPLORER: return 6;  // extra exploring
                case TINKERER: return 4;  // extra smelting/machines/mods
            }
        }
        return base;
    }

    /** What surplus item ID this bot prefers to offer in trades (bread, iron, coal, cobble, wood). */
    public int[] preferredOffers() {
        switch (archetype) {
            case FARMER: return new int[]{297, 296, 320, 17, 4};
            case MINER: return new int[]{265, 263, 4, 266, 17};
            case ARCHITECT: return new int[]{4, 5, 17, 20, 50};
            case TINKERER: return new int[]{265, 50, 263, 331, 4};
            default: return new int[]{263, 17, 4, 297, 265};
        }
    }
}
