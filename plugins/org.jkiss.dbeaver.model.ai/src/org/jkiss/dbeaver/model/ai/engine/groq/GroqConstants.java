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

public class GroqConstants {
    public static final String API_BASE_URL = "https://api.groq.com/openai/v1/chat/completions";
    public static final String API_MODELS_URL = "https://api.groq.com/openai/v1/models";

    // Fallback model if none selected
    public static final String DEFAULT_MODEL = "llama3-8b-8192";
}