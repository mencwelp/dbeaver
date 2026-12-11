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
package org.jkiss.dbeaver.ext.duckdb.ui.s3;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.browser.Browser;
import org.eclipse.swt.browser.LocationAdapter;
import org.eclipse.swt.browser.LocationEvent;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorSite;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.part.MultiPageEditorPart;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.Log;
import org.jkiss.dbeaver.ext.duckdb.s3.S3MarkdownPreview;
import org.jkiss.dbeaver.ext.duckdb.s3.S3TextPreview;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.ShellUtils;

public class S3MarkdownEditor extends MultiPageEditorPart {
    public static final String ID = "org.jkiss.dbeaver.ext.duckdb.ui.s3.markdown";
    private static final Log log = Log.getLog(S3MarkdownEditor.class);

    static final class Input extends S3TextEditor.Input {
        private final S3MarkdownPreview.Rendered rendered;
        private final boolean docx;

        Input(@NotNull String name, @NotNull S3TextPreview.Content content, @NotNull S3MarkdownPreview.Rendered rendered) {
            this(name, content, rendered, false);
        }

        Input(@NotNull String name, @NotNull S3TextPreview.Content content, @NotNull S3MarkdownPreview.Rendered rendered, boolean docx) {
            super(name, content);
            this.rendered = rendered;
            this.docx = docx;
        }
    }

    @Override
    public void init(IEditorSite site, IEditorInput input) throws PartInitException {
        if (!(input instanceof Input)) {
            throw new PartInitException("S3 Markdown preview requires a rendered Markdown input");
        }
        super.init(site, input);
        setPartName(input.getName());
    }

    @Override
    protected void createPages() {
        Input input = (Input) getEditorInput();
        Composite preview = new Composite(getContainer(), SWT.NONE);
        preview.setLayout(new GridLayout());
        Label hint = new Label(preview, SWT.WRAP);
        hint.setText(input.docx ? S3Messages.docx_hint : S3Messages.markdown_hint);
        hint.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        int previewPage = addPage(preview);
        setPageText(previewPage, input.docx ? S3Messages.docx_preview : S3Messages.markdown_preview);
        boolean available = createPreview(preview, input.rendered);
        try {
            int sourcePage = addPage(new S3TextEditor(), input);
            setPageText(sourcePage, S3Messages.markdown_source);
            setActivePage(available ? previewPage : sourcePage);
        } catch (PartInitException e) {
            DBWorkbench.getPlatformUI().showError(S3Messages.title, S3Messages.failed, e);
        }
    }

    private boolean createPreview(@NotNull Composite parent, @NotNull S3MarkdownPreview.Rendered rendered) {
        try {
            Browser browser = new Browser(parent, SWT.NONE);
            browser.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
            browser.setJavascriptEnabled(false);
            browser.addOpenWindowListener(event -> event.required = true);
            browser.addLocationListener(new LocationAdapter() {
                @Override
                public void changing(LocationEvent event) {
                    if ("about:blank".equals(event.location)) {
                        return;
                    }
                    event.doit = false;
                    String target = rendered.links().get(event.location);
                    if (target != null && !ShellUtils.launchProgram(target)) {
                        MessageDialog.openError(getSite().getShell(), S3Messages.title, S3Messages.markdown_link_failed);
                    }
                }
            });
            if (browser.setText(rendered.html(), false)) {
                return true;
            }
            log.error("The browser rejected the S3 Markdown preview");
            browser.dispose();
        } catch (SWTError e) {
            log.error("Cannot initialize the S3 Markdown browser", e);
        }
        Label failure = new Label(parent, SWT.WRAP);
        failure.setText(S3Messages.markdown_unavailable);
        failure.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        return false;
    }

    @Override
    public boolean isDirty() {
        return false;
    }

    @Override
    public void doSave(IProgressMonitor monitor) {
    }

    @Override
    public void doSaveAs() {
    }

    @Override
    public boolean isSaveAsAllowed() {
        return false;
    }
}
