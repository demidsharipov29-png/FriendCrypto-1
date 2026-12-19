package ru.friendcrypto;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

public final class FriendCrypto extends JavaPlugin implements TabExecutor, Listener {

    private static final double MIN_PRICE = 2.0;
    private static final double MAX_PRICE = 40.0;
    private static final long PERIOD_TICKS = 6000L; // 5 минут

    private static final class Account {
        long coins;
        long fc;
    }

    private final Map<UUID, Account> accounts = new HashMap<>();
    private double price;
    private UUID ownerId;
    private NamespacedKey coinKey;

    // статистика
    private long ownerEarned;
    private long totalVolume;
    private long tradeCount;

    // настройки
    private int feePercent;
    private int ownerSharePercent;
    private int maxStep;
    private int maxFcPerPlayer;
    private double eventChance;
    private double liquidity;

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void onEnable() {
        coinKey = new NamespacedKey(this, "coin");
        loadData();

        var cmd = getCommand("fc");
        if (cmd == null) {
            getLogger().severe("Команда fc не найдена в plugin.yml!");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        cmd.setExecutor(this);
        cmd.setTabCompleter(this);
        getServer().getPluginManager().registerEvents(this, this);

        for (Player p : Bukkit.getOnlinePlayers()) {
            checkOwner(p);
        }

        getServer().getScheduler().runTaskTimer(this, this::tickMarket, PERIOD_TICKS, PERIOD_TICKS);
        saveData(); // записать дефолты в config.yml
        getLogger().info(String.format("FriendCrypto включён. Курс: %.2f", price));
    }

    @Override
    public void onDisable() {
        saveData();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        checkOwner(e.getPlayer());
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent e) {
        if (isCoin(e.getItemInHand())) {
            e.setCancelled(true); // нельзя посадить монетку-подсолнух
        }
    }

    private void checkOwner(Player p) {
        String ownerName = getConfig().getString("owner.name", "WhyN0ot");
        if (p.getName().equalsIgnoreCase(ownerName) && !p.getUniqueId().equals(ownerId)) {
            ownerId = p.getUniqueId();
            saveData();
        }
    }

    // ---------------------------------------------------------------- data (config.yml)

    private void loadData() {
        reloadConfig(); // сначала читаем файл, потом добавляем значения по умолчанию
        getConfig().addDefault("owner.name", "WhyN0ot");
        getConfig().addDefault("settings.fee-percent", 5);
        getConfig().addDefault("settings.owner-share-percent", 60);
        getConfig().addDefault("settings.max-step", 4);
        getConfig().addDefault("settings.max-fc-per-player", 500);
        getConfig().addDefault("settings.event-chance", 0.08);
        getConfig().addDefault("settings.liquidity", 50.0);
        getConfig().options().copyDefaults(true);
        saveConfig(); // записываем недостающие настройки в config.yml

        feePercent = clamp(getConfig().getInt("settings.fee-percent"), 0, 50);
        ownerSharePercent = clamp(getConfig().getInt("settings.owner-share-percent"), 0, 100);
        maxStep = Math.max(1, getConfig().getInt("settings.max-step"));
        maxFcPerPlayer = Math.max(1, getConfig().getInt("settings.max-fc-per-player"));
        eventChance = Math.max(0.0, Math.min(1.0, getConfig().getDouble("settings.event-chance")));
        liquidity = Math.max(1.0, getConfig().getDouble("settings.liquidity"));

        price = getConfig().getDouble("price", 0.0);
        if (price < MIN_PRICE || price > MAX_PRICE) {
            price = ThreadLocalRandom.current().nextInt(2, 41);
        }

        ownerEarned = getConfig().getLong("stats.owner-earned", 0L);
        totalVolume = getConfig().getLong("stats.volume", 0L);
        tradeCount = getConfig().getLong("stats.trades", 0L);

        String ou = getConfig().getString("owner.uuid");
        ownerId = null;
        if (ou != null) {
            try {
                ownerId = UUID.fromString(ou);
            } catch (IllegalArgumentException ignored) {
            }
        }

        accounts.clear();
        ConfigurationSection players = getConfig().getConfigurationSection("players");
        if (players != null) {
            for (String key : players.getKeys(false)) {
                try {
                    UUID id = UUID.fromString(key);
                    Account acc = new Account();
                    acc.coins = players.getLong(key + ".coins", 0L);
                    acc.fc = players.getLong(key + ".fc", 0L);
                    accounts.put(id, acc);
                } catch (IllegalArgumentException ignored) {
                    getLogger().warning("Пропущен некорректный UUID в config.yml: " + key);
                }
            }
        }
    }

    private void saveData() {
        getConfig().set("price", price);
        getConfig().set("owner.uuid", ownerId == null ? null : ownerId.toString());
        getConfig().set("stats.owner-earned", ownerEarned);
        getConfig().set("stats.volume", totalVolume);
        getConfig().set("stats.trades", tradeCount);
        getConfig().set("players", null);
        for (Map.Entry<UUID, Account> e : accounts.entrySet()) {
            String path = "players." + e.getKey();
            getConfig().set(path + ".coins", e.getValue().coins);
            getConfig().set(path + ".fc", e.getValue().fc);
        }
        saveConfig();
    }

    private Account account(UUID id) {
        return accounts.computeIfAbsent(id, k -> new Account());
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static double clampPrice(double v) {
        return Math.max(MIN_PRICE, Math.min(MAX_PRICE, v));
    }

    // ---------------------------------------------------------------- рынок раз в 5 минут

    private void tickMarket() {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        double old = price;
        boolean event = rnd.nextDouble() < eventChance;

        int delta;
        if (event) {
            delta = (rnd.nextBoolean() ? 1 : -1) * rnd.nextInt(10, 16);
        } else {
            do {
                delta = rnd.nextInt(-maxStep, maxStep + 1);
            } while (delta == 0);
        }

        double next = clampPrice(old + delta);
        if (Math.abs(next - old) < 0.5) { // упёрлись в границу, разворачиваем
            next = clampPrice(old >= MAX_PRICE - 0.5 ? old - 1 : old + 1);
        }
        price = next;
        saveData();

        boolean up = next > old;
        NamedTextColor color = up ? NamedTextColor.GREEN : NamedTextColor.RED;
        Component arrow = Component.text(up ? "▲" : "▼", color, TextDecoration.BOLD);
        String title = event
                ? (up ? " ПАМП! Курс взлетел! " : " КРАШ! Курс рухнул! ")
                : (up ? " Курс вырос! " : " Курс упал! ");

        Bukkit.getServer().sendMessage(Component.empty()
                .append(Component.text("[FriendCoin] ", NamedTextColor.GOLD, TextDecoration.BOLD))
                .append(arrow)
                .append(Component.text(title, color))
                .append(Component.text(String.format("%.1f → ", old), NamedTextColor.GRAY))
                .append(Component.text(String.format("%.1f", next), color, TextDecoration.BOLD))
                .append(Component.text(" монеток за 1 FC", NamedTextColor.YELLOW)));
    }

    // ---------------------------------------------------------------- команды

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            return showInfo(sender);
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "buy" -> trade(sender, args, true);
            case "sell" -> trade(sender, args, false);
            case "top" -> showTop(sender);
            case "withdraw" -> withdraw(sender, args);
            case "deposit" -> deposit(sender, args);
            case "stats" -> showStats(sender);
            case "admin" -> admin(sender, args);
            default -> send(sender, "Использование: /fc, /fc buy|sell <кол-во>, /fc withdraw <кол-во>, /fc deposit [кол-во], /fc top",
                    NamedTextColor.RED);
        }
        return true;
    }

    private boolean showInfo(CommandSender sender) {
        if (!(sender instanceof Player p)) {
            send(sender, String.format("Текущий курс: %.2f монеток за 1 FC.", price), NamedTextColor.YELLOW);
            return true;
        }
        if (!p.hasPermission("friendcrypto.use")) {
            send(p, "У вас нет прав.", NamedTextColor.RED);
            return true;
        }
        Account acc = account(p.getUniqueId());
        p.sendMessage(Component.text("━━━━━ FriendCoin (FC) ━━━━━", NamedTextColor.GOLD, TextDecoration.BOLD));
        p.sendMessage(line("Курс: ", String.format("%.2f монеток за 1 FC", price)));
        p.sendMessage(line("Баланс монет: ", String.format("%,d", acc.coins)));
        p.sendMessage(line("Баланс FC: ", String.format("%,d", acc.fc)));
        p.sendMessage(line("Комиссия: ", feePercent + "% на покупку и продажу"));
        p.sendMessage(Component.text("Курс зависит от спроса: покупки поднимают цену, продажи опускают.",
                NamedTextColor.GRAY));
        p.sendMessage(Component.text("/fc buy|sell <кол-во> · /fc top", NamedTextColor.GRAY));
        p.sendMessage(Component.text("/fc withdraw <кол-во> — снять монетки предметами, /fc deposit — положить обратно", NamedTextColor.GRAY));
        return true;
    }

    private long worth(Account a) {
        return a.coins + Math.round(a.fc * price);
    }

    private void showTop(CommandSender sender) {
        if (!sender.hasPermission("friendcrypto.use")) {
            send(sender, "У вас нет прав.", NamedTextColor.RED);
            return;
        }
        List<Map.Entry<UUID, Account>> list = new ArrayList<>(accounts.entrySet());
        list.sort((a, b) -> Long.compare(worth(b.getValue()), worth(a.getValue())));

        sender.sendMessage(Component.text("━━━━━ Топ богачей FriendCoin ━━━━━", NamedTextColor.GOLD,
                TextDecoration.BOLD));
        int place = 0;
        for (Map.Entry<UUID, Account> e : list) {
            long w = worth(e.getValue());
            if (w <= 0) continue;
            place++;
            if (place > 10) break;
            OfflinePlayer op = Bukkit.getOfflinePlayer(e.getKey());
            String name = op.getName() != null ? op.getName() : e.getKey().toString().substring(0, 8);
            sender.sendMessage(Component.text(place + ". ", NamedTextColor.GRAY)
                    .append(Component.text(name, NamedTextColor.YELLOW, TextDecoration.BOLD))
                    .append(Component.text(String.format(" — %,d монеток (", w), NamedTextColor.GRAY))
                    .append(Component.text(String.format("%,d FC", e.getValue().fc), NamedTextColor.GOLD))
                    .append(Component.text(")", NamedTextColor.GRAY)));
        }
        if (place == 0) {
            sender.sendMessage(Component.text("Пока никого нет.", NamedTextColor.GRAY));
        }
    }

    private void showStats(CommandSender sender) {
        boolean allowed = sender.hasPermission("friendcrypto.admin")
                || (sender instanceof Player p && p.getUniqueId().equals(ownerId));
        if (!allowed) {
            send(sender, "У вас нет прав.", NamedTextColor.RED);
            return;
        }
        long totalFc = 0;
        for (Account a : accounts.values()) totalFc += a.fc;

        sender.sendMessage(Component.text("━━━━━ Статистика FriendCoin ━━━━━", NamedTextColor.GOLD,
                TextDecoration.BOLD));
        sender.sendMessage(line("Собрано комиссий владельцем: ", String.format("%,d монеток", ownerEarned)));
        sender.sendMessage(line("Оборот: ", String.format("%,d монеток", totalVolume)));
        sender.sendMessage(line("Сделок: ", String.format("%,d", tradeCount)));
        sender.sendMessage(line("FC на руках у игроков: ", String.format("%,d", totalFc)));
        sender.sendMessage(line("Аккаунтов: ", String.valueOf(accounts.size())));
        sender.sendMessage(line("Курс: ", String.format("%.2f", price)));
    }

    private long feeOf(long gross) {
        return (gross * feePercent + 99) / 100; // округление вверх
    }

    private void payFee(long fee) {
        if (ownerId == null || fee <= 0) return;
        long cut = fee * ownerSharePercent / 100;
        if (cut > 0) {
            account(ownerId).coins += cut;
            ownerEarned += cut;
        }
    }

    private void trade(CommandSender sender, String[] args, boolean buy) {
        if (!(sender instanceof Player p)) {
            send(sender, "Эта команда только для игроков.", NamedTextColor.RED);
            return;
        }
        if (!p.hasPermission("friendcrypto.use")) {
            send(p, "У вас нет прав.", NamedTextColor.RED);
            return;
        }
        if (args.length < 2) {
            send(p, "Использование: /fc " + (buy ? "buy" : "sell") + " <кол-во>", NamedTextColor.RED);
            return;
        }
        Long parsed = parsePositive(args[1]);
        if (parsed == null || parsed > 1_000_000L) {
            send(p, "Количество должно быть целым числом от 1 до 1 000 000.", NamedTextColor.RED);
            return;
        }
        long amount = parsed;
        Account acc = account(p.getUniqueId());

        double p0 = price;

        if (buy) {
            if (amount > maxFcPerPlayer - acc.fc) {
                send(p, "Лимит: не более " + maxFcPerPlayer + " FC на игрока (у вас " + acc.fc + ").",
                        NamedTextColor.RED);
                return;
            }
            double p1 = clampPrice(p0 + amount / liquidity);
            long gross = (long) Math.ceil((p0 + p1) / 2.0 * amount);
            long fee = feeOf(gross);
            long total = gross + fee;
            if (acc.coins < total) {
                send(p, "Не хватает монеток: нужно " + String.format("%,d", total)
                        + " (с комиссией " + feePercent + "%), у вас " + String.format("%,d", acc.coins) + ".",
                        NamedTextColor.RED);
                return;
            }
            acc.coins -= total;
            acc.fc += amount;
            price = p1;
            totalVolume += gross;
            tradeCount++;
            payFee(fee);
            send(p, String.format("Куплено %,d FC за %,d монеток (комиссия %,d). Новый курс: %.2f",
                    amount, total, fee, price), NamedTextColor.GREEN);
        } else {
            if (acc.fc < amount) {
                send(p, "Не хватает FC: у вас " + String.format("%,d", acc.fc) + ".", NamedTextColor.RED);
                return;
            }
            double p1 = clampPrice(p0 - amount / liquidity);
            long gross = (long) Math.floor((p0 + p1) / 2.0 * amount);
            long fee = feeOf(gross);
            long net = gross - fee;
            acc.fc -= amount;
            acc.coins += net;
            price = p1;
            totalVolume += gross;
            tradeCount++;
            payFee(fee);
            send(p, String.format("Продано %,d FC, получено %,d монеток (комиссия %,d). Новый курс: %.2f",
                    amount, net, fee, price), NamedTextColor.GREEN);
        }
        saveData();
    }

    private void admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("friendcrypto.admin")) {
            send(sender, "У вас нет прав.", NamedTextColor.RED);
            return;
        }
        if (args.length >= 3 && args[1].equalsIgnoreCase("setowner")) {
            OfflinePlayer t = findPlayer(args[2]);
            if (t == null) {
                send(sender, "Игрок \"" + args[2] + "\" не найден.", NamedTextColor.RED);
                return;
            }
            ownerId = t.getUniqueId();
            saveData();
            send(sender, "Владелец комиссий: " + (t.getName() != null ? t.getName() : args[2]) + ".",
                    NamedTextColor.GREEN);
            return;
        }
        if (args.length < 4 || !args[1].equalsIgnoreCase("addcoins")) {
            send(sender, "Использование: /fc admin addcoins <игрок> <сумма> | /fc admin setowner <игрок>",
                    NamedTextColor.RED);
            return;
        }
        Long amount = parsePositive(args[3]);
        if (amount == null) {
            send(sender, "Сумма должна быть целым положительным числом.", NamedTextColor.RED);
            return;
        }
        OfflinePlayer target = findPlayer(args[2]);
        if (target == null) {
            send(sender, "Игрок \"" + args[2] + "\" не найден.", NamedTextColor.RED);
            return;
        }
        Account acc = account(target.getUniqueId());
        try {
            acc.coins = Math.addExact(acc.coins, amount);
        } catch (ArithmeticException ex) {
            send(sender, "Слишком большая сумма.", NamedTextColor.RED);
            return;
        }
        saveData();

        String name = target.getName() != null ? target.getName() : args[2];
        send(sender, "Выдано " + String.format("%,d", amount) + " монеток игроку " + name + ".",
                NamedTextColor.GREEN);
        if (target instanceof Player online) {
            send(online, "Вам выдали " + String.format("%,d", amount) + " монеток.", NamedTextColor.GREEN);
        }
    }

    // ---------------------------------------------------------------- монетки-предметы

    private ItemStack createCoin(int amount) {
        ItemStack item = new ItemStack(Material.SUNFLOWER, amount);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("Монетка", NamedTextColor.GOLD, TextDecoration.BOLD)
                .decoration(TextDecoration.ITALIC, false));
        meta.addEnchant(Enchantment.FORTUNE, 3, true);
        meta.getPersistentDataContainer().set(coinKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    // настоящая монетка определяется скрытой меткой, а не названием (переименованием на наковальне не подделать)
    private boolean isCoin(ItemStack item) {
        if (item == null || item.getType() != Material.SUNFLOWER || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(coinKey, PersistentDataType.BYTE);
    }

    private long countCoins(Player p) {
        long total = 0;
        for (ItemStack it : p.getInventory().getStorageContents()) {
            if (isCoin(it)) total += it.getAmount();
        }
        return total;
    }

    private long freeSpace(Player p) {
        long space = 0;
        for (ItemStack it : p.getInventory().getStorageContents()) {
            if (it == null) space += 64;
            else if (isCoin(it)) space += 64 - it.getAmount();
        }
        return space;
    }

    private void withdraw(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) {
            send(sender, "Эта команда только для игроков.", NamedTextColor.RED);
            return;
        }
        if (!p.hasPermission("friendcrypto.use")) {
            send(p, "У вас нет прав.", NamedTextColor.RED);
            return;
        }
        if (args.length < 2) {
            send(p, "Использование: /fc withdraw <кол-во>", NamedTextColor.RED);
            return;
        }
        Long parsed = parsePositive(args[1]);
        if (parsed == null || parsed > 2304) {
            send(p, "Количество должно быть целым числом от 1 до 2304.", NamedTextColor.RED);
            return;
        }
        int amount = (int) (long) parsed;
        Account acc = account(p.getUniqueId());
        if (acc.coins < amount) {
            send(p, "Не хватает монеток: у вас " + String.format("%,d", acc.coins) + ".", NamedTextColor.RED);
            return;
        }
        if (freeSpace(p) < amount) {
            send(p, "Недостаточно места в инвентаре.", NamedTextColor.RED);
            return;
        }
        acc.coins -= amount;
        int left = amount;
        while (left > 0) {
            int n = Math.min(64, left);
            p.getInventory().addItem(createCoin(n));
            left -= n;
        }
        saveData();
        send(p, "Вы сняли " + String.format("%,d", amount) + " монеток предметами.", NamedTextColor.GREEN);
    }

    private void deposit(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) {
            send(sender, "Эта команда только для игроков.", NamedTextColor.RED);
            return;
        }
        if (!p.hasPermission("friendcrypto.use")) {
            send(p, "У вас нет прав.", NamedTextColor.RED);
            return;
        }
        long have = countCoins(p);
        long want = have;
        if (args.length >= 2 && !args[1].equalsIgnoreCase("all")) {
            Long parsed = parsePositive(args[1]);
            if (parsed == null) {
                send(p, "Использование: /fc deposit [кол-во | all]", NamedTextColor.RED);
                return;
            }
            want = parsed;
        }
        if (have == 0 || want > have) {
            send(p, "В инвентаре монеток: " + String.format("%,d", have) + ".", NamedTextColor.RED);
            return;
        }

        ItemStack[] contents = p.getInventory().getStorageContents();
        long left = want;
        for (int i = 0; i < contents.length && left > 0; i++) {
            ItemStack it = contents[i];
            if (!isCoin(it)) continue;
            int take = (int) Math.min(it.getAmount(), left);
            left -= take;
            if (take >= it.getAmount()) contents[i] = null;
            else it.setAmount(it.getAmount() - take);
        }
        p.getInventory().setStorageContents(contents);

        Account acc = account(p.getUniqueId());
        acc.coins += want;
        saveData();
        send(p, "Зачислено " + String.format("%,d", want) + " монеток на баланс.", NamedTextColor.GREEN);
    }

    private OfflinePlayer findPlayer(String name) {
        OfflinePlayer t = Bukkit.getPlayerExact(name);
        return t != null ? t : Bukkit.getOfflinePlayerIfCached(name);
    }

    // ---------------------------------------------------------------- tab

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        boolean isAdmin = sender.hasPermission("friendcrypto.admin");
        if (args.length == 1) {
            addIfMatches(out, args[0], "buy", "sell", "top", "withdraw", "deposit");
            if (isAdmin) addIfMatches(out, args[0], "stats", "admin");
        } else if (args.length == 2 && args[0].equalsIgnoreCase("deposit")) {
            addIfMatches(out, args[1], "all");
        } else if (args.length == 2 && args[0].equalsIgnoreCase("admin") && isAdmin) {
            addIfMatches(out, args[1], "addcoins", "setowner");
        } else if (args.length == 3 && args[0].equalsIgnoreCase("admin") && isAdmin) {
            for (Player p : Bukkit.getOnlinePlayers()) addIfMatches(out, args[2], p.getName());
        }
        return out;
    }

    private static void addIfMatches(List<String> out, String typed, String... options) {
        String t = typed.toLowerCase(Locale.ROOT);
        for (String o : options) {
            if (o.toLowerCase(Locale.ROOT).startsWith(t)) out.add(o);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static Long parsePositive(String s) {
        try {
            long v = Long.parseLong(s);
            return v > 0 ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void send(CommandSender to, String text, NamedTextColor color) {
        to.sendMessage(Component.text("[FC] ", NamedTextColor.GOLD).append(Component.text(text, color)));
    }

    private static Component line(String label, String value) {
        return Component.text(label, NamedTextColor.GRAY)
                .append(Component.text(value, NamedTextColor.YELLOW, TextDecoration.BOLD));
    }
}
