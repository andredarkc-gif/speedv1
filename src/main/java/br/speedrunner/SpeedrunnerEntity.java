package br.speedrunner;

import net.minecraft.block.*;
import net.minecraft.block.PortalInfo;
import net.minecraft.entity.*;
import net.minecraft.entity.ai.attributes.AttributeModifierMap;
import net.minecraft.entity.ai.attributes.Attributes;
import net.minecraft.entity.ai.goal.SwimGoal;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.boss.dragon.phase.PhaseType;
import net.minecraft.entity.item.EnderCrystalEntity;
import net.minecraft.entity.item.ItemEntity;
import net.minecraft.entity.monster.BlazeEntity;
import net.minecraft.entity.monster.EndermanEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.entity.projectile.ArrowEntity;
import net.minecraft.inventory.EquipmentSlotType;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.*;
import net.minecraft.nbt.*;
import net.minecraft.potion.EffectInstance;
import net.minecraft.potion.Effects;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.*;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.util.text.ChatType;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.world.World;
import net.minecraft.world.gen.Heightmap;
import net.minecraft.world.gen.feature.structure.Structure;
import net.minecraft.world.server.ServerWorld;
import net.minecraft.world.server.TicketType;
import net.minecraftforge.common.util.ITeleporter;

import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;

public class SpeedrunnerEntity extends CreatureEntity {
    public static SpeedrunnerEntity current;
    private static final TicketType<ChunkPos> TICKET =
            TicketType.create("speedrunner", Comparator.comparingLong(ChunkPos::toLong), 100);

    private final Inventory inv = new Inventory(36);
    private final Set<BlockPos> ignored = new HashSet<>();
    private final List<BlockPos> frames = new ArrayList<>();
    private String doing = "começando";
    private BlockPos mineTarget, goal, exploreTo, portalPos;
    private int mineTicks, mineAge, stuckTicks, lavaSearch, scanIndex, endTicks, crystalShots;
    private Vector3d lastPos = Vector3d.ZERO;
    private UUID enemy;
    private boolean hunted, lit, finished;

    public SpeedrunnerEntity(EntityType<? extends CreatureEntity> type, World world) {
        super(type, world);
    }

    public static AttributeModifierMap.MutableAttribute createAttributes() {
        return MobEntity.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20)
                .add(Attributes.MOVEMENT_SPEED, 0.3)
                .add(Attributes.ATTACK_DAMAGE, 1)
                .add(Attributes.FOLLOW_RANGE, 48);
    }

    @Override
    protected void registerGoals() {
        goalSelector.addGoal(0, new SwimGoal(this));
    }

    @Override
    public boolean canChangeDimensions() {
        return false; // só viaja quando a própria IA decide
    }

    @Override
    public boolean removeWhenFarAway(double d) {
        return false;
    }

    public String status() {
        BlockPos p = blockPosition();
        return "Fazendo: " + doing + " | " + level.dimension().location().getPath() + " " + p.getX() + " " + p.getY()
                + " " + p.getZ() + " | vida " + (int) getHealth() + (hunted ? " | sabe que está sendo caçado" : "");
    }

    private void announce(String msg) {
        getServer().getPlayerList().broadcastMessage(
                new StringTextComponent("<Speedrunner> " + msg), ChatType.SYSTEM, Util.NIL_UUID);
    }

    // ---------------- ciclo principal ----------------

    @Override
    protected void customServerAiStep() {
        ServerWorld world = (ServerWorld) level;
        current = this;
        ChunkPos cp = new ChunkPos(blockPosition());
        world.getChunkSource().addRegionTicket(TICKET, cp, 3, cp);
        world.resetEmptyTime();

        if (tickCount % 20 == 0) updateCompasses();
        if (tickCount % 10 == 0) pickUpItems();
        if (tickCount % 60 == 0 && getHealth() < getMaxHealth()) heal(2);
        if (world.dimension() == World.NETHER) addEffect(new EffectInstance(Effects.FIRE_RESISTANCE, 100));
        if (getY() < 2 && world.dimension() == World.END) teleportTo(30, surface(30, 0), 0);
        if (finished) return;

        if (fightEnemy(world)) return;
        progress(world);
    }

    /** A linha lógica da speedrun: decide o próximo passo pelo que há no inventário. */
    private void progress(ServerWorld world) {
        if (world.dimension() == World.END) {
            theEnd(world);
            return;
        }
        craft();
        int rods = count(Items.BLAZE_ROD) * 2 + count(Items.BLAZE_POWDER) + count(Items.ENDER_EYE);
        int pearls = count(Items.ENDER_PEARL) + count(Items.ENDER_EYE);
        boolean readyForEnd = (rods >= 12 && pearls >= 12) || !frames.isEmpty();

        if (world.dimension() == World.NETHER) {
            if (rods < 12) huntBlazes(world);
            else if (pearls < 12) huntEndermen(world);
            else {
                doing = "voltando ao Overworld";
                travelDimension(World.OVERWORLD);
            }
            return;
        }
        if (readyForEnd) {
            stronghold(world);
        } else if (!has(Items.IRON_PICKAXE) && ((!has(Items.WOODEN_PICKAXE) && !has(Items.STONE_PICKAXE))
                || (count(Items.STICK) < 2 && count(Items.OAK_PLANKS) < 2))) {
            gather("pegando madeira", s -> s.is(BlockTags.LOGS));
        } else if (!has(Items.IRON_PICKAXE) && (!has(Items.STONE_PICKAXE) || !has(Items.FURNACE))) {
            gather("minerando pedra", s -> s.getBlock() == Blocks.STONE || s.getBlock() == Blocks.COBBLESTONE);
        } else if (count(Items.IRON_INGOT) + count(Items.IRON_ORE) < ironNeeded()) {
            gather("procurando ferro", s -> s.getBlock() == Blocks.IRON_ORE);
        } else if (has(Items.IRON_ORE) && !has(Items.COAL) && !has(Items.OAK_PLANKS)) {
            // sem combustível para fundir
            gather("pegando combustível", s -> s.getBlock() == Blocks.COAL_ORE || s.is(BlockTags.LOGS));
        } else if (!has(Items.FLINT_AND_STEEL)) {
            gather("procurando sílex", s -> s.getBlock() == Blocks.GRAVEL);
        } else {
            netherPortal(world);
        }
    }

    private int ironNeeded() {
        int n = 0;
        if (!has(Items.IRON_PICKAXE)) n += 3;
        if (!has(Items.IRON_SWORD) && !has(Items.DIAMOND_SWORD)) n += 2;
        if (!has(Items.FLINT_AND_STEEL)) n += 1;
        if (getItemBySlot(EquipmentSlotType.CHEST).isEmpty()) n += 8;
        if (hunted) { // armadura completa quando há caçadores
            if (getItemBySlot(EquipmentSlotType.HEAD).isEmpty()) n += 5;
            if (getItemBySlot(EquipmentSlotType.LEGS).isEmpty()) n += 7;
            if (getItemBySlot(EquipmentSlotType.FEET).isEmpty()) n += 4;
        }
        return n;
    }

    // ---------------- inventário e crafting ----------------

    private int count(Item i) {
        int n = inv.countItem(i);
        for (EquipmentSlotType s : EquipmentSlotType.values())
            if (getItemBySlot(s).getItem() == i) n += getItemBySlot(s).getCount();
        return n;
    }

    private boolean has(Item i) {
        return count(i) > 0;
    }

    private void give(ItemStack stack) {
        ItemStack rest = inv.addItem(stack);
        if (!rest.isEmpty()) spawnAtLocation(rest);
        equipBest();
    }

    private boolean make(Item out, int amount, Object... cost) {
        for (int i = 0; i < cost.length; i += 2)
            if (inv.countItem((Item) cost[i]) < (Integer) cost[i + 1]) return false;
        for (int i = 0; i < cost.length; i += 2) inv.removeItemType((Item) cost[i], (Integer) cost[i + 1]);
        give(new ItemStack(out, amount));
        return true;
    }

    private void craft() {
        if (tickCount % 10 != 0) return;
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.getItem().is(net.minecraft.tags.ItemTags.LOGS) && count(Items.OAK_PLANKS) < 16) {
                s.shrink(1);
                give(new ItemStack(Items.OAK_PLANKS, 4));
                return;
            }
        }
        if (count(Items.STICK) < 4 && make(Items.STICK, 4, Items.OAK_PLANKS, 2)) return;
        if (!has(Items.CRAFTING_TABLE) && !make(Items.CRAFTING_TABLE, 1, Items.OAK_PLANKS, 4)) return;
        if (!has(Items.WOODEN_PICKAXE) && !has(Items.STONE_PICKAXE) && !has(Items.IRON_PICKAXE))
            make(Items.WOODEN_PICKAXE, 1, Items.OAK_PLANKS, 3, Items.STICK, 2);
        if (!has(Items.STONE_PICKAXE) && !has(Items.IRON_PICKAXE))
            make(Items.STONE_PICKAXE, 1, Items.COBBLESTONE, 3, Items.STICK, 2);
        if (!has(Items.STONE_SWORD) && !has(Items.IRON_SWORD) && !has(Items.DIAMOND_SWORD))
            make(Items.STONE_SWORD, 1, Items.COBBLESTONE, 2, Items.STICK, 1);
        if (!has(Items.FURNACE)) make(Items.FURNACE, 1, Items.COBBLESTONE, 8);
        if (has(Items.FURNACE) && has(Items.IRON_ORE)) {
            Item fuel = has(Items.COAL) ? Items.COAL : Items.OAK_PLANKS;
            make(Items.IRON_INGOT, 1, Items.IRON_ORE, 1, fuel, 1);
        }
        if (!has(Items.IRON_PICKAXE)) make(Items.IRON_PICKAXE, 1, Items.IRON_INGOT, 3, Items.STICK, 2);
        else {
            if (!has(Items.FLINT_AND_STEEL)) make(Items.FLINT_AND_STEEL, 1, Items.IRON_INGOT, 1, Items.FLINT, 1);
            if (!has(Items.IRON_SWORD) && !has(Items.DIAMOND_SWORD))
                make(Items.IRON_SWORD, 1, Items.IRON_INGOT, 2, Items.STICK, 1);
            armor(EquipmentSlotType.CHEST, Items.IRON_CHESTPLATE, 8);
            if (hunted) {
                armor(EquipmentSlotType.LEGS, Items.IRON_LEGGINGS, 7);
                armor(EquipmentSlotType.HEAD, Items.IRON_HELMET, 5);
                armor(EquipmentSlotType.FEET, Items.IRON_BOOTS, 4);
            }
        }
    }

    private void armor(EquipmentSlotType slot, Item item, int iron) {
        if (getItemBySlot(slot).isEmpty()) make(item, 1, Items.IRON_INGOT, iron);
    }

    private void equipBest() {
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s.getItem() instanceof ArmorItem) {
                ArmorItem a = (ArmorItem) s.getItem();
                ItemStack old = getItemBySlot(a.getSlot());
                if (old.isEmpty() || (old.getItem() instanceof ArmorItem
                        && ((ArmorItem) old.getItem()).getDefense() < a.getDefense())) {
                    setItemSlot(a.getSlot(), s.copy());
                    inv.setItem(i, old.copy());
                }
            }
        }
    }

    private void hold(Item... options) {
        for (Item item : options) {
            if (getMainHandItem().getItem() == item) return;
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack s = inv.getItem(i);
                if (s.getItem() == item) {
                    ItemStack old = getMainHandItem().copy();
                    setItemSlot(EquipmentSlotType.MAINHAND, s.copy());
                    inv.setItem(i, old);
                    return;
                }
            }
        }
    }

    private void pickUpItems() {
        for (ItemEntity e : level.getEntitiesOfClass(ItemEntity.class, getBoundingBox().inflate(2.5))) {
            if (e.isAlive()) {
                ItemStack rest = inv.addItem(e.getItem().copy());
                if (rest.isEmpty()) e.remove();
                else e.setItem(rest);
                equipBest();
            }
        }
    }

    // ---------------- mineração e movimento ----------------

    private void gather(String what, Predicate<BlockState> wanted) {
        doing = what;
        if (mineTarget != null && (!wanted.test(level.getBlockState(mineTarget)) || ++mineAge > 600)) {
            if (mineAge > 600) ignored.add(mineTarget);
            mineTarget = null;
        }
        if (mineTarget == null && tickCount % 20 == 0) {
            mineTarget = findBlock(wanted);
            mineTicks = mineAge = 0;
        }
        if (mineTarget == null) {
            explore();
            return;
        }
        if (distanceToSqr(Vector3d.atCenterOf(mineTarget)) > 20) {
            moveToward(mineTarget);
            return;
        }
        getNavigation().stop();
        hold(Items.IRON_PICKAXE, Items.STONE_PICKAXE, Items.WOODEN_PICKAXE);
        getLookControl().setLookAt(mineTarget.getX() + 0.5, mineTarget.getY() + 0.5, mineTarget.getZ() + 0.5);
        swing(Hand.MAIN_HAND);
        level.destroyBlockProgress(getId(), mineTarget, Math.min(9, mineTicks / 2));
        if (++mineTicks >= 20) {
            breakBlock(mineTarget);
            mineTarget = null;
        }
    }

    private BlockPos findBlock(Predicate<BlockState> wanted) {
        BlockPos me = blockPosition(), best = null;
        double bestDist = Double.MAX_VALUE;
        int low = Math.max(1, me.getY() - 40), high = Math.min(250, me.getY() + 10);
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int x = -20; x <= 20; x++)
            for (int z = -20; z <= 20; z++)
                for (int y = low; y <= high; y++) {
                    m.set(me.getX() + x, y, me.getZ() + z);
                    double d = m.distSqr(me);
                    if (d < bestDist && wanted.test(level.getBlockState(m)) && !ignored.contains(m)) {
                        best = m.immutable();
                        bestDist = d;
                    }
                }
        return best;
    }

    private boolean breakable(BlockPos p) {
        BlockState s = level.getBlockState(p);
        return !s.isAir() && s.getDestroySpeed(level, p) >= 0 && s.getFluidState().isEmpty()
                && s.getBlock() != Blocks.END_PORTAL_FRAME && s.getBlock() != Blocks.NETHER_PORTAL;
    }

    private void breakBlock(BlockPos p) {
        if (!breakable(p)) return;
        BlockState s = level.getBlockState(p);
        for (ItemStack drop : Block.getDrops(s, (ServerWorld) level, p, level.getBlockEntity(p), this, getMainHandItem()))
            give(drop);
        level.destroyBlock(p, false);
    }

    private void explore() {
        if (exploreTo == null || distanceToSqr(exploreTo.getX(), getY(), exploreTo.getZ()) < 25 || tickCount % 1200 == 0) {
            double a = random.nextDouble() * Math.PI * 2;
            int x = (int) (getX() + Math.cos(a) * 80), z = (int) (getZ() + Math.sin(a) * 80);
            int y = level.dimension() == World.OVERWORLD ? surface(x, z) : blockPosition().getY();
            exploreTo = new BlockPos(x, y, z);
        }
        moveToward(exploreTo);
    }

    private int surface(int x, int z) {
        level.getChunk(x >> 4, z >> 4);
        return level.getHeight(Heightmap.Type.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    /** Anda; se travar, cava, faz escada ou ponte na direção do destino. */
    private void moveToward(BlockPos target) {
        double dx = target.getX() + 0.5 - getX(), dz = target.getZ() + 0.5 - getZ();
        double flat = Math.sqrt(dx * dx + dz * dz);
        if (tickCount % 10 == 0) {
            if (flat > 20) {
                int x = (int) (getX() + dx / flat * 16), z = (int) (getZ() + dz / flat * 16);
                int y = level.dimension() == World.OVERWORLD ? surface(x, z) : blockPosition().getY();
                getNavigation().moveTo(x, y, z, 1.1);
            } else {
                getNavigation().moveTo(target.getX() + 0.5, target.getY(), target.getZ() + 0.5, 1.0);
            }
        }
        if (++stuckTicks < 25) return;
        stuckTicks = 0;
        boolean stuck = position().distanceToSqr(lastPos) < 2;
        lastPos = position();
        if (stuck) digStep(target);
    }

    private void digStep(BlockPos target) {
        BlockPos me = blockPosition();
        int dy = target.getY() - me.getY();
        Direction d = Direction.getNearest(target.getX() - me.getX(), 0.0, target.getZ() - me.getZ());
        BlockPos next = me.relative(d);
        if (Math.abs(target.getX() - me.getX()) + Math.abs(target.getZ() - me.getZ()) <= 1) next = me;
        if (dy > 1) next = next.above();
        else if (dy < -1) next = next.below();

        hold(Items.IRON_PICKAXE, Items.STONE_PICKAXE, Items.WOODEN_PICKAXE);
        if (dy > 1) breakBlock(me.above(2));
        breakBlock(next.above(2));
        breakBlock(next.above());
        breakBlock(next);
        BlockPos floor = next.below();
        if (!level.getBlockState(floor).getMaterial().blocksMotion() || level.getFluidState(floor).is(FluidTags.LAVA))
            level.setBlockAndUpdate(floor, Blocks.COBBLESTONE.defaultBlockState());
        if (!level.getBlockState(next).getMaterial().blocksMotion()) {
            swing(Hand.MAIN_HAND);
            getNavigation().stop();
            teleportTo(next.getX() + 0.5, next.getY(), next.getZ() + 0.5);
        }
    }

    // ---------------- Nether ----------------

    private void netherPortal(ServerWorld world) {
        doing = "procurando lava para o portal";
        if (portalPos == null) {
            if (goal == null && tickCount % 40 == 0)
                goal = findBlock(s -> s.getFluidState().is(FluidTags.LAVA) && s.getFluidState().isSource());
            lavaSearch++;
            if (goal == null && lavaSearch < 3600) {
                explore();
                return;
            }
            if (goal != null && distanceToSqr(Vector3d.atCenterOf(goal)) > 36 && lavaSearch < 4800) {
                moveToward(goal);
                return;
            }
            buildPortal(world, blockPosition().offset(2, 0, 0));
            goal = null;
            announce("Portal pronto. Indo para o Nether!");
        }
        if (distanceToSqr(Vector3d.atCenterOf(portalPos)) > 9) moveToward(portalPos);
        else travelDimension(World.NETHER);
    }

    private void buildPortal(ServerWorld world, BlockPos base) {
        for (int x = -1; x <= 2; x++)
            for (int y = -1; y <= 3; y++) {
                BlockPos p = base.offset(x, y, 0);
                boolean frame = x == -1 || x == 2 || y == -1 || y == 3;
                if (frame) world.setBlock(p, Blocks.OBSIDIAN.defaultBlockState(), 18);
                else world.setBlock(p, Blocks.NETHER_PORTAL.defaultBlockState()
                        .setValue(NetherPortalBlock.AXIS, Direction.Axis.X), 18);
            }
        portalPos = base;
    }

    private void travelDimension(RegistryKey<World> key) {
        ServerWorld dest = getServer().getLevel(key);
        BlockPos spot;
        if (key == World.NETHER) {
            spot = safeSpot(dest, blockPosition().getX() / 8, blockPosition().getZ() / 8);
        } else if (key == World.END) {
            spot = new BlockPos(100, 49, 0);
            dest.getChunk(spot);
            for (BlockPos p : BlockPos.betweenClosed(spot.offset(-2, -1, -2), spot.offset(2, -1, 2)))
                dest.setBlockAndUpdate(p.immutable(), Blocks.OBSIDIAN.defaultBlockState());
        } else {
            spot = portalPos != null ? portalPos : dest.getSharedSpawnPos();
        }
        mineTarget = goal = exploreTo = null;
        ignored.clear();
        getNavigation().stop();
        ChunkPos cp = new ChunkPos(spot);
        dest.getChunkSource().addRegionTicket(TICKET, cp, 3, cp);
        dest.resetEmptyTime();
        Vector3d pos = new Vector3d(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
        Entity moved = changeDimension(dest, new ITeleporter() {
            @Override
            public PortalInfo getPortalInfo(Entity e, ServerWorld w, Function<ServerWorld, PortalInfo> def) {
                return new PortalInfo(pos, Vector3d.ZERO, yRot, xRot);
            }
        });
        if (moved instanceof SpeedrunnerEntity) current = (SpeedrunnerEntity) moved;
    }

    private BlockPos safeSpot(ServerWorld w, int x, int z) {
        w.getChunk(x >> 4, z >> 4);
        for (int y = 34; y < 100; y++) {
            BlockPos p = new BlockPos(x, y, z);
            if (w.getBlockState(p.below()).getMaterial().blocksMotion() && w.isEmptyBlock(p) && w.isEmptyBlock(p.above()))
                return p;
        }
        BlockPos p = new BlockPos(x, 70, z);
        w.setBlockAndUpdate(p.below(), Blocks.OBSIDIAN.defaultBlockState());
        w.setBlockAndUpdate(p, Blocks.AIR.defaultBlockState());
        w.setBlockAndUpdate(p.above(), Blocks.AIR.defaultBlockState());
        return p;
    }

    private void huntBlazes(ServerWorld world) {
        doing = "indo à fortaleza / caçando blazes";
        if (goal == null) goal = world.findNearestMapFeature(Structure.NETHER_BRIDGE, blockPosition(), 100, false);
        if (goal != null && distanceToSqr(goal.getX(), getY(), goal.getZ()) > 1600) {
            moveToward(new BlockPos(goal.getX(), 64, goal.getZ()));
            return;
        }
        hunt(world, BlazeEntity.class, EntityType.BLAZE, Items.BLAZE_ROD);
    }

    private void huntEndermen(ServerWorld world) {
        doing = "caçando endermen";
        hunt(world, EndermanEntity.class, EntityType.ENDERMAN, Items.ENDER_PEARL);
    }

    private <T extends MobEntity> void hunt(ServerWorld world, Class<T> cls, EntityType<T> type, Item drop) {
        List<T> list = world.getEntitiesOfClass(cls, getBoundingBox().inflate(24));
        if (list.isEmpty()) {
            // sem jogador por perto o jogo não gera monstros, então o mod gera um
            if (tickCount % 100 == 0) {
                T mob = type.create(world);
                BlockPos p = blockPosition().offset(random.nextInt(7) - 3, 1, random.nextInt(7) - 3);
                mob.moveTo(p.getX() + 0.5, p.getY(), p.getZ() + 0.5, 0, 0);
                world.addFreshEntity(mob);
            }
            return;
        }
        T mob = list.get(0);
        if (attack(mob) && !mob.isAlive()) give(new ItemStack(drop, 1));
    }

    private boolean attack(LivingEntity t) {
        hold(Items.DIAMOND_SWORD, Items.IRON_SWORD, Items.STONE_SWORD);
        getLookControl().setLookAt(t, 30, 30);
        if (distanceToSqr(t) > 9) {
            if (tickCount % 10 == 0) getNavigation().moveTo(t, 1.25);
            return false;
        }
        if (tickCount % 12 != 0) return false;
        swing(Hand.MAIN_HAND);
        return doHurtTarget(t);
    }

    // ---------------- Fortaleza subterrânea e The End ----------------

    private void stronghold(ServerWorld world) {
        while (has(Items.BLAZE_ROD) && count(Items.BLAZE_POWDER) + count(Items.ENDER_EYE) < 12)
            make(Items.BLAZE_POWDER, 2, Items.BLAZE_ROD, 1);
        while (make(Items.ENDER_EYE, 1, Items.BLAZE_POWDER, 1, Items.ENDER_PEARL, 1)) { }

        doing = "indo para o stronghold";
        if (goal == null) goal = world.findNearestMapFeature(Structure.STRONGHOLD, blockPosition(), 100, false);
        if (goal == null) return;
        if (frames.size() < 12) {
            if (distanceToSqr(goal.getX(), getY(), goal.getZ()) > 400) {
                moveToward(new BlockPos(goal.getX(), surface(goal.getX(), goal.getZ()), goal.getZ()));
            } else {
                scanFrames(world);
            }
            return;
        }
        int x = 0, y = 0, z = 0;
        for (BlockPos p : frames) { x += p.getX(); y += p.getY(); z += p.getZ(); }
        BlockPos center = new BlockPos(Math.round(x / 12F), y / 12, Math.round(z / 12F));
        doing = "indo para a sala do portal";
        if (distanceToSqr(Vector3d.atCenterOf(center)) > 16) {
            moveToward(center.above());
            return;
        }
        for (BlockPos p : frames) {
            BlockState s = world.getBlockState(p);
            if (s.getBlock() == Blocks.END_PORTAL_FRAME && !s.getValue(EndPortalFrameBlock.HAS_EYE)) {
                world.setBlockAndUpdate(p, s.setValue(EndPortalFrameBlock.HAS_EYE, true));
                inv.removeItemType(Items.ENDER_EYE, 1);
            }
        }
        for (int i = -1; i <= 1; i++)
            for (int j = -1; j <= 1; j++)
                world.setBlock(center.offset(i, 0, j), Blocks.END_PORTAL.defaultBlockState(), 2);
        announce("Portal do End aberto!");
        travelDimension(World.END);
    }

    /** Procura a sala do portal, um chunk por tick. */
    private void scanFrames(ServerWorld world) {
        doing = "procurando a sala do portal";
        int side = 17;
        if (scanIndex == 0) frames.clear();
        if (scanIndex >= side * side) {
            scanIndex = 0;
            return;
        }
        int cx = (goal.getX() >> 4) + scanIndex % side - 8, cz = (goal.getZ() >> 4) + scanIndex / side - 8;
        scanIndex++;
        world.getChunk(cx, cz);
        for (BlockPos p : BlockPos.betweenClosed(cx * 16, 5, cz * 16, cx * 16 + 15, 70, cz * 16 + 15))
            if (world.getBlockState(p).getBlock() == Blocks.END_PORTAL_FRAME) frames.add(p.immutable());
    }

    private void theEnd(ServerWorld world) {
        if (endTicks++ == 0) {
            teleportTo(30, surface(30, 0), 0);
            return;
        }
        ChunkPos center = new ChunkPos(0, 0);
        world.getChunkSource().addRegionTicket(TICKET, center, 8, center);
        if (endTicks < 100) return; // espera os chunks carregarem
        List<EnderCrystalEntity> crystals = world.getEntitiesOfClass(EnderCrystalEntity.class,
                getBoundingBox().inflate(128, 200, 128));
        if (!crystals.isEmpty()) {
            doing = "destruindo cristais";
            if (tickCount % 30 == 0) {
                EnderCrystalEntity c = crystals.get(0);
                shoot(c);
                if (++crystalShots >= 3) { // cristal enjaulado ou longe demais
                    c.hurt(DamageSource.mobAttack(this), 1);
                    crystalShots = 0;
                }
            }
            return;
        }
        List<EnderDragonEntity> dragons = world.getDragons();
        if (dragons.isEmpty()) {
            doing = "esperando o dragão";
            if (endTicks > 200 && endTicks % 200 == 0 && world.players().isEmpty()) {
                EnderDragonEntity d = EntityType.ENDER_DRAGON.create(world);
                d.getPhaseManager().setPhase(PhaseType.HOLDING_PATTERN);
                d.moveTo(0, 128, 0, 0, 0);
                world.addFreshEntity(d);
            }
            return;
        }
        doing = "atacando o Ender Dragon";
        EnderDragonEntity dragon = dragons.get(0);
        if (tickCount % 30 == 0) {
            shoot(dragon);
            // o dragão ignora dano de mobs; dano de explosão é aceito
            dragon.hurt(dragon.head, DamageSource.explosion(this), 8);
            if (dragon.getHealth() <= 1) { // vida 1 = animação de morte
                finished = true;
                doing = "zerou o jogo";
                announce("GG! Zerei o jogo. Os caçadores perderam.");
            }
        }
    }

    private void shoot(Entity t) {
        hold(Items.BOW);
        getLookControl().setLookAt(t, 90, 90);
        swing(Hand.MAIN_HAND);
        ArrowEntity arrow = new ArrowEntity(level, this);
        double dx = t.getX() - getX(), dz = t.getZ() - getZ();
        double dy = t.getY() - arrow.getY() + Math.sqrt(dx * dx + dz * dz) * 0.1;
        arrow.shoot(dx, dy, dz, 3.0F, 0.5F);
        level.addFreshEntity(arrow);
    }

    // ---------------- caçadores ----------------

    private boolean isHunter(PlayerEntity p) {
        for (int i = 0; i < p.inventory.getContainerSize(); i++) {
            ItemStack s = p.inventory.getItem(i);
            if (s.getItem() == Items.COMPASS && s.getTag() != null && s.getTag().getBoolean("SpeedrunnerCompass"))
                return true;
        }
        return false;
    }

    private void updateCompasses() {
        for (ServerPlayerEntity p : getServer().getPlayerList().getPlayers()) {
            boolean found = false;
            for (int i = 0; i < p.inventory.getContainerSize(); i++) {
                ItemStack s = p.inventory.getItem(i);
                if (s.getItem() != Items.COMPASS || s.getTag() == null
                        || !s.getTag().getBoolean("SpeedrunnerCompass")) continue;
                found = true;
                s.getTag().put("LodestonePos", NBTUtil.writeBlockPos(blockPosition()));
                s.getTag().putString("LodestoneDimension", level.dimension().location().toString());
                s.getTag().putBoolean("LodestoneTracked", false);
            }
            if (found && !hunted) {
                hunted = true;
                announce("Então tem caçador na área... vou me preparar.");
            }
            if (found && p.getMainHandItem().getItem() == Items.COMPASS) {
                String info = p.level == level ? (int) p.distanceTo(this) + " blocos"
                        : "está em " + level.dimension().location().getPath();
                p.displayClientMessage(new StringTextComponent("Speedrunner: " + info), true);
            }
        }
    }

    /** Só luta contra quem tem a bússola e atacou ou chegou muito perto. */
    private boolean fightEnemy(ServerWorld world) {
        if (tickCount % 10 == 0 && enemy == null) {
            for (PlayerEntity p : world.players())
                if (!p.isCreative() && !p.isSpectator() && distanceToSqr(p) < 36 && isHunter(p)) enemy = p.getUUID();
        }
        if (enemy == null) return false;
        PlayerEntity p = world.getPlayerByUUID(enemy);
        if (p == null || !p.isAlive() || p.isCreative() || p.isSpectator() || distanceToSqr(p) > 900) {
            enemy = null;
            return false; // os itens dropados são recolhidos por pickUpItems
        }
        doing = "lutando com " + p.getName().getString();
        if (getHealth() < 6) { // foge para recuperar vida
            if (tickCount % 10 == 0) {
                Vector3d away = position().add(position().subtract(p.position()).normalize().scale(10));
                getNavigation().moveTo(away.x, away.y, away.z, 1.35);
            }
            return true;
        }
        attack(p);
        return true;
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (source.getEntity() instanceof PlayerEntity && isHunter((PlayerEntity) source.getEntity())) {
            hunted = true;
            enemy = source.getEntity().getUUID();
        }
        return super.hurt(source, amount);
    }

    @Override
    public void die(DamageSource source) {
        super.die(source);
        if (level.isClientSide) return;
        announce("Morri... os caçadores venceram.");
        for (int i = 0; i < inv.getContainerSize(); i++) spawnAtLocation(inv.removeItemNoUpdate(i));
        for (EquipmentSlotType s : EquipmentSlotType.values()) {
            spawnAtLocation(getItemBySlot(s).copy());
            setItemSlot(s, ItemStack.EMPTY);
        }
        current = null;
    }

    @Override
    protected void dropCustomDeathLoot(DamageSource source, int looting, boolean byPlayer) {
        // o die() já solta tudo
    }

    // ---------------- salvar ----------------

    @Override
    public void addAdditionalSaveData(CompoundNBT tag) {
        super.addAdditionalSaveData(tag);
        ListNBT list = new ListNBT();
        for (int i = 0; i < inv.getContainerSize(); i++)
            if (!inv.getItem(i).isEmpty()) list.add(inv.getItem(i).save(new CompoundNBT()));
        tag.put("Inv", list);
        if (portalPos != null) tag.putLong("Portal", portalPos.asLong());
        tag.putBoolean("Hunted", hunted);
        tag.putBoolean("Finished", finished);
    }

    @Override
    public void readAdditionalSaveData(CompoundNBT tag) {
        super.readAdditionalSaveData(tag);
        ListNBT list = tag.getList("Inv", 10);
        for (int i = 0; i < list.size(); i++) inv.addItem(ItemStack.of(list.getCompound(i)));
        if (tag.contains("Portal")) portalPos = BlockPos.of(tag.getLong("Portal"));
        hunted = tag.getBoolean("Hunted");
        finished = tag.getBoolean("Finished");
    }
}
