package dev.rewardscroll.client;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.rewardscroll.RewardScroll;
import dev.rewardscroll.net.RewardNetwork;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * The papyrus scroll left of the inventory and the crystal board below it. The client animates
 * server-confirmed state. It never changes an inventory.
 */
@Mod.EventBusSubscriber(modid = RewardScroll.MOD_ID, value = Dist.CLIENT)
public final class RewardOverlay {
    private static final int SLOT = 18, MAX_ROWS = 7;
    private static final int NARROW = 60, WIDE = 78;
    /** The items start under the rod and end above the torn edge. */
    private static final int ITEM_TOP = 21, TAIL = 18;
    /** Texture heights of the scroll parts. ROD is the smallest visible part of the top texture. */
    private static final int ART_TOP = 44, ART_TILE = 14, ART_BOTTOM = 37, ROD = 20;
    private static final int BOARD_W = 172, BOARD_H = 74, CRYSTAL_W = 42, CRYSTAL_H = 42, POOF = 32, POOF_FRAMES = 5;
    private static final int CRYSTAL_Y = -27;
    /** The crystal stands above the tabletop, so the board keeps this much room over itself. */
    private static final int HEADROOM = 29;
    private static final int UNROLL_MS = 250, DROP_MS = 200, BOARD_MS = 220, CRYSTAL_MS = 200, OPEN_MS = 280,
            SPREAD_MS = 320, REVEAL_MS = 850, LEAVE_MS = 200, RETURN_MS = 1000, SQUISH_MS = 250, POOF_MS = 220;

    private enum Phase { HIDDEN, BOARD_APPEARING, CRYSTAL_APPEARING, IDLE, OPEN_REQUEST, OPENING, SPREADING,
        CHOOSING, COMMITTING, REVEAL, LEAVING, RETURNING, SQUISH, POOF }

    private static AbstractContainerScreen<?> active;
    private static CompoundTag state;
    private static Phase phase = Phase.HIDDEN;
    private static long phaseStart, scrollStart, requested, refreshed;
    private static final Map<String, Long> ARRIVALS = new HashMap<>();
    /** Entries the player has already watched arrive. Reopening the inventory does not replay them. */
    private static final Set<String> SEEN = new HashSet<>();
    private static final Map<String, Float> LIFT = new HashMap<>();
    private static List<ItemStack> shown = new ArrayList<>();
    private static List<String> shownIds = new ArrayList<>();
    private static List<List<ItemStack>> shownOptions = new ArrayList<>();
    private static boolean choosing;
    private static int scroll, optionScroll;

    private RewardOverlay() {}

    private static ResourceLocation texture(String name) {
        return new ResourceLocation(RewardScroll.MOD_ID, "textures/gui/" + name + ".png");
    }

    private static int duration(int milliseconds) {
        if (!ClientConfig.REDUCED_MOTION.get()) return milliseconds;
        return milliseconds == REVEAL_MS ? milliseconds : 1;
    }

    private static void enter(Phase next) {
        phase = next;
        phaseStart = Util.getMillis();
    }

    private static float progress(int milliseconds) {
        return Mth.clamp((Util.getMillis() - phaseStart) / (float) duration(milliseconds), 0, 1);
    }

    private static boolean supported(Object screen) {
        return screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen;
    }

    public static void accept(CompoundTag data) {
        if (active == null || Minecraft.getInstance().screen != active) return;
        boolean first = state == null;
        state = data;
        requested = 0;
        long now = Util.getMillis();
        ListTag entries = data.getList("Entries", Tag.TAG_COMPOUND);
        if (!entries.isEmpty() && SEEN.isEmpty() && first) scrollStart = now;
        int delay = 0;
        for (Tag value : entries) {
            String key = key((CompoundTag) value);
            if (SEEN.add(key)) ARRIVALS.put(key, now + (scrollStart + UNROLL_MS > now ? UNROLL_MS : 0) + Math.min(14, delay++) * 40L);
        }
        if (entries.isEmpty()) SEEN.clear();
        if (data.contains("Reveal")) {
            ListTag reveal = data.getList("Reveal", Tag.TAG_COMPOUND);
            if (choosing) {
                // The selected items keep their raised place until they leave together.
                enter(Phase.LEAVING);
            } else {
                shown = stacks(reveal);
                shownIds = new ArrayList<>();
                optionScroll = 0;
                enter(Phase.OPENING);
                play(SoundEvents.AMETHYST_BLOCK_CHIME);
            }
        } else if (data.contains("Reply")) {
            if (phase == Phase.OPEN_REQUEST) {
                if (data.getBoolean("Accepted") && data.getCompound("Crystal").getBoolean("Opened")) {
                    loadOptions(data.getCompound("Crystal"));
                    enter(Phase.OPENING);
                    play(SoundEvents.AMETHYST_BLOCK_CHIME);
                } else enter(Phase.IDLE);
            } else if (phase == Phase.COMMITTING) enter(Phase.CHOOSING);
        }
        if (first) {
            CompoundTag crystal = data.getCompound("Crystal");
            if (data.getInt("Crystals") > 0) {
                if (crystal.getBoolean("Opened")) {
                    loadOptions(crystal);
                    enter(Phase.CHOOSING);
                } else enter(Phase.BOARD_APPEARING);
            }
        } else if (phase == Phase.HIDDEN && data.getInt("Crystals") > 0) {
            enter(Phase.BOARD_APPEARING);
        }
    }

    private static void loadOptions(CompoundTag crystal) {
        choosing = true;
        shown = new ArrayList<>();
        shownIds = new ArrayList<>();
        shownOptions = new ArrayList<>();
        optionScroll = 0;
        for (Tag value : crystal.getList("Options", Tag.TAG_COMPOUND)) {
            CompoundTag option = (CompoundTag) value;
            List<ItemStack> items = stacks(option.getList("Items", Tag.TAG_COMPOUND));
            shownIds.add(option.getString("Id"));
            shownOptions.add(items);
            shown.add(items.isEmpty() ? ItemStack.EMPTY : items.get(0));
        }
    }

    private static List<ItemStack> stacks(ListTag saved) {
        List<ItemStack> result = new ArrayList<>();
        for (Tag value : saved) result.add(ItemStack.of((CompoundTag) value));
        return result;
    }

    private static String key(CompoundTag row) {
        return row.getUUID("Container") + ":" + row.getInt("Item");
    }

    private static void play(net.minecraft.sounds.SoundEvent sound) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(sound, 1.2F));
    }

    private static void send(int action, UUID target, int item, String option) {
        requested = Util.getMillis();
        RewardNetwork.send(action, state == null ? 0 : state.getLong("Revision"), target, item, option);
    }

    @SubscribeEvent
    public static void init(ScreenEvent.Init.Post event) {
        if (!supported(event.getScreen()) || Minecraft.getInstance().screen != event.getScreen()) return;
        // A resize keeps the current state and layout position.
        if (active == event.getScreen()) return;
        active = (AbstractContainerScreen<?>) event.getScreen();
        state = null;
        phase = Phase.HIDDEN;
        choosing = false;
        scroll = 0;
        refreshed = 0;
        requested = 0;
        scrollStart = 0;
        LIFT.clear();
    }

    @SubscribeEvent
    public static void close(ScreenEvent.Closing event) {
        if (event.getScreen() != active) return;
        active = null;
        state = null;
        phase = Phase.HIDDEN;
    }

    private record Layout(int columns, int rows, int scrollX, int scrollY, int scrollW, int scrollH,
                          int boardX, int boardY, float scale) {}

    /** Anchored to the real inventory origin. A narrow window scales the panel instead of covering slots. */
    private static Layout layout(AbstractContainerScreen<?> screen) {
        int entries = state == null ? 0 : state.getList("Entries", Tag.TAG_COMPOUND).size();
        boolean board = phase != Phase.HIDDEN;
        boolean book = screen instanceof InventoryScreen inventory && inventory.getRecipeBookComponent().isVisible();
        int anchor = screen.getGuiLeft() - (book ? 147 : 0) - 2;
        int widest = board ? BOARD_W : entries > 1 ? WIDE : NARROW;
        float scale = Mth.clamp(anchor / (float) widest, 0.55F, 1F);
        int columns = entries > 1 ? 2 : 1;
        int top = screen.getGuiTop();
        int room = (int) ((screen.height - top - 2) / scale) - ITEM_TOP - TAIL - (board ? BOARD_H + HEADROOM + 14 : 0);
        int rows = entries == 0 ? 0 : Mth.clamp(Math.min((entries + columns - 1) / columns, room / SLOT), 1, MAX_ROWS);
        int width = columns == 2 ? WIDE : NARROW;
        int height = rows == 0 ? 0 : ITEM_TOP + rows * SLOT + TAIL;
        int right = (int) (Math.max(anchor, widest * scale) / scale);
        int y = (int) (top / scale);
        return new Layout(columns, rows, right - width, y, width, height, right - BOARD_W, y + height + (height > 0 ? 2 : 0) + HEADROOM, scale);
    }

    /** Areas that other inventory overlays must not cover, in screen pixels. */
    public static List<Rect2i> areas(AbstractContainerScreen<?> screen) {
        if (screen != active || state == null) return List.of();
        Layout layout = layout(screen);
        List<Rect2i> areas = new ArrayList<>();
        if (layout.rows > 0) areas.add(scaled(layout, layout.scrollX, layout.scrollY, layout.scrollW, layout.scrollH));
        if (phase != Phase.HIDDEN) areas.add(scaled(layout, layout.boardX, layout.boardY - HEADROOM, BOARD_W, BOARD_H + HEADROOM + 12));
        return areas;
    }

    private static Rect2i scaled(Layout layout, int x, int y, int w, int h) {
        return new Rect2i((int) (x * layout.scale), (int) (y * layout.scale), (int) (w * layout.scale), (int) (h * layout.scale));
    }

    private static void blit(GuiGraphics graphics, String name, int x, int y, int w, int h) {
        graphics.blit(texture(name), x, y, 0, 0, w, h, w, h);
    }

    private static boolean inside(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    @SubscribeEvent
    public static void render(ScreenEvent.Render.Post event) {
        if (event.getScreen() != active || Minecraft.getInstance().player == null) return;
        long now = Util.getMillis();
        // Refresh once a second. A lost action reply is released after three seconds.
        if (now - refreshed >= 1000 && (requested == 0 || now - requested > 3000)) {
            refreshed = now;
            if (requested != 0 && (phase == Phase.OPEN_REQUEST || phase == Phase.COMMITTING))
                enter(phase == Phase.OPEN_REQUEST ? Phase.IDLE : Phase.CHOOSING);
            requested = 0;
            RewardNetwork.send(RewardNetwork.REFRESH, 0, null, -1, "");
        }
        if (state == null) return;
        advance();
        Layout layout = layout(active);
        GuiGraphics graphics = event.getGuiGraphics();
        int mouseX = (int) (event.getMouseX() / layout.scale), mouseY = (int) (event.getMouseY() / layout.scale);
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 200);
        graphics.pose().scale(layout.scale, layout.scale, 1);
        RenderSystem.enableBlend();
        List<Component> tooltip = new ArrayList<>();
        ItemStack hovered = renderScroll(graphics, layout, mouseX, mouseY, tooltip);
        ItemStack board = renderBoard(graphics, layout, mouseX, mouseY, tooltip);
        graphics.pose().popPose();
        if (!board.isEmpty()) hovered = board;
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, 400);
        if (!hovered.isEmpty()) {
            List<Component> lines = new ArrayList<>(net.minecraft.client.gui.screens.Screen.getTooltipFromItem(Minecraft.getInstance(), hovered));
            lines.addAll(tooltip);
            graphics.renderComponentTooltip(Minecraft.getInstance().font, lines, event.getMouseX(), event.getMouseY(), hovered);
        } else if (!tooltip.isEmpty()) {
            graphics.renderComponentTooltip(Minecraft.getInstance().font, tooltip, event.getMouseX(), event.getMouseY());
        }
        graphics.pose().popPose();
    }

    private static ItemStack renderScroll(GuiGraphics graphics, Layout layout, int mouseX, int mouseY, List<Component> tooltip) {
        if (layout.rows == 0) return ItemStack.EMPTY;
        ListTag entries = state.getList("Entries", Tag.TAG_COMPOUND);
        float unroll = scrollStart == 0 ? 1 : Mth.clamp((Util.getMillis() - scrollStart) / (float) duration(UNROLL_MS), 0, 1);
        int shortest = ROD + ART_BOTTOM;
        int total = shortest + Math.round((layout.scrollH - shortest) * unroll);
        int end = total - ART_BOTTOM, cap = Math.min(ART_TOP, end);
        String paper = "papyrus_" + layout.columns;
        int x = layout.scrollX, y = layout.scrollY;
        graphics.blit(texture(paper + "_top"), x, y, 0, 0, layout.scrollW, cap, layout.scrollW, ART_TOP);
        // Only the middle segment repeats. The rod and the torn edge are never stretched.
        for (int done = cap; done < end; done += ART_TILE)
            graphics.blit(texture(paper + "_middle"), x, y + done, 0, 0, layout.scrollW,
                    Math.min(ART_TILE, end - done), layout.scrollW, ART_TILE);
        blit(graphics, paper + "_bottom", x, y + end, layout.scrollW, ART_BOTTOM);
        int maxScroll = Math.max(0, (entries.size() + layout.columns - 1) / layout.columns - layout.rows);
        scroll = Mth.clamp(scroll, 0, maxScroll);
        ItemStack hovered = ItemStack.EMPTY;
        int left = x + (layout.scrollW - layout.columns * SLOT) / 2;
        for (int cell = 0; cell < layout.rows * layout.columns; cell++) {
            int index = scroll * layout.columns + cell;
            if (index >= entries.size()) break;
            CompoundTag row = entries.getCompound(index);
            int sx = left + cell % layout.columns * SLOT, sy = y + ITEM_TOP + cell / layout.columns * SLOT;
            if (sy + SLOT > y + total - TAIL) continue;
            blit(graphics, "papyrus_slot", sx, sy, SLOT, SLOT);
            Long arrival = ARRIVALS.get(key(row));
            float drop = arrival == null ? 1 : Mth.clamp((Util.getMillis() - arrival) / (float) duration(DROP_MS), 0, 1);
            if (drop <= 0) continue;
            int offset = Math.round((1 - drop) * (1 - drop) * -10);
            ItemStack stack = ItemStack.of(row.getCompound("Stack"));
            graphics.renderItem(stack, sx + 1, sy + 1 + offset);
            graphics.renderItemDecorations(Minecraft.getInstance().font, stack, sx + 1, sy + 1 + offset);
            if (inside(mouseX, mouseY, sx, sy, SLOT, SLOT)) {
                graphics.fill(sx + 1, sy + 1, sx + 17, sy + 17, 0x40FFFFFF);
                hovered = stack;
                if (!row.getBoolean("Fits"))
                    tooltip.add(Component.translatable("rewardscroll.no_space").withStyle(net.minecraft.ChatFormatting.RED));
            }
        }
        if (maxScroll > 0) {
            int track = layout.rows * SLOT - 6;
            int thumb = y + ITEM_TOP + Math.round(track * (scroll / (float) maxScroll));
            graphics.fill(x + layout.scrollW - 20, thumb, x + layout.scrollW - 18, thumb + 6, 0xFFA8202E);
        }
        return hovered;
    }

    private static void advance() {
        int crystals = state.getInt("Crystals");
        switch (phase) {
            case BOARD_APPEARING -> { if (progress(BOARD_MS) >= 1) enter(Phase.CRYSTAL_APPEARING); }
            case CRYSTAL_APPEARING -> { if (progress(CRYSTAL_MS) >= 1) enter(Phase.IDLE); }
            case OPENING -> { if (progress(OPEN_MS) >= 1) enter(Phase.SPREADING); }
            case SPREADING -> { if (progress(SPREAD_MS) >= 1) enter(choosing ? Phase.CHOOSING : Phase.REVEAL); }
            case REVEAL -> { if (progress(REVEAL_MS) >= 1) enter(Phase.LEAVING); }
            case LEAVING -> {
                if (progress(LEAVE_MS) >= 1) {
                    shown = new ArrayList<>();
                    shownIds = new ArrayList<>();
                    shownOptions = new ArrayList<>();
                    choosing = false;
                    LIFT.clear();
                    enter(crystals > 0 ? Phase.RETURNING : Phase.SQUISH);
                }
            }
            case RETURNING -> { if (progress(RETURN_MS) >= 1) enter(Phase.IDLE); }
            case SQUISH -> { if (progress(SQUISH_MS) >= 1) enter(Phase.POOF); }
            case POOF -> { if (progress(POOF_MS) >= 1) enter(Phase.HIDDEN); }
            case IDLE -> { if (crystals == 0) enter(Phase.SQUISH); }
            default -> { }
        }
    }

    private static ItemStack renderBoard(GuiGraphics graphics, Layout layout, int mouseX, int mouseY, List<Component> tooltip) {
        if (phase == Phase.HIDDEN) return ItemStack.EMPTY;
        int x = layout.boardX, y = layout.boardY, cx = x + BOARD_W / 2, cy = y + BOARD_H / 2;
        if (phase == Phase.POOF) {
            int frame = Math.min(POOF_FRAMES - 1, (int) (progress(POOF_MS) * POOF_FRAMES));
            graphics.blit(texture("air_poof"), cx - POOF / 2, cy - POOF / 2, frame * POOF, 0, POOF, POOF,
                    POOF * POOF_FRAMES, POOF);
            return ItemStack.EMPTY;
        }
        float boardScale = phase == Phase.BOARD_APPEARING ? 0.1F + 0.9F * ease(progress(BOARD_MS))
                : phase == Phase.SQUISH ? Math.max(0.05F, 1 - ease(progress(SQUISH_MS))) : 1;
        graphics.pose().pushPose();
        graphics.pose().translate(cx, cy, 0);
        graphics.pose().scale(boardScale, boardScale, 1);
        blit(graphics, "desk", -BOARD_W / 2, -BOARD_H / 2, BOARD_W, BOARD_H);
        graphics.pose().popPose();
        if (phase == Phase.BOARD_APPEARING || phase == Phase.SQUISH) return ItemStack.EMPTY;

        int restX = cx - CRYSTAL_W / 2, restY = y + CRYSTAL_Y;
        CompoundTag crystal = state.getCompound("Crystal");
        int count = state.getInt("Crystals");
        if (phase == Phase.CRYSTAL_APPEARING || phase == Phase.IDLE || phase == Phase.OPEN_REQUEST || phase == Phase.RETURNING) {
            int offset = 0;
            if (phase == Phase.CRYSTAL_APPEARING) offset = Math.round((1 - ease(progress(CRYSTAL_MS))) * -12);
            else if (phase == Phase.RETURNING) offset = Math.round((1 - ease(progress(RETURN_MS))) * -28);
            else if (phase == Phase.IDLE && !ClientConfig.REDUCED_MOTION.get())
                offset = Math.round(Mth.sin(Util.getMillis() / 420F));
            blit(graphics, "crystal", restX, restY + offset, CRYSTAL_W, CRYSTAL_H);
            if (count > 1) graphics.drawCenteredString(Minecraft.getInstance().font, "×" + count, cx, y + BOARD_H - 8, 0xFFFFFF);
            if (phase == Phase.IDLE && inside(mouseX, mouseY, restX, restY, CRYSTAL_W, CRYSTAL_H)) {
                boolean random = crystal.getString("Type").equals("RANDOM");
                tooltip.add(random ? Component.translatable("rewardscroll.crystal.random")
                        : Component.translatable("rewardscroll.crystal.choice", crystal.getInt("Choose")));
                if (!crystal.getBoolean("CanOpen"))
                    tooltip.add(Component.translatable("rewardscroll.no_space").withStyle(net.minecraft.ChatFormatting.RED));
            }
            return ItemStack.EMPTY;
        }
        if (phase == Phase.OPENING) {
            float time = progress(OPEN_MS);
            int lift = Math.round(ease(time) * -6);
            blit(graphics, "crystal", restX, restY + lift, CRYSTAL_W, CRYSTAL_H);
            int frame = Math.min(3, (int) (time * 4));
            graphics.blit(texture("crystal_activation"), cx - 16, restY + lift + 5, frame * 32, 0, 32, 32, 128, 32);
            return ItemStack.EMPTY;
        }
        return renderItems(graphics, layout, mouseX, mouseY, tooltip, crystal);
    }

    private static List<String> selected(CompoundTag crystal) {
        return crystal.getList("Selected", Tag.TAG_STRING).stream().map(Tag::getAsString).toList();
    }

    private static int rowX(Layout layout, int index) {
        int visible = Math.min(shown.size(), BOARD_W / SLOT);
        return layout.boardX + (BOARD_W - visible * SLOT) / 2 + (index - optionScroll) * SLOT;
    }

    private static ItemStack renderItems(GuiGraphics graphics, Layout layout, int mouseX, int mouseY,
                                         List<Component> tooltip, CompoundTag crystal) {
        int visible = BOARD_W / SLOT;
        optionScroll = Mth.clamp(optionScroll, 0, Math.max(0, shown.size() - visible));
        int rowY = layout.boardY + 10;
        int centerX = layout.boardX + BOARD_W / 2 - SLOT / 2;
        float spread = phase == Phase.SPREADING ? ease(progress(SPREAD_MS)) : 1;
        float leaving = phase == Phase.LEAVING ? progress(LEAVE_MS) : 0;
        // While items leave, the state already describes the next crystal.
        List<String> selected = choosing && phase != Phase.LEAVING ? selected(crystal) : List.of();
        ItemStack hovered = ItemStack.EMPTY;
        for (int index = optionScroll; index < Math.min(shown.size(), optionScroll + visible); index++) {
            String id = choosing ? shownIds.get(index) : "";
            int sx = Math.round(Mth.lerp(spread, centerX, rowX(layout, index)));
            boolean chosen = selected.contains(id);
            boolean over = phase == Phase.CHOOSING && inside(mouseX, mouseY, sx, rowY - 10, SLOT, SLOT + 10);
            // A chosen item stays raised. Hover raises an unchosen item only while the cursor stays.
            float goal = choosing && (chosen || phase == Phase.LEAVING && LIFT.getOrDefault(id + index, 0F) > 6) ? 10
                    : over ? 4 : 0;
            float lift = LIFT.getOrDefault(id + index, goal);
            lift = ClientConfig.REDUCED_MOTION.get() ? goal : Mth.lerp(0.35F, lift, goal);
            LIFT.put(id + index, lift);
            int sy = rowY - Math.round(lift) + Math.round((1 - spread) * -6);
            if (chosen) {
                graphics.fill(sx + 3, rowY + 14, sx + 15, rowY + 16, 0x60000000);
                blit(graphics, "item_selected", sx - 1, sy - 1, 20, 20);
            }
            graphics.pose().pushPose();
            graphics.pose().translate(sx + 9, sy + 9, 0);
            float size = (1 - leaving) * (over && !chosen ? 1.1F : 1);
            graphics.pose().scale(size, size, 1);
            graphics.renderItem(shown.get(index), -8, -8);
            graphics.renderItemDecorations(Minecraft.getInstance().font, shown.get(index), -8, -8);
            graphics.pose().popPose();
            if (inside(mouseX, mouseY, sx, sy, SLOT, SLOT) && leaving == 0) {
                hovered = shown.get(index);
                if (choosing && shownOptions.get(index).size() > 1) {
                    tooltip.add(Component.translatable("rewardscroll.contains"));
                    shownOptions.get(index).forEach(stack -> tooltip.add(Component.literal(stack.getCount() + " × ")
                            .append(stack.getHoverName())));
                }
            }
        }
        if (choosing && phase != Phase.LEAVING) {
            int required = crystal.getInt("Choose");
            String text = selected.size() + "/" + required;
            graphics.drawCenteredString(Minecraft.getInstance().font, text, layout.boardX + BOARD_W / 2,
                    layout.boardY + BOARD_H - 8, 0xFFFFFF);
            if (inside(mouseX, mouseY, layout.boardX + BOARD_W / 2 - 12, layout.boardY + BOARD_H - 10, 24, 10))
                tooltip.add(Component.translatable("rewardscroll.progress", selected.size(), required));
        }
        return hovered;
    }

    private static float ease(float time) {
        return 1 - (1 - time) * (1 - time);
    }

    @SubscribeEvent
    public static void click(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getScreen() != active || state == null) return;
        Layout layout = layout(active);
        double mx = event.getMouseX() / layout.scale, my = event.getMouseY() / layout.scale;
        boolean onScroll = layout.rows > 0 && inside(mx, my, layout.scrollX, layout.scrollY, layout.scrollW, layout.scrollH);
        boolean onBoard = phase != Phase.HIDDEN
                && inside(mx, my, layout.boardX, layout.boardY - HEADROOM, BOARD_W, BOARD_H + HEADROOM);
        if (!onScroll && !onBoard) return;
        // The panel owns clicks inside its own bounds. Nothing passes to vanilla behind it.
        event.setCanceled(true);
        if (event.getButton() != 0 || requested != 0 && Util.getMillis() - requested < 3000
                || !Minecraft.getInstance().player.inventoryMenu.getCarried().isEmpty()) return;
        if (onScroll) {
            ListTag entries = state.getList("Entries", Tag.TAG_COMPOUND);
            int left = layout.scrollX + (layout.scrollW - layout.columns * SLOT) / 2;
            if (!inside(mx, my, left, layout.scrollY + ITEM_TOP, layout.columns * SLOT, layout.rows * SLOT)) return;
            int index = (scroll + (int) (my - layout.scrollY - ITEM_TOP) / SLOT) * layout.columns + (int) (mx - left) / SLOT;
            if (index >= entries.size()) return;
            CompoundTag row = entries.getCompound(index);
            if (!row.getBoolean("Fits")) { play(SoundEvents.VILLAGER_NO); return; }
            send(RewardNetwork.CLAIM, row.getUUID("Container"), row.getInt("Item"), "");
            play(SoundEvents.ITEM_PICKUP);
            return;
        }
        CompoundTag crystal = state.getCompound("Crystal");
        if (phase == Phase.IDLE && inside(mx, my, layout.boardX + BOARD_W / 2 - CRYSTAL_W / 2, layout.boardY + CRYSTAL_Y, CRYSTAL_W, CRYSTAL_H)) {
            if (!crystal.getBoolean("CanOpen")) { play(SoundEvents.VILLAGER_NO); return; }
            choosing = false;
            enter(Phase.OPEN_REQUEST);
            send(RewardNetwork.OPEN, crystal.getUUID("Id"), -1, "");
        } else if (phase == Phase.CHOOSING) {
            for (int index = optionScroll; index < Math.min(shown.size(), optionScroll + BOARD_W / SLOT); index++) {
                if (!inside(mx, my, rowX(layout, index), layout.boardY, SLOT, SLOT + 10)) continue;
                String id = shownIds.get(index);
                if (selected(crystal).size() + 1 >= crystal.getInt("Choose") && !selected(crystal).contains(id)) {
                    // Hold the raised items until the server acknowledges the complete bundle.
                    LIFT.put(id + index, 10F);
                    enter(Phase.COMMITTING);
                }
                send(RewardNetwork.SELECT, crystal.getUUID("Id"), -1, id);
                play(SoundEvents.AMETHYST_BLOCK_HIT);
                return;
            }
        }
    }

    @SubscribeEvent
    public static void scrolled(ScreenEvent.MouseScrolled.Pre event) {
        if (event.getScreen() != active || state == null) return;
        Layout layout = layout(active);
        double mx = event.getMouseX() / layout.scale, my = event.getMouseY() / layout.scale;
        int step = -(int) Math.signum(event.getScrollDelta());
        if (layout.rows > 0 && inside(mx, my, layout.scrollX, layout.scrollY, layout.scrollW, layout.scrollH)) {
            scroll = Math.max(0, scroll + step);
            event.setCanceled(true);
        } else if (phase != Phase.HIDDEN && inside(mx, my, layout.boardX, layout.boardY, BOARD_W, BOARD_H)) {
            optionScroll = Math.max(0, optionScroll + step);
            event.setCanceled(true);
        }
    }
}
