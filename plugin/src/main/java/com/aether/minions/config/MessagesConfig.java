package com.aether.minions.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Version;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Two-level sectioned localization schema for {@code lang/<locale>.yml}.
 */
@Header("AetherMinions 本地化消息配置（两级模块分节，支持 MiniMessage 与 <key> 占位符）")
@Version(value = 1, key = "messages-version", autoBackup = true)
public record MessagesConfig(
    @Comment("全局聊天消息前缀") String prefix,
    Map<String, String> common,
    Map<String, String> minion,
    Map<String, String> upgrade,
    Map<String, String> feed,
    Map<String, String> chest,
    Map<String, String> storage,
    Map<String, String> setting,
    Map<String, String> trust,
    Map<String, String> teleport,
    Map<String, String> shop,
    Map<String, String> tool,
    Map<String, String> admin,
    @Comment("工偶头顶随机对话气泡内容") List<String> talkLines,
    @Comment("界面状态与占位符文本") UiLabels uiLabels
) {
    private static final String DEFAULT_PREFIX = "<gradient:#38bdf8:#34d399>AetherMinions</gradient> <dark_gray>»</dark_gray> ";
    private static final List<String> DEFAULT_TALK_LINES = List.of(
        "<gray>「今天也是元气满满的劳作日，老板 <aqua><owner></aqua>！」",
        "<gray>「我已经认真完成 <yellow><stat></yellow> 次作业啦~」",
        "<gray>「只要不饿肚子，我可以一直干到天荒地老！」"
    );

    private static final Map<String, String> DEFAULT_COMMON = Map.of(
        "no-permission", "<red>你没有权限执行此操作。",
        "player-only", "<red>该命令仅限玩家在游戏内执行。",
        "player-not-found", "<red>未找到玩家 <white><player></white>。"
    );

    private static final Map<String, String> DEFAULT_MINION = Map.ofEntries(
        Map.entry("not-found", "<red>未找到目标工偶，可能已被回收。"),
        Map.entry("world-blocked", "<red>当前世界禁止部署工偶。"),
        Map.entry("limit-reached", "<red>你的工偶部署数量已达上限 (<yellow><max></yellow>)。"),
        Map.entry("limit-region-reached", "<red>当前岛屿或领地内的工偶数量已达上限 (<gold><max></gold>)。"),
        Map.entry("limit-chunk-reached", "<red>当前区块内的工偶数量已达上限 (<gold><max></gold>)。"),
        Map.entry("protection-denied", "<red>你无权在此保护区域内部署或操作工偶。"),
        Map.entry("nearby-exists", "<red>该位置或附近已存在工偶，请勿重叠放置。"),
        Map.entry("placed", "<green>已部署 <aqua><job></aqua>（当前 <yellow><placed></yellow>/<gold><max></gold>）。"),
        Map.entry("picked-up", "<green>已回收工偶并将物品放入背包。"),
        Map.entry("rotated", "<green>已将工偶朝向旋转至 <yellow><facing></yellow>。"),
        Map.entry("renamed", "<green>已将工偶名称修改为 <white><name></white>。"),
        Map.entry("name-too-long", "<red>名称长度超过上限（最多 <yellow><max></yellow> 字符）。"),
        Map.entry("exp-collected", "<green>已提取 <yellow><exp></yellow> 点经验值。"),
        Map.entry("exp-empty", "<yellow>工偶当前没有可提取的经验值。"),
        Map.entry("offline-catchup-summary", "<green>离线补算完成：<aqua><minions></aqua> 名工偶共补算产出 <yellow><items></yellow> 件物品。")
    );

    private static final Map<String, String> DEFAULT_UPGRADE = Map.of(
        "upgraded", "<green>工偶已升级至 <gold>Lv.<level></gold>。",
        "max-level", "<yellow>该工偶已达最高等级。",
        "no-money", "<red>金币不足，升级需要 <gold><price></gold>。",
        "requires-higher", "<red>请先提升工偶等级以解锁该能力。",
        "equipped", "<green>已将模块 <aqua><module></aqua> 安装到槽位 <gold>#<slot></gold>。",
        "unequipped", "<yellow>已从槽位 <gold>#<slot></gold> 卸下模块。",
        "slot-locked", "<red>该模块槽尚未解锁，请先提升工偶等级。",
        "invalid", "<red>主手物品不是有效的工偶模块或燃料。"
    );

    private static final Map<String, String> DEFAULT_FEED = Map.of(
        "money", "<green>花费 <gold><price></gold> 填满了工偶的饱食度。",
        "food", "<green>投喂完成，恢复 <yellow><restored></yellow> 点饱食度（当前 <aqua><hunger></aqua>）。",
        "no-food", "<yellow>请先在喂食槽内放入有效食物。",
        "not-hungry", "<yellow>该工偶当前饱食度已满。",
        "no-money", "<red>金币不足，喂食需要 <gold><price></gold>。"
    );

    private static final Map<String, String> DEFAULT_CHEST = Map.of(
        "linking-prompt", "<aqua>请在世界内点击目标容器，点击空气或潜行交互可取消。",
        "linking-cancelled", "<yellow>已取消箱子绑定。",
        "linked", "<green>已将工偶绑定至 <yellow>(<x>, <y>, <z>)</yellow> 的容器。",
        "unlinked", "<green>已解除关联箱子绑定。",
        "not-linked", "<yellow>该工偶尚未绑定关联箱子。",
        "invalid-block", "<red>请点击有效的容器方块（箱子、木桶、潜影盒等）。",
        "too-far", "<red>目标箱子距离过远（上限 <yellow><max></yellow> 格）或不在同世界。",
        "invalidated", "<red>该工偶绑定的箱子已被破坏，已自动解绑。"
    );

    private static final Map<String, String> DEFAULT_STORAGE = Map.ofEntries(
        Map.entry("took", "<green>已取出 <yellow><amount></yellow> 个物品。"),
        Map.entry("took-all", "<green>已提取所有可放入背包的物品。"),
        Map.entry("empty", "<yellow>当前存储内没有可提取物品。"),
        Map.entry("player-full", "<red>背包空间不足，剩余物品保留在工偶存储内。"),
        Map.entry("smelted", "<green>熔炼完成，共转化 <yellow><count></yellow> 个物品。"),
        Map.entry("no-smeltable", "<yellow>存储内没有可熔炼的物品。"),
        Map.entry("sold", "<green>售卖完成，共出售 <yellow><count></yellow> 件物品，净收益 <gold><money></gold>（税率 <gray><tax>%</gray>）。"),
        Map.entry("no-sellable", "<yellow>没有可估值出售的物品。"),
        Map.entry("dropped", "<green>已将存储内物品掉落在工偶脚下。"),
        Map.entry("seller-auto-sold", "<gold>[出售汇总]</gold> <aqua><name></aqua> <green>售出 <yellow><amount></yellow> 件物品，净收益 <gold><money></gold>（税率 <gray><tax>%</gray>）。"),
        Map.entry("seller-summary", "<green>工偶自动出售汇总：共 <yellow><count></yellow> 笔、<yellow><amount></yellow> 件物品，净收益 <gold><money></gold>。")
    );

    private static final Map<String, String> DEFAULT_SETTING = Map.ofEntries(
        Map.entry("working", "<green>工偶已 <aqua>恢复工作</aqua>。"),
        Map.entry("paused", "<yellow>工偶已 <gold>暂停工作</gold>。"),
        Map.entry("hologram-enabled", "<green>工偶头顶全息已 <aqua>开启</aqua>。"),
        Map.entry("hologram-disabled", "<yellow>工偶头顶全息已 <gray>关闭</gray>。"),
        Map.entry("particle-enabled", "<green>工偶粒子特效已 <aqua>开启</aqua>。"),
        Map.entry("particle-disabled", "<yellow>工偶粒子特效已 <gray>关闭</gray>。"),
        Map.entry("particle-changed", "<green>粒子特效已切换为 <aqua><particle></aqua>。"),
        Map.entry("particle-invalid", "<red>无效的粒子类型 <white><particle></white>。"),
        Map.entry("storage-enabled", "<green>内部存储收集已 <aqua>开启</aqua>。"),
        Map.entry("storage-disabled", "<yellow>内部存储收集已 <gray>关闭</gray>（产出将尝试写入绑定箱子）。"),
        Map.entry("skin-changed", "<green>工偶皮肤已更新为 <aqua><skin></aqua>。"),
        Map.entry("skin-invalid", "<red>找不到指定的皮肤配置或尚未解锁权限。")
    );

    private static final Map<String, String> DEFAULT_TRUST = Map.of(
        "added", "<green>已将 <aqua><target></aqua> 添加为信任成员。",
        "removed", "<yellow>已移除信任成员 <aqua><target></aqua>。",
        "already", "<yellow>该玩家已在信任名单中或本身即为主人。",
        "cannot-owner", "<red>无法移除工偶拥有者本身。"
    );

    private static final Map<String, String> DEFAULT_TELEPORT = Map.of(
        "success", "<green>已传送至工偶 <aqua><name></aqua> 所在地（费用 <gold><price></gold>）。",
        "no-money", "<red>金币不足，传送需要 <gold><price></gold>。",
        "world-missing", "<red>目标世界 <white><world></white> 当前未加载。"
    );

    private static final Map<String, String> DEFAULT_SHOP = Map.of(
        "purchased", "<green>已购买 <aqua><job></aqua>，花费 <gold><price></gold>。",
        "no-money", "<red>金币不足，购买需要 <gold><price></gold>。",
        "disabled", "<red>该工种未在商店开放购买。"
    );

    private static final Map<String, String> DEFAULT_TOOL = Map.of(
        "equipped", "<green>已为工偶装备工具 <aqua><tool></aqua>。",
        "unequipped", "<yellow>已取回工偶装备的工具。",
        "invalid", "<red>主手物品不是该工种可用的有效工具。",
        "unsupported", "<red>当前工种不支持装备自定义工具。",
        "paused-durability", "<yellow>工偶 <aqua><name></aqua> 的工具耐久即将耗尽，已自动暂停。",
        "broken", "<red>工偶 <aqua><name></aqua> 装备的工具已损坏。"
    );

    private static final Map<String, String> DEFAULT_ADMIN = Map.of(
        "gave", "<green>已给予 <aqua><player></aqua> <yellow><amount>x <job> (Lv.<level>)</yellow>。",
        "reloaded", "<green>配置、菜单与工种已 <aqua>重载完成</aqua>（<aqua><jobs></aqua> 个工种、<yellow><skins></yellow> 套皮肤）。",
        "about", "<gradient:#38bdf8:#34d399>AetherMinions</gradient> <gray>v<version> | 异步分片: <aqua><shards></aqua> | 在线工偶: <yellow><minions></yellow>"
    );

    public static final MessagesConfig DEFAULT = new MessagesConfig(
        DEFAULT_PREFIX,
        DEFAULT_COMMON, DEFAULT_MINION, DEFAULT_UPGRADE, DEFAULT_FEED,
        DEFAULT_CHEST, DEFAULT_STORAGE, DEFAULT_SETTING, DEFAULT_TRUST,
        DEFAULT_TELEPORT, DEFAULT_SHOP, DEFAULT_TOOL, DEFAULT_ADMIN,
        DEFAULT_TALK_LINES,
        UiLabels.DEFAULT
    );

    public MessagesConfig {
        prefix = prefix != null ? prefix : DEFAULT_PREFIX;
        common = merge(DEFAULT_COMMON, common);
        minion = merge(DEFAULT_MINION, minion);
        upgrade = merge(DEFAULT_UPGRADE, upgrade);
        feed = merge(DEFAULT_FEED, feed);
        chest = merge(DEFAULT_CHEST, chest);
        storage = merge(DEFAULT_STORAGE, storage);
        setting = merge(DEFAULT_SETTING, setting);
        trust = merge(DEFAULT_TRUST, trust);
        teleport = merge(DEFAULT_TELEPORT, teleport);
        shop = merge(DEFAULT_SHOP, shop);
        tool = merge(DEFAULT_TOOL, tool);
        admin = merge(DEFAULT_ADMIN, admin);
        talkLines = talkLines != null ? talkLines : DEFAULT_TALK_LINES;
        uiLabels = uiLabels != null ? uiLabels : UiLabels.DEFAULT;
    }

    public Map<String, String> messages() {
        Map<String, String> out = new LinkedHashMap<>();
        common.forEach((k, v) -> { out.put("common." + k, v); out.put(k, v); });
        minion.forEach((k, v) -> {
            out.put("minion." + k, v);
            switch (k) {
                case "not-found", "placed", "picked-up", "rotated" -> out.put("minion-" + k, v);
                case "nearby-exists" -> out.put("nearby-minion-exists", v);
                default -> out.put(k, v);
            }
        });
        upgrade.forEach((k, v) -> {
            out.put("upgrade." + k, v);
            if ("upgraded".equals(k)) out.put("minion-upgraded", v);
            else out.put("upgrade-" + k, v);
        });
        feed.forEach((k, v) -> { out.put("feed." + k, v); out.put("fed-" + k, v); });
        chest.forEach((k, v) -> { out.put("chest." + k, v); out.put("chest-" + k, v); });
        storage.forEach((k, v) -> {
            out.put("storage." + k, v);
            if (k.startsWith("seller-")) out.put(k, v);
            else out.put("storage-" + k, v);
        });
        setting.forEach((k, v) -> {
            out.put("setting." + k, v);
            if ("working".equals(k) || "paused".equals(k)) out.put("state-" + k, v);
            else out.put(k, v);
        });
        trust.forEach((k, v) -> { out.put("trust." + k, v); out.put("trust-" + k, v); });
        teleport.forEach((k, v) -> { out.put("teleport." + k, v); out.put("teleport-" + k, v); });
        shop.forEach((k, v) -> { out.put("shop." + k, v); out.put("shop-" + k, v); });
        tool.forEach((k, v) -> { out.put("tool." + k, v); out.put("tool-" + k, v); });
        admin.forEach((k, v) -> { out.put("admin." + k, v); out.put("admin-" + k, v); });
        return Map.copyOf(out);
    }

    public record UiLabels(
        String statusWorking,
        String statusPaused,
        String statusHungry,
        String statusUnloaded,
        String trustedOwner,
        String trustedMember,
        String noLinkedChest,
        String anvilRenameTitle,
        String anvilRenameInitialText,
        String anvilTrustTitle,
        String anvilTrustInitialText,
        String unknownPlayer,
        String infinityText
    ) {
        public static final UiLabels DEFAULT = new UiLabels(
            "<green>工作中",
            "<red>已暂停",
            "<gold>饥饿中",
            "<gray>区块休眠",
            "<gold>所有者",
            "<aqua>受信任成员",
            "<gray>未绑定箱子",
            "<gradient:#38bdf8:#34d399>修改工偶名称</gradient>",
            "输入新名称",
            "<gradient:#38bdf8:#34d399>添加信任玩家</gradient>",
            "输入在线玩家名",
            "未知玩家",
            "无限制"
        );
    }

    private static Map<String, String> merge(Map<String, String> defaults, @Nullable Map<String, String> supplied) {
        Map<String, String> m = new LinkedHashMap<>(defaults);
        if (supplied != null) {
            supplied.forEach((k, v) -> {
                if (k != null && v != null) m.put(k, v);
            });
        }
        return Map.copyOf(m);
    }
}
