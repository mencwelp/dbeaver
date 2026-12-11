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
import org.jkiss.dbeaver.model.connection.DBPConnectionConfiguration;
import org.jkiss.utils.CommonUtils;

import java.util.List;
import java.util.Properties;

public final class SnowflakeOAuthSettings {
    public static final String AUTHENTICATOR = "dbeaver_oauth2";
    public static final String GRANT_PASSWORD = "password";
    public static final String GRANT_CLIENT_CREDENTIALS = "client_credentials";
    public static final String PROP_GRANT = "snowflake.oauth.grant";
    public static final String PROP_ENDPOINT = "snowflake.oauth.endpoint";
    public static final String PROP_CLIENT_ID = "snowflake.oauth.clientId";
    public static final String PROP_CLIENT_SECRET = "snowflake.oauth.clientSecret";
    public static final String PROP_USERNAME = "snowflake.oauth.username";
    public static final String PROP_PASSWORD = "snowflake.oauth.password";
    public static final String PROP_SCOPE = "snowflake.oauth.scope";
    public static final String DEFAULT_SCOPE = "session:role-any";

    private static final List<String> LEGACY_KEYS = List.of(
        "oauth.token.endpoint", "oauthTokenEndpoint", "oauth.client.id", "oauthClientId",
        "oauth.client.secret", "oauthClientSecret", "oauth.username", "oauth.password",
        "oauth.scope", "oauth.scopes", "scope"
    );

    private SnowflakeOAuthSettings() {
    }

    @Nullable
    public static String getValue(@NotNull DBPConnectionConfiguration configuration, @NotNull String key) {
        String value = key.equals(PROP_CLIENT_SECRET) || key.equals(PROP_PASSWORD)
            ? configuration.getAuthProperty(key)
            : configuration.getProviderProperty(key);
        if (value != null) {
            return value;
        }
        String[] oldKeys = switch (key) {
            case PROP_ENDPOINT -> new String[] { "oauth.token.endpoint", "oauthTokenEndpoint" };
            case PROP_CLIENT_ID -> new String[] { "oauth.client.id", "oauthClientId" };
            case PROP_CLIENT_SECRET -> new String[] { "oauth.client.secret", "oauthClientSecret" };
            case PROP_USERNAME -> new String[] { "oauth.username" };
            case PROP_PASSWORD -> new String[] { "oauth.password" };
            case PROP_SCOPE -> new String[] { "oauth.scope", "oauth.scopes", "scope" };
            default -> new String[0];
        };
        for (String oldKey : oldKeys) {
            String legacy = configuration.getProperties().get(oldKey);
            if (!CommonUtils.isEmpty(legacy)) {
                return legacy;
            }
        }
        return null;
    }

    public static boolean isEnabled(@Nullable String authenticator) {
        return AUTHENTICATOR.equals(authenticator);
    }

    public static void removeLegacyDriverProperties(@NotNull Properties properties) {
        LEGACY_KEYS.forEach(properties::remove);
    }

    public static void removeLegacySecrets(@NotNull DBPConnectionConfiguration configuration) {
        configuration.getProperties().remove("oauth.client.secret");
        configuration.getProperties().remove("oauthClientSecret");
        configuration.getProperties().remove("oauth.password");
    }
}
