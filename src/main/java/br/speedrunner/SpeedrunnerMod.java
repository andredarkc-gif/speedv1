package br.speedrunner;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.command.CommandSource;
import net.minecraft.command.Commands;
import net.minecraft.command.arguments.EntityArgument;
import net.minecraft.entity.EntityClassification;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.text.StringTextComponent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.RegistryObject;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;

@Mod("speedrunnerai")
public class SpeedrunnerMod {
    public static final DeferredRegister<EntityType<?>> ENTITIES =
            DeferredRegister.create(ForgeRegistries.ENTITIES, "speedrunnerai");
    public static final RegistryObject<EntityType<SpeedrunnerEntity>> SPEEDRUNNER = ENTITIES.register("speedrunner",
            () -> EntityType.Builder.<SpeedrunnerEntity>of(SpeedrunnerEntity::new, EntityClassification.MISC)
                    .sized(0.6F, 1.8F).clientTrackingRange(10).build("speedrunner"));

    public SpeedrunnerMod() {
        IEventBus bus = FMLJavaModLoadingContext.get().getModEventBus();
        ENTITIES.register(bus);
        bus.addListener((EntityAttributeCreationEvent e) ->
                e.put(SPEEDRUNNER.get(), SpeedrunnerEntity.createAttributes().build()));
        bus.addListener((FMLClientSetupEvent e) -> ClientSetup.init());
        MinecraftForge.EVENT_BUS.addListener(this::commands);
    }

    private void commands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("speedrunner").requires(s -> s.hasPermission(2))
                .then(Commands.literal("invocar").executes(this::spawn))
                .then(Commands.literal("bussola")
                        .executes(c -> compass(c, c.getSource().getPlayerOrException()))
                        .then(Commands.argument("jogador", EntityArgument.player())
                                .executes(c -> compass(c, EntityArgument.getPlayer(c, "jogador")))))
                .then(Commands.literal("status").executes(c -> {
                    SpeedrunnerEntity s = SpeedrunnerEntity.current;
                    say(c, s == null || !s.isAlive() ? "Nenhum speedrunner carregado." : s.status());
                    return 1;
                }))
                .then(Commands.literal("remover").executes(c -> {
                    if (SpeedrunnerEntity.current != null) SpeedrunnerEntity.current.remove();
                    SpeedrunnerEntity.current = null;
                    say(c, "Speedrunner removido.");
                    return 1;
                })));
    }

    private static void say(CommandContext<CommandSource> c, String msg) {
        c.getSource().sendSuccess(new StringTextComponent(msg), false);
    }

    private int spawn(CommandContext<CommandSource> c) throws CommandSyntaxException {
        SpeedrunnerEntity old = SpeedrunnerEntity.current;
        if (old != null && old.isAlive() && old.getServer() == c.getSource().getServer()) {
            say(c, "Já existe um speedrunner. Use /speedrunner remover.");
            return 0;
        }
        ServerPlayerEntity p = c.getSource().getPlayerOrException();
        SpeedrunnerEntity s = SPEEDRUNNER.get().create(c.getSource().getLevel());
        s.moveTo(p.getX() + 2, p.getY(), p.getZ(), 0, 0);
        s.setCustomName(new StringTextComponent("Speedrunner"));
        s.setCustomNameVisible(true);
        s.setPersistenceRequired();
        c.getSource().getLevel().addFreshEntity(s);
        SpeedrunnerEntity.current = s;
        say(c, "Speedrunner invocado. Boa sorte, caçadores!");
        return 1;
    }

    private int compass(CommandContext<CommandSource> c, ServerPlayerEntity target) {
        ItemStack stack = new ItemStack(Items.COMPASS);
        stack.getOrCreateTag().putBoolean("SpeedrunnerCompass", true);
        stack.setHoverName(new StringTextComponent("Bússola do Caçador"));
        if (!target.addItem(stack)) target.drop(stack, false);
        say(c, "Bússola entregue a " + target.getName().getString());
        return 1;
    }
}
