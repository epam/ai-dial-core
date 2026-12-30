package com.epam.aidial.core.server.service.config;

import com.epam.aidial.core.server.util.EncryptedFieldAnnotationIntrospector;
import com.epam.aidial.core.server.util.EncryptedFieldBlobModifier;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.type.LogicalType;

import java.util.stream.Collectors;

/**
 * Pure JSON (de)serialization helpers for admin config entities, shared by
 * {@code ConfigResourceController}, {@code ConfigApplyService} and {@code ConfigValidateService}.
 * Deliberately dependency-free (no service/controller state) so both layers can depend on it.
 */
public final class ConfigEntityCodec {

    public static final JsonMapper BLOB_MAPPER = JsonMapper.builder()
            .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
            .annotationIntrospector(new EncryptedFieldAnnotationIntrospector())
            .addModule(new SimpleModule().setSerializerModifier(new EncryptedFieldBlobModifier()))
            .build();

    /**
     * {@link #BLOB_MAPPER} without scalar coercion: a string, number or boolean given for a field of another type, or
     * {@code null} for a primitive, fails instead of being converted.
     */
    public static final JsonMapper STRICT_BLOB_MAPPER = BLOB_MAPPER.rebuild()
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .build();

    private ConfigEntityCodec() {
    }

    public static JsonNode readBlobBody(String body) throws JsonProcessingException {
        JsonNode node = BLOB_MAPPER.readTree(body);
        if (node.isMissingNode() || node.isNull()) {
            throw new JsonParseException(null, "The blob holds no JSON content");
        }
        return node;
    }

    public static <T> T treeToEntity(JsonNode node, Class<T> cls) {
        return convertTree(BLOB_MAPPER, node, cls);
    }

    /**
     * As {@link #treeToEntity(JsonNode, Class)}, with {@link #STRICT_BLOB_MAPPER}.
     */
    public static <T> T treeToStrictEntity(JsonNode node, Class<T> cls) {
        return convertTree(STRICT_BLOB_MAPPER, node, cls);
    }

    private static <T> T convertTree(JsonMapper mapper, JsonNode node, Class<T> cls) {
        try {
            return mapper.treeToValue(node, cls);
        } catch (JsonProcessingException e) {
            String path = pathOf(e);
            String suffix = path.isEmpty() ? "" : " at \"" + path + "\"";
            throw new IllegalArgumentException("Failed to parse " + cls.getSimpleName() + suffix + ": " + reasonOf(e), e);
        }
    }

    public static String serializeForBlob(Object entity) {
        try {
            return BLOB_MAPPER.writeValueAsString(entity);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize entity of type " + entity.getClass().getSimpleName());
        }
    }

    private static String pathOf(JsonProcessingException e) {
        if (e instanceof JsonMappingException jme && !jme.getPath().isEmpty()) {
            return jme.getPath().stream()
                    .map(JsonMappingException.Reference::getFieldName)
                    .collect(Collectors.joining("."));
        }
        return "";
    }

    private static String reasonOf(JsonProcessingException e) {
        // the field is already named by the "at ..." prefix (built from the same getPath()), so this
        // only needs to say what went wrong, not repeat which field
        if (e instanceof UnrecognizedPropertyException) {
            return "unrecognized field";
        }
        return (e instanceof JsonMappingException jme) ? jme.getOriginalMessage() : e.getMessage();
    }
}
