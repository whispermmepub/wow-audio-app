package com.whisper.wowaudio;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Downloads and validates a Nara Mini archive before making it available to playback. */
public final class NaraVoiceDownloader {
    private static final int CONNECT_TIMEOUT_MS = 20_000;
    private static final int READ_TIMEOUT_MS = 60_000;
    private static final int MAX_REDIRECTS = 5;
    private static final int MAX_PARALLEL_RANGES = 4;
    private static final int MAX_RANGE_ATTEMPTS = 3;
    private static final int RANGE_CHUNK_BYTES = 8 * 1024 * 1024;
    private static final long PROGRESS_INTERVAL_BYTES = 1024L * 1024L;
    private static final long MAX_FILE_BYTES = 150L * 1024L * 1024L;
    private static final long MAX_TOTAL_UNPACKED_BYTES = 256L * 1024L * 1024L;
    private static final int MAX_MANIFEST_BYTES = 1024 * 1024;
    private static final String[] PACKAGE_ENTRIES = {"encoder.onnx", "decoder.onnx", "voice.json", "manifest.json"};

    interface ConnectionFactory { HttpURLConnection open(URL url) throws IOException; }

    private static final ConnectionFactory DEFAULT_CONNECTION_FACTORY = url ->
            (HttpURLConnection) url.openConnection();

    public interface CancellationToken { boolean isCancelled(); }
    public interface ProgressListener {
        void onProgress(Stage stage, long completedBytes, long totalBytes);
    }
    public enum Stage { DOWNLOAD, VERIFY, EXTRACT, INSTALL }

    private static final class RangeChunk {
        final int index;
        final long start;
        final long length;
        final File file;

        RangeChunk(int index, long start, long length, File file) {
            this.index = index;
            this.start = start;
            this.length = length;
            this.file = file;
        }
    }

    private static final class DownloadProgress {
        private final ProgressListener listener;
        private final long total;
        private final AtomicLong completed;
        private long lastReported;

        DownloadProgress(ProgressListener listener, long initial, long total) {
            this.listener = listener;
            this.completed = new AtomicLong(initial);
            this.total = total;
            this.lastReported = initial;
            report(listener, Stage.DOWNLOAD, initial, total);
        }

        void add(long amount) {
            long now = completed.addAndGet(amount);
            if (now >= total || now - lastReported >= PROGRESS_INTERVAL_BYTES) {
                synchronized (this) {
                    now = completed.get();
                    if (now >= total || now - lastReported >= PROGRESS_INTERVAL_BYTES) {
                        lastReported = now;
                        report(listener, Stage.DOWNLOAD, Math.min(now, total), total);
                    }
                }
            }
        }
    }

    private NaraVoiceDownloader() { }

    public static File downloadAndInstall(Context context, NaraVoiceCatalog.Voice voice,
                                          CancellationToken cancellation, ProgressListener listener) throws IOException {
        if (context == null || voice == null) throw new IllegalArgumentException("Context and voice are required");
        File root = NaraVoiceStore.modelRoot(context);
        File archive = archiveFile(root, voice);
        File partialDirectory = partialDirectory(root, voice);
        boolean installed = false;
        try {
            archive = downloadArchive(root, voice, cancellation, listener, DEFAULT_CONNECTION_FACTORY);
            checkCancelled(cancellation);
            report(listener, Stage.VERIFY, voice.packageSizeBytes, voice.packageSizeBytes);
            File destination = installArchive(archive, root, voice, cancellation, listener);
            installed = true;
            return destination;
        } finally {
            if (archive.exists() && !archive.delete()) archive.deleteOnExit();
            if (installed && partialDirectory.exists()) deleteTree(partialDirectory);
        }
    }

    /** Returns saved bytes from valid-size range files without starting a network request. */
    public static long getPartialDownloadBytes(Context context, NaraVoiceCatalog.Voice voice) {
        if (context == null || voice == null) return 0L;
        try { return getPartialDownloadBytes(NaraVoiceStore.modelRoot(context), voice); }
        catch (IOException ignored) { return 0L; }
    }

    static long getPartialDownloadBytes(File modelRoot, NaraVoiceCatalog.Voice voice) throws IOException {
        if (modelRoot == null || voice == null) return 0L;
        File root = modelRoot.getCanonicalFile();
        File directory = partialDirectory(root, voice);
        if (!directory.exists()) return 0L;
        List<RangeChunk> chunks = rangeChunks(directory, voice);
        long saved = 0L;
        for (RangeChunk chunk : chunks) {
            if (chunk.file.isFile() && chunk.file.length() > 0L && chunk.file.length() <= chunk.length)
                saved += chunk.file.length();
        }
        return Math.min(saved, voice.packageSizeBytes);
    }

    private static File downloadArchive(File modelRoot, NaraVoiceCatalog.Voice voice,
                                        CancellationToken cancellation, ProgressListener listener,
                                        ConnectionFactory connectionFactory) throws IOException {
        if (modelRoot == null || voice == null || connectionFactory == null)
            throw new IllegalArgumentException("Model root, voice, and connection factory are required");
        if (voice.packageSizeBytes <= 0L || !isSha256(voice.packageSha256))
            throw new IOException("Invalid pinned Nara package metadata");
        File root = modelRoot.getCanonicalFile();
        if (!root.isDirectory()) throw new IOException("Nara model root is unavailable");
        File directory = partialDirectory(root, voice);
        ensureDirectory(directory, root);
        File archive = archiveFile(root, voice);
        File temporaryArchive = new File(root, "." + voice.id + ".nara.merge.tmp");
        if (temporaryArchive.exists() && !temporaryArchive.delete())
            throw new IOException("Cannot clear a previous temporary Nara package merge");

        List<RangeChunk> chunks = rangeChunks(directory, voice);
        long savedBytes = 0L;
        List<RangeChunk> pending = new ArrayList<>();
        for (RangeChunk chunk : chunks) {
            prepareChunkFile(chunk);
            long existing = chunk.file.isFile() ? chunk.file.length() : 0L;
            savedBytes += existing;
            if (existing < chunk.length) pending.add(chunk);
        }
        DownloadProgress progress = new DownloadProgress(listener, savedBytes, voice.packageSizeBytes);
        downloadPendingChunks(voice, pending, cancellation, progress, connectionFactory);
        checkCancelled(cancellation);
        mergeChunks(chunks, temporaryArchive, voice, cancellation);
        if (archive.exists() && !archive.delete()) {
            temporaryArchive.delete();
            throw new IOException("Cannot replace the previous temporary Nara package");
        }
        if (!temporaryArchive.renameTo(archive)) {
            temporaryArchive.delete();
            throw new IOException("Cannot finalize the downloaded Nara package");
        }
        try {
            checkCancelled(cancellation);
            report(listener, Stage.VERIFY, voice.packageSizeBytes, voice.packageSizeBytes);
            verifyFile(archive, voice.packageSizeBytes, voice.packageSha256, cancellation);
            return archive;
        } catch (IOException e) {
            archive.delete();
            if (e.getMessage() != null && e.getMessage().contains("SHA-256")) {
                deleteTree(directory);
                throw new IOException("Downloaded voice data failed its SHA-256 check; saved chunks were cleared for a clean retry", e);
            }
            throw e;
        }
    }

    static File partialDirectory(File root, NaraVoiceCatalog.Voice voice) throws IOException {
        if (root == null || voice == null || !NaraVoiceCatalog.isValidId(voice.id))
            throw new IllegalArgumentException("Unknown Nara voice");
        File canonicalRoot = root.getCanonicalFile();
        File directory = new File(canonicalRoot, ".download-" + voice.id + "-" + voice.packageSha256.substring(0, 12));
        File canonicalDirectory = directory.getCanonicalFile();
        if (!canonicalRoot.equals(canonicalDirectory.getParentFile()))
            throw new IOException("Nara partial download path escaped model storage");
        if (directory.exists() && !canonicalDirectory.equals(directory.getAbsoluteFile()))
            throw new IOException("Nara partial download path must not follow a symbolic link");
        return directory;
    }

    private static File archiveFile(File root, NaraVoiceCatalog.Voice voice) throws IOException {
        File canonicalRoot = root.getCanonicalFile();
        File archive = new File(canonicalRoot, "." + voice.id + ".nara.part");
        if (!canonicalRoot.equals(archive.getCanonicalFile().getParentFile()))
            throw new IOException("Nara package path escaped model storage");
        return archive;
    }

    private static void ensureDirectory(File directory, File root) throws IOException {
        if (directory.exists() && !directory.isDirectory()) throw new IOException("Nara partial storage is not a directory");
        if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory())
            throw new IOException("Cannot create Nara partial download storage");
        File canonicalDirectory = directory.getCanonicalFile();
        if (!root.equals(canonicalDirectory.getParentFile()))
            throw new IOException("Nara partial download path escaped model storage");
    }

    private static List<RangeChunk> rangeChunks(File directory, NaraVoiceCatalog.Voice voice) {
        List<RangeChunk> result = new ArrayList<>();
        long start = 0L;
        int index = 0;
        while (start < voice.packageSizeBytes) {
            long length = Math.min((long) RANGE_CHUNK_BYTES, voice.packageSizeBytes - start);
            File file = new File(directory, String.format(Locale.US, "range-%05d.part", index));
            result.add(new RangeChunk(index, start, length, file));
            start += length;
            index++;
        }
        return result;
    }

    private static void prepareChunkFile(RangeChunk chunk) throws IOException {
        if (!chunk.file.exists()) return;
        if (!chunk.file.getCanonicalFile().equals(chunk.file.getAbsoluteFile())) {
            if (!chunk.file.delete()) throw new IOException("Cannot remove an unsafe Nara partial file");
            return;
        }
        if (!chunk.file.isFile() || chunk.file.length() > chunk.length) {
            if (!deleteTree(chunk.file)) throw new IOException("Cannot remove an invalid Nara partial file");
        }
    }

    private static void downloadPendingChunks(NaraVoiceCatalog.Voice voice, List<RangeChunk> pending,
                                              CancellationToken cancellation, DownloadProgress progress,
                                              ConnectionFactory connectionFactory) throws IOException {
        if (pending.isEmpty()) return;
        int threadCount = Math.min(MAX_PARALLEL_RANGES, pending.size());
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        CompletionService<Void> completion = new ExecutorCompletionService<>(executor);
        Set<HttpURLConnection> activeConnections = Collections.newSetFromMap(
                new java.util.concurrent.ConcurrentHashMap<HttpURLConnection, Boolean>());
        List<Future<Void>> futures = new ArrayList<>();
        boolean succeeded = false;
        try {
            for (RangeChunk chunk : pending) {
                futures.add(completion.submit(() -> {
                    downloadChunk(voice, chunk, cancellation, progress, connectionFactory, activeConnections);
                    return null;
                }));
            }
            int completed = 0;
            while (completed < pending.size()) {
                checkCancelled(cancellation);
                Future<Void> future;
                try { future = completion.poll(200L, TimeUnit.MILLISECONDS); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Nara voice download interrupted");
                }
                if (future == null) continue;
                completed++;
                try { future.get(); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Nara voice download interrupted");
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof IOException) throw (IOException) cause;
                    throw new IOException("Nara voice range download failed", cause);
                }
            }
            succeeded = true;
        } finally {
            if (succeeded) executor.shutdown();
            else {
                for (Future<Void> future : futures) future.cancel(true);
                disconnectAll(activeConnections);
                executor.shutdownNow();
            }
            try {
                if (!executor.awaitTermination(12L, TimeUnit.SECONDS)) {
                    disconnectAll(activeConnections);
                    executor.shutdownNow();
                    executor.awaitTermination(3L, TimeUnit.SECONDS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                disconnectAll(activeConnections);
                executor.shutdownNow();
            }
        }
    }

    private static void downloadChunk(NaraVoiceCatalog.Voice voice, RangeChunk chunk,
                                      CancellationToken cancellation, DownloadProgress progress,
                                      ConnectionFactory connectionFactory,
                                      Set<HttpURLConnection> activeConnections) throws IOException {
        for (int attempt = 0; attempt < MAX_RANGE_ATTEMPTS; attempt++) {
            checkCancelled(cancellation);
            long existing = chunk.file.isFile() ? chunk.file.length() : 0L;
            if (existing > chunk.length) {
                if (!chunk.file.delete()) throw new IOException("Cannot reset an oversized Nara partial range");
                existing = 0L;
            }
            if (existing == chunk.length) return;
            long before = existing;
            try {
                transferRange(voice, chunk, existing, cancellation, progress, connectionFactory, activeConnections);
                long after = chunk.file.isFile() ? chunk.file.length() : 0L;
                if (after != chunk.length)
                    throw new IOException("Nara range ended before its pinned byte length");
                return;
            } catch (IOException e) {
                if (isCancelled(cancellation)) throw e;
                if (attempt + 1 >= MAX_RANGE_ATTEMPTS) throw e;
                long after = chunk.file.isFile() ? chunk.file.length() : 0L;
                if (after < before || after > chunk.length) {
                    if (chunk.file.exists() && !chunk.file.delete()) throw new IOException("Cannot reset an invalid Nara partial range", e);
                }
                try { Thread.sleep(300L * (attempt + 1)); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException("Nara voice download interrupted");
                }
            }
        }
    }

    private static void transferRange(NaraVoiceCatalog.Voice voice, RangeChunk chunk, long existing,
                                      CancellationToken cancellation, DownloadProgress progress,
                                      ConnectionFactory connectionFactory,
                                      Set<HttpURLConnection> activeConnections) throws IOException {
        if (existing < 0L || existing >= chunk.length) throw new IOException("Invalid Nara partial range offset");
        long first = chunk.start + existing;
        long last = chunk.start + chunk.length - 1L;
        long responseLength = last - first + 1L;
        URL current = new URL(voice.downloadUrl);
        for (int redirects = 0; ; redirects++) {
            checkCancelled(cancellation);
            if (!"https".equalsIgnoreCase(current.getProtocol()))
                throw new IOException("Nara package download must use HTTPS");
            HttpURLConnection connection = connectionFactory.open(current);
            activeConnections.add(connection);
            boolean redirect = false;
            try {
                connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(READ_TIMEOUT_MS);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod("GET");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("Range", "bytes=" + first + "-" + last);
                int status = connection.getResponseCode();
                if (status >= 300 && status <= 399) {
                    String location = connection.getHeaderField("Location");
                    if (redirects >= MAX_REDIRECTS || location == null)
                        throw new IOException("Too many or invalid redirects while downloading Nara voice");
                    current = new URL(current, location);
                    if (!"https".equalsIgnoreCase(current.getProtocol()))
                        throw new IOException("Refusing an insecure Nara package redirect");
                    redirect = true;
                } else {
                    if (status != HttpURLConnection.HTTP_PARTIAL)
                        throw new IOException("Nara package server did not honor the byte-range request (HTTP " + status + ")");
                    String contentRange = connection.getHeaderField("Content-Range");
                    String expectedRange = "bytes " + first + "-" + last + "/" + voice.packageSizeBytes;
                    if (!expectedRange.equals(contentRange))
                        throw new IOException("Nara package server returned an invalid Content-Range");
                    long declaredLength = connection.getContentLengthLong();
                    if (declaredLength >= 0L && declaredLength != responseLength)
                        throw new IOException("Nara package range length does not match the requested bytes");
                    long received = 0L;
                    long lastSync = 0L;
                    try (InputStream in = new BufferedInputStream(connection.getInputStream());
                         FileOutputStream fileOut = new FileOutputStream(chunk.file, true);
                         BufferedOutputStream out = new BufferedOutputStream(fileOut)) {
                        byte[] buffer = new byte[64 * 1024];
                        int count;
                        while ((count = in.read(buffer)) != -1) {
                            checkCancelled(cancellation);
                            if (count == 0) continue;
                            if (received + count > responseLength)
                                throw new IOException("Nara package server sent more bytes than requested");
                            out.write(buffer, 0, count);
                            received += count;
                            progress.add(count);
                            if (received - lastSync >= 4L * 1024L * 1024L) {
                                out.flush();
                                fileOut.getFD().sync();
                                lastSync = received;
                            }
                        }
                        out.flush();
                        fileOut.getFD().sync();
                    }
                    if (received != responseLength)
                        throw new IOException("Nara range response ended early; received " + received + " of " + responseLength + " bytes");
                    return;
                }
            } finally {
                activeConnections.remove(connection);
                connection.disconnect();
            }
            if (!redirect) return;
        }
    }

    private static void disconnectAll(Set<HttpURLConnection> connections) {
        for (HttpURLConnection connection : connections) {
            try { connection.disconnect(); } catch (RuntimeException ignored) { }
        }
    }

    private static void mergeChunks(List<RangeChunk> chunks, File output, NaraVoiceCatalog.Voice voice,
                                    CancellationToken cancellation) throws IOException {
        long total = 0L;
        try (FileOutputStream fileOut = new FileOutputStream(output, false);
             BufferedOutputStream out = new BufferedOutputStream(fileOut)) {
            byte[] buffer = new byte[64 * 1024];
            for (RangeChunk chunk : chunks) {
                checkCancelled(cancellation);
                if (!chunk.file.isFile() || chunk.file.length() != chunk.length)
                    throw new IOException("A saved Nara range is incomplete; tap Resume to continue");
                long copied = 0L;
                try (InputStream in = new BufferedInputStream(new FileInputStream(chunk.file))) {
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        checkCancelled(cancellation);
                        if (count == 0) continue;
                        copied += count;
                        total += count;
                        if (copied > chunk.length || total > voice.packageSizeBytes)
                            throw new IOException("Saved Nara ranges exceed the pinned package size");
                        out.write(buffer, 0, count);
                    }
                }
                if (copied != chunk.length) throw new IOException("Saved Nara range changed while merging");
            }
            out.flush();
            fileOut.getFD().sync();
        } catch (IOException e) {
            output.delete();
            throw e;
        }
        if (total != voice.packageSizeBytes || output.length() != voice.packageSizeBytes) {
            output.delete();
            throw new IOException("Merged Nara package size does not match the pinned catalog");
        }
    }

    /** Package-private entry for deterministic tests; it also verifies the outer archive before extraction. */
    static File downloadArchiveForTest(File modelRoot, NaraVoiceCatalog.Voice voice,
                                       CancellationToken cancellation, ProgressListener listener,
                                       ConnectionFactory connectionFactory) throws IOException {
        return downloadArchive(modelRoot, voice, cancellation, listener, connectionFactory);
    }

    /** Package-private entry for deterministic tests; it also verifies the outer archive before extraction. */
    static File installArchive(File archive, File modelRoot, NaraVoiceCatalog.Voice voice,
                               CancellationToken cancellation, ProgressListener listener) throws IOException {
        if (archive == null || modelRoot == null || voice == null) throw new IllegalArgumentException("Archive, root, and voice are required");
        File root = modelRoot.getCanonicalFile();
        if (!root.isDirectory()) throw new IOException("Nara model root is unavailable");
        verifyFile(archive, voice.packageSizeBytes, voice.packageSha256, cancellation);
        File destination = NaraVoiceStore.voiceDirectory(root, voice.id);
        if (!root.equals(destination.getParentFile().getCanonicalFile()))
            throw new IOException("Nara install path escaped model storage");
        File staging = new File(root, ".install-" + voice.id + "-" + UUID.randomUUID());
        File oldDirectory = new File(root, ".old-" + voice.id + "-" + UUID.randomUUID());
        if (!staging.mkdir()) throw new IOException("Cannot create temporary Nara install directory");
        boolean backedUp = false;
        boolean installed = false;
        try {
            extractAndVerify(archive, staging, cancellation, listener);
            checkCancelled(cancellation);
            if (destination.exists()) {
                if (!root.equals(destination.getCanonicalFile().getParentFile()))
                    throw new IOException("Refusing to replace an unsafe Nara voice directory");
                if (!destination.renameTo(oldDirectory)) throw new IOException("Cannot preserve the existing Nara voice install");
                backedUp = true;
            }
            checkCancelled(cancellation);
            report(listener, Stage.INSTALL, 1L, 1L);
            if (!staging.renameTo(destination)) throw new IOException("Cannot finalize Nara voice installation");
            installed = true;
            if (backedUp && !deleteTree(oldDirectory)) throw new IOException("Installed Nara voice but could not remove its previous copy");
            return destination;
        } catch (IOException | RuntimeException e) {
            if (backedUp && !destination.exists()) oldDirectory.renameTo(destination);
            throw e;
        } finally {
            if (!installed && staging.exists()) deleteTree(staging);
            if (installed && oldDirectory.exists()) deleteTree(oldDirectory);
        }
    }

    private static void extractAndVerify(File archive, File staging, CancellationToken cancellation,
                                         ProgressListener listener) throws IOException {
        Set<String> found = new HashSet<>();
        long expandedTotal = 0L;
        long lastReported = 0L;
        byte[] manifestBytes = null;
        try (ZipInputStream zip = new ZipInputStream(new BufferedInputStream(new FileInputStream(archive)))) {
            ZipEntry entry;
            byte[] buffer = new byte[64 * 1024];
            while ((entry = zip.getNextEntry()) != null) {
                checkCancelled(cancellation);
                String name = entry.getName();
                validateEntryName(name);
                if (entry.isDirectory()) throw new IOException("Unexpected directory in Nara package");
                if (!found.add(name)) throw new IOException("Duplicate file in Nara package: " + name);
                if (entry.getSize() > MAX_FILE_BYTES) throw new IOException("Nara package entry exceeds size limit");
                if (entry.getSize() >= 0 && expandedTotal + entry.getSize() > MAX_TOTAL_UNPACKED_BYTES)
                    throw new IOException("Nara package exceeds expanded size limit");
                File target = new File(staging, name);
                long current = 0L;
                ByteArrayOutputStream manifestOut = "manifest.json".equals(name) ? new ByteArrayOutputStream() : null;
                try (FileOutputStream fileOut = new FileOutputStream(target, false);
                     BufferedOutputStream out = new BufferedOutputStream(fileOut)) {
                    int n;
                    while ((n = zip.read(buffer)) != -1) {
                        checkCancelled(cancellation);
                        if (n == 0) continue;
                        current += n;
                        expandedTotal += n;
                        long fileLimit = "manifest.json".equals(name) ? MAX_MANIFEST_BYTES : MAX_FILE_BYTES;
                        if (current > fileLimit || expandedTotal > MAX_TOTAL_UNPACKED_BYTES)
                            throw new IOException("Nara package exceeds extraction size limit");
                        out.write(buffer, 0, n);
                        if (manifestOut != null) manifestOut.write(buffer, 0, n);
                    }
                    out.flush();
                    fileOut.getFD().sync();
                }
                if (entry.getSize() >= 0 && current != entry.getSize())
                    throw new IOException("Truncated Nara package entry: " + name);
                if ("manifest.json".equals(name)) manifestBytes = manifestOut.toByteArray();
                zip.closeEntry();
                if (expandedTotal - lastReported >= 1024L * 1024L) {
                    lastReported = expandedTotal;
                    report(listener, Stage.EXTRACT, expandedTotal, MAX_TOTAL_UNPACKED_BYTES);
                }
            }
        } catch (InterruptedIOException e) {
            throw e;
        } catch (IOException e) {
            throw new IOException("Could not extract Nara voice package: " + e.getMessage(), e);
        }
        for (String required : PACKAGE_ENTRIES)
            if (!found.contains(required)) throw new IOException("Nara package is missing " + required);
        if (found.size() != PACKAGE_ENTRIES.length) throw new IOException("Nara package contains unexpected files");
        if (manifestBytes == null || manifestBytes.length == 0) throw new IOException("Nara package manifest is empty");
        JSONObject manifest;
        try { manifest = new JSONObject(new String(manifestBytes, java.nio.charset.StandardCharsets.UTF_8)); }
        catch (JSONException e) { throw new IOException("Nara package manifest is invalid JSON", e); }
        for (String file : new String[]{"encoder.onnx", "decoder.onnx", "voice.json"}) {
            String expectedHash = findFileSha256(manifest, file);
            if (!isSha256(expectedHash)) throw new IOException("Manifest is missing a SHA-256 for " + file);
            File extracted = new File(staging, file);
            String actualHash = sha256File(extracted, cancellation);
            if (!actualHash.equalsIgnoreCase(expectedHash))
                throw new IOException("Internal SHA-256 verification failed for " + file);
        }
        report(listener, Stage.EXTRACT, expandedTotal, MAX_TOTAL_UNPACKED_BYTES);
        report(listener, Stage.VERIFY, 1L, 1L);
    }

    private static void validateEntryName(String name) throws IOException {
        if (name == null || name.isEmpty() || name.startsWith("/") || name.indexOf('\\') >= 0
                || name.indexOf(':') >= 0 || name.contains("..") || name.indexOf('/') >= 0)
            throw new IOException("Unsafe path in Nara package");
        for (String expected : PACKAGE_ENTRIES) if (expected.equals(name)) return;
        throw new IOException("Unexpected file in Nara package: " + name);
    }

    private static String findFileSha256(Object node, String fileName) {
        if (node instanceof JSONObject) {
            JSONObject object = (JSONObject) node;
            java.util.Iterator<String> keys = object.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                Object value = object.opt(key);
                if (fileName.equals(key) || fileName.equals(new File(key).getName())) {
                    String hash = extractHash(value);
                    if (isSha256(hash)) return hash;
                }
                if (value instanceof JSONObject) {
                    JSONObject child = (JSONObject) value;
                    String path = firstString(child, "path", "file", "filename", "name");
                    if (fileName.equals(path) || fileName.equals(path == null ? null : new File(path).getName())) {
                        String hash = extractHash(child);
                        if (isSha256(hash)) return hash;
                    }
                    String nested = findFileSha256(value, fileName);
                    if (isSha256(nested)) return nested;
                } else if (value instanceof JSONArray) {
                    String nested = findFileSha256(value, fileName);
                    if (isSha256(nested)) return nested;
                }
            }
        } else if (node instanceof JSONArray) {
            JSONArray array = (JSONArray) node;
            for (int i = 0; i < array.length(); i++) {
                String hash = findFileSha256(array.opt(i), fileName);
                if (isSha256(hash)) return hash;
            }
        }
        return null;
    }

    private static String extractHash(Object value) {
        if (value instanceof String && isSha256((String) value)) return (String) value;
        if (!(value instanceof JSONObject)) return null;
        JSONObject object = (JSONObject) value;
        java.util.Iterator<String> keys = object.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (key.toLowerCase(Locale.US).replace("-", "").contains("sha256")) {
                Object candidate = object.opt(key);
                if (candidate instanceof String && isSha256((String) candidate)) return (String) candidate;
            }
        }
        return null;
    }

    private static String firstString(JSONObject object, String... keys) {
        for (String key : keys) {
            Object value = object.opt(key);
            if (value instanceof String) return (String) value;
        }
        return null;
    }

    private static void verifyFile(File file, long expectedLength, String expectedHash,
                                   CancellationToken cancellation) throws IOException {
        if (expectedLength <= 0L || !isSha256(expectedHash)) throw new IOException("Invalid pinned Nara package metadata");
        if (!file.isFile() || file.length() != expectedLength)
            throw new IOException("Nara package is incomplete or has an unexpected size");
        String actual = sha256File(file, cancellation);
        if (!actual.equalsIgnoreCase(expectedHash)) throw new IOException("Nara package SHA-256 verification failed");
    }

    private static String sha256File(File file, CancellationToken cancellation) throws IOException {
        MessageDigest digest = sha256();
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) {
                checkCancelled(cancellation);
                if (n > 0) digest.update(buffer, 0, n);
            }
        }
        return hex(digest.digest());
    }

    private static boolean deleteTree(File file) {
        if (file == null || !file.exists()) return true;
        try {
            if (!file.getCanonicalFile().equals(file.getAbsoluteFile())) return file.delete();
        } catch (IOException e) {
            return false;
        }
        File[] children = file.listFiles();
        if (children != null) for (File child : children) {
            try {
                if (!child.getCanonicalFile().equals(child.getAbsoluteFile())) {
                    if (!child.delete()) return false;
                    continue;
                }
            } catch (IOException e) {
                return false;
            }
            if (!deleteTree(child)) return false;
        }
        return file.delete();
    }

    private static MessageDigest sha256() throws IOException {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IOException("SHA-256 is unavailable", e); }
    }

    private static boolean isSha256(String value) {
        if (value == null || value.length() != 64) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) return false;
        }
        return true;
    }

    private static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) result.append(String.format(Locale.US, "%02x", b & 0xff));
        return result.toString();
    }

    private static boolean isCancelled(CancellationToken cancellation) {
        return Thread.currentThread().isInterrupted() || (cancellation != null && cancellation.isCancelled());
    }

    private static void checkCancelled(CancellationToken cancellation) throws InterruptedIOException {
        if (isCancelled(cancellation)) throw new InterruptedIOException("Nara voice download cancelled");
    }

    private static void report(ProgressListener listener, Stage stage, long completed, long total) {
        if (listener != null) listener.onProgress(stage, completed, total);
    }
}
