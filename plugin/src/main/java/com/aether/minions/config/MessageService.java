package com.aether.minions.config;

import com.aether.config.core.AetherDataLayout;

import com.aether.config.core.ConfigManager;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.AetherMessageService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Plugin localization facade backed by {@link AetherMessageService}.
 */
public final class MessageService {

    private final AetherMessageService<MessagesConfig> delegate;
    private final ConcurrentHashMap<String, Component> staticCache = new ConcurrentHashMap<>();
    private volatile List<String> talkLines;
    private volatile MessagesConfig.UiLabels labels;

    public MessageService() {
        this.delegate = new AetherMessageService<>(
            MessagesConfig.DEFAULT.messages(),
            MessagesConfig.DEFAULT.prefix()
        );
        this.talkLines = List.copyOf(MessagesConfig.DEFAULT.talkLines());
        this.labels = MessagesConfig.DEFAULT.uiLabels();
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
        this.delegate = new AetherMessageService<>(
            configManager,
            layout.langFile(resolved),
            resourceProvider,
            layout.langResource(resolved),
            MessagesConfig.class,
            MessagesConfig.DEFAULT,
            MessagesConfig::messages,
            MessagesConfig::prefix
        );
        syncExtras(delegate.snapshot());
    }

    public ReloadResult<MessagesConfig> reload() {
        ReloadResult<MessagesConfig> result = delegate.reload();
        staticCache.clear();
        if (result.success() && result.value() != null) {
            syncExtras(result.value());
        }
        return result;
    }

    private void syncExtras(@Nullable MessagesConfig config) {
        MessagesConfig effective = config != null ? config : MessagesConfig.DEFAULT;
        this.talkLines = List.copyOf(effective.talkLines());
        this.labels = effective.uiLabels();
    }

    public ConfigDiagnostics lastDiagnostics() {
        return delegate.lastDiagnostics();
    }

    public MessagesConfig.UiLabels labels() {
        return labels;
    }

    public List<String> talkLines() {
        return talkLines;
    }

    public String raw(String key) {
        String value = delegate.rawOrNull(key);
        return value != null ? value : "";
    }

    public Component message(String key, TagResolver... placeholders) {
        String raw = delegate.rawOrNull(key);
        if (raw == null || raw.isEmpty()) {
            return Component.empty();
        }
        if (placeholders == null || placeholders.length == 0) {
            return staticCache.computeIfAbsent(key, ignored -> delegate.deserializeUi(raw));
        }
        return delegate.deserializeUi(raw, placeholders);
    }

    public void send(CommandSender sender, String key, TagResolver... placeholders) {
        if (sender == null) {
            return;
        }
        String raw = delegate.rawOrNull(key);
        if (raw == null || raw.isEmpty()) {
            return;
        }
        sender.sendMessage(message(key, placeholders));
    }

    public Component deserialize(@Nullable String miniMessageText, TagResolver... extraResolvers) {
        return delegate.deserializeUi(miniMessageText, extraResolvers);
    }

    public List<Component> deserializeLines(@Nullable List<String> lines, TagResolver... extraResolvers) {
        return delegate.deserializeLines(lines, extraResolvers);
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
