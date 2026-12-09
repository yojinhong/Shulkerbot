package com.shulkerbot;

import com.mojang.brigadier.Command;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;

public class ShulkerBot implements ClientModInitializer {

    static final String ORDER_OWNER = "imkilleramir";
    static final String ORDERS_COMMAND = "orders shulker";
    static final String SHOP_COMMAND = "shop";
    static final int FALLBACK_END_SLOT = 11;
    static final int FALLBACK_SHULKER_SLOT = 17;
    static final int FALLBACK_CONFIRM_SLOT = 23;
    static final int CLICK_DELAY = 8;
    static final int MOVE_DELAY = 2;
    static final int OPEN_DELAY = 40;
    static final int STALL_LIMIT = 40;

    // small caps letters a..z -> latin
    static final String[] SMALL_CAPS = {
        "\u1D00", "\u0299", "\u1D04", "\u1D05", "\u1D07", "\uA730", "\u0262", "\u029C",
        "\u026A", "\u1D0A", "\u1D0B", "\u029F", "\u1D0D", "\u0274", "\u1D0F", "\u1D18",
        "\u01EB", "\u0280", "\uA731", "\u1D1B", "\u1D1C", "\u1D20", "\u1D21", "x",
        "\u028F", "\u1D22"
    };

    static String norm(String s) {
        String r = s.toLowerCase();
        for (int i = 0; i < SMALL_CAPS.length; i++) {
            r = r.replace(SMALL_CAPS[i], String.valueOf((char) ('a' + i)));
        }
          return r.replaceAll("[^a-z0-9]", "");
    }

    enum Phase { BUY, SELL }

    private boolean running = false;
    private Phase phase = Phase.BUY;
    private int cooldown = 0;
    private int idle = 0;
    private int lastCount = -1;
    private int rounds = 0;
    private int loggedSyncId = -1;

    @Override
    public void onInitializeClient() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommandManager.literal("bot").executes(ctx -> {
                    MinecraftClient mc = MinecraftClient.getInstance();
                    if (running) {
                        stop(mc, "Bot stopped.");
                    } else {
                        start(mc);
                    }
                    return Command.SINGLE_SUCCESS;
                })));

        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void start(MinecraftClient mc) {
        if (mc.player == null) return;
        running = true;
        rounds = 0;
        cooldown = 0;
        idle = 0;
        lastCount = -1;
        loggedSyncId = -1;
        phase = isFull(mc.player) ? Phase.SELL : Phase.BUY;
        say(mc, "Bot started, phase=" + phase + ". Type /bot again to stop.");
    }

    private void stop(MinecraftClient mc, String reason) {
        running = false;
        say(mc, reason + " (rounds: " + rounds + ")");
    }

    private void say(MinecraftClient mc, String msg) {
        if (mc.player != null) mc.player.sendMessage(Text.literal("[ShulkerBot] " + msg), false);
    }

    private void tick(MinecraftClient mc) {
        if (!running) return;
        ClientPlayerEntity p = mc.player;
        if (p == null || mc.interactionManager == null || mc.getNetworkHandler() == null) {
            running = false;
            return;
        }
        if (cooldown > 0) {
            cooldown--;
            return;
        }

        int count = countShulkers(p);
        if (count != lastCount) {
            lastCount = count;
            idle = 0;
        } else {
            idle++;
        }
        if (idle > STALL_LIMIT) {
            Screen s = mc.currentScreen;
            String t = (s != null) ? norm(s.getTitle().getString()) : "(no screen)";
            stop(mc, "Bot stuck and stopped. Screen: " + t
                    + " | Maybe not enough money or order is full.");
            return;
        }

        if (phase == Phase.BUY && isFull(p)) {
            phase = Phase.SELL;
            idle = 0;
            say(mc, "Inventory full, switching to SELL.");
            if (mc.currentScreen != null) {
                p.closeHandledScreen();
            }
            cooldown = 10;
            return;
        }
        if (phase == Phase.SELL && count == 0) {
            phase = Phase.BUY;
            rounds++;
            idle = 0;
            say(mc, "Delivered all, round " + rounds + " done. Switching to BUY.");
            if (mc.currentScreen != null) {
                p.closeHandledScreen();
            }
            cooldown = 15;
            return;
        }

        Screen screen = mc.currentScreen;
        if (screen == null) {
            String cmd = (phase == Phase.BUY) ? SHOP_COMMAND : ORDERS_COMMAND;
            say(mc, "Sending /" + cmd);
            p.networkHandler.sendChatCommand(cmd);
            cooldown = OPEN_DELAY;
            return;
        }
        if (!(screen instanceof GenericContainerScreen gs)) {
            say(mc, "Not a chest screen: " + screen.getTitle().getString());
            cooldown = 20;
            return;
        }

        String title = norm(gs.getTitle().getString());
        GenericContainerScreenHandler h = gs.getScreenHandler();
        int top = h.getRows() * 9;

        if (h.syncId != loggedSyncId) {
            loggedSyncId = h.syncId;
            say(mc, "Screen: \"" + title + "\" rows=" + h.getRows());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < top; i++) {
                ItemStack st = h.getSlot(i).getStack();
                if (!st.isEmpty()) {
                    sb.append(i).append("=").append(norm(st.getName().getString())).append(" | ");
                }
            }
            say(mc, "Items: " + sb);
        }

        if (phase == Phase.BUY) {
            if (title.contains("confirm")) {
                int slot = findByName(h, top, "confirm");
                click(mc, h, slot >= 0 ? slot : FALLBACK_CONFIRM_SLOT, SlotActionType.PICKUP);
            } else if (title.contains("shop") && title.contains("end")) {
                int slot = findItem(h, top, Items.SHULKER_BOX);
                click(mc, h, slot >= 0 ? slot : FALLBACK_SHULKER_SLOT, SlotActionType.PICKUP);
            } else if (title.contains("shop")) {
                int slot = findByExactName(h, top, "end");
                if (slot < 0) slot = findItem(h, top, Items.END_STONE);
                click(mc, h, slot >= 0 ? slot : FALLBACK_END_SLOT, SlotActionType.PICKUP);
            } else {
                say(mc, "Unknown screen in BUY phase, closing: " + title);
                p.closeHandledScreen();
                cooldown = 10;
                return;
            }
            cooldown = CLICK_DELAY;
        } else {
            if (title.contains("deliver")) {
                int slot = -1;
                for (int i = top; i < h.slots.size(); i++) {
                    if (h.getSlot(i).getStack().isOf(Items.SHULKER_BOX)) {
                        slot = i;
                        break;
                    }
                }
                if (slot >= 0) {
                    click(mc, h, slot, SlotActionType.QUICK_MOVE);
                    cooldown = MOVE_DELAY;
                } else {
                    p.closeHandledScreen();
                    cooldown = 10;
                }
            } else if (title.contains("orders")) {
                int slot = -1;
                for (int i = 0; i < top; i++) {
                    ItemStack st = h.getSlot(i).getStack();
                    if (!st.isEmpty() && norm(st.getName().getString()).contains(ORDER_OWNER)) {
                        slot = i;
                        break;
                    }
                }
                if (slot < 0) {
                    slot = findByName(h, top, "next");
                }
                if (slot < 0) {
                    stop(mc, "Order of " + ORDER_OWNER + " not found (maybe completed).");
                    p.closeHandledScreen();
                    return;
                }
                click(mc, h, slot, SlotActionType.PICKUP);
                cooldown = CLICK_DELAY * 2;
            } else {
                say(mc, "Unknown screen in SELL phase, closing: " + title);
                p.closeHandledScreen();
                cooldown = 10;
            }
        }
    }

    private void click(MinecraftClient mc, GenericContainerScreenHandler h, int slot, SlotActionType type) {
        say(mc, "Click slot " + slot);
        mc.interactionManager.clickSlot(h.syncId, slot, 0, type, mc.player);
    }

    private int findItem(GenericContainerScreenHandler h, int top, net.minecraft.item.Item item) {
        for (int i = 0; i < top; i++) {
            if (h.getSlot(i).getStack().isOf(item)) return i;
        }
        return -1;
    }

    private int findByName(GenericContainerScreenHandler h, int top, String part) {
        for (int i = 0; i < top; i++) {
            ItemStack st = h.getSlot(i).getStack();
            if (!st.isEmpty() && norm(st.getName().getString()).contains(part)) return i;
        }
        return -1;
    }

    private int findByExactName(GenericContainerScreenHandler h, int top, String name) {
        for (int i = 0; i < top; i++) {
            ItemStack st = h.getSlot(i).getStack();
            if (!st.isEmpty() && norm(st.getName().getString()).trim().equals(name)) return i;
        }
        return -1;
    }

    private int countShulkers(ClientPlayerEntity p) {
        int c = 0;
        for (int i = 0; i < 36; i++) {
            if (p.getInventory().getStack(i).isOf(Items.SHULKER_BOX)) c++;
        }
        return c;
    }

    private boolean isFull(ClientPlayerEntity p) {
        for (int i = 0; i < 36; i++) {
            if (p.getInventory().getStack(i).isEmpty()) return false;
        }
        return true;
    }
    }
