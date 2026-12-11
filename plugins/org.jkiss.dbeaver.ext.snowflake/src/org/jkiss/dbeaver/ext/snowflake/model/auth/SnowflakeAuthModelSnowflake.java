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

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.ext.snowflake.SnowflakeConstants;
import org.jkiss.dbeaver.model.DBConstants;
import org.jkiss.dbeaver.model.DBPDataSource;
import org.jkiss.dbeaver.model.DBPDataSourceContainer;
import org.jkiss.dbeaver.model.connection.DBPConnectionConfiguration;
import org.jkiss.dbeaver.model.impl.auth.AuthModelDatabaseNative;
import org.jkiss.dbeaver.model.impl.auth.AuthModelDatabaseNativeCredentials;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.utils.CommonUtils;

import java.util.Properties;

/**
 * Snowflake database native auth model.
 */
public class SnowflakeAuthModelSnowflake<CREDENTIALS extends AuthModelSnowflakeCredentials>
    extends AuthModelDatabaseNative<CREDENTIALS> {

    public static final String ID = "snowflake_snowflake";

    @NotNull
    @Override
    public CREDENTIALS createCredentials() {
        return (CREDENTIALS) new AuthModelSnowflakeCredentials();
    }

    @Override
    public Object initAuthentication(
        @NotNull DBRProgressMonitor monitor,
        @NotNull DBPDataSource dataSource,
        @NotNull CREDENTIALS credentials,
        @NotNull DBPConnectionConfiguration configuration,
        @NotNull Properties connProperties
    ) throws DBException {
        String configuredAuthenticator = getAuthenticator(dataSource, credentials, configuration);
        if (SnowflakeOAuthSettings.isEnabled(configuredAuthenticator)) {
            return initOAuthAuthentication(credentials, configuration, connProperties);
        }
        if (connProperties.getProperty(SnowflakeConstants.PROP_AUTHENTICATOR) == null) {
            // If "authenticator" is already set by user then do not change it
            String authenticator = getAuthenticator(dataSource, credentials, configuration);
            if (!CommonUtils.isEmpty(authenticator)) {
                connProperties.put(SnowflakeConstants.PROP_AUTHENTICATOR, authenticator);
            }
        }
        String roleName = configuration.getAuthProperty(SnowflakeConstants.PROP_AUTH_ROLE);
        if (!CommonUtils.isEmpty(roleName)) {
            connProperties.put("role", roleName);
        }

        return super.initAuthentication(monitor, dataSource, credentials, configuration, connProperties);
    }

    @NotNull
    @Override
    public CREDENTIALS loadCredentials(@NotNull DBPDataSourceContainer dataSource, @NotNull DBPConnectionConfiguration configuration) {
        CREDENTIALS credentials = super.loadCredentials(dataSource, configuration);
        credentials.setRole(configuration.getAuthProperty(SnowflakeConstants.PROP_AUTH_ROLE));
        credentials.setOauthClientSecret(SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_CLIENT_SECRET));
        credentials.setOauthPassword(SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_PASSWORD));
        return credentials;
    }

    @Override
    public void saveCredentials(@NotNull DBPDataSourceContainer dataSource, @NotNull DBPConnectionConfiguration configuration, @NotNull CREDENTIALS credentials) {
        configuration.setAuthProperty(SnowflakeConstants.PROP_AUTH_ROLE, credentials.getRole());
        configuration.setAuthProperty(SnowflakeOAuthSettings.PROP_CLIENT_SECRET, credentials.getOauthClientSecret());
        configuration.setAuthProperty(SnowflakeOAuthSettings.PROP_PASSWORD, credentials.getOauthPassword());
        super.saveCredentials(dataSource, configuration, credentials);
    }

    @Override
    public void endAuthentication(
        @NotNull DBPDataSourceContainer dataSource,
        @NotNull DBPConnectionConfiguration configuration,
        @NotNull Properties connProperties
    ) {
        if (SnowflakeOAuthSettings.isEnabled(getConfiguredAuthenticator(configuration))) {
            connProperties.remove("token");
            connProperties.remove("oauthClientSecret");
        }
        super.endAuthentication(dataSource, configuration, connProperties);
    }

    @NotNull
    private CREDENTIALS initOAuthAuthentication(
        @NotNull CREDENTIALS credentials,
        @NotNull DBPConnectionConfiguration configuration,
        @NotNull Properties properties
    ) throws DBException {
        String endpoint = requiredSetting(SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_ENDPOINT), "token endpoint");
        String clientId = requiredSetting(SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_CLIENT_ID), "client ID");
        SnowflakeOAuthTokenClient.validateEndpoint(endpoint);
        String grant = SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_GRANT);
        if (CommonUtils.isEmpty(grant)) {
            grant = SnowflakeOAuthSettings.GRANT_PASSWORD;
        }
        String scope = SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_SCOPE);
        if (CommonUtils.isEmpty(scope)) {
            scope = SnowflakeOAuthSettings.DEFAULT_SCOPE;
        }
        String username = credentials.getUserName();
        if (CommonUtils.isEmpty(username)) {
            username = SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_USERNAME);
        }
        SnowflakeOAuthSettings.removeLegacyDriverProperties(properties);
        properties.keySet().removeIf(key -> key instanceof String name && (
            "password".equalsIgnoreCase(name)
                || "authenticator".equalsIgnoreCase(name)
                || "token".equalsIgnoreCase(name)
                || "token_file_path".equalsIgnoreCase(name)
                || "oauthClientId".equalsIgnoreCase(name)
                || "oauthClientSecret".equalsIgnoreCase(name)
                || "oauthTokenRequestUrl".equalsIgnoreCase(name)
                || "oauthScope".equalsIgnoreCase(name)));
        if (!CommonUtils.isEmpty(username)) {
            properties.put(DBConstants.DATA_SOURCE_PROPERTY_USER, username);
        }
        String role = configuration.getAuthProperty(SnowflakeConstants.PROP_AUTH_ROLE);
        if (!CommonUtils.isEmpty(role)) {
            properties.put("role", role);
        }
        if (SnowflakeOAuthSettings.GRANT_PASSWORD.equals(grant)) {
            String oauthUsername = SnowflakeOAuthSettings.getValue(configuration, SnowflakeOAuthSettings.PROP_USERNAME);
            if (CommonUtils.isEmpty(oauthUsername)) {
                oauthUsername = username;
            }
            oauthUsername = requiredSetting(oauthUsername, "OAuth username");
            String password = requiredSetting(credentials.getOauthPassword(), "OAuth password");
            String secret = CommonUtils.notEmpty(credentials.getOauthClientSecret());
            String token = requestOAuthToken(endpoint, clientId, secret, oauthUsername, password, scope);
            properties.put(SnowflakeConstants.PROP_AUTHENTICATOR, "oauth");
            properties.put("token", token);
        } else if (SnowflakeOAuthSettings.GRANT_CLIENT_CREDENTIALS.equals(grant)) {
            String secret = requiredSetting(credentials.getOauthClientSecret(), "OAuth client secret");
            properties.put(SnowflakeConstants.PROP_AUTHENTICATOR, "oauth_client_credentials");
            properties.put("oauthTokenRequestUrl", endpoint);
            properties.put("oauthClientId", clientId);
            properties.put("oauthClientSecret", secret);
            properties.put("oauthScope", scope);
        } else {
            throw new DBException("Unsupported Snowflake OAuth grant type: " + grant);
        }
        return credentials;
    }

    @NotNull
    protected String requestOAuthToken(
        @NotNull String endpoint,
        @NotNull String clientId,
        @NotNull String clientSecret,
        @NotNull String username,
        @NotNull String password,
        @NotNull String scope
    ) throws DBException {
        return SnowflakeOAuthTokenClient.passwordGrant(endpoint, clientId, clientSecret, username, password, scope);
    }

    @NotNull
    private static String requiredSetting(@Nullable String value, @NotNull String name) throws DBException {
        if (CommonUtils.isEmptyTrimmed(value)) {
            throw new DBException("Missing Snowflake OAuth " + name);
        }
        return value;
    }

    @Nullable
    protected String getAuthenticator(
        @NotNull DBPDataSource dataSource,
        @NotNull AuthModelDatabaseNativeCredentials credentials,
        @NotNull DBPConnectionConfiguration configuration
    ) {
        return getConfiguredAuthenticator(configuration);
    }

    @Nullable
    private static String getConfiguredAuthenticator(@NotNull DBPConnectionConfiguration configuration) {
        String authenticator = configuration.getAuthProperty(SnowflakeConstants.PROP_AUTHENTICATOR);
        if (CommonUtils.isEmpty(authenticator)) {
            authenticator = configuration.getProviderProperty(SnowflakeConstants.PROP_AUTHENTICATOR);
        }
        return authenticator;
    }

}
