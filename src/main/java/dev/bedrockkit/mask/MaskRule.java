package dev.bedrockkit.mask;

import java.util.function.Function;
import java.util.regex.Pattern;

/** 一条脱敏规则：命中 pattern 后由 masker 决定替换文本。 */
public final class MaskRule {
    private final String name;
    private final Pattern pattern;
    private final Function<String, String> masker;

    public MaskRule(String name, Pattern pattern, Function<String, String> masker) {
        if (name == null || name.isBlank() || pattern == null || masker == null) {
            throw new IllegalArgumentException("name / pattern / masker 均不可为空");
        }
        this.name = name;
        this.pattern = pattern;
        this.masker = masker;
    }

    public String name() {
        return name;
    }

    public Pattern pattern() {
        return pattern;
    }

    public String apply(String matched) {
        return masker.apply(matched);
    }
}
