package com.aether.minions.appearance;

import com.aether.hook.skin.SkinsRestorerBridge;

import com.aether.minions.api.appearance.SkinSource;
import com.aether.runtime.executor.BackgroundIoExecutor;
import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Asynchronous skin resolver combining Paper {@link PlayerProfile}, PacketEvents {@link User},
 * and optional {@link SkinsRestorerBridge}, powering both {@code PLAYER} minions and skull heads.
 */
public final class SkinService {

    public record ResolvedSkin(String value, @Nullable String signature) {
        public TextureProperty toTextureProperty() {
            return new TextureProperty("textures", value, signature);
        }

        public PlayerProfile toBukkitProfile(UUID uuid, String name) {
            PlayerProfile profile = Bukkit.createProfile(uuid, name);
            profile.setProperty(new ProfileProperty("textures", value, signature));
            return profile;
        }
    }

    private static final int MAX_CACHE = 1024;

    private final SkinsRestorerBridge skinsRestorer;
    private final BackgroundIoExecutor ioExecutor;
    private final com.aether.hook.skin.SkinService delegate;
    private final ConcurrentHashMap<UUID, ResolvedSkin> mirrorCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ResolvedSkin> namedCache = new ConcurrentHashMap<>();

    public SkinService(SkinsRestorerBridge skinsRestorer, BackgroundIoExecutor ioExecutor) {
        this.skinsRestorer = skinsRestorer;
        this.ioExecutor = ioExecutor;
        this.delegate = new com.aether.hook.skin.SkinService(skinsRestorer, ioExecutor);
    }

    public void cachePlayerTextures(Player player) {
        if (player == null) {
            return;
        }
        resolveMirrorFromLivePlayer(player);
    }

    public Optional<ResolvedSkin> resolveMirror(UUID ownerId, @Nullable String ownerName) {
        ResolvedSkin cached = mirrorCache.get(ownerId);
        if (cached != null) {
            return Optional.of(cached);
        }
        if (Bukkit.getServer() != null) {
            Player online = Bukkit.getPlayer(ownerId);
            if (online != null) {
                Optional<ResolvedSkin> live = resolveMirrorFromLivePlayer(online);
                if (live.isPresent()) {
                    return live;
                }
            }
        }
        if (ownerName != null && !ownerName.isBlank()) {
            Optional<SkinsRestorerBridge.RawProperty> sr = skinsRestorer.getPlayerSkin(ownerId, ownerName);
            if (sr.isPresent()) {
                ResolvedSkin skin = new ResolvedSkin(sr.get().value(), sr.get().signature());
                putMirror(ownerId, skin);
                return Optional.of(skin);
            }
        }
        return Optional.empty();
    }

    private Optional<ResolvedSkin> resolveMirrorFromLivePlayer(Player owner) {
        UUID uuid = owner.getUniqueId();
        try {
            PlayerProfile profile = owner.getPlayerProfile();
            for (ProfileProperty prop : profile.getProperties()) {
                if ("textures".equals(prop.getName()) && prop.getValue() != null && !prop.getValue().isBlank()) {
                    ResolvedSkin resolved = new ResolvedSkin(prop.getValue(), prop.getSignature());
                    putMirror(uuid, resolved);
                    return Optional.of(resolved);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            User user = PacketEvents.getAPI().getPlayerManager().getUser(owner);
            if (user != null && user.getProfile() != null) {
                for (TextureProperty prop : user.getProfile().getTextureProperties()) {
                    if ("textures".equals(prop.getName()) && prop.getValue() != null && !prop.getValue().isBlank()) {
                        ResolvedSkin resolved = new ResolvedSkin(prop.getValue(), prop.getSignature());
                        putMirror(uuid, resolved);
                        return Optional.of(resolved);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        Optional<SkinsRestorerBridge.RawProperty> sr = skinsRestorer.getPlayerSkin(uuid, owner.getName());
        if (sr.isPresent()) {
            ResolvedSkin resolved = new ResolvedSkin(sr.get().value(), sr.get().signature());
            putMirror(uuid, resolved);
            return Optional.of(resolved);
        }
        return Optional.empty();
    }

    public Optional<ResolvedSkin> getCachedNamed(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(namedCache.get(identifier.trim().toLowerCase(Locale.ROOT)));
    }

    public CompletableFuture<Optional<ResolvedSkin>> resolveAsync(@Nullable SkinSource source, UUID ownerId, @Nullable String ownerName) {
        if (source == null) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        if (source instanceof SkinSource.Texture tex) {
            return CompletableFuture.completedFuture(Optional.of(new ResolvedSkin(tex.value(), tex.signature())));
        }
        if (source instanceof SkinSource.Mirror) {
            Optional<ResolvedSkin> sync = resolveMirror(ownerId, ownerName);
            if (sync.isPresent()) {
                return CompletableFuture.completedFuture(sync);
            }
            return ioExecutor.supplyAsync(() -> {
                if (Bukkit.getServer() != null) {
                    PlayerProfile profile = Bukkit.createProfile(ownerId, ownerName != null ? ownerName : "");
                    if (profile.complete(true)) {
                        for (ProfileProperty prop : profile.getProperties()) {
                            if ("textures".equals(prop.getName()) && prop.getValue() != null && !prop.getValue().isBlank()) {
                                ResolvedSkin resolved = new ResolvedSkin(prop.getValue(), prop.getSignature());
                                putMirror(ownerId, resolved);
                                return Optional.of(resolved);
                            }
                        }
                    }
                }
                return Optional.<ResolvedSkin>empty();
            });
        }
        if (source instanceof SkinSource.Named named) {
            return resolveNamedAsync(named.identifier());
        }
        return CompletableFuture.completedFuture(Optional.empty());
    }

    public CompletableFuture<Optional<ResolvedSkin>> resolveNamedAsync(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        String key = identifier.trim().toLowerCase(Locale.ROOT);
        ResolvedSkin cached = namedCache.get(key);
        if (cached != null) {
            return CompletableFuture.completedFuture(Optional.of(cached));
        }

        return ioExecutor.supplyAsync(() -> {
            ResolvedSkin rechecked = namedCache.get(key);
            if (rechecked != null) {
                return Optional.of(rechecked);
            }
            String input = stripPrefix(identifier.trim());
            Optional<SkinsRestorerBridge.RawProperty> sr = skinsRestorer.findOrCreateSkin(input);
            if (sr.isPresent()) {
                ResolvedSkin resolved = new ResolvedSkin(sr.get().value(), sr.get().signature());
                putNamed(key, resolved);
                return Optional.of(resolved);
            }
            if (!input.startsWith("http://") && !input.startsWith("https://") && Bukkit.getServer() != null) {
                try {
                    PlayerProfile profile = Bukkit.createProfile(input);
                    if (profile.complete(true)) {
                        for (ProfileProperty prop : profile.getProperties()) {
                            if ("textures".equals(prop.getName()) && prop.getValue() != null && !prop.getValue().isBlank()) {
                                ResolvedSkin resolved = new ResolvedSkin(prop.getValue(), prop.getSignature());
                                putNamed(key, resolved);
                                return Optional.of(resolved);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return Optional.empty();
        });
    }

    public @Nullable ResolvedSkin resolveInstant(@Nullable SkinSource source, UUID ownerId, @Nullable String ownerName) {
        if (source == null) {
            return null;
        }
        if (source instanceof SkinSource.Texture tex) {
            return new ResolvedSkin(tex.value(), tex.signature());
        }
        if (source instanceof SkinSource.Mirror) {
            return resolveMirror(ownerId, ownerName).orElse(null);
        }
        if (source instanceof SkinSource.Named named) {
            return getCachedNamed(named.identifier()).orElse(null);
        }
        return null;
    }

    public UserProfile buildUserProfile(UUID entityUuid, @Nullable ResolvedSkin skin) {
        List<TextureProperty> props = skin != null
            ? List.of(skin.toTextureProperty())
            : List.of();
        return new UserProfile(entityUuid, "", props);
    }

    public void invalidateMirror(UUID ownerId) {
        mirrorCache.remove(ownerId);
        delegate.invalidatePlayer(ownerId);
    }

    public void clearAll() {
        mirrorCache.clear();
        namedCache.clear();
        delegate.clearCache();
    }

    private void putMirror(UUID uuid, ResolvedSkin skin) {
        if (mirrorCache.size() >= MAX_CACHE) {
            mirrorCache.clear();
        }
        mirrorCache.put(uuid, skin);
    }

    private void putNamed(String key, ResolvedSkin skin) {
        if (namedCache.size() >= MAX_CACHE) {
            namedCache.clear();
        }
        namedCache.put(key, skin);
    }

    private static String stripPrefix(String raw) {
        if (raw.regionMatches(true, 0, "name:", 0, 5)) {
            return raw.substring(5).trim();
        }
        if (raw.regionMatches(true, 0, "url:", 0, 4)) {
            return raw.substring(4).trim();
        }
        return raw;
    }
}
