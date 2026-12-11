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

import org.eclipse.equinox.security.storage.ISecurePreferences;
import org.eclipse.equinox.security.storage.SecurePreferencesFactory;
import org.eclipse.equinox.security.storage.StorageException;
import org.eclipse.equinox.security.storage.provider.IProviderHints;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

public final class S3CredentialStore {
    private final ISecurePreferences preferences;

    public S3CredentialStore(@NotNull ISecurePreferences preferences) {
        this.preferences = preferences;
    }

    @NotNull
    public static S3CredentialStore open(@NotNull Path file, @NotNull String provider) throws DBException {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            // A separate file has its own OS-protected master key; a node in the default file does not.
            ISecurePreferences root = SecurePreferencesFactory.open(file.toUri().toURL(), Map.of(
                IProviderHints.REQUIRED_MODULE_ID, provider,
                IProviderHints.PROMPT_USER, Boolean.FALSE
            ));
            return new S3CredentialStore(root.node("s3-browser"));
        } catch (IOException | RuntimeException e) {
            throw new DBException("Cannot open the encrypted S3 credential store", e);
        }
    }

    @Nullable
    public String getPrivateSecretValue(@NotNull String key) throws DBException {
        try {
            return preferences.get(key, null);
        } catch (StorageException | RuntimeException e) {
            throw new DBException("Cannot decrypt S3 credentials with the current operating-system account", e);
        }
    }

    public void setPrivateSecretValue(@NotNull String key, @Nullable String value) throws DBException {
        try {
            if (value == null) {
                preferences.remove(key);
            } else {
                preferences.put(key, value, true);
                if (!preferences.isEncrypted(key)) {
                    preferences.remove(key);
                    throw new DBException("S3 credentials were not encrypted; saving was cancelled");
                }
            }
        } catch (StorageException | RuntimeException e) {
            // Native password providers can throw unchecked errors instead of StorageException.
            throw new DBException("Cannot save S3 credentials using operating-system encryption", e);
        }
    }

    public boolean isPrivateSecretEncrypted(@NotNull String key) throws DBException {
        try {
            return preferences.isEncrypted(key);
        } catch (StorageException | RuntimeException e) {
            throw new DBException("Cannot verify S3 credential encryption", e);
        }
    }

    public void flushChanges() throws DBException {
        try {
            preferences.flush();
        } catch (IOException | RuntimeException e) {
            throw new DBException("Cannot persist the encrypted S3 credential store", e);
        }
    }
}
