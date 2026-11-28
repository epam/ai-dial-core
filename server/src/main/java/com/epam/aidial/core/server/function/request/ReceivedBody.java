package com.epam.aidial.core.server.function.request;

import com.epam.aidial.core.server.util.ProxyUtil;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.annotations.VisibleForTesting;
import io.netty.buffer.ByteBufInputStream;
import io.netty.buffer.ByteBufUtil;
import io.vertx.core.buffer.Buffer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import javax.annotation.Nullable;

/**
 * A JSON object body: the parsed tree and, while the tree holds nothing the received bytes lack but a new top-level
 * {@code model} string, those bytes, so that the body goes on as the client's bytes with the model spliced in instead
 * of the tree serialized. Immutable; built only by {@link #parse} and {@link #of}, which keep the bytes and the model
 * range consistent with the tree. The tree itself is mutable and shared: whoever changes it other than through
 * {@link #withModel} goes on with {@link #withoutBytes}.
 */
public final class ReceivedBody {

    private static final String MODEL_NODE = "model";
    // a repeated key below the top level fails the read as a MismatchedInputException
    private static final ObjectReader STRICT_READER = ProxyUtil.MAPPER.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    private final ObjectNode tree;
    // null when the tree is serialized: it was not parsed from bytes the upstream reads as Core does, or changed since
    @Nullable
    private final Buffer bytes;
    // the top-level model string in bytes, quotes included; -1 when there is none
    private final int modelStart;
    private final int modelEnd;
    // spliced over the model string of bytes; null leaves the bytes as received
    @Nullable
    private final String model;

    private ReceivedBody(ObjectNode tree, @Nullable Buffer bytes, int modelStart, int modelEnd, @Nullable String model) {
        this.tree = tree;
        this.bytes = bytes;
        this.modelStart = modelStart;
        this.modelEnd = modelEnd;
        this.model = model;
    }

    /**
     * A body that is its tree serialized: the tree was not parsed from bytes the upstream may read as they are.
     */
    public static ReceivedBody of(ObjectNode tree) {
        return new ReceivedBody(tree, null, -1, -1, null);
    }

    /**
     * Parses the body. The received bytes are kept only when they are valid UTF-8 holding one object, with nothing but
     * whitespace around it and no repeated key at any level, so that the upstream cannot read another value than DIAL
     * does. Otherwise the tree is parsed as before (a repeated key: the last value wins) and will be serialized.
     *
     * @throws IllegalArgumentException if the body is not a JSON object
     */
    public static ReceivedBody parse(Buffer body) throws IOException {
        try {
            return parseStrict(body);
        } catch (MismatchedInputException e) {
            // a repeated key below the top level: the only failure the lenient parse below gets past
            return of(ProxyUtil.parseObject(body));
        }
    }

    private static ReceivedBody parseStrict(Buffer body) throws IOException {
        ObjectNode tree = ProxyUtil.MAPPER.createObjectNode();
        boolean repeatedKey = false;
        int modelStart = -1;
        int modelEnd = -1;
        long rootStart;
        long rootEnd;
        try (JsonParser parser = ProxyUtil.MAPPER.createParser((InputStream) new ByteBufInputStream(body.getByteBuf()))) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IllegalArgumentException("Invalid json object");
            }
            // a byte offset is -1 for a body that is not UTF-8
            rootStart = parser.currentTokenLocation().getByteOffset();
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String name = parser.currentName();
                boolean stringModel = parser.nextToken() == JsonToken.VALUE_STRING && name.equals(MODEL_NODE);
                long start = parser.currentTokenLocation().getByteOffset();
                JsonNode value = STRICT_READER.readTree(parser);
                repeatedKey |= tree.replace(name, value) != null;
                if (stringModel) {
                    modelStart = (int) start;
                    modelEnd = (int) parser.currentLocation().getByteOffset();
                }
            }
            rootEnd = parser.currentLocation().getByteOffset();
        }
        boolean forwardable = !repeatedKey && rootStart >= 0 && isWhitespace(body, 0, rootStart) && isWhitespace(body, rootEnd, body.length())
                // the parser decodes some invalid UTF-8 leniently (e.g. an overlong or surrogate sequence), which the upstream may decode otherwise
                && ByteBufUtil.isText(body.getByteBuf(), StandardCharsets.UTF_8);
        return forwardable ? new ReceivedBody(tree, body, modelStart, modelEnd, null) : of(tree);
    }

    private static boolean isWhitespace(Buffer body, long from, long to) {
        for (int i = (int) from; i < to; i++) {
            byte b = body.getByte(i);
            if (b != ' ' && b != '\t' && b != '\n' && b != '\r') {
                return false;
            }
        }
        return true;
    }

    /**
     * The tree; changed only as the class comment says.
     */
    public ObjectNode tree() {
        return tree;
    }

    /**
     * A copy for a router's fallback candidate to start from: the same bytes and model, the tree's objects and arrays
     * copied, so the candidate's changes leave this body as it is.
     */
    public ReceivedBody copy() {
        return new ReceivedBody(tree.deepCopy(), bytes, modelStart, modelEnd, model);
    }

    /**
     * Whether {@link #serialize} gives the received bytes, the model replaced or not, rather than the tree serialized.
     */
    @VisibleForTesting
    boolean hasBytes() {
        return bytes != null;
    }

    /**
     * This body once the caller set the tree's {@code model} to {@code model}: the bytes with their model string
     * replaced, or the tree serialized when the bytes have no top-level model string.
     */
    ReceivedBody withModel(String model) {
        // a null model means no splice to the bytes, so the tree's model:null is sent serialized
        return model != null && bytes != null && modelStart >= 0 ? new ReceivedBody(tree, bytes, modelStart, modelEnd, model) : withoutBytes();
    }

    /**
     * This body once the caller changed the tree in a way the bytes lack: the tree serialized.
     */
    ReceivedBody withoutBytes() {
        return bytes == null ? this : of(tree);
    }

    /**
     * The body to send: the received bytes themselves, the received bytes with the model replaced, or the tree serialized.
     */
    Buffer serialize() throws JsonProcessingException {
        if (bytes == null) {
            return Buffer.buffer(ProxyUtil.MAPPER.writeValueAsBytes(tree));
        }
        if (model == null) {
            return bytes;
        }
        byte[] value = ProxyUtil.MAPPER.writeValueAsBytes(model);
        return Buffer.buffer(bytes.length() - (modelEnd - modelStart) + value.length)
                .appendBuffer(bytes, 0, modelStart)
                .appendBytes(value)
                .appendBuffer(bytes, modelEnd, bytes.length() - modelEnd);
    }

    @Override
    public String toString() {
        // never the bytes or the tree: they hold the prompt
        return "ReceivedBody[bytes=" + (bytes == null ? "none" : bytes.length()) + "]";
    }
}
