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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;

final class SnowflakeOAuthTokenClient {
    private static final Log log = Log.getLog(SnowflakeOAuthTokenClient.class);
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final Map<String, String> OAUTH_ERRORS = Map.of(
        "invalid_request", "Check the required OAuth request parameters.",
        "invalid_client", "The identity provider rejected the client ID, client secret, or client authentication method.",
        "invalid_grant", "The identity provider rejected the OAuth username/password or its policy does not allow this login.",
        "unauthorized_client", "The OAuth client is not permitted to use the password grant.",
        "unsupported_grant_type", "The identity provider does not support the password grant.",
        "invalid_scope", "The requested scope is not allowed. Check the scope configured for this OAuth client.",
        "access_denied", "The identity provider denied access.",
        "interaction_required", "Interactive authentication is required. Use browser-based authentication.",
        "mfa_required", "Multi-factor authentication is required. Use browser-based authentication."
    );

    private SnowflakeOAuthTokenClient() {
    }

    @NotNull
    static String passwordGrant(
        @NotNull String endpoint,
        @NotNull String clientId,
        @NotNull String clientSecret,
        @NotNull String username,
        @NotNull String password,
        @NotNull String scope
    ) throws DBException {
        return passwordGrant(endpoint, clientId, clientSecret, username, password, scope,
            uri -> (HttpURLConnection) uri.toURL().openConnection());
    }

    @FunctionalInterface
    interface ConnectionFactory {
        @NotNull
        HttpURLConnection open(@NotNull URI uri) throws IOException;
    }

    @NotNull
    static String passwordGrant(
        @NotNull String endpoint,
        @NotNull String clientId,
        @NotNull String clientSecret,
        @NotNull String username,
        @NotNull String password,
        @NotNull String scope,
        @NotNull ConnectionFactory factory
    ) throws DBException {
        URI uri = validateEndpoint(endpoint);

        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("grant_type", "password");
        parameters.put("client_id", clientId);
        parameters.put("client_secret", clientSecret);
        parameters.put("username", username);
        parameters.put("password", password);
        parameters.put("scope", scope);
        StringJoiner body = new StringJoiner("&");
        parameters.forEach((key, value) -> body.add(
            URLEncoder.encode(key, StandardCharsets.UTF_8).replace("+", "%20")
                + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")));

        HttpURLConnection connection = null;
        try {
            connection = factory.open(uri);
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(30_000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            connection.setRequestProperty("Accept", "application/json");
            connection.setDoOutput(true);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                throw tokenEndpointError(connection, status);
            }
            byte[] response;
            try (InputStream input = connection.getInputStream()) {
                response = input.readNBytes(MAX_RESPONSE_BYTES + 1);
            }
            if (response.length > MAX_RESPONSE_BYTES) {
                throw new DBException("OAuth token response is too large");
            }
            return parseToken(new String(response, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new DBException("Cannot obtain OAuth token", e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    @NotNull
    private static DBException tokenEndpointError(@NotNull HttpURLConnection connection, int status) throws IOException {
        String message = "OAuth token endpoint returned HTTP " + status;
        try (InputStream input = connection.getErrorStream()) {
            if (input != null) {
                byte[] response = input.readNBytes(MAX_RESPONSE_BYTES + 1);
                if (response.length <= MAX_RESPONSE_BYTES) {
                    try {
                        JsonElement parsed = JsonParser.parseString(new String(response, StandardCharsets.UTF_8));
                        if (parsed.isJsonObject()) {
                            JsonElement error = parsed.getAsJsonObject().get("error");
                            if (error != null && error.isJsonPrimitive() && error.getAsJsonPrimitive().isString()) {
                                String code = error.getAsString();
                                String explanation = OAUTH_ERRORS.get(code);
                                if (explanation != null) {
                                    message += " (" + code + "). " + explanation;
                                }
                            }
                        }
                    } catch (JsonParseException e) {
                        log.debug("OAuth token endpoint returned a non-JSON error response");
                    }
                } else {
                    log.debug("OAuth token endpoint error response exceeds the size limit");
                }
            }
        }
        return new DBException(message);
    }

    @NotNull
    static URI validateEndpoint(@NotNull String endpoint) throws DBException {
        URI uri;
        try {
            uri = URI.create(endpoint);
        } catch (IllegalArgumentException e) {
            throw new DBException("Invalid OAuth token endpoint", e);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
            || uri.getUserInfo() != null || uri.getFragment() != null) {
            throw new DBException("OAuth token endpoint must be an HTTPS URL without user info or fragment");
        }
        return uri;
    }

    @NotNull
    static String parseToken(@NotNull String response) throws DBException {
        try {
            JsonElement parsed = JsonParser.parseString(response);
            if (parsed.isJsonObject()) {
                JsonObject object = parsed.getAsJsonObject();
                JsonElement token = object.get("access_token");
                if (token != null && token.isJsonPrimitive() && token.getAsJsonPrimitive().isString()
                    && !token.getAsString().isBlank()) {
                    return token.getAsString();
                }
            }
        } catch (JsonParseException e) {
            throw new DBException("OAuth token endpoint returned invalid JSON", e);
        }
        throw new DBException("OAuth token response has no access_token");
    }
}
