package com.dragonboss.plugin;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

public class DragonBossPlugin extends JavaPlugin {

    private BossFightManager fightManager;

    @Override
    public void onEnable() {
        this.fightManager = new BossFightManager(this);
        this.fightManager.startTasks();
        getLogger().info("DragonBossPlugin 1.21.11 enabled.");
    }

    @Override
    public void onDisable() {
        if (this.fightManager != null) {
            this.fightManager.cleanupAll(true);
        }
        getLogger().info("DragonBossPlugin disabled.");
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender,
                             @NotNull Command command,
                             @NotNull String label,
                             @NotNull String[] args) {
        if (!command.getName().equalsIgnoreCase("dragonboss")) {
            return false;
        }
        if (!sender.hasPermission("dragonboss.admin")) {
            sender.sendMessage("§cNo permission.");
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage("§eUsage: /dragonboss <spawn|stop>");
            return true;
        }

        if (args[0].equalsIgnoreCase("spawn")) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("§cPlayers only.");
                return true;
            }
            fightManager.spawnBoss(player.getLocation());
            player.sendMessage("§5Spawned the 2,500 HP Dragon Boss.");
            return true;
        }

        if (args[0].equalsIgnoreCase("stop")) {
            fightManager.cleanupAll(true);
            sender.sendMessage("§aStopped active Dragon Boss fight and cleaned up.");
            return true;
        }

        return false;
    }
}
