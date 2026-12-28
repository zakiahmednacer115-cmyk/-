package com.aiagent;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.ServerChatEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;

@Mod(AIAgentMod.ID)
public class AIAgentMod {
    public static final String ID = "aiagent";
    static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, ID);
    public static final RegistryObject<EntityType<AgentEntity>> AGENT = ENTITIES.register("agent",
        () -> EntityType.Builder.of(AgentEntity::new, MobCategory.MISC).sized(0.6f, 1.8f).build("agent"));

    public AIAgentMod() {
        var bus = FMLJavaModLoadingContext.get().getModEventBus();
        ENTITIES.register(bus);
        bus.addListener((EntityAttributeCreationEvent e) -> e.put(AGENT.get(), AgentEntity.attributes().build()));
        ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, Config.SPEC);

        var forge = MinecraftForge.EVENT_BUS;
        forge.addListener(this::commands);
        forge.addListener(this::chat);
        forge.addListener((ServerStartedEvent e) -> WebServer.start(e.getServer()));
        forge.addListener((ServerStoppingEvent e) -> { WebServer.stop(); Builder.reset(); });
        forge.addListener((TickEvent.ServerTickEvent e) -> {
            if (e.phase == TickEvent.Phase.END) Builder.tick();
        });
    }

    /** Only the world owner or operators may use the agent (protects the API key). */
    static boolean allowed(ServerPlayer p) {
        return p.hasPermissions(2) || p.server.isSingleplayerOwner(p.getGameProfile());
    }

    private void chat(ServerChatEvent e) {
        String text = e.getRawText().trim();
        if (!text.toLowerCase().startsWith("@ai") || !allowed(e.getPlayer())) return;
        e.setCanceled(true);
        Builder.say(e.getPlayer(), "أنت: " + text.substring(3).trim());
        run(e.getPlayer(), text.substring(3).trim());
    }

    static void run(ServerPlayer p, String text) {
        switch (text.toLowerCase()) {
            case "" -> Builder.say(p, "اكتب: @AI ثم الأمر");
            case "ok", "موافق" -> Builder.approve(p);
            case "undo", "تراجع" -> Builder.undo(p);
            case "cancel", "الغاء", "إلغاء" -> Builder.cancel(p);
            case "follow", "اتبعني" -> Builder.follow(p, true);
            case "stay", "انتظر هنا" -> Builder.follow(p, false);
            case "web" -> p.sendSystemMessage(Component.literal("§b[افتح صفحة المود]").withStyle(s ->
                s.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, WebServer.url()))));
            default -> Brain.ask(p, text, null);
        }
    }

    private void commands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("ai")
            .then(Commands.argument("text", StringArgumentType.greedyString()).executes(c -> {
                ServerPlayer p = c.getSource().getPlayerOrException();
                if (allowed(p)) run(p, StringArgumentType.getString(c, "text").trim());
                return 1;
            })));
    }
}
