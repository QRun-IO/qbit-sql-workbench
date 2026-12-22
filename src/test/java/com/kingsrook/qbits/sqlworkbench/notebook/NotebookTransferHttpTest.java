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

package com.kingsrook.qbits.sqlworkbench.notebook;


import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.core.type.TypeReference;
import com.kingsrook.qbits.sqlworkbench.BaseSqlWorkbenchTest;
import com.kingsrook.qbits.sqlworkbench.SqlWorkbenchRuntime;
import com.kingsrook.qbits.sqlworkbench.SystemUser;
import com.kingsrook.qbits.sqlworkbench.metadata.SqlWorkbenchRecordActionsMetaDataProducer;
import com.kingsrook.qbits.sqlworkbench.model.SqlWorkbenchNotebook;
import com.kingsrook.qbits.sqlworkbench.model.SqlWorkbenchNotebookVersion;
import com.kingsrook.qbits.sqlworkbench.processes.SqlWorkbenchRecordActionSteps;
import com.kingsrook.qqq.backend.core.actions.tables.QueryAction;
import com.kingsrook.qqq.backend.core.context.QContext;
import com.kingsrook.qqq.backend.core.exceptions.QBadRequestException;
import com.kingsrook.qqq.backend.core.exceptions.QPermissionDeniedException;
import com.kingsrook.qqq.backend.core.instances.AbstractQQQApplication;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QCriteriaOperator;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QFilterCriteria;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QFilterOrderBy;
import com.kingsrook.qqq.backend.core.model.actions.tables.query.QQueryFilter;
import com.kingsrook.qqq.backend.core.model.data.QRecord;
import com.kingsrook.qqq.backend.core.model.metadata.QInstance;
import com.kingsrook.qqq.backend.core.utils.JsonUtils;
import com.kingsrook.qqq.middleware.javalin.QApplicationJavalinServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


/*******************************************************************************
 ** Giving a notebook to another owner, over real HTTP (Javalin on a random
 ** port, the QQQ UI API's own process and table routes, MOCK authentication
 ** with the sessionId cookie choosing the test user).
 **
 ** The owner is not an editable field, so no save sets it, for anyone: an
 ** administrator runs the Transfer Notebook action, and nobody else can.
 ** These tests hold on a QQQ core that itself refuses a person's write of a
 ** field that is not editable, and on one that does not: the action writes
 ** the owner as the qbit's own write, and a save that would change the owner
 ** is refused either by the core or by the notebook's table customizer, with
 ** the same status.
 *******************************************************************************/
class NotebookTransferHttpTest extends BaseSqlWorkbenchTest
{
   private static final String OWNER     = WRITER;
   private static final String NEW_OWNER = OTHER_READER;
   private static final String PROCESS   = SqlWorkbenchRecordActionsMetaDataProducer.TRANSFER_NOTEBOOK;

   private QApplicationJavalinServer javalin;
   private String                    base;
   private final HttpClient          client = HttpClient.newHttpClient();

   private Integer notebookId;



   /*******************************************************************************
    ** One notebook of OWNER's, then the server over the same instance.
    *******************************************************************************/
   @BeforeEach
   void startServer() throws Exception
   {
      NotebookService notebooks = new NotebookService(SqlWorkbenchRuntime.get(qInstance));
      notebookId = (Integer) notebooks.create(Map.of("title", "Payroll", "cells", List.of(Map.of("cellKey", "c1", "cellType", "SQL", "content", "SELECT 1"))), as(OWNER)).get("id");

      QContext.clear();
      javalin = new QApplicationJavalinServer(new AbstractQQQApplication()
      {
         /*******************************************************************************
          ** Serve the same instance and runtime prepared by the test fixture.
          *******************************************************************************/
         @Override
         public QInstance defineQInstance()
         {
            return (qInstance);
         }
      }).withPort(0).withServeFrontendNext(false).withServeFrontendMaterialDashboard(false)
         .withServeLegacyUnversionedMiddlewareAPI(false).withStrictUiApiRoutes(true);
      javalin.start();
      base = "http://localhost:" + javalin.getBoundPort() + "/qqq/v1";
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @AfterEach
   void stopServer()
   {
      javalin.stop();
   }



   /*******************************************************************************
    ** An administrator runs the action: the notebook changes hands, the owner
    ** name follows, and a version records who transferred it, from whom and
    ** to whom. The previous owner no longer sees it; the new owner changes it.
    *******************************************************************************/
   @Test
   void anAdministratorTransfersANotebookWithTheAction() throws Exception
   {
      Map<String, Object> result = transfer(ADMIN, notebookId, "  " + NEW_OWNER + " ");
      assertThat(result.get("type")).as(String.valueOf(result)).isEqualTo("COMPLETE");
      assertThat(String.valueOf(values(result).get(SqlWorkbenchRecordActionSteps.RESULT_MESSAGE))).isEqualTo("Transferred \"Payroll\" from " + OWNER + " to " + NEW_OWNER + ".");

      QRecord stored = notebook();
      assertThat(stored.getValueString("ownerUserId")).isEqualTo(NEW_OWNER);
      assertThat(stored.getValueString("ownerName")).isEqualTo(NEW_OWNER);
      assertThat(stored.getValueString("title")).isEqualTo("Payroll");
      assertThat(stored.getValueInteger("currentVersion")).isEqualTo(2);

      List<QRecord> versions = versions();
      assertThat(versions).hasSize(2);
      assertThat(versions.get(1).getValueString("comment")).isEqualTo("Transferred from " + OWNER + " to " + NEW_OWNER);
      assertThat(versions.get(1).getValueString("savedByUserId")).as("who transferred it").isEqualTo(ADMIN);
      assertThat(versions.get(1).getValueString("contentJson")).as("the content is the same").isEqualTo(versions.get(0).getValueString("contentJson"));

      assertThat(send("GET", "/table/" + SqlWorkbenchNotebook.TABLE_NAME + "/" + notebookId, OWNER, null).statusCode()).as("the previous owner").isEqualTo(404);
      assertThat(send("GET", "/table/" + SqlWorkbenchNotebook.TABLE_NAME + "/" + notebookId, NEW_OWNER, null).statusCode()).as("the new owner").isEqualTo(200);
      HttpResponse<String> renamed = save(NEW_OWNER, Map.of("title", "Payroll 2"));
      assertThat(renamed.statusCode()).as(renamed.body()).isEqualTo(200);
      assertThat(notebook().getValueString("title")).isEqualTo("Payroll 2");
      assertThat(save(OWNER, Map.of("title", "Mine again")).statusCode()).as("the previous owner's save").isGreaterThanOrEqualTo(400);
      assertThat(notebook().getValueString("title")).isEqualTo("Payroll 2");
   }



   /*******************************************************************************
    ** No save sets the owner: not an administrator's, and not the owner's.
    ** The whole save is refused and nothing of it is stored. An
    ** administrator's is answered with 400 (they pass the record lock, so
    ** the refusal is the field's). The owner's is refused as well: with 400
    ** by a core that holds a person's save to the fields that are not
    ** editable, and by the owner record lock (which such a core never
    ** reaches, and which an older one answers with a 500) otherwise. A save
    ** that sends the stored owner back with a change is stored.
    *******************************************************************************/
   @Test
   void aSaveDoesNotSetTheOwner() throws Exception
   {
      for(String user : List.of(ADMIN, OWNER))
      {
         HttpResponse<String> owner = save(user, Map.of("ownerUserId", NEW_OWNER));
         HttpResponse<String> withATitle = save(user, Map.of("title", "Taken", "ownerUserId", NEW_OWNER, "ownerName", "Forged"));
         if(ADMIN.equals(user))
         {
            assertThat(owner.statusCode()).as(user + ": " + owner.body()).isEqualTo(400);
            assertThat(withATitle.statusCode()).as(user + ": " + withATitle.body()).isEqualTo(400);
         }
         else
         {
            assertThat(owner.statusCode()).as(user + ": " + owner.body()).isGreaterThanOrEqualTo(400);
            assertThat(withATitle.statusCode()).as(user + ": " + withATitle.body()).isGreaterThanOrEqualTo(400);
         }

         QRecord stored = notebook();
         assertThat(stored.getValueString("ownerUserId")).as(user).isEqualTo(OWNER);
         assertThat(stored.getValueString("ownerName")).as(user).isEqualTo("Name of " + OWNER);
         assertThat(stored.getValueString("title")).as(user + ": not even the title is stored").isEqualTo("Payroll");
      }
      assertThat(versions()).as("no version for a refused save").hasSize(1);

      Map<String, Object> wholeRecord = new LinkedHashMap<>();
      wholeRecord.put("id", notebookId);
      wholeRecord.put("title", "Payroll, renamed");
      wholeRecord.put("ownerUserId", OWNER);
      wholeRecord.put("ownerName", "Name of " + OWNER);
      HttpResponse<String> sentBack = save(ADMIN, wholeRecord);
      assertThat(sentBack.statusCode()).as(sentBack.body()).isEqualTo(200);
      assertThat(notebook().getValueString("title")).isEqualTo("Payroll, renamed");
      assertThat(notebook().getValueString("ownerUserId")).isEqualTo(OWNER);
      assertThat(notebook().getValueString("ownerName")).isEqualTo("Name of " + OWNER);
   }



   /*******************************************************************************
    ** Nobody but an administrator runs the action: not the owner, not another
    ** user of the workbench, not someone without access to it.
    *******************************************************************************/
   @Test
   void onlyAnAdministratorRunsTheAction() throws Exception
   {
      for(String user : List.of(OWNER, NEW_OWNER, "nobody-1"))
      {
         HttpResponse<String> init = init(user, notebookId);
         assertThat(init.statusCode()).as(user + ": " + init.body()).isEqualTo(403);
      }
      assertThat(notebook().getValueString("ownerUserId")).isEqualTo(OWNER);
      assertThat(versions()).hasSize(1);

      /////////////////////////////////////////////////////////////////////////
      // and the service refuses whoever reaches it some other way: the      //
      // owner, in their own session, cannot give their notebook away        //
      /////////////////////////////////////////////////////////////////////////
      NotebookService notebooks = new NotebookService(SqlWorkbenchRuntime.get(qInstance));
      assertThatThrownBy(() -> notebooks.transfer(notebookId, NEW_OWNER, as(OWNER))).isInstanceOf(QPermissionDeniedException.class).hasMessageContaining("Only an administrator");
      assertThat(notebook().getValueString("ownerUserId")).isEqualTo(OWNER);
   }



   /*******************************************************************************
    ** The action needs a new owner, who is not the current one, and a
    ** notebook that exists; a refusal says why and changes nothing.
    *******************************************************************************/
   @Test
   void theActionRefusesWhatIsNotATransfer() throws Exception
   {
      Map<String, Object> blank = transfer(ADMIN, notebookId, "   ");
      assertThat(blank.get("type")).as(String.valueOf(blank)).isEqualTo("ERROR");
      assertThat(String.valueOf(blank.get("error"))).contains("A new owner is required.");

      Map<String, Object> same = transfer(ADMIN, notebookId, OWNER);
      assertThat(same.get("type")).as(String.valueOf(same)).isEqualTo("ERROR");
      assertThat(String.valueOf(same.get("error"))).contains("already owns this notebook");

      Map<String, Object> tooLong = transfer(ADMIN, notebookId, "x".repeat(256));
      assertThat(tooLong.get("type")).as(String.valueOf(tooLong)).isEqualTo("ERROR");
      assertThat(String.valueOf(tooLong.get("error"))).contains("too long");

      Map<String, Object> missing = transfer(ADMIN, notebookId + 1000, NEW_OWNER);
      assertThat(missing.get("type")).as(String.valueOf(missing)).isEqualTo("ERROR");

      assertThat(notebook().getValueString("ownerUserId")).isEqualTo(OWNER);
      assertThat(versions()).hasSize(1);

      NotebookService notebooks = new NotebookService(SqlWorkbenchRuntime.get(qInstance));
      assertThatThrownBy(() -> notebooks.transfer(notebookId, null, as(ADMIN))).isInstanceOf(QBadRequestException.class);
   }



   /*******************************************************************************
    ** Run the action as a user: init with the selected notebook, then the
    ** input form's step with the new owner. Returns the last response.
    *******************************************************************************/
   private Map<String, Object> transfer(String user, Integer id, String newOwnerUserId) throws Exception
   {
      HttpResponse<String> init = init(user, id);
      assertThat(init.statusCode()).as(init.body()).isEqualTo(200);
      Map<String, Object> started = json(init);
      assertThat(started.get("nextStep")).as(init.body()).isEqualTo("input");

      String values = JsonUtils.toJson(Map.of(SqlWorkbenchRecordActionSteps.NEW_OWNER_USER_ID, newOwnerUserId));
      HttpResponse<String> step = send("POST", "/processes/" + PROCESS + "/" + started.get("processUUID") + "/step/input", user,
         "stepTimeoutMillis=60000&values=" + URLEncoder.encode(values, StandardCharsets.UTF_8));
      assertThat(step.statusCode()).as(step.body()).isEqualTo(200);
      return (json(step));
   }



   /*******************************************************************************
    ** Start the action on one notebook.
    *******************************************************************************/
   private HttpResponse<String> init(String user, Integer id) throws Exception
   {
      return (send("POST", "/processes/" + PROCESS + "/init", user, "stepTimeoutMillis=60000&recordsParam=recordIds&recordIds=" + id));
   }



   /*******************************************************************************
    ** A save of the notebook through the table route (a JSON body).
    *******************************************************************************/
   private HttpResponse<String> save(String user, Map<String, Object> values) throws Exception
   {
      HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/table/" + SqlWorkbenchNotebook.TABLE_NAME + "/" + notebookId))
         .header("Cookie", "sessionId=" + user)
         .header("Content-Type", "application/json")
         .method("PATCH", HttpRequest.BodyPublishers.ofString(JsonUtils.toJson(values)))
         .build();
      return (client.send(request, HttpResponse.BodyHandlers.ofString()));
   }



   /*******************************************************************************
    ** A request with an optional url-encoded form body.
    *******************************************************************************/
   private HttpResponse<String> send(String method, String path, String user, String form) throws Exception
   {
      HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path)).header("Cookie", "sessionId=" + user);
      if(form != null)
      {
         builder.header("Content-Type", "application/x-www-form-urlencoded");
      }
      builder.method(method, form == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(form));
      return (client.send(builder.build(), HttpResponse.BodyHandlers.ofString()));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   private static Map<String, Object> json(HttpResponse<String> response) throws Exception
   {
      return (JsonUtils.toObject(response.body(), new TypeReference<Map<String, Object>>() {}));
   }



   /*******************************************************************************
    **
    *******************************************************************************/
   @SuppressWarnings("unchecked")
   private static Map<String, Object> values(Map<String, Object> processResponse)
   {
      return ((Map<String, Object>) processResponse.get("values"));
   }



   /*******************************************************************************
    ** The notebook as stored (read as the system).
    *******************************************************************************/
   private QRecord notebook() throws Exception
   {
      loginAs(READER);
      return (SystemUser.call(() -> QueryAction.execute(SqlWorkbenchNotebook.TABLE_NAME, new QQueryFilter(new QFilterCriteria("id", QCriteriaOperator.EQUALS, notebookId))).get(0)));
   }



   /*******************************************************************************
    ** The notebook's versions, oldest first (read as the system).
    *******************************************************************************/
   private List<QRecord> versions() throws Exception
   {
      loginAs(READER);
      return (SystemUser.call(() -> QueryAction.execute(SqlWorkbenchNotebookVersion.TABLE_NAME, new QQueryFilter(new QFilterCriteria("notebookId", QCriteriaOperator.EQUALS, notebookId))
         .withOrderBy(new QFilterOrderBy("versionNumber")))));
   }
}
