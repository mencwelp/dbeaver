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
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.security.DBSecurityUtils;
import org.jkiss.junit.DBeaverUnitTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

public class S3CredentialStoreTest extends DBeaverUnitTest {
    @Test
    void reportsUncheckedNativeWriteFailuresWithoutFallingBackToPlaintext() throws Exception {
        ISecurePreferences preferences = mock(ISecurePreferences.class);
        RuntimeException nativeFailure = new IllegalStateException("Native encryption is unavailable");
        doThrow(nativeFailure).when(preferences).put("test-key", "fake-secret", true);
        S3CredentialStore store = new S3CredentialStore(preferences);

        DBException exception = assertThrows(DBException.class, () -> store.setPrivateSecretValue("test-key", "fake-secret"));

        assertSame(nativeFailure, exception.getCause());
        verify(preferences, never()).put(anyString(), anyString(), eq(false));
    }

    @Test
    void reportsUncheckedNativeDecryptionFailureAsCheckedDatabaseError() throws Exception {
        ISecurePreferences preferences = mock(ISecurePreferences.class);
        RuntimeException nativeFailure = new IllegalStateException("Native decryption is unavailable");
        when(preferences.get("test-key", null)).thenThrow(nativeFailure);

        DBException exception = assertThrows(DBException.class,
            () -> new S3CredentialStore(preferences).getPrivateSecretValue("test-key"));

        assertSame(nativeFailure, exception.getCause());
    }

    @Test
    void removesUnencryptedValuesAndReportsFailure() throws Exception {
        ISecurePreferences preferences = mock(ISecurePreferences.class);

        assertThrows(DBException.class, () -> new S3CredentialStore(preferences).setPrivateSecretValue("test-key", "fake-secret"));

        verify(preferences).put("test-key", "fake-secret", true);
        verify(preferences).remove("test-key");
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void roundTripsThroughIndependentWindowsEncryptedStore(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("s3-test-secure-storage");
        String provider = DBSecurityUtils.findNativeOSProvider();
        assertNotNull(provider, "The Windows native encryption provider must be available");
        S3CredentialStore store = S3CredentialStore.open(file, provider);

        store.setPrivateSecretValue("test-key", "fake-s3-credential-for-encryption-test");
        store.flushChanges();

        assertTrue(store.isPrivateSecretEncrypted("test-key"));
        assertFalse(Files.readString(file).contains("fake-s3-credential-for-encryption-test"));
        Path persistedCopy = directory.resolve("s3-test-reopened-storage");
        Files.copy(file, persistedCopy);
        assertEquals("fake-s3-credential-for-encryption-test",
            S3CredentialStore.open(persistedCopy, provider).getPrivateSecretValue("test-key"));

        store.setPrivateSecretValue("test-key", null);
        store.flushChanges();
        assertNull(store.getPrivateSecretValue("test-key"));
    }
}
