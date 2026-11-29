package com.aetherminions.api.model;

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
    DEPOSIT_BLOCKED
}
