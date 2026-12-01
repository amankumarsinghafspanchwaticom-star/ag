package com.huntercompass.manager;

import com.huntercompass.HunterCompassPlugin;
import com.huntercompass.item.HunterCompassFactory;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ShapedRecipe;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class CompassStateManager {

    private final HunterCompassPlugin plugin;
    private final HunterCompassFactory factory;
    private final File stateFile;
    private final NamespacedKey recipeKey;

    private final Map<UUID, Integer> disconnectStrikes = new ConcurrentHashMap<>();
    private final Set<UUID> pendingCompassRemovals = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Integer> pendingHeartRewards = new ConcurrentHashMap<>();
    private final Map<UUID, PendingHeartDeduction> pendingHeartDeductions = new ConcurrentHashMap<>();

    public CompassStateManager(HunterCompassPlugin plugin, HunterCompassFactory factory) {
        this.plugin = plugin;
        this.factory = factory;
        this.stateFile = new File(plugin.getDataFolder(), "state.yml");
        this.recipeKey = new NamespacedKey(plugin, "hunter_compass_recipe");
    }

    public NamespacedKey getRecipeKey() {
        return recipeKey;
    }

    public int getDisconnectStrikes(UUID playerId) {
        return disconnectStrikes.getOrDefault(playerId, 0);
    }

    public int incrementDisconnectStrikes(UUID playerId) {
        int next = disconnectStrikes.getOrDefault(playerId, 0) + 1;
        disconnectStrikes.put(playerId, next);
        save();
        return next;
    }

    public void resetDisconnectStrikes(UUID playerId) {
        if (disconnectStrikes.remove(playerId) != null) {
            save();
        }
    }

    public void queueCompassRemoval(UUID hunterId) {
        pendingCompassRemovals.add(hunterId);
        save();
    }

    public boolean consumePendingCompassRemoval(UUID hunterId) {
        boolean removed = pendingCompassRemovals.remove(hunterId);
        if (removed) {
            save();
        }
        return removed;
    }

    public void queueHeartReward(UUID hunterId) {
        pendingHeartRewards.merge(hunterId, 1, Integer::sum);
        save();
    }

    public int consumePendingHeartRewards(UUID hunterId) {
        Integer count = pendingHeartRewards.remove(hunterId);
        if (count != null && count > 0) {
            save();
            return count;
        }
        return 0;
    }

    public void setPendingHeartDeduction(UUID victimId, PendingHeartDeduction deduction) {
        pendingHeartDeductions.put(victimId, deduction);
        save();
    }

    public PendingHeartDeduction getPendingHeartDeduction(UUID victimId) {
        return pendingHeartDeductions.get(victimId);
    }

    public void clearPendingHeartDeduction(UUID victimId) {
        if (pendingHeartDeductions.remove(victimId) != null) {
            save();
        }
    }

    public void load() {
        disconnectStrikes.clear();
        pendingCompassRemovals.clear();
        pendingHeartRewards.clear();
        pendingHeartDeductions.clear();

        if (stateFile.exists()) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(stateFile);

            ConfigurationSection strikesSec = yaml.getConfigurationSection("disconnect-strikes");
            if (strikesSec != null) {
                for (String key : strikesSec.getKeys(false)) {
                    try {
                        int val = strikesSec.getInt(key, 0);
                        if (val > 0) {
                            disconnectStrikes.put(UUID.fromString(key), val);
                        }
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }

            for (String raw : yaml.getStringList("pending-removals")) {
                try {
                    pendingCompassRemovals.add(UUID.fromString(raw));
                } catch (IllegalArgumentException ignored) {
                }
            }

            ConfigurationSection heartsSec = yaml.getConfigurationSection("pending-hearts");
            if (heartsSec != null) {
                for (String key : heartsSec.getKeys(false)) {
                    try {
                        int val = heartsSec.getInt(key, 0);
                        if (val > 0) {
                            pendingHeartRewards.put(UUID.fromString(key), val);
                        }
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }

            ConfigurationSection dedSec = yaml.getConfigurationSection("pending-deductions");
            if (dedSec != null) {
                for (String key : dedSec.getKeys(false)) {
                    try {
                        UUID uid = UUID.fromString(key);
                        double expectedHp = dedSec.getDouble(key + ".expected-max-hp", -1.0);
                        String hunterName = dedSec.getString(key + ".hunter-name", "Hunter");
                        boolean runCmd = dedSec.getBoolean(key + ".run-command-on-rejoin", false);
                        boolean notify = dedSec.getBoolean(key + ".notify-victim", false);
                        if (expectedHp > 0.0) {
                            pendingHeartDeductions.put(uid, new PendingHeartDeduction(expectedHp, hunterName, runCmd, notify));
                        }
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        } else {
            save();
        }
        syncRecipeState();
    }

    public void save() {
        if (!plugin.getDataFolder().exists()) {
            plugin.getDataFolder().mkdirs();
        }
        YamlConfiguration yaml = new YamlConfiguration();

        for (Map.Entry<UUID, Integer> e : disconnectStrikes.entrySet()) {
            if (e.getValue() > 0) {
                yaml.set("disconnect-strikes." + e.getKey(), e.getValue());
            }
        }

        List<String> removals = new ArrayList<>();
        for (UUID id : pendingCompassRemovals) {
            removals.add(id.toString());
        }
        yaml.set("pending-removals", removals);

        for (Map.Entry<UUID, Integer> e : pendingHeartRewards.entrySet()) {
            if (e.getValue() > 0) {
                yaml.set("pending-hearts." + e.getKey(), e.getValue());
            }
        }

        for (Map.Entry<UUID, PendingHeartDeduction> e : pendingHeartDeductions.entrySet()) {
            String base = "pending-deductions." + e.getKey();
            yaml.set(base + ".expected-max-hp", e.getValue().expectedMaxHp());
            yaml.set(base + ".hunter-name", e.getValue().hunterName());
            yaml.set(base + ".run-command-on-rejoin", e.getValue().runCommandOnRejoin());
            yaml.set(base + ".notify-victim", e.getValue().notifyVictim());
        }

        try {
            yaml.save(stateFile);
        } catch (IOException e) {
            plugin.getLogger().severe("Failed to save state.yml: " + e.getMessage());
        }
    }

    public void unregisterRecipe() {
        Bukkit.removeRecipe(recipeKey);
    }

    public void syncRecipeState() {
        Bukkit.removeRecipe(recipeKey);

        if (plugin.getConfig().getBoolean("crafting.enabled", true)) {
            ShapedRecipe recipe = buildRecipe();
            if (recipe != null) {
                Bukkit.addRecipe(recipe);
                for (Player p : Bukkit.getOnlinePlayers()) {
                    p.discoverRecipe(recipeKey);
                }
            }
        } else {
            for (Player p : Bukkit.getOnlinePlayers()) {
                p.undiscoverRecipe(recipeKey);
            }
        }
    }

    public void syncPlayerRecipeBook(Player player) {
        if (plugin.getConfig().getBoolean("crafting.enabled", true)) {
            player.discoverRecipe(recipeKey);
        } else {
            player.undiscoverRecipe(recipeKey);
        }
    }

    private ShapedRecipe buildRecipe() {
        List<String> shape = plugin.getConfig().getStringList("crafting.shape");
        if (shape.size() != 3) {
            shape = List.of("DGD", "OKO", "DTD");
        }
        ShapedRecipe recipe = new ShapedRecipe(recipeKey, factory.createHunterCompass());
        recipe.shape(shape.get(0), shape.get(1), shape.get(2));

        ConfigurationSection sec = plugin.getConfig().getConfigurationSection("crafting.ingredients");
        if (sec != null) {
            for (String key : sec.getKeys(false)) {
                if (key.length() != 1) {
                    continue;
                }
                Material mat = Material.matchMaterial(sec.getString(key, ""));
                if (mat != null && !mat.isAir()) {
                    recipe.setIngredient(key.charAt(0), mat);
                }
            }
        } else {
            recipe.setIngredient('D', Material.DIAMOND_BLOCK);
            recipe.setIngredient('G', Material.ENCHANTED_GOLDEN_APPLE);
            recipe.setIngredient('O', Material.OMINOUS_TRIAL_KEY);
            recipe.setIngredient('K', Material.COMPASS);
            recipe.setIngredient('T', Material.TRIAL_KEY);
        }
        return recipe;
    }

    public record PendingHeartDeduction(
            double expectedMaxHp,
            String hunterName,
            boolean runCommandOnRejoin,
            boolean notifyVictim
    ) {
    }
}
