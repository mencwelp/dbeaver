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
import org.eclipse.core.runtime.PlatformObject;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Canvas;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorSite;
import org.eclipse.ui.IPersistableElement;
import org.eclipse.ui.PartInitException;
import org.eclipse.ui.part.EditorPart;
import org.jkiss.dbeaver.ext.duckdb.s3.S3DocumentPreview;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.swt.ImageConverter;

public class S3DocumentEditor extends EditorPart {
    public static final String ID = "org.jkiss.dbeaver.ext.duckdb.ui.s3.document";

    static final class Input extends PlatformObject implements IEditorInput {
        final String name;
        final S3DocumentPreview.Kind kind;
        final byte[] bytes;
        ImageData first;
        final int count;

        Input(String name, S3DocumentPreview.Kind kind, byte[] bytes, ImageData first, int count) {
            this.name = name;
            this.kind = kind;
            this.bytes = bytes;
            this.first = first;
            this.count = count;
        }

        @Override public boolean exists() { return false; }
        @Override public String getName() { return name + " [" + S3Messages.readonly + "]"; }
        @Override public ImageDescriptor getImageDescriptor() { return null; }
        @Override public IPersistableElement getPersistable() { return null; }
        @Override public String getToolTipText() { return name; }
    }

    private Canvas canvas;
    private Label status;
    private Button previous;
    private Button next;
    private Image image;
    private int page;
    private int count;

    @Override
    public void init(IEditorSite site, IEditorInput input) throws PartInitException {
        if (!(input instanceof Input)) throw new PartInitException("Invalid S3 document input");
        setSite(site);
        setInput(input);
        setPartName(input.getName());
    }

    @Override
    public void createPartControl(Composite parent) {
        parent.setLayout(new GridLayout(3, false));
        Label hint = new Label(parent, SWT.WRAP);
        hint.setText(S3Messages.document_hint);
        hint.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false, 3, 1));
        previous = new Button(parent, SWT.PUSH);
        previous.setText(S3Messages.document_previous);
        previous.addListener(SWT.Selection, event -> load(page - 1));
        status = new Label(parent, SWT.NONE);
        status.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, true, false));
        next = new Button(parent, SWT.PUSH);
        next.setText(S3Messages.document_next);
        next.addListener(SWT.Selection, event -> load(page + 1));
        canvas = new Canvas(parent, SWT.DOUBLE_BUFFERED);
        canvas.setBackground(parent.getDisplay().getSystemColor(SWT.COLOR_WHITE));
        canvas.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1));
        canvas.addPaintListener(event -> {
            if (image == null || image.isDisposed()) return;
            var source = image.getBounds();
            var area = canvas.getClientArea();
            if (area.width <= 0 || area.height <= 0) return;
            double scale = Math.min((double) area.width / source.width, (double) area.height / source.height);
            int width = Math.max(1, (int) (source.width * scale));
            int height = Math.max(1, (int) (source.height * scale));
            event.gc.setInterpolation(SWT.HIGH);
            event.gc.drawImage(image, 0, 0, source.width, source.height,
                (area.width - width) / 2, (area.height - height) / 2, width, height);
        });
        Input input = (Input) getEditorInput();
        show(input.first, 0, input.count);
        input.first = null;
    }

    private void load(int requested) {
        previous.setEnabled(false);
        next.setEnabled(false);
        Input input = (Input) getEditorInput();
        S3BrowserMenu.job(S3Messages.loading, monitor -> {
            try {
                S3DocumentPreview.Page rendered = S3DocumentPreview.page(input.bytes, input.kind, requested);
                ImageData data = ImageConverter.convertToImageData(rendered.image());
                UIUtils.asyncExec(() -> {
                    if (!canvas.isDisposed()) show(data, requested, rendered.count());
                });
            } finally {
                UIUtils.asyncExec(() -> {
                    if (!canvas.isDisposed()) updateControls();
                });
            }
        });
    }

    private void show(ImageData data, int number, int pageCount) {
        Image replacement = new Image(canvas.getDisplay(), data);
        if (image != null) image.dispose();
        image = replacement;
        page = number;
        count = pageCount;
        updateControls();
        canvas.redraw();
    }

    private void updateControls() {
        status.setText(NLS.bind(S3Messages.document_page, page + 1, count));
        previous.setEnabled(page > 0);
        next.setEnabled(page + 1 < count);
        status.getParent().layout();
    }

    @Override public void setFocus() { canvas.setFocus(); }
    @Override public void doSave(IProgressMonitor monitor) {}
    @Override public void doSaveAs() {}
    @Override public boolean isDirty() { return false; }
    @Override public boolean isSaveAsAllowed() { return false; }

    @Override
    public void dispose() {
        if (image != null) image.dispose();
        super.dispose();
    }
}
