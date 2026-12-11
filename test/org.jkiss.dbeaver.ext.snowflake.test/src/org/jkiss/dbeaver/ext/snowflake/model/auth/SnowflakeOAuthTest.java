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
package org.jkiss.dbeaver.ext.snowflake.model.auth;

import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.ext.snowflake.SnowflakeConstants;
import org.jkiss.dbeaver.model.DBPDataSource;
import org.jkiss.dbeaver.model.DBPDataSourceContainer;
import org.jkiss.dbeaver.model.connection.DBPConnectionConfiguration;
import org.jkiss.dbeaver.model.connection.DBPDriver;
import org.jkiss.dbeaver.model.runtime.VoidProgressMonitor;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SnowflakeOAuthTest {
    @Test
    void passwordGrantEncodesFormAndParsesJson() throws Exception {
        TestConnection connection = new TestConnection(200, "{\"access_token\":\"abc\\u002b123\"}");
        String token = SnowflakeOAuthTokenClient.passwordGrant(
            "https://idp.example/token", "client id", "s&secret", "a@example.com", "p+ word%=",
            "scope-one scope-two", uri -> connection);

        assertEquals("abc+123", token);
        assertEquals(
            "grant_type=password&client_id=client%20id&client_secret=s%26secret&username=a%40example.com"
                + "&password=p%2B%20word%25%3D&scope=scope-one%20scope-two",
            connection.output.toString(StandardCharsets.UTF_8));
        assertFalse(connection.getInstanceFollowRedirects());
    }

    @Test
    void passwordGrantUsesFormSettingsWithoutDriverProperties() throws Exception {
        DBPConnectionConfiguration configuration = new DBPConnectionConfiguration();
        configuration.setUserName("database-user");
        configuration.setAuthProperty(SnowflakeConstants.PROP_AUTHENTICATOR, SnowflakeOAuthSettings.AUTHENTICATOR);
        configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_ENDPOINT, "https://idp.example/token");
        configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_CLIENT_ID, "client");
        configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_GRANT, SnowflakeOAuthSettings.GRANT_PASSWORD);
        configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_USERNAME, "oauth-user");
        configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_SCOPE, "scope-one scope-two");
        configuration.setAuthProperty(SnowflakeOAuthSettings.PROP_CLIENT_SECRET, "client-secret");
        configuration.setAuthProperty(SnowflakeOAuthSettings.PROP_PASSWORD, "p+ word%=");
        DBPDataSourceContainer container = mock(DBPDataSourceContainer.class);
        when(container.getDriver()).thenReturn(mock(DBPDriver.class));
        SnowflakeAuthModelSnowflake<AuthModelSnowflakeCredentials> model = spy(new SnowflakeAuthModelSnowflake<>());
        AuthModelSnowflakeCredentials credentials = model.loadCredentials(container, configuration);
        Properties properties = new Properties();

        doReturn("test-token").when(model).requestOAuthToken(
            "https://idp.example/token", "client", "client-secret", "oauth-user", "p+ word%=", "scope-one scope-two");

        model.initAuthentication(new VoidProgressMonitor(), mock(DBPDataSource.class), credentials, configuration, properties);

        verify(model).requestOAuthToken(
            "https://idp.example/token", "client", "client-secret", "oauth-user", "p+ word%=", "scope-one scope-two");

        assertTrue(configuration.getProperties().isEmpty());
        assertEquals("oauth", properties.getProperty("authenticator"));
        assertEquals("test-token", properties.getProperty("token"));
        assertEquals("database-user", properties.getProperty("user"));
        assertFalse(properties.containsKey("password"));
        assertFalse(properties.containsKey("oauth.password"));
        assertFalse(properties.containsKey("oauthClientSecret"));
    }

    @Test
    void tokenErrorsDoNotExposeResponseBody() throws Exception {
        TestConnection connection = new TestConnection(401, "{\"error\":\"sensitive\"}");
        DBException exception = assertThrows(DBException.class, () -> SnowflakeOAuthTokenClient.passwordGrant(
            "https://idp.example/token", "client", "secret", "user", "password", "scope", uri -> connection));
        assertTrue(exception.getMessage().contains("401"));
        assertFalse(exception.getMessage().contains("sensitive"));
        assertThrows(DBException.class, () -> SnowflakeOAuthTokenClient.parseToken("{\"access_token\":null}"));
        assertThrows(DBException.class, () -> SnowflakeOAuthTokenClient.parseToken("not json"));
        assertThrows(DBException.class, () -> SnowflakeOAuthTokenClient.validateEndpoint("http://idp.example/token"));
        assertThrows(DBException.class, () -> SnowflakeOAuthTokenClient.validateEndpoint("https://user:secret@idp.example/token"));
    }

    @Test
    void tokenErrorsExposeOnlyRecognizedOAuthCodes() throws Exception {
        for (String code : new String[] { "invalid_client", "invalid_grant", "invalid_scope" }) {
            TestConnection connection = new TestConnection(
                400, "{\"error\":\"" + code + "\",\"error_description\":\"sensitive\",\"access_token\":\"secret-token\"}");
            DBException exception = assertThrows(DBException.class, () -> SnowflakeOAuthTokenClient.passwordGrant(
                "https://idp.example/token", "client", "secret", "user", "password", "scope", uri -> connection));

            assertTrue(exception.getMessage().contains("HTTP 400 (" + code + ")"));
            assertFalse(exception.getMessage().contains("sensitive"));
            assertFalse(exception.getMessage().contains("secret-token"));
        }
    }

    @Test
    void tokenErrorsPreserveHttpStatusForUnexpectedResponses() throws Exception {
        for (String response : new String[] {
            "not JSON", "{\"error\":{\"secret\":\"sensitive\"}}", "{\"error\":\"sensitive\"}", "x".repeat(1024 * 1024 + 1)
        }) {
            TestConnection connection = new TestConnection(400, response);
            DBException exception = assertThrows(DBException.class, () -> SnowflakeOAuthTokenClient.passwordGrant(
                "https://idp.example/token", "client", "secret", "user", "password", "scope", uri -> connection));

            assertEquals("OAuth token endpoint returned HTTP 400", exception.getMessage());
        }
    }

    @Test
    void legacySettingsAndExplicitEmptyValues() {
        DBPConnectionConfiguration configuration = new DBPConnectionConfiguration();
        configuration.getProperties().put("oauthTokenEndpoint", "https://idp.example/token");
        configuration.getProperties().put("oauth.client.secret", "legacy");
        assertEquals("https://idp.example/token", SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_ENDPOINT));
        assertEquals("legacy", SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_CLIENT_SECRET));
        configuration.setAuthProperty(SnowflakeOAuthSettings.PROP_CLIENT_SECRET, "");
        assertEquals("", SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_CLIENT_SECRET));
        SnowflakeOAuthSettings.removeLegacySecrets(configuration);
        assertFalse(configuration.getProperties().containsKey("oauth.client.secret"));
        assertEquals("https://idp.example/token", SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_ENDPOINT));
    }

    @Test
    void clientCredentialsUseDriverPropertiesAndRemoveLegacySecrets() throws Exception {
        DBPConnectionConfiguration configuration = new DBPConnectionConfiguration();
        configuration.setAuthProperty(SnowflakeConstants.PROP_AUTHENTICATOR, SnowflakeOAuthSettings.AUTHENTICATOR);
        configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_ENDPOINT, "https://idp.example/token");
        configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_CLIENT_ID, "client");
        configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_GRANT, SnowflakeOAuthSettings.GRANT_CLIENT_CREDENTIALS);
        AuthModelSnowflakeCredentials credentials = new AuthModelSnowflakeCredentials();
        credentials.setUserName("snowflake-user");
        credentials.setOauthClientSecret("secret");
        Properties properties = new Properties();
        properties.put("oauth.password", "old-password");
        properties.put("PASSWORD", "old-db-password");
        properties.put("TOKEN", "old-token");
        new SnowflakeAuthModelSnowflake<>().initAuthentication(
            new VoidProgressMonitor(), mock(DBPDataSource.class), credentials, configuration, properties);
        assertEquals("oauth_client_credentials", properties.getProperty("authenticator"));
        assertEquals("secret", properties.getProperty("oauthClientSecret"));
        assertEquals("https://idp.example/token", properties.getProperty("oauthTokenRequestUrl"));
        assertEquals("snowflake-user", properties.getProperty("user"));
        assertFalse(properties.containsKey("oauth.password"));
        assertFalse(properties.containsKey("PASSWORD"));
        assertFalse(properties.containsKey("TOKEN"));
    }

    private static class TestConnection extends HttpURLConnection {
        private final ByteArrayOutputStream output = new ByteArrayOutputStream();
        private final byte[] response;
        private final int status;

        TestConnection(int status, String response) throws Exception {
            super(URI.create("https://idp.example/token").toURL());
            this.status = status;
            this.response = response.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public OutputStream getOutputStream() {
            return output;
        }

        @Override
        public int getResponseCode() {
            return status;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(response);
        }

        @Override
        public InputStream getErrorStream() {
            return status >= 400 ? new ByteArrayInputStream(response) : null;
        }

        @Override
        public void disconnect() {
        }

        @Override
        public boolean usingProxy() {
            return false;
        }

        @Override
        public void connect() {
        }
    }
}
