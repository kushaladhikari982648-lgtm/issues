package com.movtery.zalithlauncher.feature.download;

import com.movtery.zalithlauncher.utils.runtime.RuntimeAbi;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Copies a download into a file while hashing it, so a truncated or replaced file never reaches the
 * unpacker. No Android imports: the OkHttp call is supplied by the caller, which keeps this part
 * testable on a plain JVM.
 */
public final class VerifiedDownload {
    private VerifiedDownload() {}

    /** Receives progress; called on the downloading thread. */
    public interface ProgressListener {
        /** @param downloaded bytes so far, @param total bytes expected (-1 when the server did not say) */
        void onProgress(long downloaded, long total);
    }

    public static final class Result {
        public final File file;
        public final long size;
        /** Lowercase hex digest of {@code algorithm} (e.g. "SHA-256"), or null when no digest was asked for. */
        public final String digest;
        public final String contentType;

        Result(File file, long size, String digest, String contentType) {
            this.file = file;
            this.size = size;
            this.digest = digest;
            this.contentType = contentType;
        }
    }

    /** A download that did not produce the expected file (HTTP error, wrong size or digest). */
    public static final class DownloadException extends IOException {
        public DownloadException(String message) {
            super(message);
        }
    }

    /**
     * Streams {@code response} into {@code target} (atomically: a {@code .part} file first) and
     * verifies it.
     *
     * @param expectedSha256 digest the file must have, or null to only report it
     * @param expectedSize   exact size the file must have, or -1 when unknown
     * @param maxBytes       hard cap, so a wrong URL cannot fill the storage
     */
    public static Result download(Response response, File target, String expectedSha256, long expectedSize,
                                  long maxBytes, ProgressListener listener) throws IOException {
        if (response == null) throw new DownloadException("No response");
        if (!response.isSuccessful()) {
            throw new DownloadException("HTTP " + response.code());
        }
        if (response.body() == null) throw new DownloadException("Empty response body");
        String contentType = response.header("Content-Type", "");
        if (contentType != null && contentType.startsWith("text/html")) {
            throw new DownloadException("The server returned a web page instead of the file");
        }
        long total = response.body().contentLength();
        if (expectedSize > 0 && total > 0 && total != expectedSize) {
            throw new DownloadException("Size mismatch: expected " + expectedSize + " bytes, server sent " + total);
        }

        MessageDigest sha256 = newDigest("SHA-256");
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new DownloadException("Cannot create " + parent);
        }
        File part = new File(target.getPath() + ".part");
        long read = 0;
        byte[] buffer = new byte[128 * 1024];
        try (InputStream input = response.body().byteStream();
             OutputStream output = new FileOutputStream(part)) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                read += count;
                if (read > maxBytes) throw new DownloadException("The download is larger than expected");
                output.write(buffer, 0, count);
                sha256.update(buffer, 0, count);
                if (listener != null) listener.onProgress(read, total);
            }
            output.flush();
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw e;
        }
        if (expectedSize > 0 && read != expectedSize) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new DownloadException("Truncated download: " + read + " of " + expectedSize + " bytes");
        }
        String digest = toHex(sha256.digest());
        if (expectedSha256 != null && !expectedSha256.equalsIgnoreCase(digest)) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new DownloadException("Checksum mismatch: expected " + expectedSha256 + ", got " + digest);
        }
        if (target.exists() && !target.delete()) throw new DownloadException("Cannot replace " + target);
        if (!part.renameTo(target)) throw new DownloadException("Cannot move " + part + " into place");
        return new Result(target, read, digest, contentType);
    }

    /** Downloads {@code url} through {@link #download}. */
    public static Result download(OkHttpClient client, String url, File target,
                                  String expectedSha256, long expectedSize, long maxBytes,
                                  ProgressListener listener) throws IOException {
        Request request = new Request.Builder().url(url)
                .header("User-Agent", "OrbitLauncher-runtime-download")
                .build();
        try (Response response = client.newCall(request).execute()) {
            return download(response, target, expectedSha256, expectedSize, maxBytes, listener);
        }
    }

    /**
     * The size of a remote file, or -1. GitHub answers a HEAD request on a release asset with the
     * final location and the length; an HTML answer means the URL is wrong.
     */
    public static long remoteSize(OkHttpClient client, String url) {
        Request request = new Request.Builder().url(url).head()
                .header("User-Agent", "OrbitLauncher-runtime-download")
                .build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful()) return -1;
            return response.body() == null ? -1 : response.body().contentLength();
        } catch (IOException e) {
            return -1;
        }
    }

    /** SHA-256 of a file, lowercase hex. */
    public static String sha256(File file) throws IOException {
        MessageDigest digest = newDigest("SHA-256");
        try (InputStream input = new java.io.FileInputStream(file)) {
            byte[] buffer = new byte[128 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return toHex(digest.digest());
    }

    /** Whether the file already has the expected digest (used to skip a download). */
    public static boolean matches(File file, String expectedSha256) {
        if (file == null || !file.isFile() || expectedSha256 == null) return false;
        try {
            return expectedSha256.equalsIgnoreCase(sha256(file));
        } catch (IOException e) {
            return false;
        }
    }

    /** The digest a GitHub release asset is published with ({@code "sha256:<hex>"} or plain hex). */
    public static String normalizeDigest(String digest) {
        return RuntimeAbi.digestFromApiValue(digest);
    }

    private static MessageDigest newDigest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(algorithm + " is not available", e);
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) builder.append(String.format(java.util.Locale.ROOT, "%02x", value));
        return builder.toString();
    }
}
