package com.safeanchor;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

public class SafeAnchorClient implements ClientModInitializer {

    private enum Step { IDLE, PLACE, CHARGE, SHIELD, FINISH }

    private static final int DELAY = 2;
    private static final double REACH = 4.5;

    private static KeyBinding toggleKey;

    private boolean enabled = false;
    private Step step = Step.IDLE;
    private int wait;
    private int originalSlot;
    private BlockHitResult firstHit;
    private BlockPos anchorPos;
    private BlockPos shieldPos;
    private Direction towardPlayer;

    @Override
    public void onInitializeClient() {
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.safeanchor.run",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_R,
                "category.safeanchor"));

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);

        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!world.isClient || !enabled || step != Step.IDLE || hand != Hand.MAIN_HAND) {
                return ActionResult.PASS;
            }
            MinecraftClient mc = MinecraftClient.getInstance();
            if (player != mc.player) return ActionResult.PASS;
            if (world.getDimension().respawnAnchorWorks()) return ActionResult.PASS;

            ItemStack held = player.getMainHandStack();
            if (!held.isOf(Items.RESPAWN_ANCHOR) && !held.isOf(Items.GLOWSTONE)) {
                return ActionResult.PASS;
            }

            boolean onAnchor = world.getBlockState(hit.getBlockPos()).isOf(Blocks.RESPAWN_ANCHOR);
            return begin(mc, hit, onAnchor) ? ActionResult.FAIL : ActionResult.PASS;
        });
    }

    private void tick(MinecraftClient mc) {
        while (toggleKey.wasPressed()) {
            enabled = !enabled;
            step = Step.IDLE;
            if (mc.player != null) msg(mc, enabled ? "ON" : "OFF");
        }

        if (mc.player == null || mc.world == null || mc.interactionManager == null) {
            step = Step.IDLE;
            return;
        }
        if (step == Step.IDLE) return;

        if (wait > 0) {
            wait--;
            return;
        }

        switch (step) {
            case PLACE -> doPlace(mc);
            case CHARGE -> doCharge(mc);
            case SHIELD -> doShield(mc);
            case FINISH -> doFinish(mc);
            default -> {}
        }
    }

    private boolean begin(MinecraftClient mc, BlockHitResult hit, boolean onAnchor) {
        if (!onAnchor && findSlot(mc, Items.RESPAWN_ANCHOR) == -1) {
            msg(mc, "Tidak ada Respawn Anchor di hotbar.");
            return false;
        }
        if (countInHotbar(mc, Items.GLOWSTONE) < 2) {
            msg(mc, "Butuh minimal 2 Glowstone di hotbar.");
            return false;
        }

        originalSlot = mc.player.getInventory().selectedSlot;
        firstHit = hit;
        if (onAnchor) {
            anchorPos = hit.getBlockPos();
            step = Step.CHARGE;
        } else {
            anchorPos = hit.getBlockPos().offset(hit.getSide());
            step = Step.PLACE;
        }
        wait = 0;
        return true;
    }

    private void doPlace(MinecraftClient mc) {
        int slot = findSlot(mc, Items.RESPAWN_ANCHOR);
        if (slot == -1) { abort(mc, "Anchor habis."); return; }
        select(mc, slot);
        interact(mc, firstHit);
        step = Step.CHARGE;
        wait = DELAY;
    }

    private void doCharge(MinecraftClient mc) {
        if (!mc.world.getBlockState(anchorPos).isOf(Blocks.RESPAWN_ANCHOR)) {
            abort(mc, "Anchor gagal dipasang.");
            return;
        }
        Vec3d center = Vec3d.ofCenter(anchorPos);
        Vec3d eye = mc.player.getEyePos();
        if (eye.distanceTo(center) > REACH) {
            abort(mc, "Anchor terlalu jauh.");
            return;
        }
        int slot = findSlot(mc, Items.GLOWSTONE);
        if (slot == -1) { abort(mc, "Glowstone habis."); return; }

        towardPlayer = Direction.getFacing(eye.x - center.x, eye.y - center.y, eye.z - center.z);
        select(mc, slot);
        interact(mc, faceHit(center, towardPlayer));
        step = Step.SHIELD;
        wait = DELAY;
    }

    private void doShield(MinecraftClient mc) {
        shieldPos = anchorPos.offset(towardPlayer);

        if (mc.world.getBlockState(shieldPos).isReplaceable()) {
            int slot = findSlot(mc, Items.GLOWSTONE);
            if (slot == -1) { abort(mc, "Glowstone habis untuk pelindung."); return; }

            boolean placed = false;
            for (Direction n : Direction.values()) {
                if (n == towardPlayer.getOpposite()) continue;
                BlockPos support = shieldPos.offset(n);
                if (mc.world.getBlockState(support).isSolidBlock(mc.world, support)) {
                    select(mc, slot);
                    Direction face = n.getOpposite();
                    interact(mc, new BlockHitResult(
                            Vec3d.ofCenter(support).offset(face, 0.5), face, support, false));
                    placed = true;
                    break;
                }
            }
            if (!placed) {
                abort(mc, "Tidak ada permukaan untuk memasang pelindung.");
                return;
            }
        }
        step = Step.FINISH;
        wait = DELAY;
    }

    private void doFinish(MinecraftClient mc) {
        if (!mc.world.getBlockState(shieldPos).isSolidBlock(mc.world, shieldPos)) {
            abort(mc, "Pelindung gagal dipasang.");
            return;
        }
        int totem = findSlot(mc, Items.TOTEM_OF_UNDYING);
        if (totem == -1) {
            select(mc, originalSlot);
            msg(mc, "Tidak ada Totem di hotbar.");
        } else {
            select(mc, totem);
        }
        step = Step.IDLE;
    }

    private static BlockHitResult faceHit(Vec3d center, Direction side) {
        return new BlockHitResult(center.offset(side, 0.5), side, BlockPos.ofFloored(center), false);
    }

    private static int findSlot(MinecraftClient mc, Item item) {
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getStack(i).isOf(item)) return i;
        }
        return -1;
    }

    private static int countInHotbar(MinecraftClient mc, Item item) {
        int n = 0;
        for (int i = 0; i < 9; i++) {
            ItemStack s = mc.player.getInventory().getStack(i);
            if (s.isOf(item)) n += s.getCount();
        }
        return n;
    }

    private static void select(MinecraftClient mc, int slot) {
        mc.player.getInventory().selectedSlot = slot;
    }

    private static void interact(MinecraftClient mc, BlockHitResult hit) {
        ActionResult r = mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        if (r.isAccepted()) mc.player.swingHand(Hand.MAIN_HAND);
    }

    private void abort(MinecraftClient mc, String text) {
        select(mc, originalSlot);
        step = Step.IDLE;
        msg(mc, text);
    }

    private static void msg(MinecraftClient mc, String text) {
        mc.player.sendMessage(Text.literal("[Safe Anchor] " + text), true);
    }
}
