package com.huntercompass.listener;

import com.huntercompass.HunterCompassPlugin;
import com.huntercompass.item.HunterCompassFactory;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;

public final class CompassTeleportListener implements Listener {

    private final HunterCompassPlugin plugin;
    private final HunterCompassFactory factory;

    public CompassTeleportListener(HunterCompassPlugin plugin, HunterCompassFactory factory) {
        this.plugin = plugin;
        this.factory = factory;
    }

    /**
     * Blocks unintended teleportation when holding or right-clicking the Hunter Compass
     * (e.g., from another server/admin/datapack/mod compass-tp feature).
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerTeleport(PlayerTeleportEvent event) {
        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if (cause == PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                || cause == PlayerTeleportEvent.TeleportCause.CHORUS_FRUIT
                || cause == PlayerTeleportEvent.TeleportCause.NETHER_PORTAL
                || cause == PlayerTeleportEvent.TeleportCause.END_PORTAL
                || cause == PlayerTeleportEvent.TeleportCause.END_GATEWAY
                || cause == PlayerTeleportEvent.TeleportCause.DISMOUNT
                || cause == PlayerTeleportEvent.TeleportCause.EXIT_BED) {
            return;
        }

        Player player = event.getPlayer();
        if (player.hasPermission("huntercompass.admin.tp")) {
            return;
        }

        ItemStack main = player.getInventory().getItemInMainHand();
        ItemStack off = player.getInventory().getItemInOffHand();
        if (factory.isHunterCompass(main) || factory.isHunterCompass(off)) {
            if (cause == PlayerTeleportEvent.TeleportCause.PLUGIN || cause == PlayerTeleportEvent.TeleportCause.COMMAND) {
                event.setCancelled(true);
                player.sendActionBar(plugin.parse("<red>Hunter Compass teleportation is disabled!</red>"));
                player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.75f);
            }
        }
    }
}
