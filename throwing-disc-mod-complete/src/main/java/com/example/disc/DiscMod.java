package com.example.disc;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import java.util.UUID;

public class DiscMod implements ModInitializer {
    enum Tier {
        WOODEN(Items.MUSIC_DISC_13, ChatFormatting.GOLD, 4.5f, 1.95f),
        COAL(Items.MUSIC_DISC_STAL, ChatFormatting.DARK_GRAY, 6f, 2.10f),
        COPPER(Items.MUSIC_DISC_BLOCKS, ChatFormatting.GOLD, 7.5f, 2.25f),
        LAPIS(Items.MUSIC_DISC_OTHERSIDE, ChatFormatting.BLUE, 7.5f, 2.70f),
        IRON(Items.MUSIC_DISC_STRAD, ChatFormatting.WHITE, 9f, 2.40f),
        DIAMOND(Items.MUSIC_DISC_WAIT, ChatFormatting.AQUA, 12f, 2.70f),
        NETHERITE(Items.MUSIC_DISC_11, ChatFormatting.DARK_PURPLE, 15f, 3.00f),
        RESIN(Items.MUSIC_DISC_PRECIPICE, ChatFormatting.GOLD, 6.75f, 2.10f),
        QUARTZ(Items.MUSIC_DISC_FAR, ChatFormatting.WHITE, 9f, 2.55f),
        AMETHYST(Items.MUSIC_DISC_MALL, ChatFormatting.LIGHT_PURPLE, 10.5f, 2.40f),
        GOD(Items.MUSIC_DISC_CHIRP, ChatFormatting.RED, 30f, 3.00f);

        final Item item;
        final ChatFormatting color;
        final float damage, speed;

        Tier(Item item, ChatFormatting color, float damage, float speed) {
            this.item = item;
            this.color = color;
            this.damage = damage;
            this.speed = speed;
        }

        String id() { return name().toLowerCase(); }

        ItemStack stack() {
            ItemStack s = new ItemStack(item);
            s.set(DataComponents.ITEM_MODEL, Identifier.fromNamespaceAndPath("discmod", id()));
            s.remove(DataComponents.JUKEBOX_PLAYABLE);
            CompoundTag tag = new CompoundTag();
            tag.putString("disc", id());
            s.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
            String title = name().charAt(0) + id().substring(1) + " Throwing Disc";
            Component label = this == GOD
                    ? Component.literal("GOD THROWING DISC")
                            .withStyle(st -> st.withColor(ChatFormatting.RED).withBold(true).withItalic(false))
                    : Component.literal(title).withStyle(color);
            s.set(DataComponents.CUSTOM_NAME, label);
            return s;
        }

        static Tier of(ItemStack s) {
            String id = s.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY)
                    .copyTag().getStringOr("disc", "");
            for (Tier t : values()) if (t.id().equals(id)) return t;
            return null;
        }
    }

    private final Map<UUID, Integer> nextThrow = new HashMap<>();

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, access, env) -> {
            var root = Commands.literal("disc")
                    .requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS));
            for (Tier t : Tier.values()) {
                root.then(Commands.literal(t.id()).executes(ctx -> {
                    ctx.getSource().getPlayerOrException().getInventory().add(t.stack());
                    return 1;
                }));
            }
            dispatcher.register(root);
        });

        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (!(player instanceof ServerPlayer sp)) return InteractionResult.PASS;
            ItemStack held = sp.getItemInHand(hand);
            Tier tier = Tier.of(held);
            if (tier == null) return InteractionResult.PASS;

            ServerLevel level = sp.level();
            int now = level.getServer().getTickCount();
            if (now < nextThrow.getOrDefault(sp.getUUID(), 0)) return InteractionResult.SUCCESS;

            float speed = tier.speed + 0.6f * enchant(held, "discmod:velocity");
            float damage = tier.damage + 3f * enchant(held, "discmod:impact");
            Disc disc = new Disc(level, sp, held.copyWithCount(1), damage, speed, tier == Tier.GOD);
            Vec3 look = sp.getLookAngle();
            disc.shoot(look.x, look.y, look.z, speed, 0f);
            level.addFreshEntity(disc);
            level.playSound(null, sp.getX(), sp.getY(), sp.getZ(),
                    SoundEvents.TRIDENT_THROW.value(), SoundSource.PLAYERS, 1f, 1.3f);
            nextThrow.put(sp.getUUID(), now + 20);
            return InteractionResult.SUCCESS;
        });
    }

    static int enchant(ItemStack stack, String id) {
        for (var e : stack.getEnchantments().entrySet()) {
            if (e.getKey().getRegisteredName().equals(id)) return e.getIntValue();
        }
        return 0;
    }

    static class Disc extends Snowball {
        private final float damage, speed;
        private final boolean homing;
        private final Set<Entity> alreadyHit = new HashSet<>();
        private int bounces = 0;

        Disc(ServerLevel level, LivingEntity owner, ItemStack stack,
             float damage, float speed, boolean homing) {
            super(level, owner, stack);
            this.damage = damage;
            this.speed = speed;
            this.homing = homing;
            if (homing) setNoGravity(true);
        }

        @Override
        public void tick() {
            if (homing && level() instanceof ServerLevel) {
                LivingEntity target = findTarget();
                if (target != null) {
                    Vec3 to = target.getBoundingBox().getCenter().subtract(position());
                    setDeltaMovement(to.normalize().scale(speed));
                    hurtMarked = true;
                }
            }
            super.tick();
            if (tickCount > 100) discard();
        }

        private LivingEntity findTarget() {
            LivingEntity best = null;
            double bestDist = Double.MAX_VALUE;
            for (LivingEntity e : level().getEntitiesOfClass(LivingEntity.class,
                    getBoundingBox().inflate(30))) {
                if (e == getOwner() || alreadyHit.contains(e) || e instanceof ArmorStand || !e.isAlive()) continue;
                if (e instanceof Player p && (p.isCreative() || p.isSpectator())) continue;
                if (getOwner() instanceof LivingEntity o
                        && (o.isAlliedTo(e) || !o.hasLineOfSight(e))) continue;
                double d = distanceToSqr(e);
                if (d < bestDist) {
                    best = e;
                    bestDist = d;
                }
            }
            return best;
        }

        @Override
        protected boolean canHitEntity(Entity e) {
            return !alreadyHit.contains(e) && super.canHitEntity(e);
        }

        // Bounce up to 5 times instead of breaking on the first hit
        @Override
        protected void onHit(HitResult result) {
            if (!(level() instanceof ServerLevel)) return;
            Vec3 v = getDeltaMovement();
            if (result instanceof BlockHitResult block && result.getType() == HitResult.Type.BLOCK) {
                Vec3 n = Vec3.atLowerCornerOf(block.getDirection().getUnitVec3i());
                v = v.subtract(n.scale(2 * v.dot(n)));
                setPos(position().add(n.scale(0.1)));
            } else if (result instanceof EntityHitResult entity) {
                if (entity.getEntity() == getOwner()) return;
                onHitEntity(entity);
                alreadyHit.add(entity.getEntity());
                v = v.scale(-1);
            } else {
                return;
            }
            setDeltaMovement(v.scale(0.8));
            hurtMarked = true;
            if (++bounces > 5) discard();
        }

        @Override
        protected void onHitEntity(EntityHitResult hit) {
            if (level() instanceof ServerLevel server) {
                hit.getEntity().hurtServer(server, damageSources().thrown(this, getOwner()), damage);
            }
        }
    }
}
