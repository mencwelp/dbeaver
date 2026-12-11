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
package org.jkiss.dbeaver.model.virtual;

import org.jkiss.code.NotNull;
import org.jkiss.code.Nullable;
import org.jkiss.dbeaver.DBException;
import org.jkiss.dbeaver.model.DBPDataSource;
import org.jkiss.dbeaver.model.DBPDataSourceContainer;
import org.jkiss.dbeaver.model.data.DBDAttributeBinding;
import org.jkiss.dbeaver.model.runtime.DBRProgressMonitor;
import org.jkiss.dbeaver.model.runtime.VoidProgressMonitor;
import org.jkiss.dbeaver.model.struct.DBSEntity;
import org.jkiss.dbeaver.model.struct.DBSObject;
import org.jkiss.junit.DBeaverUnitTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;

public class DBVUtilsTest extends DBeaverUnitTest {
    private DBVModel savedModel;

    @AfterEach
    void disposeSavedModel() {
        if (savedModel != null) {
            savedModel.dispose();
        }
    }

    @Test
    void cachesColumnsForSavedCompositeVirtualKey() throws DBException {
        DBVEntity virtualEntity = savedVirtualEntity(Map.of(
            "constraints", Map.of("VIRTUAL_PK", Map.of("attributes", List.of("ID", "CODE")))
        ));
        DBSEntity entity = entityWithVirtualModel(virtualEntity);
        DBRProgressMonitor monitor = new VoidProgressMonitor();

        DBVUtils.cacheVirtualKeyAttributes(monitor, entity);

        verify(entity).getAttributes(monitor);
    }

    @Test
    void cachesColumnsForSavedAllColumnsVirtualKey() throws DBException {
        DBVEntity virtualEntity = savedVirtualEntity(Map.of(
            "constraints", Map.of("VIRTUAL_PK", Map.of("useAllColumns", true))
        ));
        DBSEntity entity = entityWithVirtualModel(virtualEntity);
        DBRProgressMonitor monitor = new VoidProgressMonitor();

        DBVUtils.cacheVirtualKeyAttributes(monitor, entity);

        verify(entity).getAttributes(monitor);
    }

    @Test
    void doesNotReadMetadataWithoutSavedVirtualEntity() throws DBException {
        DBSEntity entity = entityWithVirtualModel(null);

        DBVUtils.cacheVirtualKeyAttributes(new VoidProgressMonitor(), entity);

        verify(entity, never()).getAttributes(any());
    }

    @Test
    void doesNotCreateOrLoadEmptyVirtualKey() throws DBException {
        DBVEntity virtualEntity = savedVirtualEntity(Map.of());
        DBSEntity entity = entityWithVirtualModel(virtualEntity);

        DBVUtils.cacheVirtualKeyAttributes(new VoidProgressMonitor(), entity);

        verify(entity, never()).getAttributes(any());
        Assertions.assertTrue(virtualEntity.getConstraints().isEmpty());

        virtualEntity.getBestIdentifier();
        DBVUtils.cacheVirtualKeyAttributes(new VoidProgressMonitor(), entity);

        verify(entity, never()).getAttributes(any());
    }

    @Test
    void reportsVirtualKeyMetadataReadFailure() throws DBException {
        DBVEntity virtualEntity = savedVirtualEntity(Map.of(
            "constraints", Map.of("VIRTUAL_PK", Map.of("attributes", List.of("ID")))
        ));
        DBSEntity entity = entityWithVirtualModel(virtualEntity);
        DBException failure = new DBException("Cannot load columns");
        when(entity.getAttributes(any())).thenThrow(failure);

        Assertions.assertSame(failure, Assertions.assertThrows(
            DBException.class,
            () -> DBVUtils.cacheVirtualKeyAttributes(new VoidProgressMonitor(), entity)
        ));
    }

    @NotNull
    private DBVEntity savedVirtualEntity(@NotNull Map<String, Object> definition) {
        savedModel = new DBVModel("test", Map.of(":test", definition));
        return savedModel.getEntity("test", false);
    }

    @NotNull
    private static DBSEntity entityWithVirtualModel(@Nullable DBVEntity virtualEntity) {
        DBSEntity entity = mock(DBSEntity.class);
        DBPDataSource dataSource = mock(DBPDataSource.class);
        DBPDataSourceContainer container = mock(DBPDataSourceContainer.class);
        DBVModel model = mock(DBVModel.class);
        when(entity.getDataSource()).thenReturn(dataSource);
        when(dataSource.getContainer()).thenReturn(container);
        when(container.getVirtualModel()).thenReturn(model);
        when(model.findEntity(entity, false)).thenReturn(virtualEntity);
        return entity;
    }

    @Test
    void evaluatesExtensionNamespaceFunction() {
        var expression = DBVUtils.parseExpression("geo.wktPoint(1, 2)");
        var context = new DBVDataContext(
            mock(DBSObject.class),
            new DBDAttributeBinding[0],
            new Object[0],
            null
        );

        Object result = expression.evaluate(context);

        Assertions.assertNotNull(result);
        Assertions.assertEquals("POINT(1 2)", result.toString());
    }
}
