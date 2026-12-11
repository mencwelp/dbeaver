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

import com.google.gson.annotations.SerializedName;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.ai.AIConfigurationProfile;
import org.jkiss.dbeaver.model.ai.engine.AIEngineProperties;
import org.jkiss.dbeaver.model.ai.utils.AIUtils;
import org.jkiss.dbeaver.model.meta.Property;
import org.jkiss.dbeaver.model.meta.SecureProperty;
import org.jkiss.utils.CommonUtils;

public class GeminiProperties implements AIEngineProperties {

    private boolean global = true;
    private int timeout = AIEngineProperties.DEFAULT_TIMEOUT;
    private static final String GEMINI_API_TOKEN = "gemini.api.token";
    private static final String GEMINI_MODEL = "gemini.model";
    private static final String GEMINI_TEMPERATURE = "gemini.model.temperature";
    private static final String GEMINI_LOG_QUERY = "gemini.log.query";
    private static final String GEMINI_CONTEXT_WINDOW_SIZE = "gemini.contextWindowSize";

    @Nullable
    @SecureProperty
    @SerializedName(GEMINI_API_TOKEN)
    private String token;

    @Nullable
    @SerializedName(GEMINI_MODEL)
    private String model;

    @SerializedName(GEMINI_TEMPERATURE)
    private double temperature;

    @SerializedName(GEMINI_LOG_QUERY)
    private boolean loggingEnabled;

    @Nullable
    @SerializedName(GEMINI_CONTEXT_WINDOW_SIZE)
    private Integer contextWindowSize;

    @Nullable
    @Property(order = 1, password = true, required = true)
    public String getToken() {
        return token;
    }

    public void setToken(@Nullable String token) {
        this.token = token;
    }

    @Nullable
    @Property(order = 2)
    public String getModel() {
        return model;
    }

    public void setModel(@Nullable String model) {
        this.model = model;
    }

    @Override
    @Property(order = 3)
    public double getTemperature() {
        if (Double.isFinite(temperature) && temperature != AIUtils.DEFAULT_TEMPERATURE) {
            return temperature;
        }
        return AIUtils.DEFAULT_TEMPERATURE;
    }

    public void setTemperature(double temperature) {
        this.temperature = AIUtils.normalizeTemperature(temperature);
    }

    @Override
    @Nullable
    @Property(order = 4)
    public Integer getContextWindowSize() {
        if (contextWindowSize != null) {
            return contextWindowSize;
        }
        // Return default context window size for Gemini 1.5 if not set
        return 1_000_000;
    }

    public void setContextWindowSize(@Nullable Integer contextWindowSize) {
        this.contextWindowSize = contextWindowSize;
    }

    @Override
    @Property(order = 5)
    public boolean isLoggingEnabled() {
        return loggingEnabled;
    }

    public void setLoggingEnabled(boolean loggingEnabled) {
        this.loggingEnabled = loggingEnabled;
    }

    // Resolve secrets from the secret controller
    public void resolveSecrets(@NotNull AIConfigurationProfile profile) throws DBException {
        if (token == null) {
            token = AIUtils.getSecretValueOrDefault(profile, GEMINI_API_TOKEN, token);
        }
    }

    // Save secrets to the secret controller
    public void saveSecrets(@NotNull AIConfigurationProfile profile) throws DBException {
        AIUtils.setSecretValue(profile, GEMINI_API_TOKEN, token);
    }

    @Override
    public void deleteSecrets(@NotNull AIConfigurationProfile profile) throws DBException {
        AIUtils.deleteSecretValue(profile, GEMINI_API_TOKEN);
    }

    @Override
    public boolean isValidConfiguration() {
        return !CommonUtils.isEmpty(getToken());
    }

    @Override
    @Property(order = 0)
    public boolean isGlobal() {
        return global;
    }

    @Override
    public void setGlobal(boolean global) {
        this.global = global;
    }

    @Override
    @Property(order = 1001)
    public int getTimeout() {
        return timeout;
    }

    @Override
    public void setTimeout(int timeout) {
        this.timeout = timeout;
    }
}