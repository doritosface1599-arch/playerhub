package com.example.hub;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.List;

/** The latest information the server has sent to this client. */
public class ClientState {
    public static JsonObject snap = new JsonObject();
    public static String snapRaw = "";
    public static int version = 0;

    public static JsonArray storage = new JsonArray();
    public static int storageVersion = 0;

    public static List<Recipe> recipes = new ArrayList<>();
    public static boolean recipesLoaded = false;
    public static boolean recipesRequested = false;
    public static int recipesVersion = 0;

    public static String status = "";

    public static void reset() {
        snap = new JsonObject();
        snapRaw = "";
        version++;
        storage = new JsonArray();
        recipes = new ArrayList<>();
        recipesLoaded = false;
        recipesRequested = false;
        status = "";
    }

    public static class Recipe {
        public String id, out, type;
        public int count;
        public List<String> ings = new ArrayList<>();
        public List<Integer> amts = new ArrayList<>();
        private String name;

        public String name() {
            if (name == null) name = itemName(out);
            return name;
        }
    }

    public static String ns(String s) {
        return s.contains(":") ? s : "minecraft:" + s;
    }

    public static String itemName(String id) {
        try {
            return Registries.ITEM.get(Identifier.of(ns(id))).getName().getString();
        } catch (Exception e) {
            return id;
        }
    }
}
