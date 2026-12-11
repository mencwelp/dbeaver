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

import com.google.gson.Gson;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.runtime.VoidProgressMonitor;
import org.jkiss.junit.DBeaverUnitTest;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class S3ManagedSsoTest extends DBeaverUnitTest {
    private static final Gson GSON = new Gson();

    @Test
    void previousConnectionsRemainReadableAndManagedSsoRoundTrips() {
        var old = GSON.fromJson("""
            {"id":"old","name":"Old","region":"eu-west-1","profile":"company","bucket":"","useProfile":true}
            """, S3Connection.class);
        assertNull(old.sso());
        assertEquals("company", old.cliProfile());

        var sso = new S3Connection.Sso("https://example.awsapps.com/start", "eu-central-1", "123456789012", "ReadOnly");
        var managed = new S3Connection("id", "SSO", "eu-west-1", "managed-sso", "", true, sso);
        assertEquals(managed, GSON.fromJson(GSON.toJson(managed), S3Connection.class));
        assertEquals(managed.cliProfile(), GSON.fromJson(GSON.toJson(managed), S3Connection.class).cliProfile());
        assertEquals(sso.sessionName(), new S3Connection.Sso(
            sso.startUrl(), sso.region(), "999999999999", "OtherRole").sessionName());
        assertNotEquals(sso.sessionName(), new S3Connection.Sso(
            "https://other.awsapps.com/start", sso.region(), sso.accountId(), sso.role()).sessionName());
    }

    @Test
    void rejectsInjectionAndIncompleteSsoSettings() {
        assertThrows(IllegalArgumentException.class, () -> settings("https://example.com/\n[profile evil]", "eu-west-1", "123456789012", "Role"));
        assertThrows(IllegalArgumentException.class, () -> settings("https://user@example.com/start", "eu-west-1", "123456789012", "Role"));
        assertThrows(IllegalArgumentException.class, () -> settings("http://example.com/start", "eu-west-1", "123456789012", "Role"));
        assertThrows(IllegalArgumentException.class, () -> settings("https://example.com/authorize?code=x", "eu-west-1", "123456789012", "Role"));
        assertThrows(IllegalArgumentException.class, () -> settings("https://example.com/start", "eu-west-1\nkey=x", "123456789012", "Role"));
        assertThrows(IllegalArgumentException.class, () -> settings("https://example.com/start", "eu-west-1", "123", "Role"));
        assertThrows(IllegalArgumentException.class, () -> settings("https://example.com/start", "eu-west-1", "123456789012", "Role\nkey=x"));
        var sso = settings("https://example.com/start", "eu-west-1", "123456789012", "Role");
        assertThrows(IllegalArgumentException.class,
            () -> new S3Connection("id", "SSO", "eu-west-1", "", "", false, sso));
    }

    @Test
    void managedProfileUsesExistingSsoLoginAndCredentialResolutionFlow() throws Exception {
        var sso = settings("https://example.awsapps.com/start", "eu-central-1", "123456789012", "ReadOnly");
        var connection = new S3Connection("id", "SSO", "eu-west-1", "managed-sso", "", true, sso);
        S3Client client = new S3Client(connection, null) {
            @Override
            @NotNull
            protected String execute(@NotNull DBRProgressMonitor monitor, @NotNull List<String> arguments, @NotNull Duration timeout) {
                if (arguments.equals(List.of("sso", "login"))) {
                    return "";
                }
                assertEquals(List.of("configure", "export-credentials", "--format", "process"), arguments);
                return """
                    {"AccessKeyId":"key","SecretAccessKey":"secret","SessionToken":"token"}
                    """;
            }
        };
        client.login(new VoidProgressMonitor());
        S3Credentials credentials = client.resolveCredentials(new VoidProgressMonitor());
        assertEquals("key", credentials.accessKey());
        assertEquals("token", credentials.sessionToken());
    }

    @NotNull
    private static S3Connection.Sso settings(String url, String region, String account, String role) {
        return new S3Connection.Sso(url, region, account, role);
    }
}
