/*
 * Copyright (C) 2013 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin.common;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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

    public static void copyContentUriToNewFile(final Uri uri, final Context context, final File outfile, final long maxBytes, final long timeoutMillis) throws IOException {
        final boolean[] allOk = new boolean[] { true };
        final AtomicBoolean abandoned = new AtomicBoolean(false);
        final AtomicReference<InputStream> open = new AtomicReference<>();
        final CountDownLatch wait = new CountDownLatch(1);
        // vibeboard: a thread of its own (not the shared executor): a provider that never delivers a byte then blocks only this thread, and the caller gives up after the timeout
        final Thread worker = new Thread(() -> {
            try {
                final InputStream in = context.getContentResolver().openInputStream(uri);
                if (in == null) throw new IOException("no content");
                open.set(in);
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
            if (!wait.await(timeoutMillis, TimeUnit.MILLISECONDS)) {
                abandoned.set(true);
                allOk[0] = false;
                final InputStream stuck = open.get();
                if (stuck != null) try { stuck.close(); } catch (Exception ignored) { }
                worker.interrupt();
                outfile.delete();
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
