package com.aether.minions.api.appearance;

import com.aether.minions.api.model.EntityModelType;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Configurable cosmetic skin preset supporting both {@code ARMOR_STAND} equipment sets
 * and full {@code PLAYER} virtual entity profiles.
 */
public record MinionSkinSpec(
    String id,
    String displayName,
    EntityModelType modelType,
    @Nullable SkinSource playerSkin,
    @Nullable ItemTemplateSpec helmet,
    @Nullable ItemTemplateSpec chestplate,
    @Nullable ItemTemplateSpec leggings,
    @Nullable ItemTemplateSpec boots,
    @Nullable String permission
) {

    public MinionSkinSpec {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(modelType, "modelType");
    }
}
