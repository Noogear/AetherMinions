package com.aether.minions.config;

import com.aether.config.common.DatabaseConfigSection;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.NonBlank;
import com.aether.config.annotation.PostLoad;
import com.aether.config.annotation.Range;
import com.aether.config.annotation.Version;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.protection.ProbeMode;
import com.aether.protection.ProbePolicy;
import com.aether.config.node.SourceSpan;
import com.aether.item.GuiItemSpec;
import com.aether.hook.skin.SkinSource;
import com.aether.minions.api.model.FilterMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Declarative immutable schema for {@code config.yml}, managed and patched by {@code aether-config}.
 */
@Header({
    "AetherMinions 主配置文件",
    "专为 Paper & Folia 1.21.4+ ~ 26.3 打造的高性能分片异步纯发包工偶插件",
    "支持 ARMOR_STAND 与 PLAYER 双模型、原生 TEXT_DISPLAY 全息、SparrowUI 响应式界面"
})
@Version(value = 2, key = "config-version", autoBackup = true)
public record MainConfig(
    @Default("zh_CN")
    String locale,

    @Comment("数据存储配置（支持 SQLITE WAL / MYSQL / MARIADB）")
    DatabaseConfigSection database,

    @Comment("分片调度、Region预算、发包追踪与交互性能参数")
    PerformanceSettings performance,

    @Comment("工偶全局玩法参数")
    GameplaySettings gameplay,

    @Comment("原生纯发包全息（TextDisplay）样式与内容配置")
    HologramSettings hologram,

    @Comment("新放置工偶的默认开关设置")
    DefaultSettings defaults,

    @Comment("世界过滤列表（黑白名单）")
    WorldFilterSettings worldFilter,

    @Comment("放置数量上限与权限组配置（支持 LuckPerms 缓存）")
    PlaceLimitSettings placeLimits,

    @Comment("默认工偶放置物品外观（单个工种也可在 jobs/*.yml 中覆盖）")
    GuiItemSpec defaultPlaceItem,

    @Comment("熔炼转化映射表（用于自动熔炼与存储一键熔炼）")
    Map<String, String> smeltConversions,

    @Comment("可喂食的食物列表（key -> 食物定义）")
    Map<String, FeedFoodSpec> feedFoods,

    @Comment("第三方保护插件兼容（探针策略、世界/监听器忽略名单）")
    ProtectionSettings protection
) {

    public MainConfig {
        if (locale == null || locale.isBlank()) locale = "zh_CN";
        if (database == null) database = DatabaseConfigSection.defaults("aetherminions", "SQLITE", "data/minions.db", 10);
        if (performance == null) performance = PerformanceSettings.DEFAULT;
        if (gameplay == null) gameplay = GameplaySettings.DEFAULT;
        if (hologram == null) hologram = HologramSettings.DEFAULT;
        if (defaults == null) defaults = DefaultSettings.DEFAULT;
        if (worldFilter == null) worldFilter = WorldFilterSettings.DEFAULT;
        if (placeLimits == null) placeLimits = PlaceLimitSettings.DEFAULT;
        if (protection == null) protection = ProtectionSettings.DEFAULT;
        if (defaultPlaceItem == null) defaultPlaceItem = DEFAULT_PLACE_ITEM;
        if (smeltConversions == null) smeltConversions = DEFAULT_SMELT_MAP;
        if (feedFoods == null) feedFoods = DEFAULT_FEED_FOODS;
    }

    public static final GuiItemSpec DEFAULT_PLACE_ITEM = new GuiItemSpec(
        "PLAYER_HEAD",
        1,
        "<#47D4FF>{job_name} <gray>[<gold>Lv.{level}<gray>]",
        List.of(
            "<gray>放置即可部署这名工偶开始自动劳作",
            "",
            "<gray>工种: <#47D4FF>{job_name}",
            "<gray>等级: <gold>{level}",
            "<gray>饱食度: <green>{hunger} <gray>| 累计统计: <yellow>{stat}"
        ),
        false,
        false,
        null,
        null,
        "mirror",
        null,
        List.of(),
        null,
        Map.of(),
        null,
        null
    );

    public static final Map<String, String> DEFAULT_SMELT_MAP = Map.ofEntries(
        Map.entry("IRON_ORE", "IRON_INGOT"),
        Map.entry("DEEPSLATE_IRON_ORE", "IRON_INGOT"),
        Map.entry("RAW_IRON", "IRON_INGOT"),
        Map.entry("GOLD_ORE", "GOLD_INGOT"),
        Map.entry("DEEPSLATE_GOLD_ORE", "GOLD_INGOT"),
        Map.entry("RAW_GOLD", "GOLD_INGOT"),
        Map.entry("COPPER_ORE", "COPPER_INGOT"),
        Map.entry("DEEPSLATE_COPPER_ORE", "COPPER_INGOT"),
        Map.entry("RAW_COPPER", "COPPER_INGOT"),
        Map.entry("COBBLESTONE", "STONE"),
        Map.entry("SAND", "GLASS"),
        Map.entry("NETHERRACK", "NETHER_BRICK"),
        Map.entry("ANCIENT_DEBRIS", "NETHERITE_SCRAP"),
        Map.entry("CLAY_BALL", "BRICK"),
        Map.entry("OAK_LOG", "CHARCOAL")
    );

    public static final Map<String, FeedFoodSpec> DEFAULT_FEED_FOODS = Map.of(
        "apple", new FeedFoodSpec(10, "APPLE", 0, null, List.of()),
        "bread", new FeedFoodSpec(20, "BREAD", 0, null, List.of()),
        "golden-apple", new FeedFoodSpec(50, "GOLDEN_APPLE", 0, "<gold>能量金苹果", List.of("<gray>为工偶恢复 <green>+50</green> 饱食度"))
    );



    public record PerformanceSettings(
        @Comment("异步分片工作线程数，0 表示自动按 CPU 核心数取 1~4")
        @Range(min = 0, max = 8) int workerThreads,
        @Comment("单个 Chunk 每次 Region 调度周期允许处理的最大工偶工作批次，防止农场瞬时过载")
        @Range(min = 1, max = 128) int regionBudgetPerChunk,
        @Comment("实体渲染视距（方块）")
        @Range(min = 12, max = 128) int viewDistance,
        @Comment("头顶全息渲染视距（方块）")
        @Range(min = 4, max = 64) int hologramViewDistance,
        @Comment("Netty 点击实体防抖时间（毫秒）")
        @Range(min = 50, max = 2000) long interactionDebounceMs,
        @Comment("是否优先使用 LuckPerms CachedPermissionData 检查限额与权限") boolean useLuckpermsCache
    ) {
        public static final PerformanceSettings DEFAULT = new PerformanceSettings(0, 12, 40, 12, 200L, true);
    }

    public enum OverflowPolicy {
        PAUSE,
        DROP,
        DISCARD
    }

    public enum ClickAction {
        OPEN_MENU,
        QUICK_COLLECT_ALL,
        TOGGLE_PAUSE,
        QUICK_SELL,
        PICKUP,
        ROTATE,
        NONE
    }

    public enum BillboardMode {
        FIXED((byte) 0),
        VERTICAL((byte) 1),
        HORIZONTAL((byte) 2),
        CENTER((byte) 3);

        private final byte packetOrdinal;

        BillboardMode(byte packetOrdinal) {
            this.packetOrdinal = packetOrdinal;
        }

        public byte packetOrdinal() {
            return packetOrdinal;
        }
    }

    public enum TextAlignment {
        CENTER((byte) 0),
        LEFT((byte) 0x08),
        RIGHT((byte) 0x10);

        private final byte flagMask;

        TextAlignment(byte flagMask) {
            this.flagMask = flagMask;
        }

        public byte flagMask() {
            return flagMask;
        }
    }

    public record ClickBindings(
        ClickAction rightClick,
        ClickAction sneakRightClick,
        ClickAction leftClick,
        ClickAction sneakLeftClick
    ) {
        public static final ClickBindings DEFAULT = new ClickBindings(
            ClickAction.OPEN_MENU,
            ClickAction.QUICK_COLLECT_ALL,
            ClickAction.OPEN_MENU,
            ClickAction.TOGGLE_PAUSE
        );

        public ClickBindings {
            if (rightClick == null) rightClick = ClickAction.OPEN_MENU;
            if (sneakRightClick == null) sneakRightClick = ClickAction.QUICK_COLLECT_ALL;
            if (leftClick == null) leftClick = ClickAction.OPEN_MENU;
            if (sneakLeftClick == null) sneakLeftClick = ClickAction.TOGGLE_PAUSE;
        }
    }

    public record AdvancedGameplaySettings(
        OverflowPolicy overflowPolicy,
        boolean dropWhenStorageDisabled,
        boolean smeltBeforeChest,
        boolean sellBeforeChest,
        boolean refillHungerOnUpgrade,
        boolean autoUnlinkInvalidChest,
        boolean useAetherChestsPriceProvider
    ) {
        public static final AdvancedGameplaySettings DEFAULT = new AdvancedGameplaySettings(
            OverflowPolicy.PAUSE, true, true, true, true, true, false
        );

        public AdvancedGameplaySettings {
            if (overflowPolicy == null) overflowPolicy = OverflowPolicy.PAUSE;
        }
    }

    public record VisualSettings(
        boolean targetLookTracking,
        boolean poseReactions,
        boolean hungryGlow,
        boolean pausedCrouch,
        @Range(min = 5, max = 200) int focusLookHoldTicks
    ) {
        public static final VisualSettings DEFAULT = new VisualSettings(true, true, true, true, 30);

        public VisualSettings {
            if (focusLookHoldTicks <= 0) focusLookHoldTicks = 30;
        }
    }

    public record ToolSettings(
        @Default("true") boolean enabled,
        @Default("false") boolean requirePlayerTool,
        @Default("false") boolean consumeDurability,
        @Default("true") boolean respectUnbreaking,
        @Default("true") boolean preventBreak,
        @Default("true") boolean allowMending,
        @Default("0.06") double efficiencySpeedBonusPerLevel
    ) {
        public static final ToolSettings DEFAULT = new ToolSettings(true, false, false, true, true, true, 0.06);

        public ToolSettings {
            if (efficiencySpeedBonusPerLevel < 0.0 || !Double.isFinite(efficiencySpeedBonusPerLevel)) {
                efficiencySpeedBonusPerLevel = 0.06;
            }
        }
    }

    public record OfflineCatchupSettings(
        @Default("false") boolean enabled,
        @Default("24") @Range(min = 1, max = 720) int maxHours,
        @Default("0.5") double efficiencyMultiplier,
        @Default("true") boolean consumeHunger,
        @Default("true") boolean notifyOwner
    ) {
        public static final OfflineCatchupSettings DEFAULT = new OfflineCatchupSettings(false, 24, 0.5, true, true);

        public OfflineCatchupSettings {
            if (maxHours <= 0) maxHours = 24;
            if (!Double.isFinite(efficiencyMultiplier) || efficiencyMultiplier <= 0.0) efficiencyMultiplier = 0.5;
            if (efficiencyMultiplier > 2.0) efficiencyMultiplier = 2.0;
        }
    }

    public record GameplaySettings(
        boolean requireOwnerOnlineToWork,
        boolean enableAuditLogs,
        boolean disableHunger,
        boolean disableTalk,
        boolean disableArmAnimation,
        @Range(min = 1, max = 30) int talkDurationSeconds,
        @Range(min = 0, max = 100000000) double teleportPrice,
        @Range(min = 4, max = 128) int maxChestLinkDistance,
        @Range(min = 3, max = 64) int maxNameLength,
        boolean keepStatsOnPickup,
        boolean keepHungerOnPickup,
        @NonBlank String numberFormat,
        boolean allowLeaderBreakOtherMinions,
        boolean syncProtectionCheckOnWork,
        AdvancedGameplaySettings advanced,
        ClickBindings clickActions,
        VisualSettings visuals,
        ToolSettings tools,
        OfflineCatchupSettings offlineCatchup,
        @Default("true") boolean compactNumberFormat,
        @Default("12000") @Range(min = 0, max = 720000) int sellNotifyIntervalTicks,
        @Default("600") @Range(min = 60, max = 86400) int salesWindowSeconds,
        @Default("32767") @Range(min = 0, max = 32767) int maxPickupDelay
    ) {
        public static final GameplaySettings DEFAULT = new GameplaySettings(
            true, true, false, false, false, 3, 100.0, 48, 32, true, true, "#,##0.00", true, true,
            AdvancedGameplaySettings.DEFAULT,
            ClickBindings.DEFAULT,
            VisualSettings.DEFAULT,
            ToolSettings.DEFAULT,
            OfflineCatchupSettings.DEFAULT,
            true,
            12000,
            600,
            32767
        );

        public GameplaySettings {
            if (advanced == null) advanced = AdvancedGameplaySettings.DEFAULT;
            if (clickActions == null) clickActions = ClickBindings.DEFAULT;
            if (visuals == null) visuals = VisualSettings.DEFAULT;
            if (tools == null) tools = ToolSettings.DEFAULT;
            if (offlineCatchup == null) offlineCatchup = OfflineCatchupSettings.DEFAULT;
            if (salesWindowSeconds < 60) salesWindowSeconds = 600;
            if (maxPickupDelay <= 0) maxPickupDelay = 32767;
        }

        public GameplaySettings(
            boolean requireOwnerOnlineToWork,
            boolean enableAuditLogs,
            boolean disableHunger,
            boolean disableTalk,
            boolean disableArmAnimation,
            int talkDurationSeconds,
            double teleportPrice,
            int maxChestLinkDistance,
            int maxNameLength,
            boolean keepStatsOnPickup,
            boolean keepHungerOnPickup,
            String numberFormat,
            boolean allowLeaderBreakOtherMinions,
            boolean syncProtectionCheckOnWork
        ) {
            this(
                requireOwnerOnlineToWork, enableAuditLogs, disableHunger, disableTalk, disableArmAnimation,
                talkDurationSeconds, teleportPrice, maxChestLinkDistance, maxNameLength,
                keepStatsOnPickup, keepHungerOnPickup, numberFormat, allowLeaderBreakOtherMinions,
                syncProtectionCheckOnWork,
                AdvancedGameplaySettings.DEFAULT,
                ClickBindings.DEFAULT,
                VisualSettings.DEFAULT,
                ToolSettings.DEFAULT,
                OfflineCatchupSettings.DEFAULT,
                true,
                12000,
                600,
                32767
            );
        }

        public OverflowPolicy overflowPolicy() {
            return advanced.overflowPolicy();
        }

        public boolean dropWhenStorageDisabled() {
            return advanced.dropWhenStorageDisabled();
        }

        public boolean smeltBeforeChest() {
            return advanced.smeltBeforeChest();
        }

        public boolean sellBeforeChest() {
            return advanced.sellBeforeChest();
        }

        public boolean refillHungerOnUpgrade() {
            return advanced.refillHungerOnUpgrade();
        }

        public boolean autoUnlinkInvalidChest() {
            return advanced.autoUnlinkInvalidChest();
        }

        public boolean useAetherChestsPriceProvider() {
            return advanced.useAetherChestsPriceProvider();
        }
    }

    public record HologramStyle(
        @Range(min = 0.25, max = 3.0) double textScale,
        BillboardMode billboard,
        TextAlignment alignment,
        @Range(min = 0, max = 255) int opacity,
        boolean textShadow,
        boolean seeThrough,
        boolean defaultBackground,
        boolean fullBright,
        @Range(min = 0.1, max = 3.0) double viewRange,
        boolean alertIconEnabled,
        @Range(min = 0.1, max = 2.0) double alertIconOffsetY,
        @Range(min = 0.15, max = 2.0) double alertIconScale,
        String hungryIconMaterial,
        String pausedIconMaterial,
        String fullIconMaterial
    ) {
        public static final HologramStyle DEFAULT = new HologramStyle(
            1.0,
            BillboardMode.CENTER,
            TextAlignment.CENTER,
            255,
            true,
            false,
            false,
            true,
            1.0,
            true,
            0.55,
            0.42,
            "COOKED_BEEF",
            "BARRIER",
            "CHEST"
        );

        public HologramStyle {
            if (billboard == null) billboard = BillboardMode.CENTER;
            if (alignment == null) alignment = TextAlignment.CENTER;
            if (textScale <= 0.0) textScale = 1.0;
            if (viewRange <= 0.0) viewRange = 1.0;
            if (alertIconOffsetY <= 0.0) alertIconOffsetY = 0.55;
            if (alertIconScale <= 0.0) alertIconScale = 0.42;
            if (hungryIconMaterial == null || hungryIconMaterial.isBlank()) hungryIconMaterial = "COOKED_BEEF";
            if (pausedIconMaterial == null || pausedIconMaterial.isBlank()) pausedIconMaterial = "BARRIER";
            if (fullIconMaterial == null || fullIconMaterial.isBlank()) fullIconMaterial = "CHEST";
        }

        public byte opacityByte() {
            int clamped = Math.max(0, Math.min(255, opacity));
            return clamped >= 255 ? (byte) -1 : (byte) clamped;
        }
    }

    public record HologramSettings(
        boolean enabled,
        @Range(min = 10, max = 1200) int updateIntervalTicks,
        @Range(min = 0.5, max = 6.0) double offsetY,
        @Range(min = 60, max = 600) int lineWidth,
        String backgroundColor,
        List<String> lines,
        HologramStyle style
    ) {
        public static final HologramSettings DEFAULT = new HologramSettings(
            true,
            40,
            2.15,
            220,
            "#40000000",
            List.of(
                "<#47D4FF>{name} <gray>[<gold>Lv.{level}<gray>]",
                "<gray>状态: {status} <gray>| 饱食度: <green>{hunger}<gray>/<dark_green>{max_hunger}",
                "<gray>库存: <yellow>{items}<gray>/<gold>{max_items}"
            ),
            HologramStyle.DEFAULT
        );

        public HologramSettings {
            if (lines == null) lines = List.of();
            if (style == null) style = HologramStyle.DEFAULT;
        }
    }

    public record DefaultSettings(
        boolean working,
        boolean hologramEnabled,
        boolean particleEnabled,
        boolean storageEnabled,
        String defaultParticle
    ) {
        public static final DefaultSettings DEFAULT = new DefaultSettings(true, true, true, true, "HAPPY_VILLAGER");
    }

    public record WorldFilterSettings(FilterMode mode, List<String> worlds) {
        public static final WorldFilterSettings DEFAULT = new WorldFilterSettings(FilterMode.BLACK_LIST, List.of("world_the_end_blocked_example"));

        public boolean isWorldAllowed(String worldName) {
            boolean matched = worlds.stream().anyMatch(w -> w.equalsIgnoreCase(worldName));
            return mode.allows(matched);
        }
    }


    /**
     * Protection probe settings, converted to {@code ProtectionConfig} for the protection module.
     * Defaults use {@link Default} because the binder zero-fills absent record components; the flag is
     * {@code disabled} so that a missing section still means "protection on".
     */
    public record ProtectionSettings(
        @Comment("是否关闭保护检查（true=关闭后全部放行，不建议在生产环境开启）")
        @Default("false")
        boolean disabled,
        @Comment("容器探针类型：BREAK=按位置破坏权限（推荐，覆盖绝大多数领地插件）"
            + " / INTERACT=按右键交互判定 / BOTH=两者都探再按 probe-policy 合并")
        @Default("BREAK")
        ProbeMode probeMode,
        @Comment("多探针结果合并策略：ANY_ALLOW=任一放行即放行（宽松）/ ALL_ALLOW=全部放行才放行（严格）")
        @Default("ANY_ALLOW")
        ProbePolicy probePolicy,
        @Comment("关闭保护检查的世界名列表")
        List<String> ignoredWorlds,
        @Comment("探针时跳过的监听器：支持 @插件名 / 完整类名前缀 / 正则（以 regex: 开头）")
        List<String> ignoredListeners,
        @Comment("探针被取消时，是否反查是哪个插件取消的并写入日志（便于服主自助排查）")
        @Default("true")
        boolean reportCulprit,
        @Comment("保护判定结果缓存秒数（0=不缓存）。避免高频操作重复向事件总线派发探针")
        @Default("30")
        @Range(min = 0, max = 3600) int cacheSeconds
    ) {
        public static final ProtectionSettings DEFAULT = new ProtectionSettings(
            false,
            ProbeMode.BREAK,
            ProbePolicy.ANY_ALLOW,
            List.of(),
            List.of(),
            true,
            30
        );

        public ProtectionSettings {
            if (probeMode == null) probeMode = ProbeMode.BREAK;
            if (probePolicy == null) probePolicy = ProbePolicy.ANY_ALLOW;
            if (ignoredWorlds == null) ignoredWorlds = List.of();
            if (ignoredListeners == null) ignoredListeners = List.of();
            if (cacheSeconds < 0) cacheSeconds = 0;
        }

        /** Converts to the framework-agnostic settings consumed by the protection module. */
        public com.aether.protection.ProtectionConfig toProtectionConfig() {
            return new com.aether.protection.ProtectionConfig(
                disabled, probeMode, probePolicy, ignoredWorlds, ignoredListeners, reportCulprit, cacheSeconds);
        }
    }


    public record LimitGroup(String permission, @Range(min = 0, max = 10000) int limit) {
    }

    public record PlaceLimitSettings(
        @Comment("是否按每个工种单独计算放置上限，false 表示共享全局总上限")
        boolean perJobTypeLimit,
        @Comment("上限权限组：玩家同时拥有多个权限时取最大上限")
        List<LimitGroup> groups,
        @Comment("单个岛屿/领地内所有玩家共享的最大工偶总数（0=不限制，防止多小号堆满工偶）")
        @Default("0") @Range(min = 0, max = 10000) int maxPerRegion,
        @Comment("单个区块内允许放置的最大工偶数量（0=不限制，防止农场扎堆拖慢 Folia 区域线程）")
        @Default("0") @Range(min = 0, max = 1000) int maxPerChunk
    ) {
        public static final PlaceLimitSettings DEFAULT = new PlaceLimitSettings(
            false,
            List.of(
                new LimitGroup("aetherminions.limit.default", 3),
                new LimitGroup("aetherminions.limit.vip", 6),
                new LimitGroup("aetherminions.limit.mvp", 12)
            ),
            0,
            0
        );

        public PlaceLimitSettings(boolean perJobTypeLimit, List<LimitGroup> groups) {
            this(perJobTypeLimit, groups, 0, 0);
        }
    }

    public record FeedFoodSpec(
        @Range(min = 1, max = 100000) int hungerRestore,
        String material,
        int customModelData,
        @org.jetbrains.annotations.Nullable String itemModel,
        String name,
        List<String> lore
    ) {
        public FeedFoodSpec(int hungerRestore, String material, int customModelData, String name, List<String> lore) {
            this(hungerRestore, material, customModelData, null, name, lore);
        }

        public Material resolveMaterial() {
            return MinionCodecs.parseMaterial(material, Material.APPLE);
        }

        public boolean matches(org.bukkit.inventory.ItemStack item) {
            if (item == null || item.getType() != resolveMaterial()) {
                return false;
            }
            org.bukkit.inventory.meta.ItemMeta meta = item.getItemMeta();
            if (itemModel != null && !itemModel.isBlank()) {
                if (meta == null || !meta.hasItemModel() || meta.getItemModel() == null) {
                    return false;
                }
                if (!itemModel.trim().equalsIgnoreCase(meta.getItemModel().asString())) {
                    return false;
                }
            }
            if (customModelData > 0) {
                if (meta == null) {
                    return false;
                }
                List<Float> floats = meta.getCustomModelDataComponent().getFloats();
                if (floats.isEmpty() || Math.round(floats.getFirst()) != customModelData) {
                    return false;
                }
            }
            return true;
        }
    }

    public Map<Material, Material> compileSmeltMap(ConfigDiagnostics diagnostics) {
        Map<Material, Material> map = new EnumMap<>(Material.class);
        for (Map.Entry<String, String> entry : smeltConversions.entrySet()) {
            Material src = Material.matchMaterial(entry.getKey().trim());
            Material dst = Material.matchMaterial(entry.getValue().trim());
            if (src == null || dst == null) {
                if (diagnostics != null) {
                    diagnostics.warn(
                        DiagnosticCategory.VALIDATION,
                        SourceSpan.ofSource("config.yml"),
                        "smelt-conversions",
                        "无法解析熔炼映射: " + entry.getKey() + " -> " + entry.getValue()
                    );
                }
                continue;
            }
            map.put(src, dst);
        }
        return map;
    }

    @PostLoad
    public void validate(ConfigDiagnostics diag) {
        if (performance.hologramViewDistance() > performance.viewDistance()) {
            diag.warn(
                DiagnosticCategory.VALIDATION,
                SourceSpan.ofSource("config.yml"),
                "performance.hologram-view-radius",
                "全息视距大于实体视距，实际渲染将在实体视距内生效。"
            );
        }
    }
}
