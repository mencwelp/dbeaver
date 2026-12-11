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

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.ui.PartInitException;
import org.jkiss.dbeaver.model.navigator.DBNProject;
import org.jkiss.dbeaver.model.navigator.DBNRoot;
import org.jkiss.dbeaver.runtime.DBWorkbench;
import org.jkiss.dbeaver.ui.UIUtils;
import org.jkiss.dbeaver.ui.navigator.project.ProjectExplorerView;

public class S3OpenBrowserHandler extends AbstractHandler {
    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        try {
            ProjectExplorerView view = (ProjectExplorerView) UIUtils.getActiveWorkbenchWindow().getActivePage()
                .showView(ProjectExplorerView.VIEW_ID);
            DBNRoot root = DBWorkbench.getPlatform().getNavigatorModel().getRoot();
            DBNProject project = root.getProjectNode(DBWorkbench.getPlatform().getWorkspace().getActiveProject());
            S3Node node = project == null ? root.getExtraNode(S3Node.class) : project.getExtraNode(S3Node.class);
            if (node == null) {
                throw new ExecutionException("S3 browser node is unavailable");
            }
            view.getNavigatorViewer().setSelection(new StructuredSelection(node), true);
            view.getNavigatorViewer().expandToLevel(node, 1);
        } catch (PartInitException e) {
            throw new ExecutionException("Cannot open S3 browser", e);
        }
        return null;
    }
}
