package id.tof;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;

public class TowerOfFortune extends JavaPlugin implements Listener, TabExecutor {

    private enum State { IDLE, COUNTDOWN, RUNNING }

    private record Saved(ItemStack[] inv, Location loc, GameMode mode) {}

    private static final int MAX = 8;
    private static final int ARENA_RADIUS = 12;
    private static final int SPAWN_RADIUS = 8;
    private static final int LOBBY_HALF = 7;
    private static final String PREFIX = "§6[ToF] §f";

    private State state = State.IDLE;
    private final Set<UUID> players = new LinkedHashSet<>();
    private final Set<UUID> alive = new HashSet<>();
    private final Map<UUID, Saved> saved = new HashMap<>();
    private final Set<Location> placed = new HashSet<>();
    private final List<ItemStack> pool = new ArrayList<>();
    private final Random rnd = new Random();
    private BukkitTask countdownTask, itemTask;
    private double voidY;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        buildPool();
        Bukkit.getPluginManager().registerEvents(this, this);
        getCommand("tof").setExecutor(this);
        getCommand("tof").setTabCompleter(this);
    }

    @Override
    public void onDisable() {
        if (state != State.IDLE || !players.isEmpty()) endGame(null);
    }

    private void buildPool() {
        for (Material m : new Material[]{Material.WHITE_WOOL, Material.RED_WOOL, Material.BLUE_WOOL, Material.LIME_WOOL})
            pool.add(new ItemStack(m, 8));
        for (Material m : new Material[]{Material.OAK_PLANKS, Material.SPRUCE_PLANKS, Material.BIRCH_PLANKS, Material.DARK_OAK_PLANKS})
            pool.add(new ItemStack(m, 8));

        for (Material m : new Material[]{
                Material.IRON_HELMET, Material.IRON_CHESTPLATE, Material.IRON_LEGGINGS, Material.IRON_BOOTS,
                Material.DIAMOND_HELMET, Material.DIAMOND_CHESTPLATE, Material.DIAMOND_LEGGINGS, Material.DIAMOND_BOOTS,
                Material.WOODEN_SWORD, Material.STONE_SWORD, Material.IRON_SWORD, Material.DIAMOND_SWORD,
                Material.BOW, Material.ARROW, Material.SHIELD, Material.ENDER_PEARL,
                Material.GOLDEN_APPLE, Material.FISHING_ROD, Material.SNOWBALL})
            pool.add(new ItemStack(m, 1));

        ItemStack stick = new ItemStack(Material.STICK, 1);
        stick.addUnsafeEnchantment(Enchantment.KNOCKBACK, 2);
        pool.add(stick);
    }

    private void saveLoc(String path, Location l) {
        getConfig().set(path + ".world", l.getWorld().getName());
        getConfig().set(path + ".x", l.getX());
        getConfig().set(path + ".y", l.getY());
        getConfig().set(path + ".z", l.getZ());
        getConfig().set(path + ".yaw", (double) l.getYaw());
        getConfig().set(path + ".pitch", (double) l.getPitch());
    }

    private boolean has(String path) {
        return getConfig().contains(path + ".world");
    }

    private Location loadLoc(String path) {
        if (!has(path)) return null;
        World w = Bukkit.getWorld(getConfig().getString(path + ".world", ""));
        if (w == null) return null;
        return new Location(w,
                getConfig().getDouble(path + ".x"), getConfig().getDouble(path + ".y"), getConfig().getDouble(path + ".z"),
                (float) getConfig().getDouble(path + ".yaw"), (float) getConfig().getDouble(path + ".pitch"));
    }

    private boolean enabled() {
        return getConfig().getBoolean("enabled", false);
    }

    private boolean ready() {
        if (loadLoc("lobby") == null) return false;
        for (int i = 1; i <= MAX; i++) if (loadLoc("spawns." + i) == null) return false;
        return true;
    }

    private boolean busy() {
        return state != State.IDLE || !players.isEmpty();
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (a.length == 0) {
            s.sendMessage(PREFIX + "/tof join | leave");
            if (s.hasPermission("tof.admin"))
                s.sendMessage(PREFIX + "Admin: /tof lobby <summon|set|remove> | arena <summon|setspawn <1-8>|remove> | enable | disable | status | stop");
            return true;
        }
        switch (a[0].toLowerCase()) {
            case "join" -> { if (s instanceof Player p) join(p); }
            case "leave" -> { if (s instanceof Player p) leave(p); }
            case "lobby" -> { if (s instanceof Player p && admin(s)) lobbyCmd(p, a); }
            case "arena" -> { if (s instanceof Player p && admin(s)) arenaCmd(p, a); }
            case "enable" -> { if (admin(s)) enable(s); }
            case "disable" -> {
                if (admin(s)) {
                    if (busy()) endGame(null);
                    getConfig().set("enabled", false);
                    saveConfig();
                    s.sendMessage(PREFIX + "Minigame dinonaktifkan.");
                }
            }
            case "status" -> { if (admin(s)) status(s); }
            case "stop" -> { if (admin(s)) { endGame(null); s.sendMessage(PREFIX + "Game dihentikan."); } }
            default -> s.sendMessage(PREFIX + "Perintah tidak dikenal.");
        }
        return true;
    }

    private boolean admin(CommandSender s) {
        if (s.hasPermission("tof.admin")) return true;
        s.sendMessage(PREFIX + "§cKamu tidak punya izin.");
        return false;
    }

    private void enable(CommandSender s) {
        if (!ready()) {
            s.sendMessage(PREFIX + "§cBelum siap. Cek /tof status (lobby, 8 spawn, dan world harus sudah dimuat).");
            return;
        }
        getConfig().set("enabled", true);
        saveConfig();
        s.sendMessage(PREFIX + "§aMinigame diaktifkan. Pemain bisa /tof join.");
    }

    private void status(CommandSender s) {
        s.sendMessage(PREFIX + "Aktif: " + (enabled() ? "§aya" : "§cbelum"));
        s.sendMessage(PREFIX + "Lobby: " + stat("lobby"));
        int ok = 0;
        for (int i = 1; i <= MAX; i++) if (loadLoc("spawns." + i) != null) ok++;
        s.sendMessage(PREFIX + "Spawn arena: " + (ok == MAX ? "§a" : "§c") + ok + "/" + MAX);
    }

    private String stat(String path) {
        if (!has(path)) return "§cbelum diset";
        if (loadLoc(path) == null) return "§eworld '" + getConfig().getString(path + ".world") + "' belum dimuat";
        return "§aOK";
    }

    private void lobbyCmd(Player p, String[] a) {
        String sub = a.length > 1 ? a[1].toLowerCase() : "";
        if (busy()) { p.sendMessage(PREFIX + "Tidak bisa saat ada pemain/game berjalan."); return; }
        switch (sub) {
            case "summon" -> {
                Location base = p.getLocation().getBlock().getLocation();
                lobbyBlocks(base, true);
                Location spawn = base.clone().add(0.5, 0, 0.5);
                spawn.setYaw(p.getLocation().getYaw());
                saveLoc("lobby-build", base);
                saveLoc("lobby", spawn);
                saveConfig();
                p.sendMessage(PREFIX + "Lobby dibangun & spawn lobby diset di sini.");
            }
            case "set" -> {
                saveLoc("lobby", p.getLocation());
                saveConfig();
                p.sendMessage(PREFIX + "Spawn lobby diset ke posisimu (tanpa membangun apa pun).");
            }
            case "remove" -> {
                Location b = loadLoc("lobby-build");
                if (b != null) lobbyBlocks(b, false);
                getConfig().set("lobby-build", null);
                getConfig().set("lobby", null);
                getConfig().set("enabled", false);
                saveConfig();
                p.sendMessage(PREFIX + "Lobby dihapus & minigame dinonaktifkan.");
            }
            default -> p.sendMessage(PREFIX + "/tof lobby <summon|set|remove>");
        }
    }

    private void arenaCmd(Player p, String[] a) {
        String sub = a.length > 1 ? a[1].toLowerCase() : "";
        if (busy()) { p.sendMessage(PREFIX + "Tidak bisa saat ada pemain/game berjalan."); return; }
        switch (sub) {
            case "summon" -> {
                Location ploc = p.getLocation();
                Location c = new Location(ploc.getWorld(), ploc.getBlockX(), ploc.getBlockY() - 1, ploc.getBlockZ());
                arenaBlocks(c, true);
                saveLoc("arena-build", c);
                double cx = c.getBlockX() + 0.5, cz = c.getBlockZ() + 0.5;
                for (int i = 0; i < MAX; i++) {
                    double ang = Math.toRadians(i * (360.0 / MAX));
                    double sx = cx + Math.cos(ang) * SPAWN_RADIUS;
                    double sz = cz + Math.sin(ang) * SPAWN_RADIUS;
                    float yaw = (float) Math.toDegrees(Math.atan2(-(cx - sx), cz - sz));
                    saveLoc("spawns." + (i + 1), new Location(c.getWorld(), sx, c.getBlockY() + 1, sz, yaw, 0));
                }
                saveConfig();
                p.sendMessage(PREFIX + "Arena dibangun, 8 spawn diset otomatis. Bangun di area kosong/void!");
            }
            case "setspawn" -> {
                int n = 0;
                try { n = Integer.parseInt(a[2]); } catch (Exception ignored) { }
                if (n < 1 || n > MAX) { p.sendMessage(PREFIX + "/tof arena setspawn <1-" + MAX + ">"); return; }
                saveLoc("spawns." + n, p.getLocation());
                saveConfig();
                p.sendMessage(PREFIX + "Spawn " + n + " diset.");
            }
            case "remove" -> {
                Location b = loadLoc("arena-build");
                if (b != null) arenaBlocks(b, false);
                getConfig().set("arena-build", null);
                getConfig().set("spawns", null);
                getConfig().set("enabled", false);
                saveConfig();
                p.sendMessage(PREFIX + "Arena dihapus & minigame dinonaktifkan.");
            }
            default -> p.sendMessage(PREFIX + "/tof arena <summon|setspawn <1-8>|remove>");
        }
    }

    private void lobbyBlocks(Location base, boolean build) {
        World w = base.getWorld();
        int h = LOBBY_HALF, bx = base.getBlockX(), by = base.getBlockY() - 1, bz = base.getBlockZ();
        for (int dx = -h; dx <= h; dx++) {
            for (int dz = -h; dz <= h; dz++) {
                boolean edge = Math.abs(dx) == h || Math.abs(dz) == h;
                boolean corner = Math.abs(dx) == h && Math.abs(dz) == h;
                w.getBlockAt(bx + dx, by, bz + dz)
                        .setType(build ? (edge ? Material.QUARTZ_BLOCK : Material.POLISHED_ANDESITE) : Material.AIR, false);
                for (int dy = 1; dy <= 3; dy++) {
                    if (build && !edge) continue;
                    Material m = Material.AIR;
                    if (build) m = corner ? (dy == 3 ? Material.SEA_LANTERN : Material.QUARTZ_PILLAR) : Material.GLASS;
                    w.getBlockAt(bx + dx, by + dy, bz + dz).setType(m, false);
                }
            }
        }
    }

    private void arenaBlocks(Location c, boolean build) {
        World w = c.getWorld();
        int r = ARENA_RADIUS;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int d = dx * dx + dz * dz;
                if (d > r * r) continue;
                Material m = Material.AIR;
                if (build) m = d <= 4 ? Material.GOLD_BLOCK
                        : d >= (r - 1) * (r - 1) ? Material.CHISELED_STONE_BRICKS
                        : Material.STONE_BRICKS;
                w.getBlockAt(c.getBlockX() + dx, c.getBlockY(), c.getBlockZ() + dz).setType(m, false);
            }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        boolean adm = s.hasPermission("tof.admin");
        List<String> opts = new ArrayList<>();
        if (a.length == 1) {
            opts.addAll(List.of("join", "leave"));
            if (adm) opts.addAll(List.of("lobby", "arena", "enable", "disable", "status", "stop"));
        } else if (a.length == 2 && adm) {
            if (a[0].equalsIgnoreCase("lobby")) opts.addAll(List.of("summon", "set", "remove"));
            if (a[0].equalsIgnoreCase("arena")) opts.addAll(List.of("summon", "setspawn", "remove"));
        }
        String prefix = a[a.length - 1].toLowerCase();
        opts.removeIf(o -> !o.startsWith(prefix));
        return opts;
    }

    private void join(Player p) {
        if (players.contains(p.getUniqueId())) { p.sendMessage(PREFIX + "Kamu sudah join."); return; }
        if (!enabled()) { p.sendMessage(PREFIX + "Minigame belum diaktifkan."); return; }
        if (!ready()) { p.sendMessage(PREFIX + "Arena belum siap (world belum dimuat?). Hubungi admin."); return; }
        if (state == State.RUNNING) { p.sendMessage(PREFIX + "Game sedang berjalan."); return; }
        if (players.size() >= MAX) { p.sendMessage(PREFIX + "Arena penuh."); return; }

        ItemStack[] copy = p.getInventory().getContents().clone();
        for (int i = 0; i < copy.length; i++) if (copy[i] != null) copy[i] = copy[i].clone();
        saved.put(p.getUniqueId(), new Saved(copy, p.getLocation(), p.getGameMode()));

        players.add(p.getUniqueId());
        p.getInventory().clear();
        p.setGameMode(GameMode.ADVENTURE);
        p.setHealth(p.getMaxHealth());
        p.setFoodLevel(20);
        p.teleport(loadLoc("lobby"));
        tell("§a" + p.getName() + " bergabung (" + players.size() + "/" + MAX + ")");

        if (state == State.IDLE && players.size() >= getConfig().getInt("min-players", 2)) startCountdown();
    }

    private void leave(Player p) {
        if (!players.contains(p.getUniqueId())) { p.sendMessage(PREFIX + "Kamu tidak sedang di game."); return; }
        if (alive.contains(p.getUniqueId())) {
            eliminate(p, "keluar dari game");
        } else {
            players.remove(p.getUniqueId());
            restore(p);
            tell("§e" + p.getName() + " keluar.");
        }
    }

    private void startCountdown() {
        state = State.COUNTDOWN;
        int[] t = {getConfig().getInt("countdown", 20)};
        int min = getConfig().getInt("min-players", 2);
        countdownTask = new BukkitRunnable() {
            @Override public void run() {
                if (players.size() < min) {
                    cancel();
                    state = State.IDLE;
                    tell("§cPemain kurang, countdown dibatalkan.");
                    return;
                }
                if (t[0] <= 0) { cancel(); startGame(); return; }
                if (t[0] <= 5 || t[0] % 10 == 0) tell("Mulai dalam §e" + t[0] + "§f detik...");
                t[0]--;
            }
        }.runTaskTimer(this, 0L, 20L);
    }

    private void startGame() {
        state = State.RUNNING;
        alive.addAll(players);

        double minY = Double.MAX_VALUE;
        for (int i = 1; i <= MAX; i++) {
            Location sp = loadLoc("spawns." + i);
            if (sp != null) minY = Math.min(minY, sp.getY());
        }
        voidY = minY - getConfig().getInt("void-offset", 15);

        int i = 1;
        for (UUID id : players) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            p.teleport(loadLoc("spawns." + i++));
            p.setGameMode(GameMode.SURVIVAL);
            p.setHealth(p.getMaxHealth());
            p.setFoodLevel(20);
            p.sendTitle("§6GO!", "§fBertahan sampai akhir!", 5, 30, 10);
        }

        itemTask = new BukkitRunnable() {
            @Override public void run() { giveItems(); }
        }.runTaskTimer(this, 40L, 40L);
    }

    private void giveItems() {
        for (UUID id : alive) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            ItemStack item = pool.get(rnd.nextInt(pool.size())).clone();
            Map<Integer, ItemStack> left = p.getInventory().addItem(item);
            for (ItemStack extra : left.values()) p.getWorld().dropItem(p.getLocation(), extra);
            p.playSound(p.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.6f, 1.2f);
        }
    }

    private void eliminate(Player p, String reason) {
        if (!alive.remove(p.getUniqueId())) return;
        players.remove(p.getUniqueId());
        tell("§c" + p.getName() + " tereliminasi (" + reason + "). Sisa: §e" + alive.size());
        restore(p);
        checkWin();
    }

    private void checkWin() {
        if (state != State.RUNNING || alive.size() > 1) return;
        endGame(alive.isEmpty() ? null : alive.iterator().next());
    }

    private void endGame(UUID winner) {
        if (countdownTask != null) countdownTask.cancel();
        if (itemTask != null) itemTask.cancel();
        countdownTask = itemTask = null;
        state = State.IDLE;

        Player w = winner == null ? null : Bukkit.getPlayer(winner);
        if (w != null) {
            Bukkit.broadcastMessage(PREFIX + "§e" + w.getName() + " §fmemenangkan Tower of Fortune!");
            for (String cmd : getConfig().getStringList("reward-commands"))
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd.replace("%player%", w.getName()));
        }

        for (UUID id : new ArrayList<>(players)) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) restore(p);
        }
        players.clear();
        alive.clear();

        for (Location loc : placed) loc.getBlock().setType(Material.AIR);
        placed.clear();
    }

    private void restore(Player p) {
        Saved s = saved.remove(p.getUniqueId());
        p.getInventory().clear();
        p.setFireTicks(0);
        p.setFallDistance(0);
        p.setHealth(p.getMaxHealth());
        p.setFoodLevel(20);
        p.getActivePotionEffects().forEach(e -> p.removePotionEffect(e.getType()));
        if (s != null) {
            p.getInventory().setContents(s.inv());
            p.setGameMode(s.mode());
            p.teleport(s.loc());
        }
    }

    private void tell(String msg) {
        for (UUID id : players) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.sendMessage(PREFIX + msg);
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        if (state != State.RUNNING || e.getTo() == null) return;
        Player p = e.getPlayer();
        if (alive.contains(p.getUniqueId()) && e.getTo().getY() < voidY)
            Bukkit.getScheduler().runTask(this, () -> eliminate(p, "jatuh ke void"));
    }

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || !players.contains(p.getUniqueId())) return;
        if (state != State.RUNNING) { e.setCancelled(true); return; }
        if (p.getHealth() - e.getFinalDamage() <= 0) {
            e.setCancelled(true);
            Bukkit.getScheduler().runTask(this, () -> eliminate(p, "kalah bertarung"));
        }
    }

    @EventHandler
    public void onFood(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p && players.contains(p.getUniqueId())) e.setCancelled(true);
    }

  
