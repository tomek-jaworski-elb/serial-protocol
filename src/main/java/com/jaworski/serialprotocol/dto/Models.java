package com.jaworski.serialprotocol.dto;

import lombok.Getter;
import org.springframework.lang.Nullable;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

@Getter
public enum Models {

    WARTA(1, "Warta", "orange", 24),
    BLUE_LADY(2, "Blue Lady", "blue", 24),
    CHERRY_LADY(4, "Cherry Lady", "purple", 24),
    DORCHERTER_LADY(3, "Dorchester Lady", "green", 24),
    LADY_MARIE(6, "Lady Marie", "darkblue", 24),
    KOLOBRZEG(5, "Kołobrzeg", "lightgray", 16);

    private final int id;
    private final String name;
    private final String color;
    /** The model is this many times shorter than the full-size ship; not the drawing factor {@code scale} of ship-hulls.yml. */
    private final int modelScale;

    Models(int id, String name, String color, int modelScale) {
        this.id = id;
        this.name = name;
        this.color = color;
        this.modelScale = modelScale;
    }

    private static final Map<Integer, Models> MODEL_MAP = Arrays.stream(Models.values())
            .collect(Collectors.toUnmodifiableMap(Models::getId, models -> models));

    @Nullable
    public static Models fromId(int id) {
        return MODEL_MAP.get(id);
    }
}
