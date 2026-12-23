package br.speedrunner;

import net.minecraft.client.renderer.entity.BipedRenderer;
import net.minecraft.client.renderer.entity.EntityRendererManager;
import net.minecraft.client.renderer.entity.layers.BipedArmorLayer;
import net.minecraft.client.renderer.entity.model.BipedModel;
import net.minecraft.client.renderer.entity.model.PlayerModel;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.client.registry.RenderingRegistry;

public class ClientSetup {
    public static void init() {
        RenderingRegistry.registerEntityRenderingHandler(SpeedrunnerMod.SPEEDRUNNER.get(), Renderer::new);
    }

    static class Renderer extends BipedRenderer<SpeedrunnerEntity, PlayerModel<SpeedrunnerEntity>> {
        Renderer(EntityRendererManager m) {
            super(m, new PlayerModel<>(0.0F, false), 0.5F);
            addLayer(new BipedArmorLayer<>(this, new BipedModel<>(0.5F), new BipedModel<>(1.0F)));
        }

        @Override
        public ResourceLocation getTextureLocation(SpeedrunnerEntity e) {
            return new ResourceLocation("textures/entity/steve.png");
        }
    }
}
