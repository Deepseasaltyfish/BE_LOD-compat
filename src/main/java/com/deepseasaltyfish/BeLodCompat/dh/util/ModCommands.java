package com.deepseasaltyfish.BeLodCompat.dh.util;

import com.deepseasaltyfish.BeLodCompat.config.ModConfigs;
import com.deepseasaltyfish.BeLodCompat.dh.DhCompat;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

@EventBusSubscriber(modid = DhCompat.MODID)
public class ModCommands {

    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("belodcompat")
                .then(Commands.literal("showConfig").executes(ModCommands::showConfig)));
    }

    private static int showConfig(CommandContext<CommandSourceStack> ctx) {
        StringBuilder sb = new StringBuilder("Active detailPersistence: ")
                .append(ModConfigs.Session.PERSIST).append("\nConfigured values:\n");
        Field[] fields = ModConfigs.class.getDeclaredFields();
        for (Field field : fields) {
            if (Modifier.isStatic(field.getModifiers()) && !Modifier.isFinal(field.getModifiers())) {
                field.setAccessible(true);
                String name = field.getName();
                Object value;
                try {
                    if ("overrideIrRailBlockId".equals(name)) {
                        value = ModConfigs.getValidatedOverrideId();
                    } else {
                        value = field.get(null);
                    }
                } catch (IllegalAccessException e) {
                    value = "<error>";
                }
                sb.append(name).append(": ").append(value).append("\n");
            }
        }
        ctx.getSource().sendSuccess(() -> Component.literal(sb.toString()), false);
        return 1;
    }
}