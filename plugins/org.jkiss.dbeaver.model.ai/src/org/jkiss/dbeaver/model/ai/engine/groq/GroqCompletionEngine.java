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
package org.jkiss.dbeaver.model.ai.engine.groq;

import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.ai.AIMessage;
import org.jkiss.dbeaver.model.ai.AIMessageType;
import org.jkiss.dbeaver.model.ai.engine.AIEngineRequest;
import org.jkiss.dbeaver.model.ai.engine.AIEngineResponse;
import org.jkiss.dbeaver.model.ai.engine.AIEngineResponseConsumer;
import org.jkiss.dbeaver.model.ai.engine.AIModel;
import org.jkiss.dbeaver.model.ai.engine.AIModelFeature;
import org.jkiss.dbeaver.model.ai.engine.BaseCompletionEngine;
import org.jkiss.dbeaver.model.ai.engine.groq.dto.GroqMessage;
import org.jkiss.dbeaver.model.ai.engine.groq.dto.GroqModelsResponse;
import org.jkiss.dbeaver.model.ai.engine.groq.dto.GroqRequest;
import org.jkiss.dbeaver.model.ai.engine.groq.dto.GroqResponse;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.utils.CommonUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class GroqCompletionEngine<P extends GroqProperties> extends BaseCompletionEngine<P> {

    private final GroqClient groqClient;

    public GroqCompletionEngine(@NotNull P properties) {
        super(properties);
        this.groqClient = new GroqClient();
        this.groqClient.setTimeout(properties.getTimeout());
    }

    @NotNull
    @Override
    public List<AIModel> getModels(@NotNull DBRProgressMonitor monitor) throws DBException {
        String token = getProperties().getToken();
        if (token == null || token.isEmpty()) {
            throw new DBException("Groq API token is missing.");
        }

        GroqModelsResponse modelsResponse = groqClient.fetchModels(monitor, token);
        List<AIModel> models = new ArrayList<>();

        if (modelsResponse != null && modelsResponse.data != null) {
            for (GroqModelsResponse.ModelData m : modelsResponse.data) {
                // We default to 8192 context size for standard models
                if (m != null && !CommonUtils.isEmpty(m.id)) {
                    models.add(new AIModel(m.id, 8192, Set.of(AIModelFeature.CHAT), 0.0, false));
                }
            }
        }
        return models;
    }

    @NotNull
    @Override
    public AIEngineResponse requestCompletion(
        @NotNull DBRProgressMonitor monitor,
        @NotNull AIEngineRequest request
    ) throws DBException {

        String apiKey = getProperties().getToken();
        if (apiKey == null || apiKey.isEmpty()) {
            throw new DBException("Groq API token is missing.");
        }
        String modelName = getProperties().getModel();

        if (modelName == null || modelName.isEmpty()) {
            modelName = GroqConstants.DEFAULT_MODEL;
        }

        GroqRequest groqRequest = createGroqRequest(request, modelName);
        GroqResponse response = groqClient.generateContent(monitor, apiKey, groqRequest);

        if (response == null || response.choices == null || response.choices.isEmpty()
            || response.choices.get(0) == null || response.choices.get(0).message == null
            || response.choices.get(0).message.content == null
        ) {
            throw new DBException("Empty response from Groq API");
        }

        return new AIEngineResponse(AIMessageType.ASSISTANT, List.of(response.choices.get(0).message.content), null);
    }

    @Override
    public void requestCompletionStream(
        @NotNull DBRProgressMonitor monitor,
        @NotNull AIEngineRequest request,
        @NotNull AIEngineResponseConsumer listener
    ) throws DBException {
        throw new DBException("Streaming is not yet implemented for Groq engine");
    }

    @Override
    public int getContextWindowSize(@NotNull DBRProgressMonitor monitor) throws DBException {
        return getProperties().getContextWindowSize();
    }

    @Override
    public void close() throws DBException {
        if (groqClient != null) {
            groqClient.close();
        }
    }

    @NotNull
    private GroqRequest createGroqRequest(@NotNull AIEngineRequest request, String modelName) throws DBException {
        List<GroqMessage> messages = new ArrayList<>();

        for (AIMessage message : request.getMessages()) {
            if (message.getRole().isLocal()) {
                continue;
            }
            if (!message.getImages().isEmpty()) {
                throw new DBException("Groq image input is not supported by this integration.");
            }
            String role = switch (message.getRole()) {
                case SYSTEM -> "system";
                case ASSISTANT -> "assistant";
                default -> "user";
            };
            messages.add(new GroqMessage(role, message.getContent()));
        }

        GroqRequest groqRequest = new GroqRequest();
        groqRequest.model = modelName;
        groqRequest.messages = messages;
        groqRequest.temperature = getProperties().getRequestTemperature();

        return groqRequest;
    }
}