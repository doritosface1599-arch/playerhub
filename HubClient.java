package com.example.hub;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.MerchantScreen;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ItemEnchantmentsComponent;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.entity.passive.MerchantEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.util.ActionResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.village.TradeOffer;
import net.minecraft.village.TradeOfferList;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

public class HubClient implements ClientModInitializer {
    public static HubData data;
    public static KeyBinding openKey;
    private boolean wasDead = false;
    private MerchantScreen lastMerchant;
    private static BlockPos lastVillager = BlockPos.ORIGIN;

    @Override
    public void onInitializeClient() {
        data = HubData.load();

        // Default key is F6. Players can rebind it in Options > Controls.
        openKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.playerhub.open",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_F6,
                "category.playerhub"));

        ClientPlayNetworking.registerGlobalReceiver(HubPackets.Reply.ID, (payload, context) -> {
            try {
                switch (payload.type()) {
                    case "state" -> {
                        if (!payload.json().equals(ClientState.snapRaw)) {
                            ClientState.snapRaw = payload.json();
                            ClientState.snap = JsonParser.parseString(payload.json()).getAsJsonObject();
                            ClientState.version++;
                            if (ClientState.snap.has("status") && !ClientState.snap.get("status").getAsString().isEmpty()) {
                                ClientState.status = ClientState.snap.get("status").getAsString();
                            }
                        }
                    }
                    case "storage" -> {
                        ClientState.storage = JsonParser.parseString(payload.json()).getAsJsonArray();
                        ClientState.storageVersion++;
                        ClientState.status = ClientState.storage.isEmpty() ? "No matching items found nearby." : "";
                    }
                    case "recipes" -> {
                        List<ClientState.Recipe> list = new ArrayList<>();
                        JsonArray arr = JsonParser.parseString(payload.json()).getAsJsonArray();
                        for (JsonElement e : arr) {
                            JsonArray a = e.getAsJsonArray();
                            ClientState.Recipe r = new ClientState.Recipe();
                            r.id = a.get(0).getAsString();
                            r.out = a.get(1).getAsString();
                            r.count = a.get(2).getAsInt();
                            r.type = a.get(3).getAsString();
                            for (JsonElement ie : a.get(4).getAsJsonArray()) {
                                JsonArray pr = ie.getAsJsonArray();
                                r.ings.add(pr.get(0).getAsString());
                                r.amts.add(pr.get(1).getAsInt());
                            }
                            list.add(r);
                        }
                        ClientState.recipes = list;
                        ClientState.recipesLoaded = true;
                        ClientState.recipesVersion++;
                    }
                    default -> {
                    }
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> ClientState.reset());

        // Remember which villager you last right-clicked (for the trade tracker)
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (world.isClient && entity instanceof MerchantEntity) {
                lastVillager = entity.getBlockPos();
            }
            return ActionResult.PASS;
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openKey.wasPressed()) {
                if (client.player != null && client.currentScreen == null) {
                    client.setScreen(new HubScreen());
                }
            }
            trackDeath(client);
            trackTrades(client);
        });
    }

    /** Send a request to the server part of the mod. */
    public static void send(String action, String arg) {
        if (ClientPlayNetworking.canSend(HubPackets.Request.ID)) {
            ClientPlayNetworking.send(new HubPackets.Request(action, arg));
        } else {
            ClientState.status = "This server doesn't have Player Hub installed, so shared features are off.";
        }
    }

    private void trackDeath(MinecraftClient client) {
        if (client.player == null || client.world == null) {
            wasDead = false;
            return;
        }
        boolean dead = client.player.getHealth() <= 0;
        if (dead && !wasDead) {
            HubData.Death d = new HubData.Death();
            d.x = client.player.getBlockX();
            d.y = client.player.getBlockY();
            d.z = client.player.getBlockZ();
            d.dim = dimName(client);
            d.time = System.currentTimeMillis();
            data.deaths.add(d);
            data.save();
        }
        wasDead = dead;
    }

    private void trackTrades(MinecraftClient client) {
        if (client.currentScreen instanceof MerchantScreen ms) {
            if (ms != lastMerchant) {
                TradeOfferList offers = ms.getScreenHandler().getRecipes();
                if (offers != null && !offers.isEmpty()) {
                    lastMerchant = ms;
                    recordTrades(ms, offers);
                }
            }
        } else {
            lastMerchant = null;
        }
    }

    private static String desc(ItemStack s) {
        return s.getCount() + "x " + s.getName().getString();
    }

    private static String enchants(ItemStack s) {
        ItemEnchantmentsComponent c = s.get(DataComponentTypes.STORED_ENCHANTMENTS);
        if (c == null || c.isEmpty()) c = s.get(DataComponentTypes.ENCHANTMENTS);
        if (c == null || c.isEmpty()) return "";
        List<String> names = new ArrayList<>();
        for (Object2IntMap.Entry<RegistryEntry<Enchantment>> e : c.getEnchantmentEntries()) {
            names.add(Enchantment.getName(e.getKey(), e.getIntValue()).getString());
        }
        return String.join(", ", names);
    }

    private void recordTrades(MerchantScreen ms, TradeOfferList offers) {
        String villager = ms.getTitle().getString();
        boolean changed = false;
        for (TradeOffer offer : offers) {
            ItemStack b1 = offer.getDisplayedFirstBuyItem();
            ItemStack b2 = offer.getDisplayedSecondBuyItem();
            ItemStack sell = offer.getSellItem();
            String buy = desc(b1) + (b2.isEmpty() ? "" : " + " + desc(b2));
            String sellText = desc(sell);
            String ench = enchants(sell);

            boolean exists = false;
            for (HubData.Trade t : data.trades) {
                if (t.villager.equals(villager) && t.x == lastVillager.getX() && t.y == lastVillager.getY()
                        && t.z == lastVillager.getZ() && t.buy.equals(buy) && t.sell.equals(sellText)
                        && t.ench.equals(ench)) {
                    t.time = System.currentTimeMillis();
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                HubData.Trade t = new HubData.Trade();
                t.villager = villager;
                t.x = lastVillager.getX();
                t.y = lastVillager.getY();
                t.z = lastVillager.getZ();
                t.buy = buy;
                t.sell = sellText;
                t.ench = ench;
                t.time = System.currentTimeMillis();
                data.trades.add(t);
                changed = true;
            }
        }
        while (data.trades.size() > 500) data.trades.remove(0);
        if (changed) data.save();
    }

    public static String dimName(MinecraftClient client) {
        return client.world.getRegistryKey().getValue().toString();
    }
}
