package aigods;

import net.kyori.adventure.text.format.NamedTextColor;

/** One god: a config key, display name, chat color and personality text. */
record God(String key, String name, NamedTextColor color, String persona) {
}
