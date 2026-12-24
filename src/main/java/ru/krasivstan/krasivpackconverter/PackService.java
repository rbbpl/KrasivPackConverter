package ru.krasivstan.krasivpackconverter;

import com.viaversion.viaversion.api.Via;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.*;

final class PackService {
    private final JavaPlugin plugin;
    private final Set<UUID> sent = ConcurrentHashMap.newKeySet();
    private volatile Map<String, File> ready = new ConcurrentHashMap<>();
    private volatile String lastStatus = "Ещё не запускалась проверка.";

    PackService(JavaPlugin plugin) { this.plugin = plugin; }

    void reload() { sent.clear(); }

    void convertAsync() {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, this::convert);
    }

    void convert() {
        try {
            String url = plugin.getConfig().getString("source.url", "").trim();
            if (url.isEmpty() || url.contains("EXAMPLE")) throw new IOException("Укажи реальную Dropbox-ссылку в source.url.");
            File source = new File(plugin.getDataFolder(), "source.zip");
            download(url, source);
            validateAndPrepare(source);
            lastStatus = "Проверка завершена. Подготовлены версии: " + ready.keySet();
            plugin.getLogger().info(lastStatus);
        } catch (Exception ex) {
            lastStatus = "Ошибка: " + ex.getMessage();
            plugin.getLogger().severe(lastStatus);
        }
    }

    private void download(String link, File target) throws Exception {
        String direct = link.replace("dl=0", "dl=1");
        if (!direct.contains("dl=1")) direct += (direct.contains("?") ? "&" : "?") + "dl=1";
        HttpURLConnection c = (HttpURLConnection) new URL(direct).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        long max = plugin.getConfig().getLong("conversion.max-download-mb", 256) * 1024L * 1024L;
        try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(target)) {
            byte[] buf = new byte[8192]; long total = 0; int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > max) throw new IOException("Архив превышает лимит загрузки.");
                out.write(buf, 0, n);
            }
        } finally { c.disconnect(); }
    }

    private void validateAndPrepare(File source) throws Exception {
        File outDir = new File(plugin.getDataFolder(), plugin.getConfig().getString("conversion.output-directory", "converted"));
        Files.createDirectories(outDir.toPath());
        int maxEntry = plugin.getConfig().getInt("conversion.max-entry-mb", 64);
        long maxTotal = plugin.getConfig().getLong("conversion.max-total-unpacked-mb", 512) * 1024L * 1024L;
        long total = 0;
        boolean metaFound = false;
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(source)))) {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains("../") || name.equals(".."))
                    throw new IOException("Небезопасный путь в ZIP: " + name);
                if (e.isDirectory()) continue;
                if (name.equals("pack.mcmeta")) metaFound = true;
                long entryBytes = 0; byte[] b = new byte[8192]; int n;
                while ((n = zin.read(b)) != -1) {
                    entryBytes += n; total += n;
                    if (entryBytes > maxEntry * 1024L * 1024L) throw new IOException("Слишком большой файл: " + name);
                    if (total > maxTotal) throw new IOException("Распакованный архив превышает общий лимит.");
                }
            }
        }
        if (!metaFound) throw new IOException("В ZIP не найден pack.mcmeta в корне архива.");

        Map<String, File> generated = new LinkedHashMap<>();
        for (String version : plugin.getConfig().getStringList("conversion.supported-versions")) {
            File dest = new File(outDir, "pack-" + version + ".zip");
            Files.copy(source.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
            generated.put(version, dest);
        }
        ready = generated;
        plugin.getLogger().warning("Пока создана проверенная копия исходного ZIP для каждой версии. " +
                "Автоматические изменения форматов/шейдеров будут добавляться только по проверенным правилам.");
    }

    void sendForPlayer(Player player) {
        if (!Bukkit.isPrimaryThread()) {
            Bukkit.getScheduler().runTask(plugin, () -> sendForPlayer(player));
            return;
        }
        if (sent.contains(player.getUniqueId())) return;
        String version;
        try {
            int protocol = Via.getAPI().getPlayerVersion(player.getUniqueId());
            version = protocolToVersion(protocol);
        } catch (Throwable t) {
            version = plugin.getConfig().getString("conversion.fallback-version", "1.21.4");
        }
        File file = ready.get(version);
        if (file == null) file = ready.get(plugin.getConfig().getString("conversion.fallback-version", "1.21.4"));
        if (file == null || !file.isFile()) return;
        try {
            String sha1 = sha1(file);
            String url = "https://example.invalid/" + file.getName();
            // Local files cannot be sent directly: configure a public hosting URL in a later iteration.
            // This guard intentionally avoids sending a fake URL to clients.
            plugin.getLogger().warning("Пак для " + player.getName() + " подготовлен (" + version +
                    "), но для отправки нужен публичный URL хостинга ZIP.");
            sent.add(player.getUniqueId());
        } catch (Exception e) {
            plugin.getLogger().warning("Не удалось подготовить пак игроку " + player.getName() + ": " + e.getMessage());
        }
    }

    private String protocolToVersion(int p) {
        switch (p) {
            case 763: return "1.20.1";
            case 764: return "1.20.2";
            case 765: return "1.20.4";
            case 766: return "1.20.6";
            case 767: return "1.21.1";
            case 768: return "1.21.3";
            case 769: return "1.21.4";
            default: return plugin.getConfig().getString("conversion.fallback-version", "1.21.4");
        }
    }

    private String sha1(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[8192]; int n;
            while ((n = in.read(b)) != -1) md.update(b, 0, n);
        }
        StringBuilder s = new StringBuilder();
        for (byte x : md.digest()) s.append(String.format("%02x", x));
        return s.toString();
    }

    boolean hasSent(UUID id) { return sent.contains(id); }
    String status() { return lastStatus + " Готовых ZIP: " + ready.size(); }
    void shutdown() { sent.clear(); }
}
