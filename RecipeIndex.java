package com.example.hub;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resource.Resource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Identifier;

import java.io.BufferedReader;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Builds a compact list of every recipe (including datapack/modded ones) by reading the recipe JSON files.
 * Each entry: [recipeId, outputId, outputCount, type, [[ingredient, amount], ...]]
 * An ingredient is "item_id", "#tag_id", or alternatives joined with "|".
 */
public class RecipeIndex {

    public static String build(MinecraftServer server) {
        JsonArray out = new JsonArray();
        Map<Identifier, Resource> found =
                server.getResourceManager().findResources("recipe", id -> id.getPath().endsWith(".json"));
        for (Map.Entry<Identifier, Resource> en : found.entrySet()) {
            try (BufferedReader r = en.getValue().getReader()) {
                JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
                JsonArray rec = parse(en.getKey(), o);
                if (rec != null) out.add(rec);
            } catch (Exception ignored) {
                // skip recipes we can't read
            }
        }
        return out.toString();
    }

    private static JsonArray parse(Identifier file, JsonObject o) {
        if (!o.has("result")) return null;
        JsonElement re = o.get("result");
        String outId;
        int count = 1;
        if (re.isJsonPrimitive()) {
            outId = re.getAsString();
        } else if (re.isJsonObject()) {
            JsonObject ro = re.getAsJsonObject();
            if (ro.has("id")) outId = ro.get("id").getAsString();
            else if (ro.has("item")) outId = ro.get("item").getAsString();
            else return null;
            if (ro.has("count")) count = ro.get("count").getAsInt();
        } else {
            return null;
        }

        String type = o.has("type") ? strip(o.get("type").getAsString()) : "crafting";
        Map<String, Integer> ings = new LinkedHashMap<>();

        if (o.has("pattern") && o.has("key")) {
            JsonObject key = o.getAsJsonObject("key");
            for (JsonElement line : o.getAsJsonArray("pattern")) {
                for (char c : line.getAsString().toCharArray()) {
                    if (c == ' ') continue;
                    JsonElement k = key.get(String.valueOf(c));
                    if (k != null) ings.merge(ing(k), 1, Integer::sum);
                }
            }
        }
        if (o.has("ingredients") && o.get("ingredients").isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray("ingredients")) ings.merge(ing(e), 1, Integer::sum);
        }
        for (String k : new String[]{"ingredient", "template", "base", "addition", "input", "material"}) {
            if (o.has(k)) ings.merge(ing(o.get(k)), 1, Integer::sum);
        }

        String path = file.getPath();
        path = path.substring("recipe/".length(), path.length() - ".json".length());
        String rid = file.getNamespace().equals("minecraft") ? path : file.getNamespace() + ":" + path;

        JsonArray a = new JsonArray();
        a.add(rid);
        a.add(strip(outId));
        a.add(count);
        a.add(type);
        JsonArray ia = new JsonArray();
        for (Map.Entry<String, Integer> e : ings.entrySet()) {
            JsonArray pair = new JsonArray();
            pair.add(e.getKey());
            pair.add(e.getValue());
            ia.add(pair);
        }
        a.add(ia);
        return a;
    }

    private static String ing(JsonElement e) {
        if (e.isJsonPrimitive()) return strip(e.getAsString());
        if (e.isJsonArray()) {
            StringJoiner j = new StringJoiner("|");
            for (JsonElement x : e.getAsJsonArray()) j.add(ing(x));
            return j.toString();
        }
        if (e.isJsonObject()) {
            JsonObject o = e.getAsJsonObject();
            if (o.has("item")) return strip(o.get("item").getAsString());
            if (o.has("tag")) return "#" + strip(o.get("tag").getAsString());
        }
        return "unknown";
    }

    private static String strip(String s) {
        if (s.startsWith("#")) return "#" + noNs(s.substring(1));
        return noNs(s);
    }

    private static String noNs(String s) {
        return s.startsWith("minecraft:") ? s.substring("minecraft:".length()) : s;
    }
}
