package com.aether.minions.config;

import com.aether.config.view.ConfigSection;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Configurable full-body pose preset supporting {@code ARMOR_STAND} joint rotations
 * and {@code PLAYER} crouch posture.
 */
public record MinionPoseSpec(
    boolean small,
    boolean arms,
    boolean basePlate,
    boolean crouching,
    Vec3 head,
    Vec3 body,
    Vec3 leftArm,
    Vec3 rightArm,
    Vec3 leftLeg,
    Vec3 rightLeg
) {

    public record Vec3(float x, float y, float z) {
        public static final Vec3 ZERO = new Vec3(0.0f, 0.0f, 0.0f);

        public static Vec3 parse(@Nullable Object raw, Vec3 fallback) {
            if (raw instanceof List<?> list && list.size() >= 3) {
                return new Vec3(
                    asFloat(list.get(0), fallback.x()),
                    asFloat(list.get(1), fallback.y()),
                    asFloat(list.get(2), fallback.z())
                );
            }
            if (raw instanceof String s && !s.isBlank()) {
                String[] parts = s.trim().split("[,\\s]+");
                if (parts.length >= 3) {
                    return new Vec3(
                        parseFloat(parts[0], fallback.x()),
                        parseFloat(parts[1], fallback.y()),
                        parseFloat(parts[2], fallback.z())
                    );
                }
            }
            return fallback;
        }

        private static float asFloat(@Nullable Object v, float fallback) {
            if (v instanceof Number n) {
                return n.floatValue();
            }
            return v != null ? parseFloat(v.toString(), fallback) : fallback;
        }

        private static float parseFloat(String raw, float fallback) {
            try {
                return Float.parseFloat(raw.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
    }

    public static final MinionPoseSpec DEFAULT_MINI = new MinionPoseSpec(
        true,
        true,
        false,
        false,
        Vec3.ZERO,
        Vec3.ZERO,
        new Vec3(-10.0f, 0.0f, -10.0f),
        new Vec3(-15.0f, 0.0f, 10.0f),
        new Vec3(-1.0f, 0.0f, -1.0f),
        new Vec3(1.0f, 0.0f, 1.0f)
    );

    public static final MinionPoseSpec PAUSED_DROOP = new MinionPoseSpec(
        true,
        true,
        false,
        true,
        new Vec3(24.0f, 0.0f, 0.0f),
        new Vec3(6.0f, 0.0f, 0.0f),
        new Vec3(6.0f, 0.0f, -6.0f),
        new Vec3(6.0f, 0.0f, 6.0f),
        Vec3.ZERO,
        Vec3.ZERO
    );

    public static final MinionPoseSpec HUNGRY_DROOP = new MinionPoseSpec(
        true,
        true,
        false,
        false,
        new Vec3(34.0f, -8.0f, 4.0f),
        new Vec3(12.0f, 0.0f, 0.0f),
        new Vec3(14.0f, 0.0f, -14.0f),
        new Vec3(14.0f, 0.0f, 14.0f),
        new Vec3(5.0f, 0.0f, -3.0f),
        new Vec3(-5.0f, 0.0f, 3.0f)
    );

    public MinionPoseSpec {
        if (head == null) head = Vec3.ZERO;
        if (body == null) body = Vec3.ZERO;
        if (leftArm == null) leftArm = DEFAULT_MINI.leftArm();
        if (rightArm == null) rightArm = DEFAULT_MINI.rightArm();
        if (leftLeg == null) leftLeg = DEFAULT_MINI.leftLeg();
        if (rightLeg == null) rightLeg = DEFAULT_MINI.rightLeg();
    }

    public MinionPoseSpec withSmall(boolean value) {
        return new MinionPoseSpec(value, arms, basePlate, crouching, head, body, leftArm, rightArm, leftLeg, rightLeg);
    }

    public static @Nullable MinionPoseSpec parseOptional(@Nullable ConfigSection sec) {
        if (sec == null || sec.isEmpty()) {
            return null;
        }
        return parseWithDefaults(sec, DEFAULT_MINI);
    }

    public static MinionPoseSpec parseWithDefaults(@Nullable ConfigSection sec, MinionPoseSpec defaults) {
        if (sec == null || sec.isEmpty()) {
            return defaults;
        }
        return new MinionPoseSpec(
            sec.getBoolean("small", defaults.small()),
            sec.getBoolean("arms", defaults.arms()),
            sec.getBoolean("base-plate", defaults.basePlate()),
            sec.getBoolean("crouching", defaults.crouching()),
            parseVec(sec, "head", defaults.head()),
            parseVec(sec, "body", defaults.body()),
            parseVec(sec, "left-arm", defaults.leftArm()),
            parseVec(sec, "right-arm", defaults.rightArm()),
            parseVec(sec, "left-leg", defaults.leftLeg()),
            parseVec(sec, "right-leg", defaults.rightLeg())
        );
    }

    private static Vec3 parseVec(ConfigSection sec, String key, Vec3 fallback) {
        if (!sec.has(key)) {
            return fallback;
        }
        List<String> list = sec.getStringList(key);
        if (list.size() >= 3) {
            return Vec3.parse(list, fallback);
        }
        return Vec3.parse(sec.getString(key, null), fallback);
    }
}
