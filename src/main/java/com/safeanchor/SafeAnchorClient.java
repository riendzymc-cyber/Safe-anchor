package com.safeanchor;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

import java.util.function.Predicate;

public class SafeAnchorClient implements ClientModInitializer {

    private enum Step { IDLE, PLACE, CHARGE, SHIELD, EXPLODE }

    private static final int DELAY = 1;
    private static final double REACH = 4.5;

    private static KeyBinding runKey;

    private Step step = Step.IDLE;
    private int wait;
    private int originalSlot;
    private int anchorSlot, glowSlot, shieldSlot;
    private BlockHitResult firstHit;
    private BlockPos anchorPos;
    private BlockPos shieldPos;
    private Direction towardPlayer;

    @Override
    public void onInitializeClient() {
        runKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.safeanchor.run",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_R,
                "category.safeanchor"));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(MinecraftClient mc) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) {
            step = Step.IDLE;
            return;
        }

        boolean pressed = false;
        while (runKey.wasPressed()) pressed = true;

        if (step == Step.IDLE) {
            if (pressed) start(mc);
            return;
        }

        if (wait > 0) {
            wait--;
            return;
        }

        switch (step) {
            case PLACE -> doPlace(mc);
            case CHARGE -> doCharge(mc);
            case SHIELD -> doShield(mc);
            case EXPLODE -> doExplode(mc);
            default -> {}
        }
    }

    private void start(MinecraftClient mc) {
        if (mc.world.getDimension().respawnAnchorWorks()) {
            msg(mc, "Anchor tidak meledak di dimensi ini (Nether).");
            return;
        }
        if (!(mc.crosshairTarget instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK) {
            msg(mc, "Tatap sebuah blok dulu.");
            return;
        }

        anchorSlot = findSlot(mc, s -> s.isOf(Items.RESPAWN_ANCHOR));
        glowSlot = findSlot(mc, s -> s.isOf(Items.GLOWSTONE));
        shieldSlot = findSlot(mc, s -> s.isOf(Items.OBSIDIAN));
        if (shieldSlot == -1) {
            shieldSlot = findSlot(mc, s -> s.getItem() instanceof BlockItem bi
                    && !s.isOf(Items.RESPAWN_ANCHOR)
                    && !s.isOf(Items.GLOWSTONE)
                    && !(bi.getBlock() instanceof FallingBlock));
        }

        if (anchorSlot == -1) { msg(mc, "Tidak ada Respawn Anchor di hotbar."); return; }
        if (glowSlot == -1) { msg(mc, "Tidak ada Glowstone di hotbar."); return; }
        if (shieldSlot == -1) { msg(mc, "Tidak ada blok pelindung di hotbar."); return; }

        originalSlot = mc.player.getInventory().selectedSlot;
        firstHit = hit;
        anchorPos = hit.getBlockPos().offset(hit.getSide());
        step = Step.PLACE;
        wait = 0;
    }

    private void doPlace(MinecraftClient mc) {
        select(mc, anchorSlot);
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
        towardPlayer = Direction.getFacing(eye.x - center.x, eye.y - center.y, eye.z - center.z);
        select(mc, glowSlot);
        interact(mc, faceHit(center, towardPlayer));
        step = Step.SHIELD;
        wait = DELAY;
    }

    private void doShield(MinecraftClient mc) {
        shieldPos = anchorPos.offset(towardPlayer);
        if (mc.world.getBlockState(shieldPos).isReplaceable()) {
            select(mc, shieldSlot);
            interact(mc, faceHit(Vec3d.ofCenter(anchorPos), towardPlayer));
        }
        step = Step.EXPLODE;
        wait = DELAY;
    }

    private void doExplode(MinecraftClient mc) {
        if (!mc.world.getBlockState(shieldPos).isSolidBlock(mc.world, shieldPos)) {
            abort(mc, "Pelindung gagal dipasang, tidak diledakkan.");
            return;
        }
        select(mc, shieldSlot);
        interact(mc, faceHit(Vec3d.ofCenter(anchorPos), towardPlayer));
        finish(mc);
    }

    private static BlockHitResult faceHit(Vec3d center, Direction side) {
        BlockPos pos = BlockPos.ofFloored(center);
        return new BlockHitResult(center.offset(side, 0.5), side, pos, false);
    }

    private static int findSlot(MinecraftClient mc, Predicate<ItemStack> test) {
        for (int i = 0; i < 9; i++) {
            if (test.test(mc.player.getInventory().getStack(i))) return i;
        }
        return -1;
    }

    private static void select(MinecraftClient mc, int slot) {
        mc.player.getInventory().selectedSlot = slot;
    }

    private static void interact(MinecraftClient mc, BlockHitResult hit) {
        ActionResult r = mc.interactionManager.interactBlock(mc.player, Hand.MAIN_HAND, hit);
        if (r.isAccepted()) mc.player.swingHand(Hand.MAIN_HAND);
    }

    private void finish(MinecraftClient mc) {
        select(mc, originalSlot);
        step = Step.IDLE;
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
