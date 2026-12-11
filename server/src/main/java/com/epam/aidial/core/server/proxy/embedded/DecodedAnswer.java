package com.epam.aidial.core.server.proxy.embedded;

import com.epam.aidial.core.plugin.Response;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.compression.DecompressionException;
import io.netty.handler.codec.compression.JdkZlibDecoder;
import io.netty.handler.codec.compression.SnappyFrameDecoder;
import io.netty.handler.codec.compression.ZlibWrapper;
import io.vertx.core.Context;
import io.vertx.core.MultiMap;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.streams.ReadStream;

import java.util.List;
import java.util.Locale;
import javax.annotation.Nullable;

/**
 * A plugin's answer with a {@code Content-Encoding} Core decodes, as the Vert.x HTTP client decodes an HTTP origin's
 * ({@code HttpContentDecompressor}): {@code gzip} and {@code x-gzip}; {@code deflate} and {@code x-deflate}, zlib or
 * raw; {@code snappy}; except that a body of several gzip members fails ({@link DecodingStream}). Its body is
 * decoded, and its headers lose {@code Content-Encoding} and {@code Content-Length}, which describe the encoded body.
 */
final class DecodedAnswer implements Response {

    private final Response answer;
    private final MultiMap headers;
    private final DecodingStream body;

    private DecodedAnswer(Response answer, MultiMap headers, DecodingStream body) {
        this.answer = answer;
        this.headers = headers;
        this.body = body;
    }

    /**
     * The answer decoded, or null when it has no encoding Core decodes: none, one Core does not decode (such as
     * {@code br}), or more than one.
     *
     * @param body    the answer's body to decode, emitting on {@code context}
     * @param context where the decoded body emits
     */
    @Nullable
    static DecodedAnswer of(Response answer, ReadStream<Buffer> body, Context context) {
        List<String> encodings = answer.headers().getAll(HttpHeaders.CONTENT_ENCODING);
        if (encodings.size() != 1) {
            return null;
        }
        String encoding = encodings.getFirst().trim().toLowerCase(Locale.ROOT);
        DecodingStream decoded = decoding(encoding, body, context);
        if (decoded == null) {
            return null;
        }
        MultiMap headers = MultiMap.caseInsensitiveMultiMap().addAll(answer.headers())
                .remove(HttpHeaders.CONTENT_ENCODING)
                .remove(HttpHeaders.CONTENT_LENGTH);
        return new DecodedAnswer(answer, headers, decoded);
    }

    /**
     * The body decoded from {@code encoding}, in lower case, or null when Core does not decode it.
     */
    @Nullable
    private static DecodingStream decoding(String encoding, ReadStream<Buffer> body, Context context) {
        return switch (encoding) {
            case "gzip", "x-gzip" -> zlib(body, ZlibWrapper.GZIP, context);
            // 'deflate' means zlib, but some servers send raw deflate: the HTTP client accepts both
            case "deflate", "x-deflate" -> zlib(body, ZlibWrapper.ZLIB_OR_NONE, context);
            case "snappy" -> new DecodingStream(body, new EmbeddedChannel(new SnappyFrameDecoder()), null, context);
            default -> null;
        };
    }

    /**
     * Decodes one compressed stream, so that its end tells a whole body from a cut one; the HTTP client's decoder goes
     * on to concatenated gzip members, which cannot tell.
     */
    private static DecodingStream zlib(ReadStream<Buffer> body, ZlibWrapper wrapper, Context context) {
        SingleStreamZlibDecoder zlib = new SingleStreamZlibDecoder(wrapper);
        return new DecodingStream(body, new EmbeddedChannel(zlib), zlib, context);
    }

    @Override
    public int statusCode() {
        return answer.statusCode();
    }

    @Override
    public MultiMap headers() {
        return headers;
    }

    @Override
    public ReadStream<Buffer> body() {
        return body;
    }

    @Override
    public void cancel() {
        body.close();
        answer.cancel();
    }

    /**
     * A zlib decoder of one compressed stream that fails on any byte after the stream's end, in the same chunk or a later
     * one: {@link JdkZlibDecoder} drops them.
     */
    private static final class SingleStreamZlibDecoder extends JdkZlibDecoder {

        SingleStreamZlibDecoder(ZlibWrapper wrapper) {
            super(wrapper, 0);
        }

        @Override
        protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {
            failOnTrailingData(in);
            super.decode(ctx, in, out);
            failOnTrailingData(in);
        }

        private void failOnTrailingData(ByteBuf in) {
            if (isClosed() && in.isReadable()) {
                throw new DecompressionException("The compressed stream is followed by more data");
            }
        }
    }
}
