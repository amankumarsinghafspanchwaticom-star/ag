package com.huntercompass.listener;

import com.huntercompass.HunterCompassPlugin;
import com.huntercompass.item.HunterCompassFactory;
import com.huntercompass.manager.CompassStateManager;
import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.entity.ChestBoat;
import org.bukkit.entity.ChestedHorse;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.enchantment.PrepareItemEnchantEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.GrindstoneInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.meta.BlockStateMeta;

import java.util.Map;

public final class CompassProtectionListener implements Listener {

    private final HunterCompassPlugin plugin;
    private final HunterCompassFactory factory;
    private final CompassStateManager stateManager;

    public CompassProtectionListener(
            HunterCompassPlugin plugin,
            HunterCompassFactory factory,
            CompassStateManager stateManager
    ) {
        this.plugin = plugin;
        this.factory = factory;
        this.stateManager = stateManager;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        Recipe recipe = event.getRecipe();
        if (!(recipe instanceof Keyed keyed) || !keyed.getKey().equals(stateManager.getRecipeKey())) {
            return;
        }
        event.getInventory().setResult(factory.createHunterCompass());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCraft(CraftItemEvent event) {
        Recipe recipe = event.getRecipe();
        if (!(recipe instanceof Keyed keyed) || !keyed.getKey().equals(stateManager.getRecipeKey())) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            event.setCancelled(true);
            return;
        }
        if (!player.hasPermission("huntercompass.use")) {
            event.setCancelled(true);
            player.sendMessage(plugin.msg("no-permission"));
            return;
        }
        if (event.getAction() == InventoryAction.NOTHING) {
            return;
        }

        if (event.isShiftClick()) {
            event.setCancelled(true);
            ItemStack[] matrix = event.getInventory().getMatrix();
            int craftCount = Integer.MAX_VALUE;
            for (ItemStack slot : matrix) {
                if (slot != null && !slot.getType().isAir()) {
                    craftCount = Math.min(craftCount, slot.getAmount());
                }
            }
            if (craftCount <= 0 || craftCount == Integer.MAX_VALUE) {
                return;
            }
            for (int i = 0; i < matrix.length; i++) {
                ItemStack slot = matrix[i];
                if (slot != null && !slot.getType().isAir()) {
                    int remaining = slot.getAmount() - craftCount;
                    if (remaining > 0) {
                        slot.setAmount(remaining);
                    } else {
                        matrix[i] = null;
                    }
                }
            }
            event.getInventory().setMatrix(matrix);
            for (int c = 0; c < craftCount; c++) {
                Map<Integer, ItemStack> ov = player.getInventory().addItem(factory.createHunterCompass());
                ov.values().forEach(d -> player.getWorld().dropItemNaturally(player.getLocation(), d));
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemDamage(EntityDamageEvent event) {
        if (!plugin.getConfig().getBoolean("compass.indestructible-drop", true)) {
            return;
        }
        if (event.getEntity() instanceof Item item
                && factory.isHunterCompass(item.getItemStack())
                && event.getCause() != EntityDamageEvent.DamageCause.VOID) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemCombust(EntityCombustEvent event) {
        if (plugin.getConfig().getBoolean("compass.indestructible-drop", true)
                && event.getEntity() instanceof Item item
                && factory.isHunterCompass(item.getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        stateManager.syncPlayerRecipeBook(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPrepareEnchant(PrepareItemEnchantEvent event) {
        if (factory.isHunterCompass(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEnchant(EnchantItemEvent event) {
        if (factory.isHunterCompass(event.getItem())) {
            event.setCancelled(true);
            event.getEnchanter().sendActionBar(plugin.rawMsg("enchant-blocked"));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        if (!plugin.getConfig().getBoolean("compass.prevent-rename", true)) {
            return;
        }
        AnvilInventory inv = event.getInventory();
        if (factory.isHunterCompass(inv.getFirstItem()) || factory.isHunterCompass(inv.getSecondItem())) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareGrindstone(PrepareGrindstoneEvent event) {
        GrindstoneInventory inv = event.getInventory();
        if (factory.isHunterCompass(inv.getUpperItem()) || factory.isHunterCompass(inv.getLowerItem())) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareSmithing(PrepareSmithingEvent event) {
        for (ItemStack item : event.getInventory().getContents()) {
            if (factory.isHunterCompass(item)) {
                event.setResult(null);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }

        if (plugin.getConfig().getBoolean("compass.prevent-rename", true)
                && event.getInventory() instanceof AnvilInventory inv
                && event.getRawSlot() == 2
                && (factory.isHunterCompass(inv.getFirstItem())
                || factory.isHunterCompass(inv.getSecondItem())
                || factory.isHunterCompass(event.getCurrentItem()))) {
            event.setCancelled(true);
            player.sendActionBar(plugin.rawMsg("rename-blocked"));
            player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.75f);
            return;
        }

        if (!plugin.getConfig().getBoolean("compass.inventory-only-storage", true)) {
            return;
        }

        Inventory top = event.getView().getTopInventory();
        if (isBlockedContainer(top)) {
            int rawSlot = event.getRawSlot();
            boolean clickedTop = rawSlot >= 0 && rawSlot < top.getSize();
            if (clickedTop) {
                if (factory.isHunterCompass(event.getCursor()) || isSwappedCompass(event, player)) {
                    event.setCancelled(true);
                    denyStorage(player);
                    return;
                }
            } else if (event.isShiftClick() && factory.isHunterCompass(event.getCurrentItem())) {
                event.setCancelled(true);
                denyStorage(player);
                return;
            }
        }

        ItemStack clicked = event.getCurrentItem();
        ItemStack cursor = event.getCursor();
        boolean clickedBundle = clicked != null && Tag.ITEMS_BUNDLES.isTagged(clicked.getType());
        boolean cursorBundle = cursor != null && Tag.ITEMS_BUNDLES.isTagged(cursor.getType());
        if ((clickedBundle && factory.isHunterCompass(cursor))
                || (cursorBundle && factory.isHunterCompass(clicked))) {
            if (event.getClick() == ClickType.LEFT || event.getClick() == ClickType.RIGHT) {
                event.setCancelled(true);
                denyStorage(player);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (!plugin.getConfig().getBoolean("compass.inventory-only-storage", true)) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!factory.isHunterCompass(event.getOldCursor())) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        boolean blockedTop = isBlockedContainer(top);
        for (int rawSlot : event.getRawSlots()) {
            if (blockedTop && rawSlot < top.getSize()) {
                event.setCancelled(true);
                denyStorage(player);
                return;
            }
            ItemStack target = event.getView().getItem(rawSlot);
            if (target != null && Tag.ITEMS_BUNDLES.isTagged(target.getType())) {
                event.setCancelled(true);
                denyStorage(player);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemFrame(PlayerInteractEntityEvent event) {
        if (!plugin.getConfig().getBoolean("compass.inventory-only-storage", true)) {
            return;
        }
        if (!(event.getRightClicked() instanceof ItemFrame)) {
            return;
        }
        Player p = event.getPlayer();
        if (factory.isHunterCompass(p.getInventory().getItemInMainHand())
                || factory.isHunterCompass(p.getInventory().getItemInOffHand())) {
            event.setCancelled(true);
            denyStorage(p);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMoveItem(InventoryMoveItemEvent event) {
        if (plugin.getConfig().getBoolean("compass.inventory-only-storage", true)
                && factory.isHunterCompass(event.getItem())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onHopperPickup(InventoryPickupItemEvent event) {
        if (plugin.getConfig().getBoolean("compass.inventory-only-storage", true)
                && factory.isHunterCompass(event.getItem().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onContainerBreak(BlockBreakEvent event) {
        if (!plugin.getConfig().getBoolean("compass.inventory-only-storage", true)) {
            return;
        }
        Block block = event.getBlock();
        if (block.getState() instanceof Container container) {
            for (ItemStack item : container.getInventory().getContents()) {
                if (factory.isHunterCompass(item)) {
                    event.setCancelled(true);
                    event.getPlayer().sendActionBar(plugin.rawMsg("container-blocked"));
                    return;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onContainerPlace(BlockPlaceEvent event) {
        if (!plugin.getConfig().getBoolean("compass.inventory-only-storage", true)) {
            return;
        }
        ItemStack inHand = event.getItemInHand();
        if (inHand.hasItemMeta() && inHand.getItemMeta() instanceof BlockStateMeta bsm
                && bsm.getBlockState() instanceof Container container) {
            for (ItemStack item : container.getInventory().getContents()) {
                if (factory.isHunterCompass(item)) {
                    event.setCancelled(true);
                    event.getPlayer().sendActionBar(plugin.rawMsg("container-blocked"));
                    return;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpenEjectLegacy(InventoryOpenEvent event) {
        if (!plugin.getConfig().getBoolean("compass.inventory-only-storage", true)) {
            return;
        }
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        Inventory top = event.getView().getTopInventory();
        if (!isBlockedContainer(top)) {
            return;
        }
        boolean ejected = false;
        for (int i = 0; i < top.getSize(); i++) {
            ItemStack item = top.getItem(i);
            if (factory.isHunterCompass(item)) {
                top.setItem(i, null);
                Map<Integer, ItemStack> ov = player.getInventory().addItem(item);
                ov.values().forEach(d -> player.getWorld().dropItemNaturally(player.getLocation(), d));
                ejected = true;
            }
        }
        if (ejected) {
            player.sendMessage(plugin.msg("container-blocked"));
        }
    }

    private boolean isSwappedCompass(InventoryClickEvent event, Player player) {
        if (event.getClick() == ClickType.NUMBER_KEY) {
            return factory.isHunterCompass(player.getInventory().getItem(event.getHotbarButton()));
        }
        if (event.getClick() == ClickType.SWAP_OFFHAND) {
            return factory.isHunterCompass(player.getInventory().getItemInOffHand());
        }
        return false;
    }

    private boolean isBlockedContainer(Inventory inv) {
        if (inv == null) {
            return false;
        }
        InventoryHolder holder = inv.getHolder();
        if (holder != null && holder.getClass().getName().equals("com.huntercompass.gui.TargetGuiHolder")) {
            return false;
        }
        if (holder instanceof ChestedHorse || holder instanceof ChestBoat || holder instanceof StorageMinecart) {
            return true;
        }
        return switch (inv.getType()) {
            case CHEST, ENDER_CHEST, BARREL, SHULKER_BOX, HOPPER, DROPPER, DISPENSER,
                 BLAST_FURNACE, FURNACE, SMOKER, BREWING, CRAFTER, CHISELED_BOOKSHELF, DECORATED_POT -> true;
            default -> false;
        };
    }

    private void denyStorage(Player player) {
        player.sendActionBar(plugin.rawMsg("container-blocked"));
        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_BASS, 0.7f, 0.75f);
        Bukkit.getScheduler().runTask(plugin, player::updateInventory);
    }
}
