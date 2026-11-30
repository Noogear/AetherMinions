package com.aether.minions.api.model;

/**
 * Filter policy determining whether configured target entries act as an allowlist or denylist.
 */
public enum FilterMode {
    WHITE_LIST,
    BLACK_LIST;

    public boolean allows(boolean matched) {
        return this == WHITE_LIST ? matched : !matched;
    }
}
