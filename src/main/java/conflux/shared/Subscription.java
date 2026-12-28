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

/**
 * Owns one registration in a {@link SharedContext}.
 *
 * <p>Each registration has its own handle. The context retains the listener
 * until this handle or the context closes. Discarding the handle leaves the
 * registration active.
 *
 * <p>Handles returned by {@link SharedContext#subscribe} are safe to
 * close from multiple threads. Closing one handle affects only its own
 * registration, even when the same listener was registered repeatedly.
 * Closing the context detaches all its handles.
 */
@FunctionalInterface
public interface Subscription extends AutoCloseable {

    /**
     * Detaches this registration. No further invocation can start after this
     * method returns.
     *
     * <p>A listener or error handler may close any subscription in its own
     * context. Self-closure takes effect immediately and the current
     * invocation continues. Outside callbacks, this method waits for any
     * running invocation of this listener even after self-closure. It may wait
     * for the full delivery batch. Closing a subscription never cancels
     * reporting of a failure that has already occurred. Repeated closure has
     * no additional effect.
     *
     * <p>A detached handle with no running invocation can be closed from
     * any callback or comparison. A listener that detaches itself may
     * still report a failure through the context's error handler.
     *
     * @throws IllegalStateException if a callback from another context tries
     *         to close a live subscription or one with a running listener, or
     *         if value comparison tries to close an active subscription
     */
    @Override
    void close();
}

