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
package org.jkiss.dbeaver.ext.snowflake.tasks;

import org.jkiss.dbeaver.ext.generic.model.GenericTable;
import org.jkiss.dbeaver.model.DBPEvaluationContext;
import org.jkiss.dbeaver.model.edit.DBEPersistAction;
import org.jkiss.dbeaver.model.exec.DBCSession;
import org.jkiss.junit.DBeaverUnitTest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class SnowflakeToolTableTruncateTest extends DBeaverUnitTest {

    @Test
    public void usesFullyQualifiedQuotedTableName() {
        GenericTable table = mock(GenericTable.class);
        when(table.getFullyQualifiedName(DBPEvaluationContext.DDL))
            .thenReturn("\"Other Database\".\"Mixed Schema\".\"Table \"\"name\"\"\"");
        SnowflakeToolTableTruncate tool = new SnowflakeToolTableTruncate();
        List<DBEPersistAction> queries = new ArrayList<>();

        tool.generateObjectQueries(mock(DBCSession.class), tool.createToolSettings(), queries, table);

        assertEquals(1, queries.size());
        assertEquals("TRUNCATE TABLE \"Other Database\".\"Mixed Schema\".\"Table \"\"name\"\"\"", queries.getFirst().getScript());
    }
}
