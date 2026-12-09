package com.safeanchor;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.block.Blocks;
import net.minecraft.block.RespawnAnchorBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

public class SafeAnchorClient implements ClientModInitializer {

    private enum State { IDLE, WAIT_ANCHOR, CHARGE, WAIT_CHARGE, LOOK_BACK, PLACE, LOOK_ANCHOR }

    private static final float TURN_SPEED = 30f;

    private State state = State.IDLE;
    private BlockPos anchor;
    private BlockPos glowBase;
    private int timer;
    private int prevSlot;

    @Override
    public void onInitializeClient() {
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!world.isClient || state != State.IDLE || hand != Hand.MAIN_HAND) return ActionResult.PASS;
            ItemStack held = player.getStackInHand(hand);
            BlockPos pos = hit.getBlockPos();
            if (world.getBlockState(pos).isOf(Blocks.RESPAWN_ANCHOR)) {
                if (held.isOf(Items.GLOWSTONE)) start(pos, player.getInventory().selectedSlot);
            } else if (held.isOf(Items.RESPAWN_ANCHOR)) {
                start(pos.offset(hit.getSide()), player.getInventory().selectedSlot);
            }
            return ActionResult.PASS;
        });

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void start(BlockPos pos, int slot) {
        anchor = pos;
        prevSlot = slot;
        timer = 0;
        glowBase = null;
        state = State.WAIT_ANCHOR;
    }

    private void reset() {
        state = State.IDLE;
        glowBase = null;
        anchor = null;
    }

    private void tick(MinecraftClient mc) {
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.world == null || mc.interactionManager == null) {
            reset();
            return;
        }
        if (state == State.IDLE) return;
        timer++;

        switch (state) {
            case WAIT_ANCHOR -> {
                if (timer > 20) reset();
                else if (timer >= 3 && isAnchor(mc)) { state = State.CHARGE; timer = 0; }
            }
            case CHARGE -> {
                if (!isAnchor(mc)) { reset(); return; }
                if (charge(mc) >= 1) { goLookBack(mc, p); return; }
                int slot = findHotbar(p, Items.GLOWSTONE);
                if (slot < 0) { reset(); return; }
                p.getInventory().selectedSlot = slot;
                if (timer >= 2) {
                    mc.interactionManager.interactBlock(p, Hand.MAIN_HAND,
                            new BlockHitResult(Vec3d.ofCenter(anchor), Direction.UP, anchor, false));
                    p.swingHand(Hand.MAIN_HAND);
                    state = State.WAIT_CHARGE;
                    timer = 0;
                }
            }
            case WAIT_CHARGE -> {
                if (charge(mc) >= 1) goLookBack(mc, p);
                else if (timer > 20) reset();
            }
            case LOOK_BACK -> {
                if (glowBase == null) { state = State.LOOK_ANCHOR; timer = 0; return; }
                if (rotateToward(p, Vec3d.ofCenter(glowBase).add(0, 0.5, 0)) || timer > 15) {
                    state = State.PLACE;
                    timer = 0;
                }
            }
            case PLACE -> {
                int slot = findHotbar(p, Items.GLOWSTONE);
                if (slot < 0) { state = State.LOOK_ANCHOR; timer = 0; return; }
                p.getInventory().selectedSlot = slot;
                if (timer >= 2) {
                    mc.interactionManager.interactBlock(p, Hand.MAIN_HAND,
                            new BlockHitResult(Vec3d.ofCenter(glowBase).add(0, 0.5, 0), Direction.UP, glowBase, false));
                    p.swingHand(Hand.MAIN_HAND);
                    state = State.LOOK_ANCHOR;
                    timer = 0;
                }
            }
            case LOOK_ANCHOR -> {
                p.getInventory().selectedSlot = safeSlot(p);
                boolean aligned = rotateToward(p, Vec3d.ofCenter(anchor));
                if (aligned || timer > 15) {
                    equipTotem(mc, p);
                    reset();
                }
            }
            default -> {}
        }
    }

    private void goLookBack(MinecraftClient mc, ClientPlayerEntity p) {
        glowBase = findGlowBase(mc, p);
        state = State.LOOK_BACK;
        timer = 0;
    }

    private boolean isAnchor(MinecraftClient mc) {
        return anchor != null && mc.world.getBlockState(anchor).isOf(Blocks.RESPAWN_ANCHOR);
    }

    private int charge(MinecraftClient mc) {
        return isAnchor(mc) ? mc.world.getBlockState(anchor).get(RespawnAnchorBlock.CHARGES) : 0;
    }

    private BlockPos findGlowBase(MinecraftClient mc, ClientPlayerEntity p) {
        double dx = p.getX() - (anchor.getX() + 0.5);
        double dz = p.getZ() - (anchor.getZ() + 0.5);
        Direction back = Math.abs(dx) > Math.abs(dz)
                ? (dx > 0 ? Direction.EAST : Direction.WEST)
                : (dz > 0 ? Direction.SOUTH : Direction.NORTH);
        BlockPos feet = p.getBlockPos();
        for (int i = 1; i <= 3; i++) {
            BlockPos pos = feet.offset(back, i);
            BlockPos below = pos.down();
            if (mc.world.getBlockState(pos).isReplaceable()
                    && mc.world.getBlockState(below).isSolidBlock(mc.world, below)) {
                return below;
            }
        }
        return null;
    }

    private boolean rotateToward(ClientPlayerEntity p, Vec3d target) {
        Vec3d eye = p.getEyePos();
        double dx = target.x - eye.x, dy = target.y - eye.y, dz = target.z - eye.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        float ty = (float) (MathHelper.atan2(dz, dx) * 180.0 / Math.PI) - 90f;
        float tp = (float) -(MathHelper.atan2(dy, horiz) * 180.0 / Math.PI);
        float dyaw = MathHelper.wrapDegrees(ty - p.getYaw());
        float dpitch = tp - p.getPitch();
        p.setYaw(p.getYaw() + MathHelper.clamp(dyaw, -TURN_SPEED, TURN_SPEED));
        p.setPitch(MathHelper.clamp(p.getPitch() + MathHelper.clamp(dpitch, -TURN_SPEED, TURN_SPEED), -90f, 90f));
        return Math.abs(dyaw) < 1.5f && Math.abs(dpitch) < 1.5f;
    }

    private int findHotbar(ClientPlayerEntity p, net.minecraft.item.Item item) {
        for (int i = 0; i < 9; i++) if (p.getInventory().getStack(i).isOf(item)) return i;
        return -1;
    }

    private int safeSlot(ClientPlayerEntity p) {
        if (!p.getInventory().getStack(prevSlot).isOf(Items.GLOWSTONE)) return prevSlot;
        for (int i = 0; i < 9; i++) if (!p.getInventory().getStack(i).isOf(Items.GLOWSTONE)) return i;
        return prevSlot;
    }

    private void equipTotem(MinecraftClient mc, ClientPlayerEntity p) {
        if (p.getOffHandStack().isOf(Items.TOTEM_OF_UNDYING)) return;
        for (int i = 0; i < 36; i++) {
            if (p.getInventory().getStack(i).isOf(Items.TOTEM_OF_UNDYING)) {
                int slotId = i < 9 ? 36 + i : i;
                mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, slotId, 40, SlotActionType.SWAP, p);
                return;
            }
        }
    }
                                               }
