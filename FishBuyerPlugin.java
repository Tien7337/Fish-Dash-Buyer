package vn.lgsmp.fishbuyer;

import com.oheers.fish.api.fishing.items.IFish;
import com.oheers.fish.api.fishing.items.IRarity;
import com.oheers.fish.fishing.items.FishManager;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.util.*;

public final class FishBuyerPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private static final String TAG = "lgsmp_fishbuyer";
    private static final int PAGE_SIZE = 45;
    private FishManager fishManager;
    private final List<FishEntry> catalogue = new ArrayList<>();

    @Override public void onEnable() {
        saveDefaultConfig();
        if (Bukkit.getPluginManager().getPlugin("EvenMoreFish") == null) {
            getLogger().severe("EvenMoreFish is missing. Disabling FishBuyer.");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        try {
            fishManager = FishManager.getInstance();
            if (fishManager == null) throw new IllegalStateException("EvenMoreFish FishManager is not ready");
            rebuildCatalogue();
        } catch (Throwable t) {
            getLogger().severe("Could not connect to EvenMoreFish API: " + t.getMessage());
            t.printStackTrace();
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("fishbuyer")).setExecutor(this);
        getLogger().info("FishBuyer enabled. Loaded " + catalogue.size() + " fish from EvenMoreFish.");
    }

    private void rebuildCatalogue() {
        catalogue.clear();
        Map<String, ? extends IRarity> rarities = FishManager.getInstance().getRarityMap();
        if (rarities == null) return;
        for (IRarity rarity : rarities.values()) {
            if (rarity == null || rarity.isDisabled()) continue;
            List<? extends IFish> fishList = rarity.getFishList();
            if (fishList == null) continue;
            for (IFish fish : fishList) {
                if (fish == null || fish.getId() == null) continue;
                catalogue.add(new FishEntry(rarity.getId(), fish.getId(), fish.getName(), fish));
                String path = pricePath(rarity.getId(), fish.getId());
                if (!getConfig().contains(path + ".amount")) {
                    // Migrate the old beta format: prices.<rarity>.<fish-id>: <number>
                    if (getConfig().isInt(path)) {
                        int oldAmount = getConfig().getInt(path);
                        String oldMaterial = getConfig().getString("reward.material", "GOLD_INGOT");
                        getConfig().set(path, null);
                        getConfig().set(path + ".amount", oldAmount);
                        getConfig().set(path + ".material", oldMaterial);
                    } else {
                        PriceDefaults defaults = randomDefaults(rarity.getId(), fish.getId());
                        getConfig().set(path + ".amount", defaults.amount);
                        getConfig().set(path + ".material", defaults.material.name());
                    }
                }
            }
        }
        catalogue.sort(Comparator.comparingInt((FishEntry e) -> rarityOrder(e.rarityId))
                .thenComparing(e -> e.displayName.toLowerCase(Locale.ROOT)));
        saveConfig();
    }

    private PriceDefaults randomDefaults(String rarity, String fishId) {
        String r = rarity.toLowerCase(Locale.ROOT);
        int seed = Math.abs(Objects.hash(r, fishId.toLowerCase(Locale.ROOT)));
        if (r.contains("junk")) return new PriceDefaults(1 + seed % 3, Material.IRON_INGOT);
        if (r.contains("common")) {
            return (seed % 4 == 0)
                    ? new PriceDefaults(1 + seed % 2, Material.GOLD_INGOT)
                    : new PriceDefaults(2 + seed % 3, Material.IRON_INGOT);
        }
        if (r.contains("rare")) {
            return (seed % 3 == 0)
                    ? new PriceDefaults(2 + seed % 2, Material.IRON_INGOT)
                    : new PriceDefaults(1 + seed % 4, Material.GOLD_INGOT);
        }
        if (r.contains("epic")) {
            return (seed % 5 == 0)
                    ? new PriceDefaults(1 + seed % 2, Material.DIAMOND)
                    : new PriceDefaults(3 + seed % 5, Material.GOLD_INGOT);
        }
        if (r.contains("legend")) {
            return (seed % 3 == 0)
                    ? new PriceDefaults(2 + seed % 4, Material.GOLD_INGOT)
                    : new PriceDefaults(2 + seed % 5, Material.DIAMOND);
        }
        return new PriceDefaults(1 + seed % 3, Material.GOLD_INGOT);
    }

    private int priceAmount(FishEntry entry) {
        return Math.max(0, getConfig().getInt(pricePath(entry.rarityId, entry.fishId) + ".amount", 1));
    }

    private Material priceMaterial(FishEntry entry) {
        String name = getConfig().getString(pricePath(entry.rarityId, entry.fishId) + ".material", "GOLD_INGOT");
        Material material = Material.matchMaterial(name == null ? "GOLD_INGOT" : name);
        return material == null || material.isAir() ? Material.GOLD_INGOT : material;
    }

    private static final class PriceDefaults {
        final int amount; final Material material;
        PriceDefaults(int amount, Material material) { this.amount = amount; this.material = material; }
    }

    private int rarityOrder(String rarity) {
        String r = rarity.toLowerCase(Locale.ROOT);
        if (r.contains("common")) return 0;
        if (r.contains("rare")) return 1;
        if (r.contains("epic")) return 2;
        if (r.contains("legend")) return 3;
        if (r.contains("junk")) return 4;
        return 5;
    }

    private String pricePath(String rarity, String fishId) {
        return "prices." + safeKey(rarity) + "." + safeKey(fishId);
    }
    private String safeKey(String s) { return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "_"); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            sender.sendMessage(color("&e/fishbuyer bind <npcId> &7- G\u1eafn NPC Citizens l\u00e0m ng\u01b0\u1eddi thu mua"));
            sender.sendMessage(color("&e/fishbuyer unbind <npcId> &7- G\u1ee1 ch\u1ee9c n\u0103ng thu mua"));
            sender.sendMessage(color("&e/fishbuyer reload &7- T\u1ea3i l\u1ea1i gi\u00e1 v\u00e0 danh s\u00e1ch c\u00e1"));
            return true;
        }
        if (args[0].equalsIgnoreCase("reload")) {
            reloadConfig(); rebuildCatalogue();
            sender.sendMessage(color("&a\u0110\u00e3 t\u1ea3i l\u1ea1i. C\u00f3 " + catalogue.size() + " lo\u00e0i c\u00e1."));
            return true;
        }
        if (!(sender instanceof Player) && !args[0].equalsIgnoreCase("bind") && !args[0].equalsIgnoreCase("unbind")) {
            sender.sendMessage("Player only."); return true;
        }
        if ((args[0].equalsIgnoreCase("bind") || args[0].equalsIgnoreCase("unbind")) && args.length >= 2) {
            try {
                int id = Integer.parseInt(args[1]);
                Object npc = getCitizensNpc(id);
                if (npc == null) { sender.sendMessage(color("&cKh\u00f4ng t\u00ecm th\u1ea5y NPC ID n\u00e0y trong Citizens.")); return true; }
                Entity entity = (Entity) Class.forName("net.citizensnpcs.api.npc.NPC").getMethod("getEntity").invoke(npc);
                if (args[0].equalsIgnoreCase("bind")) {
                    List<Integer> ids = getConfig().getIntegerList("buyer-npcs");
                    if (!ids.contains(id)) ids.add(id);
                    getConfig().set("buyer-npcs", ids); saveConfig();
                    if (entity != null) entity.addScoreboardTag(TAG);
                    sender.sendMessage(color("&a\u0110\u00e3 g\u1eafn NPC #" + id + " l\u00e0m NPC thu mua c\u00e1."));
                } else {
                    List<Integer> ids = getConfig().getIntegerList("buyer-npcs");
                    ids.remove(Integer.valueOf(id));
                    getConfig().set("buyer-npcs", ids); saveConfig();
                    if (entity != null) entity.removeScoreboardTag(TAG);
                    sender.sendMessage(color("&e\u0110\u00e3 g\u1ee1 NPC #" + id + " kh\u1ecfi ch\u1ee9c n\u0103ng thu mua."));
                }
            } catch (NumberFormatException ex) { sender.sendMessage(color("&cNPC ID ph\u1ea3i l\u00e0 s\u1ed1.")); }
            catch (Exception ex) { sender.sendMessage(color("&cKh\u00f4ng truy c\u1eadp \u0111\u01b0\u1ee3c Citizens API. Ki\u1ec3m tra Citizens \u0111\u00e3 b\u1eadt ch\u01b0a.")); getLogger().warning(ex.toString()); }
            return true;
        }
        sender.sendMessage(color("&cSai c\u00fa ph\u00e1p. D\u00f9ng /fishbuyer help"));
        return true;
    }

    private Object getCitizensNpc(int id) throws Exception {
        Class<?> api = Class.forName("net.citizensnpcs.api.CitizensAPI");
        Object registry = api.getMethod("getNPCRegistry").invoke(null);
        Class<?> registryType = Class.forName("net.citizensnpcs.api.npc.NPCRegistry");
        Object npc = registryType.getMethod("getById", int.class).invoke(registry, id);
        if (npc == null) return null;
        return npc;
    }

    @EventHandler(ignoreCancelled = true)
    public void onNpcClick(PlayerInteractEntityEvent event) {
        if (isBuyerNpc(event.getRightClicked())) {
            event.setCancelled(true);
            openShop(event.getPlayer(), 0);
        }
    }

    private boolean isBuyerNpc(Entity entity) {
        try {
            Class<?> api = Class.forName("net.citizensnpcs.api.CitizensAPI");
            Object registry = api.getMethod("getNPCRegistry").invoke(null);
            Class<?> registryType = Class.forName("net.citizensnpcs.api.npc.NPCRegistry");
            Object npc = registryType.getMethod("getNPC", Entity.class).invoke(registry, entity);
            if (npc == null) return false;
            int id = (Integer) Class.forName("net.citizensnpcs.api.npc.NPC").getMethod("getId").invoke(npc);
            return getConfig().getIntegerList("buyer-npcs").contains(id);
        } catch (Throwable ignored) {
            return entity.getScoreboardTags().contains(TAG);
        }
    }

    private void openShop(Player player, int page) {
        int maxPage = Math.max(0, (catalogue.size() - 1) / PAGE_SIZE);
        page = Math.max(0, Math.min(page, maxPage));
        ShopHolder holder = new ShopHolder(page);
        Inventory inv = Bukkit.createInventory(holder, 54, color("&8Thu mua c\u00e1 &7(" + (page + 1) + "/" + (maxPage + 1) + ")"));
        holder.inventory = inv;
        int start = page * PAGE_SIZE;
        for (int i = 0; i < PAGE_SIZE && start + i < catalogue.size(); i++) {
            FishEntry entry = catalogue.get(start + i);
            ItemStack icon;
            try { icon = entry.fish.give(1); } catch (Throwable ex) { icon = new ItemStack(Material.COD); }
            if (icon == null || icon.getType() == Material.AIR) icon = new ItemStack(Material.COD);
            icon = icon.clone();
            ItemMeta meta = icon.getItemMeta();
            if (meta != null) {
                List<String> lore = meta.hasLore() && meta.getLore() != null ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
                lore.add(" ");
                lore.add(color("&7\u0110\u1ed9 hi\u1ebfm: &f" + entry.rarityId));
                int price = priceAmount(entry);
                lore.add(price <= 0 ? color("&cKh\u00f4ng thu mua") : color("&aGi\u00e1: &e" + price + " " + priceMaterial(entry).name()));
                lore.add(color("&eNh\u1ea5n \u0111\u1ec3 b\u00e1n to\u00e0n b\u1ed9 lo\u00e0i c\u00e1 n\u00e0y"));
                meta.setLore(lore); icon.setItemMeta(meta);
            }
            inv.setItem(i, icon);
        }
        inv.setItem(45, button(Material.ARROW, "&eTrang tr\u01b0\u1edbc"));
        inv.setItem(49, button(Material.BARRIER, "&c\u0110\u00f3ng"));
        inv.setItem(53, button(Material.ARROW, "&eTrang sau"));
        player.openInventory(inv);
    }

    private ItemStack button(Material material, String name) {
        ItemStack item = new ItemStack(material); ItemMeta meta = item.getItemMeta();
        if (meta != null) { meta.setDisplayName(color(name)); item.setItemMeta(meta); }
        return item;
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!(event.getView().getTopInventory().getHolder() instanceof ShopHolder holder)) return;
        event.setCancelled(true);
        if (event.getClickedInventory() == null || event.getClickedInventory() != event.getView().getTopInventory()) return;
        int slot = event.getRawSlot();
        if (holder.confirmEntry != null) {
            if (slot == 11) { sellFish(player, holder.confirmEntry); openShop(player, holder.page); }
            else if (slot == 15) openShop(player, holder.page);
            return;
        }
        if (slot == 49) { player.closeInventory(); return; }
        if (slot == 45) { openShop(player, holder.page - 1); return; }
        if (slot == 53) { openShop(player, holder.page + 1); return; }
        if (slot < 0 || slot >= PAGE_SIZE) return;
        int index = holder.page * PAGE_SIZE + slot;
        if (index >= catalogue.size()) return;
        openConfirm(player, holder.page, catalogue.get(index));
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof ShopHolder) event.setCancelled(true);
    }

    private void openConfirm(Player player, int page, FishEntry entry) {
        ShopHolder holder = new ShopHolder(page, entry);
        Inventory inv = Bukkit.createInventory(holder, 27, color("&8X\u00e1c nh\u1eadn b\u00e1n c\u00e1"));
        holder.inventory = inv;
        int count = countFish(player, entry);
        int price = priceAmount(entry);
        ItemStack icon;
        try { icon = entry.fish.give(1); } catch (Throwable ex) { icon = new ItemStack(Material.COD); }
        if (icon == null || icon.getType() == Material.AIR) icon = new ItemStack(Material.COD);
        icon = icon.clone();
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            List<String> lore = meta.hasLore() && meta.getLore() != null ? new ArrayList<>(meta.getLore()) : new ArrayList<>();
            lore.add(" ");
            lore.add(color("&7S\u1ed1 l\u01b0\u1ee3ng trong t\u00fai: &f" + count));
            lore.add(color("&7Nh\u1eadn \u0111\u01b0\u1ee3c: &e" + ((long) count * Math.max(0, price)) + " " + priceMaterial(entry).name()));
            meta.setLore(lore); icon.setItemMeta(meta);
        }
        inv.setItem(13, icon);
        inv.setItem(11, button(Material.GREEN_WOOL, "&aX\u00e1c nh\u1eadn b\u00e1n t\u1ea5t c\u1ea3"));
        inv.setItem(15, button(Material.RED_WOOL, "&cQuay l\u1ea1i"));
        player.openInventory(inv);
    }

    private int countFish(Player player, FishEntry target) {
        int count = 0;
        for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
            ItemStack item = player.getInventory().getItem(slot);
            if (item == null || item.getType() == Material.AIR || !fishManager.isFish(item)) continue;
            try {
                IFish fish = fishManager.getFish(item);
                if (fish != null && fish.getId().equalsIgnoreCase(target.fishId)
                        && fish.getRarity().getId().equalsIgnoreCase(target.rarityId)) count += item.getAmount();
            } catch (Throwable ignored) { }
        }
        return count;
    }

    private void sellFish(Player player, FishEntry target) {
        int price = priceAmount(target);
        if (price <= 0) { player.sendMessage(color("&cNPC kh\u00f4ng thu mua lo\u00e0i c\u00e1 n\u00e0y.")); return; }
        int count = 0;
        for (int slot = 0; slot < player.getInventory().getSize(); slot++) {
            ItemStack item = player.getInventory().getItem(slot);
            if (item == null || item.getType() == Material.AIR || !fishManager.isFish(item)) continue;
            try {
                IFish fish = fishManager.getFish(item);
                if (fish != null && fish.getId().equalsIgnoreCase(target.fishId)
                        && fish.getRarity().getId().equalsIgnoreCase(target.rarityId)) {
                    count += item.getAmount(); player.getInventory().setItem(slot, null);
                }
            } catch (Throwable ignored) { }
        }
        if (count == 0) { player.sendMessage(color("&cB\u1ea1n kh\u00f4ng c\u00f3 " + target.displayName + " trong t\u00fai.")); return; }
        Material rewardMaterial = priceMaterial(target);
        long total = (long) count * price;
        while (total > 0) {
            int stack = (int) Math.min(total, rewardMaterial.getMaxStackSize());
            Map<Integer, ItemStack> leftovers = player.getInventory().addItem(new ItemStack(rewardMaterial, stack));
            for (ItemStack leftover : leftovers.values()) player.getWorld().dropItemNaturally(player.getLocation(), leftover);
            total -= stack;
        }
        player.sendMessage(color("&a\u0110\u00e3 b\u00e1n &f" + count + "x " + target.displayName + " &av\u00e0 nh\u1eadn &e" + ((long) count * price) + " " + rewardMaterial.name() + "&a."));
    }

    private String color(String text) { return ChatColor.translateAlternateColorCodes('&', text); }

    private static final class FishEntry {
        final String rarityId, fishId, displayName; final IFish fish;
        FishEntry(String rarityId, String fishId, String displayName, IFish fish) {
            this.rarityId = rarityId; this.fishId = fishId; this.displayName = displayName == null ? fishId : displayName; this.fish = fish;
        }
    }

    private static final class ShopHolder implements org.bukkit.inventory.InventoryHolder {
        final int page; final FishEntry confirmEntry; Inventory inventory;
        ShopHolder(int page) { this.page = page; this.confirmEntry = null; }
        ShopHolder(int page, FishEntry confirmEntry) { this.page = page; this.confirmEntry = confirmEntry; }
        @Override public Inventory getInventory() { return inventory; }
    }
}
