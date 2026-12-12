package aigods;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * The standing features of the gods' world: champions, shrines, god wars, lasting curses and
 * blessings, and the favor leaderboard. Everything here runs on the server's main thread.
 */
final class Realm {
    private final GodsPlugin plugin;
    private final Store store;
    /** Players currently wearing a champion's star, so it can be taken off again. */
    private final Set<UUID> decorated = new HashSet<>();
    /** When each player last earned shrine favor, keyed by player id and god. */
    private final Map<String, Long> shrineBonus = new HashMap<>();
    /** Points per god in the war now being fought. Empty when the gods are at peace. */
    private final Map<String, Integer> warScore = new LinkedHashMap<>();
    /** Players already slain for points in this war, so trading kills earns nothing more. */
    private final Set<UUID> warSlain = new HashSet<>();
    private long warEnds;
    private long warLength;
    private BossBar warBar;

    Realm(GodsPlugin plugin, Store store) {
        this.plugin = plugin;
        this.store = store;
    }

    void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 100L, 200L);
        scheduleWar();
    }

    void stop() {
        if (warBar != null) {
            for (Player p : Bukkit.getOnlinePlayers()) {
                p.hideBossBar(warBar);
            }
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (decorated.contains(p.getUniqueId())) {
                p.displayName(null);
                p.playerListName(null);
            }
        }
    }

    private FileConfiguration cfg() {
        return plugin.getConfig();
    }

    /** Every ten seconds: keep marks and champion perks applied, and move the war along. */
    private void tick() {
        long now = System.currentTimeMillis();
        for (Player p : Bukkit.getOnlinePlayers()) {
            store.setName(p.getUniqueId(), p.getName());
            applyMarks(p, now);
        }
        updateChampions();
        updateWar(now);
    }

    // ---- Lasting curses and blessings --------------------------------------

    void applyMarks(Player p, long now) {
        for (God god : plugin.gods().values()) {
            long curse = store.curseUntil(p.getUniqueId(), god.key());
            if (curse > 0) {
                if (now >= curse) {
                    liftCurse(p, god, "The curse of " + god.name() + " fades with time.");
                } else {
                    give(p, cfg().getStringList("marks.curse-effects"), List.of("glowing", "slowness"));
                }
            }
            long bless = store.blessUntil(p.getUniqueId(), god.key());
            if (bless > 0) {
                if (now >= bless) {
                    store.setBless(p.getUniqueId(), god.key(), 0);
                    p.sendMessage(Component.text("The blessing of " + god.name() + " has faded.", NamedTextColor.GRAY));
                } else {
                    give(p, cfg().getStringList("marks.bless-effects"), List.of("speed", "haste"));
                }
            }
        }
    }

    void curse(Player p, God god, String why) {
        long minutes = Math.max(1, cfg().getLong("marks.curse-max-minutes", 60));
        store.setCurse(p.getUniqueId(), god.key(), why, System.currentTimeMillis() + minutes * 60_000L);
        p.sendMessage(Component.text("You have been cursed by " + god.name() + (why.isEmpty() ? "." : ": " + why)
                + " The curse stays until you atone.", god.color(), TextDecoration.BOLD));
        p.playSound(p.getLocation(), "minecraft:entity.elder_guardian.curse", 1f, 1f);
        applyMarks(p, System.currentTimeMillis());
    }

    /** Ends a curse. Returns false if the player was not cursed by this god. */
    boolean liftCurse(Player p, God god, String message) {
        if (store.curseUntil(p.getUniqueId(), god.key()) <= 0) {
            return false;
        }
        store.setCurse(p.getUniqueId(), god.key(), "", 0);
        for (String id : orDefault(cfg().getStringList("marks.curse-effects"), List.of("glowing", "slowness"))) {
            PotionEffectType type = effect(id);
            if (type != null) {
                p.removePotionEffect(type);
            }
        }
        p.sendMessage(Component.text(message, god.color()));
        return true;
    }

    void bless(Player p, God god, int minutes) {
        long max = Math.max(1, cfg().getLong("marks.bless-max-minutes", 30));
        long length = Math.max(1, Math.min(max, minutes));
        store.setBless(p.getUniqueId(), god.key(), System.currentTimeMillis() + length * 60_000L);
        p.sendMessage(Component.text("You carry the blessing of " + god.name() + " for " + length + " minutes.",
                god.color(), TextDecoration.BOLD));
        p.playSound(p.getLocation(), "minecraft:block.beacon.power_select", 1f, 1.2f);
        applyMarks(p, System.currentTimeMillis());
    }

    private void give(Player p, List<String> configured, List<String> fallback) {
        for (String id : orDefault(configured, fallback)) {
            PotionEffectType type = effect(id);
            if (type != null) {
                // Lasts a little longer than one tick of the timer, so it never flickers off.
                p.addPotionEffect(new PotionEffect(type, 320, 0, true, false, true));
            }
        }
    }

    private static List<String> orDefault(List<String> configured, List<String> fallback) {
        return configured == null || configured.isEmpty() ? fallback : configured;
    }

    private static PotionEffectType effect(String id) {
        String clean = id.toLowerCase(Locale.ROOT).trim();
        if (!clean.matches("[a-z0-9_]{1,48}")) {
            return null;
        }
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT).get(NamespacedKey.minecraft(clean));
    }

    // ---- Champions ----------------------------------------------------------

    /** The god this player is champion of, or null. */
    God championOf(UUID id) {
        for (God god : plugin.gods().values()) {
            if (store.champion(god.key()).equals(id.toString())) {
                return god;
            }
        }
        return null;
    }

    void updateChampions() {
        boolean on = cfg().getBoolean("champions.enabled", true);
        int min = cfg().getInt("champions.min-favor", 20);
        if (on) {
            for (God god : plugin.gods().values()) {
                String current = store.champion(god.key());
                UUID best = null;
                int bestFavor = min - 1;
                if (!current.isEmpty()) {
                    // The reigning champion keeps the title on a tie.
                    UUID reigning = UUID.fromString(current);
                    int favor = store.favor(reigning, god.key());
                    if (store.pledge(reigning).equals(god.key()) && favor >= min) {
                        best = reigning;
                        bestFavor = favor;
                    }
                }
                for (UUID id : store.followers(god.key())) {
                    int favor = store.favor(id, god.key());
                    if (favor > bestFavor) {
                        best = id;
                        bestFavor = favor;
                    }
                }
                String next = best == null ? "" : best.toString();
                if (!next.equals(current)) {
                    store.setChampion(god.key(), next);
                    announceChampion(god, current, best);
                }
            }
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            God god = on ? championOf(p.getUniqueId()) : null;
            if (god != null) {
                Component starred = Component.text("★ ", god.color()).append(Component.text(p.getName(), NamedTextColor.WHITE));
                p.displayName(starred);
                p.playerListName(starred);
                decorated.add(p.getUniqueId());
                String perk = cfg().getString("gods." + god.key() + ".champion-effect", switch (god.key()) {
                    case "mianite" -> "haste";
                    case "dianite" -> "fire_resistance";
                    default -> "speed";
                });
                give(p, List.of(perk), List.of());
            } else if (decorated.remove(p.getUniqueId())) {
                p.displayName(null);
                p.playerListName(null);
            }
        }
    }

    private void announceChampion(God god, String oldId, UUID newId) {
        String oldName = oldId.isEmpty() ? "" : store.name(UUID.fromString(oldId));
        if (newId == null) {
            if (!oldName.isEmpty()) {
                Bukkit.broadcast(Component.text(oldName + " is no longer the Champion of " + god.name() + ".", god.color()));
                plugin.remember("[champion] " + oldName + " lost the title Champion of " + god.name());
            }
            return;
        }
        String name = store.name(newId);
        Bukkit.broadcast(Component.text("★ " + name + " is now the Champion of " + god.name() + "!", god.color(),
                TextDecoration.BOLD));
        plugin.remember("[champion] " + name + " became the Champion of " + god.name()
                + (oldName.isEmpty() ? "" : ", taking the title from " + oldName));
        Player online = Bukkit.getPlayer(newId);
        if (online != null) {
            online.showTitle(Title.title(Component.text("CHAMPION", god.color(), TextDecoration.BOLD),
                    Component.text("of " + god.name(), NamedTextColor.GRAY)));
            online.playSound(online.getLocation(), "minecraft:ui.toast.challenge_complete", 1f, 1f);
            plugin.invoke(god, name + " now stands highest in your favor and has become your Champion"
                    + (oldName.isEmpty() ? "" : ", taking the title from " + oldName) + ". They wear your star and carry a"
                    + " lasting gift from you. Acknowledge your new champion in one or two sentences.", null, null);
        }
    }

    // ---- Shrines ------------------------------------------------------------

    /** The nearest shrine to this god within reach of the player, or null. */
    Location shrineNear(Player p, God god) {
        if (!cfg().getBoolean("shrines.enabled", true)) {
            return null;
        }
        Material material = Material.matchMaterial(cfg().getString("gods." + god.key() + ".shrine-block", switch (god.key()) {
            case "mianite" -> "gold_block";
            case "dianite" -> "netherrack";
            case "ianite" -> "amethyst_block";
            default -> "";
        }));
        if (material == null || material.isAir()) {
            return null;
        }
        int r = Math.max(1, Math.min(6, cfg().getInt("shrines.radius", 4)));
        Block centre = p.getLocation().getBlock();
        for (int dy = -r; dy <= r; dy++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    Block b = centre.getRelative(dx, dy, dz);
                    if (b.getType() == material && isFlame(b.getRelative(BlockFace.UP).getType())) {
                        return b.getLocation().add(0.5, 1.2, 0.5);
                    }
                }
            }
        }
        return null;
    }

    /** A shrine needs a flame on top: a torch, lantern, candle, campfire or fire. */
    private static boolean isFlame(Material m) {
        String n = m.name();
        return n.contains("TORCH") || n.contains("LANTERN") || n.contains("CANDLE") || n.contains("CAMPFIRE")
                || n.equals("FIRE") || n.equals("SOUL_FIRE");
    }

    /**
     * Called when a player prays. If they stand at a shrine to the god, shows it, grants the small
     * shrine favor (at most once per period) and returns words to add to what the god is told.
     */
    String prayAtShrine(Player p, God god) {
        Location shrine = shrineNear(p, god);
        if (shrine == null) {
            return "";
        }
        shrine.getWorld().spawnParticle(org.bukkit.Particle.ENCHANT, shrine, 80, 0.6, 0.8, 0.6, 0.5);
        shrine.getWorld().spawnParticle(org.bukkit.Particle.END_ROD, shrine, 15, 0.3, 0.6, 0.3, 0.02);
        p.playSound(shrine, "minecraft:block.amethyst_block.chime", 1f, 0.8f);
        long now = System.currentTimeMillis();
        String key = p.getUniqueId() + ":" + god.key();
        long every = cfg().getLong("shrines.bonus-minutes", 30) * 60_000L;
        Long last = shrineBonus.get(key);
        boolean earned = last == null || now - last >= every;
        if (earned) {
            shrineBonus.put(key, now);
            store.addFavor(p.getUniqueId(), god.key(), cfg().getInt("shrines.favor-bonus", 1));
        }
        p.sendMessage(Component.text("Your prayer rises from the shrine of " + god.name() + ".", god.color(),
                TextDecoration.ITALIC));
        return " (" + p.getName() + " is praying at a shrine they keep lit in your honor, which pleases you. Hear them"
                + " more warmly than a prayer shouted from anywhere.)";
    }

    // ---- God wars -----------------------------------------------------------

    private void scheduleWar() {
        int min = Math.max(5, cfg().getInt("wars.min-minutes", 60));
        int max = Math.max(min, cfg().getInt("wars.max-minutes", 180));
        long seconds = ThreadLocalRandom.current().nextLong(min * 60L, max * 60L + 1);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (cfg().getBoolean("wars.enabled", true) && plugin.awake()) {
                startWar(false);
            }
            scheduleWar();
        }, seconds * 20L);
    }

    boolean atWar() {
        return warEnds > 0;
    }

    /** Starts a contest between the gods. Unless forced, each side needs followers online. */
    String startWar(boolean forced) {
        if (atWar()) {
            return "The gods are already at war.";
        }
        int need = Math.max(1, cfg().getInt("wars.min-followers-each", 1));
        List<God> sides = new ArrayList<>();
        for (God god : plugin.gods().values()) {
            int online = 0;
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (store.pledge(p.getUniqueId()).equals(god.key())) {
                    online++;
                }
            }
            if (online >= need) {
                sides.add(god);
            }
        }
        if (sides.size() < 2) {
            if (!forced || plugin.gods().size() < 2) {
                return "A war needs followers of at least two gods online.";
            }
            sides = new ArrayList<>(plugin.gods().values());
        }
        warScore.clear();
        warSlain.clear();
        List<String> names = new ArrayList<>();
        for (God god : sides) {
            warScore.put(god.key(), 0);
            names.add(god.name());
        }
        int minutes = Math.max(1, cfg().getInt("wars.length-minutes", 10));
        warLength = minutes * 60_000L;
        warEnds = System.currentTimeMillis() + warLength;
        warBar = BossBar.bossBar(Component.text("God War"), 1f, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS);
        int playerPoints = cfg().getInt("wars.player-kill-points", 5);
        Title title = Title.title(Component.text("THE GODS ARE AT WAR", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text(String.join(" against ", names), NamedTextColor.GRAY));
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.showTitle(title);
            p.playSound(p.getLocation(), "minecraft:event.raid.horn", 1f, 1f);
        }
        Bukkit.broadcast(Component.text("The gods are at war for " + minutes + " minutes! Every hostile mob you slay earns"
                + " 1 point for your god" + (playerPoints > 0 ? ", and slaying a rival god's follower earns " + playerPoints : "")
                + ". The winning side will be blessed and the losers humbled.", NamedTextColor.GOLD));
        plugin.remember("[war] A god war began: " + String.join(" against ", names));
        updateWar(System.currentTimeMillis());
        God herald = sides.get(ThreadLocalRandom.current().nextInt(sides.size()));
        plugin.invoke(herald, "A GOD WAR has just begun between you and " + String.join(", ", names) + " (yourself included"
                + " in that list). For " + minutes + " minutes each side's followers earn points by slaying hostile mobs"
                + " and rival followers. Rally your followers in one or two fierce sentences.", null, null);
        return "The god war has begun.";
    }

    /** Counts a kill toward the war, if one is being fought. */
    void score(Player killer, Entity dead) {
        if (!atWar()) {
            return;
        }
        String side = store.pledge(killer.getUniqueId());
        if (!warScore.containsKey(side)) {
            return;
        }
        int points = 0;
        if (dead instanceof Player victim) {
            String theirs = store.pledge(victim.getUniqueId());
            // Each rival counts once per war, so two friends cannot trade kills for points.
            if (warScore.containsKey(theirs) && !theirs.equals(side) && warSlain.add(victim.getUniqueId())) {
                points = cfg().getInt("wars.player-kill-points", 5);
            }
        } else if (dead instanceof org.bukkit.entity.Enemy) {
            // Mobs from spawners do not count, so a grinder cannot win a war.
            org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason how = dead.getEntitySpawnReason();
            boolean farmed = how == org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.SPAWNER
                    || how == org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.TRIAL_SPAWNER
                    || how == org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.SPAWNER_EGG
                    || how == org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.COMMAND;
            points = farmed && !cfg().getBoolean("wars.count-spawner-mobs", false) ? 0 : 1;
        }
        if (points > 0) {
            warScore.merge(side, points, Integer::sum);
            updateWar(System.currentTimeMillis());
        }
    }

    private void updateWar(long now) {
        if (!atWar()) {
            return;
        }
        if (now >= warEnds) {
            endWar(false);
            return;
        }
        StringBuilder sb = new StringBuilder("God War:");
        for (Map.Entry<String, Integer> e : warScore.entrySet()) {
            God god = plugin.gods().get(e.getKey());
            sb.append("  ").append(god == null ? e.getKey() : god.name()).append(" ").append(e.getValue());
        }
        warBar.name(Component.text(sb.toString(), NamedTextColor.GOLD));
        warBar.progress(Math.max(0f, Math.min(1f, (warEnds - now) / (float) warLength)));
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.showBossBar(warBar);
        }
    }

    /** Ends the war and hands out the spoils. Returns a line for the admin. */
    String endWar(boolean cancelled) {
        if (!atWar()) {
            return "The gods are not at war.";
        }
        warEnds = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.hideBossBar(warBar);
        }
        Map<String, Integer> scores = new LinkedHashMap<>(warScore);
        warScore.clear();
        if (cancelled) {
            Bukkit.broadcast(Component.text("The gods have called off their war.", NamedTextColor.GOLD));
            return "War stopped.";
        }
        String winner = null;
        int best = -1;
        boolean tie = false;
        StringBuilder tally = new StringBuilder();
        for (Map.Entry<String, Integer> e : scores.entrySet()) {
            God god = plugin.gods().get(e.getKey());
            tally.append(tally.length() == 0 ? "" : ", ").append(god == null ? e.getKey() : god.name()).append(" ")
                    .append(e.getValue());
            if (e.getValue() > best) {
                best = e.getValue();
                winner = e.getKey();
                tie = false;
            } else if (e.getValue() == best) {
                tie = true;
            }
        }
        God won = tie ? null : plugin.gods().get(winner);
        if (won == null) {
            Bukkit.broadcast(Component.text("The god war ends in a draw (" + tally + "). No side is rewarded.",
                    NamedTextColor.GOLD));
            plugin.remember("[war] The god war ended in a draw: " + tally);
            return "War ended in a draw.";
        }
        Bukkit.broadcast(Component.text(won.name() + " has won the god war! (" + tally + ")", won.color(), TextDecoration.BOLD));
        plugin.remember("[war] " + won.name() + " won the god war: " + tally);
        int gain = cfg().getInt("wars.win-favor", 5);
        int loss = cfg().getInt("wars.lose-favor", 2);
        for (Player p : Bukkit.getOnlinePlayers()) {
            String side = store.pledge(p.getUniqueId());
            if (side.equals(won.key())) {
                store.addFavor(p.getUniqueId(), won.key(), gain);
                p.showTitle(Title.title(Component.text("VICTORY", won.color(), TextDecoration.BOLD),
                        Component.text(won.name() + " rewards you", NamedTextColor.GRAY)));
                p.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 600, 1));
                p.getWorld().spawnParticle(org.bukkit.Particle.FIREWORK, p.getLocation().add(0, 1, 0), 60, 1.0, 1.0, 1.0, 0.1);
                p.playSound(p.getLocation(), "minecraft:ui.toast.challenge_complete", 1f, 1f);
            } else if (scores.containsKey(side)) {
                God lost = plugin.gods().get(side);
                store.addFavor(p.getUniqueId(), side, -loss);
                p.showTitle(Title.title(Component.text("DEFEAT", NamedTextColor.DARK_GRAY, TextDecoration.BOLD),
                        Component.text((lost == null ? "Your god" : lost.name()) + " is displeased", NamedTextColor.GRAY)));
                p.getWorld().strikeLightningEffect(p.getLocation());
                p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 400, 0));
            }
        }
        plugin.invoke(won, "The god war is over and your followers won it (" + tally + "). They have been blessed and the"
                + " losers humbled. Gloat over your rivals in one or two sentences.", null, null);
        return "War ended.";
    }

    // ---- Leaderboard --------------------------------------------------------

    void showTop(org.bukkit.command.CommandSender to) {
        for (God god : plugin.gods().values()) {
            to.sendMessage(Component.text("— " + god.name() + " —", god.color(), TextDecoration.BOLD));
            List<String[]> rows = store.top(god.key(), 5);
            if (rows.isEmpty()) {
                to.sendMessage(Component.text("  No one has earned his favor yet.", NamedTextColor.GRAY));
            }
            String champion = store.champion(god.key());
            int place = 1;
            for (String[] row : rows) {
                boolean star = row[0].equals(champion);
                to.sendMessage(Component.text("  " + place++ + ". " + (star ? "★ " : "") + row[1] + "  " + row[2]
                        + (star ? "  (Champion)" : ""), star ? god.color() : NamedTextColor.WHITE));
            }
        }
    }
}
