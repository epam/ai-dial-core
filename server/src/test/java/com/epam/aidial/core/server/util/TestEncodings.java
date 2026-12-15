package com.epam.aidial.core.server.util;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.compression.SnappyFrameEncoder;
import io.vertx.core.buffer.Buffer;
import lombok.SneakyThrows;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

/**
 * A body compressed as an origin sends it: one compressed chunk per chunk of the plain body, as an upstream's flushes
 * give them, then the chunk that ends the compressed stream.
 */
public final class TestEncodings {

    /**
     * The encodings an HTTP origin's answer is decoded from by Core's Vert.x client ({@code HttpContentDecompressor}):
     * each a name {@link #encode} takes. {@code deflate-raw} is raw deflate sent as {@code deflate}, as some servers do.
     */
    public static final List<String> DECODED = List.of("gzip", "x-gzip", "GZIP", "deflate", "x-deflate", "Deflate", "deflate-raw", "snappy");

    private TestEncodings() {
    }

    /**
     * The body in {@code encoding}, with the {@code Content-Encoding} value it goes with. {@code gzip}, {@code x-gzip}
     * (any case) compress in gzip, {@code deflate}, {@code x-deflate} in zlib, {@code deflate-raw} in raw deflate as
     * {@code deflate}, {@code snappy} in the snappy frame format. {@code gzip-truncated} cuts a gzip stream before its
     * end, {@code gzip-invalid} is bytes that are no gzip and {@code gzip-concatenated} is two gzip members of the
     * body, all as {@code gzip}; {@code gzip-concatenated-joined} is two gzip members in one chunk, as {@code gzip};
     * {@code deflate-truncated} cuts a zlib stream before its end, and {@code deflate-trailing} has bytes after its end in
     * its last chunk, as {@code deflate}. {@code gzip-cut-in-header}, {@code gzip-cut-in-data} and
     * {@code gzip-cut-in-trailer} cut a gzip stream within that part of it, as {@code gzip}; {@code deflate-raw-truncated}
     * cuts a raw deflate stream before its end, as {@code deflate}; {@code snappy-truncated} cuts a snappy body within
     * its last frame, as {@code snappy}; {@code snappy-invalid} is bytes that are no snappy stream, as {@code snappy}.
     * Any other value leaves the body as it is, under that value.
     */
    public static Encoded encode(String encoding, List<Buffer> plain) {
        return switch (encoding.toLowerCase(Locale.ROOT)) {
            case "gzip", "x-gzip" -> new Encoded(encoding, compressed(plain, out -> new GZIPOutputStream(out, true)));
            case "deflate", "x-deflate" -> new Encoded(encoding, deflated(plain, false));
            case "deflate-raw" -> new Encoded("deflate", deflated(plain, true));
            case "snappy" -> new Encoded(encoding, snappy(plain));
            case "gzip-truncated" -> {
                List<Buffer> whole = compressed(plain, out -> new GZIPOutputStream(out, true));
                yield new Encoded("gzip", whole.subList(0, whole.size() - 1));
            }
            case "gzip-invalid" -> new Encoded("gzip", List.of(Buffer.buffer("this is not a gzip stream")));
            case "gzip-concatenated" -> {
                List<Buffer> members = new ArrayList<>(compressed(plain, out -> new GZIPOutputStream(out, true)));
                members.addAll(compressed(plain, out -> new GZIPOutputStream(out, true)));
                yield new Encoded("gzip", members);
            }
            case "gzip-concatenated-joined" -> {
                Buffer joined = Buffer.buffer();
                compressed(plain, out -> new GZIPOutputStream(out, true)).forEach(joined::appendBuffer);
                compressed(plain, out -> new GZIPOutputStream(out, true)).forEach(joined::appendBuffer);
                yield new Encoded("gzip", List.of(joined));
            }
            case "deflate-trailing" -> {
                List<Buffer> chunks = new ArrayList<>(deflated(plain, false));
                chunks.set(chunks.size() - 1, chunks.getLast().copy().appendString("trailing"));
                yield new Encoded("deflate", chunks);
            }
            case "deflate-truncated" -> {
                List<Buffer> whole = deflated(plain, false);
                yield new Encoded("deflate", whole.subList(0, whole.size() - 1));
            }
            case "gzip-cut-in-header" -> new Encoded("gzip", List.of(compressed(plain, out -> new GZIPOutputStream(out, true)).getFirst().getBuffer(0, 5)));
            case "gzip-cut-in-data" -> new Encoded("gzip", withoutLastBytes(compressed(plain, out -> new GZIPOutputStream(out, true)).subList(0, 1), 1));
            case "gzip-cut-in-trailer" -> new Encoded("gzip", withoutLastBytes(compressed(plain, out -> new GZIPOutputStream(out, true)), 2));
            case "deflate-raw-truncated" -> {
                List<Buffer> whole = deflated(plain, true);
                yield new Encoded("deflate", whole.subList(0, whole.size() - 1));
            }
            case "snappy-truncated" -> new Encoded("snappy", withoutLastBytes(snappy(plain), 1));
            case "snappy-invalid" -> new Encoded("snappy", List.of(Buffer.buffer("this is not a snappy stream")));
            default -> new Encoded(encoding, plain);
        };
    }

    /**
     * @param header the {@code Content-Encoding} value
     */
    public record Encoded(String header, List<Buffer> chunks) {

        public int length() {
            return chunks.stream().mapToInt(Buffer::length).sum();
        }
    }

    private interface Compressor {
        OutputStream open(OutputStream out) throws Exception;
    }

    @SneakyThrows
    private static List<Buffer> compressed(List<Buffer> plain, Compressor compressor) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Buffer> chunks = new ArrayList<>();
        try (OutputStream stream = compressor.open(out)) {
            for (Buffer chunk : plain) {
                stream.write(chunk.getBytes());
                stream.flush();
                chunks.add(Buffer.buffer(out.toByteArray()));
                out.reset();
            }
        }
        chunks.add(Buffer.buffer(out.toByteArray()));
        return chunks;
    }

    /**
     * @param raw raw deflate, not zlib
     */
    private static List<Buffer> deflated(List<Buffer> plain, boolean raw) {
        // ended here: a stream does not end a deflater it was given
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, raw);
        try {
            return compressed(plain, out -> new DeflaterOutputStream(out, deflater, true));
        } finally {
            deflater.end();
        }
    }

    private static List<Buffer> withoutLastBytes(List<Buffer> chunks, int count) {
        List<Buffer> cut = new ArrayList<>(chunks);
        Buffer last = cut.getLast();
        cut.set(cut.size() - 1, last.getBuffer(0, last.length() - count));
        return cut;
    }

    private static List<Buffer> snappy(List<Buffer> plain) {
        EmbeddedChannel channel = new EmbeddedChannel(new SnappyFrameEncoder());
        List<Buffer> chunks = new ArrayList<>();
        for (Buffer chunk : plain) {
            channel.writeOutbound(Unpooled.wrappedBuffer(chunk.getBytes()));
            Buffer encoded = Buffer.buffer();
            for (ByteBuf out = channel.readOutbound(); out != null; out = channel.readOutbound()) {
                byte[] bytes = new byte[out.readableBytes()];
                out.readBytes(bytes);
                out.release();
                encoded.appendBytes(bytes);
            }
            chunks.add(encoded);
        }
        channel.finishAndReleaseAll();
        return chunks;
    }
}
