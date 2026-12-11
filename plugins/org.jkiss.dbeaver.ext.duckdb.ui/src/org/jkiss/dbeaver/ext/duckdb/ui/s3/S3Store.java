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
package org.jkiss.dbeaver.ext.duckdb.ui.s3;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Connection;
import org.jkiss.dbeaver.ext.duckdb.s3.S3CredentialStore;
import org.jkiss.dbeaver.ext.duckdb.s3.S3Credentials;
import org.jkiss.dbeaver.model.impl.app.SecurePreferencesSecretController;
import org.jkiss.dbeaver.model.security.DBSecurityUtils;
import org.jkiss.dbeaver.runtime.DBWorkbench;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class S3Store {
    private static final String PREFERENCE = "s3.browser.connections";
    private static final String SECRET_PREFIX = "s3-browser-";
    private static final Gson GSON = new Gson();

    private S3Store() {
    }

    @NotNull
    static List<S3Connection> load() throws DBException {
        String json = DBWorkbench.getPlatform().getPreferenceStore().getString(PREFERENCE);
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            S3Connection[] connections = GSON.fromJson(json, S3Connection[].class);
            if (connections == null || Arrays.stream(connections).anyMatch(connection -> connection == null)) {
                throw new DBException("Invalid saved S3 browser connections");
            }
            return List.of(connections);
        } catch (JsonParseException e) {
            throw new DBException("Cannot load saved S3 browser connections", e);
        }
    }

    @Nullable
    static S3Credentials credentials(@NotNull S3Connection connection) throws DBException {
        if (connection.useProfile()) {
            return null;
        }
        S3CredentialStore controller = secretController();
        String key = SECRET_PREFIX + connection.id();
        String value = controller.getPrivateSecretValue(key);
        if (value == null) {
            try {
                value = SecurePreferencesSecretController.createWithoutEquinoxPrompts(
                    SecurePreferencesSecretController.SECRET_PREFS_ROOT, nativeProvider()
                ).getPrivateSecretValue(key);
            } catch (RuntimeException e) {
                throw new DBException("Cannot decrypt previously saved S3 credentials. Edit the S3 connection to enter them again.", e);
            }
            if (value != null) {
                controller.setPrivateSecretValue(key, value);
                controller.flushChanges();
            }
        }
        if (value == null) {
            throw new DBException("Saved S3 credentials are missing. Edit the S3 connection.");
        }
        try {
            S3Credentials credentials = GSON.fromJson(value, S3Credentials.class);
            if (credentials == null) {
                throw new DBException("Saved S3 credentials are invalid");
            }
            return credentials;
        } catch (JsonParseException e) {
            throw new DBException("Cannot read saved S3 credentials");
        }
    }

    static void save(@NotNull S3Connection connection, @Nullable S3Credentials credentials) throws DBException {
        List<S3Connection> connections = new ArrayList<>(load());
        S3Connection previous = connections.stream().filter(item -> item.id().equals(connection.id())).findFirst().orElse(null);
        if (!connection.useProfile() && credentials == null) {
            throw new DBException("AWS access key and secret key are required");
        }
        if (!connection.useProfile() || previous != null && !previous.useProfile()) {
            S3CredentialStore controller = secretController();
            String key = SECRET_PREFIX + connection.id();
            String oldSecret = controller.getPrivateSecretValue(key);
            try {
                controller.setPrivateSecretValue(key, connection.useProfile() ? null : GSON.toJson(credentials));
                if (!connection.useProfile() && !controller.isPrivateSecretEncrypted(key)) {
                    throw new DBException("AWS credentials were not encrypted; saving was cancelled");
                }
                controller.flushChanges();
                connections.removeIf(item -> item.id().equals(connection.id()));
                connections.add(connection);
                persist(connections);
            } catch (DBException e) {
                restoreSecret(controller, key, oldSecret, e);
                throw e;
            }
        } else {
            connections.removeIf(item -> item.id().equals(connection.id()));
            connections.add(connection);
            persist(connections);
        }
    }

    static void delete(@NotNull S3Connection connection) throws DBException {
        List<S3Connection> connections = new ArrayList<>(load());
        if (!connection.useProfile()) {
            S3CredentialStore controller = secretController();
            String key = SECRET_PREFIX + connection.id();
            String oldSecret = controller.getPrivateSecretValue(key);
            try {
                controller.setPrivateSecretValue(key, null);
                controller.flushChanges();
                connections.removeIf(item -> item.id().equals(connection.id()));
                persist(connections);
            } catch (DBException e) {
                restoreSecret(controller, key, oldSecret, e);
                throw e;
            }
        } else {
            connections.removeIf(item -> item.id().equals(connection.id()));
            persist(connections);
        }
    }

    private static void persist(@NotNull List<S3Connection> connections) throws DBException {
        var preferences = DBWorkbench.getPlatform().getPreferenceStore();
        String oldValue = preferences.getString(PREFERENCE);
        preferences.setValue(PREFERENCE, GSON.toJson(connections));
        try {
            preferences.save();
        } catch (IOException e) {
            preferences.setValue(PREFERENCE, oldValue);
            throw new DBException("Cannot save S3 browser connections", e);
        }
    }

    private static void restoreSecret(
        @NotNull S3CredentialStore controller,
        @NotNull String key,
        @Nullable String value,
        @NotNull DBException failure
    ) {
        try {
            controller.setPrivateSecretValue(key, value);
            controller.flushChanges();
        } catch (DBException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    @NotNull
    private static S3CredentialStore secretController() throws DBException {
        return S3CredentialStore.open(
            DBWorkbench.getPlatform().getWorkspace().getMetadataFolder()
                .resolve(".plugins").resolve("org.jkiss.dbeaver.ext.duckdb").resolve("s3-secure-storage"),
            nativeProvider()
        );
    }

    @NotNull
    private static String nativeProvider() throws DBException {
        String provider = DBSecurityUtils.findNativeOSProvider();
        if (provider == null) {
            throw new DBException("Native encrypted secret storage is unavailable. Use an AWS profile instead.");
        }
        return provider;
    }
}
