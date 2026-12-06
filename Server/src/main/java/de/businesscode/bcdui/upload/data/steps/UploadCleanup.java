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
package de.businesscode.bcdui.upload.data.steps;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Calendar;

import de.businesscode.bcdui.toolbox.Configuration;
import de.businesscode.bcdui.upload.data.UploadControl;
import de.businesscode.bcdui.upload.data.UploadControl.ReturnCode;
import de.businesscode.bcdui.upload.data.UploadException;
import de.businesscode.sqlengine.SQLEngine;
import de.businesscode.util.Utils;
import de.businesscode.util.jdbc.Closer;

/**
 * Removes outdated uploads.
 * <ul>
 *   <li>Staging data (bcd_dataupload_rowcol, bcd_dataupload_validation, bcd_dataupload_controlstep) is removed after {@value #NUMBER_OF_DAYS} days</li>
 *   <li>Uploads in bcd_dataupload_control (incl. the file) which were not committed (no commitTs, i.e. not transferred to the target table)
 *       are removed after {@value #NUMBER_OF_DAYS} days</li>
 *   <li>Committed uploads are removed after the number of days given by the configuration parameter {@value #CONFIG_CLEANUP_COMMITTED_DAYS}
 *       (context.xml, web.xml or bcd_db_properties scope 'server'), default {@value #NUMBER_OF_DAYS}, a negative value keeps them forever.
 *       Keep them if the target table refers to them via bcd_upload_id, to be able to trace values back to the file</li>
 * </ul>
 */
public class UploadCleanup implements IUploadStep {

  public static final String STEP_ID = "BCD_UPLOAD_CLEANUP";
  public static final int NUMBER_OF_DAYS = 8;

  /** Integer configuration parameter, days to keep committed uploads in bcd_dataupload_control, negative means forever, default {@value #NUMBER_OF_DAYS} */
  public static final String CONFIG_CLEANUP_COMMITTED_DAYS = "bcdui/upload/cleanupCommittedDays";

  protected final UploadControl uc;
  protected final String userId;

  /**
   * Constructor
   * @param uc
   * @param userId
   */
  public UploadCleanup(UploadControl uc, String userId) {
    this.userId = userId;
    this.uc = uc;
  }

  /**
   * remove outdated data from the 4 upload tables
   * @throws Exception
   */
  @Override
  public void process() throws UploadException, SQLException {
    Connection con = UploadControl.getManagedUploadConnection(STEP_ID);
    PreparedStatement psControl = null;
    PreparedStatement psControlStep = null;
    PreparedStatement psRowCol = null;
    PreparedStatement psValidation = null;

    try {
      Calendar calendar = Utils.getCalendar();
      calendar.add(Calendar.DAY_OF_MONTH, -1 * NUMBER_OF_DAYS);
      java.sql.Date limit = new java.sql.Date(calendar.getTimeInMillis());

      StringBuilder sqlValidation = new StringBuilder();
      sqlValidation.append("#set( $k = $bindings.bcd_dataupload_validation ) ");
      sqlValidation.append("#set( $c = $bindings.bcd_dataupload_control ) ");
      sqlValidation.append("DELETE FROM $k WHERE $k.uploadId IN ( SELECT $c.uploadId FROM $c WHERE $c.ts < ?)");
      SQLEngine sqlEngineValidation = new SQLEngine();
      psValidation = con.prepareStatement(sqlEngineValidation.transform(sqlValidation.toString()));
      psValidation.setDate(1, limit);
      int validationRows = psValidation.executeUpdate();
     
      StringBuilder sqlRowCol = new StringBuilder();
      sqlRowCol.append("#set( $k = $bindings.bcd_dataupload_rowcol ) ");
      sqlRowCol.append("#set( $c = $bindings.bcd_dataupload_control ) ");
      sqlRowCol.append("DELETE FROM $k WHERE $k.uploadId IN ( SELECT $c.uploadId FROM $c WHERE $c.ts < ?)");
      SQLEngine sqlEngineRowCol = new SQLEngine();
      psRowCol = con.prepareStatement(sqlEngineRowCol.transform(sqlRowCol.toString()));
      psRowCol.setDate(1, limit);
      int rowcolRows = psRowCol.executeUpdate();

      StringBuilder sqlControlStep = new StringBuilder();
      sqlControlStep.append("#set( $k = $bindings.bcd_dataupload_controlstep ) ");
      sqlControlStep.append("DELETE FROM $k WHERE $k.ts < ?");
      SQLEngine sqlEngineControlStep = new SQLEngine();
      psControlStep = con.prepareStatement(sqlEngineControlStep.transform(sqlControlStep.toString()));
      psControlStep.setDate(1, limit);
      int controlstepRows = psControlStep.executeUpdate();

      // Not committed uploads after NUMBER_OF_DAYS, committed ones according to configuration
      int committedDays = getCommittedDays();
      StringBuilder sqlControl = new StringBuilder();
      sqlControl.append("#set( $k = $bindings.bcd_dataupload_control ) ");
      sqlControl.append("DELETE FROM $k WHERE $k.ts < ? AND ");
      sqlControl.append(committedDays < 0 ? "$k.commitTs IS NULL" : "( $k.commitTs IS NULL OR $k.commitTs < ? )");
      SQLEngine sqlEngineControl = new SQLEngine();
      psControl = con.prepareStatement(sqlEngineControl.transform(sqlControl.toString()));
      psControl.setDate(1, limit);
      if (committedDays >= 0) {
        Calendar committedCalendar = Utils.getCalendar();
        committedCalendar.add(Calendar.DAY_OF_MONTH, -1 * committedDays);
        psControl.setDate(2, new java.sql.Date(committedCalendar.getTimeInMillis()));
      }
      int controlRows = psControl.executeUpdate();

      uc.addStepResult(STEP_ID, ReturnCode.OK, new JsonLiteral().set("committedDays", committedDays).set("controlRows", controlRows).set("controlstepRows", controlstepRows).set("rowcolRows", rowcolRows).set("validationRows", validationRows).toJSONString());

    } catch(SQLException ex) {
      throw new UploadException(STEP_ID, UploadException.Reason.SQL_IO_EXCEPTION, ex);
    } finally {
      Closer.closeAllSQLObjects(psControl, psControlStep, psRowCol, psValidation);
    }
  }

  /**
   * @return days to keep committed uploads from {@value #CONFIG_CLEANUP_COMMITTED_DAYS}, {@value #NUMBER_OF_DAYS} if not set or not readable
   */
  protected int getCommittedDays() {
    try {
      Object value = Configuration.getInstance().getConfigurationParameter(CONFIG_CLEANUP_COMMITTED_DAYS, NUMBER_OF_DAYS);
      return value == null ? NUMBER_OF_DAYS : Integer.parseInt(value.toString().trim());
    } catch (Exception e) {
      return NUMBER_OF_DAYS;
    }
  }

}
