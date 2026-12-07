package com.example.hub;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Everything the server remembers (shared waypoints, friends, teams, events). Saved in the world folder. */
public class ServerState {
    public static class SharedWp {
        public String id, owner, name, dim;
        public int x, y, z, color;
    }

    public static class Team {
        public String name;
        public int balance;
        public List<String> members = new ArrayList<>();
        /** each entry: {timeMillis, playerName, text} */
        public List<String[]> history = new ArrayList<>();
    }

    public static class Event {
        public String actor, text;
        public long time;
    }

    public List<SharedWp> waypoints = new ArrayList<>();
    /** lowercase player name -> lowercase names they added as friends */
    public Map<String, List<String>> friends = new HashMap<>();
    public Set<String> shareCoords = new HashSet<>();
    public Map<String, Team> teams = new HashMap<>();
    public Map<String, String> playerTeam = new HashMap<>();
    public List<Event> events = new ArrayList<>();

    public transient Path path;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static ServerState load(Path p) {
        ServerState s = null;
        try {
            if (Files.exists(p)) s = GSON.fromJson(Files.readString(p), ServerState.class);
        } catch (Exception e) {
            e.printStackTrace();
        }
        if (s == null) s = new ServerState();
        s.path = p;
        return s;
    }

    public void save() {
        try {
            if (path != null) Files.writeString(path, GSON.toJson(this));
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public boolean follows(String a, String b) {
        List<String> l = friends.get(a);
        return l != null && l.contains(b);
    }

    /** Friends only when BOTH players added each other. */
    public boolean areFriends(String a, String b) {
        return follows(a, b) && follows(b, a);
    }
}
