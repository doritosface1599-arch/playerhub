package com.example.hub;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.advancement.AdvancementDisplay;
import net.minecraft.advancement.AdvancementEntry;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.LootableContainerBlockEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;

import java.util.*;

/** Server side of Player Hub (also runs inside single player). */
public class HubMod implements ModInitializer {

    static ServerState state;
    static final Set<String> votes = new HashSet<>();
    static final Map<String, Set<Identifier>> doneAdv = new HashMap<>();
    static final Map<String, Integer> totalAdv = new HashMap<>();
    static final Map<String, Long> diamondCooldown = new HashMap<>();
    static String recipeCache = null;
    static int ticks = 0;

    @Override
    public void onInitialize() {
        HubPackets.register();

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            state = ServerState.load(server.getSavePath(WorldSavePath.ROOT).resolve("playerhub.json"));
            votes.clear();
            doneAdv.clear();
            recipeCache = null;
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (state != null) state.save();
        });
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, rm, ok) -> recipeCache = null);

        ServerPlayNetworking.registerGlobalReceiver(HubPackets.Request.ID, (payload, context) -> {
            ServerPlayerEntity p = context.player();
            MinecraftServer server = p.getServer();
            if (server != null && state != null) {
                try {
                    handle(server, p, payload.action(), payload.arg());
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (state == null) return;
            ticks++;
            if (ticks % 20 == 0) checkSleep(server);
            if (ticks % 40 == 0) checkAdvancements(server);
        });

        PlayerBlockBreakEvents.AFTER.register((world, player, pos, blockState, be) -> {
            if (!(player instanceof ServerPlayerEntity sp)) return;
            if (!(blockState.isOf(Blocks.DIAMOND_ORE) || blockState.isOf(Blocks.DEEPSLATE_DIAMOND_ORE))) return;
            String n = lower(sp);
            long now = world.getTime();
            Long last = diamondCooldown.get(n);
            if (last != null && now - last < 600) return; // at most one message per 30 seconds
            diamondCooldown.put(n, now);
            MinecraftServer server = sp.getServer();
            if (server != null && state != null) notifyFriends(server, sp, "found diamonds!");
        });

        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register((player, origin, destination) -> {
            MinecraftServer server = player.getServer();
            if (server == null || state == null) return;
            if (destination.getRegistryKey() == World.NETHER) notifyFriends(server, player, "entered the Nether");
            else if (destination.getRegistryKey() == World.END) notifyFriends(server, player, "entered the End");
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (state != null) notifyFriends(server, handler.player, "joined the game");
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            votes.remove(lower(handler.player));
        });
    }

    // ------------------------------------------------------------------ helpers

    static String name(ServerPlayerEntity p) {
        return p.getName().getString();
    }

    static String lower(ServerPlayerEntity p) {
        return name(p).toLowerCase(Locale.ROOT);
    }

    static void send(ServerPlayerEntity p, String type, String json) {
        if (ServerPlayNetworking.canSend(p, HubPackets.Reply.ID)) {
            ServerPlayNetworking.send(p, new HubPackets.Reply(type, json));
        }
    }

    static boolean isNight(MinecraftServer server) {
        long tod = server.getOverworld().getTimeOfDay() % 24000L;
        return tod >= 13000 && tod < 23000;
    }

    static void notifyFriends(MinecraftServer server, ServerPlayerEntity actor, String text) {
        String a = name(actor);
        ServerState.Event ev = new ServerState.Event();
        ev.actor = a;
        ev.text = text;
        ev.time = System.currentTimeMillis();
        state.events.add(ev);
        while (state.events.size() > 100) state.events.remove(0);
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            if (p == actor) continue;
            if (state.areFriends(a.toLowerCase(Locale.ROOT), lower(p))) {
                p.sendMessage(Text.literal("[Hub] " + a + " " + text).formatted(Formatting.AQUA), false);
            }
        }
    }

    static void pushAll(MinecraftServer server) {
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            send(p, "state", snapshot(server, p, "").toString());
        }
    }

    // ------------------------------------------------------------------ periodic checks

    static void checkSleep(MinecraftServer server) {
        List<ServerPlayerEntity> ps = server.getPlayerManager().getPlayerList();
        Set<String> online = new HashSet<>();
        for (ServerPlayerEntity p : ps) online.add(lower(p));
        votes.retainAll(online);
        if (!isNight(server)) {
            votes.clear();
            return;
        }
        if (!votes.isEmpty() && votes.size() * 2 > ps.size()) {
            votes.clear();
            server.getCommandManager().executeWithPrefix(server.getCommandSource().withSilent(), "time set day");
            server.getPlayerManager().broadcast(Text.literal("[Hub] The vote passed. Good morning!").formatted(Formatting.YELLOW), false);
            pushAll(server);
        }
    }

    static void checkAdvancements(MinecraftServer server) {
        Collection<AdvancementEntry> all = server.getAdvancementLoader().getAdvancements();
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            String n = lower(p);
            Set<Identifier> prev = doneAdv.get(n);
            boolean first = prev == null;
            Set<Identifier> cur = new HashSet<>();
            int total = 0;
            for (AdvancementEntry e : all) {
                Optional<AdvancementDisplay> d = e.value().display();
                if (d.isEmpty() || !d.get().shouldAnnounceToChat()) continue;
                total++;
                if (p.getAdvancementTracker().getProgress(e).isDone()) {
                    cur.add(e.id());
                    if (!first && !prev.contains(e.id())) {
                        notifyFriends(server, p, "completed: " + d.get().getTitle().getString());
                    }
                }
            }
            doneAdv.put(n, cur);
            totalAdv.put(n, total);
        }
    }

    // ------------------------------------------------------------------ actions

    static void handle(MinecraftServer server, ServerPlayerEntity p, String action, String arg) {
        arg = arg == null ? "" : arg.trim();
        String status = "";
        switch (action) {
            case "sync" -> {
            }
            case "storage" -> {
                send(p, "storage", storage(p, arg).toString());
                return;
            }
            case "recipes" -> {
                if (recipeCache == null) recipeCache = RecipeIndex.build(server);
                send(p, "recipes", recipeCache);
                return;
            }
            case "share_coords" -> {
                if (arg.equals("1")) state.shareCoords.add(lower(p));
                else state.shareCoords.remove(lower(p));
                state.save();
                status = arg.equals("1") ? "Friends can now see your coordinates." : "Your coordinates are private.";
            }
            case "friend_add" -> status = friendAdd(server, p, arg);
            case "friend_remove" -> {
                List<String> l = state.friends.get(lower(p));
                if (l != null) l.remove(arg.toLowerCase(Locale.ROOT));
                state.save();
                status = "Removed " + arg + ".";
            }
            case "wp_add" -> status = waypointAdd(server, p, arg);
            case "wp_del" -> status = waypointDelete(p, arg);
            case "team_create" -> status = teamCreate(p, arg);
            case "team_join" -> status = teamJoin(p, arg);
            case "team_leave" -> status = teamLeave(p);
            case "deposit" -> status = bank(p, arg, true);
            case "withdraw" -> status = bank(p, arg, false);
            case "sleep_vote" -> {
                if (!isNight(server)) {
                    status = "You can only vote at night.";
                } else {
                    votes.add(lower(p));
                    server.getPlayerManager().broadcast(Text.literal("[Hub] " + name(p) + " voted to skip the night ("
                            + votes.size() + "/" + (server.getPlayerManager().getPlayerList().size() / 2 + 1) + ")").formatted(Formatting.YELLOW), false);
                    checkSleep(server);
                    pushAll(server);
                    return;
                }
            }
            case "sleep_unvote" -> {
                votes.remove(lower(p));
                pushAll(server);
                return;
            }
            default -> status = "Unknown action.";
        }
        send(p, "state", snapshot(server, p, status).toString());
    }

    static String friendAdd(MinecraftServer server, ServerPlayerEntity p, String nm) {
        String me = lower(p);
        String f = nm.toLowerCase(Locale.ROOT);
        if (f.isEmpty()) return "Type a player name first.";
        if (f.equals(me)) return "You can't add yourself.";
        List<String> l = state.friends.computeIfAbsent(me, k -> new ArrayList<>());
        if (!l.contains(f)) l.add(f);
        state.save();
        if (state.areFriends(me, f)) {
            for (ServerPlayerEntity q : server.getPlayerManager().getPlayerList()) {
                if (lower(q).equals(f)) {
                    q.sendMessage(Text.literal("[Hub] " + name(p) + " is now your friend!").formatted(Formatting.GREEN), false);
                }
            }
            return "You and " + nm + " are now friends!";
        }
        return "Added " + nm + ". They need to add you back to become friends.";
    }

    static String waypointAdd(MinecraftServer server, ServerPlayerEntity p, String json) {
        JsonObject j = JsonParser.parseString(json).getAsJsonObject();
        String me = lower(p);
        int mine = 0;
        for (ServerState.SharedWp w : state.waypoints) if (w.owner.equalsIgnoreCase(name(p))) mine++;
        if (mine >= 50) return "You have too many shared waypoints (max 50).";
        ServerState.SharedWp w = new ServerState.SharedWp();
        w.id = Long.toHexString(System.nanoTime());
        w.owner = name(p);
        String nm = j.get("name").getAsString();
        w.name = nm.length() > 24 ? nm.substring(0, 24) : nm;
        w.x = j.get("x").getAsInt();
        w.y = j.get("y").getAsInt();
        w.z = j.get("z").getAsInt();
        w.dim = j.get("dim").getAsString();
        w.color = j.get("color").getAsInt();
        state.waypoints.add(w);
        state.save();
        notifyFriends(server, p, "marked a location: " + w.name);
        return "Shared waypoint \"" + w.name + "\" with your friends.";
    }

    static String waypointDelete(ServerPlayerEntity p, String id) {
        Iterator<ServerState.SharedWp> it = state.waypoints.iterator();
        while (it.hasNext()) {
            ServerState.SharedWp w = it.next();
            if (w.id.equals(id)) {
                if (w.owner.equalsIgnoreCase(name(p)) || p.hasPermissionLevel(2)) {
                    it.remove();
                    state.save();
                    return "Deleted waypoint.";
                }
                return "Only the owner can delete that.";
            }
        }
        return "Waypoint not found.";
    }

    static void log(ServerState.Team t, ServerPlayerEntity p, String text) {
        t.history.add(new String[]{String.valueOf(System.currentTimeMillis()), name(p), text});
        while (t.history.size() > 50) t.history.remove(0);
    }

    static String teamCreate(ServerPlayerEntity p, String nm) {
        String me = lower(p);
        if (!nm.matches("[A-Za-z0-9_]{2,16}")) return "Team names: 2-16 letters, numbers or _.";
        if (state.playerTeam.containsKey(me)) return "Leave your current team first.";
        String key = nm.toLowerCase(Locale.ROOT);
        if (state.teams.containsKey(key)) return "That team already exists. Use Join.";
        ServerState.Team t = new ServerState.Team();
        t.name = nm;
        t.members.add(name(p));
        state.teams.put(key, t);
        state.playerTeam.put(me, key);
        log(t, p, "created the team");
        state.save();
        return "Team " + nm + " created.";
    }

    static String teamJoin(ServerPlayerEntity p, String nm) {
        String me = lower(p);
        if (state.playerTeam.containsKey(me)) return "Leave your current team first.";
        ServerState.Team t = state.teams.get(nm.toLowerCase(Locale.ROOT));
        if (t == null) return "No team with that name.";
        t.members.add(name(p));
        state.playerTeam.put(me, nm.toLowerCase(Locale.ROOT));
        log(t, p, "joined the team");
        state.save();
        return "Joined " + t.name + ".";
    }

    static String teamLeave(ServerPlayerEntity p) {
        String me = lower(p);
        String key = state.playerTeam.remove(me);
        if (key == null) return "You're not in a team.";
        ServerState.Team t = state.teams.get(key);
        if (t != null) {
            t.members.removeIf(m -> m.equalsIgnoreCase(name(p)));
            log(t, p, "left the team");
            if (t.members.isEmpty() && t.balance == 0) state.teams.remove(key);
        }
        state.save();
        return "You left the team.";
    }

    /** The team currency is diamonds. */
    static String bank(ServerPlayerEntity p, String amount, boolean deposit) {
        String key = state.playerTeam.get(lower(p));
        ServerState.Team t = key == null ? null : state.teams.get(key);
        if (t == null) return "Join or create a team first.";
        int n;
        try {
            n = Integer.parseInt(amount.trim());
        } catch (Exception e) {
            return "Type a whole number first.";
        }
        if (n <= 0 || n > 100000) return "Pick an amount from 1 to 100000.";
        PlayerInventory inv = p.getInventory();
        if (deposit) {
            int have = 0;
            for (int i = 0; i < inv.size(); i++) {
                ItemStack s = inv.getStack(i);
                if (s.isOf(Items.DIAMOND)) have += s.getCount();
            }
            if (have < n) return "You only have " + have + " diamonds.";
            int left = n;
            for (int i = 0; i < inv.size() && left > 0; i++) {
                ItemStack s = inv.getStack(i);
                if (s.isOf(Items.DIAMOND)) {
                    int take = Math.min(left, s.getCount());
                    s.decrement(take);
                    left -= take;
                }
            }
            t.balance += n;
            log(t, p, "deposited " + n + " diamonds");
            state.save();
            return "Deposited " + n + " diamonds.";
        }
        if (t.balance < n) return "The team only has " + t.balance + " diamonds.";
        t.balance -= n;
        int left = n;
        while (left > 0) {
            int give = Math.min(64, left);
            inv.offerOrDrop(new ItemStack(Items.DIAMOND, give));
            left -= give;
        }
        log(t, p, "withdrew " + n + " diamonds");
        state.save();
        return "Withdrew " + n + " diamonds.";
    }

    // ------------------------------------------------------------------ storage finder

    static boolean matches(ItemStack s, String q, String q2) {
        String id = Registries.ITEM.getId(s.getItem()).getPath();
        if (q.equals("food")) return s.contains(DataComponentTypes.FOOD);
        if (q.equals("wood")) return id.contains("log") || id.contains("planks") || id.contains("wood") || id.equals("stick");
        if (q.equals("ore")) return id.endsWith("_ore") || id.startsWith("raw_") || id.endsWith("_ingot");
        String nm = s.getName().getString().toLowerCase(Locale.ROOT);
        String fq = q.replace(' ', '_');
        String fq2 = q2.replace(' ', '_');
        return id.contains(fq) || id.contains(fq2) || nm.contains(q) || nm.contains(q2);
    }

    static JsonArray storage(ServerPlayerEntity p, String query) {
        JsonArray result = new JsonArray();
        String q = query.toLowerCase(Locale.ROOT).trim();
        if (q.isEmpty()) return result;
        String q2 = q.endsWith("s") ? q.substring(0, q.length() - 1) : q;
        ServerWorld w = (ServerWorld) p.getWorld();
        BlockPos pp = p.getBlockPos();
        int radius = 32;

        List<Object[]> hits = new ArrayList<>(); // {dist, BlockPos, itemId, count}
        for (int cx = (pp.getX() - radius) >> 4; cx <= (pp.getX() + radius) >> 4; cx++) {
            for (int cz = (pp.getZ() - radius) >> 4; cz <= (pp.getZ() + radius) >> 4; cz++) {
                WorldChunk ch = w.getChunkManager().getWorldChunk(cx, cz);
                if (ch == null) continue;
                for (BlockEntity be : ch.getBlockEntities().values()) {
                    if (!(be instanceof LootableContainerBlockEntity inv)) continue;
                    BlockPos bp = be.getPos();
                    double dist = Math.sqrt(bp.getSquaredDistance(pp));
                    if (dist > radius) continue;
                    Map<String, Integer> found = new HashMap<>();
                    for (int i = 0; i < inv.size(); i++) {
                        ItemStack s = inv.getStack(i);
                        if (s.isEmpty()) continue;
                        if (matches(s, q, q2)) {
                            found.merge(Registries.ITEM.getId(s.getItem()).toString(), s.getCount(), Integer::sum);
                        }
                    }
                    for (Map.Entry<String, Integer> e : found.entrySet()) {
                        hits.add(new Object[]{dist, bp, e.getKey(), e.getValue()});
                    }
                }
            }
        }
        hits.sort(Comparator.comparingDouble(h -> (Double) h[0]));
        for (int i = 0; i < Math.min(60, hits.size()); i++) {
            Object[] h = hits.get(i);
            BlockPos bp = (BlockPos) h[1];
            JsonObject j = new JsonObject();
            j.addProperty("x", bp.getX());
            j.addProperty("y", bp.getY());
            j.addProperty("z", bp.getZ());
            j.addProperty("id", (String) h[2]);
            j.addProperty("n", (Integer) h[3]);
            j.addProperty("d", (int) Math.round((Double) h[0]));
            result.add(j);
        }
        return result;
    }

    // ------------------------------------------------------------------ snapshot sent to the menu

    static JsonObject snapshot(MinecraftServer server, ServerPlayerEntity me, String status) {
        String my = lower(me);
        JsonObject o = new JsonObject();
        o.addProperty("me", name(me));
        o.addProperty("status", status);
        o.addProperty("share", state.shareCoords.contains(my));
        List<ServerPlayerEntity> players = server.getPlayerManager().getPlayerList();

        JsonArray on = new JsonArray();
        for (ServerPlayerEntity q : players) {
            String qn = lower(q);
            JsonObject j = new JsonObject();
            j.addProperty("name", name(q));
            j.addProperty("dim", q.getWorld().getRegistryKey().getValue().toString());
            boolean vis = q == me || (state.shareCoords.contains(qn) && state.areFriends(qn, my));
            j.addProperty("vis", vis);
            if (vis) {
                j.addProperty("x", q.getBlockX());
                j.addProperty("y", q.getBlockY());
                j.addProperty("z", q.getBlockZ());
                j.addProperty("hp", Math.round(q.getHealth()));
                j.addProperty("armor", q.getArmor());
            }
            on.add(j);
        }
        o.add("online", on);

        JsonArray fr = new JsonArray();
        for (String f : state.friends.getOrDefault(my, new ArrayList<>())) {
            JsonObject j = new JsonObject();
            j.addProperty("name", f);
            j.addProperty("mutual", state.areFriends(my, f));
            boolean isOn = false;
            for (ServerPlayerEntity q : players) if (lower(q).equals(f)) isOn = true;
            j.addProperty("online", isOn);
            fr.add(j);
        }
        o.add("friends", fr);

        JsonArray feed = new JsonArray();
        for (int i = state.events.size() - 1; i >= 0 && feed.size() < 20; i--) {
            ServerState.Event e = state.events.get(i);
            if (!state.areFriends(e.actor.toLowerCase(Locale.ROOT), my)) continue;
            JsonObject j = new JsonObject();
            j.addProperty("a", e.actor);
            j.addProperty("t", e.text);
            j.addProperty("time", e.time);
            feed.add(j);
        }
        o.add("feed", feed);

        JsonArray wps = new JsonArray();
        for (ServerState.SharedWp w : state.waypoints) {
            String ow = w.owner.toLowerCase(Locale.ROOT);
            if (!(ow.equals(my) || state.areFriends(ow, my))) continue;
            JsonObject j = new JsonObject();
            j.addProperty("id", w.id);
            j.addProperty("owner", w.owner);
            j.addProperty("name", w.name);
            j.addProperty("x", w.x);
            j.addProperty("y", w.y);
            j.addProperty("z", w.z);
            j.addProperty("dim", w.dim);
            j.addProperty("color", w.color);
            wps.add(j);
        }
        o.add("waypoints", wps);

        String key = state.playerTeam.get(my);
        ServerState.Team t = key == null ? null : state.teams.get(key);
        if (t != null) {
            JsonObject j = new JsonObject();
            j.addProperty("name", t.name);
            j.addProperty("balance", t.balance);
            JsonArray ms = new JsonArray();
            for (String m : t.members) ms.add(m);
            j.add("members", ms);
            JsonArray hs = new JsonArray();
            for (int i = t.history.size() - 1; i >= 0 && hs.size() < 30; i--) {
                String[] h = t.history.get(i);
                JsonArray row = new JsonArray();
                row.add(h[0]);
                row.add(h[1]);
                row.add(h[2]);
                hs.add(row);
            }
            j.add("history", hs);
            o.add("team", j);
        }

        JsonObject s = new JsonObject();
        s.addProperty("night", isNight(server));
        JsonArray vs = new JsonArray();
        for (ServerPlayerEntity q : players) if (votes.contains(lower(q))) vs.add(name(q));
        s.add("votes", vs);
        s.addProperty("online", players.size());
        s.addProperty("needed", players.size() / 2 + 1);
        o.add("sleep", s);

        o.addProperty("advDone", doneAdv.getOrDefault(my, new HashSet<>()).size());
        o.addProperty("advTotal", totalAdv.getOrDefault(my, 0));
        return o;
    }
}
