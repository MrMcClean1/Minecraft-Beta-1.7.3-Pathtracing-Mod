package com.mrmcclean.betapt.bots;

import java.util.*;

/**
 * High-level LLM cognitive planner and custom blueprint designer (inspired by Voyager and Mindcraft).
 * Runs asynchronously via {@link Model#askRaw} when a local Ollama/OpenAI server is reachable; falls back cleanly
 * with zero latency when no model server is running.
 */
public final class ModelPlanner {
    private ModelPlanner() {}

    static final class Plan {
        final String action, arg, reason;
        final Blueprint customPlan;
        final long until;
        Plan(String action, String arg, String reason, Blueprint customPlan, long until) {
            this.action = action; this.arg = arg; this.reason = reason; this.customPlan = customPlan; this.until = until;
        }
    }

    private static final Map<String, Plan> ready = new HashMap<>();
    private static final Map<String, Long> nextAskAt = new HashMap<>();
    private static final Set<String> inflight = new HashSet<>();

    private static final String PLAN_SYS =
            "You are the survival brain of an independent Minecraft player bot. "
          + "Pick ONE next goal based on state, personality, time of day, and recent failures. "
          + "Reply in exactly one line: ACTION: <cmd> | REASON: <short reason>. "
          + "Valid <cmd>: mine, wood, farm, hunt, smelt, trade, explore, organize, shelter, "
          + "build hut, build house, build barn, build greenhouse, build watchtower, build tower, build wall, build castle, custombuild.";

    private static final String BP_SYS =
            "Design a compact Minecraft survival building as ASCII layers from bottom (y=0) to roof. "
          + "Use 5x5 or 7x7 rows, 4 layers tall. Characters: '.' air, '#' cobblestone, '=' planks, '|' log. "
          + "Leave interior hollow '.' and front center open. Format:\n"
          + "NAME: <short name>\nLAYER 0:\n<rows>\nLAYER 1:\n<rows>\nLAYER 2:\n<rows>\nLAYER 3:\n<rows>";

    /** Returns a pending LLM plan if ready and fresh, else triggers a background ask (rate-limited) and returns null. */
    static Plan pollOrAsk(String botName, Personality personality, String stateSummary, boolean allowCustomBuild) {
        if (!Model.ready() || botName == null) return null;
        long now = System.currentTimeMillis();
        Plan p = ready.remove(botName);
        if (p != null && p.until > now) return p;
        Long next = nextAskAt.get(botName);
        if (inflight.contains(botName) || (next != null && now < next)) return null;
        nextAskAt.put(botName, now + 45000L);
        inflight.add(botName);
        String user = "Bot: " + botName + " (" + personality.archetype.label + ", " + personality.archetype.trait + ").\n"
                + stateSummary + "\nPick the smartest next action.";
        Model.askRaw(PLAN_SYS, user, 80, ans -> {
            inflight.remove(botName);
            Plan parsed = parsePlan(ans, now + 90000L);
            if (parsed == null) return;
            if ("custombuild".equals(parsed.action) && allowCustomBuild) {
                requestCustomBlueprint(botName, personality, parsed.reason);
            } else {
                ready.put(botName, parsed);
            }
        }, () -> inflight.remove(botName));
        return null;
    }

    private static void requestCustomBlueprint(String botName, Personality personality, String reason) {
        if (inflight.contains(botName)) return;
        inflight.add(botName);
        String user = "Design a neat small " + personality.archetype.label + " survival building (5x5, 4 layers tall) for " + botName + ".";
        Model.askRaw(BP_SYS, user, 360, ans -> {
            inflight.remove(botName);
            Blueprint bp = parseBlueprint(ans);
            if (bp != null) {
                ready.put(botName, new Plan("custombuild", bp.name, reason, bp, System.currentTimeMillis() + 120000L));
            }
        }, () -> inflight.remove(botName));
    }

    static Plan parsePlan(String raw, long until) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String line = raw.replace('\r', '\n').split("\n")[0].trim();
        String low = line.toLowerCase(Locale.ROOT);
        int ai = low.indexOf("action:");
        if (ai >= 0) line = line.substring(ai + 7).trim();
        String reason = "";
        int ri = line.toLowerCase(Locale.ROOT).indexOf("| reason:");
        if (ri >= 0) {
            reason = line.substring(ri + 9).trim();
            line = line.substring(0, ri).trim();
        } else {
            int pipe = line.indexOf('|');
            if (pipe >= 0) { reason = line.substring(pipe + 1).trim(); line = line.substring(0, pipe).trim(); }
        }
        String[] parts = line.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", "").trim().split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) return null;
        String act = parts[0];
        String arg = parts.length > 1 ? parts[1] : "";
        return new Plan(act, arg, reason, null, until);
    }

    static Blueprint parseBlueprint(String raw) {
        if (raw == null) return null;
        String name = "custom hut";
        List<String[]> layers = new ArrayList<>();
        List<String> cur = null;
        for (String line : raw.replace('\r', '\n').split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("```")) continue;
            if (t.toUpperCase(Locale.ROOT).startsWith("NAME:")) {
                name = t.substring(5).trim();
                continue;
            }
            if (t.toUpperCase(Locale.ROOT).startsWith("LAYER")) {
                if (cur != null && !cur.isEmpty()) layers.add(cur.toArray(new String[0]));
                cur = new ArrayList<>();
                continue;
            }
            String row = t.replaceAll("[^.#=|]", "");
            if (cur != null && row.length() >= 3 && row.length() <= 9) cur.add(row);
        }
        if (cur != null && !cur.isEmpty()) layers.add(cur.toArray(new String[0]));
        return Blueprint.fromCustomGrid(name, layers);
    }
}
