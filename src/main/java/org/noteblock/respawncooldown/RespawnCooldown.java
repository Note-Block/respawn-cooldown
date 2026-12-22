package org.noteblock.respawncooldown;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.io.File;
import java.io.IOException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * RespawnCooldown - 死亡惩罚与重生保护插件
 *
 * 本插件由原 DeathCooldown 与 SpawnProtect 合并而来：
 * - 死亡后按等级进入冷却，冷却期间禁止重连；
 * - 追踪死亡掉落物的自然消失/被捡状态；
 * - 进服后给予限时重生保护（免伤、免击退/水流，主动移动解除）。
 *
 * 死亡等级、冷却、衰减、提示文本、物品追踪和重生保护的所有开关/数值
 * 均从 config.yml 读取，配置文件使用中文注释。
 */
public class RespawnCooldown extends JavaPlugin implements Listener, TabCompleter {

    private static final String DATE_PATTERN = "yyyy:MM:dd-HH-mm-ss";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final SimpleDateFormat dateFormat = new SimpleDateFormat(DATE_PATTERN, Locale.ROOT);
    private final SimpleDateFormat displayFormat = new SimpleDateFormat("yyyy年MM月dd日 - HH:mm:ss", Locale.ROOT);

    private FileConfiguration config;
    private File recordsFile;
    private YamlConfiguration records;

    // ---- 冷却/分级 ----
    private boolean enabled;
    private boolean kickOnDeath;
    private boolean useUuid;
    private int maxLevel;
    private long[] levelCooldowns;   // 等级 1..maxLevel 的冷却(ms)
    private long[] levelDecays;      // 等级 1..maxLevel 衰减到下一级所需(ms)
    private String deathMessage;
    private String kickMessage;
    private String broadcastMode;
    private String broadcastMessage;
    private String broadcastAppend;
    private String expireBroadcast;
    private String bypassPermission;
    private String recordDateFormat;
    private boolean welcomeEnabled;
    private int welcomeDelayTicks;
    private List<String> welcomeMessage;
    private boolean cooldownListEnabled;
    private String cooldownListFormat;
    private String cooldownListEmpty;

    // ---- 物品追踪 ----
    private boolean itemEnabled;
    private long itemDespawnMillis;
    private int itemPickupRadius;
    private String itemExpiredBroadcast;
    private String itemKickRemaining;
    private String itemKickExpired;
    private String itemKickPicked;
    private String itemListAlive;
    private String itemListGone;
    private String itemJoinRemaining;
    private String itemJoinPicked;
    private String itemJoinGone;
    private int itemScanSeconds;
    private boolean itemLoadChunk;
    private boolean itemNotifyOnJoin;
    private final Map<String, Integer> chunkRefCounts = new HashMap<>();
    private final Map<String, String> recordChunk = new HashMap<>();

    // ---- 新增：冷却/提示的附加控制 ----
    private int expireCheckSeconds;
    private boolean denyLoginDuringCooldown;
    private int autoRespawnDelayTicks;
    private int kickDelayTicks;
    private String broadcastFallback;
    private String broadcastItemSuffix;

    // ---- 合并自 SpawnProtect 的重生保护 ----
    private boolean spawnProtectionEnabled;
    private int spawnProtectionDurationSeconds;
    private boolean spawnProtectionOnlyNewPlayers;
    private boolean spawnProtectionInvulnerable;
    private boolean spawnProtectionCancelDamage;
    private boolean spawnProtectionLockVelocity;
    private boolean spawnProtectionClearVelocityOnJoin;
    private boolean spawnProtectionResetFallDistance;
    private boolean spawnProtectionCancelMovement;
    private boolean spawnProtectionReleaseOnInput;
    private long spawnProtectionReleaseMillis;
    private int spawnProtectionUpdateIntervalTicks;
    private String spawnProtectionBypassPermission;
    private String spawnProtectionActiveMessage;
    private String spawnProtectionReleasedMessage;
    private final Map<java.util.UUID, SpawnEntry> spawnEntries = new HashMap<>();

    private BukkitTask expireTask;
    private BukkitTask itemTask;
    private BukkitTask spawnProtectTask;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        loadConfig();
        loadRecords();
        Bukkit.getPluginManager().registerEvents(this, this);
        restartTasks();
        getLogger().info("RespawnCooldown 已启用 (分级冷却 1-4 级: "
                + Arrays.toString(toMinutes(levelCooldowns)) + " 分钟, 衰减: "
                + Arrays.toString(toMinutes(levelDecays)) + " 分钟, 物品消失 "
                + (itemDespawnMillis / 60_000) + " 分钟, 物品区块加载: "
                + (itemLoadChunk ? "开" : "关") + ", 重生保护: "
                + (spawnProtectionEnabled ? spawnProtectionDurationSeconds + " 秒" : "关")
                + " - enabled");
    }

    @Override
    public void onDisable() {
        cancelTasks();
        clearSpawnProtection();
        releaseAllChunkTickets();
        saveRecords();
        getLogger().info("RespawnCooldown 已关闭" + " - disabled");
    }

    private void cancelTasks() {
        if (expireTask != null) {
            expireTask.cancel();
            expireTask = null;
        }
        if (itemTask != null) {
            itemTask.cancel();
            itemTask = null;
        }
        if (spawnProtectTask != null) {
            spawnProtectTask.cancel();
            spawnProtectTask = null;
        }
    }

    private void restartTasks() {
        cancelTasks();
        expireTask = Bukkit.getScheduler().runTaskTimer(this, this::checkExpired,
                20L * expireCheckSeconds, 20L * expireCheckSeconds);
        itemTask = Bukkit.getScheduler().runTaskTimer(this, this::checkItemPicked,
                20L * itemScanSeconds, 20L * itemScanSeconds);
        if (spawnProtectionEnabled) {
            spawnProtectTask = Bukkit.getScheduler().runTaskTimer(this, this::tickSpawnProtection,
                    1L, Math.max(1, spawnProtectionUpdateIntervalTicks));
        } else {
            clearSpawnProtection();
        }
    }

    private static long[] toMinutes(long[] ms) {
        long[] out = new long[ms.length];
        for (int i = 0; i < ms.length; i++) {
            out[i] = ms[i] / 60_000L;
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 配置 / 记录
    // ------------------------------------------------------------------
    private void loadConfig() {
        reloadConfig();
        config = getConfig();
        enabled = config.getBoolean("enabled", true);
        kickOnDeath = config.getBoolean("kick-on-death", true);
        useUuid = config.getBoolean("use-uuid", true);
        denyLoginDuringCooldown = config.getBoolean("deny-login-during-cooldown", true);
        autoRespawnDelayTicks = Math.max(0, config.getInt("auto-respawn-delay-ticks", 2));
        kickDelayTicks = Math.max(0, config.getInt("kick-delay-ticks", 1));
        expireCheckSeconds = Math.max(5, config.getInt("expire-check-seconds", 30));

        List<Integer> cdList = config.getIntegerList("death-penalty.cooldowns-minutes");
        List<Integer> decayList = config.getIntegerList("death-penalty.decay-minutes");
        if (cdList == null || cdList.isEmpty()) {
            cdList = Arrays.asList(10, 30, 60, 120);
        }
        if (decayList == null || decayList.isEmpty()) {
            decayList = Arrays.asList(30, 60, 120, 240);
        }
        maxLevel = Math.max(1, config.getInt("death-penalty.max-level", 4));
        maxLevel = Math.min(maxLevel, Math.min(cdList.size(), decayList.size()));
        levelCooldowns = new long[maxLevel];
        levelDecays = new long[maxLevel];
        for (int i = 0; i < maxLevel; i++) {
            levelCooldowns[i] = Math.max(1, cdList.get(i)) * 60_000L;
            levelDecays[i] = Math.max(1, decayList.get(i)) * 60_000L;
        }

        deathMessage = config.getString("death-message",
                "&c您已死亡，冷却 %cooldown%h，剩余%remaining%。死亡时间：%deathtime%。位置：%x%,%y%,%z%。将于 %expiretime% 解除冷却。");
        kickMessage = config.getString("kick-message",
                "&c您因死亡被拒绝连接。于 %remaining% 后可重新连接。死亡时间：%deathtime%。位置：%x%,%y%,%z%。您可在 %expiretime% 后重新连接。");
        broadcastMode = config.getString("broadcast-mode", "append");
        broadcastMessage = config.getString("broadcast-message", "");
        broadcastAppend = config.getString("broadcast-append",
                "&7 位置：%x%,%y%,%z%。将在 %expiretime% 可以复活。");
        broadcastFallback = config.getString("broadcast-fallback",
                "&7%player% 死了。位置：%x%,%y%,%z%。将在%expiretime%时可以复活。");
        broadcastItemSuffix = config.getString("broadcast-item-suffix", "&7物品还有%time%消失。");
        expireBroadcast = config.getString("expire-broadcast", "&a%player% 现在可以复活了");
        bypassPermission = config.getString("bypass-permission", "");
        recordDateFormat = config.getString("time-format", DATE_PATTERN);
        dateFormat.applyPattern(recordDateFormat);
        String displayTf = config.getString("display-time-format", "yyyy年MM月dd日 - HH:mm:ss");
        if (displayTf != null && !displayTf.isEmpty()) {
            displayFormat.applyPattern(displayTf);
        }
        welcomeEnabled = config.getBoolean("welcome.enabled", true);
        welcomeDelayTicks = Math.max(0, config.getInt("welcome.delay-ticks", 20));
        welcomeMessage = config.getStringList("welcome.message");
        if (welcomeMessage == null || welcomeMessage.isEmpty()) {
            welcomeMessage = new ArrayList<>();
        }
        cooldownListEnabled = config.getBoolean("welcome.cooldown-list.enabled", true);
        cooldownListFormat = config.getString("welcome.cooldown-list.format",
                "&7%player% 曾在\"%x%,%y%,%z%\"处死亡，冷却时间还剩%remaining%。");
        cooldownListEmpty = config.getString("welcome.cooldown-list.empty", "");

        // 物品
        itemEnabled = config.getBoolean("item.enabled", true);
        itemDespawnMillis = Math.max(1000L, config.getLong("item.despawn-seconds", 1200) * 1000L);
        itemPickupRadius = Math.max(0, config.getInt("item.pickup-radius", 3));
        itemExpiredBroadcast = config.getString("item.expired-broadcast", "&c%player% 的物品已自然消失。");
        itemKickRemaining = config.getString("item.kick-remaining", "&7距离你的物品消失还剩%time%。");
        itemKickExpired = config.getString("item.kick-expired", "&7你的物品已自然消失。");
        itemKickPicked = config.getString("item.kick-picked", "&7你的物品已被捡走。");
        itemListAlive = config.getString("item.list-alive",
                "&7%player% 曾在\"%x%,%y%,%z%\"处死亡，冷却时间还剩%remaining%。物品消失还剩%time%。");
        itemListGone = config.getString("item.list-gone",
                "&7%player% 曾在\"%x%,%y%,%z%\"处死亡，冷却时间还剩%remaining%。物品已经自然消失或被捡走。");
        itemJoinRemaining = config.getString("item.join-remaining",
                "&7你的物品位于\"%x%,%y%,%z%\"，物品消失还剩%time%。");
        itemJoinPicked = config.getString("item.join-picked",
                "&7你的物品位于\"%x%,%y%,%z%\"，物品已被捡走。");
        itemJoinGone = config.getString("item.join-gone",
                "&7你的物品位于\"%x%,%y%,%z%\"，物品已自然消失。");
        itemScanSeconds = Math.max(1, config.getInt("item.scan-seconds", 1));
        itemLoadChunk = config.getBoolean("item.load-chunk", true);
        itemNotifyOnJoin = config.getBoolean("item.notify-on-join", true);

        // 重生保护（合并自原 SpawnProtect）
        spawnProtectionEnabled = config.getBoolean("spawn-protection.enabled", true);
        spawnProtectionDurationSeconds = Math.max(1, config.getInt("spawn-protection.duration-seconds", 30));
        spawnProtectionOnlyNewPlayers = config.getBoolean("spawn-protection.only-new-players", false);
        spawnProtectionInvulnerable = config.getBoolean("spawn-protection.set-invulnerable", true);
        spawnProtectionCancelDamage = config.getBoolean("spawn-protection.cancel-damage", true);
        spawnProtectionLockVelocity = config.getBoolean("spawn-protection.lock-velocity", true);
        spawnProtectionClearVelocityOnJoin = config.getBoolean("spawn-protection.clear-velocity-on-join", true);
        spawnProtectionResetFallDistance = config.getBoolean("spawn-protection.reset-fall-distance", true);
        spawnProtectionCancelMovement = config.getBoolean("spawn-protection.cancel-unauthorized-movement", true);
        spawnProtectionReleaseOnInput = config.getBoolean("spawn-protection.release-on-input", true);
        spawnProtectionReleaseMillis = Math.max(0L, config.getLong("spawn-protection.release-message-seconds", 2L) * 1000L);
        spawnProtectionUpdateIntervalTicks = Math.max(1, config.getInt("spawn-protection.update-interval-ticks", 1));
        spawnProtectionBypassPermission = config.getString("spawn-protection.bypass-permission", "");
        spawnProtectionActiveMessage = config.getString("spawn-protection.active-message", "&6无敌保护: %seconds%");
        spawnProtectionReleasedMessage = config.getString("spawn-protection.released-message", "&7保护解除");
    }

    private void loadRecords() {
        recordsFile = new File(getDataFolder(), "records.yml");
        if (!recordsFile.exists()) {
            try {
                if (recordsFile.getParentFile() != null) {
                    recordsFile.getParentFile().mkdirs();
                }
                recordsFile.createNewFile();
            } catch (IOException e) {
                getLogger().warning("无法创建 records.yml: " + e.getMessage() + " - failed to create file");
            }
        }
        boolean wasEmpty = !recordsFile.exists() || recordsFile.length() == 0;
        records = YamlConfiguration.loadConfiguration(recordsFile);
        if (!records.isConfigurationSection("records")) {
            records.createSection("records");
            wasEmpty = true;
        }
        String desc = "死亡冷却记录。格式: 玩家标识: \"死亡时间|世界|x,y,z|玩家名|物品消失时间|被捡(0/1)|已通知(0/1)|死亡等级|冷却结束|等级衰减时间|冷却已通知(0/1)\"。手动删除对应行或修改时间即可跳过冷却。";
        if (!desc.equals(records.getString("_说明"))) {
            records.set("_说明", desc);
            wasEmpty = true;
        }
        if (wasEmpty) {
            saveRecords();
        }
    }

    private void saveRecords() {
        if (records == null || recordsFile == null) return;
        try {
            records.save(recordsFile);
        } catch (IOException e) {
            getLogger().warning("无法保存 records.yml: " + e.getMessage() + " - failed to save file");
        }
    }

    // ------------------------------------------------------------------
    // 时间/格式化
    // ------------------------------------------------------------------
    private String formatTime(long millis) {
        synchronized (dateFormat) {
            return dateFormat.format(new Date(millis));
        }
    }

    private String formatDisplay(long millis) {
        synchronized (displayFormat) {
            return displayFormat.format(new Date(millis));
        }
    }

    private long parseTime(String text) {
        try {
            synchronized (dateFormat) {
                Date d = dateFormat.parse(text);
                return d == null ? -1 : d.getTime();
            }
        } catch (ParseException e) {
            return -1;
        }
    }

    /** 剩余时间显示: x时x分x秒 */
    private static String fmtRemaining(long millis) {
        long totalSeconds = Math.max(0, millis) / 1000L;
        long hours = totalSeconds / 3600;
        long minutes = (totalSeconds % 3600) / 60;
        long seconds = totalSeconds % 60;
        StringBuilder sb = new StringBuilder();
        if (hours > 0) {
            sb.append(hours).append("时");
        }
        if (hours > 0 || minutes > 0) {
            sb.append(minutes).append("分");
        }
        sb.append(seconds).append("秒");
        return sb.toString();
    }

    private static String fmtItemMinutes(long millis) {
        long m = (Math.max(0, millis) + 59_999L) / 60_000L;
        return m + "分钟";
    }

    private static String fmtItemHms(long millis) {
        long s = Math.max(0, millis) / 1000L;
        return (s / 60) + "分" + (s % 60) + "秒";
    }

    /** 下一次死亡的冷却时长(毫秒): 当前等级 +1, 封顶 maxLevel */
    private long nextCooldownMillis(int currentLevel) {
        int next = Math.max(1, Math.min(currentLevel + 1, maxLevel));
        return levelCooldowns[next - 1];
    }

    /** 冷却时长显示: 60分 -> 1小时, 15分 -> 15分钟 */
    private static String fmtCooldownHuman(long millis) {
        long minutes = Math.round(millis / 60_000.0);
        if (minutes >= 60 && minutes % 60 == 0) {
            return (minutes / 60) + "小时";
        }
        return minutes + "分钟";
    }
    /** 纯数字小时(2 -> "2", 0.166h -> "0.2") */
    private static String fmtHours(long millis) {
        double h = millis / 3600_000.0;
        String s = String.format(Locale.ROOT, "%.1f", h);
        if (s.endsWith(".0")) {
            s = s.substring(0, s.length() - 2);
        }
        if ("-0".equals(s)) {
            s = "0";
        }
        return s;
    }

    private static String trim(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return "0";
        }
        return String.valueOf(Math.round(v));
    }

    // ------------------------------------------------------------------
    // 记录读写
    // ------------------------------------------------------------------
    private String keyOf(Player player) {
        return useUuid ? player.getUniqueId().toString() : player.getName();
    }

    private DeathRecord getRecord(String key) {
        ConfigurationSection section = records.getConfigurationSection("records");
        if (section == null) return null;
        String raw = section.getString(key);
        if (raw == null) return null;
        String[] parts = raw.split("\\|", 13);
        if (parts.length < 3) return null;
        long time = parseTime(parts[0]);
        if (time < 0) return null;
        String world = parts[1];
        String[] xyz = parts[2].split(",");
        double x = 0, y = 0, z = 0;
        try {
            if (xyz.length >= 3) {
                x = Double.parseDouble(xyz[0]);
                y = Double.parseDouble(xyz[1]);
                z = Double.parseDouble(xyz[2]);
            }
        } catch (NumberFormatException ignored) {
        }
        String name = parts.length >= 4 ? parts[3].trim() : "";
        long itemExpire = parts.length >= 5 && !parts[4].trim().isEmpty()
                ? parseTime(parts[4].trim()) : time + itemDespawnMillis;
        if (itemExpire < 0) itemExpire = time + itemDespawnMillis;
        boolean picked = parts.length >= 6 && "1".equals(parts[5].trim());
        boolean notified = parts.length >= 7 && "1".equals(parts[6].trim());

        int level = 1;
        long cooldownEnd = time + levelCooldowns[0];
        long decayAt = cooldownEnd + levelDecays[0];
        boolean announced = false;
        if (parts.length >= 8 && !parts[7].trim().isEmpty()) {
            try {
                level = Integer.parseInt(parts[7].trim());
            } catch (NumberFormatException ignored) {
            }
        }
        level = Math.max(0, Math.min(maxLevel, level));
        if (level == 0) {
            // 无惩罚等级: 记录只是物品信息, 冷却视为已结束
            cooldownEnd = time;
            decayAt = time;
        } else {
            if (parts.length >= 9 && !parts[8].trim().isEmpty()) {
                long t = parseTime(parts[8].trim());
                if (t > 0) cooldownEnd = t;
            }
            if (parts.length >= 10 && !parts[9].trim().isEmpty()) {
                long t = parseTime(parts[9].trim());
                if (t > 0) decayAt = t;
            }
            if (parts.length >= 11) {
                announced = "1".equals(parts[10].trim());
            }
        }
        boolean itemStatusShown = parts.length >= 12 && "1".equals(parts[11].trim());
        return new DeathRecord(time, world, x, y, z, name, itemExpire, picked, notified,
                level, cooldownEnd, decayAt, announced, itemStatusShown);
    }

    private void setRecord(String key, DeathRecord rec) {
        String value = formatTime(rec.time) + "|" + rec.world + "|"
                + trim(rec.x) + "," + trim(rec.y) + "," + trim(rec.z) + "|"
                + (rec.name == null ? "" : rec.name) + "|"
                + formatTime(rec.itemExpire) + "|"
                + (rec.picked ? "1" : "0") + "|"
                + (rec.notified ? "1" : "0") + "|"
                + rec.level + "|"
                + formatTime(rec.cooldownEnd) + "|"
                + formatTime(rec.decayAt) + "|"
                + (rec.cooldownAnnounced ? "1" : "0") + "|"
                + (rec.itemStatusShown ? "1" : "0");
        records.set("records." + key, value);
        saveRecords();
    }

    private void removeRecord(String key) {
        records.set("records." + key, null);
        saveRecords();
    }

    private String resolveName(String key) {
        try {
            java.util.UUID uuid = java.util.UUID.fromString(key);
            String n = Bukkit.getOfflinePlayer(uuid).getName();
            if (n != null && !n.isEmpty()) return n;
        } catch (IllegalArgumentException ignored) {
        }
        return key;
    }

    // ------------------------------------------------------------------
    // 消息构造
    // ------------------------------------------------------------------
    private String buildMessage(String template, Player player, DeathRecord rec, long now) {
        long deathTime = rec == null ? now : rec.time;
        long cooldownEnd = rec == null ? now : rec.cooldownEnd;
        long remaining = Math.max(0, cooldownEnd - now);
        long cooldownDur = Math.max(0, cooldownEnd - deathTime);
        String msg = template
                .replace("%cooldown%", fmtHours(cooldownDur))
                .replace("%cooldown-text%", fmtRemaining(cooldownDur))
                .replace("%level%", rec == null ? "0" : String.valueOf(rec.level))
                .replace("%remaining%", rec == null ? "0秒" : fmtRemaining(remaining))
                .replace("%player%", player.getName())
                .replace("%world%", rec == null ? "" : rec.world)
                .replace("%x%", rec == null ? "?" : trim(rec.x))
                .replace("%y%", rec == null ? "?" : trim(rec.y))
                .replace("%z%", rec == null ? "?" : trim(rec.z))
                .replace("%nextcooldown%", fmtCooldownHuman(nextCooldownMillis(rec == null ? 0 : rec.level)))
                .replace("%deathtime%", formatDisplay(deathTime))
                .replace("%expiretime%", formatDisplay(cooldownEnd));
        return ChatColor.translateAlternateColorCodes('&', msg);
    }

    private String appendItemLine(String msg, DeathRecord rec, long now) {
        if (!itemEnabled || rec == null) {
            return msg;
        }
        String line;
        if (rec.picked) {
            line = itemKickPicked;
        } else if (now >= rec.itemExpire) {
            line = itemKickExpired;
        } else {
            line = itemKickRemaining.replace("%time%", fmtItemHms(rec.itemExpire - now));
        }
        if (line == null || line.trim().isEmpty()) {
            return msg;
        }
        return msg + "\n" + ChatColor.translateAlternateColorCodes('&', line);
    }

    // ------------------------------------------------------------------
    // 物品所在区块保持加载(直到物品消失)
    // ------------------------------------------------------------------
    private static String chunkKeyOf(String world, double x, double z) {
        int cx = ((int) Math.floor(x)) >> 4;
        int cz = ((int) Math.floor(z)) >> 4;
        return world + ":" + cx + ":" + cz;
    }

    private void addChunkTicket(String chunkKey) {
        if (!itemLoadChunk) return;
        String[] p = chunkKey.split(":");
        World w = Bukkit.getWorld(p[0]);
        if (w == null) return;
        int cx = Integer.parseInt(p[1]);
        int cz = Integer.parseInt(p[2]);
        Integer c = chunkRefCounts.get(chunkKey);
        if (c == null) {
            w.addPluginChunkTicket(cx, cz, this);
            chunkRefCounts.put(chunkKey, 1);
        } else {
            chunkRefCounts.put(chunkKey, c + 1);
        }
    }

    private void removeChunkTicket(String chunkKey) {
        Integer c = chunkRefCounts.get(chunkKey);
        if (c == null) return;
        String[] p = chunkKey.split(":");
        World w = Bukkit.getWorld(p[0]);
        int cx = Integer.parseInt(p[1]);
        int cz = Integer.parseInt(p[2]);
        if (c <= 1) {
            chunkRefCounts.remove(chunkKey);
            if (w != null) {
                w.removePluginChunkTicket(cx, cz, this);
            }
        } else {
            chunkRefCounts.put(chunkKey, c - 1);
        }
    }

    /** 物品存在 -> 保持死亡点区块加载; 物品消失/被捡 -> 释放 */
    private void syncRecordTicket(String recordKey, DeathRecord rec, long now) {
        if (!itemLoadChunk) return;
        boolean active = itemEnabled && rec != null && !rec.picked && now < rec.itemExpire;
        String want = active ? chunkKeyOf(rec.world, rec.x, rec.z) : null;
        String cur = recordChunk.get(recordKey);
        if (Objects.equals(cur, want)) {
            return;
        }
        if (cur != null) {
            removeChunkTicket(cur);
            recordChunk.remove(recordKey);
        }
        if (want != null) {
            addChunkTicket(want);
            recordChunk.put(recordKey, want);
        }
    }

    private void releaseAllChunkTickets() {
        for (String key : new ArrayList<>(chunkRefCounts.keySet())) {
            String[] p = key.split(":");
            World w = Bukkit.getWorld(p[0]);
            if (w != null) {
                try {
                    w.removePluginChunkTicket(Integer.parseInt(p[1]), Integer.parseInt(p[2]), this);
                } catch (Exception ignored) {
                }
            }
        }
        chunkRefCounts.clear();
        recordChunk.clear();
    }

    private boolean canBypass(Player player) {
        if (bypassPermission == null || bypassPermission.trim().isEmpty()) {
            return false;
        }
        return player.hasPermission(bypassPermission.trim());
    }

    // ------------------------------------------------------------------
    // 物品追踪
    // ------------------------------------------------------------------
    private void checkItemPickedFor(Player p, long now) {
        ConfigurationSection section = records.getConfigurationSection("records");
        if (section == null) return;
        for (String key : section.getKeys(false)) {
            DeathRecord rec = getRecord(key);
            if (rec == null || rec.picked) continue;
            if (now >= rec.itemExpire) continue;
            if (!p.getWorld().getName().equals(rec.world)) continue;
            Location loc = p.getLocation();
            double dist = Math.abs(loc.getX() - rec.x)
                    + Math.abs(loc.getY() - rec.y)
                    + Math.abs(loc.getZ() - rec.z);
            if (dist <= itemPickupRadius) {
                DeathRecord updated = new DeathRecord(rec.time, rec.world, rec.x, rec.y, rec.z,
                        rec.name, rec.itemExpire, true, rec.notified,
                        rec.level, rec.cooldownEnd, rec.decayAt, rec.cooldownAnnounced, rec.itemStatusShown);
                setRecord(key, updated);
                getLogger().info("玩家 " + p.getName() + " 靠近 " + rec.name + " 的死亡点("
                        + String.format(Locale.ROOT, "%.1f", dist) + "m), 标记物品被捡" + " - near death location, items marked picked");
                break;
            }
        }
    }

    private void checkItemPicked() {
        if (!itemEnabled) return;
        ConfigurationSection section = records.getConfigurationSection("records");
        if (section == null) return;
        long now = System.currentTimeMillis();
        for (Player p : new ArrayList<>(Bukkit.getOnlinePlayers())) {
            checkItemPickedFor(p, now);
        }
    }

    /** 冷却到期广播 + 等级衰减 + 物品消失广播 */
    private void checkExpired() {
        ConfigurationSection section = records.getConfigurationSection("records");
        if (section == null) return;
        long now = System.currentTimeMillis();
        for (String key : new ArrayList<>(section.getKeys(false))) {
            DeathRecord rec = getRecord(key);
            if (rec == null) continue;

            // 1) 冷却结束广播
            if (rec.level > 0 && !rec.cooldownAnnounced && now >= rec.cooldownEnd) {
                String name = rec.name.isEmpty() ? resolveName(key) : rec.name;
                if (expireBroadcast != null && !expireBroadcast.trim().isEmpty()) {
                    String msg = ChatColor.translateAlternateColorCodes('&',
                            expireBroadcast.replace("%player%", name));
                    Bukkit.getOnlinePlayers().forEach(p -> p.sendMessage(msg));
                    Bukkit.getConsoleSender().sendMessage(msg);
                }
                getLogger().info("死亡冷却结束: " + name + " (等级 " + rec.level + ")" + " - cooldown ended");
                rec = new DeathRecord(rec.time, rec.world, rec.x, rec.y, rec.z, rec.name,
                        rec.itemExpire, rec.picked, rec.notified,
                        rec.level, rec.cooldownEnd, rec.decayAt, true, rec.itemStatusShown);
                setRecord(key, rec);
            }

            // 2) 等级衰减（冷却结束后才开始）
            if (rec.level > 0 && now >= rec.cooldownEnd && now >= rec.decayAt) {
                int newLevel = rec.level - 1;
                if (newLevel <= 0) {
                    getLogger().info("死亡等级清零: " + (rec.name.isEmpty() ? resolveName(key) : rec.name) + " - death level reset");
                    syncRecordTicket(key, null, now);
                    removeRecord(key);
                    continue;
                }
                long nextDecay = now + levelDecays[newLevel - 1];
                DeathRecord updated = new DeathRecord(rec.time, rec.world, rec.x, rec.y, rec.z, rec.name,
                        rec.itemExpire, rec.picked, rec.notified,
                        newLevel, rec.cooldownEnd, nextDecay, rec.cooldownAnnounced, rec.itemStatusShown);
                setRecord(key, updated);
                getLogger().info("死亡等级下降: " + (rec.name.isEmpty() ? resolveName(key) : rec.name)
                        + " -> 等级 " + newLevel + " - death level decreased");
                rec = updated;
            }

            // 3) 物品到期广播
            if (itemEnabled && now >= rec.itemExpire && !rec.notified) {
                if (!rec.picked && itemExpiredBroadcast != null && !itemExpiredBroadcast.trim().isEmpty()) {
                    String name = rec.name.isEmpty() ? resolveName(key) : rec.name;
                    String msg = ChatColor.translateAlternateColorCodes('&',
                            itemExpiredBroadcast.replace("%player%", name));
                    Bukkit.getOnlinePlayers().forEach(p -> p.sendMessage(msg));
                    Bukkit.getConsoleSender().sendMessage(msg);
                }
                DeathRecord updated = new DeathRecord(rec.time, rec.world, rec.x, rec.y, rec.z,
                        rec.name, rec.itemExpire, rec.picked, true,
                        rec.level, rec.cooldownEnd, rec.decayAt, rec.cooldownAnnounced, rec.itemStatusShown);
                setRecord(key, updated);
                rec = updated;
            }

            // 物品还在 -> 保持区块加载; 消失/被捡 -> 释放
            syncRecordTicket(key, rec, now);
        }
    }

    // ------------------------------------------------------------------
    // 事件
    // ------------------------------------------------------------------
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (!enabled) return;
        Player player = event.getEntity();
        if (canBypass(player)) {
            getLogger().info("玩家 " + player.getName() + " 有绕过权限, 不记录死亡冷却" + " - bypass permission, death not recorded");
            return;
        }
        Location loc = player.getLocation();
        long now = System.currentTimeMillis();
        DeathRecord old = getRecord(keyOf(player));
        int oldLevel = old == null ? 0 : old.level;
        int newLevel = Math.min(oldLevel + 1, maxLevel);
        long cooldownEnd = now + levelCooldowns[newLevel - 1];
        long decayAt = cooldownEnd + levelDecays[newLevel - 1];
        DeathRecord rec = new DeathRecord(now,
                loc.getWorld() == null ? "unknown" : loc.getWorld().getName(),
                loc.getX(), loc.getY(), loc.getZ(), player.getName(),
                now + itemDespawnMillis, false, false,
                newLevel, cooldownEnd, decayAt, false, false);
        setRecord(keyOf(player), rec);
        syncRecordTicket(keyOf(player), rec, now);
        getLogger().info("记录死亡: " + player.getName() + " @ " + rec.describe()
                + " 等级 " + newLevel + " 冷却至 " + formatDisplay(cooldownEnd)
                + " 等级衰减 " + formatDisplay(decayAt) + " - death recorded");

        // 全服死亡广播
        if ("none".equalsIgnoreCase(broadcastMode)) {
            // 关闭死亡广播
        } else if ("replace".equalsIgnoreCase(broadcastMode)) {
            if (broadcastMessage != null && !broadcastMessage.trim().isEmpty()) {
                try {
                    String msg = buildMessage(broadcastMessage, player, rec, now);
                    event.deathMessage(net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer
                            .legacySection().deserialize(msg));
                } catch (Throwable t) {
                    getLogger().warning("设置死亡广播消息失败: " + t.getMessage() + " - failed to set death broadcast message");
                }
            }
        } else {
            try {
                String suffix = buildMessage(broadcastAppend, player, rec, now);
                if (itemEnabled) {
                    suffix = suffix + ChatColor.translateAlternateColorCodes('&',
                            broadcastItemSuffix.replace("%time%", fmtItemMinutes(rec.itemExpire - now)));
                }
                net.kyori.adventure.text.Component append = net.kyori.adventure.text.serializer.legacy
                        .LegacyComponentSerializer.legacySection().deserialize(suffix);
                net.kyori.adventure.text.Component original = event.deathMessage();
                if (original != null) {
                    event.deathMessage(original.append(append));
                } else {
                    String fb = buildMessage(broadcastFallback, player, rec, now);
                    event.deathMessage(net.kyori.adventure.text.serializer.legacy
                            .LegacyComponentSerializer.legacySection().deserialize(fb));
                }
            } catch (Throwable t) {
                getLogger().warning("追加死亡广播失败: " + t.getMessage() + " - failed to append death broadcast");
            }
        }

        if (kickOnDeath) {
            String msg = appendItemLine(buildMessage(deathMessage, player, rec, now), rec, now);
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (player.isOnline()) {
                    player.kickPlayer(msg);
                }
            }, kickDelayTicks);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        // 死亡时被踢出的玩家, 重新进服时自动重生(不用客户端手动点"重生")
        if (player.isDead()) {
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (player.isOnline() && player.isDead()) {
                    player.spigot().respawn();
                }
                Bukkit.getScheduler().runTask(this, () -> {
                    if (player.isOnline() && !player.isDead()) {
                        applySpawnProtection(player);
                    }
                });
            }, autoRespawnDelayTicks);
        } else {
            applySpawnProtection(player);
        }
        if (!welcomeEnabled) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!player.isOnline()) return;
            for (String line : welcomeMessage) {
                if (line == null || line.isEmpty()) continue;
                String msg = line.replace("%cooldown%", fmtHours(levelCooldowns[0]))
                        .replace("%cooldown-text%", fmtRemaining(levelCooldowns[0]));
                player.sendMessage(ChatColor.translateAlternateColorCodes('&', msg));
            }
            if (cooldownListEnabled) {
                sendCooldownList(player);
            }
            sendSelfItemStatus(player);
        }, welcomeDelayTicks);
    }

    /** 玩家重新进服时, 告诉他自己物品的位置与状态(不显示死亡等级) */
    private void sendSelfItemStatus(Player player) {
        if (!itemEnabled || !itemNotifyOnJoin) return;
        DeathRecord rec = getRecord(keyOf(player));
        if (rec == null) return;
        if (rec.itemStatusShown) return;
        long now = System.currentTimeMillis();
        String line;
        if (rec.picked) {
            line = itemJoinPicked;
        } else if (now >= rec.itemExpire) {
            line = itemJoinGone;
        } else {
            line = itemJoinRemaining.replace("%time%", fmtItemHms(rec.itemExpire - now));
        }
        if (line == null || line.trim().isEmpty()) return;
        line = line.replace("%x%", trim(rec.x))
                .replace("%y%", trim(rec.y))
                .replace("%z%", trim(rec.z))
                .replace("%player%", player.getName());
        player.sendMessage(ChatColor.translateAlternateColorCodes('&', line));
        DeathRecord updated = new DeathRecord(rec.time, rec.world, rec.x, rec.y, rec.z, rec.name,
                rec.itemExpire, rec.picked, rec.notified, rec.level, rec.cooldownEnd, rec.decayAt,
                rec.cooldownAnnounced, true);
        setRecord(keyOf(player), updated);
    }

    /** 列出仍在冷却中的玩家(灰色) */
    private void sendCooldownList(Player viewer) {
        ConfigurationSection section = records.getConfigurationSection("records");
        if (section == null) return;
        long now = System.currentTimeMillis();
        int count = 0;
        for (String key : section.getKeys(false)) {
            DeathRecord rec = getRecord(key);
            if (rec == null) continue;
            long remaining = rec.cooldownEnd - now;
            if (remaining <= 0) continue;
            String name = rec.name == null || rec.name.isEmpty() ? resolveName(key) : rec.name;
            String msg;
            if (itemEnabled && !rec.picked && now < rec.itemExpire) {
                msg = itemListAlive
                        .replace("%player%", name)
                        .replace("%level%", String.valueOf(rec.level))
                        .replace("%x%", trim(rec.x))
                        .replace("%y%", trim(rec.y))
                        .replace("%z%", trim(rec.z))
                        .replace("%remaining%", fmtRemaining(remaining))
                        .replace("%time%", fmtItemMinutes(rec.itemExpire - now));
            } else if (itemEnabled) {
                msg = itemListGone
                        .replace("%player%", name)
                        .replace("%level%", String.valueOf(rec.level))
                        .replace("%x%", trim(rec.x))
                        .replace("%y%", trim(rec.y))
                        .replace("%z%", trim(rec.z))
                        .replace("%remaining%", fmtRemaining(remaining));
            } else {
                msg = cooldownListFormat
                        .replace("%player%", name)
                        .replace("%level%", String.valueOf(rec.level))
                        .replace("%x%", trim(rec.x))
                        .replace("%y%", trim(rec.y))
                        .replace("%z%", trim(rec.z))
                        .replace("%remaining%", fmtRemaining(remaining));
            }
            viewer.sendMessage(ChatColor.translateAlternateColorCodes('&', msg));
            count++;
        }
        if (count == 0 && cooldownListEmpty != null && !cooldownListEmpty.trim().isEmpty()) {
            viewer.sendMessage(ChatColor.translateAlternateColorCodes('&', cooldownListEmpty));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerLogin(PlayerLoginEvent event) {
        if (!enabled || !denyLoginDuringCooldown) return;
        Player player = event.getPlayer();
        if (canBypass(player)) return;
        DeathRecord rec = getRecord(keyOf(player));
        if (rec == null || rec.level <= 0) return;
        long now = System.currentTimeMillis();
        long remaining = rec.cooldownEnd - now;
        if (remaining <= 0) return;
        String msg = appendItemLine(buildMessage(kickMessage, player, rec, now), rec, now);
        event.disallow(PlayerLoginEvent.Result.KICK_OTHER, msg);
        getLogger().info("拒绝 " + player.getName() + " 登录, 等级 " + rec.level
                + " 剩余冷却 " + fmtRemaining(remaining) + " (" + rec.describe() + ")" + " - login denied: death cooldown");
    }

    // ------------------------------------------------------------------
    // 重生保护（合并自 SpawnProtect）
    // ------------------------------------------------------------------
    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        SpawnEntry entry = spawnEntries.remove(event.getPlayer().getUniqueId());
        if (entry != null && entry.invulnerable) {
            event.getPlayer().setInvulnerable(false);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpawnProtectionDamage(EntityDamageEvent event) {
        if (!spawnProtectionEnabled || !spawnProtectionCancelDamage) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        SpawnEntry entry = spawnEntries.get(player.getUniqueId());
        if (entry != null && !entry.released) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSpawnProtectionMove(PlayerMoveEvent event) {
        if (!spawnProtectionEnabled) {
            return;
        }
        Player player = event.getPlayer();
        SpawnEntry entry = spawnEntries.get(player.getUniqueId());
        if (entry == null || entry.released) {
            return;
        }
        if (spawnProtectionReleaseOnInput && movedByInput(player)) {
            releaseSpawnProtection(player, entry);
            return;
        }
        Location from = event.getFrom();
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        if (spawnProtectionCancelMovement
                && (from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ())) {
            event.setCancelled(true);
        }
    }

    private void applySpawnProtection(Player player) {
        if (!spawnProtectionEnabled) {
            return;
        }
        if (spawnProtectionOnlyNewPlayers && player.hasPlayedBefore()) {
            return;
        }
        if (spawnProtectionBypassPermission != null && !spawnProtectionBypassPermission.trim().isEmpty()
                && player.hasPermission(spawnProtectionBypassPermission.trim())) {
            return;
        }
        SpawnEntry entry = new SpawnEntry(System.currentTimeMillis() + spawnProtectionDurationSeconds * 1000L);
        spawnEntries.put(player.getUniqueId(), entry);
        if (spawnProtectionInvulnerable) {
            entry.invulnerable = true;
            player.setInvulnerable(true);
        }
        if (spawnProtectionResetFallDistance) {
            player.setFallDistance(0f);
        }
        if (spawnProtectionClearVelocityOnJoin) {
            player.setVelocity(new Vector(0, 0, 0));
        }
        sendSpawnActionBar(player, spawnProtectionActiveMessage, spawnProtectionDurationSeconds);
    }

    private void tickSpawnProtection() {
        if (!spawnProtectionEnabled || spawnEntries.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        List<java.util.UUID> finished = new ArrayList<>();
        for (Map.Entry<java.util.UUID, SpawnEntry> mapEntry : spawnEntries.entrySet()) {
            java.util.UUID id = mapEntry.getKey();
            SpawnEntry entry = mapEntry.getValue();
            Player player = Bukkit.getPlayer(id);
            if (player == null || !player.isOnline()) {
                finished.add(id);
                continue;
            }
            if (entry.released) {
                if (now >= entry.releaseUntil) {
                    finished.add(id);
                } else {
                    sendSpawnActionBar(player, spawnProtectionReleasedMessage, 0);
                }
                continue;
            }
            if (spawnProtectionReleaseOnInput && movedByInput(player)) {
                releaseSpawnProtection(player, entry);
                continue;
            }
            if (now >= entry.expireAt) {
                releaseSpawnProtection(player, entry);
                continue;
            }
            if (spawnProtectionLockVelocity) {
                player.setVelocity(new Vector(0, 0, 0));
            }
            if (spawnProtectionResetFallDistance) {
                player.setFallDistance(0f);
            }
            long remainMillis = entry.expireAt - now;
            int remain = (int) Math.ceil(remainMillis / 1000.0);
            if (remain < 1) {
                remain = 1;
            }
            sendSpawnActionBar(player, spawnProtectionActiveMessage, remain);
        }
        for (java.util.UUID id : finished) {
            spawnEntries.remove(id);
        }
    }

    private void releaseSpawnProtection(Player player, SpawnEntry entry) {
        if (entry.released) {
            return;
        }
        entry.released = true;
        entry.releaseUntil = System.currentTimeMillis() + spawnProtectionReleaseMillis;
        if (entry.invulnerable) {
            player.setInvulnerable(false);
            entry.invulnerable = false;
        }
        sendSpawnActionBar(player, spawnProtectionReleasedMessage, 0);
    }

    private void clearSpawnProtection() {
        for (java.util.UUID id : new ArrayList<>(spawnEntries.keySet())) {
            SpawnEntry entry = spawnEntries.get(id);
            Player player = Bukkit.getPlayer(id);
            if (entry != null && entry.invulnerable) {
                if (player != null) {
                    player.setInvulnerable(false);
                }
                entry.invulnerable = false;
            }
        }
        spawnEntries.clear();
    }

    private boolean movedByInput(Player player) {
        org.bukkit.Input input = player.getCurrentInput();
        if (input == null) {
            return false;
        }
        return input.isForward() || input.isBackward() || input.isLeft()
                || input.isRight() || input.isJump();
    }

    private void sendSpawnActionBar(Player player, String template, int seconds) {
        if (template == null || template.isEmpty()) {
            return;
        }
        String text = template.replace("%seconds%", String.valueOf(seconds))
                .replace("%player%", player.getName());
        Component component = LEGACY.deserialize(text);
        player.sendActionBar(component);
    }

    private static final class SpawnEntry {
        final long expireAt;
        long releaseUntil;
        boolean released;
        boolean invulnerable;

        SpawnEntry(long expireAt) {
            this.expireAt = expireAt;
        }
    }

    // ------------------------------------------------------------------
    // 命令
    // ------------------------------------------------------------------
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("respawncooldown.admin")) {
            sender.sendMessage(ChatColor.RED + "你没有权限使用该命令。");
            return true;
        }
        if (args.length == 0) {
            sendStatus(sender);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload":
                loadConfig();
                loadRecords();
                restartTasks();
                sender.sendMessage(ChatColor.GREEN + "配置已重载。");
                return true;
            case "info": {
                if (args.length < 2) {
                    sender.sendMessage(ChatColor.RED + "用法: /" + label + " info <玩家>");
                    return true;
                }
                String key = resolveKey(args[1]);
                DeathRecord rec = getRecord(key);
                if (rec == null) {
                    sender.sendMessage(ChatColor.YELLOW + args[1] + " 没有死亡记录。");
                    return true;
                }
                long now = System.currentTimeMillis();
                long remaining = rec.cooldownEnd - now;
                String cd = rec.level <= 0 ? "无" : (remaining <= 0 ? "已结束" : fmtRemaining(remaining));
                String decay = rec.level <= 0 ? "-"
                        : (remaining > 0 ? "冷却结束后 " + fmtRemaining(rec.decayAt - rec.cooldownEnd)
                        : fmtRemaining(rec.decayAt - now) + " 后降至 " + (rec.level - 1) + " 级");
                String item;
                if (!itemEnabled) {
                    item = "(物品追踪关闭)";
                } else if (rec.picked) {
                    item = "物品: 已被捡走";
                } else if (now >= rec.itemExpire) {
                    item = "物品: 已自然消失";
                } else {
                    item = "物品: 还剩 " + fmtItemHms(rec.itemExpire - now);
                }
                sender.sendMessage(ChatColor.RED + args[1] + " 等级: " + rec.level
                        + " 冷却: " + cd + " (" + rec.describe() + ")");
                sender.sendMessage(ChatColor.GRAY + "  下次衰减: " + decay);
                sender.sendMessage(ChatColor.GRAY + "  " + item);
                return true;
            }
            case "clear": {
                if (args.length < 2) {
                    sender.sendMessage(ChatColor.RED + "用法: /" + label + " clear <玩家>");
                    return true;
                }
                String key = resolveKey(args[1]);
                if (getRecord(key) == null && !records.contains("records." + key)) {
                    sender.sendMessage(ChatColor.YELLOW + args[1] + " 没有记录。");
                    return true;
                }
                syncRecordTicket(key, null, System.currentTimeMillis());
                removeRecord(key);
                sender.sendMessage(ChatColor.GREEN + "已清除 " + args[1] + " 的死亡记录。");
                return true;
            }
            case "set": {
                if (args.length < 3) {
                    sender.sendMessage(ChatColor.RED + "用法: /" + label + " set <玩家> <小时>");
                    return true;
                }
                double hours;
                try {
                    hours = Double.parseDouble(args[2]);
                } catch (NumberFormatException e) {
                    sender.sendMessage(ChatColor.RED + "小时必须是数字。");
                    return true;
                }
                String key = resolveKey(args[1]);
                DeathRecord rec = getRecord(key);
                long now = System.currentTimeMillis();
                long cooldownEnd = now + (long) (hours * 3600_000L);
                if (rec == null) {
                    DeathRecord created = new DeathRecord(now, "unknown", 0, 0, 0, args[1],
                            now + itemDespawnMillis, false, false, 1, cooldownEnd,
                            cooldownEnd + levelDecays[0], false, false);
                    setRecord(key, created);
                } else {
                    DeathRecord updated = new DeathRecord(rec.time, rec.world, rec.x, rec.y, rec.z,
                            rec.name, rec.itemExpire, rec.picked, rec.notified,
                            Math.max(1, rec.level), cooldownEnd, cooldownEnd + levelDecays[Math.max(1, rec.level) - 1],
                            cooldownEnd <= now, rec.itemStatusShown);
                    setRecord(key, updated);
                }
                sender.sendMessage(ChatColor.GREEN + "已把 " + args[1] + " 的剩余冷却设为 " + hours + " 小时。");
                return true;
            }
            default:
                sender.sendMessage(ChatColor.RED + "未知子命令: " + sub);
                return true;
        }
    }

    private void sendStatus(CommandSender sender) {
        sender.sendMessage(ChatColor.GOLD + "===== RespawnCooldown =====");
        int total = 0;
        ConfigurationSection section = records.getConfigurationSection("records");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                if (getRecord(key) != null) total++;
            }
        }
        sender.sendMessage(ChatColor.GRAY + "死亡记录: " + ChatColor.WHITE + total + " 条");
        StringBuilder lv = new StringBuilder();
        for (int i = 0; i < maxLevel; i++) {
            if (i > 0) lv.append(" / ");
            lv.append(i + 1).append("级 ").append(levelCooldowns[i] / 60_000).append("分");
        }
        sender.sendMessage(ChatColor.GRAY + "冷却: " + ChatColor.WHITE + lv);
        StringBuilder dc = new StringBuilder();
        for (int i = 0; i < maxLevel; i++) {
            if (i > 0) dc.append(" / ");
            dc.append(i + 1).append("→").append(i).append(" ").append(levelDecays[i] / 60_000).append("分");
        }
        sender.sendMessage(ChatColor.GRAY + "衰减: " + ChatColor.WHITE + dc);
    }

    private String resolveKey(String input) {
        Player online = Bukkit.getPlayerExact(input);
        if (online != null) {
            return keyOf(online);
        }
        try {
            java.util.UUID uuid = java.util.UUID.fromString(input);
            if (useUuid) return uuid.toString();
            String name = Bukkit.getOfflinePlayer(uuid).getName();
            return name == null ? input : name;
        } catch (IllegalArgumentException ignored) {
        }
        if (useUuid) {
            @SuppressWarnings("deprecation")
            org.bukkit.OfflinePlayer off = Bukkit.getOfflinePlayer(input);
            if (off != null && off.getUniqueId() != null) {
                return off.getUniqueId().toString();
            }
        }
        return input;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return filter(Arrays.asList("reload", "info", "clear", "set"), args[0]);
        }
        if (args.length == 2) {
            List<String> names = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                names.add(p.getName());
            }
            return filter(names, args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("set")) {
            return filter(Arrays.asList("0.1", "0.5", "1", "2"), args[2]);
        }
        return new ArrayList<>();
    }

    private List<String> filter(List<String> src, String prefix) {
        List<String> out = new ArrayList<>();
        String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        for (String s : src) {
            if (s.toLowerCase(Locale.ROOT).startsWith(p)) out.add(s);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 数据类
    // ------------------------------------------------------------------
    private static final class DeathRecord {
        final long time;
        final String world;
        final double x, y, z;
        final String name;
        final long itemExpire;
        final boolean picked;
        final boolean notified;
        final int level;
        final long cooldownEnd;
        final long decayAt;
        final boolean cooldownAnnounced;
        final boolean itemStatusShown;

        DeathRecord(long time, String world, double x, double y, double z, String name,
                    long itemExpire, boolean picked, boolean notified,
                    int level, long cooldownEnd, long decayAt, boolean cooldownAnnounced,
                    boolean itemStatusShown) {
            this.time = time;
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.name = name == null ? "" : name;
            this.itemExpire = itemExpire;
            this.picked = picked;
            this.notified = notified;
            this.level = level;
            this.cooldownEnd = cooldownEnd;
            this.decayAt = decayAt;
            this.cooldownAnnounced = cooldownAnnounced;
            this.itemStatusShown = itemStatusShown;
        }

        String describe() {
            return world + " " + trim(x) + "," + trim(y) + "," + trim(z);
        }
    }
}

