package com.andrei1058.bedwars.support.version.v1_8_R3;

import com.andrei1058.bedwars.api.arena.GameState;
import com.andrei1058.bedwars.api.arena.IArena;
import com.andrei1058.bedwars.api.arena.team.ITeam;
import net.minecraft.server.v1_8_R3.AxisAlignedBB;
import net.minecraft.server.v1_8_R3.DamageSource;
import net.minecraft.server.v1_8_R3.EntityComplexPart;
import net.minecraft.server.v1_8_R3.EntityEnderDragon;
import net.minecraft.server.v1_8_R3.EntityPlayer;
import net.minecraft.server.v1_8_R3.MathHelper;
import net.minecraft.server.v1_8_R3.World;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.craftbukkit.v1_8_R3.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityTargetEvent;

import java.util.ArrayList;
import java.util.List;

public class BedWarsDragon extends EntityEnderDragon {

    private final ITeam ownerTeam;
    private final IArena arena;
    private boolean orbiting;
    private int orbitTicks;
    private double orbitX;
    private double orbitY;
    private double orbitZ;

    public BedWarsDragon(World world, ITeam ownerTeam) {
        super(world);
        this.ownerTeam = ownerTeam;
        this.arena = ownerTeam.getArena();
    }

    public ITeam getOwnerTeam() {
        return ownerTeam;
    }

    boolean isValidTarget(Player player) {
        if (player == null || !player.isOnline() || player.isDead() || player.getHealth() <= 0
                || !player.getWorld().equals(arena.getWorld()) || !arena.isPlayer(player)
                || arena.isSpectator(player) || player.getGameMode() == GameMode.SPECTATOR
                || arena.isReSpawning(player)) return false;
        ITeam team = arena.getTeam(player);
        return team != null && !team.equals(ownerTeam);
    }

    Player findTarget() {
        Player nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (Player player : arena.getPlayers()) {
            if (!isValidTarget(player)) continue;
            EntityPlayer handle = ((CraftPlayer) player).getHandle();
            double dx = handle.locX - locX, dy = handle.locY - locY, dz = handle.locZ - locZ;
            double distance = dx * dx + dy * dy + dz * dz;
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = player;
            }
        }
        return nearest;
    }

    private boolean hasValidTarget() {
        return target instanceof EntityPlayer && isValidTarget(((EntityPlayer) target).getBukkitEntity());
    }

    private void acquireTarget() {
        Player candidate = findTarget();
        if (candidate == null) {
            target = null;
            return;
        }
        EntityTargetEvent event = new EntityTargetEvent(getBukkitEntity(), candidate, EntityTargetEvent.TargetReason.RANDOM_TARGET);
        Bukkit.getPluginManager().callEvent(event);
        if (!event.isCancelled() && event.getTarget() instanceof Player && isValidTarget((Player) event.getTarget())) {
            target = ((CraftPlayer) event.getTarget()).getHandle();
            a = target.locX;
            b = target.locY;
            c = target.locZ;
        } else {
            target = null;
        }
    }

    // 贴脸或受击后清空目标并飞往旁观点，到达后再发起下一次俯冲。
    private void enterOrbit() {
        Location point = arena.getSpectatorLocation() != null ? arena.getSpectatorLocation() : arena.getWaitingLocation();
        if (point != null) {
            orbitX = point.getX();
            orbitY = point.getY();
            orbitZ = point.getZ();
            double dx = orbitX - locX, dy = orbitY - locY, dz = orbitZ - locZ;
            if (dx * dx + dy * dy + dz * dz < 256.0D) {
                orbitY = Math.min(240.0D, Math.max(orbitY, locY) + 16.0D);
            }
        } else {
            orbitX = locX;
            orbitY = Math.min(240.0D, locY + 16.0D);
            orbitZ = locZ;
        }
        orbiting = true;
        orbitTicks = 0;
        target = null;
        a = orbitX;
        b = orbitY;
        c = orbitZ;
    }

    // 屏蔽其他末影龙翅膀和实体碰撞施加的外部推力，避免双龙重合时互相击飞或产生 NaN 速度。
    @Override
    public void g(double d0, double d1, double d2) {
    }

    @Override
    public boolean a(EntityComplexPart part, DamageSource source, float damage) {
        boolean damaged = super.a(part, source, damage);
        if (!orbiting) {
            enterOrbit();
        }
        return damaged;
    }

    @Override
    public void m() {
        if (arena.getStatus() != GameState.playing) {
            getBukkitEntity().remove();
            return;
        }
        EntityPlayer chaseTarget = null;
        if (orbiting) {
            orbitTicks++;
            target = null;
            a = orbitX;
            b = orbitY;
            c = orbitZ;
            double dx = orbitX - locX, dy = orbitY - locY, dz = orbitZ - locZ;
            // 到达旁观点（或超时兜底）后再重新锁定敌方玩家俯冲。
            if (dx * dx + dy * dy + dz * dz < 144.0D || orbitTicks > 160) {
                orbiting = false;
                acquireTarget();
                if (target == null) {
                    enterOrbit();
                } else {
                    chaseTarget = (EntityPlayer) target;
                }
            }
        } else {
            if (!hasValidTarget()) {
                acquireTarget();
            }
            if (target == null) {
                enterOrbit();
            } else {
                chaseTarget = (EntityPlayer) target;
            }
        }

        super.m();

        if (orbiting) {
            target = null;
            a = orbitX;
            b = orbitY;
            c = orbitZ;
        } else {
            if (!hasValidTarget()) {
                target = null;
            }
            // 等龙真正贴近并完成本 tick 撞击判定后再拉起，避免提前 10 格抬头从头顶飞过。
            if (chaseTarget != null) {
                double dx = chaseTarget.locX - locX, dy = chaseTarget.locY - locY, dz = chaseTarget.locZ - locZ;
                if (dx * dx + dy * dy + dz * dz < 36.0D) {
                    enterOrbit();
                }
            }
        }
        if (world.isClientSide || !isAlive() || getHealth() <= 0 || ce()
                || !world.getGameRules().getBoolean("mobGriefing")) {
            return;
        }

        List<Block> blocks = findProtectedBlocks();
        if (blocks == null) {
            return;
        }

        EntityExplodeEvent event = new EntityExplodeEvent(getBukkitEntity(), getBukkitEntity().getLocation(), blocks, 0F);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return;
        }

        for (Block block : event.blockList()) {
            Material type = block.getType();
            if (type != Material.AIR && type != Material.BEDROCK && type != Material.BARRIER && type != Material.COMMAND) {
                block.setType(Material.AIR);
            }
        }
    }

    private List<Block> findProtectedBlocks() {
        AxisAlignedBB head = bn.getBoundingBox();
        int headMinX = MathHelper.floor(head.a);
        int headMinY = MathHelper.floor(head.b);
        int headMinZ = MathHelper.floor(head.c);
        int headMaxX = MathHelper.floor(head.d);
        int headMaxY = MathHelper.floor(head.e);
        int headMaxZ = MathHelper.floor(head.f);
        org.bukkit.World bukkitWorld = world.getWorld();
        List<Block> blocks = null;

        for (int x = headMinX; x <= headMaxX; x++) {
            for (int y = headMinY; y <= headMaxY; y++) {
                for (int z = headMinZ; z <= headMaxZ; z++) {
                    Block block = bukkitWorld.getBlockAt(x, y, z);
                    Material type = block.getType();
                    if (type == Material.OBSIDIAN || type == Material.ENDER_STONE) {
                        if (blocks == null) {
                            blocks = new ArrayList<>();
                        }
                        blocks.add(block);
                    }
                }
            }
        }

        AxisAlignedBB body = bo.getBoundingBox();
        int bodyMinX = MathHelper.floor(body.a);
        int bodyMinY = MathHelper.floor(body.b);
        int bodyMinZ = MathHelper.floor(body.c);
        int bodyMaxX = MathHelper.floor(body.d);
        int bodyMaxY = MathHelper.floor(body.e);
        int bodyMaxZ = MathHelper.floor(body.f);
        for (int x = bodyMinX; x <= bodyMaxX; x++) {
            for (int y = bodyMinY; y <= bodyMaxY; y++) {
                for (int z = bodyMinZ; z <= bodyMaxZ; z++) {
                    if (x >= headMinX && x <= headMaxX && y >= headMinY && y <= headMaxY
                            && z >= headMinZ && z <= headMaxZ) {
                        continue;
                    }
                    Block block = bukkitWorld.getBlockAt(x, y, z);
                    Material type = block.getType();
                    if (type == Material.OBSIDIAN || type == Material.ENDER_STONE) {
                        if (blocks == null) {
                            blocks = new ArrayList<>();
                        }
                        blocks.add(block);
                    }
                }
            }
        }
        return blocks;
    }
}
