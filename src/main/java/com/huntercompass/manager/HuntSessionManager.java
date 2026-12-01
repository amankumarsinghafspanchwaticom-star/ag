package com.huntercompass.manager;

import com.huntercompass.HunterCompassPlugin;
import com.huntercompass.item.HunterCompassFactory;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class HuntSessionManager {

    private final HunterCompassPlugin plugin;
    private final HunterCompassFactory factory;
    private final CompassStateManager stateManager;

    private final Map<UUID, HuntSession> byHunter = new ConcurrentHashMap<>();
    private final Map<UUID, HuntSession> byTarget = new ConcurrentHashMap<>();
    private final Set<UUID> combatLogKilling = ConcurrentHashMap.newKeySet();
    private final Map<UUID, DeathSnapshot> deathSnapshots = new ConcurrentHashMap<>();

    private BukkitTask fastTask;
    private BukkitTask secondTask;

    public HuntSessionManager(
            HunterCompassPlugin plugin,
            HunterCompassFactory factory,
            CompassStateManager stateManager
    ) {
        this.plugin = plugin;
        this.factory = factory;
        this.stateManager = stateManager;
    }

    public void startTasks() {
        stopTasks();
        this.fastTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickFast, 4L, 4L);
        this.secondTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickOneSecond, 20L, 20L);
    }

    public void stopTasks() {
        if (fastTask != null) {
            fastTask.cancel();
            fastTask = null;
        }
        if (secondTask != null) {
            secondTask.cancel();
            secondTask = null;
        }
    }

    public void shutdown() {
        stopTasks();
        for (HuntSession session : new ArrayList<>(byHunter.values())) {
            cleanupBossBars(session);
        }
        byHunter.clear();
        byTarget.clear();
        combatLogKilling.clear();
        deathSnapshots.clear();
    }

    public HuntSession getByHunter(UUID hunterId) {
        return byHunter.get(hunterId);
    }

    public HuntSession getByTarget(UUID targetId) {
        return byTarget.get(targetId);
    }

    public boolean isBeingHunted(UUID playerId) {
        return byTarget.containsKey(playerId);
    }

    public boolean isActivelyRestricted(UUID playerId) {
        HuntSession session = byTarget.get(playerId);
        return session != null && !session.pausedForDimension;
    }

    public Collection<HuntSession> getActiveSessions() {
        return byHunter.values();
    }

    public boolean startHunt(Player hunter, Player target, ItemStack compass) {
        if (hunter == null || target == null || !target.isOnline()) {
            return false;
        }
        if (hunter.getUniqueId().equals(target.getUniqueId())) {
            return false;
        }
        if (byHunter.containsKey(hunter.getUniqueId())) {
            String raw = plugin.getConfig().getString("messages.already-hunting", "")
                    .replace("{target}", byHunter.get(hunter.getUniqueId()).targetName);
            hunter.sendMessage(plugin.parse(plugin.getConfig().getString("messages.prefix", "") + raw));
            return false;
        }
        if (byTarget.containsKey(target.getUniqueId())) {
            String raw = plugin.getConfig().getString("messages.target-already-hunted", "")
                    .replace("{target}", target.getName());
            hunter.sendMessage(plugin.parse(plugin.getConfig().getString("messages.prefix", "") + raw));
            return false;
        }

        if (!hunter.getWorld().getUID().equals(target.getWorld().getUID())) {
            hunter.sendMessage(plugin.msg("wrong-dimension"));
            hunter.playSound(hunter.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, 0.7f);
            return false;
        }

        String compassUid = factory.getOrAssignUid(compass);
        int escapeSec = Math.max(60, plugin.getConfig().getInt("hunt.escape-timer-seconds", 3600));

        HuntSession session = new HuntSession(
                hunter.getUniqueId(),
                hunter.getName(),
                target.getUniqueId(),
                target.getName(),
                compassUid,
                escapeSec
        );

        byHunter.put(hunter.getUniqueId(), session);
        byTarget.put(target.getUniqueId(), session);

        if (plugin.getConfig().getBoolean("hunt.block-elytra", true) && target.isGliding()) {
            target.setGliding(false);
        }

        factory.pointCompassTo(compass, target.getLocation());

        String startRaw = plugin.getConfig().getString("messages.hunt-started-hunter", "")
                .replace("{target}", target.getName());
        hunter.sendMessage(plugin.parse(plugin.getConfig().getString("messages.prefix", "") + startRaw));
        hunter.playSound(hunter.getLocation(), Sound.ITEM_LODESTONE_COMPASS_LOCK, 1.0f, 1.15f);

        target.sendActionBar(plugin.rawMsg("being-hunted-actionbar"));
        target.playSound(target.getLocation(), Sound.ENTITY_WARDEN_HEARTBEAT, 1.0f, 0.9f);
        return true;
    }

    public void handleWorldChange(Player player) {
        UUID id = player.getUniqueId();

        HuntSession asTarget = byTarget.get(id);
        if (asTarget != null) {
            Player hunter = Bukkit.getPlayer(asTarget.hunterId);
            if (hunter != null && hunter.isOnline()) {
                boolean sameWorld = hunter.getWorld().getUID().equals(player.getWorld().getUID());
                if (!sameWorld && !asTarget.pausedForDimension) {
                    asTarget.pausedForDimension = true;
                    hunter.sendMessage(plugin.msg("dimension-paused-hunter"));
                    hunter.playSound(hunter.getLocation(), Sound.BLOCK_PORTAL_TRAVEL, 0.5f, 0.8f);
                    updateBossBars(asTarget, hunter, player);
                } else if (sameWorld && asTarget.pausedForDimension) {
                    resumeDimensionHunt(asTarget, hunter, player);
                }
            }
        }

        HuntSession asHunter = byHunter.get(id);
        if (asHunter != null) {
            Player target = Bukkit.getPlayer(asHunter.targetId);
            if (target != null && target.isOnline()) {
                boolean sameWorld = player.getWorld().getUID().equals(target.getWorld().getUID());
                if (sameWorld && asHunter.pausedForDimension) {
                    resumeDimensionHunt(asHunter, player, target);
                } else if (!sameWorld && !asHunter.pausedForDimension) {
                    asHunter.pausedForDimension = true;
                    player.sendMessage(plugin.msg("wrong-dimension"));
                    updateBossBars(asHunter, player, target);
                }
            }
        }
    }

    private void resumeDimensionHunt(HuntSession session, Player hunter, Player target) {
        session.pausedForDimension = false;
        if (plugin.getConfig().getBoolean("hunt.block-elytra", true) && target.isGliding()) {
            target.setGliding(false);
        }

        String hRaw = plugin.getConfig().getString("messages.dimension-resumed-hunter", "")
                .replace("{target}", target.getName());
        hunter.sendMessage(plugin.parse(plugin.getConfig().getString("messages.prefix", "") + hRaw));
        hunter.playSound(hunter.getLocation(), Sound.ITEM_LODESTONE_COMPASS_LOCK, 1.0f, 1.25f);

        target.sendActionBar(plugin.rawMsg("being-hunted-actionbar"));
        target.sendMessage(plugin.msg("dimension-resumed-target"));
        target.playSound(target.getLocation(), Sound.ENTITY_WARDEN_HEARTBEAT, 1.0f, 1.0f);

        updateBossBars(session, hunter, target);
    }

    /**
     * Captured at EventPriority.LOWEST on PlayerDeathEvent BEFORE any Lifesteal plugin modifies MAX_HEALTH.
     */
    public void capturePreDeathSnapshot(Player victim) {
        HuntSession session = byTarget.get(victim.getUniqueId());
        if (session == null) {
            return;
        }
        if (deathSnapshots.containsKey(victim.getUniqueId())) {
            return;
        }
        Player hunter = Bukkit.getPlayer(session.hunterId);
        double victimPreHp = getMaxHealth(victim);
        double hunterPreHp = (hunter != null && hunter.isOnline()) ? getMaxHealth(hunter) : -1.0;
        boolean isQuitKill = combatLogKilling.contains(victim.getUniqueId());
        deathSnapshots.put(victim.getUniqueId(), new DeathSnapshot(victimPreHp, hunterPreHp, isQuitKill));
    }

    /**
     * Handles hunted player disconnecting during an active hunt:
     * - Strikes 1 & 2: Hunt session is cancelled cleanly (hunter keeps compass).
     * - Strike 3: Executes the combat logger, persists exact 1-heart deduction across disconnect/respawn,
     *   transfers exactly 1 heart to the hunter (never to the victim), removes compass, and ends hunt.
     */
    public void handleTargetDisconnect(Player target) {
        HuntSession session = byTarget.get(target.getUniqueId());
        if (session == null) {
            return;
        }

        int maxStrikes = Math.max(1, plugin.getConfig().getInt("hunt.max-disconnect-strikes", 3));
        int strikes = stateManager.incrementDisconnectStrikes(target.getUniqueId());

        if (strikes >= maxStrikes) {
            UUID targetId = target.getUniqueId();
            Player hunter = Bukkit.getPlayer(session.hunterId);

            double victimPreHp = getMaxHealth(target);
            double hunterPreHp = (hunter != null && hunter.isOnline()) ? getMaxHealth(hunter) : -1.0;
            combatLogKilling.add(targetId);
            deathSnapshots.put(targetId, new DeathSnapshot(victimPreHp, hunterPreHp, true));

            String prefix = plugin.getConfig().getString("messages.prefix", "");
            String bRaw = plugin.getConfig().getString("messages.combat-log-death-broadcast", "")
                    .replace("{target}", target.getName());
            Bukkit.broadcast(plugin.parse(prefix + bRaw));

            target.setHealth(0.0);

            if (byTarget.containsKey(targetId)) {
                completeHuntOnTargetDeath(target);
            }

            combatLogKilling.remove(targetId);
            deathSnapshots.remove(targetId);
            return;
        }

        removeSession(session);
        Player hunter = Bukkit.getPlayer(session.hunterId);
        if (hunter != null && hunter.isOnline()) {
            ItemStack compass = factory.findCompassInPlayer(hunter, session.compassUid);
            if (compass != null) {
                factory.clearCompassTarget(compass);
            }
            String raw = plugin.getConfig().getString("messages.disconnect-cancelled-hunter", "")
                    .replace("{target}", target.getName())
                    .replace("{strikes}", String.valueOf(strikes))
                    .replace("{max}", String.valueOf(maxStrikes));
            hunter.sendMessage(plugin.parse(plugin.getConfig().getString("messages.prefix", "") + raw));
            hunter.playSound(hunter.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.8f, 0.7f);
        }
    }

    /**
     * Completes a hunt when the target dies (PvP, natural/intentional death, or 3rd combat-log execution).
     * Guarantees:
     * - Runs AT MOST ONCE per hunt (atomic byTarget.remove).
     * - Deducts EXACTLY 1 heart (2.0 HP) from the victim — never 0 on quit-kill, never 2 with Lifesteal plugins.
     * - Transfers EXACTLY 1 heart to the hunter — never duplicates, never gives a heart to the victim.
     * - Removes the Hunter Compass and displays "The hunting is over."
     */
    public void completeHuntOnTargetDeath(Player victim) {
        UUID victimId = victim.getUniqueId();
        HuntSession session = byTarget.remove(victimId);
        if (session == null) {
            return;
        }

        byHunter.remove(session.hunterId);
        cleanupBossBars(session);
        stateManager.resetDisconnectStrikes(victimId);

        DeathSnapshot snap = deathSnapshots.remove(victimId);
        boolean isQuitKill = (snap != null && snap.isQuitKill()) || combatLogKilling.contains(victimId);
        double victimPreHp = (snap != null) ? snap.victimPreHp() : getMaxHealth(victim);
        double hunterPreHp = (snap != null) ? snap.hunterPreHp() : -1.0;

        Player hunter = Bukkit.getPlayer(session.hunterId);

        processExactHeartTransfer(session, hunter, victim, victimPreHp, hunterPreHp, isQuitKill);

        if (hunter != null && hunter.isOnline()) {
            factory.removeCompassFromPlayer(hunter, session.compassUid);
        } else {
            stateManager.queueCompassRemoval(session.hunterId);
        }

        Component overMsg = plugin.msg("hunting-over");
        if (!isQuitKill && victim.isOnline()) {
            victim.sendMessage(overMsg);
        }
        if (hunter != null && hunter.isOnline()) {
            hunter.sendMessage(overMsg);
            hunter.playSound(hunter.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
        }
    }

    private void processExactHeartTransfer(
            HuntSession session,
            Player onlineHunter,
            Player victim,
            double victimPreHp,
            double hunterPreHp,
            boolean isQuitKill
    ) {
        if (!plugin.getConfig().getBoolean("heart-transfer.enabled", true)) {
            return;
        }

        String mode = plugin.getConfig().getString("heart-transfer.mode", "BUILTIN").trim().toUpperCase();
        int minHearts = Math.max(1, plugin.getConfig().getInt("heart-transfer.builtin.min-hearts", 1));
        double minHp = minHearts * 2.0;
        boolean preventDupeAtMin = plugin.getConfig().getBoolean("heart-transfer.prevent-dupe-at-min-hearts", true);

        if (preventDupeAtMin && victimPreHp <= minHp + 0.01) {
            if (onlineHunter != null && onlineHunter.isOnline()) {
                String raw = plugin.getConfig().getString("messages.heart-none-left", "")
                        .replace("{target}", victim.getName());
                onlineHunter.sendMessage(plugin.parse(plugin.getConfig().getString("messages.prefix", "") + raw));
            }
            return;
        }

        double expectedVictimMaxHp = Math.max(minHp, victimPreHp - 2.0);
        UUID victimId = victim.getUniqueId();
        UUID hunterId = session.hunterId;
        String hunterName = session.hunterName;
        String victimName = victim.getName();

        if (isQuitKill) {
            boolean runCmdOnRejoin = "COMMANDS".equals(mode)
                    && plugin.getConfig().getBoolean("heart-transfer.commands.run-victim-command-on-rejoin-if-quit", true);

            stateManager.setPendingHeartDeduction(
                    victimId,
                    new CompassStateManager.PendingHeartDeduction(expectedVictimMaxHp, hunterName, runCmdOnRejoin, true)
            );

            if ("COMMANDS".equals(mode)) {
                if (!runCmdOnRejoin) {
                    runConfiguredCommands("heart-transfer.commands.on-deduct-victim", hunterName, victimName);
                }
                runConfiguredCommands("heart-transfer.commands.on-reward-hunter", hunterName, victimName);
            } else {
                enforceMaxHealth(victim, expectedVictimMaxHp);
                deliverBuiltinHeartToHunter(hunterId, onlineHunter);
            }

            notifyHunterHeartClaimed(onlineHunter, victimName);
            return;
        }

        stateManager.setPendingHeartDeduction(
                victimId,
                new CompassStateManager.PendingHeartDeduction(expectedVictimMaxHp, hunterName, false, false)
        );

        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            Player liveVictim = Bukkit.getPlayer(victimId);
            Player liveHunter = Bukkit.getPlayer(hunterId);

            boolean alreadyDeductedByOtherPlugin = false;
            if (liveVictim != null && liveVictim.isOnline()) {
                double nowVictimHp = getMaxHealth(liveVictim);
                alreadyDeductedByOtherPlugin = nowVictimHp <= expectedVictimMaxHp + 0.01;
                if (Math.abs(nowVictimHp - expectedVictimMaxHp) > 0.01) {
                    enforceMaxHealth(liveVictim, expectedVictimMaxHp);
                }
            }

            boolean hunterAlreadyRewardedByOtherPlugin = (liveHunter != null && liveHunter.isOnline()
                    && hunterPreHp > 0.0
                    && getMaxHealth(liveHunter) >= hunterPreHp + 1.99);

            if ("COMMANDS".equals(mode)) {
                if (!alreadyDeductedByOtherPlugin) {
                    runConfiguredCommands("heart-transfer.commands.on-deduct-victim", hunterName, victimName);
                }
                if (!hunterAlreadyRewardedByOtherPlugin) {
                    runConfiguredCommands("heart-transfer.commands.on-reward-hunter", hunterName, victimName);
                }
            } else {
                if (!hunterAlreadyRewardedByOtherPlugin) {
                    deliverBuiltinHeartToHunter(hunterId, liveHunter);
                }
            }

            if (liveVictim != null && liveVictim.isOnline()) {
                String vRaw = plugin.getConfig().getString("messages.heart-lost-target", "")
                        .replace("{hunter}", hunterName);
                liveVictim.sendMessage(plugin.parse(plugin.getConfig().getString("messages.prefix", "") + vRaw));
            }
            notifyHunterHeartClaimed(liveHunter, victimName);
        }, 2L);
    }

    public void verifyPendingDeduction(Player player, boolean isRespawn) {
        UUID id = player.getUniqueId();
        CompassStateManager.PendingHeartDeduction pending = stateManager.getPendingHeartDeduction(id);
        if (pending == null) {
            return;
        }

        if (!isRespawn && player.isDead()) {
            return;
        }

        long delayTicks = isRespawn ? 5L : 10L;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!player.isOnline() || player.isDead()) {
                return;
            }
            CompassStateManager.PendingHeartDeduction current = stateManager.getPendingHeartDeduction(id);
            if (current == null) {
                return;
            }

            double nowHp = getMaxHealth(player);
            double expectedHp = current.expectedMaxHp();

            if (current.runCommandOnRejoin()) {
                if (nowHp > expectedHp + 0.01) {
                    runConfiguredCommands("heart-transfer.commands.on-deduct-victim", current.hunterName(), player.getName());
                }
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    if (player.isOnline() && !player.isDead()) {
                        enforceMaxHealth(player, expectedHp);
                    }
                }, 2L);
            } else {
                if (Math.abs(nowHp - expectedHp) > 0.01) {
                    enforceMaxHealth(player, expectedHp);
                }
            }

            if (current.notifyVictim()) {
                String vRaw = plugin.getConfig().getString("messages.heart-lost-target", "")
                        .replace("{hunter}", current.hunterName());
                player.sendMessage(plugin.parse(plugin.getConfig().getString("messages.prefix", "") + vRaw));
            }

            stateManager.clearPendingHeartDeduction(id);
        }, delayTicks);
    }

    private void deliverBuiltinHeartToHunter(UUID hunterId, Player onlineHunter) {
        if (onlineHunter != null && onlineHunter.isOnline()) {
            ItemStack heart = factory.createStolenHeartItem();
            Map<Integer, ItemStack> ov = onlineHunter.getInventory().addItem(heart);
            ov.values().forEach(drop -> onlineHunter.getWorld().dropItemNaturally(onlineHunter.getLocation(), drop));
        } else {
            stateManager.queueHeartReward(hunterId);
        }
    }

    private void notifyHunterHeartClaimed(Player onlineHunter, String victimName) {
        if (onlineHunter != null && onlineHunter.isOnline()) {
            String hRaw = plugin.getConfig().getString("messages.heart-transferred-hunter", "")
                    .replace("{target}", victimName);
            onlineHunter.sendMessage(plugin.parse(plugin.getConfig().getString("messages.prefix", "") + hRaw));
            onlineHunter.playSound(onlineHunter.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1.0f, 1.2f);
        }
    }

    private void runConfiguredCommands(String path, String hunterName, String victimName) {
        List<String> cmds = plugin.getConfig().getStringList(path);
        for (String raw : cmds) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String parsed = raw.replace("%hunter%", hunterName).replace("%victim%", victimName);
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), parsed);
        }
    }

    private double getMaxHealth(Player player) {
        AttributeInstance attr = player.getAttribute(Attribute.MAX_HEALTH);
        return (attr != null) ? attr.getBaseValue() : 20.0;
    }

    private void enforceMaxHealth(Player player, double targetMaxHp) {
        AttributeInstance attr = player.getAttribute(Attribute.MAX_HEALTH);
        if (attr != null) {
            attr.setBaseValue(targetMaxHp);
            if (!player.isDead() && player.getHealth() > targetMaxHp) {
                player.setHealth(targetMaxHp);
            }
        }
    }

    public boolean forceCancelHuntFor(UUID anyPlayerId) {
        HuntSession session = byHunter.get(anyPlayerId);
        if (session == null) {
            session = byTarget.get(anyPlayerId);
        }
        if (session == null) {
            return false;
        }
        removeSession(session);
        Player hunter = Bukkit.getPlayer(session.hunterId);
        if (hunter != null && hunter.isOnline()) {
            ItemStack compass = factory.findCompassInPlayer(hunter, session.compassUid);
            if (compass != null) {
                factory.clearCompassTarget(compass);
            }
            hunter.sendMessage(plugin.msg("hunting-over"));
        }
        Player target = Bukkit.getPlayer(session.targetId);
        if (target != null && target.isOnline()) {
            target.sendMessage(plugin.msg("hunting-over"));
        }
        return true;
    }

    private void tickFast() {
        if (byHunter.isEmpty()) {
            return;
        }

        double closeRange = plugin.getConfig().getDouble("hunt.close-range-blocks", 500.0);
        double closeRangeSq = closeRange * closeRange;
        double rayLength = plugin.getConfig().getDouble("hunt.ray-length-blocks", 24.0);
        double rayStep = Math.max(0.35, plugin.getConfig().getDouble("hunt.ray-step-blocks", 0.75));
        boolean blockElytra = plugin.getConfig().getBoolean("hunt.block-elytra", true);

        for (HuntSession session : new ArrayList<>(byHunter.values())) {
            Player hunter = Bukkit.getPlayer(session.hunterId);
            Player target = Bukkit.getPlayer(session.targetId);

            if (target == null || !target.isOnline() || hunter == null || !hunter.isOnline()) {
                continue;
            }

            boolean sameWorld = hunter.getWorld().getUID().equals(target.getWorld().getUID());
            if (!sameWorld) {
                if (!session.pausedForDimension) {
                    session.pausedForDimension = true;
                    hunter.sendMessage(plugin.msg("dimension-paused-hunter"));
                    updateBossBars(session, hunter, target);
                }
                continue;
            } else if (session.pausedForDimension) {
                resumeDimensionHunt(session, hunter, target);
            }

            if (blockElytra && target.isGliding()) {
                target.setGliding(false);
                target.sendActionBar(plugin.rawMsg("elytra-blocked"));
            }

            ItemStack compass = factory.findCompassInPlayer(hunter, session.compassUid);
            if (compass != null) {
                factory.pointCompassTo(compass, target.getLocation());
            }

            double distSq = hunter.getLocation().distanceSquared(target.getLocation());
            if (distSq <= closeRangeSq) {
                if (!session.closeRangeTriggered) {
                    session.closeRangeTriggered = true;
                    String hRaw = plugin.getConfig().getString("messages.close-range-hunter", "")
                            .replace("{target}", target.getName());
                    hunter.sendMessage(plugin.parse(plugin.getConfig().getString("messages.prefix", "") + hRaw));
                    hunter.playSound(hunter.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 0.8f, 1.3f);

                    target.sendMessage(plugin.msg("close-range-target"));
                    target.playSound(target.getLocation(), Sound.ENTITY_WITHER_SPAWN, 0.6f, 1.2f);
                    updateBossBars(session, hunter, target);
                }
                renderTrackingRay(hunter, target, rayLength, rayStep);
            }
        }
    }

    private void renderTrackingRay(Player hunter, Player target, double maxRayLength, double step) {
        Location start = hunter.getEyeLocation().add(0, -0.25, 0);
        Location targetCenter = target.getLocation().add(0, 1.0, 0);
        Vector delta = targetCenter.toVector().subtract(start.toVector());
        double dist = delta.length();
        if (dist < 1.5) {
            return;
        }

        Vector dir = delta.normalize();
        double drawDist = Math.min(maxRayLength, dist - 0.5);

        double dy = targetCenter.getY() - start.getY();
        Color beamColor;
        if (dy < -8.0) {
            beamColor = Color.fromRGB(255, 110, 20);
        } else if (dy > 8.0) {
            beamColor = Color.fromRGB(80, 220, 255);
        } else {
            beamColor = Color.fromRGB(255, 30, 55);
        }

        Particle.DustOptions beamDust = new Particle.DustOptions(beamColor, 1.35f);
        Particle.DustOptions tipDust = new Particle.DustOptions(Color.fromRGB(255, 255, 255), 1.75f);

        for (double d = 1.6; d <= drawDist; d += step) {
            Location pt = start.clone().add(dir.clone().multiply(d));
            hunter.spawnParticle(Particle.DUST, pt, 1, 0, 0, 0, 0, beamDust, true);
        }

        Location tip = start.clone().add(dir.clone().multiply(drawDist));
        hunter.spawnParticle(Particle.DUST, tip, 3, 0.08, 0.08, 0.08, 0, tipDust, true);
    }

    private void tickOneSecond() {
        if (byHunter.isEmpty()) {
            return;
        }

        boolean pauseTimerDim = plugin.getConfig().getBoolean("hunt.pause-timer-on-dimension-change", true);

        for (HuntSession session : new ArrayList<>(byHunter.values())) {
            Player hunter = Bukkit.getPlayer(session.hunterId);
            Player target = Bukkit.getPlayer(session.targetId);

            if (target == null || !target.isOnline()) {
                continue;
            }

            if (!session.pausedForDimension) {
                target.sendActionBar(plugin.rawMsg("being-hunted-actionbar"));
            }

            if (session.closeRangeTriggered) {
                boolean shouldTick = !session.pausedForDimension || !pauseTimerDim;
                if (shouldTick) {
                    session.remainingTimerSeconds--;
                    if (session.remainingTimerSeconds <= 0) {
                        handleTargetEscaped(session, hunter, target);
                        continue;
                    }
                }
                updateBossBars(session, hunter, target);
            }
        }
    }

    private void handleTargetEscaped(HuntSession session, Player hunter, Player target) {
        removeSession(session);
        stateManager.resetDisconnectStrikes(session.targetId);

        if (plugin.getConfig().getBoolean("hunt.consume-compass-on-escape", true)) {
            if (hunter != null && hunter.isOnline()) {
                factory.removeCompassFromPlayer(hunter, session.compassUid);
            } else {
                stateManager.queueCompassRemoval(session.hunterId);
            }
        } else if (hunter != null && hunter.isOnline()) {
            ItemStack compass = factory.findCompassInPlayer(hunter, session.compassUid);
            if (compass != null) {
                factory.clearCompassTarget(compass);
            }
        }

        String prefix = plugin.getConfig().getString("messages.prefix", "");
        String escRaw = plugin.getConfig().getString("messages.target-escaped-broadcast", "")
                .replace("{target}", session.targetName);
        Bukkit.broadcast(plugin.parse(prefix + escRaw));

        Component over = plugin.msg("hunting-over");
        if (hunter != null && hunter.isOnline()) {
            hunter.sendMessage(over);
        }
        if (target != null && target.isOnline()) {
            target.sendMessage(over);
            target.playSound(target.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.15f);
        }
    }

    private void updateBossBars(HuntSession session, Player hunter, Player target) {
        if (!session.closeRangeTriggered) {
            return;
        }
        float progress = Math.max(0.0f, Math.min(1.0f, (float) session.remainingTimerSeconds / (float) session.totalTimerSeconds));
        String timeStr = formatTime(session.remainingTimerSeconds);
        String pausedTag = session.pausedForDimension ? " <yellow>(PAUSED - Different Dimension)</yellow>" : "";

        Component hunterTitle = plugin.parse("<dark_red><bold>Hunting " + session.targetName + "</bold></dark_red> <dark_gray>|</dark_gray> <white>" + timeStr + "</white>" + pausedTag);
        Component targetTitle = plugin.parse("<dark_red><bold>Escape Timer:</bold></dark_red> <white>" + timeStr + "</white>" + pausedTag);

        BossBar.Color color = session.pausedForDimension ? BossBar.Color.YELLOW : BossBar.Color.RED;

        if (hunter != null && hunter.isOnline()) {
            if (session.hunterBar == null) {
                session.hunterBar = BossBar.bossBar(hunterTitle, progress, color, BossBar.Overlay.NOTCHED_12);
                hunter.showBossBar(session.hunterBar);
            } else {
                session.hunterBar.name(hunterTitle);
                session.hunterBar.progress(progress);
                session.hunterBar.color(color);
            }
        }

        if (target != null && target.isOnline()) {
            if (session.targetBar == null) {
                session.targetBar = BossBar.bossBar(targetTitle, progress, color, BossBar.Overlay.NOTCHED_12);
                target.showBossBar(session.targetBar);
            } else {
                session.targetBar.name(targetTitle);
                session.targetBar.progress(progress);
                session.targetBar.color(color);
            }
        }
    }

    private void removeSession(HuntSession session) {
        byHunter.remove(session.hunterId);
        byTarget.remove(session.targetId);
        cleanupBossBars(session);
    }

    private void cleanupBossBars(HuntSession session) {
        if (session.hunterBar != null) {
            Player h = Bukkit.getPlayer(session.hunterId);
            if (h != null) {
                h.hideBossBar(session.hunterBar);
            }
            session.hunterBar = null;
        }
        if (session.targetBar != null) {
            Player t = Bukkit.getPlayer(session.targetId);
            if (t != null) {
                t.hideBossBar(session.targetBar);
            }
            session.targetBar = null;
        }
    }

    public void reattachBossBarOnJoin(Player player) {
        HuntSession asHunter = byHunter.get(player.getUniqueId());
        if (asHunter != null && asHunter.closeRangeTriggered) {
            asHunter.hunterBar = null;
            updateBossBars(asHunter, player, Bukkit.getPlayer(asHunter.targetId));
        }
    }

    private String formatTime(int totalSeconds) {
        int s = Math.max(0, totalSeconds);
        int mins = s / 60;
        int secs = s % 60;
        return String.format("%02d:%02d", mins, secs);
    }

    private record DeathSnapshot(double victimPreHp, double hunterPreHp, boolean isQuitKill) {
    }

    public static final class HuntSession {
        public final UUID hunterId;
        public final String hunterName;
        public final UUID targetId;
        public final String targetName;
        public final String compassUid;
        public final int totalTimerSeconds;
        public int remainingTimerSeconds;
        public boolean closeRangeTriggered = false;
        public boolean pausedForDimension = false;
        public BossBar hunterBar;
        public BossBar targetBar;

        public HuntSession(UUID hunterId, String hunterName, UUID targetId, String targetName, String compassUid, int totalTimerSeconds) {
            this.hunterId = hunterId;
            this.hunterName = hunterName;
            this.targetId = targetId;
            this.targetName = targetName;
            this.compassUid = compassUid;
            this.totalTimerSeconds = totalTimerSeconds;
            this.remainingTimerSeconds = totalTimerSeconds;
        }
    }
}
