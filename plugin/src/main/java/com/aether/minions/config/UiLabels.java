package com.aether.minions.config;

import com.aether.config.annotation.Default;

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
