package com.aether.minions.config;

import com.aether.config.core.AetherDataLayout;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.AetherMessageService;
import com.aether.config.paper.MessageBundle;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/**
 * Plugin localization facade backed by {@link AetherMessageService} and {@link MessageBundle}.
 */
public final class MessageService {

    private final AetherMessageService<MessagesConfig> delegate;

    public MessageService() {
        this.delegate = new AetherMessageService<>(
            MessagesConfig.DEFAULT.messages(),
            MessagesConfig.DEFAULT.prefix()
        );
    }

    public MessageService(
        ConfigManager configManager,
        Path dataDirectory,
        ResourceProvider resourceProvider
    ) {
        this(configManager, dataDirectory, resourceProvider, AetherDataLayout.DEFAULT_LOCALE);
    }

    public MessageService(
        ConfigManager configManager,
        Path dataDirectory,
        ResourceProvider resourceProvider,
        @Nullable String locale
    ) {
        AetherDataLayout layout = AetherDataLayout.of(dataDirectory);
        String resolved = AetherDataLayout.normalizeLocale(locale);
        MessageBundle bundle = MessageBundle.builder(configManager, layout.langDir())
            .defaultLocale(Locale.forLanguageTag(resolved.replace('_', '-')))
            .defaults(resourceProvider, "lang/zh_CN.yml", "lang/en_US.yml")
            .load();
        this.delegate = new AetherMessageService<>(
            configManager,
            layout.langFile(resolved),
            resourceProvider,
            layout.langResource(resolved),
            MessagesConfig.class,
            MessagesConfig.DEFAULT,
            MessagesConfig::messages,
            MessagesConfig::prefix
        ).attachBundle(bundle);
    }

    public ReloadResult<MessagesConfig> reload() {
        return delegate.reload();
    }

    public ConfigDiagnostics lastDiagnostics() {
        return delegate.lastDiagnostics();
    }

    public @Nullable MessageBundle bundle() {
        return delegate.bundle();
    }

    public MessagesConfig config() {
        MessagesConfig snap = delegate.snapshot();
        return snap != null ? snap : MessagesConfig.DEFAULT;
    }

    public MessagesConfig.UiLabels labels() {
        return config().uiLabels();
    }

    public List<String> talkLines() {
        return config().talkLines();
    }

    public String raw(String key) {
        String val = delegate.rawOrNull(key);
        return val != null ? val : "";
    }

    public Component render(String key, TagResolver... placeholders) {
        return delegate.render(key, placeholders);
    }

    public Component message(String key, TagResolver... placeholders) {
        return delegate.render(key, placeholders);
    }

    public void send(CommandSender sender, String key, TagResolver... placeholders) {
        delegate.send(sender, key, placeholders);
    }

    public Component deserialize(@Nullable String miniMessage, TagResolver... placeholders) {
        return delegate.deserializeUi(miniMessage, placeholders);
    }

    public List<Component> deserializeLines(@Nullable List<String> lines, TagResolver... placeholders) {
        return delegate.deserializeLines(lines, placeholders);
    }

    public static TagResolver unparsed(String key, String value) {
        return AetherMessageService.placeholder(key, value);
    }

    public static TagResolver parsed(String key, String value) {
        return AetherMessageService.parsed(key, value);
    }

    public static TagResolver component(String key, Component value) {
        return AetherMessageService.component(key, value);
    }
}
