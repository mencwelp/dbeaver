/*
 * DBeaver - Universal Database Manager
 * Copyright (C) 2010-2026 DBeaver Corp and others
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jkiss.dbeaver.ui.ai.engine.gemini;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Text;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.model.ai.engine.AIEngineProperties;
import org.jkiss.dbeaver.model.ai.engine.AIModel;
import org.jkiss.dbeaver.model.ai.engine.AIModelFeature;
import org.jkiss.dbeaver.model.ai.engine.gemini.GeminiCompletionEngine;
import org.jkiss.dbeaver.model.ai.engine.gemini.GeminiProperties;
import org.jkiss.dbeaver.model.ai.registry.AIEngineDescriptor;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.ai.internal.AIUIMessages;
import org.jkiss.dbeaver.ui.ai.model.CachedValue;
import org.jkiss.dbeaver.ui.ai.model.ContextWindowSizeField;
import org.jkiss.dbeaver.ui.ai.model.ModelSelectorField;
import org.jkiss.dbeaver.ui.ai.preferences.AIIObjectPropertyConfigurator;
import org.jkiss.utils.CommonUtils;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

// This file must ONLY contain the GeminiConfigurator class
public class GeminiConfigurator<ENGINE extends AIEngineDescriptor, PROPERTIES extends GeminiProperties>
    implements AIIObjectPropertyConfigurator<ENGINE, PROPERTIES> {

    private static final Log log = Log.getLog(GeminiConfigurator.class);

    // Link to Google AI Studio for API Key generation
    private static final String API_KEY_URL = "https://aistudio.google.com/app/apikey";

    protected volatile String token = "";
    private String temperature = "0.0";
    private boolean logQuery = false;

    @Nullable
    protected Text tokenText;
    private Text temperatureText;
    private ModelSelectorField modelSelectorField;
    private ContextWindowSizeField contextWindowSizeField;
    private Button logQueryCheck;

    // Cache models list
    protected final CachedValue<List<AIModel>> modelsCache = new CachedValue<>(this::fetchGeminiModels);

    @Override
    public void createControl(
        @NotNull Composite parent,
        @NotNull AIEngineDescriptor object,
        @NotNull Runnable propertyChangeListener
    ) {
        Composite composite = UIUtils.createComposite(parent, 3);
        composite.setLayoutData(new GridData(GridData.FILL_HORIZONTAL));

        createConnectionParameters(composite);
        createModelParameters(composite);
        createAdditionalSettings(composite);
    }

    @Override
    public void loadSettings(@NotNull PROPERTIES configuration) {
        token = CommonUtils.toString(configuration.getToken());

        // Default to flash if model is empty
        modelSelectorField.setSelectedModel(
            CommonUtils.toString(configuration.getModel(), "gemini-2.5-flash")
        );
        temperature = CommonUtils.toString(configuration.getTemperature(), "0.0");
        logQuery = CommonUtils.toBoolean(configuration.isLoggingEnabled());

        applySettings();
        contextWindowSizeField.setValue(configuration.getContextWindowSize());
        modelSelectorField.refreshModelListSilently(false);
    }

    @Override
    public void saveSettings(@NotNull PROPERTIES configuration) {
        configuration.setToken(token);
        configuration.setModel(modelSelectorField.getSelectedModelName());
        configuration.setContextWindowSize(contextWindowSizeField.getValue());
        configuration.setTemperature(CommonUtils.toDouble(temperature));
        configuration.setLoggingEnabled(logQuery);
    }

    @Override
    public void resetSettings(@NotNull PROPERTIES properties) {
        // Not required for basic setup
    }

    protected void createAdditionalSettings(@NotNull Composite parent) {
        logQueryCheck = UIUtils.createCheckbox(
            parent,
            AIUIMessages.openai_configurator_log_query_label,
            AIUIMessages.openai_configurator_log_query_tip,
            false,
            2
        );
        logQueryCheck.addSelectionListener(SelectionListener.widgetSelectedAdapter(e ->
            logQuery = logQueryCheck.getSelection()
        ));
    }

    protected void createModelParameters(@NotNull Composite parent) {
        modelSelectorField = ModelSelectorField.builder()
            .withParent(parent)
            .withGridData(new GridData(GridData.FILL_HORIZONTAL))
            .withModelListSupplier(
                (monitor, forceRefresh) -> modelsCache.get(monitor, forceRefresh).stream()
                    .filter(it -> it.features().contains(AIModelFeature.CHAT))
                    .toList()
            )
            .withModifyListener(() -> {
                // Set default temperature and context window when model changes
                contextWindowSizeField.setValue(1000000);
                temperatureText.setEnabled(true);
            })
            .build();

        contextWindowSizeField = ContextWindowSizeField.builder()
            .withParent(parent)
            .withGridData(GridDataFactory.fillDefaults().span(2, 1).create())
            .build();

        temperatureText = UIUtils.createLabelText(parent, AIUIMessages.gpt_preference_page_text_temperature, "0.0");
        temperatureText.addVerifyListener(UIUtils.getNumberVerifyListener(Locale.getDefault()));
        temperatureText.setLayoutData(GridDataFactory.fillDefaults().span(2, 1).create());
        temperatureText.setToolTipText(AIUIMessages.openai_configurator_temperature_tip);
        temperatureText.addModifyListener((e) -> temperature = temperatureText.getText());
    }

    @NotNull
    private List<AIModel> fetchGeminiModels(@NotNull DBRProgressMonitor monitor) throws DBException {
        GeminiProperties properties = new GeminiProperties();
        properties.setToken(token);

        // Fetch models from engine directly
        try (GeminiCompletionEngine<GeminiProperties> engine = new GeminiCompletionEngine<>(properties)) {
            return engine.getModels(monitor);
        }
    }

    protected void createConnectionParameters(@NotNull Composite parent) {
        tokenText = UIUtils.createLabelText(
            parent,
            AIUIMessages.gpt_preference_page_selector_token,
            "",
            SWT.BORDER | SWT.PASSWORD
        );
        GridData gd = new GridData(GridData.FILL_HORIZONTAL);
        gd.widthHint = 150;
        tokenText.setLayoutData(gd);
        tokenText.addModifyListener((e -> token = tokenText.getText()));
        tokenText.setMessage(AIUIMessages.openai_configurator_token_placeholder);

        createURLInfoLink(parent);
    }

    protected void createURLInfoLink(@NotNull Composite parent) {
        Link link = UIUtils.createLink(
            parent,
            NLS.bind(AIUIMessages.gpt_preference_page_token_info, getApiKeyURL()),
            new SelectionAdapter() {
                @Override
                public void widgetSelected(@NotNull SelectionEvent e) {
                    UIUtils.openWebBrowser(getApiKeyURL());
                }
            }
        );
        GridData gd = new GridData(GridData.FILL_HORIZONTAL);
        gd.horizontalSpan = 3;
        link.setLayoutData(gd);
    }

    @NotNull
    protected String getApiKeyURL() {
        return API_KEY_URL;
    }

    protected void applySettings() {
        if (tokenText != null) {
            tokenText.setText(token);
        }
        temperatureText.setText(temperature);
        logQueryCheck.setSelection(logQuery);
    }

    @Override
    public boolean isComplete() {
        return tokenText != null
            && !tokenText.getText().isEmpty()
            && contextWindowSizeField.isComplete();
    }

    @Override
    @NotNull
    public Optional<AIEngineProperties> getCurrentProperties() {
        GeminiProperties propertiesCopy = new GeminiProperties();
        propertiesCopy.setToken(token);
        propertiesCopy.setModel(modelSelectorField.getSelectedModelName());
        propertiesCopy.setContextWindowSize(contextWindowSizeField.getValue());
        propertiesCopy.setTemperature(CommonUtils.toDouble(temperature));
        propertiesCopy.setLoggingEnabled(logQuery);
        return Optional.of(propertiesCopy);
    }
}