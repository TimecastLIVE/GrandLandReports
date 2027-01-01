package com.grandland.reports;

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class GrandLandReportsPlugin extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {

    private static volatile GrandLandReportsPlugin instance;
    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private String siteBaseUrl;
    private int maxInlineItems;
    private long joinDelayTicks;
    private String currencySymbol;
    private int maxReportsPerPlayer;
    private int maxEventLogLines;

    private File pendingFile;
    private File reportsDir;
    private File linkTokensDir;
    private File reportsIndexFile;
    private File eventsLogFile;
    private File livePlayersFile;
    private BukkitTask livePlayersTask;

    private final Map<UUID, List<ReportEvent>> pendingEvents = new HashMap<>();
    private final Map<UUID, LastReportMeta> lastReports = new HashMap<>();

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();
        loadSettings();

        this.pendingFile = new File(getDataFolder(), "pending.yml");
        this.reportsDir = new File(getDataFolder(), "reports");
        this.linkTokensDir = new File(getDataFolder(), "link-tokens");
        this.reportsIndexFile = new File(getDataFolder(), "reports-index.jsonl");
        this.eventsLogFile = new File(getDataFolder(), "events.jsonl");
        this.livePlayersFile = new File(getDataFolder(), "live-players.json");
        if (!reportsDir.exists()) {
            reportsDir.mkdirs();
        }
        if (!linkTokensDir.exists()) {
            linkTokensDir.mkdirs();
        }

        loadPendingData();

        Bukkit.getPluginManager().registerEvents(this, this);
        if (getCommand("reports") != null) {
            getCommand("reports").setExecutor(this);
            getCommand("reports").setTabCompleter(this);
        }
        if (getCommand("link") != null) {
            getCommand("link").setExecutor(this);
            getCommand("link").setTabCompleter(this);
        }

        this.livePlayersTask = Bukkit.getScheduler().runTaskTimer(this, this::exportLivePlayersSnapshot, 40L, 60L);

        getLogger().info("GrandLandReports v" + getDescription().getVersion()
            + " enabled (" + pendingEvents.size() + " players with pending offline events).");
    }

    @Override
    public void onDisable() {
        if (livePlayersTask != null) {
            livePlayersTask.cancel();
            livePlayersTask = null;
        }
        savePendingData();
        instance = null;
    }

    private void exportLivePlayersSnapshot() {
        final StringBuilder sb = new StringBuilder(1024);
        long now = System.currentTimeMillis();
        sb.append("{\"updatedAt\":").append(now).append(",\"players\":[");
        boolean first = true;
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location loc = p.getLocation();
            String world = loc.getWorld() != null ? loc.getWorld().getName() : "world";
            double maxHp = p.getMaxHealth();
            ItemStack main = p.getInventory().getItemInMainHand();
            String heldItem = (main != null && !main.getType().isAir()) ? main.getType().name() : "";
            String vehicle = p.getVehicle() != null ? p.getVehicle().getType().name() : "";

            if (!first) sb.append(',');
            first = false;
            sb.append('{')
                .append("\"uuid\":\"").append(p.getUniqueId()).append("\",")
                .append("\"name\":\"").append(jsonEsc(p.getName())).append("\",")
                .append("\"world\":\"").append(jsonEsc(world)).append("\",")
                .append("\"x\":").append(round1(loc.getX())).append(',')
                .append("\"y\":").append(round1(loc.getY())).append(',')
                .append("\"z\":").append(round1(loc.getZ())).append(',')
                .append("\"yaw\":").append(round1(loc.getYaw())).append(',')
                .append("\"pitch\":").append(round1(loc.getPitch())).append(',')
                .append("\"health\":").append(round1(p.getHealth())).append(',')
                .append("\"maxHealth\":").append(round1(maxHp)).append(',')
                .append("\"food\":").append(p.getFoodLevel()).append(',')
                .append("\"level\":").append(p.getLevel()).append(',')
                .append("\"gamemode\":\"").append(p.getGameMode().name()).append("\",")
                .append("\"flying\":").append(p.isFlying()).append(',')
                .append("\"sneaking\":").append(p.isSneaking()).append(',')
                .append("\"ping\":").append(p.getPing()).append(',')
                .append("\"vehicle\":\"").append(jsonEsc(vehicle)).append("\",")
                .append("\"heldItem\":\"").append(jsonEsc(heldItem)).append("\"")
                .append('}');
        }
        sb.append("]}");
        final String payload = sb.toString();
        final File target = this.livePlayersFile;
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try {
                File tmp = new File(target.getParentFile(), "live-players.json.tmp");
                Files.writeString(tmp.toPath(), payload, StandardCharsets.UTF_8);
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                try {
                    File tmp = new File(target.getParentFile(), "live-players.json.tmp");
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {
                }
            }
        });
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static String jsonEsc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", "");
    }

    private void loadSettings() {
        reloadConfig();
        this.siteBaseUrl = getConfig().getString("site-base-url", "https://www.grandland.net").replaceAll("/+$", "");
        this.maxInlineItems = Math.max(1, getConfig().getInt("max-inline-items", 6));
        this.joinDelayTicks = Math.max(20L, getConfig().getLong("join-delay-ticks", 65L));
        this.currencySymbol = getConfig().getString("currency-symbol", "\u26C3");
        this.maxReportsPerPlayer = Math.max(5, getConfig().getInt("max-reports-per-player", 50));
        this.maxEventLogLines = Math.max(1000, getConfig().getInt("max-event-log-lines", 25000));
    }

    // ==================== Static Public API (Reflection-Friendly) ====================

    /**
     * Records an economy/market event for a player.
     * Always appends to events.jsonl for the website Activity Ledger.
     * If the player is offline, queues it into their next "While You Were Away" Join Report.
     *
     * @return true if GrandLandReports is active and recorded the event.
     */
    public static boolean record(
        UUID playerUuid,
        String playerName,
        String source,
        String action,
        String actorName,
        String itemName,
        int quantity,
        double amountDelta,
        double grossAmount,
        double taxAmount,
        String details
    ) {
        GrandLandReportsPlugin inst = instance;
        if (inst == null || playerUuid == null) return false;
        return inst.recordInternal(
            playerUuid, playerName, source, action, actorName,
            itemName, quantity, amountDelta, grossAmount, taxAmount, details
        );
    }

    private synchronized boolean recordInternal(
        UUID playerUuid,
        String playerName,
        String source,
        String action,
        String actorName,
        String itemName,
        int quantity,
        double amountDelta,
        double grossAmount,
        double taxAmount,
        String details
    ) {
        String resolvedName = playerName;
        if (resolvedName == null || resolvedName.isBlank()) {
            OfflinePlayer op = Bukkit.getOfflinePlayer(playerUuid);
            resolvedName = op.getName() != null ? op.getName() : playerUuid.toString().substring(0, 8);
        }

        Player online = Bukkit.getPlayer(playerUuid);
        boolean isOffline = (online == null || !online.isOnline());

        ReportEvent ev = new ReportEvent();
        ev.ts = System.currentTimeMillis();
        ev.playerUuid = playerUuid.toString().toLowerCase(Locale.ROOT);
        ev.playerName = resolvedName;
        ev.source = safeStr(source, "other").toLowerCase(Locale.ROOT);
        ev.action = safeStr(action, "event").toLowerCase(Locale.ROOT);
        ev.actor = safeStr(actorName, "System");
        ev.item = safeStr(itemName, "Item");
        ev.qty = Math.max(0, quantity);
        ev.delta = round2(amountDelta);
        ev.gross = grossAmount > 0 ? round2(grossAmount) : round2(Math.abs(amountDelta));
        ev.tax = Math.max(0.0, round2(taxAmount));
        ev.details = details == null ? "" : details.trim();
        ev.offline = isOffline;

        appendEventLog(ev);

        if (isOffline) {
            pendingEvents.computeIfAbsent(playerUuid, k -> new ArrayList<>()).add(ev);
            savePendingData();
        }
        return true;
    }

    // ==================== Join Report Generation & Chat Briefing ====================

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        List<ReportEvent> events;
        synchronized (this) {
            events = pendingEvents.remove(uuid);
            if (events == null || events.isEmpty()) {
                return;
            }
            savePendingData();
        }

        // Build & persist the report snapshot immediately so the web link is live before chat sends
        ReportSnapshot snapshot = buildAndSaveReport(uuid, player.getName(), events);

        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!player.isOnline()) return;
            sendJoinSummary(player, snapshot);
        }, joinDelayTicks);
    }

    private synchronized ReportSnapshot buildAndSaveReport(UUID uuid, String playerName, List<ReportEvent> events) {
        events.sort(Comparator.comparingLong(e -> e.ts));

        String reportId = generateReportId();
        long nowMs = System.currentTimeMillis();
        long firstTs = events.get(0).ts;
        long lastTs = events.get(events.size() - 1).ts;

        double totalEarned = 0.0;
        double totalSpent = 0.0;
        double totalTax = 0.0;
        int totalItemsMoved = 0;

        Map<String, CategoryStat> bySource = new LinkedHashMap<>();
        for (ReportEvent ev : events) {
            if (ev.delta > 0) totalEarned = round2(totalEarned + ev.delta);
            else if (ev.delta < 0) totalSpent = round2(totalSpent + Math.abs(ev.delta));
            if (ev.tax > 0) totalTax = round2(totalTax + ev.tax);
            totalItemsMoved += ev.qty;

            CategoryStat cs = bySource.computeIfAbsent(ev.source, CategoryStat::new);
            cs.count++;
            cs.items += ev.qty;
            if (ev.delta > 0) cs.earned = round2(cs.earned + ev.delta);
            else if (ev.delta < 0) cs.spent = round2(cs.spent + Math.abs(ev.delta));
            cs.net = round2(cs.net + ev.delta);
        }

        ReportSnapshot snap = new ReportSnapshot();
        snap.id = reportId;
        snap.playerUuid = uuid.toString().toLowerCase(Locale.ROOT);
        snap.playerName = playerName;
        snap.generatedAt = nowMs;
        snap.periodStart = firstTs;
        snap.periodEnd = lastTs;
        snap.eventCount = events.size();
        snap.itemsMoved = totalItemsMoved;
        snap.totalEarned = totalEarned;
        snap.totalSpent = totalSpent;
        snap.totalTax = totalTax;
        snap.netDelta = round2(totalEarned - totalSpent);
        snap.bySource = bySource;
        snap.events = events;

        // Write full report JSON atomically
        File outFile = new File(reportsDir, reportId + ".json");
        File tmpFile = new File(reportsDir, reportId + ".json.tmp");
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmpFile), StandardCharsets.UTF_8))) {
            bw.write(snapshotToJson(snap));
        } catch (IOException e) {
            getLogger().warning("Failed writing report " + reportId + ": " + e.getMessage());
        }
        if (tmpFile.exists()) {
            if (outFile.exists()) outFile.delete();
            tmpFile.renameTo(outFile);
        }

        // Append compact index line for fast /api/me/reports listing
        appendReportIndex(snap);

        // Remember latest report per player for /reports
        LastReportMeta meta = new LastReportMeta();
        meta.id = reportId;
        meta.generatedAt = nowMs;
        meta.eventCount = snap.eventCount;
        meta.totalEarned = snap.totalEarned;
        meta.totalSpent = snap.totalSpent;
        meta.netDelta = snap.netDelta;
        lastReports.put(uuid, meta);
        savePendingData();

        return snap;
    }

    private void sendJoinSummary(Player p, ReportSnapshot snap) {
        String reportUrl = siteBaseUrl + "/?tab=reports&id=" + snap.id;
        boolean overflow = snap.events.size() > maxInlineItems;

        p.sendMessage("");
        p.sendMessage(color("&8━━━━━━━━━━ &6&lWhile You Were Away &8━━━━━━━━━━"));

        // Totals headline
        StringBuilder totals = new StringBuilder();
        totals.append(" &f").append(snap.eventCount).append(snap.eventCount == 1 ? " update" : " updates");
        if (snap.totalEarned > 0) {
            totals.append("  &8|  &7Earned &a&l+").append(fmtMoney(snap.totalEarned));
        }
        if (snap.totalSpent > 0) {
            totals.append("  &8|  &7Spent/Tax &c-").append(fmtMoney(snap.totalSpent));
        }
        if (snap.totalEarned > 0 && snap.totalSpent > 0) {
            String netSign = snap.netDelta >= 0 ? "&a&l+" : "&c&l-";
            totals.append("  &8|  &7Net ").append(netSign).append(fmtMoney(Math.abs(snap.netDelta)));
        }
        p.sendMessage(color(totals.toString()));

        if (!overflow) {
            // Show every single transaction inline!
            for (ReportEvent ev : snap.events) {
                p.sendMessage(color(formatEventLine(ev)));
            }
            sendReportLinkLine(p, reportUrl, "View Full Report on Grand Land Web", false);
        } else {
            // Too many events for chat: grouped category breakdown + top highlights + prominent web link!
            for (CategoryStat cs : snap.bySource.values()) {
                StringBuilder catLine = new StringBuilder();
                catLine.append(" &8• ").append(sourceBadge(cs.source))
                    .append(" &f").append(cs.count).append(cs.count == 1 ? " event" : " events");
                if (cs.items > 0) {
                    catLine.append(" &7(").append(fmtInt(cs.items)).append(" items)");
                }
                if (cs.earned > 0) {
                    catLine.append("  &a+").append(fmtMoney(cs.earned));
                }
                if (cs.spent > 0) {
                    catLine.append("  &c-").append(fmtMoney(cs.spent));
                }
                p.sendMessage(color(catLine.toString()));
            }

            // Show top 2 largest money-moving highlights
            List<ReportEvent> top = new ArrayList<>(snap.events);
            top.sort((a, b) -> Double.compare(Math.abs(b.delta), Math.abs(a.delta)));
            int shown = 0;
            for (ReportEvent ev : top) {
                if (shown >= 2) break;
                if (Math.abs(ev.delta) <= 0.0) continue;
                if (shown == 0) {
                    p.sendMessage(color(" &7Top highlights:"));
                }
                p.sendMessage(color(formatEventLine(ev)));
                shown++;
            }

            p.sendMessage(color(" &6» &eToo many changes (&f" + snap.eventCount + " total&e) to list in chat!"));
            sendReportLinkLine(p, reportUrl, "Click here to open your Full Activity Report", true);
        }

        p.sendMessage(color("&8━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));
        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.25f);
    }

    private String formatEventLine(ReportEvent ev) {
        StringBuilder sb = new StringBuilder();
        sb.append(" &8• ").append(sourceBadge(ev.source)).append(" ");

        String qtyPrefix = ev.qty > 0 ? (fmtInt(ev.qty) + "x ") : "";
        switch (ev.action) {
            case "sale" -> sb.append("&e").append(ev.actor).append(" &7bought &f").append(qtyPrefix).append(ev.item);
            case "purchase" -> sb.append("&e").append(ev.actor).append(" &7sold &f").append(qtyPrefix).append(ev.item).append(" &7to your shop");
            case "delivery" -> sb.append("&e").append(ev.actor).append(" &7delivered &f").append(qtyPrefix).append(ev.item);
            case "completed" -> sb.append("&aOrder completed: &f").append(qtyPrefix).append(ev.item);
            case "expired" -> sb.append("&eOrder expired: &f").append(ev.item);
            case "sweep" -> sb.append("&7Auto-sold &f").append(qtyPrefix).append(ev.item);
            case "liquidated" -> sb.append("&eAuto-liquidated &f").append(qtyPrefix).append(ev.item);
            case "returned" -> sb.append("&eReturned to pickup: &f").append(qtyPrefix).append(ev.item);
            case "tax_paid" -> sb.append("&7Property tax paid &f(").append(ev.item).append(")");
            case "tax_unpaid" -> sb.append("&cUnpaid property tax! &e").append(ev.item);
            case "tax_frozen" -> sb.append("&4Claim FROZEN for unpaid tax: &c").append(ev.item);
            case "savings_interest" -> sb.append("&aSavings interest earned");
            case "savings_fee" -> sb.append("&e").append(ev.item);
            case "dormancy_sweep" -> sb.append("&eChecking swept to Savings (30d dormant)");
            case "tax_overdraft" -> sb.append("&7Savings overdraft for property tax &f(").append(ev.item).append(")");
            case "company_vault_fee" -> sb.append("&eCompany idle treasury fee &f(").append(ev.item).append(")");
            default -> sb.append("&f").append(qtyPrefix).append(ev.item);
        }

        if (ev.delta > 0) {
            sb.append(" &a(+").append(fmtMoney(ev.delta)).append(")");
        } else if (ev.delta < 0) {
            sb.append(" &c(-").append(fmtMoney(Math.abs(ev.delta))).append(")");
        }
        return sb.toString();
    }

    private String sourceBadge(String source) {
        return switch (source) {
            case "flea" -> "&6[Flea]";
            case "pshop" -> "&b[Shop]";
            case "order" -> "&a[Order]";
            case "sellchest" -> "&d[Auto-Sell]";
            case "tax" -> "&c[Tax]";
            case "bank" -> "&2[Bank]";
            default -> "&7[Activity]";
        };
    }

    @SuppressWarnings("deprecation")
    private void sendReportLinkLine(Player p, String url, String label, boolean prominent) {
        if (p.getName().startsWith(".")) {
            p.sendMessage(color((prominent ? " &b&l" : " &6") + label + ": &f" + url));
            return;
        }
        String styled = prominent ? color(" &b&l[" + label + "]") : color(" &6&n[" + label + "]");
        TextComponent comp = new TextComponent(styled);
        comp.setClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url));
        comp.setHoverEvent(new HoverEvent(
            HoverEvent.Action.SHOW_TEXT,
            new ComponentBuilder(color("&fOpen your full itemized report on Grand Land Web\n&b" + url)).create()
        ));
        p.spigot().sendMessage(comp);
    }

    private static String color(String s) {
        return ChatColor.translateAlternateColorCodes('&', s);
    }

    // ==================== Commands (/reports, /link) ====================

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("link")) {
            return handleLinkCommand(sender);
        }

        // Console-only internal bridge: reports completelink <mcUuid> <discordId> [discordName...]
        if (args.length >= 3 && args[0].equalsIgnoreCase("completelink")) {
            if (sender instanceof Player && !sender.hasPermission("grandlandreports.admin")) {
                sender.sendMessage(ChatColor.RED + "Console/admin only.");
                return true;
            }
            return handleCompleteLink(sender, args);
        }

        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("grandlandreports.admin")) {
                sender.sendMessage(ChatColor.RED + "You do not have permission to reload GrandLandReports.");
                return true;
            }
            loadSettings();
            sender.sendMessage(ChatColor.GREEN + "GrandLandReports configuration reloaded.");
            return true;
        }

        if (!(sender instanceof Player p)) {
            sender.sendMessage("This command can only be used in-game (or use /reports reload).");
            return true;
        }

        if (!p.hasPermission("grandlandreports.use")) {
            p.sendMessage(ChatColor.RED + "You do not have permission to use /reports.");
            return true;
        }

        LastReportMeta meta;
        synchronized (this) {
            meta = lastReports.get(p.getUniqueId());
        }

        String archiveUrl = siteBaseUrl + "/?tab=reports";
        p.sendMessage(color("&8━━━━━━━━━━ &6&lGrand Land Activity Reports &8━━━━━━━━━━"));

        if (meta != null && meta.id != null) {
            String latestUrl = siteBaseUrl + "/?tab=reports&id=" + meta.id;
            String netSign = meta.netDelta >= 0 ? "&a&l+" : "&c&l-";
            p.sendMessage(color(" &7Latest Join Report: &f" + meta.eventCount + " event(s) &8| &7Net "
                + netSign + fmtMoney(Math.abs(meta.netDelta))));
            sendReportLinkLine(p, latestUrl, "Open Latest Report", true);
        } else {
            p.sendMessage(color(" &7No offline join reports recorded yet."));
        }

        sendReportLinkLine(p, archiveUrl, "Open Full Reports Archive on Website", false);
        p.sendMessage(color("&8━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1 && sender.hasPermission("grandlandreports.admin")) {
            if ("reload".startsWith(args[0].toLowerCase(Locale.ROOT))) {
                return Collections.singletonList("reload");
            }
        }
        return Collections.emptyList();
    }

    // ==================== Persistence ====================

    private synchronized void loadPendingData() {
        pendingEvents.clear();
        lastReports.clear();
        if (!pendingFile.exists()) return;
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(pendingFile);

        ConfigurationSection pSec = yml.getConfigurationSection("pending");
        if (pSec != null) {
            for (String uuidStr : pSec.getKeys(false)) {
                try {
                    UUID uuid = UUID.fromString(uuidStr);
                    List<Map<?, ?>> rawList = pSec.getMapList(uuidStr);
                    List<ReportEvent> list = new ArrayList<>();
                    for (Map<?, ?> m : rawList) {
                        ReportEvent ev = new ReportEvent();
                        ev.ts = asLong(m.get("ts"), System.currentTimeMillis());
                        ev.playerUuid = uuidStr.toLowerCase(Locale.ROOT);
                        ev.playerName = asStr(m.get("playerName"), "");
                        ev.source = asStr(m.get("source"), "other");
                        ev.action = asStr(m.get("action"), "event");
                        ev.actor = asStr(m.get("actor"), "System");
                        ev.item = asStr(m.get("item"), "Item");
                        ev.qty = (int) asLong(m.get("qty"), 0);
                        ev.delta = asDouble(m.get("delta"), 0.0);
                        ev.gross = asDouble(m.get("gross"), 0.0);
                        ev.tax = asDouble(m.get("tax"), 0.0);
                        ev.details = asStr(m.get("details"), "");
                        ev.offline = true;
                        list.add(ev);
                    }
                    if (!list.isEmpty()) pendingEvents.put(uuid, list);
                } catch (Exception ignored) {}
            }
        }

        ConfigurationSection lrSec = yml.getConfigurationSection("last-reports");
        if (lrSec != null) {
            for (String uuidStr : lrSec.getKeys(false)) {
                try {
                    UUID uuid = UUID.fromString(uuidStr);
                    ConfigurationSection c = lrSec.getConfigurationSection(uuidStr);
                    if (c == null) continue;
                    LastReportMeta meta = new LastReportMeta();
                    meta.id = c.getString("id", "");
                    meta.generatedAt = c.getLong("generated-at", 0L);
                    meta.eventCount = c.getInt("event-count", 0);
                    meta.totalEarned = c.getDouble("total-earned", 0.0);
                    meta.totalSpent = c.getDouble("total-spent", 0.0);
                    meta.netDelta = c.getDouble("net-delta", 0.0);
                    if (!meta.id.isBlank()) lastReports.put(uuid, meta);
                } catch (Exception ignored) {}
            }
        }
    }

    private synchronized void savePendingData() {
        YamlConfiguration yml = new YamlConfiguration();
        for (Map.Entry<UUID, List<ReportEvent>> entry : pendingEvents.entrySet()) {
            if (entry.getValue().isEmpty()) continue;
            List<Map<String, Object>> serialized = new ArrayList<>();
            for (ReportEvent ev : entry.getValue()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ts", ev.ts);
                m.put("playerName", ev.playerName);
                m.put("source", ev.source);
                m.put("action", ev.action);
                m.put("actor", ev.actor);
                m.put("item", ev.item);
                m.put("qty", ev.qty);
                m.put("delta", ev.delta);
                m.put("gross", ev.gross);
                m.put("tax", ev.tax);
                m.put("details", ev.details);
                serialized.add(m);
            }
            yml.set("pending." + entry.getKey().toString().toLowerCase(Locale.ROOT), serialized);
        }
        for (Map.Entry<UUID, LastReportMeta> entry : lastReports.entrySet()) {
            String base = "last-reports." + entry.getKey().toString().toLowerCase(Locale.ROOT) + ".";
            LastReportMeta m = entry.getValue();
            yml.set(base + "id", m.id);
            yml.set(base + "generated-at", m.generatedAt);
            yml.set(base + "event-count", m.eventCount);
            yml.set(base + "total-earned", m.totalEarned);
            yml.set(base + "total-spent", m.totalSpent);
            yml.set(base + "net-delta", m.netDelta);
        }
        try {
            yml.save(pendingFile);
        } catch (IOException e) {
            getLogger().warning("Failed saving pending.yml: " + e.getMessage());
        }
    }

    private void appendEventLog(ReportEvent ev) {
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(eventsLogFile, true), StandardCharsets.UTF_8))) {
            bw.write(eventToJson(ev));
            bw.newLine();
        } catch (IOException e) {
            getLogger().warning("Failed appending to events.jsonl: " + e.getMessage());
        }
    }

    private void appendReportIndex(ReportSnapshot snap) {
        StringBuilder sb = new StringBuilder();
        sb.append('{');
        sb.append("\"id\":").append(jsonStr(snap.id)).append(',');
        sb.append("\"playerUuid\":").append(jsonStr(snap.playerUuid)).append(',');
        sb.append("\"playerName\":").append(jsonStr(snap.playerName)).append(',');
        sb.append("\"generatedAt\":").append(snap.generatedAt).append(',');
        sb.append("\"periodStart\":").append(snap.periodStart).append(',');
        sb.append("\"periodEnd\":").append(snap.periodEnd).append(',');
        sb.append("\"eventCount\":").append(snap.eventCount).append(',');
        sb.append("\"itemsMoved\":").append(snap.itemsMoved).append(',');
        sb.append("\"totalEarned\":").append(snap.totalEarned).append(',');
        sb.append("\"totalSpent\":").append(snap.totalSpent).append(',');
        sb.append("\"totalTax\":").append(snap.totalTax).append(',');
        sb.append("\"netDelta\":").append(snap.netDelta);
        sb.append('}');

        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(reportsIndexFile, true), StandardCharsets.UTF_8))) {
            bw.write(sb.toString());
            bw.newLine();
        } catch (IOException e) {
            getLogger().warning("Failed appending to reports-index.jsonl: " + e.getMessage());
        }

        pruneOldReportsIfNeeded(snap.playerUuid);
    }

    private void pruneOldReportsIfNeeded(String playerUuid) {
        if (!reportsIndexFile.exists()) return;
        try {
            List<String> lines = Files.readAllLines(reportsIndexFile.toPath(), StandardCharsets.UTF_8);
            String needle = "\"playerUuid\":\"" + playerUuid + "\"";
            List<Integer> playerIndices = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                if (lines.get(i).contains(needle)) {
                    playerIndices.add(i);
                }
            }
            if (playerIndices.size() <= maxReportsPerPlayer) return;
            int excess = playerIndices.size() - maxReportsPerPlayer;
            for (int i = 0; i < excess; i++) {
                String oldLine = lines.get(playerIndices.get(i));
                String oldId = extractJsonField(oldLine, "id");
                if (oldId != null && oldId.matches("[a-f0-9]{16,32}")) {
                    File f = new File(reportsDir, oldId + ".json");
                    if (f.exists()) f.delete();
                }
                lines.set(playerIndices.get(i), null);
            }
            List<String> kept = new ArrayList<>(lines.size());
            for (String l : lines) {
                if (l != null && !l.isBlank()) kept.add(l);
            }
            Files.write(reportsIndexFile.toPath(), kept, StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }

    // ==================== JSON Serialization Helpers (Zero Dependencies) ====================

    private String snapshotToJson(ReportSnapshot s) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        sb.append("\"id\":").append(jsonStr(s.id)).append(',');
        sb.append("\"playerUuid\":").append(jsonStr(s.playerUuid)).append(',');
        sb.append("\"playerName\":").append(jsonStr(s.playerName)).append(',');
        sb.append("\"generatedAt\":").append(s.generatedAt).append(',');
        sb.append("\"periodStart\":").append(s.periodStart).append(',');
        sb.append("\"periodEnd\":").append(s.periodEnd).append(',');
        sb.append("\"eventCount\":").append(s.eventCount).append(',');
        sb.append("\"itemsMoved\":").append(s.itemsMoved).append(',');
        sb.append("\"totalEarned\":").append(s.totalEarned).append(',');
        sb.append("\"totalSpent\":").append(s.totalSpent).append(',');
        sb.append("\"totalTax\":").append(s.totalTax).append(',');
        sb.append("\"netDelta\":").append(s.netDelta).append(',');

        sb.append("\"bySource\":{");
        boolean firstCat = true;
        for (CategoryStat cs : s.bySource.values()) {
            if (!firstCat) sb.append(',');
            firstCat = false;
            sb.append(jsonStr(cs.source)).append(":{");
            sb.append("\"count\":").append(cs.count).append(',');
            sb.append("\"items\":").append(cs.items).append(',');
            sb.append("\"earned\":").append(cs.earned).append(',');
            sb.append("\"spent\":").append(cs.spent).append(',');
            sb.append("\"net\":").append(cs.net);
            sb.append('}');
        }
        sb.append("},");

        sb.append("\"events\":[");
        for (int i = 0; i < s.events.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(eventToJson(s.events.get(i)));
        }
        sb.append("]}");
        return sb.toString();
    }

    private String eventToJson(ReportEvent ev) {
        StringBuilder sb = new StringBuilder(256);
        sb.append('{');
        sb.append("\"ts\":").append(ev.ts).append(',');
        sb.append("\"playerUuid\":").append(jsonStr(ev.playerUuid)).append(',');
        sb.append("\"playerName\":").append(jsonStr(ev.playerName)).append(',');
        sb.append("\"source\":").append(jsonStr(ev.source)).append(',');
        sb.append("\"action\":").append(jsonStr(ev.action)).append(',');
        sb.append("\"actor\":").append(jsonStr(ev.actor)).append(',');
        sb.append("\"item\":").append(jsonStr(ev.item)).append(',');
        sb.append("\"qty\":").append(ev.qty).append(',');
        sb.append("\"delta\":").append(ev.delta).append(',');
        sb.append("\"gross\":").append(ev.gross).append(',');
        sb.append("\"tax\":").append(ev.tax).append(',');
        sb.append("\"details\":").append(jsonStr(ev.details)).append(',');
        sb.append("\"offline\":").append(ev.offline);
        sb.append('}');
        return sb.toString();
    }

    private static String jsonStr(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder(s.length() + 4);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String extractJsonField(String json, String field) {
        String key = "\"" + field + "\":\"";
        int idx = json.indexOf(key);
        if (idx < 0) return null;
        int start = idx + key.length();
        int end = json.indexOf('"', start);
        return end > start ? json.substring(start, end) : null;
    }

    private boolean handleLinkCommand(CommandSender sender) {
        if (!(sender instanceof Player p)) {
            sender.sendMessage("This command can only be used in-game.");
            return true;
        }
        if (!p.hasPermission("grandlandreports.use")) {
            p.sendMessage(ChatColor.RED + "You do not have permission to use /link.");
            return true;
        }

        pruneExpiredLinkTokens();
        String token = generateToken(12); // 24 hex chars (96 bits)
        long now = System.currentTimeMillis();
        long expiresAt = now + (10 * 60 * 1000L); // 10 minutes

        String json = "{\"token\":" + jsonStr(token)
            + ",\"mcUuid\":" + jsonStr(p.getUniqueId().toString().toLowerCase(Locale.ROOT))
            + ",\"mcName\":" + jsonStr(p.getName())
            + ",\"createdAt\":" + now
            + ",\"expiresAt\":" + expiresAt + "}";

        File outFile = new File(linkTokensDir, token + ".json");
        File tmpFile = new File(linkTokensDir, token + ".json.tmp");
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmpFile), StandardCharsets.UTF_8))) {
            bw.write(json);
        } catch (IOException e) {
            getLogger().warning("Failed creating link token for " + p.getName() + ": " + e.getMessage());
            p.sendMessage(ChatColor.RED + "Could not generate a link right now. Please try again or use /discord link.");
            return true;
        }
        if (tmpFile.exists()) {
            if (outFile.exists()) outFile.delete();
            tmpFile.renameTo(outFile);
        }

        String linkUrl = siteBaseUrl + "/api/auth/link?token=" + token;
        p.sendMessage("");
        p.sendMessage(color("&8━━━━━━━━━━ &a&lLink Discord & Website &8━━━━━━━━━━"));
        p.sendMessage(color(" &fLink your Minecraft account to &9Discord &fand &6grandland.net &fin 1 click!"));
        sendReportLinkLine(p, linkUrl, "Click Here to Link Discord & Website", true);
        if (p.getName().startsWith(".")) {
            p.sendMessage(color(" &7(Bedrock Tip: Or run &b/discord link &7for a 4-digit code to DM the bot!)"));
        }
        p.sendMessage(color(" &7Unlocks &eMy Dashboard&7, &eActivity Reports&7, &eLive Chat&7, &e/ask &7& &9Discord rank roles&7."));
        p.sendMessage(color(" &8(Link expires in 10 minutes · single-use)"));
        p.sendMessage(color("&8━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"));
        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.3f);
        return true;
    }

    private boolean handleCompleteLink(CommandSender sender, String[] args) {
        UUID mcUuid;
        try {
            mcUuid = UUID.fromString(args[1].trim());
        } catch (IllegalArgumentException e) {
            sender.sendMessage("Invalid UUID: " + args[1]);
            return true;
        }
        String discordId = args[2].trim();
        if (!discordId.matches("\\d{17,20}")) {
            sender.sendMessage("Invalid Discord ID: " + discordId);
            return true;
        }
        String discordName = args.length >= 4
            ? String.join(" ", Arrays.copyOfRange(args, 3, args.length)).trim()
            : "Discord";

        // Remove any link tokens belonging to this UUID immediately
        deleteLinkTokensForUuid(mcUuid.toString().toLowerCase(Locale.ROOT));

        // Link asynchronously (matches DiscordSRV's CommandLink.execute) so afterLink()
        // never throws on the main server thread after unlinking the old entry.
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            boolean linkedSrv = false;
            boolean alreadyLinked = false;
            String linkError = null;
            try {
                org.bukkit.plugin.Plugin dsrv = Bukkit.getPluginManager().getPlugin("DiscordSRV");
                if (dsrv != null && dsrv.isEnabled()) {
                    Object alm = dsrv.getClass().getMethod("getAccountLinkManager").invoke(dsrv);
                    if (alm != null) {
                        Object existing = alm.getClass().getMethod("getDiscordId", UUID.class).invoke(alm, mcUuid);
                        if (existing != null && discordId.equals(String.valueOf(existing))) {
                            linkedSrv = true;
                            alreadyLinked = true;
                        } else {
                            alm.getClass().getMethod("link", String.class, UUID.class).invoke(alm, discordId, mcUuid);
                            linkedSrv = true;
                        }
                    }
                }
            } catch (Throwable t) {
                Throwable cause = (t instanceof java.lang.reflect.InvocationTargetException ite && ite.getCause() != null)
                    ? ite.getCause()
                    : t;
                linkError = cause.getClass().getSimpleName() + ": " + cause.getMessage();
                getLogger().warning("DiscordSRV async link failed for " + mcUuid + ": " + linkError);
            }

            final boolean finalLinkedSrv = linkedSrv;
            final boolean finalAlreadyLinked = alreadyLinked;
            final String finalLinkError = linkError;

            Bukkit.getScheduler().runTask(this, () -> {
                if (!finalLinkedSrv && finalLinkError != null) {
                    getLogger().info("Falling back to 'discordsrv link' console command for " + mcUuid);
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "discordsrv link " + mcUuid + " " + discordId);
                }

                Player online = Bukkit.getPlayer(mcUuid);
                if (online != null && online.isOnline()) {
                    online.sendMessage(color("&8[&aGrand Land&8] &a✔ Account linked to &9Discord (&f" + discordName
                        + "&9) &a& &6grandland.net&a! Your rank roles, My Dashboard, Reports & &e/ask &aare now unlocked."));
                    online.playSound(online.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.4f);
                }

                getLogger().info("Completed 1-click link: " + mcUuid + " <-> Discord " + discordId
                    + " (" + discordName + "), DiscordSRV=" + finalLinkedSrv
                    + (finalAlreadyLinked ? " (already linked)" : ""));
            });
        });

        sender.sendMessage("Queued link " + mcUuid + " <-> " + discordId);
        return true;
    }

    private void pruneExpiredLinkTokens() {
        File[] files = linkTokensDir.listFiles((d, name) -> name.endsWith(".json"));
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - (15 * 60 * 1000L);
        for (File f : files) {
            if (f.lastModified() < cutoff) f.delete();
        }
    }

    private void deleteLinkTokensForUuid(String uuidLower) {
        File[] files = linkTokensDir.listFiles((d, name) -> name.endsWith(".json"));
        if (files == null) return;
        for (File f : files) {
            try {
                String content = Files.readString(f.toPath(), StandardCharsets.UTF_8);
                if (content.contains(uuidLower)) f.delete();
            } catch (Exception ignored) {}
        }
    }

    private static String generateReportId() {
        return generateToken(10); // 20 hex chars = 80 bits of entropy
    }

    private static String generateToken(int byteLen) {
        byte[] bytes = new byte[byteLen];
        RNG.nextBytes(bytes);
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    private String fmtMoney(double amount) {
        if (Math.abs(amount - Math.rint(amount)) < 0.005) {
            return currencySymbol + String.format(Locale.US, "%,.0f", amount);
        }
        return currencySymbol + String.format(Locale.US, "%,.2f", amount);
    }

    private static String fmtInt(int n) {
        return String.format(Locale.US, "%,d", n);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static String safeStr(String s, String def) {
        return (s == null || s.isBlank()) ? def : s.trim();
    }

    private static String asStr(Object o, String def) {
        return o == null ? def : String.valueOf(o);
    }

    private static long asLong(Object o, long def) {
        if (o instanceof Number n) return n.longValue();
        try { return Long.parseLong(String.valueOf(o)); } catch (Exception e) { return def; }
    }

    private static double asDouble(Object o, double def) {
        if (o instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); } catch (Exception e) { return def; }
    }

    // ==================== Data Models ====================

    private static final class ReportEvent {
        long ts;
        String playerUuid;
        String playerName;
        String source;
        String action;
        String actor;
        String item;
        int qty;
        double delta;
        double gross;
        double tax;
        String details;
        boolean offline;
    }

    private static final class CategoryStat {
        final String source;
        int count;
        int items;
        double earned;
        double spent;
        double net;

        CategoryStat(String source) {
            this.source = source;
        }
    }

    private static final class ReportSnapshot {
        String id;
        String playerUuid;
        String playerName;
        long generatedAt;
        long periodStart;
        long periodEnd;
        int eventCount;
        int itemsMoved;
        double totalEarned;
        double totalSpent;
        double totalTax;
        double netDelta;
        Map<String, CategoryStat> bySource;
        List<ReportEvent> events;
    }

    private static final class LastReportMeta {
        String id;
        long generatedAt;
        int eventCount;
        double totalEarned;
        double totalSpent;
        double netDelta;
    }
}
