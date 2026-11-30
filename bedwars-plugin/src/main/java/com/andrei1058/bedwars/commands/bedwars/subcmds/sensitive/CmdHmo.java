package com.andrei1058.bedwars.commands.bedwars.subcmds.sensitive;

import com.andrei1058.bedwars.BedWars;
import com.andrei1058.bedwars.api.arena.IArena;
import com.andrei1058.bedwars.api.command.ParentCommand;
import com.andrei1058.bedwars.api.command.SubCommand;
import com.andrei1058.bedwars.api.language.Language;
import com.andrei1058.bedwars.api.language.Messages;
import com.andrei1058.bedwars.arena.Arena;
import com.andrei1058.bedwars.configuration.Permissions;
import com.andrei1058.bedwars.hmo.HmoManager;
import com.andrei1058.bedwars.hmo.HmoMatchSession;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * /bw hmo 管理命令：实时控制局内消息记录与多维度自动计分。
 */
public class CmdHmo extends SubCommand {

    public CmdHmo(ParentCommand parent, String name) {
        super(parent, name);
        setPriority(26);
        showInList(true);
        setPermission(Permissions.PERMISSION_HMO_ADMIN);
        setDisplayInfo(new TextComponent(Language.getMsg(null, Messages.HMO_CMD_DISPLAY)
                .replace("{command}", getParent().getName())));
    }

    @Override
    public boolean execute(String[] args, CommandSender sender) {
        if (!hasPermission(sender)) return true;
        HmoManager manager = BedWars.getHmoManager();
        if (manager == null) return true;

        Player player = sender instanceof Player ? (Player) sender : null;
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            sendStatus(sender, player, manager);
            return true;
        }

        String action = args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "toggle": {
                Boolean target = parseToggleArg(args, !manager.isFeatureEnabled());
                if (target == null) {
                    sendUsage(sender, player);
                    return true;
                }
                manager.setFeatureEnabled(target);
                sendToggled(sender, player, "HMO", target);
                return true;
            }
            case "record": {
                Boolean target = parseToggleArg(args, !manager.isRecordingEnabled());
                if (target == null) {
                    sendUsage(sender, player);
                    return true;
                }
                manager.setRecordingEnabled(target);
                sendToggled(sender, player, "Record", target);
                return true;
            }
            case "score": {
                Boolean target = parseToggleArg(args, !manager.isScoringEnabled());
                if (target == null) {
                    sendUsage(sender, player);
                    return true;
                }
                manager.setScoringEnabled(target);
                sendToggled(sender, player, "Score", target);
                return true;
            }
            case "scores": {
                handleShowScores(sender, player, manager, args);
                return true;
            }
            case "reload": {
                manager.getConfig().reload();
                manager.refreshConfiguration();
                if (BedWars.configurationReloadService != null) {
                    BedWars.configurationReloadService.syncManagedConfig("hmo.yml", manager.getConfig());
                }
                sender.sendMessage(Language.getMsg(player, Messages.HMO_CMD_RELOADED));
                return true;
            }
            default:
                sendUsage(sender, player);
                return true;
        }
    }

    private void sendStatus(CommandSender sender, Player player, HmoManager manager) {
        String msg = Language.getMsg(player, Messages.HMO_CMD_STATUS)
                .replace("{enabled}", formatBool(manager.isFeatureEnabled()))
                .replace("{record}", formatBool(manager.isRecordingEnabled()))
                .replace("{score}", formatBool(manager.isScoringEnabled()))
                .replace("{sessions}", String.valueOf(manager.getActiveSessionCount()));
        sender.sendMessage(msg);
    }

    private void sendToggled(CommandSender sender, Player player, String target, boolean state) {
        String msg = Language.getMsg(player, Messages.HMO_CMD_TOGGLED)
                .replace("{target}", target)
                .replace("{state}", formatBool(state));
        sender.sendMessage(msg);
    }

    private void sendUsage(CommandSender sender, Player player) {
        sender.sendMessage(Language.getMsg(player, Messages.HMO_CMD_USAGE)
                .replace("{command}", getParent().getName()));
    }

    private void handleShowScores(CommandSender sender, Player player, HmoManager manager, String[] args) {
        IArena arena = null;
        if (args.length >= 2) {
            arena = Arena.getArenaByName(args[1]);
        } else if (player != null) {
            arena = Arena.getArenaByPlayer(player);
        }

        HmoMatchSession session = manager.getSession(arena);
        if (session == null || session.getSortedTeamScores().isEmpty()) {
            sender.sendMessage(Language.getMsg(player, Messages.HMO_CMD_NO_SESSION));
            return;
        }
        manager.sendScoreSummary(sender, arena, session.getSortedTeamScores());
    }

    private static Boolean parseToggleArg(String[] args, boolean defaultToggle) {
        if (args.length < 2) return defaultToggle;
        String val = args[1].toLowerCase(Locale.ROOT);
        if (val.equals("on") || val.equals("true") || val.equals("enable") || val.equals("1")) {
            return Boolean.TRUE;
        }
        if (val.equals("off") || val.equals("false") || val.equals("disable") || val.equals("0")) {
            return Boolean.FALSE;
        }
        return null;
    }

    private static String formatBool(boolean value) {
        return value ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF";
    }

    @Override
    public List<String> getTabComplete() {
        return Arrays.asList("status", "toggle", "record", "score", "scores", "reload");
    }

    @Override
    public boolean canSee(CommandSender s, com.andrei1058.bedwars.api.BedWars api) {
        return hasPermission(s);
    }
}
