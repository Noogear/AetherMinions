package com.aether.minions.api.job;

import com.aether.gui.item.GuiItemSpec;
import com.aether.minions.api.model.EntityModelType;

/**
 * Read-only public metadata describing a registered minion job definition.
 */
public record JobDefinition(
    String id,
    String translatedName,
    String customNameTemplate,
    EntityModelType defaultModelType,
    double shopPrice,
    boolean showOnShop,
    double feedMoneyPrice,
    GuiItemSpec placeItemTemplate,
    int maxLevel
) {
}
