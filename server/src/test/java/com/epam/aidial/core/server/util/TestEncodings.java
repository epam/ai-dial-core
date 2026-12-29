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
     * end, {@code gzip-invalid} is bytes that are no gzip and {@code gzip-concatenated} splits the body between two gzip
     * members, all as {@code gzip}; {@code gzip-concatenated-joined} joins those members in one chunk. The
     * {@code gzip-concatenated-truncated} variants cut the second member's trailer, while
     * {@code gzip-concatenated-cut-in-header} and {@code gzip-concatenated-cut-in-data} cut it within that part.
     * {@code gzip-concatenated-invalid-trailer} corrupts the second member's checksum.
     * {@code gzip-trailing} appends garbage after a whole gzip member;
     * {@code deflate-truncated} cuts a zlib stream before its end. {@code deflate-trailing} and
     * {@code deflate-raw-trailing} append garbage to the ending chunk of a complete zlib or raw stream;
     * {@code deflate-trailing-separate} and {@code deflate-raw-trailing-separate} append a separate garbage chunk,
     * all as {@code deflate}. {@code gzip-cut-in-header}, {@code gzip-cut-in-data} and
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
            case "gzip-concatenated" -> new Encoded("gzip", concatenatedGzip(plain));
            case "gzip-concatenated-joined" -> new Encoded("gzip", List.of(joined(concatenatedGzip(plain))));
            case "gzip-concatenated-truncated" -> new Encoded("gzip", withoutLastBytes(concatenatedGzip(plain), 1));
            case "gzip-concatenated-truncated-joined" -> new Encoded("gzip", List.of(joined(withoutLastBytes(concatenatedGzip(plain), 1))));
            case "gzip-concatenated-invalid-trailer" -> {
                List<Buffer> members = concatenatedGzip(plain);
                Buffer trailer = members.getLast().copy();
                trailer.setByte(0, (byte) (trailer.getByte(0) ^ 1));
                members.set(members.size() - 1, trailer);
                yield new Encoded("gzip", members);
            }
            case "gzip-concatenated-cut-in-header", "gzip-concatenated-cut-in-data" -> {
                List<Buffer> members = concatenatedGzip(plain);
                int secondStart = plain.size() / 2 + 1;
                List<Buffer> cut = new ArrayList<>(members.subList(0, secondStart));
                Buffer second = members.get(secondStart);
                cut.add(second.getBuffer(0, encoding.endsWith("header") ? 5 : second.length() - 1));
                yield new Encoded("gzip", cut);
            }
            case "gzip-trailing" -> {
                List<Buffer> chunks = new ArrayList<>(compressed(plain, out -> new GZIPOutputStream(out, true)));
                chunks.set(chunks.size() - 1, chunks.getLast().copy().appendString("trailing"));
                yield new Encoded("gzip", chunks);
            }
            case "deflate-trailing" -> deflatedWithTrailingData(plain, false, false);
            case "deflate-raw-trailing" -> deflatedWithTrailingData(plain, true, false);
            case "deflate-trailing-separate" -> deflatedWithTrailingData(plain, false, true);
            case "deflate-raw-trailing-separate" -> deflatedWithTrailingData(plain, true, true);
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

    private static List<Buffer> concatenatedGzip(List<Buffer> plain) {
        int split = plain.size() / 2;
        List<Buffer> members = new ArrayList<>(compressed(plain.subList(0, split), out -> new GZIPOutputStream(out, true)));
        members.addAll(compressed(plain.subList(split, plain.size()), out -> new GZIPOutputStream(out, true)));
        return members;
    }

    private static Buffer joined(List<Buffer> chunks) {
        Buffer joined = Buffer.buffer();
        chunks.forEach(joined::appendBuffer);
        return joined;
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

    // Finish compression before adding garbage, either to the ending chunk or as a later source chunk.
    private static Encoded deflatedWithTrailingData(List<Buffer> plain, boolean raw, boolean separateChunk) {
        List<Buffer> chunks = new ArrayList<>(deflated(plain, raw));
        Buffer trailing = Buffer.buffer("trailing");
        if (separateChunk) {
            chunks.add(trailing);
        } else {
            chunks.set(chunks.size() - 1, chunks.getLast().copy().appendBuffer(trailing));
        }
        return new Encoded("deflate", chunks);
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
