package com.epam.aidial.core.config;

import jakarta.annotation.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

/**
 * An API a deployment serves under the {@code interfaces} key {@link #getValue()}: a built-in {@link InterfaceType}, which
 * has controllers of its own, or an {@link InterfaceDefinition}, which Core serves from the declaration alone.
 */
public sealed interface KnownInterface permits InterfaceType, InterfaceDefinition {

    /** Every API this Core serves, see {@link #values()}. */
    List<KnownInterface> VALUES = Stream.<KnownInterface>concat(Arrays.stream(InterfaceType.values()), Arrays.stream(InterfaceDefinition.values()))
            .toList();

    /** The key of the API in {@link Deployment#getInterfaces()} and {@link Upstream#getInterfaces()}. */
    String getValue();

    /** The request nodes upstream cache keys are built from, in order, as {@code prefix.body.<field>} paths. */
    List<String> getFieldsHashingOrder();

    /** Every API this Core serves: the built-in types, then the definitions. */
    static List<KnownInterface> values() {
        return VALUES;
    }

    /**
     * The API with this value, or null for one this Core does not know: a config may name an interface that only a
     * newer Core, or another component, understands.
     */
    @Nullable
    static KnownInterface find(String value) {
        for (KnownInterface api : values()) {
            if (api.getValue().equals(value)) {
                return api;
            }
        }
        return null;
    }
}
