/*
 * DBeaver - Universal Database Manager
 * Copyright (C) 2010-2026 DBeaver Corp and others
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jkiss.dbeaver.ext.duckdb.s3;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.eclipse.core.runtime.OperationCanceledException;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class S3Client {
    public static final long MAX_DOWNLOAD_BYTES = 128L * 1024 * 1024;
    public static final long MAX_TEXT_BYTES = 4L * 1024 * 1024;
    private static final int MAX_OUTPUT = 16 * 1024 * 1024;
    private static final Pattern ERROR_CODE = Pattern.compile("An error occurred \\(([A-Za-z0-9]+)\\)");
    private final S3Connection connection;
    private final S3Credentials credentials;

    public record Entry(@NotNull String key, boolean directory, long size) {
        @NotNull
        public String name() {
            String value = directory ? key.substring(0, key.length() - 1) : key;
            return value.substring(value.lastIndexOf('/') + 1);
        }
    }

    public record Page(@NotNull List<Entry> entries, @NotNull String continuationToken) {
    }

    public record ObjectInfo(long size, @NotNull String etag, @NotNull String contentType) {
    }

    public record Download(@NotNull Path file, @NotNull ObjectInfo info) implements AutoCloseable {
        @Override
        public void close() throws DBException {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                throw new DBException("Cannot remove the temporary S3 preview file", e);
            }
        }
    }

    @NotNull
    public ObjectInfo objectInfo(@NotNull DBRProgressMonitor monitor, @NotNull String bucket, @NotNull String key)
        throws DBException {
        JsonObject response = json(monitor, List.of("s3api", "head-object", "--bucket", bucket, "--key", key));
        try {
            long size = response.get("ContentLength").getAsLong();
            String etag = response.get("ETag").getAsString();
            if (size < 0 || etag.isEmpty()) {
                throw new DBException("S3 returned invalid object metadata");
            }
            return new ObjectInfo(size, etag,
                response.has("ContentType") ? response.get("ContentType").getAsString() : "application/octet-stream");
        } catch (IllegalStateException | NumberFormatException | NullPointerException e) {
            throw new DBException("S3 returned invalid object metadata");
        }
    }

    @NotNull
    public Download download(
        @NotNull DBRProgressMonitor monitor, @NotNull String bucket, @NotNull String key, long maximumBytes
    ) throws DBException {
        if (maximumBytes < 1 || maximumBytes > MAX_DOWNLOAD_BYTES) {
            throw new IllegalArgumentException("Invalid S3 download limit");
        }
        ObjectInfo info = objectInfo(monitor, bucket, key);
        if (info.size() > maximumBytes) {
            throw new DBException("Object exceeds the preview download limit (" + maximumBytes / (1024 * 1024) + " MiB)");
        }
        Path file;
        try {
            file = Files.createTempFile("dbeaver-s3-", ".preview");
        } catch (IOException e) {
            throw new DBException("Cannot create the temporary S3 preview file", e);
        }
        Download download = new Download(file, info);
        try {
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            if (info.size() != 0) {
                execute(monitor, List.of("s3api", "get-object", "--bucket", bucket, "--key", key,
                    "--if-match", info.etag(), "--range", "bytes=0-" + (info.size() - 1), file.toString()), Duration.ofMinutes(5));
            }
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            if (Files.size(file) != info.size()) {
                throw new DBException("S3 object changed or its download was incomplete. Refresh and retry.");
            }
            return download;
        } catch (IOException e) {
            DBException failure = new DBException("Cannot read the downloaded S3 object", e);
            closeFailedDownload(download, failure);
            throw failure;
        } catch (DBException | RuntimeException e) {
            closeFailedDownload(download, e);
            throw e;
        }
    }

    private static void closeFailedDownload(@NotNull Download download, @NotNull Exception failure) {
        try {
            download.close();
        } catch (DBException e) {
            failure.addSuppressed(e);
        }
    }

    public S3Client(@NotNull S3Connection connection, @Nullable S3Credentials credentials) {
        this.connection = connection;
        this.credentials = credentials;
    }

    @NotNull
    public List<String> listBuckets(@NotNull DBRProgressMonitor monitor) throws DBException {
        if (!connection.bucket().isEmpty()) {
            return List.of(connection.bucket());
        }
        JsonObject response = json(monitor, List.of("s3api", "list-buckets", "--bucket-region", connection.region()));
        List<String> buckets = new ArrayList<>();
        for (JsonElement element : response.getAsJsonArray("Buckets")) {
            buckets.add(element.getAsJsonObject().get("Name").getAsString());
        }
        buckets.sort(String::compareTo);
        return buckets;
    }

    @NotNull
    public Page listObjects(
        @NotNull DBRProgressMonitor monitor,
        @NotNull String bucket,
        @NotNull String prefix,
        @NotNull String continuationToken
    ) throws DBException {
        return listObjects(monitor, bucket, prefix, continuationToken, false);
    }

    @NotNull
    public Page listRecursive(
        @NotNull DBRProgressMonitor monitor, @NotNull String bucket, @NotNull String prefix, @NotNull String token
    ) throws DBException {
        return listObjects(monitor, bucket, prefix, token, true);
    }

    public long countFiles(@NotNull DBRProgressMonitor monitor, @NotNull String bucket, @NotNull String prefix) throws DBException {
        long count = 0;
        String token = "";
        Set<String> seen = new HashSet<>();
        do {
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            Page page = listRecursive(monitor, bucket, prefix, token);
            for (Entry entry : page.entries()) {
                if (!entry.directory()) {
                    if (count == Long.MAX_VALUE) {
                        throw new DBException("S3 file count exceeds the supported range");
                    }
                    count++;
                }
            }
            token = page.continuationToken();
            if (!token.isEmpty() && !seen.add(token)) {
                throw new DBException("S3 repeated a continuation token");
            }
        } while (!token.isEmpty());
        return count;
    }

    @NotNull
    private Page listObjects(
        @NotNull DBRProgressMonitor monitor, @NotNull String bucket, @NotNull String prefix,
        @NotNull String continuationToken, boolean recursive
    ) throws DBException {
        List<String> args = new ArrayList<>(List.of(
            "s3api", "list-objects-v2", "--bucket", bucket, "--prefix", prefix,
            "--encoding-type", "url", "--max-keys", "1000", "--no-paginate"
        ));
        if (!recursive) {
            args.addAll(List.of("--delimiter", "/"));
        }
        if (!continuationToken.isEmpty()) {
            args.addAll(List.of("--continuation-token", continuationToken));
        }
        JsonObject response = json(monitor, args);
        List<Entry> entries = new ArrayList<>();
        if (response.has("CommonPrefixes")) {
            for (JsonElement element : response.getAsJsonArray("CommonPrefixes")) {
                entries.add(new Entry(decode(element.getAsJsonObject().get("Prefix").getAsString()), true, 0));
            }
        }
        if (response.has("Contents")) {
            for (JsonElement element : response.getAsJsonArray("Contents")) {
                JsonObject item = element.getAsJsonObject();
                String key = decode(item.get("Key").getAsString());
                if ((!key.equals(prefix) || recursive && !key.endsWith("/")) && (recursive || !key.endsWith("/"))) {
                    entries.add(new Entry(key, key.endsWith("/"), item.get("Size").getAsLong()));
                }
            }
        }
        entries.sort(Comparator.comparing(Entry::directory).reversed().thenComparing(Entry::key));
        String token = response.has("NextContinuationToken") ? response.get("NextContinuationToken").getAsString() : "";
        if (response.has("IsTruncated") && response.get("IsTruncated").getAsBoolean() && token.isEmpty()) {
            throw new DBException("S3 returned an incomplete listing without a continuation token");
        }
        return new Page(List.copyOf(entries), token);
    }

    public void downloadTo(
        @NotNull DBRProgressMonitor monitor, @NotNull String bucket, @NotNull String key,
        @NotNull Path destination, boolean replace
    ) throws DBException {
        ObjectInfo info = objectInfo(monitor, bucket, key);
        Path partial;
        try {
            partial = Files.createTempFile(destination.toAbsolutePath().getParent(), ".dbeaver-s3-", ".part");
        } catch (IOException e) {
            throw new DBException("Cannot create the download file", e);
        }
        try (Download temporary = new Download(partial, info)) {
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            if (info.size() != 0) {
                execute(monitor, List.of("s3api", "get-object", "--bucket", bucket, "--key", key,
                    "--if-match", info.etag(), "--range", "bytes=0-" + (info.size() - 1), partial.toString()), Duration.ofHours(2));
            }
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            if (Files.size(partial) != info.size()) {
                throw new DBException("S3 download is incomplete. The destination was not replaced.");
            }
            if (replace) {
                Files.move(partial, destination, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.move(partial, destination);
            }
        } catch (IOException e) {
            throw new DBException("Cannot save the downloaded S3 file", e);
        }
    }

    @NotNull
    public S3Credentials resolveCredentials(@NotNull DBRProgressMonitor monitor) throws DBException {
        if (!connection.useProfile()) {
            if (credentials == null) {
                throw new DBException("AWS credentials are missing");
            }
            return credentials;
        }
        JsonObject response = json(monitor, List.of("configure", "export-credentials", "--format", "process"));
        try {
            return new S3Credentials(
                response.get("AccessKeyId").getAsString(),
                response.get("SecretAccessKey").getAsString(),
                response.has("SessionToken") ? response.get("SessionToken").getAsString() : ""
            );
        } catch (IllegalArgumentException | IllegalStateException | NullPointerException e) {
            throw new DBException("AWS CLI did not return valid credentials");
        }
    }

    public void login(@NotNull DBRProgressMonitor monitor) throws DBException {
        if (!connection.useProfile()) {
            throw new DBException("SSO login requires an AWS profile");
        }
        execute(monitor, List.of("sso", "login"), Duration.ofMinutes(5));
    }

    @NotNull
    public static List<String> listProfiles(@NotNull DBRProgressMonitor monitor) throws DBException {
        S3Connection connection = new S3Connection("profiles", "Profiles", "eu-west-1", "default", "", true);
        String output = new S3Client(connection, null).execute(monitor, List.of("configure", "list-profiles"), Duration.ofSeconds(30));
        return output.lines().map(String::trim).filter(line -> !line.isEmpty()).distinct().sorted().toList();
    }

    @NotNull
    private JsonObject json(@NotNull DBRProgressMonitor monitor, @NotNull List<String> args) throws DBException {
        String output = execute(monitor, args, Duration.ofMinutes(2));
        try {
            return JsonParser.parseString(output).getAsJsonObject();
        } catch (JsonParseException | IllegalStateException e) {
            throw new DBException("AWS CLI returned an invalid JSON response");
        }
    }

    @NotNull
    protected String execute(
        @NotNull DBRProgressMonitor monitor,
        @NotNull List<String> arguments,
        @NotNull Duration timeout
    ) throws DBException {
        if (connection.sso() == null) {
            return executeWithConfig(monitor, arguments, timeout, null);
        }
        try (S3SsoConfig config = S3SsoConfig.create(connection)) {
            return executeWithConfig(monitor, arguments, timeout, config.path());
        }
    }

    @NotNull
    private String executeWithConfig(
        @NotNull DBRProgressMonitor monitor,
        @NotNull List<String> arguments,
        @NotNull Duration timeout,
        @Nullable Path config
    ) throws DBException {
        List<String> command = new ArrayList<>();
        command.add(findExecutable());
        command.addAll(arguments);
        command.addAll(List.of("--region", connection.region(), "--output", "json", "--no-cli-pager",
            "--cli-connect-timeout", "10", "--cli-read-timeout", "30"));
        if (connection.useProfile() && !arguments.equals(List.of("configure", "list-profiles"))) {
            command.addAll(List.of("--profile", connection.cliProfile()));
        }
        if (arguments.getFirst().equals("s3api")) {
            command.addAll(List.of("--endpoint-url", connection.endpoint()));
        }
        ProcessBuilder builder = new ProcessBuilder(command);
        prepareEnvironment(builder.environment());
        if (config != null) {
            builder.environment().put("AWS_CONFIG_FILE", config.toString());
            builder.environment().put("AWS_SHARED_CREDENTIALS_FILE", config.toString());
        }
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new DBException("Cannot start AWS CLI v2. Install it and add aws to PATH", e);
        }
        CompletableFuture<byte[]> stdout = readOutput(process.getInputStream(), process);
        CompletableFuture<byte[]> stderr = readOutput(process.getErrorStream(), process);
        monitor.startBlock((cancelMonitor, thread) -> process.destroyForcibly(), "Amazon S3");
        try {
            long deadline = System.nanoTime() + timeout.toNanos();
            while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (monitor.isCanceled()) {
                    throw new OperationCanceledException();
                }
                if (System.nanoTime() >= deadline) {
                    throw new DBException("AWS CLI operation timed out");
                }
            }
            if (monitor.isCanceled()) {
                throw new OperationCanceledException();
            }
            String output = new String(stdout.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8);
            String error = new String(stderr.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8);
            if (process.exitValue() != 0) {
                // Never include CLI output: credential processes may return secrets even on failure.
                Matcher code = ERROR_CODE.matcher(error);
                throw new DBException(code.find()
                    ? "AWS CLI: " + code.group(1) + ". Check permissions, region and credentials."
                    : "AWS CLI failed. Check your profile and credentials; for SSO use Sign in with SSO.");
            }
            return output;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OperationCanceledException();
        } catch (ExecutionException | TimeoutException e) {
            throw new DBException("Cannot read AWS CLI response");
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            monitor.endBlock();
        }
    }

    protected void prepareEnvironment(@NotNull Map<String, String> environment) throws DBException {
        for (String key : List.of("AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_SESSION_TOKEN",
            "AWS_SECURITY_TOKEN", "AWS_PROFILE", "AWS_DEFAULT_PROFILE", "AWS_ENDPOINT_URL", "AWS_ENDPOINT_URL_S3")) {
            environment.remove(key);
        }
        environment.put("AWS_PAGER", "");
        environment.put("AWS_CLI_AUTO_PROMPT", "off");
        environment.put("AWS_IGNORE_CONFIGURED_ENDPOINT_URLS", "true");
        environment.put("AWS_DEFAULT_REGION", connection.region());
        if (!connection.useProfile()) {
            if (credentials == null) {
                throw new DBException("AWS credentials are missing");
            }
            environment.put("AWS_ACCESS_KEY_ID", credentials.accessKey());
            environment.put("AWS_SECRET_ACCESS_KEY", credentials.secretKey());
            if (!credentials.sessionToken().isEmpty()) {
                environment.put("AWS_SESSION_TOKEN", credentials.sessionToken());
            }
        }
    }

    @NotNull
    private static CompletableFuture<byte[]> readOutput(@NotNull InputStream input, @NotNull Process process) {
        CompletableFuture<byte[]> future = new CompletableFuture<>();
        Thread.startVirtualThread(() -> {
            try (input) {
                byte[] bytes = input.readNBytes(MAX_OUTPUT + 1);
                if (bytes.length > MAX_OUTPUT) {
                    process.destroyForcibly();
                    throw new IOException("AWS CLI response is too large");
                }
                future.complete(bytes);
            } catch (IOException e) {
                future.completeExceptionally(e);
            }
        });
        return future;
    }

    @NotNull
    private static String findExecutable() {
        String programFiles = System.getenv("ProgramFiles");
        if (programFiles != null) {
            Path executable = Path.of(programFiles, "Amazon", "AWSCLIV2", "aws.exe");
            if (Files.isRegularFile(executable)) {
                return executable.toString();
            }
        }
        return "aws";
    }

    @NotNull
    private static String decode(@NotNull String value) {
        return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
    }
}
