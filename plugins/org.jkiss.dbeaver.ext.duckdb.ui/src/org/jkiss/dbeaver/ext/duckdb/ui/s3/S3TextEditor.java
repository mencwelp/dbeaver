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

import org.eclipse.core.runtime.CoreException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.TextAttribute;
import org.eclipse.jface.text.presentation.IPresentationReconciler;
import org.eclipse.jface.text.presentation.PresentationReconciler;
import org.eclipse.jface.text.rules.*;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.jface.text.source.SourceViewerConfiguration;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Display;
import org.eclipse.ui.IEditorInput;
import org.jkiss.code.NotNull;
import org.jkiss.dbeaver.ext.duckdb.s3.S3TextPreview;
import org.jkiss.dbeaver.model.impl.sql.BasicSQLDialect;
import org.jkiss.dbeaver.ui.editors.StringEditorInput;
import org.jkiss.dbeaver.ui.editors.text.BaseTextEditor;
import org.jkiss.dbeaver.ui.editors.text.FileRefDocumentProvider;

import java.nio.charset.StandardCharsets;

public class S3TextEditor extends BaseTextEditor {
    public static final String ID = "org.jkiss.dbeaver.ext.duckdb.ui.s3.text";

    static class Input extends StringEditorInput {
        private final S3TextPreview.Kind kind;

        Input(@NotNull String name, @NotNull S3TextPreview.Content content) {
            super(name + " [" + S3Messages.readonly + "]", content.text(), true, StandardCharsets.UTF_8.name());
            kind = content.kind();
        }
    }

    public S3TextEditor() {
        setDocumentProvider(new FileRefDocumentProvider());
    }

    @Override
    protected void doSetInput(IEditorInput input) throws CoreException {
        setSourceViewerConfiguration(new SourceViewerConfiguration() {
            @Override
            public IPresentationReconciler getPresentationReconciler(ISourceViewer viewer) {
                PresentationReconciler reconciler = new PresentationReconciler();
                if (input instanceof Input text
                    && (text.kind == S3TextPreview.Kind.SQL || text.kind == S3TextPreview.Kind.MARKDOWN)) {
                    Display display = Display.getCurrent();
                    Token keyword = new Token(new TextAttribute(display.getSystemColor(SWT.COLOR_DARK_BLUE), null, SWT.BOLD));
                    Token string = new Token(new TextAttribute(display.getSystemColor(SWT.COLOR_DARK_GREEN)));
                    Token comment = new Token(new TextAttribute(display.getSystemColor(SWT.COLOR_DARK_GRAY)));
                    WordRule words = new WordRule(new IWordDetector() {
                        @Override
                        public boolean isWordStart(char c) {
                            return Character.isJavaIdentifierStart(c);
                        }
                        @Override
                        public boolean isWordPart(char c) {
                            return Character.isJavaIdentifierPart(c);
                        }
                    }, Token.UNDEFINED, true);
                    for (String word : BasicSQLDialect.INSTANCE.getReservedWords()) {
                        words.addWord(word, keyword);
                    }
                    RuleBasedScanner scanner = new RuleBasedScanner();
                    scanner.setRules(text.kind == S3TextPreview.Kind.MARKDOWN ? new IRule[]{
                        new MultiLineRule("```", "```", string), new MultiLineRule("~~~", "~~~", string),
                        new EndOfLineRule("#", keyword), new EndOfLineRule(">", comment),
                        new SingleLineRule("`", "`", string), new SingleLineRule("**", "**", keyword),
                        new SingleLineRule("__", "__", keyword), new SingleLineRule("[", ")", string)
                    } : new IRule[]{
                        new EndOfLineRule("--", comment), new MultiLineRule("/*", "*/", comment),
                        new SingleLineRule("'", "'", string, '\\'), words
                    });
                    DefaultDamagerRepairer repairer = new DefaultDamagerRepairer(scanner);
                    reconciler.setDamager(repairer, IDocument.DEFAULT_CONTENT_TYPE);
                    reconciler.setRepairer(repairer, IDocument.DEFAULT_CONTENT_TYPE);
                }
                return reconciler;
            }
        });
        super.doSetInput(input);
    }

    @Override
    protected boolean isReadOnly() {
        return true;
    }

    @Override
    public boolean isEditable() {
        return false;
    }

    @Override
    public boolean isSaveAsAllowed() {
        return false;
    }
}
