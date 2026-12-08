/*
 * Copyright (C) 2013 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin.common;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FilterInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import helium314.keyboard.latin.utils.ExecutorUtils;

/**
 * A simple class to help with removing directories recursively.
 */
public class FileUtils {

    public static boolean deleteRecursively(final File path) {
        if (path.isDirectory()) {
            final File[] files = path.listFiles();
            if (files != null) {
                for (final File child : files) {
                    deleteRecursively(child);
                }
            }
        }
        return path.delete();
    }

    /**
     *  copy data to file on different thread to avoid NetworkOnMainThreadException
     *  still effectively blocking, as we only use small files which are mostly stored locally
     */
    public static void copyContentUriToNewFile(final Uri uri, final Context context, final File outfile) throws IOException {
        copyContentUriToNewFile(uri, context, outfile, -1L);
    }

    /**
     * vibeboard: as above, but a failure of any kind (a provider that refuses, throws or has no stream: another app may be the source) is an IOException for the caller
     * instead of an uncaught exception on the copying thread, and [maxBytes] (when not negative) bounds what is copied: a longer source is an IOException and the file is removed.
     */
    public static void copyContentUriToNewFile(final Uri uri, final Context context, final File outfile, final long maxBytes) throws IOException {
        copyContentUriToNewFile(uri, context, outfile, maxBytes, 30000L);
    }

    /**
     * [timeoutMillis] is a no-progress timeout: the copy fails when no byte has arrived for that long (every successful read starts the time again), so a slow provider that keeps
     * delivering completes however long it takes in total, and one that stalls does not hold the caller.
     */
    public static void copyContentUriToNewFile(final Uri uri, final Context context, final File outfile, final long maxBytes, final long timeoutMillis) throws IOException {
        final boolean[] allOk = new boolean[] { true };
        final AtomicBoolean abandoned = new AtomicBoolean(false);
        final AtomicReference<InputStream> open = new AtomicReference<>();
        final AtomicLong lastProgress = new AtomicLong(System.nanoTime());
        final CountDownLatch wait = new CountDownLatch(1);
        // vibeboard: a thread of its own (not the shared executor): a provider that never delivers a byte then blocks only this thread, and the caller gives up after the timeout
        final Thread worker = new Thread(() -> {
            try {
                final InputStream raw = context.getContentResolver().openInputStream(uri);
                if (raw == null) throw new IOException("no content");
                open.set(raw);
                lastProgress.set(System.nanoTime());
                final InputStream in = new FilterInputStream(raw) {
                    @Override public int read() throws IOException {
                        final int b = super.read();
                        if (b >= 0) lastProgress.set(System.nanoTime());
                        return b;
                    }
                    @Override public int read(final byte[] b, final int off, final int len) throws IOException {
                        final int n = super.read(b, off, len);
                        if (n > 0) lastProgress.set(System.nanoTime());
                        return n;
                    }
                };
                try (in) {
                    copyStreamToNewFile(in, outfile, maxBytes);
                }
            } catch (Exception e) { // vibeboard: also SecurityException, IllegalArgumentException and the like from a content provider
                outfile.delete();
                allOk[0] = false;
            } finally {
                if (abandoned.get()) outfile.delete();
                wait.countDown();
            }
        }, "content-copy");
        worker.setDaemon(true);
        worker.start();
        try {
            while (true) {
                final long idleMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastProgress.get());
                final long remaining = timeoutMillis - idleMillis;
                if (remaining <= 0) {
                    abandoned.set(true);
                    allOk[0] = false;
                    final InputStream stuck = open.get();
                    if (stuck != null) try { stuck.close(); } catch (Exception ignored) { }
                    worker.interrupt();
                    outfile.delete();
                    break;
                }
                if (wait.await(remaining, TimeUnit.MILLISECONDS)) break;
            }
        } catch (InterruptedException e) {
            allOk[0] = false;
        }
        if (!allOk[0])
            throw new IOException("could not copy from uri");
    }

    public static void copyStreamToNewFile(final InputStream in, final File outfile) throws IOException {
        copyStreamToNewFile(in, outfile, -1L);
    }

    public static void copyStreamToNewFile(final InputStream in, final File outfile, final long maxBytes) throws IOException {
        File parentFile = outfile.getParentFile();
        if (parentFile == null || (!parentFile.exists() && !parentFile.mkdirs())) {
            throw new IOException("could not create parent folder");
        }
        try (FileOutputStream out = new FileOutputStream(outfile)) {
            if (maxBytes < 0) {
                copyStreamToOtherStream(in, out);
            } else {
                final byte[] buf = new byte[8192];
                long total = 0;
                int len;
                while ((len = in.read(buf)) > 0) {
                    total += len;
                    if (total > maxBytes) throw new IOException("too large");
                    out.write(buf, 0, len);
                }
                out.flush();
            }
        }
    }

    public static void copyStreamToOtherStream(final InputStream in, final OutputStream out) throws IOException {
        byte[] buf = new byte[1024];
        int len;
        while ((len = in.read(buf)) > 0) {
            out.write(buf, 0, len);
        }
        out.flush();
    }

}
