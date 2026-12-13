package com.aether.minions.command;

import com.aether.command.annotation.Sub;
import com.aether.command.bridge.AetherCommandBridge;
import com.aether.config.core.ConfigManager;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.node.ConfigNode;
import com.aether.config.paper.MessageBundle;
import com.aether.config.yaml.YamlFormat;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.text.SafeMiniMessage;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class CommandLocalizationTest {
    @Test
    void everySubcommandHasAKeyInBothBundledLanguages() throws Exception {
        for (String lang : List.of("lang/en_US.yml", "lang/zh_CN.yml")) {
            ConfigNode.MapNode yaml;
            try (var input = new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/" + lang)),
                    StandardCharsets.UTF_8)) {
                yaml = YamlFormat.create().parse(lang, input, new ConfigDiagnostics());
            }
            for (Class<?> type : List.of(MinionCommands.PlayerCommands.class, MinionCommands.AdminCommands.class)) {
                for (var method : type.getDeclaredMethods()) {
                    Sub sub = method.getAnnotation(Sub.class);
                    if (sub != null) {
                        assertTrue(sub.desc().matches("command\\.desc\\.[a-z0-9-]+"), method::toString);
                        assertTrue(isYamlString(yaml, sub.desc()), () -> lang + " is missing " + sub.desc());
                    }
                }
            }
        }
    }

    @Test
    void registeredHelpAndInvalidArgumentFollowPlayerLocale(@TempDir Path lang) throws Exception {
        var bundle = MessageBundle.builder(ConfigManager.builder().format(YamlFormat.create()).build(), lang)
                .defaults(path -> getClass().getClassLoader().getResourceAsStream(path),
                        "lang/en_US.yml", "lang/zh_CN.yml").load();
        var commands = com.aether.command.AetherCommands.builder(null)
                .messages(AetherCommandBridge.messages(bundle)).build();
        var runtime = mock(MinionRuntime.class);
        var config = mock(PluginConfig.class);
        var main = mock(MainConfig.class);
        when(runtime.config()).thenReturn(config);
        when(config.main()).thenReturn(main);
        when(main.commands()).thenReturn(MainConfig.CommandSettings.DEFAULT);
        new MinionCommands(null, runtime, null, null).registerInto(commands);
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.getRoot().addChild(commands.buildRootNode("root:minion").orElseThrow());
        dispatcher.getRoot().addChild(commands.buildRootNode("root:aetherminions").orElseThrow());

        for (Locale locale : List.of(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
            boolean zh = locale.equals(Locale.SIMPLIFIED_CHINESE);
            var player = mock(Player.class);
            when(player.locale()).thenReturn(locale);
            when(player.hasPermission(anyString())).thenReturn(true);
            var source = mock(CommandSourceStack.class);
            when(source.getSender()).thenReturn(player);

            assertEquals(1, dispatcher.execute("minion help", source));
            var messages = ArgumentCaptor.forClass(Component.class);
            verify(player, atLeast(2)).sendMessage(messages.capture());
            var lines = messages.getAllValues().stream().map(SafeMiniMessage::plainText).toList();
            assertTrue(lines.getFirst().contains(zh ? "命令帮助" : "Help"), lines::toString);
            assertTrue(lines.stream().skip(1).anyMatch(line -> line.contains(zh ? "工偶" : "minion")), lines::toString);
            assertTrue(lines.stream().noneMatch(line -> line.contains("AetherMinions") || line.contains("command.desc.")
                    || line.contains("<desc>") || line.contains("<root>")), lines::toString);

            String error = assertThrows(CommandSyntaxException.class,
                    () -> dispatcher.execute("aetherminions give target missing", source)).getRawMessage().getString();
            assertTrue(error.contains(zh ? "未知的工偶职业" : "Unknown minion job"), error);
            assertTrue(error.contains("missing"), error);
            assertFalse(error.contains("AetherMinions") || error.contains("<"), error);
            String moduleError = assertThrows(CommandSyntaxException.class,
                    () -> dispatcher.execute("aetherminions giveupgrade target missing", source)).getRawMessage().getString();
            assertTrue(moduleError.contains(zh ? "未知的工偶升级模块" : "Unknown upgrade module"), moduleError);
            assertTrue(moduleError.contains("missing"), moduleError);
            assertFalse(moduleError.contains("AetherMinions") || moduleError.contains("<"), moduleError);
        }
    }

    private static boolean isYamlString(ConfigNode.MapNode root, String dotPath) {
        ConfigNode cur = root;
        for (String seg : dotPath.split("\\.")) {
            if (!(cur instanceof ConfigNode.MapNode m)) return false;
            cur = m.child(seg);
        }
        return cur instanceof ConfigNode.ScalarNode s && s.value() instanceof String;
    }
}
