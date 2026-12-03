package pro.sketchware.activities.main.fragments.projects_store;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Download only from Sketchub and accept only bounded, safe Sketchware backup archives. */
final class SketchubDownload {
    private static final long MAX_ARCHIVE = 256L * 1024 * 1024;
    private static final long MAX_UNPACKED = 1024L * 1024 * 1024;
    private static final int MAX_ENTRIES = 20000;
    private SketchubDownload() {}

    static File download(String link, File cache) throws IOException {
        URL url = new URL(link);
        if (!"https".equalsIgnoreCase(url.getProtocol()) || !"sketchub.in".equalsIgnoreCase(url.getHost())
                || url.getPort() != -1 || !url.getPath().startsWith("/storage/cache/")) {
            throw new IOException("Untrusted download URL");
        }
        File archive = File.createTempFile("sketchub-", ".zip", cache);
        OkHttpClient client = new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build();
        try (Response response = client.newCall(new Request.Builder().url(link).get().build()).execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) throw new IOException("Download failed (HTTP " + response.code() + ")");
            if (body.contentLength() > MAX_ARCHIVE) throw new IOException("Archive is too large");
            try (InputStream in = body.byteStream(); FileOutputStream out = new FileOutputStream(archive)) {
                copyBounded(in, out, MAX_ARCHIVE);
            }
            return archive;
        } catch (IOException | RuntimeException e) {
            archive.delete();
            throw e;
        }
    }

    /** The guest endpoint may wrap an uploaded .swb inside the returned zip. */
    static File findCompatibleBackup(File archive, File cache) throws IOException {
        if (!archive.isFile() || archive.length() > MAX_ARCHIVE) throw new IOException("Archive is too large or missing");
        File current = archive;
        for (int depth = 0; depth < 3; depth++) {
            ZipEntry nested = null;
            boolean project = false;
            boolean data = false;
            int fileCount = 0;
            long unpacked = 0;
            Set<String> names = new HashSet<>();
            try (ZipFile zip = new ZipFile(current)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                int count = 0;
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    if (++count > MAX_ENTRIES) throw new IOException("Too many archive entries");
                    String name = entry.getName();
                    if (name.startsWith("/") || name.contains("\\") || name.indexOf('\0') >= 0)
                        throw new IOException("Unsafe archive entry");
                    for (String part : name.split("/")) if ("..".equals(part) || ".".equals(part))
                        throw new IOException("Unsafe archive entry");
                    if (!names.add(name)) throw new IOException("Duplicate archive entry");
                    long size = entry.getSize();
                    if (size < 0 || size > MAX_UNPACKED || unpacked > MAX_UNPACKED - size)
                        throw new IOException("Archive exceeds safety limit");
                    unpacked += size;
                    if (!entry.isDirectory()) {
                        fileCount++;
                        if ("project".equals(name)) project = true;
                        if (name.startsWith("data/")) data = true;
                        String lower = name.toLowerCase(Locale.ROOT);
                        if (lower.endsWith(".swb") || lower.endsWith(".zip")) nested = entry;
                    }
                }
                if (project && data) {
                    // Validate actual inflated bytes as well as the ZIP directory sizes before
                    // passing the archive to the project restore routine.
                    long actual = 0;
                    byte[] buffer = new byte[32768];
                    Enumeration<? extends ZipEntry> verify = zip.entries();
                    while (verify.hasMoreElements()) {
                        ZipEntry entry = verify.nextElement();
                        if (entry.isDirectory()) continue;
                        try (InputStream in = zip.getInputStream(entry)) {
                            int n;
                            while ((n = in.read(buffer)) != -1) {
                                actual += n;
                                if (actual > MAX_UNPACKED) throw new IOException("Archive exceeds safety limit");
                            }
                        }
                    }
                    return current;
                }
                if (fileCount != 1 || nested == null || depth == 2 || nested.getSize() > MAX_ARCHIVE)
                    throw new IOException("Unsupported Sketchware project format");
                File next = File.createTempFile("sketchub-backup-", ".swb", cache);
                try (InputStream in = zip.getInputStream(nested); FileOutputStream out = new FileOutputStream(next)) {
                    copyBounded(in, out, MAX_ARCHIVE);
                } catch (IOException e) {
                    next.delete();
                    throw e;
                }
                if (!current.equals(archive)) current.delete();
                current = next;
            } catch (IOException e) {
                if (!current.equals(archive)) current.delete();
                throw e;
            }
        }
        throw new IOException("Unsupported Sketchware project format");
    }

    private static void copyBounded(InputStream in, FileOutputStream out, long limit) throws IOException {
        byte[] buffer = new byte[32768];
        long total = 0;
        int n;
        while ((n = in.read(buffer)) != -1) {
            total += n;
            if (total > limit) throw new IOException("Archive is too large");
            out.write(buffer, 0, n);
        }
    }
}
