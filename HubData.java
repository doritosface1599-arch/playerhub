package com.example.hub;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Your personal data. Stored as JSON in the Minecraft config folder. */
public class HubData {
    public static class Waypoint {
        public String name;
        public int x, y, z;
        public String dim;
        public int color;
    }

    public static class Death {
        public int x, y, z;
        public String dim;
        public long time;
    }

    public static class Trade {
        public String villager, buy, sell, ench;
        public int x, y, z;
        public long time;
    }

    public List<Waypoint> waypoints = new ArrayList<>();
    public List<Death> deaths = new ArrayList<>();
    public List<Trade> trades = new ArrayList<>();
    public List<String> favorites = new ArrayList<>();

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("playerhub.json");
    }

    public static HubData load() {
        try {
            Path p = file();
            if (Files.exists(p)) {
                HubData d = GSON.fromJson(Files.readString(p), HubData.class);
                if (d != null) return d;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return new HubData();
    }

    public void save() {
        try {
            Files.writeString(file(), GSON.toJson(this));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
