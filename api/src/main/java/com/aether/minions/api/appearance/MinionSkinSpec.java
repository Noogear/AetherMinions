package com.aether.minions.api.appearance;

import com.aether.hook.skin.SkinSource;
import com.aether.item.GuiItemSpec;
import com.aether.minions.api.model.EntityModelType;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Configurable cosmetic skin preset supporting {@code ARMOR_STAND}, {@code PLAYER},
 * and {@code ITEM_DISPLAY} virtual entity models.
 */
public record MinionSkinSpec(
    String id,
    String displayName,
    List<String> description,
    EntityModelType modelType,
    @Nullable Double scale,
    @Nullable Boolean visible,
    @Nullable SkinSource playerSkin,
    @Nullable GuiItemSpec displayItem,
    @Nullable GuiItemSpec helmet,
    @Nullable GuiItemSpec chestplate,
    @Nullable GuiItemSpec leggings,
    @Nullable GuiItemSpec boots,
    @Nullable GuiItemSpec offHand,
    @Nullable String poseId,
    @Nullable String animationId,
    boolean inheritLevelScale,
    @Nullable String permission
) {

    public MinionSkinSpec {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(modelType, "modelType");
        description = description == null ? List.of() : List.copyOf(description);
    }
}
