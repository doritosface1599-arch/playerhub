package com.example.hub;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.block.Block;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.ClientStatusC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.TagKey;
import net.minecraft.stat.StatHandler;
import net.minecraft.stat.Stats;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Box;
import net.minecraft.world.GameMode;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Consumer;

public class HubScreen extends Screen {
    private static final String[] TABS = {"Dashboard", "Waypoints", "Storage", "Deaths", "Trades",
            "Stats", "Bank", "Recipes", "Sleep", "Friends"};
    private static final int[] COLORS = {0xFF5555, 0x55FF55, 0x5555FF, 0xFFFF55, 0xFF55FF, 0x55FFFF, 0xFFAA00};
    private static final SimpleDateFormat DATE = new SimpleDateFormat("MM/dd HH:mm");

    // remembered between openings
    static int tab = 0, page = 0, colorIdx = 0, statMode = 0;
    static boolean wpShared = false, tradesEnchOnly = false, craftableOnly = false, favOnly = false;
    static String pendingName = "", storageQuery = "", amountText = "", teamText = "", friendText = "",
            recipeQuery = "", blockQuery = "";
    static String selRecipe = null;

    /** One line in the list, with up to two small buttons on the right. */
    static class Row {
        String text;
        int color;
        String l1, l2;
        Runnable a1, a2;

        Row(String t, int c) {
            text = t;
            color = c;
        }

        Row one(String l, Runnable a) {
            l1 = l;
            a1 = a;
            return this;
        }

        Row two(String l, Runnable a) {
            l2 = l;
            a2 = a;
            return this;
        }
    }

    private final List<Row> rows = new ArrayList<>();
    private final List<ClickableWidget> dynamic = new ArrayList<>();
    private TextFieldWidget primary;
    private int cx, cw, left, listTop;
    private int seenVersion, seenStorage, seenRecipes, ticks;
    private String sig = "";
    private boolean needInit = false, needList = false;

    public HubScreen() {
        super(Text.literal("Player Hub"));
    }

    // ------------------------------------------------------------------ small helpers

    private static MinecraftClient mc() {
        return MinecraftClient.getInstance();
    }

    private static JsonArray arr(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
    }

    private static String str(JsonObject o, String k, String d) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : d;
    }

    private static int num(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsInt() : 0;
    }

    private static String cap(String s) {
        return s.isEmpty() ? s : s.charAt(0) + s.substring(1).toLowerCase(Locale.ROOT);
    }

    private static String shortDim(String d) {
        return d.replace("minecraft:", "");
    }

    private static String fmt1(double d) {
        return String.format("%.1f", d);
    }

    private static String distText(int x, int z, String dim) {
        MinecraftClient mc = mc();
        if (mc.player == null || mc.world == null) return "";
        if (!dim.equals(HubClient.dimName(mc))) return "(" + shortDim(dim) + ")";
        double dx = x - mc.player.getX();
        double dz = z - mc.player.getZ();
        return (int) Math.sqrt(dx * dx + dz * dz) + "m";
    }

    private ButtonWidget btn(String label, int x, int y, int w, int h, Runnable r) {
        return ButtonWidget.builder(Text.literal(label), b -> r.run()).dimensions(x, y, w, h).build();
    }

    private ButtonWidget add(String label, int x, int y, int w, Runnable r) {
        return addDrawableChild(btn(label, x, y, w, 18, r));
    }

    private TextFieldWidget field(int x, int y, int w, String hint, String value, Consumer<String> onChange) {
        TextFieldWidget f = new TextFieldWidget(this.textRenderer, x, y, w, 18, Text.literal(hint));
        f.setMaxLength(64);
        f.setPlaceholder(Text.literal(hint));
        f.setText(value);
        f.setChangedListener(onChange);
        addDrawableChild(f);
        return f;
    }

    private int perPage() {
        return Math.max(3, (this.height - listTop - 36) / 14);
    }

    private String signature() {
        JsonObject s = ClientState.snap;
        String team = "-";
        if (s.has("team") && s.get("team").isJsonObject()) team = str(s.getAsJsonObject("team"), "name", "-");
        boolean share = s.has("share") && s.get("share").getAsBoolean();
        boolean voted = false;
        if (s.has("sleep") && s.get("sleep").isJsonObject()) {
            String me = str(s, "me", "");
            for (JsonElement e : arr(s.getAsJsonObject("sleep"), "votes")) {
                if (e.getAsString().equalsIgnoreCase(me)) voted = true;
            }
        }
        return tab + "|" + team + "|" + share + "|" + voted + "|" + ClientState.recipesLoaded;
    }

    private void requestStats() {
        MinecraftClient mc = mc();
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().sendPacket(new ClientStatusC2SPacket(ClientStatusC2SPacket.Mode.REQUEST_STATS));
        }
    }

    // ------------------------------------------------------------------ screen lifecycle

    @Override
    protected void init() {
        left = Math.max(4, (this.width - 392) / 2);
        cx = left + 92;
        cw = Math.max(200, Math.min(300, this.width - cx - 4));
        seenVersion = ClientState.version;
        seenStorage = ClientState.storageVersion;
        seenRecipes = ClientState.recipesVersion;
        sig = signature();
        primary = null;
        dynamic.clear();

        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            ButtonWidget b = btn(TABS[i], left, 8 + i * 21, 86, 18, () -> {
                tab = idx;
                page = 0;
                selRecipe = null;
                needInit = true;
            });
            b.active = (tab != i);
            addDrawableChild(b);
        }

        switch (tab) {
            case 0 -> controlsDashboard();
            case 1 -> controlsWaypoints();
            case 2 -> controlsStorage();
            case 3 -> controlsDeaths();
            case 4 -> controlsTrades();
            case 5 -> controlsStats();
            case 6 -> controlsBank();
            case 7 -> controlsRecipes();
            case 8 -> controlsSleep();
            case 9 -> controlsFriends();
            default -> listTop = 32;
        }

        refreshList();
        HubClient.send("sync", "");
        if (tab == 7 && !ClientState.recipesLoaded && !ClientState.recipesRequested) {
            ClientState.recipesRequested = true;
            HubClient.send("recipes", "");
        }
        if (tab == 5) requestStats();
    }

    @Override
    public void tick() {
        super.tick();
        ticks++;
        if (needInit) {
            needInit = false;
            needList = false;
            reinit();
            return;
        }
        if (ClientState.version != seenVersion) {
            seenVersion = ClientState.version;
            if (!sig.equals(signature())) {
                reinit();
                return;
            }
            needList = true;
        }
        if (ClientState.storageVersion != seenStorage) {
            seenStorage = ClientState.storageVersion;
            needList = true;
        }
        if (ClientState.recipesVersion != seenRecipes) {
            seenRecipes = ClientState.recipesVersion;
            reinit();
            return;
        }
        if (ticks % 20 == 0) needList = true;
        if (ticks % 40 == 0) HubClient.send("sync", "");
        if (ticks % 100 == 0 && tab == 5) requestStats();
        if (needList) {
            needList = false;
            refreshList();
        }
    }

    private void reinit() {
        boolean focused = primary != null && primary.isFocused();
        this.clearAndInit();
        if (focused && primary != null) {
            this.setFocused(primary);
            primary.setFocused(true);
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (HubClient.openKey.matchesKey(keyCode, scanCode)) {
            this.close();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    // ------------------------------------------------------------------ list + paging

    private void refreshList() {
        for (ClickableWidget w : dynamic) this.remove(w);
        dynamic.clear();
        rows.clear();
        MinecraftClient mc = mc();
        if (mc.player == null || mc.world == null) return;

        switch (tab) {
            case 0 -> dashboardRows(mc);
            case 1 -> waypointRows(mc);
            case 2 -> storageRows();
            case 3 -> deathRows(mc);
            case 4 -> tradeRows();
            case 5 -> statRows(mc);
            case 6 -> bankRows();
            case 7 -> recipeRows(mc);
            case 8 -> sleepRows();
            case 9 -> friendRows();
            default -> {
            }
        }

        int per = perPage();
        int pages = Math.max(1, (rows.size() + per - 1) / per);
        if (page >= pages) page = pages - 1;
        if (page < 0) page = 0;

        dynamic.add(addDrawableChild(btn("<", cx, this.height - 30, 22, 18, () -> {
            if (page > 0) {
                page--;
                needList = true;
            }
        })));
        dynamic.add(addDrawableChild(btn(">", cx + 26, this.height - 30, 22, 18, () -> {
            page++;
            needList = true;
        })));

        int start = page * per;
        for (int i = 0; i < per && start + i < rows.size(); i++) {
            Row r = rows.get(start + i);
            int y = listTop + i * 14;
            int right = cx + cw;
            if (r.l2 != null) {
                dynamic.add(addDrawableChild(btn(r.l2, right - 40, y, 40, 13, r.a2)));
                if (r.l1 != null) dynamic.add(addDrawableChild(btn(r.l1, right - 88, y, 46, 13, r.a1)));
            } else if (r.l1 != null) {
                dynamic.add(addDrawableChild(btn(r.l1, right - 46, y, 46, 13, r.a1)));
            }
        }
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        super.render(ctx, mouseX, mouseY, delta);
        int per = perPage();
        int start = page * per;
        for (int i = 0; i < per && start + i < rows.size(); i++) {
            Row r = rows.get(start + i);
            int maxW = cw - (r.l2 != null ? (r.l1 != null ? 94 : 46) : (r.l1 != null ? 52 : 0));
            String t = this.textRenderer.trimToWidth(r.text, maxW);
            ctx.drawTextWithShadow(this.textRenderer, t, cx, listTop + i * 14 + 3, 0xFF000000 | r.color);
        }
        int pages = Math.max(1, (rows.size() + per - 1) / per);
        ctx.drawTextWithShadow(this.textRenderer, "Page " + (page + 1) + "/" + pages, cx + 56, this.height - 25, 0xFFAAAAAA);
        if (!ClientState.status.isEmpty()) {
            ctx.drawTextWithShadow(this.textRenderer, this.textRenderer.trimToWidth(ClientState.status, cw + 90),
                    left, this.height - 11, 0xFFFFFF55);
        }
    }

    // ------------------------------------------------------------------ 0 Dashboard

    private void controlsDashboard() {
        listTop = 32;
        boolean on = ClientState.snap.has("share") && ClientState.snap.get("share").getAsBoolean();
        add("Share my coordinates with friends: " + (on ? "ON" : "OFF"), cx, 8, cw,
                () -> HubClient.send("share_coords", on ? "0" : "1"));
    }

    private void dashboardRows(MinecraftClient mc) {
        var p = mc.player;
        rows.add(new Row("Health: " + fmt1(p.getHealth()) + " / " + (int) p.getMaxHealth() + "     Armor: " + p.getArmor() + " / 20", 0xFFFFFF));
        rows.add(new Row("Coordinates: " + p.getBlockX() + ", " + p.getBlockY() + ", " + p.getBlockZ()
                + "     Dimension: " + shortDim(HubClient.dimName(mc)), 0xFFFFFF));
        GameMode gm = mc.interactionManager != null ? mc.interactionManager.getCurrentGameMode() : null;
        int lvl = 0;
        for (int l = 1; l <= 4; l++) if (p.hasPermissionLevel(l)) lvl = l;
        rows.add(new Row("Gamemode: " + (gm == null ? "Unknown" : cap(gm.name()))
                + "     Operator: " + (lvl >= 2 ? "Yes (level " + lvl + ")" : "No"), 0xFFFFFF));
        rows.add(new Row("", 0xFFFFFF));

        Map<String, JsonObject> info = new HashMap<>();
        for (JsonElement e : arr(ClientState.snap, "online")) {
            JsonObject j = e.getAsJsonObject();
            info.put(str(j, "name", "").toLowerCase(Locale.ROOT), j);
        }
        String self = p.getName().getString();
        if (mc.getNetworkHandler() != null) {
            Collection<PlayerListEntry> list = mc.getNetworkHandler().getPlayerList();
            rows.add(new Row("Online players (" + list.size() + "):", 0xFFFF55));
            for (PlayerListEntry e : list) {
                String n = e.getProfile().getName();
                GameMode g = e.getGameMode();
                String line = n + "  [" + (g == null ? "?" : cap(g.name())) + "]";
                JsonObject j = info.get(n.toLowerCase(Locale.ROOT));
                if (j != null) {
                    line += "  " + shortDim(str(j, "dim", ""));
                    if (j.has("vis") && j.get("vis").getAsBoolean()) {
                        line += "  " + num(j, "x") + ", " + num(j, "y") + ", " + num(j, "z")
                                + "  HP " + num(j, "hp") + "  Armor " + num(j, "armor");
                    } else {
                        line += "  (coordinates private)";
                    }
                }
                rows.add(new Row(line, n.equalsIgnoreCase(self) ? 0x55FF55 : 0xFFFFFF));
            }
        }
    }

    // ------------------------------------------------------------------ 1 Waypoints

    private void controlsWaypoints() {
        listTop = 56;
        add(wpShared ? "View: Shared" : "View: Mine", cx, 8, 108, () -> {
            wpShared = !wpShared;
            page = 0;
            needInit = true;
        });
        primary = field(cx + 112, 8, cw - 112, "Waypoint name", pendingName, s -> pendingName = s);

        ButtonWidget color = addDrawableChild(ButtonWidget.builder(
                Text.literal("Color \u25A0").styled(s -> s.withColor(COLORS[colorIdx])),
                b -> {
                    colorIdx = (colorIdx + 1) % COLORS.length;
                    needInit = true;
                }).dimensions(cx, 30, 56, 18).build());
        add("Add here", cx + 60, 30, 60, () -> addWaypoint(pendingName.isBlank() ? "Waypoint" : pendingName, COLORS[colorIdx]));
        add("Base", cx + 124, 30, 40, () -> addWaypoint(pendingName.isBlank() ? "Base" : pendingName, 0x55FF55));
        add("Village", cx + 168, 30, 50, () -> addWaypoint(pendingName.isBlank() ? "Village" : pendingName, 0xFFFF55));
        add("Stronghold", cx + 222, 30, 70, () -> addWaypoint(pendingName.isBlank() ? "Stronghold" : pendingName, 0xFF55FF));
    }

    private void addWaypoint(String name, int color) {
        MinecraftClient mc = mc();
        if (mc.player == null || mc.world == null) return;
        if (wpShared) {
            JsonObject j = new JsonObject();
            j.addProperty("name", name);
            j.addProperty("x", mc.player.getBlockX());
            j.addProperty("y", mc.player.getBlockY());
            j.addProperty("z", mc.player.getBlockZ());
            j.addProperty("dim", HubClient.dimName(mc));
            j.addProperty("color", color);
            HubClient.send("wp_add", j.toString());
        } else {
            HubData.Waypoint w = new HubData.Waypoint();
            w.name = name;
            w.x = mc.player.getBlockX();
            w.y = mc.player.getBlockY();
            w.z = mc.player.getBlockZ();
            w.dim = HubClient.dimName(mc);
            w.color = color;
            HubClient.data.waypoints.add(w);
            HubClient.data.save();
        }
        pendingName = "";
        needInit = true;
    }

    private void waypointRows(MinecraftClient mc) {
        if (!wpShared) {
            if (HubClient.data.waypoints.isEmpty()) rows.add(new Row("No waypoints yet. Press Add here, or Base / Village / Stronghold.", 0xAAAAAA));
            for (int i = 0; i < HubClient.data.waypoints.size(); i++) {
                final int idx = i;
                HubData.Waypoint w = HubClient.data.waypoints.get(i);
                rows.add(new Row(w.name + "  " + w.x + ", " + w.y + ", " + w.z + "  " + distText(w.x, w.z, w.dim), w.color)
                        .one("Share", () -> {
                            JsonObject j = new JsonObject();
                            j.addProperty("name", w.name);
                            j.addProperty("x", w.x);
                            j.addProperty("y", w.y);
                            j.addProperty("z", w.z);
                            j.addProperty("dim", w.dim);
                            j.addProperty("color", w.color);
                            HubClient.send("wp_add", j.toString());
                        })
                        .two("X", () -> {
                            if (idx < HubClient.data.waypoints.size()) HubClient.data.waypoints.remove(idx);
                            HubClient.data.save();
                            needList = true;
                        }));
            }
        } else {
            String me = mc.player.getName().getString();
            boolean op = mc.player.hasPermissionLevel(2);
            JsonArray list = arr(ClientState.snap, "waypoints");
            if (list.isEmpty()) rows.add(new Row("No shared waypoints. Switch Add here to create one (visible to mutual friends).", 0xAAAAAA));
            for (JsonElement e : list) {
                JsonObject j = e.getAsJsonObject();
                int x = num(j, "x"), y = num(j, "y"), z = num(j, "z");
                String owner = str(j, "owner", "?");
                String id = str(j, "id", "");
                Row r = new Row("[" + owner + "] " + str(j, "name", "?") + "  " + x + ", " + y + ", " + z + "  "
                        + distText(x, z, str(j, "dim", "")), num(j, "color"));
                r.one("Save", () -> {
                    HubData.Waypoint w = new HubData.Waypoint();
                    w.name = str(j, "name", "?");
                    w.x = x;
                    w.y = y;
                    w.z = z;
                    w.dim = str(j, "dim", "minecraft:overworld");
                    w.color = num(j, "color");
                    HubClient.data.waypoints.add(w);
                    HubClient.data.save();
                    ClientState.status = "Saved to your waypoints.";
                });
                if (owner.equalsIgnoreCase(me) || op) r.two("X", () -> HubClient.send("wp_del", id));
                rows.add(r);
            }
        }
    }

    // ------------------------------------------------------------------ 2 Storage

    private void controlsStorage() {
        listTop = 56;
        primary = field(cx, 8, cw - 70, "Item to find (diamond, food, wood...)", storageQuery, s -> storageQuery = s);
        add("Search", cx + cw - 66, 8, 66, () -> search(storageQuery));
        String[] chips = {"Diamond", "Food", "Wood", "Iron", "Redstone", "Ore"};
        int x = cx;
        for (String c : chips) {
            int w = this.textRenderer.getWidth(c) + 14;
            add(c, x, 30, w, () -> {
                storageQuery = c.toLowerCase(Locale.ROOT);
                search(storageQuery);
                needInit = true;
            });
            x += w + 3;
        }
    }

    private void search(String q) {
        if (q == null || q.isBlank()) return;
        ClientState.storage = new JsonArray();
        ClientState.status = "Searching nearby containers...";
        HubClient.send("storage", q);
        needList = true;
    }

    private void storageRows() {
        rows.add(new Row("Searches chests, barrels, shulkers and hoppers within 32 blocks.", 0xAAAAAA));
        for (JsonElement e : ClientState.storage) {
            JsonObject j = e.getAsJsonObject();
            int x = num(j, "x"), y = num(j, "y"), z = num(j, "z");
            String id = str(j, "id", "air");
            String nm = ClientState.itemName(id);
            rows.add(new Row(nm + " x" + num(j, "n") + "   " + x + ", " + y + ", " + z + "  (" + num(j, "d") + "m)", 0xFFFFFF)
                    .one("Mark", () -> {
                        MinecraftClient mc = mc();
                        HubData.Waypoint w = new HubData.Waypoint();
                        w.name = "Chest: " + nm;
                        w.x = x;
                        w.y = y;
                        w.z = z;
                        w.dim = HubClient.dimName(mc);
                        w.color = 0xFFAA00;
                        HubClient.data.waypoints.add(w);
                        HubClient.data.save();
                        ClientState.status = "Saved as a waypoint.";
                    }));
        }
    }

    // ------------------------------------------------------------------ 3 Deaths

    private void controlsDeaths() {
        listTop = 32;
        add("Waypoint at last death", cx, 8, 140, () -> {
            List<HubData.Death> d = HubClient.data.deaths;
            if (d.isEmpty()) return;
            HubData.Death last = d.get(d.size() - 1);
            HubData.Waypoint w = new HubData.Waypoint();
            w.name = "Death";
            w.x = last.x;
            w.y = last.y;
            w.z = last.z;
            w.dim = last.dim;
            w.color = 0xFF5555;
            HubClient.data.waypoints.add(w);
            HubClient.data.save();
            ClientState.status = "Death location saved as a waypoint.";
        });
        add("Clear history", cx + 144, 8, 90, () -> {
            HubClient.data.deaths.clear();
            HubClient.data.save();
            needList = true;
        });
    }

    private void deathRows(MinecraftClient mc) {
        List<HubData.Death> deaths = HubClient.data.deaths;
        if (deaths.isEmpty()) {
            rows.add(new Row("No deaths recorded. Nice!", 0xAAAAAA));
            return;
        }
        HubData.Death last = deaths.get(deaths.size() - 1);
        rows.add(new Row("Last death: " + last.x + ", " + last.y + ", " + last.z + "  " + shortDim(last.dim)
                + "  " + distText(last.x, last.z, last.dim) + " away", 0xFF5555));
        if (last.dim.equals(HubClient.dimName(mc))) {
            Box box = new Box(last.x - 10, last.y - 10, last.z - 10, last.x + 10, last.y + 10, last.z + 10);
            List<ItemEntity> items = mc.world.getEntitiesByClass(ItemEntity.class, box, e -> true);
            rows.add(new Row("Dropped item stacks near that spot: " + items.size() + " (only counts if the area is loaded)", 0xFFAA00));
        }
        rows.add(new Row("Items vanish 5 minutes after death, so hurry!", 0xAAAAAA));
        rows.add(new Row("History (newest first):", 0xFFFF55));
        for (int i = deaths.size() - 1; i >= 0; i--) {
            final int idx = i;
            HubData.Death d = deaths.get(i);
            rows.add(new Row(DATE.format(new Date(d.time)) + "  " + d.x + ", " + d.y + ", " + d.z + "  " + shortDim(d.dim), 0xFFFFFF)
                    .two("X", () -> {
                        if (idx < HubClient.data.deaths.size()) HubClient.data.deaths.remove(idx);
                        HubClient.data.save();
                        needList = true;
                    }));
        }
    }

    // ------------------------------------------------------------------ 4 Trades

    private void controlsTrades() {
        listTop = 32;
        add("Enchantments only: " + (tradesEnchOnly ? "ON" : "OFF"), cx, 8, 160, () -> {
            tradesEnchOnly = !tradesEnchOnly;
            page = 0;
            needInit = true;
        });
        add("Clear", cx + 164, 8, 60, () -> {
            HubClient.data.trades.clear();
            HubClient.data.save();
            needList = true;
        });
    }

    private void tradeRows() {
        rows.add(new Row("Open a villager's trade screen and the trades are saved here.", 0xAAAAAA));
        List<HubData.Trade> list = HubClient.data.trades;
        for (int i = list.size() - 1; i >= 0; i--) {
            HubData.Trade t = list.get(i);
            if (tradesEnchOnly && t.ench.isEmpty()) continue;
            String sell = t.sell + (t.ench.isEmpty() ? "" : " [" + t.ench + "]");
            rows.add(new Row(t.villager + " (" + t.x + ", " + t.y + ", " + t.z + "): " + t.buy + " -> " + sell,
                    t.ench.isEmpty() ? 0xFFFFFF : 0xFFAA00));
        }
    }

    // ------------------------------------------------------------------ 5 Stats

    private void controlsStats() {
        listTop = 32;
        String[] modes = {"Overview", "Mined", "Placed"};
        for (int i = 0; i < modes.length; i++) {
            final int idx = i;
            ButtonWidget b = add(modes[i], cx + i * 64, 8, 62, () -> {
                statMode = idx;
                page = 0;
                needInit = true;
            });
            b.active = statMode != i;
        }
        if (statMode > 0) {
            primary = field(cx + 194, 8, cw - 194, "Search blocks", blockQuery, s -> {
                blockQuery = s;
                page = 0;
                needList = true;
            });
        }
    }

    private void statRows(MinecraftClient mc) {
        StatHandler sh = mc.player.getStatHandler();
        if (statMode == 0) {
            int mined = 0, placed = 0;
            for (Block b : Registries.BLOCK) mined += sh.getStat(Stats.MINED.getOrCreateStat(b));
            for (Item it : Registries.ITEM) {
                if (it instanceof BlockItem) placed += sh.getStat(Stats.USED.getOrCreateStat(it));
            }
            int diamonds = sh.getStat(Stats.MINED.getOrCreateStat(net.minecraft.block.Blocks.DIAMOND_ORE))
                    + sh.getStat(Stats.MINED.getOrCreateStat(net.minecraft.block.Blocks.DEEPSLATE_DIAMOND_ORE));
            int cm = sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.WALK_ONE_CM))
                    + sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.SPRINT_ONE_CM))
                    + sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.SWIM_ONE_CM))
                    + sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.AVIATE_ONE_CM));
            int kills = sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.MOB_KILLS));
            int deaths = sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.DEATHS));
            int jumps = sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.JUMP));
            int playTicks = sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.PLAY_TIME));
            long days = mc.world.getTimeOfDay() / 24000L;
            double km = cm / 100000.0;

            rows.add(new Row("World days survived: " + days, 0xFFFFFF));
            rows.add(new Row("Play time: " + fmt1(playTicks / 72000.0) + " hours", 0xFFFFFF));
            rows.add(new Row("Distance traveled: " + fmt1(km) + " km", 0xFFFFFF));
            rows.add(new Row("Diamond ore mined: " + diamonds, 0xFFFFFF));
            rows.add(new Row("Total blocks mined: " + mined + "     Blocks placed: " + placed, 0xFFFFFF));
            rows.add(new Row("Mob kills: " + kills + "     Deaths: " + deaths + "     Jumps: " + jumps, 0xFFFFFF));
            ClientStatAdv(rows);
            rows.add(new Row("", 0xFFFFFF));
            rows.add(new Row("Personal achievements:", 0xFFFF55));
            rows.add(milestone("Diamond Hunter - mine 64 diamond ore", diamonds >= 64));
            rows.add(milestone("Marathoner - travel 100 km", km >= 100));
            rows.add(milestone("Monster Slayer - 100 mob kills", kills >= 100));
            rows.add(milestone("Veteran - survive 100 world days", days >= 100));
            rows.add(milestone("Miner - mine 5000 blocks", mined >= 5000));
            rows.add(milestone("Builder - place 5000 blocks", placed >= 5000));
            return;
        }

        String q = blockQuery.toLowerCase(Locale.ROOT).trim();
        List<Map.Entry<String, Integer>> list = new ArrayList<>();
        if (statMode == 1) {
            for (Block b : Registries.BLOCK) {
                int n = sh.getStat(Stats.MINED.getOrCreateStat(b));
                if (n <= 0) continue;
                String nm = b.getName().getString();
                if (!q.isEmpty() && !nm.toLowerCase(Locale.ROOT).contains(q)) continue;
                list.add(Map.entry(nm, n));
            }
        } else {
            for (Item it : Registries.ITEM) {
                if (!(it instanceof BlockItem)) continue;
                int n = sh.getStat(Stats.USED.getOrCreateStat(it));
                if (n <= 0) continue;
                String nm = it.getName().getString();
                if (!q.isEmpty() && !nm.toLowerCase(Locale.ROOT).contains(q)) continue;
                list.add(Map.entry(nm, n));
            }
        }
        list.sort((a, b) -> b.getValue() - a.getValue());
        rows.add(new Row((statMode == 1 ? "Blocks mined: " : "Blocks placed: ") + list.size() + " different kinds", 0xFFFF55));
        for (Map.Entry<String, Integer> e : list) rows.add(new Row(e.getKey() + ":  " + e.getValue(), 0xFFFFFF));
    }

    private void ClientStatAdv(List<Row> out) {
        JsonObject s = ClientState.snap;
        if (s.has("advTotal") && num(s, "advTotal") > 0) {
            out.add(new Row("Advancements: " + num(s, "advDone") + " / " + num(s, "advTotal"), 0xFFFFFF));
        }
    }

    private Row milestone(String text, boolean done) {
        return new Row((done ? "[X] " : "[  ] ") + text, done ? 0x55FF55 : 0xAAAAAA);
    }

    // ------------------------------------------------------------------ 6 Bank

    private JsonObject team() {
        JsonObject s = ClientState.snap;
        return s.has("team") && s.get("team").isJsonObject() ? s.getAsJsonObject("team") : null;
    }

    private void controlsBank() {
        listTop = 32;
        if (team() == null) {
            primary = field(cx, 8, 150, "Team name", teamText, s -> teamText = s);
            add("Create", cx + 154, 8, 66, () -> HubClient.send("team_create", teamText));
            add("Join", cx + 224, 8, 66, () -> HubClient.send("team_join", teamText));
        } else {
            primary = field(cx, 8, 70, "Diamonds", amountText, s -> amountText = s);
            add("Deposit", cx + 74, 8, 64, () -> HubClient.send("deposit", amountText));
            add("Withdraw", cx + 142, 8, 70, () -> HubClient.send("withdraw", amountText));
            add("Leave", cx + 216, 8, 50, () -> HubClient.send("team_leave", ""));
        }
    }

    private void bankRows() {
        JsonObject t = team();
        if (t == null) {
            rows.add(new Row("You're not in a team. Type a name, then Create or Join.", 0xAAAAAA));
            rows.add(new Row("The team currency is diamonds, kept in a shared bank.", 0xAAAAAA));
            return;
        }
        rows.add(new Row("Team: " + str(t, "name", "?"), 0xFFFF55));
        rows.add(new Row("Shared funds: " + num(t, "balance") + " diamonds", 0x55FFFF));
        List<String> names = new ArrayList<>();
        for (JsonElement e : arr(t, "members")) names.add(e.getAsString());
        rows.add(new Row("Members: " + String.join(", ", names), 0xFFFFFF));
        rows.add(new Row("", 0xFFFFFF));
        rows.add(new Row("History (newest first):", 0xFFFF55));
        for (JsonElement e : arr(t, "history")) {
            JsonArray h = e.getAsJsonArray();
            long time = Long.parseLong(h.get(0).getAsString());
            rows.add(new Row(DATE.format(new Date(time)) + "  " + h.get(1).getAsString() + " " + h.get(2).getAsString(), 0xFFFFFF));
        }
    }

    // ------------------------------------------------------------------ 7 Recipes

    private void controlsRecipes() {
        listTop = 56;
        primary = field(cx, 8, cw, "Search recipes or ingredients", recipeQuery, s -> {
            recipeQuery = s;
            page = 0;
            needList = true;
        });
        add("Craftable only: " + (craftableOnly ? "ON" : "OFF"), cx, 30, 140, () -> {
            craftableOnly = !craftableOnly;
            page = 0;
            needInit = true;
        });
        add("Favorites only: " + (favOnly ? "ON" : "OFF"), cx + 144, 30, 140, () -> {
            favOnly = !favOnly;
            page = 0;
            needInit = true;
        });
    }

    private Map<Item, Integer> inventory(MinecraftClient mc) {
        Map<Item, Integer> inv = new HashMap<>();
        for (int i = 0; i < mc.player.getInventory().size(); i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (!s.isEmpty()) inv.merge(s.getItem(), s.getCount(), Integer::sum);
        }
        return inv;
    }

    private static boolean altMatches(Item item, String alt) {
        if (alt.startsWith("#")) {
            try {
                TagKey<Item> tag = TagKey.of(RegistryKeys.ITEM, Identifier.of(ClientState.ns(alt.substring(1))));
                return new ItemStack(item).isIn(tag);
            } catch (Exception e) {
                return false;
            }
        }
        return Registries.ITEM.getId(item).toString().equals(ClientState.ns(alt));
    }

    private static int have(String ing, Map<Item, Integer> inv) {
        int total = 0;
        for (String alt : ing.split("\\|")) {
            for (Map.Entry<Item, Integer> en : inv.entrySet()) {
                if (altMatches(en.getKey(), alt)) total += en.getValue();
            }
        }
        return total;
    }

    private static String ingName(String ing) {
        String[] alts = ing.split("\\|");
        String first = alts[0];
        String nm = first.startsWith("#") ? "any " + first.substring(1).replace("_", " ") : ClientState.itemName(first);
        return alts.length > 1 && !first.startsWith("#") ? nm + " (or similar)" : nm;
    }

    private static List<String> missing(ClientState.Recipe r, Map<Item, Integer> inv) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < r.ings.size(); i++) {
            int h = have(r.ings.get(i), inv);
            if (h < r.amts.get(i)) out.add((r.amts.get(i) - h) + " more " + ingName(r.ings.get(i)));
        }
        return out;
    }

    private static String typeLabel(String t) {
        if (t.startsWith("crafting")) return "crafting";
        return t.replace("_", " ");
    }

    private void recipeRows(MinecraftClient mc) {
        if (!ClientState.recipesLoaded) {
            rows.add(new Row("Loading recipes from the server...", 0xAAAAAA));
            return;
        }
        Map<Item, Integer> inv = inventory(mc);

        if (selRecipe != null) {
            ClientState.Recipe sel = null;
            for (ClientState.Recipe r : ClientState.recipes) if (r.id.equals(selRecipe)) sel = r;
            if (sel == null) {
                selRecipe = null;
            } else {
                final ClientState.Recipe r = sel;
                boolean fav = HubClient.data.favorites.contains(r.id);
                rows.add(new Row(r.name() + " x" + r.count + "  (" + typeLabel(r.type) + ")", 0xFFFF55)
                        .one("Back", () -> {
                            selRecipe = null;
                            page = 0;
                            needList = true;
                        })
                        .two(fav ? "-Fav" : "+Fav", () -> {
                            if (fav) HubClient.data.favorites.remove(r.id);
                            else HubClient.data.favorites.add(r.id);
                            HubClient.data.save();
                            needList = true;
                        }));
                for (int i = 0; i < r.ings.size(); i++) {
                    int h = have(r.ings.get(i), inv);
                    int need = r.amts.get(i);
                    rows.add(new Row("  " + Math.min(h, 999) + " / " + need + "  " + ingName(r.ings.get(i)),
                            h >= need ? 0x55FF55 : 0xFF5555));
                }
                List<String> miss = missing(r, inv);
                rows.add(new Row(miss.isEmpty() ? "You have everything!" : "Missing: " + String.join(", ", miss),
                        miss.isEmpty() ? 0x55FF55 : 0xFFAA00));
                rows.add(new Row("(Counts are approximate when ingredients overlap.)", 0xAAAAAA));
                return;
            }
        }

        String q = recipeQuery.toLowerCase(Locale.ROOT).trim();
        String qi = q.replace(' ', '_');
        int shown = 0;
        for (ClientState.Recipe r : ClientState.recipes) {
            boolean fav = HubClient.data.favorites.contains(r.id);
            if (favOnly && !fav) continue;
            if (!q.isEmpty()) {
                boolean ok = r.name().toLowerCase(Locale.ROOT).contains(q) || r.id.contains(qi);
                if (!ok) for (String ing : r.ings) if (ing.contains(qi)) ok = true;
                if (!ok) continue;
            }
            if (craftableOnly && !missing(r, inv).isEmpty()) continue;
            final String rid = r.id;
            rows.add(new Row((fav ? "* " : "") + r.name() + " x" + r.count + "  (" + typeLabel(r.type) + ")",
                    craftableOnly ? 0x55FF55 : 0xFFFFFF)
                    .one("View", () -> {
                        selRecipe = rid;
                        page = 0;
                        needList = true;
                    })
                    .two(fav ? "-Fav" : "+Fav", () -> {
                        if (fav) HubClient.data.favorites.remove(rid);
                        else HubClient.data.favorites.add(rid);
                        HubClient.data.save();
                        needList = true;
                    }));
            if (++shown >= 500) break;
        }
        if (shown == 0) rows.add(new Row("No recipes match.", 0xAAAAAA));
    }

    // ------------------------------------------------------------------ 8 Sleep

    private JsonObject sleep() {
        JsonObject s = ClientState.snap;
        return s.has("sleep") && s.get("sleep").isJsonObject() ? s.getAsJsonObject("sleep") : new JsonObject();
    }

    private boolean iVoted() {
        String me = str(ClientState.snap, "me", "");
        for (JsonElement e : arr(sleep(), "votes")) if (e.getAsString().equalsIgnoreCase(me)) return true;
        return false;
    }

    private void controlsSleep() {
        listTop = 32;
        boolean voted = iVoted();
        add(voted ? "Withdraw my vote" : "Vote to skip the night", cx, 8, 160,
                () -> HubClient.send(voted ? "sleep_unvote" : "sleep_vote", ""));
    }

    private void sleepRows() {
        JsonObject s = sleep();
        boolean night = s.has("night") && s.get("night").getAsBoolean();
        JsonArray votes = arr(s, "votes");
        rows.add(new Row("It is currently " + (night ? "NIGHT" : "daytime") + ".", night ? 0xFFAA00 : 0xFFFF55));
        rows.add(new Row("Votes: " + votes.size() + " / " + num(s, "needed") + " needed (majority of "
                + num(s, "online") + " online)", 0xFFFFFF));
        List<String> names = new ArrayList<>();
        for (JsonElement e : votes) names.add(e.getAsString());
        rows.add(new Row("Voted: " + (names.isEmpty() ? "nobody yet" : String.join(", ", names)), 0xFFFFFF));
        rows.add(new Row("When more than half of the players vote, the night is skipped.", 0xAAAAAA));
    }

    // ------------------------------------------------------------------ 9 Friends

    private void controlsFriends() {
        listTop = 32;
        primary = field(cx, 8, cw - 90, "Player name", friendText, s -> friendText = s);
        add("Add friend", cx + cw - 86, 8, 86, () -> {
            HubClient.send("friend_add", friendText);
            friendText = "";
            needInit = true;
        });
    }

    private void friendRows() {
        rows.add(new Row("Friends (both players must add each other):", 0xFFFF55));
        JsonArray fr = arr(ClientState.snap, "friends");
        if (fr.isEmpty()) rows.add(new Row("No friends yet.", 0xAAAAAA));
        for (JsonElement e : fr) {
            JsonObject j = e.getAsJsonObject();
            String n = str(j, "name", "?");
            boolean mutual = j.has("mutual") && j.get("mutual").getAsBoolean();
            boolean online = j.has("online") && j.get("online").getAsBoolean();
            rows.add(new Row(n + "  " + (mutual ? "(friends)" : "(waiting for them to add you)") + (online ? "  - online" : ""),
                    mutual ? 0x55FF55 : 0xAAAAAA)
                    .two("X", () -> HubClient.send("friend_remove", n)));
        }
        rows.add(new Row("", 0xFFFFFF));
        rows.add(new Row("Friend activity:", 0xFFFF55));
        JsonArray feed = arr(ClientState.snap, "feed");
        if (feed.isEmpty()) rows.add(new Row("Nothing yet.", 0xAAAAAA));
        for (JsonElement e : feed) {
            JsonObject j = e.getAsJsonObject();
            long time = j.get("time").getAsLong();
            rows.add(new Row(DATE.format(new Date(time)) + "  " + str(j, "a", "?") + " " + str(j, "t", ""), 0xFFFFFF));
        }
    }
}
