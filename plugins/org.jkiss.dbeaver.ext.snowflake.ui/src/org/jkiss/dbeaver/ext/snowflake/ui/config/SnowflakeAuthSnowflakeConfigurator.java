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
package org.jkiss.dbeaver.ext.snowflake.ui.config;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.ModifyListener;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;
import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.ext.snowflake.SnowflakeConstants;
import org.jkiss.dbeaver.ext.snowflake.model.auth.SnowflakeOAuthSettings;
import org.jkiss.dbeaver.ext.snowflake.ui.internal.SnowflakeMessages;
import org.jkiss.dbeaver.model.DBPDataSourceContainer;
import org.jkiss.dbeaver.model.access.DBAAuthModel;
import org.jkiss.dbeaver.model.connection.DBPConnectionConfiguration;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.dialogs.connection.DatabaseNativeAuthModelConfigurator;
import org.jkiss.dbeaver.ui.internal.UIConnectionMessages;
import org.jkiss.utils.CommonUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Snowflake database native auth model config
 */
public class SnowflakeAuthSnowflakeConfigurator extends DatabaseNativeAuthModelConfigurator {

    private Combo userRoleCombo;
    private Composite oauthPanel;
    private Text oauthEndpoint;
    private Text oauthClientId;
    private Text oauthClientSecret;
    private Combo oauthGrant;
    private Text oauthUsername;
    private Text oauthPassword;
    private Text oauthScope;

    @Nullable
    protected AuthTypeComboDecorator authTypeComboDecorator;

    @Override
    public void createControl(@NotNull Composite parent, DBAAuthModel<?> object, @NotNull Runnable propertyChangeListener) {
        ModifyListener textListener = e -> propertyChangeListener.run();

        usernameLabel = UIUtils.createLabel(parent, UIConnectionMessages.dialog_connection_auth_label_username);
        usernameLabel.setLayoutData(new GridData(GridData.HORIZONTAL_ALIGN_BEGINNING));

        createUserNameControls(parent, propertyChangeListener);

        if (supportsPassword()) {
            createPasswordControls(parent, propertyChangeListener);
        }

        Label userRoleLabel = UIUtils.createControlLabel(parent, SnowflakeMessages.label_role);
        userRoleLabel.setLayoutData(new GridData(GridData.HORIZONTAL_ALIGN_BEGINNING));

        userRoleCombo = new Combo(parent, SWT.DROP_DOWN);
        userRoleCombo.setLayoutData(makeAuthControlLayoutData(parent));
        userRoleCombo.select(0);
        userRoleCombo.addModifyListener(textListener);

        if (needsAuthTypeSelector()) {
            authTypeComboDecorator = createAuthTypeSelector(parent, textListener);
            createOAuthControls(parent, propertyChangeListener);
            authTypeComboDecorator.addModifyListener(e -> updateOAuthControls());
            if (savePasswordCheck != null) {
                savePasswordCheck.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> updateOAuthControls()));
            }
            updateOAuthControls();
        }
    }

    @NotNull
    protected AuthTypeComboDecorator createAuthTypeSelector(@NotNull Composite parent, @NotNull ModifyListener textListener) {
        AuthTypeComboDecorator authTypeCombo = new AuthTypeComboDecorator(parent, textListener);
        authTypeCombo.setLayoutData(makeAuthControlLayoutData(parent));

        authTypeCombo.add("", "");
        authTypeCombo.add(SnowflakeMessages.authenticator_snowflake_label, "snowflake");
        authTypeCombo.add(SnowflakeMessages.authenticator_external_browser_label, "externalbrowser");
        authTypeCombo.add(SnowflakeMessages.authenticator_oauth_label, SnowflakeOAuthSettings.AUTHENTICATOR);

        return authTypeCombo;
    }

    private void createOAuthControls(@NotNull Composite parent, @NotNull Runnable changeListener) {
        oauthPanel = UIUtils.createComposite(parent, 2);
        GridData panelData = new GridData(GridData.FILL_HORIZONTAL);
        if (parent.getLayout() instanceof GridLayout layout) {
            panelData.horizontalSpan = layout.numColumns;
        }
        oauthPanel.setLayoutData(panelData);
        UIUtils.createControlLabel(oauthPanel, SnowflakeMessages.oauth_grant_type);
        oauthGrant = new Combo(oauthPanel, SWT.DROP_DOWN | SWT.READ_ONLY);
        oauthGrant.setLayoutData(makeAuthControlLayoutData(oauthPanel));
        oauthGrant.setItems(new String[] { SnowflakeMessages.oauth_grant_password, SnowflakeMessages.oauth_grant_client_credentials });
        oauthGrant.select(0);
        oauthGrant.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> {
            updateOAuthControls();
            changeListener.run();
        }));
        oauthUsername = createOAuthText(SnowflakeMessages.oauth_username, false, changeListener);
        oauthPassword = createOAuthText(SnowflakeMessages.oauth_password, true, changeListener);
        oauthEndpoint = createOAuthText(SnowflakeMessages.oauth_token_endpoint, false, changeListener);
        oauthClientId = createOAuthText(SnowflakeMessages.oauth_client_id, false, changeListener);
        oauthClientSecret = createOAuthText(SnowflakeMessages.oauth_client_secret, true, changeListener);
        oauthScope = createOAuthText(SnowflakeMessages.oauth_scope, false, changeListener);
    }

    @NotNull
    private Text createOAuthText(@NotNull String label, boolean password, @NotNull Runnable changeListener) {
        Text text = UIUtils.createLabelText(oauthPanel, label, "", SWT.BORDER | (password ? SWT.PASSWORD : SWT.NONE));
        text.setLayoutData(makeAuthControlLayoutData(oauthPanel));
        text.addModifyListener(e -> changeListener.run());
        return text;
    }

    private void updateOAuthControls() {
        if (oauthPanel == null || oauthPanel.isDisposed()) {
            return;
        }
        boolean enabled = authTypeComboDecorator != null
            && SnowflakeOAuthSettings.isEnabled(authTypeComboDecorator.getSelectedAuthProperty());
        ((GridData) oauthPanel.getLayoutData()).exclude = !enabled;
        oauthPanel.setVisible(enabled);
        boolean passwordGrant = oauthGrant.getSelectionIndex() == 0;
        oauthUsername.setEnabled(passwordGrant);
        boolean mayEditSecrets = canEditCredentialsPerPolicy
            && (credentialsPromptMode || dataSource == null || dataSource.isTemporary()
                || dataSource.isSharedCredentials() || (savePasswordCheck != null && savePasswordCheck.getSelection()));
        oauthClientSecret.setEnabled(mayEditSecrets);
        oauthPassword.setEnabled(passwordGrant && mayEditSecrets);
        oauthPanel.getParent().layout(true, true);
        if (oauthPanel.getParent().getSize().x > 0) {
            UIUtils.updateDialogSize(oauthPanel);
        }
    }

    protected boolean needsAuthTypeSelector() {
        return true;
    }

    @Override
    public void loadSettings(@NotNull DBPDataSourceContainer dataSource) {
        super.loadSettings(dataSource);

        DBPConnectionConfiguration connectionInfo = dataSource.getConnectionConfiguration();
        String roleName = connectionInfo.getAuthProperty(SnowflakeConstants.PROP_AUTH_ROLE);
        if (CommonUtils.isEmpty(roleName)) {
            roleName = connectionInfo.getProviderProperty(SnowflakeConstants.PROP_AUTH_ROLE);
        }
        if (CommonUtils.isEmpty(roleName)) {
            roleName = connectionInfo.getProviderProperty(SnowflakeConstants.PROP_ROLE_LEGACY);
        }
        if (roleName != null) {
            userRoleCombo.setText(roleName);
        }
        if (authTypeComboDecorator != null) {
            String authName = connectionInfo.getAuthProperty(SnowflakeConstants.PROP_AUTHENTICATOR);
            if (CommonUtils.isEmpty(authName)) {
                authName = CommonUtils.notEmpty(connectionInfo.getProviderProperty(SnowflakeConstants.PROP_AUTHENTICATOR_LEGACY));
            }
            if (CommonUtils.isEmpty(authName)) {
                authName = CommonUtils.notEmpty(connectionInfo.getProviderProperty(SnowflakeConstants.PROP_AUTHENTICATOR));
            }
            authTypeComboDecorator.setText(authName);
            oauthEndpoint.setText(CommonUtils.notEmpty(SnowflakeOAuthSettings.getValue(connectionInfo, SnowflakeOAuthSettings.PROP_ENDPOINT)));
            oauthClientId.setText(CommonUtils.notEmpty(SnowflakeOAuthSettings.getValue(connectionInfo, SnowflakeOAuthSettings.PROP_CLIENT_ID)));
            oauthClientSecret.setText(CommonUtils.notEmpty(SnowflakeOAuthSettings.getValue(connectionInfo, SnowflakeOAuthSettings.PROP_CLIENT_SECRET)));
            oauthUsername.setText(CommonUtils.notEmpty(SnowflakeOAuthSettings.getValue(connectionInfo, SnowflakeOAuthSettings.PROP_USERNAME)));
            oauthPassword.setText(CommonUtils.notEmpty(SnowflakeOAuthSettings.getValue(connectionInfo, SnowflakeOAuthSettings.PROP_PASSWORD)));
            String scope = SnowflakeOAuthSettings.getValue(connectionInfo, SnowflakeOAuthSettings.PROP_SCOPE);
            oauthScope.setText(CommonUtils.isEmpty(scope) ? SnowflakeOAuthSettings.DEFAULT_SCOPE : scope);
            String grant = SnowflakeOAuthSettings.getValue(connectionInfo, SnowflakeOAuthSettings.PROP_GRANT);
            if (CommonUtils.isEmpty(grant) || SnowflakeOAuthSettings.GRANT_PASSWORD.equals(grant)) {
                oauthGrant.select(0);
            } else if (SnowflakeOAuthSettings.GRANT_CLIENT_CREDENTIALS.equals(grant)) {
                oauthGrant.select(1);
            } else {
                oauthGrant.deselectAll();
            }
            updateOAuthControls();
        }
    }

    @Override
    public void saveSettings(@NotNull DBPDataSourceContainer dataSource) {
        super.saveSettings(dataSource);

        String roleName = userRoleCombo.getText();
        DBPConnectionConfiguration configuration = dataSource.getConnectionConfiguration();
        if (!CommonUtils.isEmpty(roleName)) {
            configuration.setAuthProperty(
                SnowflakeConstants.PROP_AUTH_ROLE,
                roleName);
        }

        // Remove legacy properties
        if (authTypeComboDecorator != null) {
            configuration.setAuthProperty(SnowflakeConstants.PROP_AUTHENTICATOR, authTypeComboDecorator.getSelectedAuthProperty());
            if (SnowflakeOAuthSettings.isEnabled(authTypeComboDecorator.getSelectedAuthProperty())) {
                configuration.setProviderProperty(SnowflakeConstants.PROP_AUTHENTICATOR, SnowflakeOAuthSettings.AUTHENTICATOR);
                configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_ENDPOINT, oauthEndpoint.getText().trim());
                configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_CLIENT_ID, oauthClientId.getText().trim());
                configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_USERNAME, oauthUsername.getText().trim());
                configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_SCOPE, oauthScope.getText().trim());
                if (oauthGrant.getSelectionIndex() >= 0) {
                    configuration.setProviderProperty(SnowflakeOAuthSettings.PROP_GRANT, oauthGrant.getSelectionIndex() == 1
                        ? SnowflakeOAuthSettings.GRANT_CLIENT_CREDENTIALS : SnowflakeOAuthSettings.GRANT_PASSWORD);
                }
                if (canEditCredentialsPerPolicy && (credentialsPromptMode || dataSource.isSavePassword() || dataSource.isTemporary())) {
                    configuration.setAuthProperty(SnowflakeOAuthSettings.PROP_CLIENT_SECRET, oauthClientSecret.getText());
                    configuration.setAuthProperty(SnowflakeOAuthSettings.PROP_PASSWORD, oauthPassword.getText());
                    if (!credentialsPromptMode && dataSource.isSavePassword()) {
                        SnowflakeOAuthSettings.removeLegacySecrets(configuration);
                    }
                }
            } else if (SnowflakeOAuthSettings.isEnabled(configuration.getProviderProperty(SnowflakeConstants.PROP_AUTHENTICATOR))) {
                configuration.removeProviderProperty(SnowflakeConstants.PROP_AUTHENTICATOR);
            }
        }

        configuration.removeProviderProperty(SnowflakeConstants.PROP_AUTHENTICATOR_LEGACY);
        configuration.removeProviderProperty(SnowflakeConstants.PROP_ROLE_LEGACY);
    }

    @Override
    public void resetSettings(@NotNull DBPDataSourceContainer dataSource) {
        super.resetSettings(dataSource);
    }

    @Override
    public boolean isComplete() {
        if (authTypeComboDecorator != null
            && SnowflakeOAuthSettings.isEnabled(authTypeComboDecorator.getSelectedAuthProperty())) {
            return oauthGrant.getSelectionIndex() >= 0
                && !oauthEndpoint.getText().isBlank()
                && !oauthClientId.getText().isBlank();
        }
        return super.isComplete();
    }

    protected boolean supportsPassword() {
        return true;
    }

    protected static class AuthTypeComboDecorator {
        private final Combo authTypeCombo;

        private final Map<String, String> uiLabelPropertyMapper = new HashMap<>();

        public AuthTypeComboDecorator(@NotNull Composite parent, @NotNull ModifyListener textListener) {
            UIUtils.createControlLabel(parent, SnowflakeMessages.label_authenticator);
            this.authTypeCombo = new Combo(parent, SWT.BORDER | SWT.DROP_DOWN);
            this.authTypeCombo.addModifyListener(textListener);
        }

        public void add(@NotNull String uiText, @NotNull String property) {
            authTypeCombo.add(uiText); //$NON-NLS-1$
            uiLabelPropertyMapper.put(uiText, property);
        }

        public void setText(@Nullable String propertyValue) {
            String text = uiLabelPropertyMapper
                .entrySet()
                .stream()
                .filter(e -> e.getValue().equals(propertyValue))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(CommonUtils.notEmpty(propertyValue));
            authTypeCombo.setText(text);
        }

        @NotNull
        public String getSelectedAuthProperty() {
            String uiText = authTypeCombo.getText();
            return Objects.requireNonNullElse(uiLabelPropertyMapper.get(uiText), CommonUtils.notEmpty(uiText));
        }

        public void setLayoutData(@NotNull Object layoutData) {
            this.authTypeCombo.setLayoutData(layoutData);
        }

        public void addModifyListener(@NotNull ModifyListener listener) {
            authTypeCombo.addModifyListener(listener);
        }
    }
}
