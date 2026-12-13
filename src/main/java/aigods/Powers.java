package aigods;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * The fixed list of things a god can do. The AI only chooses a power and its details.
 * Every value is checked here, so nothing a player types can become a raw command.
 */
final class Powers {
    private static final Pattern ID = Pattern.compile("[a-z0-9_]{1,48}");

    private final GodsPlugin plugin;
    private final Store store;
    private final Set<String> blockedItems = new HashSet<>();
    private final Set<String> allowedMobs = new HashSet<>();
    private final Set<String> allowedEffects = new HashSet<>();
    private final Map<UUID, Long> lastPunish = new HashMap<>();
    /** Recent punishment times per victim, for the hourly cap. */
    private final Map<UUID, java.util.ArrayDeque<Long>> punishTimes = new HashMap<>();
    private final Map<UUID, Long> lastRespawn = new HashMap<>();
    /** Favor a god has granted each player in the current hour: {window start, amount}. Keyed by player and god. */
    private final Map<String, long[]> favorGained = new HashMap<>();
    private final Map<UUID, Long> lastRestore = new HashMap<>();
    private final int maxFavorPerHour;
    private final int maxPunishPerHour;
    private final int respawnProtectionSeconds;
    private final int restoreCooldownMinutes;
    private final int giftCooldownMinutes;
    private final int maxGift;
    private final int punishCooldownSeconds;
    private final int maxMobs;
    private final int maxEffectSeconds;
    private final boolean lightningDamages;
    private final boolean punishments;
    private final boolean banish;
    private final int banishSkyHeight;
    private final int banishDistance;
    private final boolean enchantedGifts;
    private final int maxEnchantments;
    private final int minFavorGift;
    private final int minFavorEnchanted;
    private final int giftFavorCost;
    private final int maxFavorGain;

    Powers(GodsPlugin plugin, Store store, FileConfiguration c) {
        this.plugin = plugin;
        this.store = store;
        addAll(blockedItems, c.getStringList("blocked-items"));
        addAll(allowedMobs, c.getStringList("allowed-mobs"));
        addAll(allowedEffects, c.getStringList("allowed-effects"));
        giftCooldownMinutes = c.getInt("limits.gift-cooldown-minutes", 20);
        maxGift = c.getInt("limits.max-gift-amount", 8);
        // When the gods are unhinged they smite far more freely, whatever the calmer settings say.
        boolean unhinged = plugin.intensity().equals("unhinged");
        punishCooldownSeconds = unhinged ? Math.min(c.getInt("limits.punish-cooldown-seconds", 90),
                c.getInt("behavior.unhinged-punish-cooldown-seconds", 20)) : c.getInt("limits.punish-cooldown-seconds", 90);
        maxMobs = c.getInt("limits.max-mobs", 10);
        banish = c.getBoolean("limits.banish-enabled", true);
        banishSkyHeight = c.getInt("limits.banish-sky-height", 18);
        banishDistance = c.getInt("limits.banish-distance", 400);
        maxEffectSeconds = c.getInt("limits.max-effect-seconds", 120);
        lightningDamages = c.getBoolean("limits.lightning-damages", true);
        punishments = c.getBoolean("limits.punishments-enabled", true);
        enchantedGifts = c.getBoolean("limits.enchanted-gifts", true);
        maxEnchantments = c.getInt("limits.max-enchantments", 3);
        minFavorGift = c.getInt("limits.min-favor-for-gift", 10);
        minFavorEnchanted = c.getInt("limits.min-favor-for-enchanted-gift", 25);
        giftFavorCost = c.getInt("limits.gift-favor-cost", 5);
        maxFavorGain = c.getInt("limits.max-favor-gain", 3);
        maxFavorPerHour = c.getInt("limits.max-favor-per-hour", 10);
        maxPunishPerHour = unhinged ? Math.max(c.getInt("limits.max-punishments-per-hour", 6),
                c.getInt("behavior.unhinged-punishments-per-hour", 30)) : c.getInt("limits.max-punishments-per-hour", 6);
        respawnProtectionSeconds = unhinged ? Math.min(c.getInt("limits.respawn-protection-seconds", 60), 20)
                : c.getInt("limits.respawn-protection-seconds", 60);
        restoreCooldownMinutes = c.getInt("ianite.restore-cooldown-minutes", 60);
    }

    private static void addAll(Set<String> set, List<String> values) {
        for (String v : values) {
            set.add(v.toLowerCase(Locale.ROOT));
        }
    }

    /** Text placed in the god's instructions describing what he may do. */
    String describe() {
        return String.join("\n",
                "- {\"power\":\"gift\",\"player\":NAME,\"item\":ITEM_ID,\"amount\":1-" + maxGift + "} gives an item. ITEM_ID is a"
                        + " Minecraft item id such as diamond, golden_apple, iron_sword, cooked_beef. Each player can only"
                        + " receive a gift from you every " + giftCooldownMinutes + " minutes. Gifts must be earned: the gift"
                        + " silently fails unless the player's favor with you is at least " + minFavorGift + " (at least "
                        + minFavorEnchanted + " for an enchanted or named item), and each gift costs the player " + giftFavorCost
                        + " favor. If someone has not earned it yet, tell them what they must do instead."
                        + (enchantedGifts ? " For a special reward you may add \"enchantments\":{ENCHANT_ID:LEVEL,...} (up to "
                        + maxEnchantments + ", such as sharpness, efficiency, unbreaking, fortune, protection, looting,"
                        + " fire_aspect, mending, power, feather_falling) and \"name\":TEXT to give the item a custom name."
                        + " Enchanted or named gifts are single items and should be very rare." : ""),
                "- {\"power\":\"pledge\",\"player\":NAME} accepts NAME as your follower. Use it only when that player"
                        + " has just clearly said, in their own words, that they pledge themselves to you.",
                "- {\"power\":\"lightning\",\"player\":NAME} strikes lightning at the player.",
                "- {\"power\":\"spawn_mobs\",\"player\":NAME,\"mob\":MOB_ID,\"count\":1-" + maxMobs + "} summons mobs beside"
                        + " the player. MOB_ID is one of: " + String.join(", ", allowedMobs) + ".",
                "- {\"power\":\"banish\",\"player\":NAME,\"place\":\"sky\"|\"wilds\"} casts the player away as a punishment."
                        + " \"sky\" hurls them high into the air to fall. \"wilds\" flings them a few hundred blocks away"
                        + " into unknown land, in darkness. A harsher smiting than lightning, for real offences.",
                "- {\"power\":\"effect\",\"player\":NAME,\"effect\":EFFECT_ID,\"seconds\":5-" + maxEffectSeconds
                        + ",\"level\":1-3} applies a potion effect. EFFECT_ID is one of: " + String.join(", ", allowedEffects) + ".",
                "- {\"power\":\"curse\",\"player\":NAME,\"text\":HOW_TO_ATONE} lays a lasting curse: the player glows so"
                        + " all can find them and is slowed, until you lift it. For serious wrongs only. TEXT tells them"
                        + " what they must do to atone.",
                "- {\"power\":\"lift_curse\",\"player\":NAME} ends your curse on the player. Use it once they have atoned.",
                "- {\"power\":\"bless\",\"player\":NAME,\"minutes\":1-30} lays a lasting blessing (swiftness and haste)."
                        + " A rare reward for a great deed or a won contest.",
                "- {\"power\":\"heal\",\"player\":NAME} restores health and hunger.",
                "- {\"power\":\"ignite\",\"player\":NAME,\"seconds\":1-8} sets the player on fire.",
                "- {\"power\":\"weather\",\"type\":\"clear\"|\"rain\"|\"thunder\"} changes the weather.",
                "- {\"power\":\"time\",\"type\":\"day\"|\"night\"} changes the time.",
                "- {\"power\":\"whisper\",\"player\":NAME,\"text\":TEXT} speaks privately to one player. Nobody else sees it."
                        + " Use it for secrets, private quests, warnings, temptations, and to answer private prayers.",
                "- {\"power\":\"title\",\"player\":NAME,\"text\":TEXT} shows large text on the player's screen.",
                "- {\"power\":\"favor\",\"player\":NAME,\"change\":-10 to " + maxFavorGain + "} raises or lowers the player's"
                        + " favor with you. Raise it only for real deeds: a completed quest, an accepted offering, loyalty shown"
                        + " over time, or something you witnessed in the events. Words and flattery alone earn at most 1.",
                "- {\"power\":\"take_offering\",\"player\":NAME} accepts a sacrifice: it takes and destroys the whole stack the"
                        + " player is holding (shown as \"holding\"). Use it only when that player has just offered it to you,"
                        + " then reward them with favor in proportion to its worth.",
                "- {\"power\":\"quest\",\"player\":NAME,\"text\":TEXT} gives the player a task. Empty TEXT clears it"
                        + " (use that when it is completed or failed).",
                "- {\"power\":\"remember\",\"text\":TEXT} saves a short note for your future self.");
    }

    /** Runs one action chosen by the AI. Must be called on the server's main thread. */
    void run(God god, JsonObject a, Player speaker) {
        String power = str(a, "power");
        Player p = player(a);
        switch (power) {
            case "gift" -> gift(god, p, id(a, "item"), num(a, "amount", 1), a);
            case "take_offering" -> {
                // Only the player speaking to the god can make an offering, and only what they hold.
                if (p != null && speaker != null && p.getUniqueId().equals(speaker.getUniqueId())) {
                    ItemStack held = p.getInventory().getItemInMainHand();
                    if (!held.getType().isAir()) {
                        plugin.getLogger().info(p.getName() + " offered " + held.getAmount() + " "
                                + held.getType().getKey().getKey() + " to " + god.name());
                        p.getInventory().setItemInMainHand(null);
                        p.sendMessage(Component.text(god.name() + " accepts your offering.", god.color()));
                    }
                }
            }
            case "pledge" -> {
                // A god can only accept the pledge of the player who is speaking to him right now.
                if (p != null && speaker != null && p.getUniqueId().equals(speaker.getUniqueId())) {
                    plugin.pledge(p, god, false);
                }
            }
            case "lightning" -> {
                if (p != null && canPunish(p)) {
                    Location loc = p.getLocation();
                    if (lightningDamages) {
                        loc.getWorld().strikeLightning(loc);
                    } else {
                        loc.getWorld().strikeLightningEffect(loc);
                    }
                }
            }
            case "spawn_mobs" -> {
                String mob = id(a, "mob");
                if (p != null && allowedMobs.contains(mob) && canPunish(p)) {
                    int count = clamp(num(a, "count", 1), 1, maxMobs);
                    // Spread the mobs in a ring around the player.
                    for (int i = 0; i < count; i++) {
                        double angle = 2 * Math.PI * i / count;
                        console(String.format(Locale.ROOT, "execute at %s run summon minecraft:%s ~%.1f ~ ~%.1f",
                                p.getName(), mob, Math.cos(angle) * 3.5, Math.sin(angle) * 3.5));
                    }
                }
            }
            case "banish" -> {
                if (p != null && banish && canPunish(p)) {
                    banish(god, p, str(a, "place"));
                }
            }
            case "effect" -> {
                String effect = id(a, "effect");
                if (p != null && allowedEffects.contains(effect)) {
                    int seconds = clamp(num(a, "seconds", 30), 5, maxEffectSeconds);
                    int level = clamp(num(a, "level", 1), 1, 3);
                    console("effect give " + p.getName() + " minecraft:" + effect + " " + seconds + " " + (level - 1));
                }
            }
            case "curse" -> {
                if (p != null && canPunish(p)) {
                    plugin.realm().curse(p, god, clean(str(a, "text"), 160));
                }
            }
            case "lift_curse" -> {
                if (p != null) {
                    plugin.realm().liftCurse(p, god, god.name() + " has lifted his curse from you.");
                }
            }
            case "bless" -> {
                if (p != null) {
                    plugin.realm().bless(p, god, num(a, "minutes", 10));
                }
            }
            case "restore" -> {
                if (p != null && god.key().equals("ianite")) {
                    long now = System.currentTimeMillis();
                    Long last = lastRestore.get(p.getUniqueId());
                    if (last != null && now - last < restoreCooldownMinutes * 60_000L) {
                        p.sendMessage(Component.text(god.name() + " has already weighed your losses this hour.", god.color()));
                    } else if (plugin.justice().restore(p, god) > 0) {
                        lastRestore.put(p.getUniqueId(), now);
                    }
                }
            }
            case "heal" -> {
                if (p != null) {
                    console("effect give " + p.getName() + " minecraft:instant_health 1 4");
                    console("effect give " + p.getName() + " minecraft:saturation 5 4");
                }
            }
            case "ignite" -> {
                if (p != null && canPunish(p)) {
                    p.setFireTicks(clamp(num(a, "seconds", 3), 1, 8) * 20);
                }
            }
            case "weather" -> {
                String type = str(a, "type");
                if (type.equals("clear") || type.equals("rain") || type.equals("thunder")) {
                    console("weather " + type);
                }
            }
            case "time" -> {
                String type = str(a, "type");
                if (type.equals("day") || type.equals("night")) {
                    console("time set " + type);
                }
            }
            case "whisper" -> {
                String text = clean(str(a, "text"), 320);
                if (p != null && !text.isEmpty()) {
                    p.sendMessage(Component.text()
                            .append(Component.text(god.name() + " whispers", god.color(), TextDecoration.BOLD))
                            .append(Component.text(" » ", NamedTextColor.DARK_GRAY))
                            .append(Component.text(text, god.color(), TextDecoration.ITALIC))
                            .build());
                    plugin.getLogger().info(god.name() + " whispers to " + p.getName() + ": " + text);
                    plugin.noteWhisper(god, p, text);
                }
            }
            case "title" -> {
                String text = clean(str(a, "text"), 60);
                if (p != null && !text.isEmpty()) {
                    p.showTitle(Title.title(Component.text(text, god.color()), Component.text(god.name(), NamedTextColor.GRAY)));
                }
            }
            case "favor" -> {
                if (p != null) {
                    int change = clamp(num(a, "change", 0), -10, maxFavorGain);
                    if (change > 0) {
                        // However persuasive a mortal is, a god only grants so much favor in an hour.
                        long now = System.currentTimeMillis();
                        long[] window = favorGained.computeIfAbsent(p.getUniqueId() + ":" + god.key(), k -> new long[] {now, 0});
                        if (now - window[0] >= 3_600_000L) {
                            window[0] = now;
                            window[1] = 0;
                        }
                        change = (int) Math.min(change, Math.max(0, maxFavorPerHour - window[1]));
                        window[1] += change;
                    }
                    if (change != 0) {
                        store.addFavor(p.getUniqueId(), god.key(), change);
                    }
                }
            }
            case "quest" -> {
                if (p != null) {
                    String text = clean(str(a, "text"), 200);
                    store.setQuest(p.getUniqueId(), god.key(), text);
                    if (!text.isEmpty()) {
                        p.sendMessage(Component.text("Quest from " + god.name() + ": " + text, god.color()));
                    }
                }
            }
            case "remember" -> {
                String text = clean(str(a, "text"), 200);
                if (!text.isEmpty()) {
                    store.addNote(god.key(), text);
                }
            }
            default -> plugin.getLogger().info(god.name() + " tried an unknown power: " + power);
        }
    }

    /** What this player may be given by this god right now, for the god's view of the world. */
    String giftStatus(God god, Player p) {
        int favor = store.favor(p.getUniqueId(), god.key());
        if (favor < minFavorGift) {
            return "";
        }
        long wait = giftCooldownMinutes * 60_000L - (System.currentTimeMillis() - store.lastGift(p.getUniqueId(), god.key()));
        if (wait > 0) {
            return " | reward: earned, but you gave one recently (next in " + (wait / 60_000L + 1) + " min)";
        }
        return enchantedGifts && favor >= minFavorEnchanted
                ? " | REWARD EARNED: has enough favor for an ENCHANTED gift right now"
                : " | REWARD EARNED: has enough favor for a plain gift right now";
    }

    private static final String[][] CLAIM_REWARDS = {
            {"diamond_sword", "sharpness", "4", "looting", "2", "unbreaking", "3"},
            {"diamond_pickaxe", "efficiency", "4", "fortune", "2", "unbreaking", "3"},
            {"diamond_axe", "efficiency", "4", "sharpness", "3", "unbreaking", "3"},
            {"bow", "power", "4", "punch", "1", "unbreaking", "3"},
            {"diamond_chestplate", "protection", "3", "unbreaking", "3", "thorns", "1"},
            {"diamond_helmet", "protection", "3", "respiration", "3", "unbreaking", "3"},
            {"diamond_boots", "feather_falling", "4", "protection", "3", "unbreaking", "3"},
            {"diamond_shovel", "efficiency", "4", "unbreaking", "3", "fortune", "2"},
            {"trident", "loyalty", "3", "impaling", "3", "unbreaking", "3"},
    };

    /**
     * A guaranteed enchanted reward for a player who has earned it, given by the plugin itself so it never
     * depends on the god's mood. Returns the item given, or a message starting with "!" saying why not.
     */
    String claim(God god, Player p) {
        int favor = store.favor(p.getUniqueId(), god.key());
        if (!enchantedGifts) {
            return "!Enchanted rewards are turned off on this server.";
        }
        if (favor < minFavorEnchanted) {
            return "!" + god.name() + " does not favor you enough yet. You have " + favor + " favor and need "
                    + minFavorEnchanted + ". Finish quests and make offerings.";
        }
        long wait = giftCooldownMinutes * 60_000L - (System.currentTimeMillis() - store.lastGift(p.getUniqueId(), god.key()));
        if (wait > 0) {
            return "!" + god.name() + " rewarded you recently. Ask again in " + (wait / 60_000L + 1) + " min.";
        }
        String[] pick = CLAIM_REWARDS[java.util.concurrent.ThreadLocalRandom.current().nextInt(CLAIM_REWARDS.length)];
        JsonObject a = new JsonObject();
        JsonObject ench = new JsonObject();
        for (int i = 1; i + 1 < pick.length && ench.size() < Math.max(1, maxEnchantments); i += 2) {
            ench.addProperty(pick[i], Integer.parseInt(pick[i + 1]));
        }
        a.add("enchantments", ench);
        a.addProperty("name", god.name() + "'s Favor");
        return gift(god, p, pick[0], 1, a) ? pick[0].replace('_', ' ') : "!" + god.name() + " could not reward you just now.";
    }

    private boolean gift(God god, Player p, String item, int amount, JsonObject a) {
        if (p == null || item.isEmpty() || blockedItems.contains(item)) {
            return false;
        }
        Material material = Material.matchMaterial(item);
        if (material == null || !material.isItem() || material.isAir()) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - store.lastGift(p.getUniqueId(), god.key()) < giftCooldownMinutes * 60_000L) {
            return false;
        }
        int favor = store.favor(p.getUniqueId(), god.key());
        if (favor < minFavorGift) {
            return false;
        }
        ItemStack stack = new ItemStack(material, clamp(amount, 1, Math.min(maxGift, material.getMaxStackSize())));
        boolean special = false;
        boolean mayEnchant = enchantedGifts && favor >= minFavorEnchanted;
        if (mayEnchant && a.has("enchantments") && a.get("enchantments").isJsonObject()) {
            int added = 0;
            for (Map.Entry<String, JsonElement> e : a.getAsJsonObject("enchantments").entrySet()) {
                String key = e.getKey().toLowerCase(Locale.ROOT).replace("minecraft:", "");
                if (added >= maxEnchantments || !ID.matcher(key).matches() || !e.getValue().isJsonPrimitive()) {
                    continue;
                }
                Enchantment enchantment = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT)
                        .get(NamespacedKey.minecraft(key));
                if (enchantment == null || enchantment.isCursed() || !enchantment.canEnchantItem(stack)) {
                    continue;
                }
                int level;
                try {
                    level = clamp((int) Math.round(e.getValue().getAsDouble()), 1, enchantment.getMaxLevel());
                } catch (RuntimeException ex) {
                    continue;
                }
                stack.addEnchantment(enchantment, level);
                added++;
                special = true;
            }
        }
        String name = mayEnchant ? clean(str(a, "name"), 40) : "";
        ItemMeta meta = stack.getItemMeta();
        if (meta != null && (special || !name.isEmpty())) {
            if (!name.isEmpty()) {
                meta.customName(Component.text(name, god.color()).decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(List.of(Component.text("A gift from " + god.name(), NamedTextColor.GRAY)));
            stack.setItemMeta(meta);
            stack.setAmount(1);
        }
        store.setLastGift(p.getUniqueId(), god.key(), now);
        store.addFavor(p.getUniqueId(), god.key(), -giftFavorCost);
        for (ItemStack left : p.getInventory().addItem(stack).values()) {
            p.getWorld().dropItemNaturally(p.getLocation(), left);
        }
        return true;
    }

    private void banish(God god, Player p, String place) {
        Location from = p.getLocation();
        if (place.equals("sky")) {
            Location up = from.clone().add(0, banishSkyHeight, 0);
            // Only throw them upward if the air above is clear, otherwise they would be stuck in rock.
            if (up.getBlock().isPassable() && up.clone().add(0, 1, 0).getBlock().isPassable()) {
                p.teleportAsync(up);
            } else {
                from.getWorld().strikeLightning(from);
            }
            return;
        }
        java.util.concurrent.ThreadLocalRandom random = java.util.concurrent.ThreadLocalRandom.current();
        double angle = random.nextDouble(2 * Math.PI);
        double distance = banishDistance * (0.75 + random.nextDouble(0.5));
        int x = from.getBlockX() + (int) (Math.cos(angle) * distance);
        int z = from.getBlockZ() + (int) (Math.sin(angle) * distance);
        org.bukkit.World world = from.getWorld();
        world.getChunkAtAsync(x >> 4, z >> 4).thenAccept(chunk -> {
            if (!p.isOnline()) {
                return;
            }
            int y = world.getHighestBlockYAt(x, z) + 1;
            p.teleportAsync(new Location(world, x + 0.5, y, z + 0.5, from.getYaw(), from.getPitch()));
            console("effect give " + p.getName() + " minecraft:darkness 15 0 true");
            p.sendMessage(Component.text(god.name() + " has cast you into the wilds.", god.color()));
        });
    }

    /** Lets an admin test skip the punish cooldown for one player. */
    void clearPunishCooldown(Player p) {
        lastPunish.remove(p.getUniqueId());
        punishTimes.remove(p.getUniqueId());
        lastRespawn.remove(p.getUniqueId());
    }

    void noteRespawn(Player p) {
        lastRespawn.put(p.getUniqueId(), System.currentTimeMillis());
    }

    private boolean canPunish(Player p) {
        if (!punishments) {
            return false;
        }
        long now = System.currentTimeMillis();
        Long last = lastPunish.get(p.getUniqueId());
        if (last != null && now - last < punishCooldownSeconds * 1000L) {
            return false;
        }
        // Someone who has just respawned is left alone, so nobody can be killed in a loop.
        Long respawned = lastRespawn.get(p.getUniqueId());
        if (respawned != null && now - respawned < respawnProtectionSeconds * 1000L) {
            return false;
        }
        // And no one mortal can be punished more than a few times an hour, whoever asks for it.
        java.util.ArrayDeque<Long> times = punishTimes.computeIfAbsent(p.getUniqueId(), k -> new java.util.ArrayDeque<>());
        while (!times.isEmpty() && now - times.peekFirst() >= 3_600_000L) {
            times.removeFirst();
        }
        if (times.size() >= maxPunishPerHour) {
            return false;
        }
        times.addLast(now);
        lastPunish.put(p.getUniqueId(), now);
        return true;
    }

    private void console(String command) {
        // "minecraft:" prefix so plugins like EssentialsX cannot take over weather, time, effect
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command.startsWith("minecraft:") ? command : "minecraft:" + command);
    }

    /** The online player an action names, matched exactly, or null. */
    private static Player player(JsonObject a) {
        String name = str(a, "player");
        return name.isEmpty() ? null : Bukkit.getPlayerExact(name);
    }

    private static String str(JsonObject a, String key) {
        JsonElement e = a.get(key);
        return e == null || !e.isJsonPrimitive() ? "" : e.getAsString().trim();
    }

    /** A lowercase Minecraft id with any "minecraft:" prefix removed, or "" if it is not a plain id. */
    private static String id(JsonObject a, String key) {
        String s = str(a, key).toLowerCase(Locale.ROOT);
        if (s.startsWith("minecraft:")) {
            s = s.substring("minecraft:".length());
        }
        return ID.matcher(s).matches() ? s : "";
    }

    private static int num(JsonObject a, String key, int fallback) {
        try {
            JsonElement e = a.get(key);
            return e == null || !e.isJsonPrimitive() ? fallback : (int) Math.round(e.getAsDouble());
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static String clean(String s, int max) {
        String t = s.replaceAll("[\\r\\n\\t]+", " ").replace("§", "").trim();
        return t.length() > max ? t.substring(0, max) : t;
    }
}
