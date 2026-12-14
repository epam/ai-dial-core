package com.epam.aidial.core.config;

import jakarta.annotation.Nullable;

import java.util.List;

/**
 * An API a deployment serves under the {@code interfaces} key {@link #getValue()}: a built-in {@link InterfaceType}, which
 * has controllers of its own, or an {@link InterfaceDefinition}, which Core serves from the declaration alone.
 */
public sealed interface KnownInterface permits InterfaceType, InterfaceDefinition {

    /** The key of the API in {@link Deployment#getInterfaces()} and {@link Upstream#getInterfaces()}. */
    String getValue();

    /**
     * The path the API's own spec serves it at, with no DIAL ingress keyword in front of it. Appended to
     * {@code Upstream#baseUrl} to address a provider that hosts the API where its spec says it should be.
     */
    String getApiPath();

    /** The request nodes upstream cache keys are built from, in order, as {@code prefix.body.<field>} paths. */
    List<String> getFieldsHashingOrder();

    /** Every API this Core serves: the built-in types, then the definitions. */
    static List<KnownInterface> values() {
        return InterfaceDefinitions.INTERFACES;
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
