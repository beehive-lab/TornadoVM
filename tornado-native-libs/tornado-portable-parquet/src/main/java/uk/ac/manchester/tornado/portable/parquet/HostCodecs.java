/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */
package uk.ac.manchester.tornado.portable.parquet;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import org.apache.parquet.bytes.BytesInput;
import org.apache.parquet.compression.CompressionCodecFactory;
import org.apache.parquet.hadoop.metadata.CompressionCodecName;

import io.airlift.compress.Compressor;
import io.airlift.compress.Decompressor;
import io.airlift.compress.snappy.SnappyCompressor;
import io.airlift.compress.snappy.SnappyDecompressor;
import io.airlift.compress.zstd.ZstdCompressor;
import io.airlift.compress.zstd.ZstdDecompressor;

/**
 * Page codecs for parquet-java without Hadoop. parquet-java's own {@code CodecFactory} builds every
 * codec through Hadoop's compression interfaces, so the reader and the writer are handed this
 * factory instead: Zstandard and Snappy through aircompressor (pure Java, shaded and relocated), GZIP through
 * {@code java.util.zip}, and uncompressed pages. Other codecs (LZO, Brotli, LZ4) are refused.
 */
final class HostCodecs implements CompressionCodecFactory {

    static final HostCodecs INSTANCE = new HostCodecs();

    /** aircompressor: pure Java, so it is shaded and relocated with parquet-java (no JNI libraries). */
    private static byte[] airCompress(Compressor compressor, byte[] in) {
        byte[] out = new byte[compressor.maxCompressedLength(in.length)];
        int n = compressor.compress(in, 0, in.length, out, 0, out.length);
        return java.util.Arrays.copyOf(out, n);
    }

    private static byte[] airDecompress(Decompressor decompressor, byte[] in, int uncompressedSize) throws IOException {
        byte[] out = new byte[uncompressedSize];
        int n = decompressor.decompress(in, 0, in.length, out, 0, out.length);
        if (n != uncompressedSize) {
            throw new IOException("a page decompressed to " + n + " bytes, its header says " + uncompressedSize);
        }
        return out;
    }

    private HostCodecs() {
    }

    @Override
    public BytesInputCompressor getCompressor(CompressionCodecName codec) {
        return new BytesInputCompressor() {
            @Override
            public BytesInput compress(BytesInput input) throws IOException {
                byte[] bytes = input.toByteArray();
                return switch (codec) {
                    case UNCOMPRESSED -> BytesInput.from(bytes);
                    case SNAPPY -> BytesInput.from(airCompress(new SnappyCompressor(), bytes));
                    case ZSTD -> BytesInput.from(airCompress(new ZstdCompressor(), bytes));
                    case GZIP -> {
                        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, bytes.length / 2));
                        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
                            gzip.write(bytes);
                        }
                        yield BytesInput.from(out.toByteArray());
                    }
                    default -> throw new IOException("tier C writes no " + codec + " pages");
                };
            }

            @Override
            public CompressionCodecName getCodecName() {
                return codec;
            }

            @Override
            public void release() {
            }
        };
    }

    @Override
    public BytesInputDecompressor getDecompressor(CompressionCodecName codec) {
        return new BytesInputDecompressor() {
            @Override
            public BytesInput decompress(BytesInput input, int uncompressedSize) throws IOException {
                byte[] bytes = input.toByteArray();
                return switch (codec) {
                    case UNCOMPRESSED -> BytesInput.from(bytes);
                    case SNAPPY -> BytesInput.from(airDecompress(new SnappyDecompressor(), bytes, uncompressedSize));
                    case ZSTD -> BytesInput.from(airDecompress(new ZstdDecompressor(), bytes, uncompressedSize));
                    case GZIP -> {
                        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
                            yield BytesInput.from(gzip.readNBytes(uncompressedSize));
                        }
                    }
                    default -> throw new IOException("tier C reads no " + codec + " pages");
                };
            }

            @Override
            public void decompress(ByteBuffer input, int compressedSize, ByteBuffer output, int uncompressedSize) throws IOException {
                byte[] bytes = new byte[compressedSize];
                input.get(bytes);
                output.put(decompress(BytesInput.from(bytes), uncompressedSize).toByteBuffer());
            }

            @Override
            public void release() {
            }
        };
    }

    @Override
    public void release() {
    }
}
