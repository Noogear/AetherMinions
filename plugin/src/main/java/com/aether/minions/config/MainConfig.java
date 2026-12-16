package com.aether.minions.config;

import com.aether.hook.permission.UnifiedPermissionService;
import com.aether.common.format.NumberFormatConfig;
import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.NonBlank;
import com.aether.config.annotation.PostLoad;
import com.aether.config.annotation.Range;
import com.aether.config.annotation.RequiresRestart;
import com.aether.config.annotation.Version;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.SourceSpan;
import com.aether.config.paper.PaperCodecs;
import com.aether.database.DatabaseConfig;
import com.aether.item.GuiItemSpec;
import com.aether.minions.api.model.FilterMode;
import com.aether.protection.ProbeMode;
import com.aether.protection.ProbePolicy;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.math.RoundingMode;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Declarative immutable schema for {@code config.yml} (v2.0), managed and patched by {@code aether-config}.
 */
@Header({
    "AetherMinions 主配置文件 (v2.0)",
    "专为 Paper & Folia 26.3+ 打造的高性能工偶插件",
    "支持盔甲架 / 玩家 / ITEM_DISPLAY 三模型、公式化等级成长、VIP 权限化批量管理与纯发包零分配渲染",
    "经济收购价、熔炼与食物已迁至 settings/economy.yml；皮肤、粒子、姿势、动画与音效位于 settings/cosmetics.yml"
})
@Version(value = 5, key = "config-version", autoBackup = true)
public record MainConfig(
    @Default("zh_CN")
    @Comment("默认语言文件代码（对应 lang/<locale>.yml，如 zh_CN / en_US；玩家端优先跟随客户端语言）")
    String locale,

    @RequiresRestart("commands")
    @Comment("命令名、别名、描述与批量给予上限配置（修改主命令或别名后需重启服务器生效）")
    CommandSettings commands,

    @Comment("数据存储配置（支持 SQLITE / MYSQL / MARIADB / POSTGRESQL）")
    DatabaseConfig database,

    @Comment("运行性能、空间索引滞回、休眠调度与渲染帧率调优参数")
    PerformanceSettings performance,

    @Comment("全服全局数值平衡倍率（无需逐个修改工种文件即可整体调整开荒/活动节奏）")
    BalanceSettings balance,

    @Comment("工偶全局玩法、交互、工具附魔与视觉反应参数")
    GameplaySettings gameplay,

    @Comment("便捷与批量功能的独立权限节点配置（便于服主分层打造 VIP 权益）")
    FeaturePermissionsSettings featurePermissions,

    @Comment("工偶头顶悬浮全息样式与内容配置")
    HologramSettings hologram,

    @Comment("新放置工偶的默认开关设置")
    DefaultSettings defaults,

    @Comment("世界过滤列表（BLACK_LIST 黑名单 / WHITE_LIST 白名单）")
    WorldFilterSettings worldFilter,

    @Comment("放置数量上限与权限组配置")
    PlaceLimitSettings placeLimits,

    @Comment("第三方插件联动开关与估值优先级配置")
    HooksSettings hooks,

    @Comment("默认工偶放置物品外观（单个工种可在 jobs/*.yml 中覆盖；可用占位符：{job_id}、{job_name}、{level}、{hunger}、{max_hunger}、{stat}）")
    GuiItemSpec defaultPlaceItem,

    @Comment("领地与空岛保护兼容检测（权限检测方式、忽略世界与冲突插件白名单）")
    ProtectionSettings protection,

    @Comment("数字简化与货币格式配置（当 gameplay.compact-number-format 为 true 时生效）")
    NumberFormatConfig numberFormatting
) {

    public static final NumberFormatConfig DEFAULT_NUMBER_FORMAT = new NumberFormatConfig(
        Locale.US,
        true,
        2,
        RoundingMode.HALF_UP,
        1_000L,
        NumberFormatConfig.DEFAULT_WESTERN_SUFFIXES,
        "",
        true,
        ""
    );

    public MainConfig {
        if (locale == null || locale.isBlank()) locale = "zh_CN";
        if (commands == null) commands = CommandSettings.DEFAULT;
        if (database == null) database = DatabaseConfig.defaults("aetherminions", "SQLITE", "data/storage.db", 4);
        if (performance == null) performance = PerformanceSettings.DEFAULT;
        if (balance == null) balance = BalanceSettings.DEFAULT;
        if (gameplay == null) gameplay = GameplaySettings.DEFAULT;
        if (featurePermissions == null) featurePermissions = FeaturePermissionsSettings.DEFAULT;
        if (hologram == null) hologram = HologramSettings.DEFAULT;
        if (defaults == null) defaults = DefaultSettings.DEFAULT;
        if (worldFilter == null) worldFilter = WorldFilterSettings.DEFAULT;
        if (placeLimits == null) placeLimits = PlaceLimitSettings.DEFAULT;
        if (hooks == null) hooks = HooksSettings.DEFAULT;
        if (protection == null) protection = ProtectionSettings.DEFAULT;
        if (defaultPlaceItem == null) defaultPlaceItem = DEFAULT_PLACE_ITEM;
        if (numberFormatting == null) numberFormatting = DEFAULT_NUMBER_FORMAT;
    }

    public record CommandSettings(
        @Comment("玩家主命令名（修改需重启服务器）")
        @Default("minion") String playerCommand,
        @Comment("玩家命令别名列表（修改需重启服务器）")
        List<String> playerAliases,
        @Comment("玩家命令说明")
        @Default("Open AetherMinions control menu") String playerDescription,
        @Comment("管理员主命令名（修改需重启服务器）")
        @Default("aetherminions") String adminCommand,
        @Comment("管理员命令别名列表（修改需重启服务器）")
        List<String> adminAliases,
        @Comment("管理员命令说明")
        @Default("AetherMinions admin command") String adminDescription,
        @Comment("管理员 give 命令单次允许给予的最高等级（范围 1~1000）")
        @Range(min = 1, max = 1000, clamp = true) @Default("100") int maxGiveLevel,
        @Comment("管理员 give 命令单次允许给予的最大数量（范围 1~2304）")
        @Range(min = 1, max = 2304, clamp = true) @Default("64") int maxGiveAmount
    ) {
        public static final CommandSettings DEFAULT = new CommandSettings(
            "minion",
            List.of("minions", "am"),
            "Open AetherMinions control menu",
            "aetherminions",
            List.of("aminion", "adminminion", "aminions"),
            "AetherMinions admin command",
            100,
            64
        );

        public CommandSettings {
            playerCommand = (playerCommand == null || playerCommand.isBlank()) ? "minion" : playerCommand.trim().toLowerCase(Locale.ROOT);
            playerAliases = playerAliases == null ? List.of("minions", "am") : playerAliases.stream()
                .filter(s -> s != null && !s.isBlank()).map(s -> s.trim().toLowerCase(Locale.ROOT)).toList();
            playerDescription = (playerDescription == null || playerDescription.isBlank()) ? "Open AetherMinions control menu" : playerDescription;
            adminCommand = (adminCommand == null || adminCommand.isBlank()) ? "aetherminions" : adminCommand.trim().toLowerCase(Locale.ROOT);
            adminAliases = adminAliases == null ? List.of("aminion", "adminminion", "aminions") : adminAliases.stream()
                .filter(s -> s != null && !s.isBlank()).map(s -> s.trim().toLowerCase(Locale.ROOT)).toList();
            adminDescription = (adminDescription == null || adminDescription.isBlank()) ? "AetherMinions admin command" : adminDescription;
            if (maxGiveLevel < 1) maxGiveLevel = 100;
            if (maxGiveAmount < 1) maxGiveAmount = 64;
        }
    }

    public record BalanceSettings(
        @Comment("全服工偶作业间隔倍率（<1.0 更快，>1.0 更慢）")
        @Default("1.0") @Range(min = 0.05, max = 10.0) double actionIntervalMultiplier,
        @Comment("全服升级费用倍率")
        @Default("1.0") @Range(min = 0.0, max = 100.0) double upgradePriceMultiplier,
        @Comment("全服商店售价倍率")
        @Default("1.0") @Range(min = 0.0, max = 100.0) double shopPriceMultiplier,
        @Comment("全服工偶存储容量倍率")
        @Default("1.0") @Range(min = 0.1, max = 50.0) double storageCapacityMultiplier,
        @Comment("全服饱食度上限倍率")
        @Default("1.0") @Range(min = 0.1, max = 50.0) double hungerCapacityMultiplier,
        @Comment("全服工偶出售收益倍率")
        @Default("1.0") @Range(min = 0.05, max = 50.0) double sellRevenueMultiplier,
        @Comment("全服工偶经验产出倍率")
        @Default("1.0") @Range(min = 0.0, max = 50.0) double expGainMultiplier
    ) {
        public static final BalanceSettings DEFAULT = new BalanceSettings(1.0, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0);

        public BalanceSettings {
            actionIntervalMultiplier = clampPositive(actionIntervalMultiplier, 1.0, 0.05, 10.0);
            upgradePriceMultiplier = clampNonNegative(upgradePriceMultiplier, 1.0, 100.0);
            shopPriceMultiplier = clampNonNegative(shopPriceMultiplier, 1.0, 100.0);
            storageCapacityMultiplier = clampPositive(storageCapacityMultiplier, 1.0, 0.1, 50.0);
            hungerCapacityMultiplier = clampPositive(hungerCapacityMultiplier, 1.0, 0.1, 50.0);
            sellRevenueMultiplier = clampPositive(sellRevenueMultiplier, 1.0, 0.05, 50.0);
            expGainMultiplier = clampNonNegative(expGainMultiplier, 1.0, 50.0);
        }

        private static double clampPositive(double v, double def, double min, double max) {
            return (!Double.isFinite(v) || v <= 0.0) ? def : Math.max(min, Math.min(max, v));
        }

        private static double clampNonNegative(double v, double def, double max) {
            return (!Double.isFinite(v) || v < 0.0) ? def : Math.min(max, v);
        }
    }

    public record FeaturePermissionsSettings(
        @Comment("是否启用下方各项便捷与批量功能的独立权限校验（true 时需具备对应权限节点，false 时所有玩家开箱即用）")
        @Default("false") boolean enforce,
        @Comment("世界内手持食物/燃料直接右键投喂与充能权限节点")
        @Default("aetherminions.feature.smart-hand") String smartHand,
        @Comment("快捷键一键收取工偶库存与经验权限节点")
        @Default("aetherminions.feature.quick-collect") String quickCollect,
        @Comment("快捷键一键出售工偶库存权限节点")
        @Default("aetherminions.feature.quick-sell") String quickSell,
        @Comment("我的工偶列表「一键全部金币喂饱」权限节点")
        @Default("aetherminions.feature.batch-feed") String batchFeed,
        @Comment("我的工偶列表「一键提取全部经验」权限节点")
        @Default("aetherminions.feature.batch-exp") String batchExp,
        @Comment("我的工偶列表「一键全部暂停/恢复」权限节点")
        @Default("aetherminions.feature.batch-toggle") String batchToggle,
        @Comment("通过 /minion list 远程打开工偶控制面板权限节点")
        @Default("aetherminions.feature.remote-manage") String remoteManage
    ) {
        public static final FeaturePermissionsSettings DEFAULT = new FeaturePermissionsSettings(
            false,
            "aetherminions.feature.smart-hand",
            "aetherminions.feature.quick-collect",
            "aetherminions.feature.quick-sell",
            "aetherminions.feature.batch-feed",
            "aetherminions.feature.batch-exp",
            "aetherminions.feature.batch-toggle",
            "aetherminions.feature.remote-manage"
        );

        public FeaturePermissionsSettings {
            smartHand = nonBlankOr(smartHand, "aetherminions.feature.smart-hand");
            quickCollect = nonBlankOr(quickCollect, "aetherminions.feature.quick-collect");
            quickSell = nonBlankOr(quickSell, "aetherminions.feature.quick-sell");
            batchFeed = nonBlankOr(batchFeed, "aetherminions.feature.batch-feed");
            batchExp = nonBlankOr(batchExp, "aetherminions.feature.batch-exp");
            batchToggle = nonBlankOr(batchToggle, "aetherminions.feature.batch-toggle");
            remoteManage = nonBlankOr(remoteManage, "aetherminions.feature.remote-manage");
        }

        public boolean hasFeature(@Nullable org.bukkit.entity.Player player, String node) {
            return UnifiedPermissionService.allowsFeature(player, enforce, "aetherminions.admin", node);
        }

        private static String nonBlankOr(@Nullable String v, String def) {
            return (v == null || v.isBlank()) ? def : v.trim();
        }
    }

    public record HooksSettings(
        @Comment("是否联动 RoseStacker 堆叠生物与刷怪笼插件")
        @Default("true") boolean roseStackerEnabled,
        @Comment("是否注册本插件的 PlaceholderAPI 变量扩展")
        @Default("true") boolean placeholderApiEnabled,
        @Comment("是否在全息等文本中解析其他插件的 PlaceholderAPI 变量")
        @Default("true") boolean parseExternalPlaceholders,
        @Comment("物品收购估价优先级（完全按顺序执行）：AETHER_SKY / EXTERNAL（第三方估值插件）/ LOCAL（settings/economy.yml 本地价格表）")
        List<String> worthPriority
    ) {
        public static final List<String> DEFAULT_WORTH_PRIORITY = List.of("AETHER_SKY", "EXTERNAL", "LOCAL");
        public static final HooksSettings DEFAULT = new HooksSettings(true, true, true, DEFAULT_WORTH_PRIORITY);

        public HooksSettings {
            worthPriority = (worthPriority == null || worthPriority.isEmpty())
                ? DEFAULT_WORTH_PRIORITY
                : List.copyOf(worthPriority);
        }
    }

    public static final GuiItemSpec DEFAULT_PLACE_ITEM = new GuiItemSpec(
        "PLAYER_HEAD",
        1,
        "<gradient:#38bdf8:#34d399>{job_name} <gray>[<gold>Lv.{level}<gray>]",
        List.of(
            "<gray>放置即可部署这名工偶开始自动劳作",
            "",
            "<gray>工种: <gradient:#38bdf8:#34d399>{job_name}",
            "<gray>等级: <gold>{level}",
            "<gray>饱食度: <green>{hunger} <gray>| 累计统计: <yellow>{stat}"
        ),
        false, false, null, "mirror", null, List.of(), null,
        Map.of(), null, null, null, null, null, false, null, null, null,
        List.of(), List.of(), List.of(), List.of(), List.of()
    );

    public record PerformanceSettings(
        @Comment("后台计算线程数（0 表示自动按服务器核心数分配 1~4，修改需重启）")
        @Range(min = 0, max = 8) int workerThreads,
        @Comment("单区块每周期最多处理的工偶任务数，防止大农场瞬时卡顿")
        @Range(min = 1, max = 128) int regionBudgetPerChunk,
        @Comment("工偶模型可见视距（单位：方块，范围 12~128）")
        @Range(min = 12, max = 128) int viewDistance,
        @Comment("头顶全息可见视距（单位：方块，范围 4~64）")
        @Range(min = 4, max = 64) int hologramViewDistance,
        @Comment("点击工偶防连点防抖时间（毫秒，范围 50~2000）")
        @Range(min = 50, max = 2000) long interactionDebounceMs,
        @Comment("空间索引实体可见集触发扫描的最小移动距离（方块，默认 4.0）")
        @Default("4.0") @Range(min = 1.0, max = 16.0) double entityMoveReconcileBlocks,
        @Comment("空间索引全息可见集触发扫描的最小移动距离（方块，默认 2.0）")
        @Default("2.0") @Range(min = 0.5, max = 8.0) double hologramMoveReconcileBlocks,
        @Comment("视距边缘滞回缓冲距离（方块，防止边界来回抖动反复生成/销毁实体，默认 4.0）")
        @Default("4.0") @Range(min = 0.0, max = 16.0) double viewHysteresisBlocks,
        @Comment("默认工作动画发包步进间隔（单位：tick，2 = 10 FPS 兼顾丝滑与低带宽）")
        @Default("2") @Range(min = 1, max = 8) int animationFrameStepTicks,
        @Comment("是否启用事件驱动休眠（暂停/离线/未加载区块/饥饿无观察者工偶自动移出高频 Tick 队列）")
        @Default("true") boolean enableDormancy
    ) {
        public static final PerformanceSettings DEFAULT = new PerformanceSettings(
            0, 12, 40, 12, 200L, 4.0, 2.0, 4.0, 2, true
        );

        public PerformanceSettings {
            if (!Double.isFinite(entityMoveReconcileBlocks) || entityMoveReconcileBlocks < 1.0) entityMoveReconcileBlocks = 4.0;
            if (!Double.isFinite(hologramMoveReconcileBlocks) || hologramMoveReconcileBlocks < 0.5) hologramMoveReconcileBlocks = 2.0;
            if (!Double.isFinite(viewHysteresisBlocks) || viewHysteresisBlocks < 0.0) viewHysteresisBlocks = 4.0;
            if (animationFrameStepTicks < 1) animationFrameStepTicks = 2;
        }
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
        boolean autoUnlinkInvalidChest
    ) {
        public static final AdvancedGameplaySettings DEFAULT = new AdvancedGameplaySettings(
            OverflowPolicy.PAUSE, true, true, true, true, true
        );

        public AdvancedGameplaySettings {
            if (overflowPolicy == null) overflowPolicy = OverflowPolicy.PAUSE;
        }
    }

    public record VisualSettings(
        @Comment("劳作时头部/视线追踪目标方块或生物")
        @Default("true") boolean targetLookTracking,
        @Comment("暂停/饥饿/满仓时启用状态姿势反应")
        @Default("true") boolean poseReactions,
        @Comment("饥饿时是否开启发光描边提示")
        @Default("true") boolean hungryGlow,
        @Comment("暂停时（PLAYER 模型）是否自动进入蹲姿休息")
        @Default("true") boolean pausedCrouch,
        @Comment("劳作后注视目标停留 tick 数（范围 5~200）")
        @Default("30") @Range(min = 5, max = 200) int focusLookHoldTicks,
        @Comment("闲置随机转头观望概率（0~100%）")
        @Default("35") @Range(min = 0, max = 100) int idleLookChancePercent,
        @Comment("暂停状态引用的姿势名（对应 settings/cosmetics.yml -> poses）")
        @Default("paused_droop") String pausedPoseId,
        @Comment("饥饿状态引用的姿势名（对应 settings/cosmetics.yml -> poses）")
        @Default("hungry_droop") String hungryPoseId,
        @Comment("满仓状态引用的姿势名（对应 settings/cosmetics.yml -> poses）")
        @Default("mini_default") String fullPoseId
    ) {
        public static final VisualSettings DEFAULT = new VisualSettings(
            true, true, true, true, 30, 35,
            "paused_droop", "hungry_droop", "mini_default"
        );

        public VisualSettings {
            if (focusLookHoldTicks <= 0) focusLookHoldTicks = 30;
            if (idleLookChancePercent < 0) idleLookChancePercent = 0;
            if (idleLookChancePercent > 100) idleLookChancePercent = 100;
            if (pausedPoseId == null || pausedPoseId.isBlank()) pausedPoseId = "paused_droop";
            if (hungryPoseId == null || hungryPoseId.isBlank()) hungryPoseId = "hungry_droop";
            if (fullPoseId == null || fullPoseId.isBlank()) fullPoseId = "mini_default";
        }
    }

    public record ToolSettings(
        @Comment("是否启用玩家自带附魔工具槽")
        @Default("true") boolean enabled,
        @Comment("是否强制要求必须装备玩家工具才允许工作")
        @Default("false") boolean requirePlayerTool,
        @Comment("工偶作业时是否消耗玩家装备工具的耐久度")
        @Default("false") boolean consumeDurability,
        @Comment("消耗耐久时是否受「耐久」附魔减免")
        @Default("true") boolean respectUnbreaking,
        @Comment("工具耐久即将耗尽时是否自动暂停工偶防止损毁")
        @Default("true") boolean preventBreak,
        @Comment("是否允许工偶产出经验优先修复带「经验修补」附魔的工具")
        @Default("true") boolean allowMending,
        @Comment("每级「效率」附魔缩减工作间隔的比例（如 0.06 表示每级加快 6%）")
        @Default("0.06") @Range(min = 0.0, max = 0.5) double efficiencySpeedBonusPerLevel,
        @Comment("「效率」附魔累计最大提速缩减上限（范围 0.05~0.95）")
        @Default("0.55") @Range(min = 0.05, max = 0.95) double maxSpeedReduction,
        @Comment("「经验修补」每 1 点经验恢复的耐久值（范围 1~16）")
        @Default("2") @Range(min = 1, max = 16) int mendingRepairPerExp,
        @Comment("渔夫每级「饵钓」附魔提升额外收获概率的百分比（范围 0~100）")
        @Default("12") @Range(min = 0, max = 100) int lureBonusChancePerLevel,
        @Comment("猎手装备「锋利」附魔武器时的基础额外伤害")
        @Default("0.5") double sharpnessBaseDamage,
        @Comment("猎手装备「锋利」附魔武器时每级额外增加的伤害")
        @Default("0.5") double sharpnessDamagePerLevel,
        @Comment("猎手「亡灵杀手」每级对亡灵生物额外增加的伤害")
        @Default("2.5") double smiteDamagePerLevel,
        @Comment("猎手「节肢杀手」每级对节肢生物额外增加的伤害")
        @Default("2.5") double baneDamagePerLevel,
        @Comment("各策略默认允许装备的工具通配符（未在 jobs/*.yml 指定 allowed-tools 时采用；留空列表表示该策略不支持工具槽）")
        Map<String, List<String>> strategyDefaults
    ) {
        public static final Map<String, List<String>> DEFAULT_STRATEGY_TOOLS = defaultStrategyTools();

        public static final ToolSettings DEFAULT = new ToolSettings(
            true, false, false, true, true, true,
            0.06, 0.55, 2, 12, 0.5, 0.5, 2.5, 2.5,
            DEFAULT_STRATEGY_TOOLS
        );

        public ToolSettings {
            if (!Double.isFinite(efficiencySpeedBonusPerLevel) || efficiencySpeedBonusPerLevel < 0.0) efficiencySpeedBonusPerLevel = 0.06;
            if (!Double.isFinite(maxSpeedReduction) || maxSpeedReduction <= 0.0) maxSpeedReduction = 0.55;
            if (maxSpeedReduction > 0.95) maxSpeedReduction = 0.95;
            if (mendingRepairPerExp <= 0) mendingRepairPerExp = 2;
            if (lureBonusChancePerLevel < 0) lureBonusChancePerLevel = 12;
            if (!Double.isFinite(sharpnessBaseDamage) || sharpnessBaseDamage < 0.0) sharpnessBaseDamage = 0.5;
            if (!Double.isFinite(sharpnessDamagePerLevel) || sharpnessDamagePerLevel < 0.0) sharpnessDamagePerLevel = 0.5;
            if (!Double.isFinite(smiteDamagePerLevel) || smiteDamagePerLevel < 0.0) smiteDamagePerLevel = 2.5;
            if (!Double.isFinite(baneDamagePerLevel) || baneDamagePerLevel < 0.0) baneDamagePerLevel = 2.5;
            if (strategyDefaults == null || strategyDefaults.isEmpty()) {
                strategyDefaults = DEFAULT_STRATEGY_TOOLS;
            } else {
                Map<String, List<String>> norm = new LinkedHashMap<>();
                strategyDefaults.forEach((k, v) -> {
                    if (k != null && !k.isBlank()) {
                        norm.put(k.trim().toLowerCase(Locale.ROOT), v == null ? List.of() : List.copyOf(v));
                    }
                });
                strategyDefaults = Collections.unmodifiableMap(norm);
            }
        }

        public List<String> allowedPatternsForStrategy(@Nullable String strategyId) {
            if (strategyId == null || strategyId.isBlank()) return List.of();
            return strategyDefaults.getOrDefault(strategyId.trim().toLowerCase(Locale.ROOT), List.of());
        }

        private static Map<String, List<String>> defaultStrategyTools() {
            Map<String, List<String>> map = new LinkedHashMap<>();
            map.put("miner", List.of("*_PICKAXE", "*_SHOVEL"));
            map.put("generator", List.of("*_PICKAXE", "*_SHOVEL"));
            map.put("lumberjack", List.of("*_AXE"));
            map.put("farmer", List.of("*_HOE"));
            map.put("slayer", List.of("*_SWORD", "*_AXE", "TRIDENT", "MACE"));
            map.put("fisher", List.of("FISHING_ROD"));
            return Collections.unmodifiableMap(map);
        }
    }

    public record OfflineCatchupSettings(
        @Comment("是否开启离线收益补算")
        @Default("false") boolean enabled,
        @Comment("单次最多补算的离线时长（小时，范围 1~720）")
        @Default("24") @Range(min = 1, max = 720) int maxHours,
        @Comment("离线补算效率倍率（范围 0.01~2.0）")
        @Default("0.5") double efficiencyMultiplier,
        @Comment("离线补算是否同步消耗饱食度")
        @Default("true") boolean consumeHunger,
        @Comment("补算完成后是否向主人发送收益汇总提示")
        @Default("true") boolean notifyOwner
    ) {
        public static final OfflineCatchupSettings DEFAULT = new OfflineCatchupSettings(false, 24, 0.5, true, true);

        public OfflineCatchupSettings {
            if (maxHours <= 0) maxHours = 24;
            if (!Double.isFinite(efficiencyMultiplier) || efficiencyMultiplier <= 0.0) efficiencyMultiplier = 0.5;
            if (efficiencyMultiplier > 2.0) efficiencyMultiplier = 2.0;
        }
    }

    public record ConfirmSettings(
        @Comment("按钮内二次点击确认的超时秒数（范围 1~30）")
        @Default("5") @Range(min = 1, max = 30) int timeoutSeconds,
        @Comment("购买/升级费用达到此阈值时强制使用高危确认弹窗（0 表示不按金额触发）")
        @Default("0.0") double highCostThreshold
    ) {
        public static final ConfirmSettings DEFAULT = new ConfirmSettings(5, 0.0);

        public ConfirmSettings {
            if (timeoutSeconds <= 0) timeoutSeconds = 5;
            if (timeoutSeconds > 30) timeoutSeconds = 30;
            if (!Double.isFinite(highCostThreshold) || highCostThreshold < 0.0) highCostThreshold = 0.0;
        }
    }

    public record GameplaySettings(
        @Comment("是否要求工偶主人在线时才继续工作")
        boolean requireOwnerOnlineToWork,
        @Comment("是否开启操作审计日志")
        boolean enableAuditLogs,
        @Comment("是否关闭饱食度机制")
        boolean disableHunger,
        @Comment("是否关闭工偶随机冒泡对话")
        boolean disableTalk,
        @Comment("是否关闭工偶工作时的挥手/脉冲动作")
        boolean disableArmAnimation,
        @Comment("是否启用世界内智能手持右键交互（拿食物右键直喂、拿燃料右键直充）")
        @Default("true") boolean smartHandInteract,
        @Comment("工偶冒泡对话持续显示秒数（范围 1~30）")
        @Range(min = 1, max = 30) int talkDurationSeconds,
        @Comment("通过菜单传送到工偶位置的费用（0 表示免费）")
        @Range(min = 0, max = 100000000) double teleportPrice,
        @Comment("绑定箱子的最大允许距离（方块，范围 4~128）")
        @Range(min = 4, max = 128) int maxChestLinkDistance,
        @Comment("自定义工偶名称的最大字符长度（范围 3~64）")
        @Range(min = 3, max = 64) int maxNameLength,
        @Comment("回收工偶时是否保留累计作业统计")
        boolean keepStatsOnPickup,
        @Comment("回收工偶时是否保留当前剩余饱食度")
        boolean keepHungerOnPickup,
        @Comment("标准数字格式模板（仅 compact-number-format 为 false 时生效）")
        @NonBlank String numberFormat,
        @Comment("工偶执行方块作业时是否同步校验领地与保护权限")
        boolean syncProtectionCheckOnWork,
        @Comment("进阶行为策略配置")
        AdvancedGameplaySettings advanced,
        @Comment("点击工偶快捷键映射：OPEN_MENU / QUICK_COLLECT_ALL / TOGGLE_PAUSE / QUICK_SELL / PICKUP / ROTATE / NONE")
        ClickBindings clickActions,
        @Comment("灵动外观与状态反应表现")
        VisualSettings visuals,
        @Comment("玩家自带附魔工具槽与附魔倍率配置")
        ToolSettings tools,
        @Comment("离线收益补算配置")
        OfflineCatchupSettings offlineCatchup,
        @Comment("是否开启大数字简写")
        @Default("true") boolean compactNumberFormat,
        @Comment("自动出售定期汇总提醒间隔（单位：tick，0 表示关闭）")
        @Default("12000") @Range(min = 0, max = 720000) int sellNotifyIntervalTicks,
        @Comment("自动出售收益统计滑窗时长（单位：秒）")
        @Default("600") @Range(min = 60, max = 86400) int salesWindowSeconds,
        @Comment("收集者允许吸取的掉落物最大拾取延迟")
        @Default("32767") @Range(min = 0, max = 32767) int maxPickupDelay,
        @Comment("是否严格仅允许 settings/economy.yml 中 foods 配置的食物")
        @Default("false") boolean strictFeedFoods,
        @Comment("strict-feed-foods=false 时未配置原版食物的默认恢复饱食度")
        @Default("8") @Range(min = 0, max = 1000) int fallbackEdibleRestore,
        @Comment("是否允许直接投入模块 vanilla-aliases 中绑定的原版物品作为燃料")
        @Default("true") boolean allowVanillaFuels,
        @Comment("两个工偶之间的最小放置间距（方块）")
        @Default("0.0") @Range(min = 0.0, max = 64.0) double minPlacementDistance,
        @Comment("操作日志保留天数（0 表示不限）")
        @Default("30") @Range(min = 0, max = 3650) int auditLogRetentionDays,
        @Comment("操作日志最大保留行数（0 表示不限）")
        @Default("0") @Range(min = 0, max = 10000000) int auditLogMaxRows,
        @Comment("是否允许添加离线玩家作为信任成员")
        @Default("true") boolean allowOfflineTrust,
        @Comment("全局最小工作间隔（tick，范围 1~200）")
        @Default("4") @Range(min = 1, max = 200) int minActionIntervalTicks,
        @Comment("每次有效作业默认消耗的饱食度")
        @Default("1") @Range(min = 0, max = 100) int hungerCostPerCycle,
        @Comment("离线补算单次最大周期上限")
        @Default("100000") @Range(min = 100, max = 1000000) int maxOfflineCycles,
        @Comment("交互确认全局策略")
        ConfirmSettings confirm
    ) {
        public static final GameplaySettings DEFAULT = new GameplaySettings(
            true, true, false, false, false, true, 3, 100.0, 48, 32, true, true, "#,##0.00", true,
            AdvancedGameplaySettings.DEFAULT,
            ClickBindings.DEFAULT,
            VisualSettings.DEFAULT,
            ToolSettings.DEFAULT,
            OfflineCatchupSettings.DEFAULT,
            true, 12000, 600, 32767, false, 8, true, 0.0, 30, 0, true, 4, 1, 100000,
            ConfirmSettings.DEFAULT
        );

        public GameplaySettings {
            if (advanced == null) advanced = AdvancedGameplaySettings.DEFAULT;
            if (clickActions == null) clickActions = ClickBindings.DEFAULT;
            if (visuals == null) visuals = VisualSettings.DEFAULT;
            if (tools == null) tools = ToolSettings.DEFAULT;
            if (offlineCatchup == null) offlineCatchup = OfflineCatchupSettings.DEFAULT;
            if (confirm == null) confirm = ConfirmSettings.DEFAULT;
            if (salesWindowSeconds < 60) salesWindowSeconds = 600;
            if (maxPickupDelay < 0) maxPickupDelay = 32767;
            if (fallbackEdibleRestore < 0) fallbackEdibleRestore = 0;
            if (!Double.isFinite(minPlacementDistance) || minPlacementDistance < 0.0) minPlacementDistance = 0.0;
            if (auditLogRetentionDays < 0) auditLogRetentionDays = 0;
            if (auditLogMaxRows < 0) auditLogMaxRows = 0;
            if (minActionIntervalTicks < 1) minActionIntervalTicks = 4;
            if (hungerCostPerCycle < 0) hungerCostPerCycle = 1;
            if (maxOfflineCycles < 100) maxOfflineCycles = 100000;
        }

        public OverflowPolicy overflowPolicy() { return advanced.overflowPolicy(); }
        public boolean dropWhenStorageDisabled() { return advanced.dropWhenStorageDisabled(); }
        public boolean smeltBeforeChest() { return advanced.smeltBeforeChest(); }
        public boolean sellBeforeChest() { return advanced.sellBeforeChest(); }
        public boolean refillHungerOnUpgrade() { return advanced.refillHungerOnUpgrade(); }
        public boolean autoUnlinkInvalidChest() { return advanced.autoUnlinkInvalidChest(); }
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
        String fullIconMaterial,
        @Default("FIXED") String alertIconTransform,
        @Nullable GuiItemSpec hungryAlertIcon,
        @Nullable GuiItemSpec pausedAlertIcon,
        @Nullable GuiItemSpec fullAlertIcon
    ) {
        public static final HologramStyle DEFAULT = new HologramStyle(
            1.0, BillboardMode.CENTER, TextAlignment.CENTER, 255, true, false, false, true, 1.0,
            true, 0.55, 0.42, "COOKED_BEEF", "BARRIER", "CHEST", "FIXED", null, null, null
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
            if (alertIconTransform == null || alertIconTransform.isBlank()) alertIconTransform = "FIXED";
        }

        public GuiItemSpec resolveAlertItemSpec(String state) {
            GuiItemSpec override = switch (state) {
                case "HUNGRY" -> hungryAlertIcon;
                case "PAUSED" -> pausedAlertIcon;
                case "STORAGE_FULL" -> fullAlertIcon;
                default -> null;
            };
            if (override != null) return override;
            String matName = switch (state) {
                case "HUNGRY" -> hungryIconMaterial;
                case "PAUSED" -> pausedIconMaterial;
                case "STORAGE_FULL" -> fullIconMaterial;
                default -> "BARRIER";
            };
            Material mat = MinionCodecs.parseMaterial(matName, Material.BARRIER);
            return GuiItemSpec.simple(mat.name());
        }

        public byte alertTransformOrdinal() {
            try {
                return (byte) org.bukkit.entity.ItemDisplay.ItemDisplayTransform.valueOf(
                    alertIconTransform.trim().toUpperCase(Locale.ROOT)
                ).ordinal();
            } catch (IllegalArgumentException ignored) {
                return 7;
            }
        }

        public byte opacityByte() {
            int clamped = Math.max(0, Math.min(255, opacity));
            return clamped >= 255 ? (byte) -1 : (byte) clamped;
        }
    }

    public static final class HologramSettings {
        private boolean enabled;
        @Range(min = 10, max = 1200)
        private int updateIntervalTicks;
        @Range(min = 0.5, max = 6.0)
        private double offsetY;
        @Range(min = 60, max = 600)
        private int lineWidth;
        private String backgroundColor;
        private List<String> lines;
        private HologramStyle style;
        private transient int backgroundArgb;

        public static final HologramSettings DEFAULT = new HologramSettings(
            true, 40, 2.15, 220, "#40000000",
            List.of(
                "<gradient:#38bdf8:#34d399>{name} <gray>[<gold>Lv.{level}<gray>]",
                "<gray>状态: {status} <gray>| 饱食度: <green>{hunger}<gray>/<dark_green>{max_hunger}",
                "<gray>库存: <yellow>{items}<gray>/<gold>{max_items}"
            ),
            HologramStyle.DEFAULT
        );

        public HologramSettings() {
        }

        public HologramSettings(
            boolean enabled,
            int updateIntervalTicks,
            double offsetY,
            int lineWidth,
            String backgroundColor,
            List<String> lines,
            HologramStyle style
        ) {
            this.enabled = enabled;
            this.updateIntervalTicks = updateIntervalTicks;
            this.offsetY = offsetY;
            this.lineWidth = lineWidth;
            this.backgroundColor = backgroundColor;
            this.lines = lines;
            this.style = style;
            prepare();
        }

        @PostLoad
        public void prepare() {
            if (lines == null) lines = List.of();
            if (style == null) style = HologramStyle.DEFAULT;
            this.backgroundArgb = PaperCodecs.decodeArgbColor(backgroundColor, PaperCodecs.DEFAULT_BACKGROUND_COLOR);
        }

        public boolean enabled() { return enabled; }
        public int updateIntervalTicks() { return updateIntervalTicks; }
        public double offsetY() { return offsetY; }
        public int lineWidth() { return lineWidth; }
        public String backgroundColor() { return backgroundColor; }
        public List<String> lines() { return lines; }
        public HologramStyle style() { return style; }
        public int backgroundArgb() { return backgroundArgb; }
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

    public record ProtectionSettings(
        @Default("true") boolean enabled,
        @Default("BREAK") ProbeMode probeMode,
        @Default("ANY_ALLOW") ProbePolicy probePolicy,
        List<String> ignoredWorlds,
        List<String> ignoredListeners,
        @Default("true") boolean reportCulprit,
        @Default("30") @Range(min = 0, max = 3600) int cacheSeconds
    ) {
        public static final ProtectionSettings DEFAULT = new ProtectionSettings(
            true, ProbeMode.BREAK, ProbePolicy.ANY_ALLOW, List.of(), List.of(), true, 30
        );

        public ProtectionSettings {
            if (probeMode == null) probeMode = ProbeMode.BREAK;
            if (probePolicy == null) probePolicy = ProbePolicy.ANY_ALLOW;
            if (ignoredWorlds == null) ignoredWorlds = List.of();
            if (ignoredListeners == null) ignoredListeners = List.of();
            if (cacheSeconds < 0) cacheSeconds = 0;
        }

        public com.aether.protection.ProtectionConfig toProtectionConfig() {
            return new com.aether.protection.ProtectionConfig(
                enabled, probeMode, probePolicy, ignoredWorlds, ignoredListeners, reportCulprit, cacheSeconds,
                reportCulprit, List.of("CraftEngine", "AetherChests")
            );
        }
    }

    public record LimitGroup(String permission, @Range(min = 0, max = 10000) int limit) {
    }

    public record PlaceLimitSettings(
        boolean perJobTypeLimit,
        @Default("1") @Range(min = 0, max = 10000) int defaultLimit,
        List<LimitGroup> groups,
        @Default("0") @Range(min = 0, max = 10000) int maxPerRegion,
        @Default("0") @Range(min = 0, max = 1000) int maxPerChunk,
        @Default("0") @Range(min = 0, max = 32) int areaLimitRadiusChunks,
        @Default("0") @Range(min = 0, max = 10000) int maxPerArea
    ) {
        public static final PlaceLimitSettings DEFAULT = new PlaceLimitSettings(
            false, 1,
            List.of(
                new LimitGroup("aetherminions.limit.default", 3),
                new LimitGroup("aetherminions.limit.vip", 6),
                new LimitGroup("aetherminions.limit.mvp", 12)
            ),
            0, 0, 0, 0
        );

        public PlaceLimitSettings {
            if (defaultLimit < 0) defaultLimit = 0;
            if (groups == null) groups = List.of();
            if (areaLimitRadiusChunks < 0) areaLimitRadiusChunks = 0;
            if (maxPerArea < 0) maxPerArea = 0;
        }
    }

    @PostLoad
    public void validate(ConfigDiagnostics diag) {
        if (performance.hologramViewDistance() > performance.viewDistance()) {
            diag.warn(
                DiagnosticCategory.VALIDATION,
                SourceSpan.ofSource("config.yml"),
                "performance.hologram-view-distance",
                "全息视距大于实体视距，实际渲染将在实体视距内生效。"
            );
        }
    }
}
