package aigods;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

/**
 * Ianite's ledger. Notes who takes what from whom, in two ways: looting the pile a player
 * dropped on death, and taking items out of a container another player placed. Ianite can
 * then take those items back out of the taker's pack and return them.
 */
final class Justice implements Listener {
    private final GodsPlugin plugin;
    private final Store store;
    private final NamespacedKey ownerKey;
    private final NamespacedKey lootKey;
    /** What a container held when a visitor opened it, by visitor. */
    private final Map<UUID, List<ItemStack>> opened = new HashMap<>();
    private final Map<UUID, UUID> openedOwner = new HashMap<>();

    Justice(GodsPlugin plugin, Store store) {
        this.plugin = plugin;
        this.store = store;
        this.ownerKey = new NamespacedKey(plugin, "owner");
        this.lootKey = new NamespacedKey(plugin, "dropped_by");
    }

    private boolean tracking() {
        return plugin.getConfig().getBoolean("ianite.track-thefts", true);
    }

    // ---- Chests and other containers ----------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (event.getBlockPlaced().getState() instanceof Container container) {
            container.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING,
                    event.getPlayer().getUniqueId().toString());
            container.update();
        }
    }

    /** Who placed the container behind this inventory, or null if unknown. */
    private UUID owner(Inventory inventory) {
        InventoryHolder holder = inventory.getHolder();
        if (holder instanceof DoubleChest chest) {
            holder = chest.getLeftSide();
        }
        if (holder instanceof Container container) {
            String id = container.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
            if (id != null) {
                try {
                    return UUID.fromString(id);
                } catch (IllegalArgumentException ignored) {
                    // Not a player id.
                }
            }
        }
        return null;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!tracking() || !(event.getPlayer() instanceof Player player)) {
            return;
        }
        UUID owner = owner(event.getInventory());
        if (owner == null || owner.equals(player.getUniqueId())) {
            return;
        }
        opened.put(player.getUniqueId(), tally(event.getInventory()));
        openedOwner.put(player.getUniqueId(), owner);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        List<ItemStack> before = opened.remove(event.getPlayer().getUniqueId());
        UUID owner = openedOwner.remove(event.getPlayer().getUniqueId());
        if (before == null || owner == null) {
            return;
        }
        List<ItemStack> after = tally(event.getInventory());
        for (ItemStack was : before) {
            int now = 0;
            for (ItemStack is : after) {
                if (is.isSimilar(was)) {
                    now = is.getAmount();
                }
            }
            int taken = was.getAmount() - now;
            if (taken > 0) {
                record(event.getPlayer().getUniqueId(), owner, was, taken);
            }
        }
    }

    /** The contents of an inventory as one entry per kind of item, with the total as its amount. */
    private static List<ItemStack> tally(Inventory inventory) {
        List<ItemStack> kinds = new ArrayList<>();
        for (ItemStack stack : inventory.getContents()) {
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            boolean found = false;
            for (ItemStack kind : kinds) {
                if (kind.isSimilar(stack)) {
                    kind.setAmount(kind.getAmount() + stack.getAmount());
                    found = true;
                    break;
                }
            }
            if (!found) {
                kinds.add(stack.clone());
            }
        }
        return kinds;
    }

    // ---- Death piles ----------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        if (!tracking() || event.getKeepInventory() || event.getDrops().isEmpty()) {
            return;
        }
        Location where = event.getEntity().getLocation();
        String victim = event.getEntity().getUniqueId().toString();
        // The dropped items exist a moment after the death. Mark them as this player's.
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            for (Entity e : where.getWorld().getNearbyEntities(where, 4, 4, 4)) {
                if (e instanceof Item item && item.getTicksLived() < 10) {
                    item.getPersistentDataContainer().set(lootKey, PersistentDataType.STRING, victim);
                }
            }
        }, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!tracking() || !(event.getEntity() instanceof Player player)) {
            return;
        }
        String victim = event.getItem().getPersistentDataContainer().get(lootKey, PersistentDataType.STRING);
        if (victim == null || victim.equals(player.getUniqueId().toString())) {
            return;
        }
        ItemStack stack = event.getItem().getItemStack();
        int taken = stack.getAmount() - event.getRemaining();
        if (taken > 0) {
            try {
                record(player.getUniqueId(), UUID.fromString(victim), stack, taken);
            } catch (IllegalArgumentException ignored) {
                // Not a player id.
            }
        }
    }

    // ---- The ledger -----------------------------------------------------------

    private void record(UUID thief, UUID victim, ItemStack kind, int amount) {
        int max = Math.max(1, kind.getMaxStackSize());
        while (amount > 0) {
            ItemStack part = kind.clone();
            part.setAmount(Math.min(max, amount));
            amount -= part.getAmount();
            store.addTheft(thief, victim, part, System.currentTimeMillis(),
                    plugin.getConfig().getLong("ianite.theft-memory-hours", 48) * 3_600_000L);
        }
    }

    /** What is known to have been taken, one line per taker, victim and kind of item. */
    List<String> summary() {
        Map<String, Integer> lines = new LinkedHashMap<>();
        for (Store.Theft t : store.thefts()) {
            String line = store.name(t.thief()) + (Bukkit.getPlayer(t.thief()) == null ? " (offline)" : "") + " took "
                    + t.item().getType().getKey().getKey().replace('_', ' ') + " from " + store.name(t.victim());
            lines.merge(line, t.item().getAmount(), Integer::sum);
        }
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Integer> e : lines.entrySet()) {
            out.add(e.getKey() + " x" + e.getValue());
            if (out.size() >= 15) {
                break;
            }
        }
        return out;
    }

    /**
     * Takes back whatever online takers still carry of this player's things and returns it.
     * Returns how many items came home.
     */
    int restore(Player victim, God god) {
        int returned = 0;
        Set<UUID> caught = new HashSet<>();
        for (Store.Theft t : store.thefts()) {
            if (!t.victim().equals(victim.getUniqueId())) {
                continue;
            }
            Player thief = Bukkit.getPlayer(t.thief());
            if (thief == null) {
                continue;
            }
            int wanted = t.item().getAmount();
            int missing = 0;
            for (ItemStack left : thief.getInventory().removeItem(t.item().clone()).values()) {
                missing += left.getAmount();
            }
            int got = wanted - missing;
            if (got <= 0) {
                continue;
            }
            ItemStack back = t.item().clone();
            back.setAmount(got);
            for (ItemStack overflow : victim.getInventory().addItem(back).values()) {
                victim.getWorld().dropItemNaturally(victim.getLocation(), overflow);
            }
            returned += got;
            caught.add(thief.getUniqueId());
            if (missing == 0) {
                store.removeTheft(t.id());
            } else {
                ItemStack rest = t.item().clone();
                rest.setAmount(missing);
                store.setTheftItem(t.id(), rest);
            }
        }
        if (returned > 0) {
            victim.sendMessage(Component.text(god.name() + " returns what was taken from you: " + returned + " item"
                    + (returned == 1 ? "" : "s") + ".", god.color(), TextDecoration.BOLD));
            victim.playSound(victim.getLocation(), "minecraft:block.amethyst_block.chime", 1f, 1.2f);
            victim.getWorld().spawnParticle(org.bukkit.Particle.PORTAL, victim.getLocation().add(0, 1, 0), 60, 0.4, 0.8, 0.4, 0.5);
            for (UUID id : caught) {
                Player thief = Bukkit.getPlayer(id);
                if (thief != null) {
                    thief.sendMessage(Component.text(god.name() + " has taken back what you took from " + victim.getName()
                            + ".", god.color(), TextDecoration.BOLD));
                    thief.getWorld().spawnParticle(org.bukkit.Particle.PORTAL, thief.getLocation().add(0, 1, 0), 60, 0.4, 0.8, 0.4, 0.5);
                }
            }
            StringBuilder from = new StringBuilder();
            for (UUID id : caught) {
                from.append(from.length() == 0 ? "" : ", ").append(store.name(id));
            }
            // Said aloud to everyone, so the power cannot be used quietly.
            Bukkit.broadcast(Component.text(god.name() + " has returned " + returned + " item" + (returned == 1 ? "" : "s")
                    + " to " + victim.getName() + ", taken back from " + from + ".", god.color()));
            plugin.remember("[justice] " + god.name() + " returned " + returned + " stolen items to " + victim.getName());
        } else {
            victim.sendMessage(Component.text(god.name() + " finds nothing of yours in another's hands right now.", god.color()));
        }
        return returned;
    }
}
