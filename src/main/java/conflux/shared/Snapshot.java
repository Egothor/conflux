/*
 * Copyright (C) 2025, Leo Galambos
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice,
 *    this list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * 3. All advertising materials mentioning features or use of this software must
 *    display the following acknowledgement:
 *    This product includes software developed by the Egothor project.
 *
 * 4. Neither the name of the copyright holder nor the names of its contributors
 *    may be used to endorse or promote products derived from this software
 *    without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package conflux.shared;

import java.util.Objects;
import java.util.Optional;

/**
 * Captures a key's revision and optional value at one instant.
 *
 * <p>A snapshot remains usable after replacement, removal or context closure.
 * The record stores the application value by reference. Its owner must keep
 * that value and its contents immutable for safe sharing. Record equality uses
 * ordinary {@link Optional} equality, including reference equality for arrays.
 * Publication uses deep equality instead.
 *
 * @param <T> the value type
 * @param revision the non-negative revision local to the key
 * @param value the non-null container, empty when the key has no value
 */
public record Snapshot<T>(long revision, Optional<T> value) {

    /**
     * Creates a snapshot without copying its value.
     *
     * <p>This constructor validates the revision and container only.
     * It does not publish to a context or reserve a name. The owner
     * remains responsible for keeping a present value immutable.
     *
     * @param revision the non-negative revision
     * @param value the non-null optional value
     * @throws IllegalArgumentException if the revision is negative
     * @throws NullPointerException if the optional is null
     */
    public Snapshot {
        if (revision < 0) {
            throw new IllegalArgumentException("Negative revision");
        }
        Objects.requireNonNull(value, "value");
    }
}

