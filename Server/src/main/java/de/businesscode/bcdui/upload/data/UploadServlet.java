/*
  Copyright 2010-2026 BusinessCode GmbH, Germany

  Licensed under the Apache License, Version 2.0 (the "License");
  you may not use this file except in compliance with the License.
  You may obtain a copy of the License at

  http://www.apache.org/licenses/LICENSE-2.0

  Unless required by applicable law or agreed to in writing, software
  distributed under the License is distributed on an "AS IS" BASIS,
  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
  See the License for the specific language governing permissions and
  limitations under the License.
*/
package de.businesscode.bcdui.upload.data;

import de.businesscode.bcdui.toolbox.Configuration;
import de.businesscode.util.jdbc.Closer;
import de.businesscode.util.jdbc.DatabaseCompatibility;
import java.sql.Connection;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import jakarta.servlet.ServletException;
import jakarta.servlet.annotation.MultipartConfig;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.Part;

import org.apache.commons.io.IOUtils;
import org.apache.shiro.SecurityUtils;

import de.businesscode.bcdui.binding.BindingSet;
import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.binding.exc.BindingException;
import de.businesscode.bcdui.subjectsettings.SecurityHelper;
import de.businesscode.bcdui.upload.data.steps.IUploadStep;
import de.businesscode.bcdui.upload.data.steps.Upload2TargetBs;
import de.businesscode.bcdui.upload.data.steps.UploadBindingItemValidate;
import de.businesscode.bcdui.upload.data.steps.UploadCleanup;
import de.businesscode.bcdui.upload.data.steps.UploadErrorDownload;
import de.businesscode.bcdui.upload.data.steps.UploadHeuristic;
import de.businesscode.bcdui.upload.data.steps.UploadMapping;
import de.businesscode.bcdui.upload.data.steps.UploadNormalization;
import de.businesscode.bcdui.upload.data.steps.UploadServerValues;
import de.businesscode.bcdui.upload.data.steps.UploadToRowCol;
import de.businesscode.sqlengine.SQLEngine;
import java.sql.PreparedStatement;
import java.io.StringReader;
import java.sql.ResultSet;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import de.businesscode.bcdui.web.wrs.RequestOptions;
import de.businesscode.bcdui.wrs.IRequestOptions;
import de.businesscode.bcdui.wrs.load.DataLoader;
import de.businesscode.bcdui.wrs.load.IDataWriter;
import de.businesscode.bcdui.wrs.load.ISqlGenerator;
import de.businesscode.bcdui.wrs.load.Wrq2Sql;
import de.businesscode.util.StandardNamespaceContext;
import de.businesscode.util.xml.SecureXmlFactory;

/**
 * Entry point for all data data upload related steps, supports POST and PUT.
 * A new upload needs at least one target BindingSet in {@value #PARAM_NAME_TARGETBS} the user may upload into, see {@link UploadTargets},
 * a GET with {@value #PARAM_NAME_TARGETS} returns these BindingSets.
 * Only logged-in users are served (401 otherwise). An existing upload can only be accessed by the user who uploaded it
 * or by users with permission bcdUploadTarget:&lt;target BindingSet&gt; or bcdUploadTarget:*, otherwise it is answered as not existing (404).
 * This follows the SubjectFilters of the bcd_dataupload_* BindingSets, which apply to reading them via WrsServlet as well, see {@link #mayAccess}
 * A GET with {@value #PARAM_NAME_DOWNLOAD}=&lt;uploadId&gt; returns the original file of an upload, as long as it is kept in bcd_dataupload_control
 * Add custom steps in web.xml in the following format:
 * &lt;init-param>
     &lt;param-name>Steps&lt;/param-name>
     &lt;param-value>
       MY_STEP_NAME: de.my.package.ClassName;
       MY_STEP_NAME2: de.my.package.ClassName2;
     &lt;/param-value>&lt;
   &lt;/init-para -->
   Such Steps
 *  - need a Constructor getting (UploadControl uc, String userId)
 *  - implement IUploadStep
 *  - if writing, call UploadControl#addStepResult() at the end of their process()
 */
@MultipartConfig
public class UploadServlet extends HttpServlet
{
  public static final String PARAM_NAME_UPLOADID   = "bcdUploadId";
  public static final String PARAM_NAME_STEPS      = "bcdUploadSteps";
  public static final String PARAM_NAME_TARGETBS   = "bcdUploadTargetBs";
  /** If given, the BindingSets the current user may upload into are returned as Wrs with id and their attributes listed in bcdui/bnd/wrsMetaAttribute, see {@link UploadTargets} */
  public static final String PARAM_NAME_TARGETS    = "bcdUploadTargets";
  public static final String PARAM_NAME_DELETE     = "bcdUploadDelete";
  /** Optional comment of the user for the upload, kept in bcd_dataupload_control.user_comment, only taken with the initial upload of the file (multipart) */
  public static final String PARAM_NAME_COMMENT    = "bcdUploadComment";
  /** Upload id whose original file is returned as attachment, under its original name (bcd_dataupload_control.source_name), see {@link #downloadFile} */
  public static final String PARAM_NAME_DOWNLOAD   = "bcdUploadDownload";
  public static final String PARAM_STEPS_SEPARATOR = ",";
  public static final String INIT_PARAM_STEPS      = "Steps";
  public static final String PART_FILENAME         = "bcdUploadfile"; // To be used as file selector input's id in the HTML form
  public static final String PARAM_NAME_FILENAME   = "filename";

  protected static final String ANONYMOUS_ID  = "ANONYMOUS";  // User id if used without Apache Shiro login
  protected Map<String,Class<? extends IUploadStep>> stepImpls = new HashMap<>();

  private static final long serialVersionUID = 2308461522449326659L;


  /**
   * Receives an data upload file and creates an entry in bcd_dataupload_control
   * @param request
   * @param response
   * @throws ServletException
   */
  protected void service(HttpServletRequest request, HttpServletResponse response) throws ServletException {

    // Only logged-in users, needed for the upload permissions and to know the owner of an upload
    if(! SecurityUtils.getSubject().isAuthenticated()) {
      sendError(response, HttpServletResponse.SC_UNAUTHORIZED);
      return;
    }
    final String userId = getUserId();

    // BindingSets the current user may upload into
    if(request.getParameter(PARAM_NAME_TARGETS) != null) {
      writeUploadTargets(response);
      return;
    }

    // Download of the original file of an upload
    String downloadId = request.getParameter(PARAM_NAME_DOWNLOAD);
    if(downloadId != null) {
      if(! mayAccess(downloadId))
        sendError(response, HttpServletResponse.SC_NOT_FOUND);
      else
        downloadFile(downloadId, response);
      return;
    }

    String stepsParam = "";
    String uploadId = null;
    String deleteUploadId = null;
    String targetBs = null;
    String comment = null;
    String fileName = null;
    final UploadControl uc;
    InputStream is = null;
    
    try {
      // Multipart request
      if(request.getContentType() != null && request.getContentType().contains("multipart/form-data")) {
        // Check for steps to be executed
        Part stepsPart = request.getPart(PARAM_NAME_STEPS);
        if(stepsPart != null )
          stepsParam = IOUtils.toString(stepsPart.getInputStream(), StandardCharsets.UTF_8);

        // Check, if an upload Id is given
        Part uploadIdPart = request.getPart(PARAM_NAME_UPLOADID);
        if(uploadIdPart != null )
          uploadId = IOUtils.toString(uploadIdPart.getInputStream(), StandardCharsets.UTF_8);

        // Check, if targetBs are given
        Part targetBsPart = request.getPart(PARAM_NAME_TARGETBS);
        if(targetBsPart != null )
          targetBs = IOUtils.toString(targetBsPart.getInputStream(), StandardCharsets.UTF_8);

        // Comment of the user, only used for a new upload, see below
        Part commentPart = request.getPart(PARAM_NAME_COMMENT);
        if(commentPart != null )
          comment = IOUtils.toString(commentPart.getInputStream(), StandardCharsets.UTF_8);

        // Load the Blob, init a upload control
        Part filePart = request.getPart(PART_FILENAME);
        if(filePart != null) {
          fileName = getMultipartParam(filePart, PARAM_NAME_FILENAME);
          is = filePart.getInputStream();
        }

        // delete data or a given id
        Part deletePart = request.getPart(PARAM_NAME_DELETE);
        if(deletePart != null )
          deleteUploadId = IOUtils.toString(deletePart.getInputStream(), StandardCharsets.UTF_8);

      }
      // Plain HTTP parameter
      else {
        uploadId = request.getParameter(PARAM_NAME_UPLOADID);
        targetBs = request.getParameter(PARAM_NAME_TARGETBS);
        stepsParam = request.getParameter(PARAM_NAME_STEPS);
        deleteUploadId = request.getParameter(PARAM_NAME_DELETE);
      }

      if(deleteUploadId == null && uploadId == null && fileName == null && is == null) {
        response.sendError(HttpServletResponse.SC_BAD_REQUEST);
        throw new ServletException("Upload failed getting HTTP paramaters");
      }

    } catch(IOException ex) {
      throw new ServletException("Upload failed getting HTTP paramaters", ex);
    }

    try {

      if (deleteUploadId != null) {
        if(! mayAccess(deleteUploadId)) {
          sendError(response, HttpServletResponse.SC_NOT_FOUND);
          return;
        }
        try {
          deleteById(deleteUploadId);
          UploadControlSteps steps = new UploadControlSteps(uploadId);
          steps.writeStepsResponse(response.getWriter(), uploadId);
          return;
        }
        catch (Exception e) {
          throw new ServletException("Delete failed.", e);
        }
      }

      // New upload or continuing an existing one?
      else if(uploadId == null && fileName != null && is != null) {
        // Only into allowed targets, checked before the file is stored, see UploadTargets
        if(! isUploadAllowed(targetBs)) {
          response.sendError(HttpServletResponse.SC_FORBIDDEN, "No allowed upload target given in " + PARAM_NAME_TARGETBS);
          return;
        }
        uc = new UploadControl(userId, fileName, targetBs, is);
        uploadId = uc.getUploadId();
        // The comment belongs to the file, it can only be given with the initial upload
        if(comment != null && ! comment.trim().isEmpty())
          uc.setUser_comment(comment.trim());
      } else {
        // Continuing an existing upload (further steps, error download), only own uploads or with permission bcdUploadTarget, see mayAccess
        if(! mayAccess(uploadId)) {
          sendError(response, HttpServletResponse.SC_NOT_FOUND);
          return;
        }
        uc = new UploadControl(uploadId);
      }
      // Steps may use other steps, which a project may replace, see UploadControl.createStep()
      uc.setStepImpls(stepImpls);

      // Download errors or execute list of steps?
      final List<String> stepIds = Arrays.asList(stepsParam.split(PARAM_STEPS_SEPARATOR));
      stepIds.replaceAll(String::trim);
      PrintWriter writer = response.getWriter();
      if(UploadErrorDownload.STEP_ID.equals(stepIds.get(0))) {
        response.setContentType("text/csv; charset=UTF-8");
        UploadErrorDownload ued = new UploadErrorDownload(uc, writer);
        ued.process();
      } else {
        response.setContentType("text/xml; charset=UTF-8");
        // The let's process all requested steps
        for (String stepId : stepIds) {
          try {
            Class<? extends IUploadStep> stepImplClass = stepImpls.get(stepId);
            final IUploadStep stepImpl;
            try {
              stepImpl = stepImplClass.getConstructor(UploadControl.class, String.class).newInstance(uc, userId);
            } catch (Exception ex ) {
              throw new UploadException(stepId, UploadException.Reason.FAILED_INSTANTIATE_STEP, ex);
            }
            stepImpl.setParams(request.getParameterMap());
            stepImpl.process();
          } catch(SQLException | IOException ex) {
            throw new UploadException(stepId, UploadException.Reason.SQL_IO_EXCEPTION, ex);
          }
          // A step ending with ERROR or ABORT leaves incomplete data, like no rows for a file which could not be read, so the following steps are not run
          UploadControl.ReturnCode lastRc = uc.getLastStepReturnCode();
          if(lastRc != null && lastRc.getValue() >= UploadControl.ReturnCode.ERROR.getValue())
            break;
        }
      }
      uc.close();
      UploadControlSteps steps = new UploadControlSteps(uploadId);
      steps.writeStepsResponse(writer, uploadId);

    } catch(UploadException e) {
      throw new ServletException("Upload failed. Step: " + e.stepId, e);
    } catch(SQLException | IOException e) {
      throw new ServletException("Upload failed.", e);
    }
  }

  /**
   *
   * @return userId (or a predefined string {@link #ANONYMOUS_ID}) if no user is known
   */
  protected String getUserId() {
    final String userId = SecurityHelper.getUserId(SecurityUtils.getSubject());
    return userId == null ? ANONYMOUS_ID : userId;
  }

  /**
   * @param targetBs target BindingSet(s) given with a new upload
   * @return true if at least one is given and the current user may upload into each of them, see {@link UploadTargets}
   * @throws ServletException
   */
  protected boolean isUploadAllowed(String targetBs) throws ServletException {
    try {
      return UploadTargets.areAllowed(targetBs);
    } catch(BindingException e) {
      throw new ServletException("Checking the upload targets failed", e);
    }
  }

  /**
   * Writes the BindingSets the current user may upload into, see {@link UploadTargets#writeAllowedAsWrs}
   * @param response
   * @throws ServletException
   */
  protected void writeUploadTargets(HttpServletResponse response) throws ServletException {
    try {
      response.setContentType("text/xml; charset=UTF-8");
      UploadTargets.writeAllowedAsWrs(response.getWriter());
    } catch(IOException | BindingException e) {
      throw new ServletException("Writing the upload targets failed", e);
    }
  }

  // Wrq for mayAccess, the value of the filter expression is set per call
  private static final String ACCESS_WRQ =
      "<WrsRequest xmlns='http://www.businesscode.de/schema/bcdui/wrs-request-1.0.0' xmlns:f='http://www.businesscode.de/schema/bcdui/filter-1.0.0'>"
    + "<Select><Columns><C bRef='uploadId'/></Columns><From><BindingSet>bcd_dataupload_control</BindingSet></From>"
    + "<Filter><f:Expression bRef='uploadId' op='='/></Filter></Select></WrsRequest>";

  /**
   * Access to an existing upload is decided by the SubjectFilters of bcd_dataupload_control, the same as for reading it via WrsServlet:
   * the user who uploaded it (filter type bcdUploadOwner) or users with permission bcdUploadTarget:&lt;target BindingSet&gt; or bcdUploadTarget:* (filter type bcdUploadTarget).
   * Uploads whose target is not decided yet (still a list of candidates) can only be accessed by the uploader and with bcdUploadTarget:*
   * @param uploadId
   * @return false if the upload does not exist or the user may not access it, both lead to the same answer (404), so it cannot be told apart
   * @throws ServletException
   */
  protected boolean mayAccess(String uploadId) throws ServletException {
    if(uploadId == null || uploadId.isBlank())
      return false;
    try {
      // Wrq selecting the upload, its SubjectFilters are applied by Wrq2Sql
      Document wrq = SecureXmlFactory.newDocumentBuilderFactory().newDocumentBuilder().parse(new InputSource(new StringReader(ACCESS_WRQ)));
      // Set the value via DOM, not by string concatenation, so a crafted uploadId cannot change the request. It becomes a bound parameter
      ((Element)wrq.getElementsByTagNameNS(StandardNamespaceContext.FILTER_NAMESPACE, "Expression").item(0)).setAttribute("value", uploadId);

      IRequestOptions options = new RequestOptions(1);
      options.setRequestDoc(wrq);
      final boolean[] found = { false };
      IDataWriter dataWriter = new IDataWriter() {
        @Override public void write(IRequestOptions o, ISqlGenerator g, ResultSet rs, long duration) throws Exception { found[0] = rs.next(); }
        @Override public void close() {}
        @Override public int getRowCount() { return found[0] ? 1 : 0; }
        @Override public int getColumnsCount() { return 1; }
      };
      new DataLoader(options, new Wrq2Sql(options), dataWriter).run();
      return found[0];
    } catch(Exception e) {
      throw new ServletException("Checking access to upload " + uploadId + " failed", e);
    }
  }

  /**
   * @param response
   * @param statusCode HTTP status like {@link HttpServletResponse#SC_NOT_FOUND}
   * @throws ServletException
   */
  protected void sendError(HttpServletResponse response, int statusCode) throws ServletException {
    try {
      response.sendError(statusCode);
    } catch(IOException e) {
      throw new ServletException("Sending status " + statusCode + " failed", e);
    }
  }

  /**
   * Retrieve the filename of the data upload file from http header
   * @param part
   * @param paramName
   * @return
   */
  protected String getMultipartParam(final Part part, final String paramName) {
    if(part == null)
      return null;
    final String[] partHeaders = part.getHeader("content-disposition").split(";");
    for (String content: partHeaders) {
      if (content.trim().startsWith(paramName)) {
        return content.substring( content.indexOf('=') + 1).trim().replace("\"", "");
      }
    }
    return null;
  }

  @Override
  public void init() throws ServletException {
    super.init();
    // Registered under their STEP_ID, which is also the name of their step result, so requesting and reading a step use the same name
    stepImpls.put(UploadCleanup.STEP_ID,             UploadCleanup.class);
    stepImpls.put(UploadToRowCol.STEP_ID,            UploadToRowCol.class);
    stepImpls.put(UploadHeuristic.STEP_ID,           UploadHeuristic.class);
    stepImpls.put(UploadMapping.STEP_ID,             UploadMapping.class);
    stepImpls.put(UploadServerValues.STEP_ID,        UploadServerValues.class);
    stepImpls.put(UploadNormalization.STEP_ID,       UploadNormalization.class);
    stepImpls.put(UploadBindingItemValidate.STEP_ID, UploadBindingItemValidate.class);
    stepImpls.put(Upload2TargetBs.STEP_ID,           Upload2TargetBs.class);
    String userSteps = getInitParameter(INIT_PARAM_STEPS);
    if(userSteps == null)
      return;
    for(String mapping: userSteps.split(";")) {
      if(mapping.split(":").length == 2){
        try {
          Class<? extends IUploadStep> clazz = Class.forName(mapping.split(":")[1].trim()).asSubclass(IUploadStep.class);
          stepImpls.put(mapping.split(":")[0].trim(), clazz );
        } catch(Exception ex) {
          throw new ServletException("Upload cation "+mapping.split(":")[1].trim()+" not found");
        }
      }
    }
  }

  public static String getTransformSQL(String sql){
    String fe = new SQLEngine().transform(sql);
    return fe;
  }

  public static Connection getControlConnection() throws Exception{
    BindingSet bs  = Bindings.getInstance().get("bcd_dataupload_control", new ArrayList<String>());
    Connection con = Configuration.getInstance().getManagedConnection(bs.getJdbcResourceName());
    return con;
  }

  /**
   * Writes the original file of an upload (bcd_dataupload_control.file_blob) as attachment with its original name.
   * 404 if the upload or its file does not exist (anymore), see {@link UploadCleanup}
   * @param uploadId
   * @param response
   * @throws ServletException
   */
  protected void downloadFile(String uploadId, HttpServletResponse response) throws ServletException {
    String sql = getTransformSQL("#set( $k = $bindings.bcd_dataupload_control ) SELECT $k.sourceName_, $k.fileBlob_ FROM $k.getPlainTableName() WHERE $k.uploadId_ = ?");
    PreparedStatement ps = null;
    java.sql.ResultSet rs = null;
    try {
      ps = getControlConnection().prepareStatement(sql);
      ps.setString(1, uploadId);
      rs = ps.executeQuery();
      if(! rs.next()) {
        response.sendError(HttpServletResponse.SC_NOT_FOUND);
        return;
      }
      // Read the columns in their order, some drivers do not allow going back to an earlier column
      String sourceName = rs.getString(1);
      InputStream blob = DatabaseCompatibility.getInstance().getBlobInputStream("bcd_dataupload_control", rs, 2);
      if(blob == null) {
        response.sendError(HttpServletResponse.SC_NOT_FOUND);
        return;
      }
      String name = sourceName == null || sourceName.isEmpty() ? uploadId : sourceName;
      String mimeType = getServletContext().getMimeType(name);
      response.setContentType(mimeType != null ? mimeType : "application/octet-stream");
      // ASCII fallback name and the full name per RFC 5987 for umlauts etc.
      String asciiName = name.replaceAll("[^\\x20-\\x7e]", "_").replace("\"", "_");
      response.setHeader("Content-Disposition", "attachment; filename=\"" + asciiName + "\"; filename*=UTF-8''"
          + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
      try(InputStream is = blob) {
        IOUtils.copy(is, response.getOutputStream());
      }
    } catch(Exception ex) {
      throw new ServletException("Download of the file of upload " + uploadId + " failed", ex);
    } finally {
      Closer.closeAllSQLObjects(rs, ps);
    }
  }

  private void deleteById(String uploadId) throws Exception{
    PreparedStatement stm1 = null;
    PreparedStatement stm2 = null;
    PreparedStatement stm3 = null;
    PreparedStatement stm4 = null;
    try {
      String delSQL1 = " #set( $k = $bindings.bcd_dataupload_control ) delete from $k.getPlainTableName() WHERE $k.uploadId_ = ?";
      String delSQL2 = " #set( $k = $bindings.bcd_dataupload_controlstep ) delete from $k.getPlainTableName() WHERE $k.uploadId_ = ?";
      String delSQL3 = " #set( $k = $bindings.bcd_dataupload_rowcol ) delete from $k.getPlainTableName() WHERE $k.uploadId_ = ?";
      String delSQL4 = " #set( $k = $bindings.bcd_dataupload_validation ) delete from $k.getPlainTableName() WHERE $k.uploadId_ = ?";
      Connection con = getControlConnection();
      stm1 = con.prepareStatement(getTransformSQL(delSQL1));
      stm1.setString(1, uploadId);
      stm1.execute();

      stm2 = con.prepareStatement(getTransformSQL(delSQL2));
      stm2.setString(1, uploadId);
      stm2.execute();

      stm3 = con.prepareStatement(getTransformSQL(delSQL3));
      stm3.setString(1, uploadId);
      stm3.execute();

      stm4 = con.prepareStatement(getTransformSQL(delSQL4));
      stm4.setString(1, uploadId);
      stm4.execute();
    }
    finally {
      Closer.closeAllSQLObjects(stm1,stm2,stm3,stm4);
    }
  }
}
