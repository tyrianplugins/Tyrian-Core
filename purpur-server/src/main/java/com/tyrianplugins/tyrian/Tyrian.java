package com.tyrianplugins.tyrian;

import com.mojang.logging.LogUtils;
import com.tyrianplugins.tyrian.antibot.JoinGate;
import com.tyrianplugins.tyrian.antibot.MovementCheck;
import com.tyrianplugins.tyrian.antibot.SpamGuard;
import com.tyrianplugins.tyrian.backup.Backups;
import com.tyrianplugins.tyrian.budly.BuDly;
import com.tyrianplugins.tyrian.budly.BuDlyCommand;
import com.tyrianplugins.tyrian.budly.Engine;
import com.tyrianplugins.tyrian.combat.CombatListener;
import com.tyrianplugins.tyrian.combat.LegacyCombat;
import com.tyrianplugins.tyrian.command.TyrianCommand;
import com.tyrianplugins.tyrian.gameplay.CombatTag;
import com.tyrianplugins.tyrian.gameplay.GameplayListener;
import com.tyrianplugins.tyrian.grief.BlockLog;
import com.tyrianplugins.tyrian.grief.GriefGuard;
import com.tyrianplugins.tyrian.perf.FpsMode;
import com.tyrianplugins.tyrian.perf.IdleMobs;
import com.tyrianplugins.tyrian.perf.LoadGovernor;
import com.tyrianplugins.tyrian.perf.Memory;
import com.tyrianplugins.tyrian.perf.SensingThrottle;
import com.tyrianplugins.tyrian.qol.QolListener;
import com.tyrianplugins.tyrian.qol.Trees;
import com.tyrianplugins.tyrian.security.Alerts;
import com.tyrianplugins.tyrian.security.ApprovedOperators;
import com.tyrianplugins.tyrian.security.Containment;
import com.tyrianplugins.tyrian.security.Firewall;
import com.tyrianplugins.tyrian.security.IpPrivacy;
import com.tyrianplugins.tyrian.security.OpGuard;
import com.tyrianplugins.tyrian.security.PluginScanner;
import com.tyrianplugins.tyrian.staff.DupeWatch;
import com.tyrianplugins.tyrian.staff.StaffLog;
import org.bukkit.Bukkit;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.PluginManager;
import org.slf4j.Logger;

/** Entry point. {@link #start()} runs after Purpur registered its commands, on startup and on /reload. */
public final class Tyrian {

    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static LoadGovernor governor;
    private static FpsMode fpsMode;
    private static final StaffLog STAFF_LOG = new StaffLog();
    private static BlockLog blockLog;
    private static MovementCheck movementCheck;
    private static JoinGate joinGate;
    private static BuDly budly;
    private static Backups backups;

    private Tyrian() {
    }

    public static void start() {
        TyrianConfig.load();
        applyConfig();
        ApprovedOperators.prepare();

        Bukkit.getServer().getCommandMap().register("tyrian", "tyrian", new TyrianCommand());

        // /reload runs this again, so drop whatever an earlier run registered.
        HandlerList.unregisterAll(TyrianPlugin.INSTANCE);
        Bukkit.getScheduler().cancelTasks(TyrianPlugin.INSTANCE);

        Bukkit.getScheduler().runTask(TyrianPlugin.INSTANCE, ApprovedOperators::load); // first task, so it runs before any plugin task
        final CombatTag combatTag = new CombatTag();
        Containment.start();
        if (blockLog == null) {
            blockLog = new BlockLog();
            blockLog.loadFiles();
            movementCheck = new MovementCheck();
            joinGate = new JoinGate(movementCheck);
            joinGate.listen();
            backups = new Backups();
        }
        final PluginManager plugins = Bukkit.getPluginManager();
        plugins.registerEvents(new CombatListener(), TyrianPlugin.INSTANCE);
        plugins.registerEvents(new GameplayListener(), TyrianPlugin.INSTANCE);
        plugins.registerEvents(combatTag, TyrianPlugin.INSTANCE);
        plugins.registerEvents(new QolListener(), TyrianPlugin.INSTANCE);
        plugins.registerEvents(joinGate, TyrianPlugin.INSTANCE);
        plugins.registerEvents(movementCheck, TyrianPlugin.INSTANCE);
        plugins.registerEvents(new SpamGuard(), TyrianPlugin.INSTANCE);
        budly = new BuDly();
        budly.start();
        plugins.registerEvents(new Engine(), TyrianPlugin.INSTANCE);
        Bukkit.getServer().getCommandMap().register("tyrian", new BuDlyCommand(budly));
        plugins.registerEvents(budly, TyrianPlugin.INSTANCE);
        Bukkit.getScheduler().runTaskTimer(TyrianPlugin.INSTANCE, budly, 1L, 1L);
        Bukkit.getScheduler().runTaskTimer(TyrianPlugin.INSTANCE, backups, 1200L, 1200L);
        plugins.registerEvents(new GriefGuard(blockLog), TyrianPlugin.INSTANCE);
        if (fpsMode != null) {
            fpsMode.showAll();
        }
        fpsMode = new FpsMode();
        Bukkit.getServer().getCommandMap().register("tyrian", fpsMode);
        plugins.registerEvents(fpsMode, TyrianPlugin.INSTANCE);
        Bukkit.getScheduler().runTaskTimer(TyrianPlugin.INSTANCE, fpsMode, 20L, 20L);
        plugins.registerEvents(STAFF_LOG, TyrianPlugin.INSTANCE);
        final DupeWatch dupeWatch = new DupeWatch();
        dupeWatch.start();
        plugins.registerEvents(dupeWatch, TyrianPlugin.INSTANCE);
        Bukkit.getScheduler().runTaskTimer(TyrianPlugin.INSTANCE, dupeWatch, 100L, 100L);
        plugins.registerEvents(new Trees(), TyrianPlugin.INSTANCE);

        if (governor != null) {
            governor.restoreAll();
        }
        governor = new LoadGovernor();
        Bukkit.getScheduler().runTaskTimer(TyrianPlugin.INSTANCE, governor, 600L, 100L);
        Bukkit.getScheduler().runTaskTimer(TyrianPlugin.INSTANCE, combatTag, 20L, 20L);
        Bukkit.getScheduler().runTaskTimer(TyrianPlugin.INSTANCE, ApprovedOperators::sweep, 100L, 100L);
        Bukkit.getScheduler().runTaskTimer(TyrianPlugin.INSTANCE, () -> {
            blockLog.flush(false);
            movementCheck.save(false);
            STAFF_LOG.flush(false);
            Firewall.save(false);
        }, 100L, 100L);
        Bukkit.getScheduler().runTaskTimer(TyrianPlugin.INSTANCE, movementCheck, 5L, 5L);
        Bukkit.getScheduler().runTaskTimer(TyrianPlugin.INSTANCE, () -> joinGate.tick(System.currentTimeMillis()), 20L, 20L);

        Memory.logAdvice();
        Bukkit.getOnlinePlayers().forEach(CombatListener::refresh);
        LOGGER.info("Tyrian ready. 1.8 combat: {}, load governor: {}, op guard: {}",
            LegacyCombat.enabled() ? "on" : "off", TyrianConfig.bool("performance.load-governor.enabled") ? "on" : "off", OpGuard.mode());
    }

    /** Re-reads tyrian.yml. Returns false if the file has a syntax error. */
    public static boolean reload() {
        if (!TyrianConfig.load()) {
            return false;
        }
        applyConfig();
        ApprovedOperators.load();
        if (governor != null) {
            governor.reload();
        }
        Bukkit.getOnlinePlayers().forEach(CombatListener::refresh);
        return true;
    }

    public static void applyConfig() {
        LegacyCombat.reload();
        SensingThrottle.interval = TyrianConfig.integer("performance.idle-mob-sight-interval", 1, 20);
        OpGuard.reload();
        Messages.reload();
        JoinGate.reload();
        MovementCheck.reload();
        SpamGuard.reload();
        BuDly.reload();
        Alerts.reload();
        Containment.reload();
        Firewall.reload();
        IpPrivacy.reload();
        StaffLog.reload();
        DupeWatch.reload();
        PluginScanner.reload();
        IdleMobs.reload();
        FpsMode.reload();
        GriefGuard.reload();
        CombatTag.reload();
        GameplayListener.reload();
        QolListener.reload();
        Trees.reload();
    }

    /** Hook in the server's shutdown. */
    public static void stop() {
        if (blockLog != null) {
            blockLog.flush(true);
            movementCheck.save(true);
            STAFF_LOG.flush(true);
            Firewall.save(true);
            budly.flush(true);
            backups.stop();
        }
    }

    public static Backups backups() {
        return backups;
    }

    public static JoinGate joinGate() {
        return joinGate;
    }

    public static BlockLog blockLog() {
        return blockLog;
    }

    public static LoadGovernor governor() {
        return governor;
    }
}
