package com.hospital.spd.system.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

@Component
public class InsuranceDirectorySource implements InsuranceSyncSource {
    private static final Pattern DATE = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})(?!\\d)");
    private final Path root;

    public InsuranceDirectorySource(@Value("${spd.insurance.sync-root:D:/SPD/data/insurance}") String path) {
        root = Path.of(path).toAbsolutePath().normalize();
    }

    public String rootDirectory() { return root.toString(); }

    static void validateFolder(String folder) {
        if (folder == null || folder.length() > 160 || (!folder.isEmpty() && !folder.matches("[\\p{L}0-9_-]+")))
            throw new IllegalArgumentException("子目录只能填写一级目录名，支持中文、字母、数字、短横线和下划线");
    }

    public Optional<Input> latest(String folder, LocalDate today) throws IOException {
        validateFolder(folder);
        Path dir = root.resolve(folder);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) || !dir.toRealPath().startsWith(root.toRealPath()))
            throw new IllegalArgumentException("同步目录不存在或不可访问，请核对服务器路径和读取权限");
        LocalDate newest = null;
        Path chosen = null;
        boolean tie = false;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir)) {
            for (Path path : files) {
                String name = path.getFileName().toString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(".xlsx") || name.startsWith("~$") || name.startsWith(".")) continue;
                if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)) continue;
                var match = DATE.matcher(name);
                if (!match.find()) throw new IllegalArgumentException("文件名必须以官方维护日期开头，如 2026-01-15_医保分类.xlsx");
                LocalDate date;
                try { date = LocalDate.parse(match.group(1)); }
                catch (DateTimeParseException e) { throw new IllegalArgumentException("文件名中的官方维护日期无效"); }
                if (date.isAfter(today)) throw new IllegalArgumentException("文件名中的官方维护日期晚于今天");
                if (newest == null || date.isAfter(newest)) {
                    newest = date;
                    chosen = path;
                    tie = false;
                } else if (date.equals(newest)) tie = true;
            }
        }
        if (chosen == null) return Optional.empty();
        if (tie) throw new IllegalArgumentException("最新日期存在多个文件，请只保留一个已核实版本");
        String name = chosen.getFileName().toString();
        if (name.length()>200) throw new IllegalArgumentException("文件名不能超过200字");
        var modified = Files.getLastModifiedTime(chosen);
        try (var stream = Files.newInputStream(chosen, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(20_000_001);
            if (bytes.length == 0 || bytes.length > 20_000_000) throw new IllegalArgumentException("请选择20MB以内的非空工作簿");
            if (!modified.equals(Files.getLastModifiedTime(chosen)) || Files.size(chosen) != bytes.length)
                throw new IllegalArgumentException("工作簿仍在写入，请稍后重试");
            return Optional.of(new Input(name,newest,bytes));
        }
    }
}
