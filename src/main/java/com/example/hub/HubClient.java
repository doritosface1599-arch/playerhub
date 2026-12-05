package com.example.hub;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

public class HubClient implements ClientModInitializer {
    public static HubData data;
    public static KeyBinding openKey;
    private boolean wasDead = false;

    @Override
    public void onInitializeClient() {
        data = HubData.load();

        // Default key is F6. Players can rebind it in Options > Controls.
        openKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.playerhub.open",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_F6,
                "category.playerhub"));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openKey.wasPressed()) {
                if (client.player != null && client.currentScreen == null) {
                    client.setScreen(new HubScreen());
                }
            }
            trackDeath(client);
        });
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

    public static String dimName(MinecraftClient client) {
        return client.world.getRegistryKey().getValue().toString();
    }
}
