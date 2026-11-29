package com.aetherminions.config;

import com.aether.config.core.ConfigHandle;
import com.aether.config.core.ConfigManager;
import com.aether.config.core.ReloadResult;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adventure MiniMessage localization renderer backed by {@code aether-config}
 * {@link ConfigHandle}, supporting {@code {key}} and {@code <key>} tags with static caching.
 */
public final class MessageService {

    private static final MiniMessage MINI_MESSAGE = MiniMessage.miniMessage();
    private static final Pattern BRACE_PLACEHOLDER_PATTERN = Pattern.compile("\\{([a-zA-Z0-9_-]+)}");

    private final @Nullable ConfigHandle<MessagesConfig> handle;
    private final ConcurrentHashMap<String, Component> staticCache = new ConcurrentHashMap<>();
    private volatile Map<String, String> messages;
    private volatile List<String> talkLines;
    private volatile MessagesConfig.UiLabels labels;
    private volatile String prefix;

    public MessageService() {
        this.handle = null;
        applySnapshot(MessagesConfig.DEFAULT);
    }

    public MessageService(
        ConfigManager configManager,
        Path dataDirectory,
        ResourceProvider resourceProvider
    ) {
        Objects.requireNonNull(configManager, "configManager");
        Objects.requireNonNull(dataDirectory, "dataDirectory");
        Objects.requireNonNull(resourceProvider, "resourceProvider");

        this.handle = configManager.load(
            MessagesConfig.class,
            dataDirectory.resolve("messages.yml"),
            resourceProvider,
            "messages.yml"
        );
        applySnapshot(this.handle.get());
    }

    public ReloadResult<MessagesConfig> reload() {
        if (handle == null) {
            staticCache.clear();
            return new ReloadResult<>(true, false, MessagesConfig.DEFAULT, new ConfigDiagnostics());
        }
        ReloadResult<MessagesConfig> result = handle.reload();
        applySnapshot(result.value());
        return result;
    }

    private void applySnapshot(MessagesConfig config) {
        this.messages = config.messages();
        this.prefix = config.prefix();
        this.talkLines = List.copyOf(config.talkLines());
        this.labels = config.uiLabels();
        this.staticCache.clear();
    }

    public ConfigDiagnostics lastDiagnostics() {
        return handle != null ? handle.lastDiagnostics() : new ConfigDiagnostics();
    }

    public MessagesConfig.UiLabels labels() {
        return labels;
    }

    public List<String> talkLines() {
        return talkLines;
    }

    public String raw(String key) {
        return messages.getOrDefault(key, "");
    }

    public Component message(String key, TagResolver... placeholders) {
        String raw = messages.get(key);
        if (raw == null || raw.isEmpty()) {
            return Component.empty();
        }
        if (placeholders == null || placeholders.length == 0) {
            return staticCache.computeIfAbsent(key, ignored -> deserialize(raw));
        }
        return deserialize(raw, placeholders);
    }

    public void send(CommandSender sender, String key, TagResolver... placeholders) {
        if (sender == null) {
            return;
        }
        String raw = messages.get(key);
        if (raw == null || raw.isEmpty()) {
            return;
        }
        sender.sendMessage(message(key, placeholders));
    }

    public Component deserialize(@Nullable String miniMessageText, TagResolver... extraResolvers) {
        if (miniMessageText == null || miniMessageText.isEmpty()) {
            return Component.empty();
        }
        TagResolver.Builder builder = TagResolver.builder()
            .resolver(Placeholder.parsed("prefix", prefix));
        if (extraResolvers != null && extraResolvers.length > 0) {
            builder.resolvers(extraResolvers);
        }
        TagResolver combined = builder.build();
        String normalized = normalizePlaceholders(miniMessageText, combined);
        return MINI_MESSAGE.deserialize(normalized, combined)
            .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public List<Component> deserializeLines(@Nullable List<String> lines, TagResolver... extraResolvers) {
        if (lines == null || lines.isEmpty()) {
            return Collections.emptyList();
        }
        return lines.stream().map(line -> deserialize(line, extraResolvers)).toList();
    }

    public static TagResolver unparsed(String key, String value) {
        return Placeholder.unparsed(key, value == null ? "" : value);
    }

    public static TagResolver parsed(String key, String value) {
        return Placeholder.parsed(key, value == null ? "" : value);
    }

    public static TagResolver component(String key, Component value) {
        return Placeholder.component(key, value);
    }

    private static String normalizePlaceholders(String input, TagResolver resolver) {
        if (input.indexOf('{') < 0) {
            return input;
        }
        Matcher matcher = BRACE_PLACEHOLDER_PATTERN.matcher(input);
        if (!matcher.find()) {
            return input;
        }
        StringBuilder out = new StringBuilder(input.length());
        do {
            String rawKey = matcher.group(1);
            String lowerKey = rawKey.toLowerCase(Locale.ROOT);
            String replacement = resolver.has(lowerKey)
                ? "<" + lowerKey + ">"
                : matcher.group(0);
            matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
        } while (matcher.find());
        matcher.appendTail(out);
        return out.toString();
    }
}
