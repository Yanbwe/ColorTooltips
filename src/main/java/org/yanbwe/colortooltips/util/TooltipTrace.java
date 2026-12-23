package org.yanbwe.colortooltips.util;

import net.minecraft.Util;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * 提示框渲染诊断追踪（临时排查工具）。
 * <p>
 * 仅当存在标记文件 {@code config/colortooltips/trace.flag} 时启用；否则所有方法
 * 在第一次调用后即直接返回，正常游玩无 I/O 开销。启用后把每帧的渲染/判定事件
 * 追加写入 {@code logs/colortooltips-trace.txt}，用于定位"提示框闪一下即消失"类
 * 时序问题（例如 Patchouli 手册一帧内多次渲染提示框的场景）。
 * <p>
 * 排查结束后可整体删除本文件及其调用点。
 */
public final class TooltipTrace {

    private static final String FLAG_FILE = "trace.flag";
    private static final String OUT_FILE = "colortooltips-trace.txt";
    /** 每次落盘的行数阈值，避免逐行 flush 拖慢帧率 */
    private static final int FLUSH_EVERY = 200;

    private static boolean initialized = false;
    private static boolean enabled = false;
    private static BufferedWriter writer;
    private static int pendingLines = 0;
    private static long frame;

    private TooltipTrace() {}

    /** @return 追踪是否已启用（未初始化时先探测标记文件） */
    public static boolean isEnabled() {
        if (!initialized) {
            initialized = true;
            try {
                Path configDir = FMLPaths.CONFIGDIR.get().resolve("colortooltips");
                enabled = Files.isRegularFile(configDir.resolve(FLAG_FILE));
                if (enabled) {
                    Path out = FMLPaths.GAMEDIR.get().resolve("logs").resolve(OUT_FILE);
                    Files.createDirectories(out.getParent());
                    writer = Files.newBufferedWriter(out, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
                    log("=== ColorTooltips trace start ===");
                }
            } catch (Exception e) {
                enabled = false;
            }
        }
        return enabled;
    }

    /** 标记一个新帧（由 ScreenEvent.Render.Post 调用）。 */
    public static void frame() {
        if (!isEnabled()) return;
        frame++;
        log("FRAME " + frame + " t=" + Util.getMillis());
    }

    public static void log(String message) {
        if (!isEnabled()) return;
        try {
            writer.write("[" + Util.getMillis() + "] " + message);
            writer.newLine();
            if (++pendingLines >= FLUSH_EVERY) {
                pendingLines = 0;
                writer.flush();
            }
        } catch (IOException ignored) {
            // 诊断工具不干扰游戏：写失败即放弃
        }
    }

    /** 便捷格式化：{@code key(a, b, c)} */
    public static String fmt(Object... parts) {
        StringBuilder sb = new StringBuilder(64);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(parts[i]);
        }
        return sb.toString();
    }
}
