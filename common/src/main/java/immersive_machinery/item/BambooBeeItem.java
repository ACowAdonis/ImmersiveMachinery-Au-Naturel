package immersive_machinery.item;

import immersive_machinery.config.Config;
import immersive_machinery.entity.BambooBee;
import immersive_machinery.entity.inventory.ItemStores;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;

public class BambooBeeItem extends MachineryItem {
    public static final String TAG = "ContainerPositions";

    public BambooBeeItem(Properties settings, VehicleConstructor constructor) {
        super(settings, constructor);
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level world, List<Component> tooltip, TooltipFlag context) {
        super.appendHoverText(stack, world, tooltip, context);

        ListTag positions = getPositions(stack);

        if (positions.isEmpty()) {
            tooltip.add(Component.translatable("gui.immersive_machinery.bamboo_bee.tooltip.help1"));
            tooltip.add(Component.translatable("gui.immersive_machinery.bamboo_bee.tooltip.help2"));
        } else {
            tooltip.add(Component.translatable("gui.immersive_machinery.bamboo_bee.tooltip.header", positions.size()));

            for (int i = 0; i < positions.size(); i++) {
                CompoundTag tag = positions.getCompound(i);
                String name = tag.getString("name");
                boolean input = tag.getBoolean("input");
                String key = "gui.immersive_machinery.bamboo_bee.tooltip." + (input ? "input" : "output");
                tooltip.add(
                        Component.translatable(key, Component.translatable(name)).withStyle(input ? ChatFormatting.GREEN : ChatFormatting.AQUA)
                );
            }
        }
    }

    @Override
    public @NotNull InteractionResult useOn(UseOnContext context) {
        if (!context.isSecondaryUseActive()) {
            return super.useOn(context);
        }

        Level level = context.getLevel();
        BlockPos pos = context.getClickedPos();

        if (!level.isClientSide()) {
            // Tested through ItemStores, not `instanceof Container`. The entity was migrated to the
            // item-handler capability but this was not, so a Create vault or a Sophisticated Storage
            // barrel -- neither of which implements Container -- fell into the branch below and
            // silently wiped the whole route instead of being marked.
            if (ItemStores.holdsItems(level, pos)) {
                String name = BuiltInRegistries.BLOCK.getKey(level.getBlockState(pos).getBlock()).toLanguageKey("block");
                recordPosition(context.getItemInHand(), pos, context.getPlayer(), name);
            } else {
                getPositions(context.getItemInHand()).clear();
                send("positions_cleared", context.getPlayer(), ChatFormatting.GOLD);
            }
        }
        return InteractionResult.SUCCESS;
    }

    private void recordPosition(ItemStack stack, BlockPos pos, Player player, String name) {
        get(stack, pos).ifPresentOrElse(
                containerTag -> {
                    if (containerTag.getBoolean("input")) {
                        containerTag.putBoolean("input", false);
                        send("position_output", player, ChatFormatting.GREEN);
                    } else {
                        remove(stack, pos);
                        send("position_removed", player, ChatFormatting.GRAY);
                    }
                },
                () -> {
                    // Refused here rather than in flight. A bee whose route exceeds the pathfinder's
                    // reach cannot report the problem: it simply stops, and if it had already
                    // collected the items it holds them. Far better to say so while marking.
                    int limit = Config.getInstance().bambooBeeMaxSpan;
                    int span = furthestFrom(stack, pos);
                    if (span > limit) {
                        sendArgs("position_too_far", player, ChatFormatting.RED, span, limit);
                        return;
                    }
                    add(stack, pos, name);
                    send("position_input", player, ChatFormatting.AQUA);
                }
        );
    }

    /** Distance from {@code pos} to the furthest already-marked container, or 0 if none. */
    private int furthestFrom(ItemStack stack, BlockPos pos) {
        ListTag list = getPositions(stack);
        double worst = 0.0;
        for (int i = 0; i < list.size(); i++) {
            BlockPos other = BlockPos.of(list.getCompound(i).getLong("pos"));
            worst = Math.max(worst, Math.sqrt(other.distSqr(pos)));
        }
        return (int) Math.ceil(worst);
    }

    private void send(String message, Player player, ChatFormatting formatting) {
        if (player != null) {
            player.sendSystemMessage(Component.translatable("gui.immersive_machinery.bamboo_bee." + message).withStyle(formatting));
        }
    }

    private void sendArgs(String message, Player player, ChatFormatting formatting, Object... args) {
        if (player != null) {
            player.sendSystemMessage(Component.translatable("gui.immersive_machinery.bamboo_bee." + message, args).withStyle(formatting));
        }
    }

    private ListTag getPositions(ItemStack stack) {
        CompoundTag tag = stack.getOrCreateTag();
        if (!tag.contains(TAG)) {
            tag.put(TAG, new ListTag());
        }
        return tag.getList(TAG, 10);
    }

    private void add(ItemStack stack, BlockPos pos, String name) {
        CompoundTag tag = new BambooBee.ContainerPosition(pos, name, true).toTag();
        getPositions(stack).add(tag);
    }

    private Optional<CompoundTag> get(ItemStack stack, BlockPos pos) {
        ListTag list = getPositions(stack);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag tag = list.getCompound(i);
            if (tag.getLong("pos") == pos.asLong()) {
                return Optional.of(tag);
            }
        }
        return Optional.empty();
    }

    private void remove(ItemStack stack, BlockPos pos) {
        ListTag list = getPositions(stack);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag tag = list.getCompound(i);
            if (tag.getLong("pos") == pos.asLong()) {
                list.remove(i);
                return;
            }
        }
    }
}
