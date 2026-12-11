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
import org.jkiss.dbeaver.model.ai.engine.gemini.dto.GenerationConfig;
import org.jkiss.dbeaver.model.ai.engine.gemini.dto.GeminiCandidate;
import org.jkiss.dbeaver.model.ai.engine.gemini.dto.GeminiContent;
import org.jkiss.dbeaver.model.ai.engine.gemini.dto.GeminiPart;
import org.jkiss.dbeaver.model.ai.engine.gemini.dto.GeminiRequest;
import org.jkiss.dbeaver.model.ai.engine.gemini.dto.GeminiResponse;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public class GeminiCompletionEngine<P extends GeminiProperties> extends BaseCompletionEngine<P> {

    private final GeminiClient geminiClient;

    public GeminiCompletionEngine(@NotNull P properties) {
        super(properties);
        this.geminiClient = new GeminiClient();
        this.geminiClient.setTimeout(properties.getTimeout());
    }

    @NotNull
    @Override
    public List<AIModel> getModels(@NotNull DBRProgressMonitor monitor) throws DBException {
        String token = getProperties().getToken();
        if (token == null || token.isEmpty()) {
            throw new DBException("Gemini API token is missing.");
        }

        // Validate token by making a real HTTP request
        geminiClient.validateToken(monitor, token);

        // Return active models
        return List.of(
            new AIModel(GeminiConstants.MODEL_GEMINI_2_5_FLASH, 1_000_000, Set.of(AIModelFeature.CHAT), 0.0, false),
            new AIModel(GeminiConstants.MODEL_GEMINI_2_5_PRO, 1_000_000, Set.of(AIModelFeature.CHAT), 0.0, false)
        );
    }

    @NotNull
    @Override
    public AIEngineResponse requestCompletion(
        @NotNull DBRProgressMonitor monitor,
        @NotNull AIEngineRequest request
    ) throws DBException {

        GeminiRequest geminiRequest = createGeminiRequest(request);
        String apiKey = getProperties().getToken();
        if (apiKey == null || apiKey.isEmpty()) {
            throw new DBException("Gemini API token is missing.");
        }
        String modelName = getProperties().getModel();

        if (modelName == null || modelName.isEmpty()) {
            modelName = GeminiConstants.MODEL_GEMINI_2_5_FLASH;
        }

        GeminiResponse response = geminiClient.generateContent(
            monitor,
            apiKey,
            modelName,
            geminiRequest
        );

        if (response == null || response.candidates == null || response.candidates.isEmpty()) {
            throw new DBException("Empty response from Gemini API");
        }

        GeminiCandidate candidate = response.candidates.get(0);
        if (candidate == null || candidate.content == null || candidate.content.parts == null) {
            throw new DBException("Gemini returned an empty candidate.");
        }
        List<String> generatedParts = candidate.content.parts.stream()
            .map(part -> part == null || Boolean.TRUE.equals(part.thought) ? null : part.text)
            .filter(text -> text != null && !text.isEmpty())
            .toList();
        if (generatedParts.isEmpty()) {
            throw new DBException("Gemini returned no text content.");
        }

        String generatedText = String.join("", generatedParts);
        return new AIEngineResponse(AIMessageType.ASSISTANT, List.of(generatedText), null);
    }

    @Override
    public void requestCompletionStream(
        @NotNull DBRProgressMonitor monitor,
        @NotNull AIEngineRequest request,
        @NotNull AIEngineResponseConsumer listener
    ) throws DBException {
        throw new DBException("Streaming is not yet implemented for Gemini engine");
    }

    @Override
    public int getContextWindowSize(@NotNull DBRProgressMonitor monitor) throws DBException {
        return getProperties().getContextWindowSize();
    }

    @Override
    public void close() throws DBException {
        if (geminiClient != null) {
            geminiClient.close();
        }
    }

    @NotNull
    private GeminiRequest createGeminiRequest(@NotNull AIEngineRequest request) throws DBException {
        List<GeminiContent> contents = new ArrayList<>();
        StringBuilder systemInstruction = new StringBuilder();

        for (AIMessage message : request.getMessages()) {
            if (message.getRole().isLocal()) {
                continue;
            }
            if (!message.getImages().isEmpty()) {
                throw new DBException("Gemini image input is not supported by this integration.");
            }
            if (AIMessageType.SYSTEM.equals(message.getRole())) {
                if (!systemInstruction.isEmpty()) {
                    systemInstruction.append('\n');
                }
                systemInstruction.append(message.getContent());
                continue;
            }
            GeminiPart part = new GeminiPart();
            part.text = message.getContent();

            GeminiContent content = new GeminiContent();
            if (AIMessageType.ASSISTANT.equals(message.getRole())) {
                content.role = "model";
            } else {
                content.role = "user";
            }

            content.parts = List.of(part);
            contents.add(content);
        }

        GeminiRequest geminiRequest = new GeminiRequest();
        geminiRequest.contents = contents;
        if (!systemInstruction.isEmpty()) {
            GeminiContent instruction = new GeminiContent();
            GeminiPart instructionPart = new GeminiPart();
            instructionPart.text = systemInstruction.toString();
            instruction.parts = List.of(instructionPart);
            geminiRequest.systemInstruction = instruction;
        }

        Double temperature = getProperties().getRequestTemperature();
        if (temperature != null) {
            geminiRequest.generationConfig = new GenerationConfig();
            geminiRequest.generationConfig.temperature = temperature;
        }

        return geminiRequest;
    }
}