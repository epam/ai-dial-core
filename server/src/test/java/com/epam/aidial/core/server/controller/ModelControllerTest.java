package com.epam.aidial.core.server.controller;

import com.epam.aidial.core.config.Model;
import com.epam.aidial.core.config.ModelType;
import com.epam.aidial.core.server.data.CapabilitiesData;
import com.epam.aidial.core.server.data.ModelData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModelControllerTest {

    @Test
    void createModel_mapsEmbeddingDimensions() {
        Model model = new Model();
        model.setName("embedding-ada");
        model.setType(ModelType.EMBEDDING);
        model.setEmbeddingDimensions(1536);

        ModelData data = ModelController.createModel(model);

        assertEquals(1536, data.getEmbeddingDimensions());
    }

    @Test
    void createModel_omitsEmbeddingDimensionsWhenUnset() {
        Model model = new Model();
        model.setName("chat-gpt-35-turbo");
        model.setType(ModelType.CHAT);

        ModelData data = ModelController.createModel(model);

        assertNull(data.getEmbeddingDimensions());
    }

    @Test
    void createModel_moderationIsAChatModelWithTheModerationFlag() {
        CapabilitiesData capabilities = createCapabilities(ModelType.MODERATION);

        assertTrue(capabilities.isChatCompletion());
        assertTrue(capabilities.isModeration());
        assertFalse(capabilities.isTranscription());
        assertFalse(capabilities.isEmbeddings());
        assertFalse(capabilities.isCompletion());
    }

    @Test
    void createModel_transcriptionIsAChatModelWithTheTranscriptionFlag() {
        CapabilitiesData capabilities = createCapabilities(ModelType.TRANSCRIPTION);

        assertTrue(capabilities.isChatCompletion());
        assertTrue(capabilities.isTranscription());
        assertFalse(capabilities.isModeration());
    }

    @Test
    void createModel_chatHasNeitherNewFlag() {
        CapabilitiesData capabilities = createCapabilities(ModelType.CHAT);

        assertTrue(capabilities.isChatCompletion());
        assertFalse(capabilities.isModeration());
        assertFalse(capabilities.isTranscription());
    }

    @Test
    void createModel_embeddingHasNeitherNewFlag() {
        CapabilitiesData capabilities = createCapabilities(ModelType.EMBEDDING);

        assertTrue(capabilities.isEmbeddings());
        assertFalse(capabilities.isChatCompletion());
        assertFalse(capabilities.isModeration());
        assertFalse(capabilities.isTranscription());
    }

    private static CapabilitiesData createCapabilities(ModelType type) {
        Model model = new Model();
        model.setName("m");
        model.setType(type);
        return ModelController.createModel(model).getCapabilities();
    }
}
