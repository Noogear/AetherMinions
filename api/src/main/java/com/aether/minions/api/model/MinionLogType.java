package com.aether.minions.api.model;

/**
 * Action categories recorded in the async minion audit log.
 */
public enum MinionLogType {
    PLACE,
    BREAK,
    UPGRADE,
    FEED,
    ROTATE,
    LINK_CHEST,
    UNLINK_CHEST,
    TRUST_ADD,
    TRUST_REMOVE,
    SKIN_CHANGE,
    RENAME,
    SELL,
    DROP,
    /** 产出写入绑定容器被保护检查拒绝（领地 / 箱子锁 / 商店等原因）。 */
    DEPOSIT_BLOCKED,
    /** 玩家装备自定义附魔工具。 */
    TOOL_EQUIP,
    /** 玩家取下自定义附魔工具。 */
    TOOL_UNEQUIP,
    /** 自定义工具耐久耗尽（损坏或触发防爆暂停）。 */
    TOOL_BREAK,
    /** 玩家插入插件槽升级模块或燃料。 */
    UPGRADE_EQUIP,
    /** 玩家取下插件槽升级模块。 */
    UPGRADE_UNEQUIP,
    /** 离线/区块卸载后的收益补算结算。 */
    OFFLINE_CATCHUP
}
