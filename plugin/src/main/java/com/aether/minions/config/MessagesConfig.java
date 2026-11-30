package com.aether.minions.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Version;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Localized MiniMessage templates for {@code messages.yml} with Simplified Chinese defaults.
 */
@Header({
    "AetherMinions 本地化消息配置文件（支持标准 Adventure MiniMessage 格式及 {key} / <key> 占位符）"
})
@Version(value = 1, key = "messages-version", autoBackup = true)
public record MessagesConfig(
    @Comment("全局聊天消息前缀")
    String prefix,

    @Comment("命令与操作反馈消息映射")
    Map<String, String> messages,

    @Comment("工偶头顶随机对话气泡内容（支持 {owner}、{name}、{job}、{level}、{stat}）")
    List<String> talkLines,

    @Comment("界面状态与占位符文本")
    UiLabels uiLabels
) {

    private static final String DEFAULT_PREFIX = "<gradient:#38bdf8:#34d399>AetherMinions</gradient> <dark_gray>»</dark_gray> ";
    private static final List<String> DEFAULT_TALK_LINES = List.of(
        "<gray>「今天也是元气满满的劳作日，老板 <aqua>{owner}</aqua>！」",
        "<gray>「我已经认真完成 <yellow>{stat}</yellow> 次作业啦~」",
        "<gray>「只要不饿肚子，我可以一直干到天荒地老！」"
    );
    private static final Map<String, String> DEFAULT_MESSAGES = createDefaultMessages();

    public static final MessagesConfig DEFAULT = new MessagesConfig(
        DEFAULT_PREFIX,
        DEFAULT_MESSAGES,
        DEFAULT_TALK_LINES,
        UiLabels.DEFAULT
    );

    public MessagesConfig {
        if (prefix == null) prefix = DEFAULT_PREFIX;
        if (messages == null || messages.isEmpty()) {
            messages = DEFAULT_MESSAGES;
        } else {
            Map<String, String> merged = new LinkedHashMap<>(DEFAULT_MESSAGES);
            merged.putAll(messages);
            messages = Map.copyOf(merged);
        }
        if (talkLines == null) talkLines = DEFAULT_TALK_LINES;
        if (uiLabels == null) uiLabels = UiLabels.DEFAULT;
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
            "<#47D4FF>修改工偶名称",
            "输入新名称",
            "<#47D4FF>添加信任玩家",
            "输入在线玩家名",
            "未知玩家",
            "无限制"
        );
    }

    private static Map<String, String> createDefaultMessages() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("no-permission", "{prefix}<red>你没有权限执行此操作。");
        m.put("player-only", "{prefix}<red>该指令仅限游戏内玩家执行。");
        m.put("player-not-found", "{prefix}<red>未找到玩家 <white>{player}<red>。");
        m.put("minion-not-found", "{prefix}<red>未找到目标工偶，可能已被回收。");
        m.put("world-blocked", "{prefix}<red>当前世界禁止部署工偶。");
        m.put("limit-reached", "{prefix}<red>你的工偶部署数量已达上限 (<yellow>{max}<red>)。");
        m.put("protection-denied", "{prefix}<red>你无权在此保护区域内部署或操作工偶。");
        m.put("nearby-minion-exists", "{prefix}<red>该位置或附近已存在工偶，请勿重叠放置。");
        m.put("minion-placed", "{prefix}<green>成功部署 <aqua>{job}</aqua>！当前已放置: <yellow>{placed}</yellow>/<gold>{max}</gold>。");
        m.put("minion-picked-up", "{prefix}<green>已回收工偶并将对应物品放入背包。");
        m.put("minion-rotated", "{prefix}<green>已将工偶朝向顺时针旋转至 <yellow>{facing}<green>。");
        m.put("minion-upgraded", "{prefix}<green>工偶成功升级至 <gold>Lv.{level}<green>！");
        m.put("upgrade-max-level", "{prefix}<yellow>该工偶已达配置最高等级。");
        m.put("upgrade-no-money", "{prefix}<red>金币不足，升级需要 <gold>{price}<red>。");
        m.put("upgrade-requires-higher", "{prefix}<red>请先升级你的工偶以解锁该能力。");
        m.put("fed-money", "{prefix}<green>花费 <gold>{price}</gold> 填满了工偶的饱食度。");
        m.put("fed-food", "{prefix}<green>投喂成功！恢复了 <yellow>{restored}</yellow> 点饱食度，当前: <green>{hunger}</green>。");
        m.put("fed-no-food", "{prefix}<yellow>请先在喂食槽内放入有效的食物物品。");
        m.put("fed-not-hungry", "{prefix}<yellow>该工偶目前饱食度已满。");
        m.put("fed-no-money", "{prefix}<red>金币不足，喂食需要 <gold>{price}<red>。");
        m.put("exp-collected", "{prefix}<green>成功提取 <yellow>{exp}</yellow> 点经验值。");
        m.put("exp-empty", "{prefix}<yellow>工偶当前没有可供提取的经验值。");
        m.put("chest-linking-prompt", "{prefix}<aqua>请在世界内左键或右键点击目标箱子容器，点击空气或潜行交互可取消。");
        m.put("chest-linking-cancelled", "{prefix}<yellow>已取消箱子绑定。");
        m.put("chest-linked", "{prefix}<green>已成功将该工偶绑定至位于 <yellow>({x}, {y}, {z})</yellow> 的容器！");
        m.put("chest-unlinked", "{prefix}<green>已解除关联箱子绑定。");
        m.put("chest-not-linked", "{prefix}<yellow>该工偶尚未绑定任何关联箱子。");
        m.put("chest-invalid-block", "{prefix}<red>请点击有效的容器方块（箱子、木桶、潜影盒等）。");
        m.put("chest-too-far", "{prefix}<red>目标箱子距离过远（上限 <yellow>{max}</yellow> 格）或不在同世界。");
        m.put("chest-invalidated", "{prefix}<red>该工偶绑定的箱子已被破坏或失效，已自动解绑。");
        m.put("storage-took", "{prefix}<green>已取出 <yellow>{amount}</yellow> 个物品。");
        m.put("storage-took-all", "{prefix}<green>已尽量提取所选物品。");
        m.put("storage-empty", "{prefix}<yellow>该存储项已没有剩余数量。");
        m.put("storage-player-full", "{prefix}<red>你的背包空间不足！剩余物品仍保留在工偶存储内。");
        m.put("storage-smelted", "{prefix}<green>熔炼完成！共转化 <yellow>{count}</yellow> 个可熔炼物品。");
        m.put("storage-no-smeltable", "{prefix}<yellow>存储内当前没有可熔炼的物品。");
        m.put("storage-sold", "{prefix}<green>售卖成功！共出售 <yellow>{count}</yellow> 件物品，净收益 <gold>{money}</gold>（税率 {tax}%）。");
        m.put("storage-no-sellable", "{prefix}<yellow>没有可估值出售的物品。");
        m.put("storage-dropped", "{prefix}<green>已将存储内物品全部掉落在工偶脚下。");
        m.put("seller-auto-sold", "{prefix}<gold>[出售通知] <aqua>{name}</aqua> <green>已售出物品并为你赚取 <gold>{money}</gold>（已扣税 {tax}%）。");
        m.put("state-working", "{prefix}<green>工偶已恢复工作。");
        m.put("state-paused", "{prefix}<yellow>工偶已暂停工作。");
        m.put("hologram-enabled", "{prefix}<green>已开启该工偶头顶全息显示。");
        m.put("hologram-disabled", "{prefix}<yellow>已关闭该工偶头顶全息显示。");
        m.put("particle-enabled", "{prefix}<green>已开启该工偶粒子特效。");
        m.put("particle-disabled", "{prefix}<yellow>已关闭该工偶粒子特效。");
        m.put("particle-changed", "{prefix}<green>粒子特效已切换为 <aqua>{particle}</aqua>。");
        m.put("particle-invalid", "{prefix}<red>无效的粒子类型: <white>{particle}<red>。");
        m.put("storage-enabled", "{prefix}<green>已开启内部存储收集。");
        m.put("storage-disabled", "{prefix}<yellow>已关闭内部存储（产出将尝试直接掉落或写入箱子）。");
        m.put("skin-changed", "{prefix}<green>工偶外观皮肤已更新为 <aqua>{skin}</aqua>。");
        m.put("skin-invalid", "{prefix}<red>找不到指定的皮肤配置或你没有解锁该皮肤权限。");
        m.put("renamed", "{prefix}<green>已将工偶名称修改为 <white>{name}<green>。");
        m.put("name-too-long", "{prefix}<red>名称长度超过上限（最多 <yellow>{max}</yellow> 字符）。");
        m.put("trust-added", "{prefix}<green>已将玩家 <aqua>{target}</aqua> 添加为信任成员。");
        m.put("trust-removed", "{prefix}<yellow>已移除信任成员 <aqua>{target}</aqua>。");
        m.put("trust-already", "{prefix}<yellow>该玩家已在信任名单中或本身即为主人。");
        m.put("trust-cannot-owner", "{prefix}<red>无法移除工偶拥有者本身。");
        m.put("teleport-success", "{prefix}<green>已传送至工偶所在地！费用: <gold>{price}<green>。");
        m.put("teleport-no-money", "{prefix}<red>金币不足，传送需要 <gold>{price}<red>。");
        m.put("teleport-world-missing", "{prefix}<red>目标世界 <white>{world}<red> 当前未加载。");
        m.put("shop-purchased", "{prefix}<green>成功购买 <aqua>{job}</aqua>！花费 <gold>{price}<green>。");
        m.put("shop-no-money", "{prefix}<red>金币不足，购买需要 <gold>{price}<red>。");
        m.put("shop-disabled", "{prefix}<red>该工偶工种未在商店开放购买。");
        m.put("admin-gave", "{prefix}<green>已给予玩家 <aqua>{player}</aqua> <yellow>{amount}x {job} (Lv.{level})<green>。");
        m.put("admin-reloaded", "{prefix}<green>AetherMinions 配置与工种模板热重载成功！共加载 <aqua>{jobs}</aqua> 个工种、<yellow>{skins}</yellow> 套皮肤。");
        m.put("admin-about", "{prefix}<#47D4FF>AetherMinions <gray>v{version} | 异步分片数: <aqua>{shards}</aqua> | 在线工偶数: <yellow>{minions}</yellow>");
        return Map.copyOf(m);
    }
}
