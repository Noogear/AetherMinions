package com.aether.minions.api.appearance;

import com.aether.gui.item.GuiItemSpec;
import com.aether.hook.skin.SkinSource;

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
    @Nullable GuiItemSpec helmet,
    @Nullable GuiItemSpec chestplate,
    @Nullable GuiItemSpec leggings,
    @Nullable GuiItemSpec boots,
    @Nullable String permission
) {

    public MinionSkinSpec {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(modelType, "modelType");
    }
}
