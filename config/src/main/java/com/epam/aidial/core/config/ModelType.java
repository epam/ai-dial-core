package com.epam.aidial.core.config;

public enum ModelType {
    CHAT, COMPLETION, EMBEDDING, MODERATION, TRANSCRIPTION;

    /**
     * Whether Core serves a model of this type as a chat model: moderation and transcription models are called
     * through chat completions. {@code null} (no type configured) is not.
     */
    public static boolean isServedAsChat(ModelType type) {
        return type == CHAT || type == MODERATION || type == TRANSCRIPTION;
    }
}
