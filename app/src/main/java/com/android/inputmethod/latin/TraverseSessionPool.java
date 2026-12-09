// SPDX-License-Identifier: GPL-3.0-only
package com.android.inputmethod.latin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Hands out native traverse sessions so that no session is ever used by two threads at once.
 * <p>
 * A native DicTraverseSession keeps pointers into the stack of the call that is using it (the suggest
 * options) and its own work buffers. When the keyboard thread and the suggestion thread asked for suggestions
 * with the same session id at the same time (the synchronous recompute at a commit runs on the main thread
 * while the handler thread may still be busy, which happens on a slow CPU), the two calls overwrote each
 * other's state and the native code read a dead stack frame: SIGSEGV in getSuggestions. A caller now takes
 * a free session of its id, or gets a new one when all are in use, and gives it back when it is done.
 * Sessions are created on demand (normally one or two per id) and closed together by {@link #closeAll()}.
 */
final class TraverseSessionPool<T> {
    private final Supplier<T> mFactory;
    private final Consumer<T> mCloser;
    private final HashMap<Integer, ArrayDeque<T>> mFree = new HashMap<>();
    private final ArrayList<T> mAll = new ArrayList<>();

    TraverseSessionPool(final Supplier<T> factory, final Consumer<T> closer) {
        mFactory = factory;
        mCloser = closer;
    }

    /** A session that no other caller is using; give it back with {@link #release}. */
    T acquire(final int sessionId) {
        synchronized (this) {
            final ArrayDeque<T> free = mFree.get(sessionId);
            if (free != null && !free.isEmpty()) return free.pop();
        }
        // created outside the lock: the factory calls into native code
        final T created = mFactory.get();
        synchronized (this) {
            mAll.add(created);
        }
        return created;
    }

    void release(final int sessionId, final T session) {
        synchronized (this) {
            if (!mAll.contains(session)) return; // closed by closeAll while it was in use: not handed out again
            ArrayDeque<T> free = mFree.get(sessionId);
            if (free == null) {
                free = new ArrayDeque<>();
                mFree.put(sessionId, free);
            }
            free.push(session);
        }
    }

    /** Closes every session ever handed out, including the ones in use; later acquires still work (new sessions). */
    void closeAll() {
        final ArrayList<T> toClose;
        synchronized (this) {
            toClose = new ArrayList<>(mAll);
            mAll.clear();
            mFree.clear();
        }
        for (final T session : toClose) mCloser.accept(session);
    }

    synchronized int sessionCount() {
        return mAll.size();
    }
}
