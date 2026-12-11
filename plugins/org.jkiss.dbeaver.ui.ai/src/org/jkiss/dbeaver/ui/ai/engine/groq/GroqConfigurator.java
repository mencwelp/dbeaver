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
package org.jkiss.dbeaver.ui.ai.engine.groq;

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
import org.jkiss.dbeaver.model.ai.engine.groq.GroqCompletionEngine;
import org.jkiss.dbeaver.model.ai.engine.groq.GroqConstants;
import org.jkiss.dbeaver.model.ai.engine.groq.GroqProperties;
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

public class GroqConfigurator<ENGINE extends AIEngineDescriptor, PROPERTIES extends GroqProperties>
    implements AIIObjectPropertyConfigurator<ENGINE, PROPERTIES> {

    private static final Log log = Log.getLog(GroqConfigurator.class);

    private static final String API_KEY_URL = "https://console.groq.com/keys";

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
    protected final CachedValue<List<AIModel>> modelsCache = new CachedValue<>(this::fetchGroqModels);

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

        modelSelectorField.setSelectedModel(
            CommonUtils.toString(configuration.getModel(), GroqConstants.DEFAULT_MODEL)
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
                contextWindowSizeField.setValue(8192);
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
    private List<AIModel> fetchGroqModels(@NotNull DBRProgressMonitor monitor) throws DBException {
        GroqProperties properties = new GroqProperties();
        properties.setToken(token);

        try (GroqCompletionEngine<GroqProperties> engine = new GroqCompletionEngine<>(properties)) {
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

        Link link = UIUtils.createLink(
            parent,
            NLS.bind(AIUIMessages.gpt_preference_page_token_info, API_KEY_URL),
            new SelectionAdapter() {
                @Override
                public void widgetSelected(@NotNull SelectionEvent e) {
                    UIUtils.openWebBrowser(API_KEY_URL);
                }
            }
        );
        gd = new GridData(GridData.FILL_HORIZONTAL);
        gd.horizontalSpan = 3;
        link.setLayoutData(gd);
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
        GroqProperties propertiesCopy = new GroqProperties();
        propertiesCopy.setToken(token);
        propertiesCopy.setModel(modelSelectorField.getSelectedModelName());
        propertiesCopy.setContextWindowSize(contextWindowSizeField.getValue());
        propertiesCopy.setTemperature(CommonUtils.toDouble(temperature));
        propertiesCopy.setLoggingEnabled(logQuery);
        return Optional.of(propertiesCopy);
    }
}