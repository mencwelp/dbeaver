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
package org.jkiss.dbeaver.model.ai.engine.gemini;

import com.google.gson.Gson;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.ai.engine.AbstractHttpAIClient;
import org.jkiss.dbeaver.model.ai.engine.gemini.dto.GeminiRequest;
import org.jkiss.dbeaver.model.ai.engine.gemini.dto.GeminiResponse;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.utils.HttpConstants;

import java.net.URI;
import java.net.http.HttpRequest;

public class GeminiClient extends AbstractHttpAIClient {

    private static final Gson GSON = new Gson();

    // Send POST request to Gemini API
    @NotNull
    public GeminiResponse generateContent(
        @NotNull DBRProgressMonitor monitor,
        @NotNull String apiKey,
        @NotNull String modelName,
        @NotNull GeminiRequest request
    ) throws DBException {

        String urlString = GeminiConstants.API_BASE_URL + modelName + ":generateContent";

        try {
            HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(urlString))
                .header("x-goog-api-key", apiKey)
                .header(HttpConstants.HEADER_CONTENT_TYPE, HttpConstants.CONTENT_TYPE_JSON)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(request)))
                .timeout(timeout)
                .build();

            String responseString = client.send(monitor, httpRequest);
            return GSON.fromJson(responseString, GeminiResponse.class);

        } catch (Exception e) {
            if (e instanceof DBException) throw (DBException) e;
            throw new DBException("Error communicating with Gemini API", e);
        }
    }

    // Fetch models to validate API key during Test Connection
    public void validateToken(@NotNull DBRProgressMonitor monitor, @NotNull String apiKey) throws DBException {
        String urlString = GeminiConstants.API_MODELS_URL;

        try {
            HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(urlString))
                .header("x-goog-api-key", apiKey)
                .GET()
                .timeout(timeout)
                .build();

            // This throws an exception if the token is invalid or missing
            client.send(monitor, httpRequest);
        } catch (Exception e) {
            if (e instanceof DBException) throw (DBException) e;
            throw new DBException("Invalid API token or connection error", e);
        }
    }

    @NotNull
    @Override
    protected DBException mapHttpError(int statusCode, @NotNull String body) {
        return new DBException("Gemini request failed with status " + statusCode + ": " + body);
    }
}