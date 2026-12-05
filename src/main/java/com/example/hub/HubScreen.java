package com.example.hub;

import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.network.packet.c2s.play.ClientStatusC2SPacket;
import net.minecraft.stat.StatHandler;
import net.minecraft.stat.Stats;
import net.minecraft.text.Text;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

public class HubScreen extends Screen {
    private static final String[] TABS = {"Dashboard", "Waypoints", "Deaths", "Stats"};
    private static final int[] COLORS = {0xFF5555, 0x55FF55, 0x5555FF, 0xFFFF55, 0xFF55FF, 0x55FFFF, 0xFFAA00};

    private static int tab = 0;          // remembers last tab
    private int colorIdx = 0;
    private TextFieldWidget nameField;
    private String pendingName = "";

    public HubScreen() {
        super(Text.literal("Player Hub"));
    }

    private int left() {
        return this.width / 2 - 150;
    }

    @Override
    protected void init() {
        MinecraftClient mc = MinecraftClient.getInstance();
        int l = left();

        // Tab buttons
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            ButtonWidget b = ButtonWidget.builder(Text.literal(TABS[i]), btn -> {
                tab = idx;
                this.clearAndInit();
            }).dimensions(l + i * 76, 15, 72, 20).build();
            b.active = (tab != i);
            addDrawableChild(b);
        }

        if (tab == 1) initWaypoints(l);
        if (tab == 3 && mc.getNetworkHandler() != null) {
            // Ask the server for fresh statistics
            mc.getNetworkHandler().sendPacket(
                    new ClientStatusC2SPacket(ClientStatusC2SPacket.Mode.REQUEST_STATS));
        }
    }

    private void initWaypoints(int l) {
        nameField = new TextFieldWidget(this.textRenderer, l, 45, 130, 20, Text.literal("Name"));
        nameField.setMaxLength(24);
        nameField.setPlaceholder(Text.literal("Waypoint name"));
        nameField.setText(pendingName);
        nameField.setChangedListener(s -> pendingName = s);
        addDrawableChild(nameField);

        addDrawableChild(ButtonWidget.builder(
                Text.literal("Color \u25A0").styled(s -> s.withColor(COLORS[colorIdx])),
                btn -> {
                    colorIdx = (colorIdx + 1) % COLORS.length;
                    this.clearAndInit();
                }).dimensions(l + 135, 45, 60, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("Add here"), btn -> {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc.player == null || mc.world == null) return;
            HubData.Waypoint w = new HubData.Waypoint();
            w.name = pendingName.isBlank() ? "Waypoint " + (HubClient.data.waypoints.size() + 1) : pendingName;
            w.x = mc.player.getBlockX();
            w.y = mc.player.getBlockY();
            w.z = mc.player.getBlockZ();
            w.dim = HubClient.dimName(mc);
            w.color = COLORS[colorIdx];
            HubClient.data.waypoints.add(w);
            HubClient.data.save();
            pendingName = "";
            this.clearAndInit();
        }).dimensions(l + 200, 45, 70, 20).build());

        // Delete buttons (first 8 waypoints shown)
        List<HubData.Waypoint> list = HubClient.data.waypoints;
        for (int i = 0; i < Math.min(8, list.size()); i++) {
            final int idx = i;
            addDrawableChild(ButtonWidget.builder(Text.literal("X"), btn -> {
                HubClient.data.waypoints.remove(idx);
                HubClient.data.save();
                this.clearAndInit();
            }).dimensions(l + 280, 75 + i * 14 - 3, 20, 13).build());
        }
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        super.render(ctx, mouseX, mouseY, delta); // draws background + widgets
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null || mc.world == null) return;

        int l = left();
        int y = 75;
        switch (tab) {
            case 0 -> {
                for (String line : dashboardLines(mc)) {
                    ctx.drawTextWithShadow(this.textRenderer, line, l, y, 0xFFFFFF);
                    y += 13;
                }
            }
            case 1 -> {
                List<HubData.Waypoint> list = HubClient.data.waypoints;
                if (list.isEmpty()) {
                    ctx.drawTextWithShadow(this.textRenderer, "No waypoints yet. Type a name and press Add here.", l, y, 0xAAAAAA);
                }
                for (int i = 0; i < Math.min(8, list.size()); i++) {
                    HubData.Waypoint w = list.get(i);
                    String text = w.name + "  " + w.x + ", " + w.y + ", " + w.z + "  " + distText(mc, w.x, w.z, w.dim);
                    ctx.drawTextWithShadow(this.textRenderer, text, l, y, 0xFF000000 | w.color);
                    y += 14;
                }
            }
            case 2 -> {
                List<HubData.Death> deaths = HubClient.data.deaths;
                if (deaths.isEmpty()) {
                    ctx.drawTextWithShadow(this.textRenderer, "No deaths recorded. Nice!", l, y - 30, 0xAAAAAA);
                } else {
                    HubData.Death last = deaths.get(deaths.size() - 1);
                    ctx.drawTextWithShadow(this.textRenderer, "Last death: " + last.x + ", " + last.y + ", " + last.z
                            + "  " + distText(mc, last.x, last.z, last.dim), l, y - 30, 0xFF5555);
                    ctx.drawTextWithShadow(this.textRenderer, "Items despawn after 5 minutes, so hurry!", l, y - 17, 0xAAAAAA);
                    SimpleDateFormat fmt = new SimpleDateFormat("MM/dd HH:mm");
                    int shown = 0;
                    for (int i = deaths.size() - 1; i >= 0 && shown < 8; i--, shown++) {
                        HubData.Death d = deaths.get(i);
                        ctx.drawTextWithShadow(this.textRenderer, fmt.format(new Date(d.time)) + "  "
                                + d.x + ", " + d.y + ", " + d.z + "  " + shortDim(d.dim), l, y, 0xFFFFFF);
                        y += 13;
                    }
                }
            }
            case 3 -> {
                for (String line : statLines(mc)) {
                    ctx.drawTextWithShadow(this.textRenderer, line, l, y - 25, 0xFFFFFF);
                    y += 13;
                }
            }
            default -> {
            }
        }
    }

    private List<String> dashboardLines(MinecraftClient mc) {
        List<String> out = new ArrayList<>();
        List<String> names = new ArrayList<>();
        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().getPlayerList().forEach(e -> names.add(e.getProfile().getName()));
        }
        out.add("Online (" + names.size() + "): " + String.join(", ", names));
        out.add("Health: " + String.format("%.1f", mc.player.getHealth()) + " / "
                + String.format("%.0f", mc.player.getMaxHealth()));
        out.add("Armor: " + mc.player.getArmor() + " / 20");
        out.add("Coordinates: " + mc.player.getBlockX() + ", " + mc.player.getBlockY() + ", " + mc.player.getBlockZ());
        out.add("Dimension: " + shortDim(HubClient.dimName(mc)));
        return out;
    }

    private List<String> statLines(MinecraftClient mc) {
        StatHandler sh = mc.player.getStatHandler();
        long days = mc.world.getTimeOfDay() / 24000L;
        int cm = sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.WALK_ONE_CM))
                + sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.SPRINT_ONE_CM))
                + sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.SWIM_ONE_CM))
                + sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.AVIATE_ONE_CM));
        int diamonds = sh.getStat(Stats.MINED.getOrCreateStat(Blocks.DIAMOND_ORE))
                + sh.getStat(Stats.MINED.getOrCreateStat(Blocks.DEEPSLATE_DIAMOND_ORE));
        int kills = sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.MOB_KILLS));
        int deaths = sh.getStat(Stats.CUSTOM.getOrCreateStat(Stats.DEATHS));

        List<String> out = new ArrayList<>();
        out.add("World day: " + days);
        out.add("Distance traveled: " + String.format("%.1f", cm / 100000.0) + " km");
        out.add("Diamond ore mined: " + diamonds);
        out.add("Mob kills: " + kills);
        out.add("Deaths: " + deaths);
        out.add("(Stats refresh a moment after opening this tab)");
        return out;
    }

    private static String distText(MinecraftClient mc, int x, int z, String dim) {
        if (!dim.equals(HubClient.dimName(mc))) return "(" + shortDim(dim) + ")";
        double dx = x - mc.player.getX();
        double dz = z - mc.player.getZ();
        return (int) Math.sqrt(dx * dx + dz * dz) + "m away";
    }

    private static String shortDim(String dim) {
        return dim.replace("minecraft:", "");
    }

    @Override
    public boolean shouldPause() {
        return false; // keep the world running in multiplayer-style
    }
}
