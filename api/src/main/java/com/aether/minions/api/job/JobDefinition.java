package com.aether.minions.api.job;

import com.aether.minions.api.appearance.ItemTemplateSpec;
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
    ItemTemplateSpec placeItemTemplate,
    int maxLevel
) {
}
