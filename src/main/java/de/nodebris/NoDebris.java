package de.nodebris;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

public final class NoDebris extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    private static final MiniMessage MM = MiniMessage.miniMessage();

    private NamespacedKey checkedKey;
    private Material replacement = Material.NETHERRACK;
    private boolean replaceExisting;
    private boolean logReplacements;
    private long recheckMillis;
    private Set<String> worlds = new HashSet<>();

    /** Chunk-Schluessel -> Zeitpunkt, an dem der Chunk neu generiert wurde. */
    private final Map<String, Long> recentNew = new HashMap<>();
    /** Chunks, die im naechsten Durchlauf geprueft werden (dedupliziert). */
    private final Map<String, Chunk> pending = new LinkedHashMap<>();
    private boolean flushScheduled = false;
    private final AtomicLong replaced = new AtomicLong();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        checkedKey = new NamespacedKey(this, "debris_checked");
        loadSettings();
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("nodebris") != null) {
            getCommand("nodebris").setExecutor(this);
            getCommand("nodebris").setTabCompleter(this);
        }
    }

    private void loadSettings() {
        Material m = Material.matchMaterial(getConfig().getString("replace-with", "NETHERRACK"));
        replacement = (m != null && m.isBlock() && m != Material.ANCIENT_DEBRIS) ? m : Material.NETHERRACK;
        replaceExisting = getConfig().getBoolean("replace-in-existing-chunks", true);
        logReplacements = getConfig().getBoolean("log-replacements", false);
        recheckMillis = Math.max(1, getConfig().getLong("neighbor-recheck-seconds", 30)) * 1000L;
        worlds = new HashSet<>();
        for (String w : getConfig().getStringList("worlds")) worlds.add(w.toLowerCase(Locale.ROOT));
    }

    private boolean applies(World w) {
        if (w.getEnvironment() != World.Environment.NETHER) return false;
        return worlds.isEmpty() || worlds.contains(w.getName().toLowerCase(Locale.ROOT));
    }

    private static String key(World w, int cx, int cz) {
        return w.getName() + ";" + cx + ";" + cz;
    }

    private static String key(Chunk c) {
        return key(c.getWorld(), c.getX(), c.getZ());
    }

    private boolean isChecked(Chunk c) {
        return c.getPersistentDataContainer().has(checkedKey, PersistentDataType.BYTE);
    }

    // ------------------------------------------------------------------ Chunk-Ereignisse

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent e) {
        World w = e.getWorld();
        if (!applies(w)) return;
        Chunk c = e.getChunk();

        if (e.isNewChunk()) {
            long now = System.currentTimeMillis();
            recentNew.put(key(c), now);
            if (recentNew.size() > 4000) recentNew.values().removeIf(t -> now - t > recheckMillis);

            // Neuer Chunk + frische Nachbarn pruefen (Erzadern ragen ueber Chunk-Grenzen)
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) {
                        enqueue(c);
                        continue;
                    }
                    int nx = c.getX() + dx, nz = c.getZ() + dz;
                    if (!w.isChunkLoaded(nx, nz)) continue;
                    Long born = recentNew.get(key(w, nx, nz));
                    if (born != null && now - born <= recheckMillis) enqueue(w.getChunkAt(nx, nz));
                }
            }
        } else if (replaceExisting && !isChecked(c)) {
            enqueue(c);
        }
    }

    private void enqueue(Chunk c) {
        pending.put(key(c), c);
        if (!flushScheduled) {
            flushScheduled = true;
            Bukkit.getScheduler().runTaskLater(this, this::flush, 2L);
        }
    }

    private void flush() {
        flushScheduled = false;
        List<Chunk> list = new ArrayList<>(pending.values());
        pending.clear();
        for (Chunk c : list) if (c.isLoaded()) scan(c);
    }

    // ------------------------------------------------------------------ Suchen & Ersetzen

    /** Snapshot im Hauptthread, Suche asynchron, Ersetzen wieder im Hauptthread. */
    private void scan(Chunk c) {
        World w = c.getWorld();
        ChunkSnapshot snap = c.getChunkSnapshot(false, false, false);
        int minY = w.getMinHeight();
        int maxY = Math.min(w.getMaxHeight(), minY + w.getLogicalHeight());

        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            List<int[]> found = new ArrayList<>();
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    for (int y = minY; y < maxY; y++) {
                        if (snap.getBlockType(x, y, z) == Material.ANCIENT_DEBRIS) found.add(new int[]{x, y, z});
                    }
                }
            }
            Bukkit.getScheduler().runTask(this, () -> apply(c, found));
        });
    }

    private void apply(Chunk c, List<int[]> found) {
        if (!c.isLoaded()) return;
        int count = 0;
        for (int[] p : found) {
            Block b = c.getBlock(p[0], p[1], p[2]);
            if (b.getType() == Material.ANCIENT_DEBRIS) {
                b.setType(replacement, false);   // false = keine Physik-Updates
                count++;
            }
        }
        if (count > 0) {
            replaced.addAndGet(count);
            if (logReplacements) {
                getLogger().info(count + " Ancient Debris in Chunk " + c.getX() + "/" + c.getZ()
                        + " (" + c.getWorld().getName() + ") ersetzt.");
            }
        }
        PersistentDataContainer pdc = c.getPersistentDataContainer();
        if (!pdc.has(checkedKey, PersistentDataType.BYTE)) pdc.set(checkedKey, PersistentDataType.BYTE, (byte) 1);
    }

    // ------------------------------------------------------------------ Befehl

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!sender.hasPermission("nodebris.admin")) {
            sender.sendMessage(msg("no-permission"));
            return true;
        }
        if (args.length != 1) {
            sender.sendMessage(msg("usage"));
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "reload" -> {
                reloadConfig();
                loadSettings();
                sender.sendMessage(msg("reloaded"));
            }
            case "scan" -> {
                int n = 0;
                for (World w : Bukkit.getWorlds()) {
                    if (!applies(w)) continue;
                    for (Chunk c : w.getLoadedChunks()) {
                        if (isChecked(c)) continue;
                        enqueue(c);
                        n++;
                    }
                }
                sender.sendMessage(msg("scan-started", Placeholder.unparsed("count", String.valueOf(n))));
            }
            case "stats" -> sender.sendMessage(msg("stats", Placeholder.unparsed("count", String.valueOf(replaced.get()))));
            default -> sender.sendMessage(msg("usage"));
        }
        return true;
    }

    private Component msg(String key, net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... r) {
        return MM.deserialize(getConfig().getString("messages." + key, key), r);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String label, String[] args) {
        return args.length == 1 ? List.of("reload", "scan", "stats") : List.of();
    }
}
