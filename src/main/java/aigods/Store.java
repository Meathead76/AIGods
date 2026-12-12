package aigods;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;

/** Remembers each player's god, favor and quest, and each god's notes. Saved to data.yml. */
final class Store {
    private final File file;
    private final YamlConfiguration yaml;

    Store(File file) {
        this.file = file;
        this.yaml = YamlConfiguration.loadConfiguration(file);
    }

    synchronized String pledge(UUID id) {
        return yaml.getString("players." + id + ".god", "");
    }

    synchronized void setPledge(UUID id, String god) {
        yaml.set("players." + id + ".god", god);
    }

    synchronized int favor(UUID id, String god) {
        return yaml.getInt("players." + id + ".favor." + god, 0);
    }

    synchronized int addFavor(UUID id, String god, int delta) {
        int v = Math.max(-100, Math.min(100, favor(id, god) + delta));
        yaml.set("players." + id + ".favor." + god, v);
        return v;
    }

    synchronized String quest(UUID id, String god) {
        return yaml.getString("players." + id + ".quest." + god, "");
    }

    synchronized void setQuest(UUID id, String god, String quest) {
        yaml.set("players." + id + ".quest." + god, quest == null || quest.isBlank() ? null : quest);
    }

    synchronized long lastGift(UUID id, String god) {
        return yaml.getLong("players." + id + ".lastGift." + god, 0L);
    }

    synchronized void setLastGift(UUID id, String god, long when) {
        yaml.set("players." + id + ".lastGift." + god, when);
    }

    synchronized long lastSwitch(UUID id) {
        return yaml.getLong("players." + id + ".lastSwitch", 0L);
    }

    synchronized void setLastSwitch(UUID id, long when) {
        yaml.set("players." + id + ".lastSwitch", when);
    }

    synchronized List<String> notes(String god) {
        return new ArrayList<>(yaml.getStringList("gods." + god + ".notes"));
    }

    synchronized void addNote(String god, String note) {
        List<String> notes = notes(god);
        notes.add(note);
        while (notes.size() > 20) {
            notes.remove(0);
        }
        yaml.set("gods." + god + ".notes", notes);
    }

    synchronized String name(UUID id) {
        return yaml.getString("players." + id + ".name", "someone");
    }

    synchronized void setName(UUID id, String name) {
        if (!name.equals(yaml.getString("players." + id + ".name"))) {
            yaml.set("players." + id + ".name", name);
        }
    }

    /** Every player pledged to this god, online or not. */
    synchronized List<UUID> followers(String god) {
        List<UUID> out = new ArrayList<>();
        org.bukkit.configuration.ConfigurationSection players = yaml.getConfigurationSection("players");
        if (players != null) {
            for (String key : players.getKeys(false)) {
                if (god.equals(players.getString(key + ".god"))) {
                    try {
                        out.add(UUID.fromString(key));
                    } catch (IllegalArgumentException ignored) {
                        // Not a player id. Skip it.
                    }
                }
            }
        }
        return out;
    }

    /** The players with the most favor with a god: rows of id, name, favor. Zero and below are left out. */
    synchronized List<String[]> top(String god, int limit) {
        List<String[]> rows = new ArrayList<>();
        org.bukkit.configuration.ConfigurationSection players = yaml.getConfigurationSection("players");
        if (players != null) {
            for (String key : players.getKeys(false)) {
                int favor = players.getInt(key + ".favor." + god, 0);
                if (favor > 0) {
                    rows.add(new String[] {key, players.getString(key + ".name", "someone"), String.valueOf(favor)});
                }
            }
        }
        rows.sort((a, b) -> Integer.parseInt(b[2]) - Integer.parseInt(a[2]));
        return rows.size() > limit ? new ArrayList<>(rows.subList(0, limit)) : rows;
    }

    synchronized String champion(String god) {
        return yaml.getString("champions." + god, "");
    }

    synchronized void setChampion(String god, String id) {
        yaml.set("champions." + god, id == null || id.isEmpty() ? null : id);
    }

    /** When a god's curse on a player ends, or 0 if there is none. */
    synchronized long curseUntil(UUID id, String god) {
        return yaml.getLong("players." + id + ".curse." + god + ".until", 0L);
    }

    synchronized String curseWhy(UUID id, String god) {
        return yaml.getString("players." + id + ".curse." + god + ".why", "");
    }

    synchronized void setCurse(UUID id, String god, String why, long until) {
        if (until <= 0) {
            yaml.set("players." + id + ".curse." + god, null);
        } else {
            yaml.set("players." + id + ".curse." + god + ".until", until);
            yaml.set("players." + id + ".curse." + god + ".why", why);
        }
    }

    synchronized long blessUntil(UUID id, String god) {
        return yaml.getLong("players." + id + ".bless." + god, 0L);
    }

    synchronized void setBless(UUID id, String god, long until) {
        yaml.set("players." + id + ".bless." + god, until <= 0 ? null : until);
    }

    /** One stack that one player took from another. */
    record Theft(String id, UUID thief, UUID victim, org.bukkit.inventory.ItemStack item, long when) {}

    synchronized void addTheft(UUID thief, UUID victim, org.bukkit.inventory.ItemStack item, long when, long keepMillis) {
        // Drop what is too old, and the oldest entries once the ledger is long.
        List<Theft> all = thefts();
        for (int i = 0; i < all.size(); i++) {
            if (when - all.get(i).when() > keepMillis || all.size() - i > 300) {
                yaml.set("thefts." + all.get(i).id(), null);
            }
        }
        String id = Long.toString(when, 36) + Integer.toString((int) (Math.random() * 46655), 36);
        yaml.set("thefts." + id + ".thief", thief.toString());
        yaml.set("thefts." + id + ".victim", victim.toString());
        yaml.set("thefts." + id + ".when", when);
        yaml.set("thefts." + id + ".item", item);
    }

    /** Every theft on record, oldest first. */
    synchronized List<Theft> thefts() {
        List<Theft> out = new ArrayList<>();
        org.bukkit.configuration.ConfigurationSection section = yaml.getConfigurationSection("thefts");
        if (section != null) {
            for (String id : section.getKeys(false)) {
                try {
                    org.bukkit.inventory.ItemStack item = section.getItemStack(id + ".item");
                    if (item != null) {
                        out.add(new Theft(id, UUID.fromString(section.getString(id + ".thief", "")),
                                UUID.fromString(section.getString(id + ".victim", "")), item, section.getLong(id + ".when")));
                    }
                } catch (RuntimeException ignored) {
                    // A damaged entry. Skip it.
                }
            }
        }
        out.sort((a, b) -> Long.compare(a.when(), b.when()));
        return out;
    }

    synchronized void removeTheft(String id) {
        yaml.set("thefts." + id, null);
    }

    synchronized void setTheftItem(String id, org.bukkit.inventory.ItemStack item) {
        yaml.set("thefts." + id + ".item", item);
    }

    /** Forgets one player's pledge, favor, quests and gift timers. */
    synchronized void resetPlayer(UUID id) {
        yaml.set("players." + id, null);
    }

    /** Forgets every player and every god's notes. */
    synchronized void resetAll() {
        yaml.set("players", null);
        yaml.set("gods", null);
        yaml.set("champions", null);
        yaml.set("thefts", null);
    }

    synchronized void save() {
        try {
            yaml.save(file);
        } catch (IOException e) {
            throw new IllegalStateException("Could not save " + file, e);
        }
    }
}
