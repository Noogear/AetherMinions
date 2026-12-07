package com.aether.minions.api.job;

import com.aether.item.GuiItemSpec;
import com.aether.minions.api.model.EntityModelType;

import java.util.List;

/**
 * Read-only public metadata describing a registered minion job definition.
 */
public record JobDefinition(
    String id,
    String translatedName,
    String customNameTemplate,
    List<String> description,
    EntityModelType defaultModelType,
    double shopPrice,
    boolean showOnShop,
    double feedMoneyPrice,
    GuiItemSpec placeItemTemplate,
    int maxLevel
) {
    public JobDefinition {
        description = description == null ? List.of() : List.copyOf(description);
    }
}
