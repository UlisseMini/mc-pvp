package practice.bridge;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.event.ClickEvent;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChatStyle;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.IChatComponent;
import practice.api.Frame;

/** Read-only in-game HUD and match-end stopping helper for the local mc-break daemon. */
final class BreakGuard {
    private static final Pattern MMC_RESULT = Pattern.compile("^Winner: [A-Za-z0-9_]{1,16}\\s*[▏|]\\s*Loser: [A-Za-z0-9_]{1,16}$");
    private static final Pattern LAB_RESULT = Pattern.compile("^Finished m[0-9]+ \\[.*");
    private static final Pattern PLAYER_CHAT = Pattern.compile("^(?:<[^>]+>|(?:\\[[^\\]]+\\]\\s*)*[A-Za-z0-9_]{1,16}):\\s+.*");
    private static final long POLL_NS = 1_000_000_000L;
    private static final long STALE_MS = 15_000L;
    private static final long MATCH_END_DEBOUNCE_NS = 15_000_000_000L;
    private static final long SHUTDOWN_DELAY_NS = 3_000_000_000L;

    private final Path statePath;
    private final Path requestPath;
    private final Gson gson = new Gson();
    private long lastPollNs;
    private FileTime lastModified;
    private String phase = "";
    private double playedSec;
    private double warningRemainingSec;
    private long stateUpdatedMs;
    private boolean warnedInChat;
    private boolean armedAfterMatch;
    private long lastMatchPromptNs;
    private long shutdownAtNs;

    BreakGuard() {
        Path dir = Paths.get(System.getProperty("user.home"), "Library", "Application Support", "mc-break");
        this.statePath = dir.resolve("state.json");
        this.requestPath = dir.resolve("request-break");
    }

    static boolean isMatchEnd(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        String line = raw.replaceAll("(?i)§[0-9A-FK-OR]", "").trim();
        if (line.isEmpty()) return false;
        if (MMC_RESULT.matcher(line).matches() || LAB_RESULT.matcher(line).matches()) return true;
        // Never trigger on ordinary player chat (e.g., "[MVP+] Player: Reward Summary").
        if (PLAYER_CHAT.matcher(line).matches()) return false;
        if (line.equals("Reward Summary")
                || line.equals("Match Results (Click to view)")
                || line.equals("Inventories (click to view):")
                || line.equals("VICTORY!")
                || line.equals("GAME OVER!")
                || line.equals("DEFEAT!")
                || line.equals("You have been eliminated!")
                || line.equals("Match ended")
                || line.equals("Play Again?")) {
            return true;
        }
        return line.startsWith("1st Killer - ")
                || line.startsWith("1st Place - ")
                || line.startsWith("Winner - ")
                || line.startsWith("Winners - ")
                || line.contains("Want to play again?");
    }

    void tick(Minecraft mc, boolean offline) {
        if (offline || BotRuntime.enabled()) return;
        long nowNs = System.nanoTime();
        if (shutdownAtNs != 0 && nowNs >= shutdownAtNs) {
            shutdownAtNs = 0;
            armedAfterMatch = false;
            requestBreakAndQuit(mc);
            return;
        }
        if (nowNs - lastPollNs < POLL_NS) return;
        lastPollNs = nowNs;
        refreshState();
        if (isWarningActive() && !warnedInChat && mc.field_71439_g != null) {
            warnedInChat = true;
            ChatComponentText msg = new ChatComponentText("§e[Break] §f45m reached (" + fmt(warningRemainingSec) + " left). ");
            msg.func_150257_a(button("[Stop after this game]", EnumChatFormatting.AQUA, "/p break after"));
            msg.func_150257_a(new ChatComponentText("  "));
            msg.func_150257_a(button("[Take 15m break now]", EnumChatFormatting.RED, "/p break now"));
            mc.field_71439_g.func_145747_a(msg);
            mc.field_71439_g.func_85030_a("random.orb", 0.45f, 1.0f);
        } else if (!isWarningActive()) {
            warnedInChat = false;
        }
    }

    void chat(Minecraft mc, String raw) {
        if (BotRuntime.enabled() || mc.field_71439_g == null) return;
        if (!isMatchEnd(raw)) return;
        long nowNs = System.nanoTime();
        if (armedAfterMatch && shutdownAtNs == 0) {
            shutdownAtNs = nowNs + SHUTDOWN_DELAY_NS;
            ChatComponentText msg = new ChatComponentText("§b[Break] §fMatch ended — closing in 3s for your 15-min break. ");
            msg.func_150257_a(button("[Cancel]", EnumChatFormatting.GRAY, "/p break cancel"));
            mc.field_71439_g.func_145747_a(msg);
            mc.field_71439_g.func_85030_a("random.orb", 0.55f, 1.25f);
            return;
        }
        if (isWarningActive() && nowNs - lastMatchPromptNs >= MATCH_END_DEBOUNCE_NS) {
            lastMatchPromptNs = nowNs;
            ChatComponentText msg = new ChatComponentText("§e[Break] §fMatch ended (" + fmt(warningRemainingSec) + " left before forced break)  ");
            msg.func_150257_a(button("[Take 15m break now]", EnumChatFormatting.RED, "/p break now"));
            mc.field_71439_g.func_145747_a(msg);
            mc.field_71439_g.func_85030_a("random.orb", 0.4f, 0.9f);
        }
    }

    Frame hud(Frame base) {
        boolean warning = isWarningActive();
        if (!warning && !armedAfterMatch && shutdownAtNs == 0) return base;
        String text;
        int color;
        if (shutdownAtNs != 0) {
            int sec = Math.max(1, (int) Math.ceil((shutdownAtNs - System.nanoTime()) / 1_000_000_000.0));
            text = "Match ended · 15m break in " + sec + "s (/p break cancel)";
            color = 0xFFFF8A65;
        } else if (armedAfterMatch) {
            text = warning
                    ? "Break armed · stops after game (" + fmt(warningRemainingSec) + " max)"
                    : "Break armed · stops after this game";
            color = 0xFF74E6A6;
        } else {
            text = "Break in " + fmt(warningRemainingSec) + "  (/p break)";
            color = warningRemainingSec <= 60 ? 0xFFFF6E6E
                    : warningRemainingSec <= 300 ? 0xFFFFCA6B
                    : 0xFFE8EEF2;
        }
        List<Frame.Line> lines = new ArrayList<>(base.lines);
        lines.add(new Frame.Line(text, 6, 6, color, false));
        return new Frame(base.holdSprint, lines, base.edgeColor, base.edgeWidth, base.rectangles);
    }

    String command(Minecraft mc, String[] args) {
        refreshState();
        String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "toggle";
        switch (sub) {
            case "after":
                armedAfterMatch = true;
                shutdownAtNs = 0;
                return "Armed — Minecraft will close 3s after this game ends for a 15-minute break.";
            case "cancel":
            case "off":
                armedAfterMatch = false;
                shutdownAtNs = 0;
                return isWarningActive()
                        ? "Auto-close cancelled (forced break still in " + fmt(warningRemainingSec) + ")."
                        : "Auto-close cancelled.";
            case "now":
                armedAfterMatch = false;
                shutdownAtNs = 0;
                requestBreakAndQuit(mc);
                return "Starting 15-minute break now...";
            case "status":
                if (System.currentTimeMillis() - stateUpdatedMs > STALE_MS) {
                    return "Break daemon status unavailable (check mc-break LaunchAgent).";
                }
                if (isWarningActive()) {
                    return "Warning window · played " + fmt(playedSec) + " · forced 15m break in " + fmt(warningRemainingSec)
                            + (armedAfterMatch ? " · armed after game" : "");
                }
                return "Playing · " + fmt(playedSec) + " / 45:00 before warning window"
                        + (armedAfterMatch ? " · armed after game" : "");
            default:
                armedAfterMatch = !armedAfterMatch;
                shutdownAtNs = 0;
                return armedAfterMatch
                        ? "Armed — Minecraft will close 3s after this game ends for a 15-minute break."
                        : "Auto-close cancelled.";
        }
    }

    private void requestBreakAndQuit(Minecraft mc) {
        try {
            Files.createDirectories(requestPath.getParent());
            Files.write(requestPath, ("break " + System.currentTimeMillis() + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
        mc.func_71400_g();
    }

    private boolean isWarningActive() {
        return "warning".equals(phase) && System.currentTimeMillis() - stateUpdatedMs <= STALE_MS;
    }

    @SuppressWarnings("unchecked")
    private void refreshState() {
        try {
            if (!Files.isRegularFile(statePath)) return;
            FileTime mod = Files.getLastModifiedTime(statePath);
            if (mod.equals(lastModified)) return;
            lastModified = mod;
            String json = new String(Files.readAllBytes(statePath), StandardCharsets.UTF_8);
            Map<String, Object> map = gson.fromJson(json, Map.class);
            if (map == null) return;
            phase = String.valueOf(map.get("phase"));
            playedSec = num(map.get("played_sec"));
            warningRemainingSec = num(map.get("warning_remaining_sec"));
            stateUpdatedMs = (long) (num(map.get("updated_at")) * 1000.0);
        } catch (Exception ignored) {
        }
    }

    private static double num(Object v) { return v instanceof Number ? ((Number) v).doubleValue() : 0.0; }

    private static String fmt(double sec) {
        int s = Math.max(0, (int) Math.round(sec));
        return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    private static IChatComponent button(String label, EnumChatFormatting color, String cmd) {
        return new ChatComponentText(label).func_150255_a(new ChatStyle()
                .func_150238_a(color)
                .func_150241_a(new ClickEvent(ClickEvent.Action.RUN_COMMAND, cmd)));
    }
}
