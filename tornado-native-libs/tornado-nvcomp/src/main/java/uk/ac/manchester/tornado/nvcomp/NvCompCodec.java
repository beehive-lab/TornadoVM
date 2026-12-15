/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * School of Engineering, The University of Manchester. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 */
package uk.ac.manchester.tornado.nvcomp;

/**
 * The codecs {@link NvComp#decompress} takes.
 */
public enum NvCompCodec {
    /** Zstandard frames, as Parquet's ZSTD codec writes them. */
    ZSTD,
    /** Raw Snappy blocks (not the framing format), as Parquet's SNAPPY codec writes them. */
    SNAPPY
}
