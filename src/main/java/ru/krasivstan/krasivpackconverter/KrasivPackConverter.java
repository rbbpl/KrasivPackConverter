package ru.krasivstan.krasivpackconverter;

import com.viaversion.viaversion.api.Via;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.UUID;

public final class KrasivPackConverter extends JavaPlugin {
    private PackService packService;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.packService = new PackService(this);
        getCommand("krasivpackconverter").setExecutor((sender, command, label, args) -> {
            if (!sender.hasPermission("krasivpackconverter.admin")) {
                sender.sendMessage("§cНедостаточно прав.");
                return true;
            }
            if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
                sender.sendMessage(packService.status());
                return true;
            }
            if (args[0].equalsIgnoreCase("reload")) {
                reloadConfig();
                packService.reload();
                sender.sendMessage("§aКонфигурация перезагружена.");
                return true;
            }
            if (args[0].equalsIgnoreCase("convert")) {
                sender.sendMessage("§eЗапущена проверка и подготовка ресурс-пака. Смотри консоль.");
                packService.convertAsync();
                return true;
            }
            sender.sendMessage("§eИспользование: /kpc <convert|status|reload>");
            return true;
        });

        Bukkit.getScheduler().runTaskAsynchronously(this, packService::convert);
        long delay = Math.max(1L, getConfig().getLong("dispatch.delay-ticks", 40L));
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (!packService.hasSent(player.getUniqueId())) {
                    packService.sendForPlayer(player);
                }
            }
        }, delay, 20L);
        getLogger().info("KrasivPackConverter включён. Автоконвертация запущена.");
    }

    @Override
    public void onDisable() {
        if (packService != null) packService.shutdown();
    }
}
