/*
 * Copyright (c) 2026 Kingsrook, LLC
 * SPDX-License-Identifier: Apache-2.0
 */

/*
 * Copyright 2026 Kingsrook, LLC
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

package com.kingsrook.qbits.sqlworkbench;


import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.kingsrook.qbits.sqlworkbench.engine.ExecutionAuditor;
import com.kingsrook.qbits.sqlworkbench.engine.ExecutionMode;
import com.kingsrook.qbits.sqlworkbench.engine.ExecutionStatus;
import com.kingsrook.qbits.sqlworkbench.model.SqlWorkbenchExecution;
import com.kingsrook.qbits.sqlworkbench.model.SqlWorkbenchNotebookVersion;
import com.kingsrook.qbits.sqlworkbench.model.SqlWorkbenchResultSnapshot;
import com.kingsrook.qbits.sqlworkbench.notebook.NotebookService;
import com.kingsrook.qqq.backend.core.actions.tables.InsertAction;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.actions.tables.UpdateAction;
import com.kingsrook.qqq.backend.core.model.actions.tables.insert.InsertInput;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QFilterCriteria;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.actions.tables.update.UpdateInput;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.data.QRecordEntity;
import com.kingsrook.qqq.backend.core.model.metadata.fields.DynamicDefaultValueBehavior;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldMetaData;
import com.kingsrook.qqq.backend.core.model.metadata.fields.QFieldType;
import com.kingsrook.qqq.backend.core.model.metadata.tables.QTableMetaData;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;


/*******************************************************************************
 ** The QQQ table standard: every table the qbit declares has createDate and
 ** modifyDate (DATE_TIME, not editable, maintained by QQQ's field behaviors),
 ** and the rows the qbit writes itself carry them correctly. Every write the
 ** qbit makes to its own tables goes through QQQ's insert and update actions
 ** (it has no SQL or JDBC writer for them), so the behaviors cover them.
 *******************************************************************************/
class TableStandardDatesTest extends BaseSqlWorkbenchTest
{

   /*******************************************************************************
    ** Iterates the tables the qbit declares, so a table added later without the
    ** two dates fails here.
    *******************************************************************************/
   @Test
   void testEveryTableHasBothDates()
   {
      List<QTableMetaData> tables = qInstance.getTables().values().stream().filter(t -> t.getName().startsWith("sql_workbench_")).toList();
      assertThat(tables).hasSize(6);
      for(QTableMetaData table : tables)
      {
         assertDateField(table, "createDate", DynamicDefaultValueBehavior.CREATE_DATE);
         assertDateField(table, "modifyDate", DynamicDefaultValueBehavior.MODIFY_DATE);
      }
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static void assertDateField(QTableMetaData table, String fieldName, DynamicDefaultValueBehavior behavior)
   {
      assertThat(table.getFields()).as(table.getName() + " has " + fieldName).containsKey(fieldName);
      QFieldMetaData field = table.getField(fieldName);
      assertThat(field.getType()).as(table.getName() + "." + fieldName + " type").isEqualTo(QFieldType.DATE_TIME);
      assertThat(field.getIsEditable()).as(table.getName() + "." + fieldName + " editable").isFalse();
      assertThat(field.getBehaviors()).as(table.getName() + "." + fieldName + " behaviors").contains(behavior);
   }



   /*******************************************************************************
    ** The shipped DDL (docs/ddl/postgres.sql) creates both columns on every table
    ** and carries the upgrade for the three tables that lacked modify_date.
    *******************************************************************************/
   @Test
   void testShippedDdlHasBothColumns() throws Exception
   {
      String ddl = Files.readString(Path.of("docs", "ddl", "postgres.sql"));
      Matcher tables = Pattern.compile("CREATE TABLE IF NOT EXISTS (sql_workbench_\\w+) \\((.*?)\\n\\);", Pattern.DOTALL).matcher(ddl);
      int count = 0;
      while(tables.find())
      {
         count++;
         assertThat(tables.group(2)).as(tables.group(1)).contains("\n   create_date TIMESTAMP WITHOUT TIME ZONE").contains("\n   modify_date TIMESTAMP WITHOUT TIME ZONE");
      }
      assertThat(count).isEqualTo(6);

      for(String table : List.of("sql_workbench_notebook_version", "sql_workbench_result_snapshot", "sql_workbench_execution"))
      {
         assertThat(ddl).contains("ALTER TABLE " + table + " ADD COLUMN IF NOT EXISTS modify_date TIMESTAMP WITHOUT TIME ZONE;");
      }
   }



   /*******************************************************************************
    ** A notebook save writes a version row (the qbit's own bookkeeping, as the
    ** system user): modifyDate is createDate.
    *******************************************************************************/
   @Test
   void testVersionRowDates() throws Exception
   {
      NotebookService service = new NotebookService(SqlWorkbenchRuntime.get(qInstance));
      service.create(Map.of("title", "Dates", "defaultBackendName", BACKEND_NAME), as(READER));

      List<SqlWorkbenchNotebookVersion> versions = SystemUser.call(() -> QueryAction.execute(SqlWorkbenchNotebookVersion.TABLE_NAME, SqlWorkbenchNotebookVersion.class, new QQueryFilter()));
      assertThat(versions).isNotEmpty().allSatisfy(version ->
      {
         assertThat(version.getCreateDate()).isNotNull();
         assertThat(version.getModifyDate()).isEqualTo(version.getCreateDate());
      });
   }



   /*******************************************************************************
    ** The audit row: both dates on insert (equal), then the outcome update moves
    ** modifyDate and leaves createDate.
    *******************************************************************************/
   @Test
   void testExecutionRowDates() throws Exception
   {
      loginAs(READER);
      ExecutionAuditor auditor = new ExecutionAuditor(config);
      SqlWorkbenchExecution execution = new SqlWorkbenchExecution()
         .withExecutionUuid("00000000-0000-0000-0000-000000000001")
         .withUserId(READER)
         .withBackendName(BACKEND_NAME)
         .withMode(ExecutionMode.READ_ONLY.name())
         .withSqlText("SELECT 1")
         .withStartTime(Instant.now());
      Integer id = auditor.start(execution);

      SqlWorkbenchExecution running = fetch(SqlWorkbenchExecution.TABLE_NAME, id, SqlWorkbenchExecution.class);
      assertThat(running.getCreateDate()).isNotNull();
      assertThat(running.getModifyDate()).isEqualTo(running.getCreateDate());

      Thread.sleep(20);
      auditor.finish(execution, ExecutionStatus.SUCCEEDED, Instant.now(), 1, null, false, null);

      SqlWorkbenchExecution finished = fetch(SqlWorkbenchExecution.TABLE_NAME, id, SqlWorkbenchExecution.class);
      assertThat(finished.getCreateDate()).isEqualTo(running.getCreateDate());
      assertThat(finished.getModifyDate()).isAfter(running.getModifyDate());
   }



   /*******************************************************************************
    ** A pinned result: both dates on insert; a label edit moves modifyDate only.
    *******************************************************************************/
   @Test
   void testSnapshotRowDates() throws Exception
   {
      NotebookService service    = new NotebookService(SqlWorkbenchRuntime.get(qInstance));
      Integer         notebookId = (Integer) service.create(Map.of("title", "Pins", "defaultBackendName", BACKEND_NAME), as(READER)).get("id");
      Integer snapshotId = SystemUser.call(() -> new InsertAction().execute(new InsertInput(SqlWorkbenchResultSnapshot.TABLE_NAME)
         .withRecordEntity(new SqlWorkbenchResultSnapshot().withNotebookId(notebookId).withLabel("one"))).getRecords().get(0).getValueInteger("id"));

      SqlWorkbenchResultSnapshot inserted = fetch(SqlWorkbenchResultSnapshot.TABLE_NAME, snapshotId, SqlWorkbenchResultSnapshot.class);
      assertThat(inserted.getCreateDate()).isNotNull();
      assertThat(inserted.getModifyDate()).isNotNull();

      Thread.sleep(20);
      SystemUser.call(() -> new UpdateAction().execute(new UpdateInput(SqlWorkbenchResultSnapshot.TABLE_NAME)
         .withRecord(new QRecord().withValue("id", snapshotId).withValue("label", "two"))));

      SqlWorkbenchResultSnapshot updated = fetch(SqlWorkbenchResultSnapshot.TABLE_NAME, snapshotId, SqlWorkbenchResultSnapshot.class);
      assertThat(updated.getCreateDate()).isEqualTo(inserted.getCreateDate());
      assertThat(updated.getModifyDate()).isAfter(inserted.getModifyDate());
   }



   /*******************************************************************************
    ** One row, read as the system user.
    *******************************************************************************/
   private static <T extends QRecordEntity> T fetch(String table, Integer id, Class<T> type) throws Exception
   {
      List<T> rows = SystemUser.call(() -> QueryAction.execute(table, type, new QQueryFilter(new QFilterCriteria("id", QCriteriaOperator.EQUALS, id))));
      assertThat(rows).hasSize(1);
      return (rows.get(0));
   }
}
