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

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.dbutils.QueryRunner;
import org.apache.commons.dbutils.handlers.ScalarHandler;

import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.binding.StandardBindingSet;
import de.businesscode.bcdui.binding.exc.BindingException;
import de.businesscode.bcdui.upload.data.UploadControl;
import de.businesscode.bcdui.upload.data.UploadControl.ReturnCode;
import de.businesscode.bcdui.upload.data.UploadException;
import de.businesscode.bcdui.upload.data.UploadTargets;
import de.businesscode.sqlengine.SQLEngine;

/**
 *
 * This class is responsible for transferring data from bcdui_upload_rowcol into the target BindingSet
 * It relies on correct format of the data in bcdui_upload_rowcol. Rows having entries in bcd_dataupload_validation are skipped.
 * <p>
 * The target BindingSet must define the security operation 'upload' and the user must have its permission, otherwise nothing is written,
 * see {@link UploadTargets}.
 * <p>
 * Besides the mapped columns of the file, the values the server writes are written, like the origin of the row, values of the target's write callbacks
 * or the only allowed value of a BindingItem limited by SubjectFilters, see {@link UploadServerValues}. A project adds its own values there.
 * <p>
 * Right before writing, the values of the file are checked against the SubjectFilters, rows with values the user may not write are skipped,
 * see {@link UploadSubjectFilterCheck}. Values from the server are trusted. Empty cells of columns limited by SubjectFilters are written with the only allowed value.
 * Custom steps overriding {@link #process()} should run that check as well.
 */
public class Upload2TargetBs implements IUploadStep {
  public static String STEP_ID = "BCD_UPLOAD_2TARGETBS";

  private final String uploadId;
  private final String userId;
  private final UploadControl uc;
  private final String stepId;

  /**
   * Constructor
   * @param uc
   * @param userId
   * @param stepId
   */
  public Upload2TargetBs(UploadControl uc, String userId, String stepId) {
    this.uc = uc;
    this.uploadId = uc.getUploadId();
    this.userId = userId;
    this.stepId = stepId;
  }
  /**
   * Constructor
   * @param uc
   * @param userId
   */
  public Upload2TargetBs(UploadControl uc, String userId) {
    this(uc, userId, STEP_ID);
  }

  /**
   * Go
   * @throws Exception
   */
  @Override
  public void process() throws SQLException, IOException, UploadException {
    Connection con = UploadControl.getManagedUploadConnection(this.stepId);

    // Stop, if the data was already transferred, a second run would insert the rows again. To correct rows, a new upload is needed
    if(uc.getCommitTs() != null) {
      uc.addStepResult(this.stepId, ReturnCode.ERROR, new JsonLiteral().set("error", "Upload already committed").set("commitTs", uc.getCommitTs().toString()).toJSONString());
      return;
    }

    // Stop, if we do not know the target BndingSet
    // TODO Message i18n
    if(uc.getTargetBs() == null ) {
      uc.addStepResult(this.stepId, ReturnCode.ERROR, new JsonLiteral().set("error", "Missing target BindingSet").toJSONString());
      return;
    }

    // Stop, if the target is still a list of candidates, BCD_UPLOAD_HEURISTIC decides for one of them
    if(uc.getTargetBs().contains(UploadHeuristic.PARAM_TARGETBS_SEPARATOR)) {
      uc.addStepResult(this.stepId, ReturnCode.ERROR, new JsonLiteral().set("error", "Target BindingSet not decided, run "
          + UploadHeuristic.STEP_ID + " or give exactly one target").set("targetBs", uc.getTargetBs()).toJSONString());
      return;
    }

    // Only into BindingSets defining the upload operation and only if the user has its permission, see UploadTargets.
    // Checked again here right before writing, as custom steps may have changed the target
    UploadTargets.assureAllowed(uc.getTargetBs(), this.stepId);

    // Stop, if no column of the file is mapped, see UploadMapping
    if(! hasMappedColumn()) {
      uc.addStepResult(this.stepId, ReturnCode.ERROR, new JsonLiteral().set("error", "No column of the file is mapped").toJSONString());
      return;
    }

    StandardBindingSet targetBs;
    try {
      targetBs = Bindings.getInstance().get(uc.getTargetBs(), null);
    } catch (BindingException ex) {
      throw new UploadException(this.stepId, UploadException.Reason.BINDINGSET_NOT_FOUND, ex);
    }

    // The values the server writes, determined again right before writing, so they are current and a client cannot skip them, see UploadServerValues
    UploadServerValues serverValuesStep = UploadServerValues.forUpload(uc, userId);
    Set<String> mappedBRefs = UploadMapping.getMappedBRefs(uc);
    Map<String, UploadServerValues.Value> serverValues;
    try {
      serverValues = serverValuesStep.getValues(targetBs, mappedBRefs);
    } catch (UnsupportedOperationException ex) {
      // A write callback declares BindingItems it sets but cannot provide their values for an upload, writing without them would be wrong
      uc.addStepResult(this.stepId, ReturnCode.ERROR, new JsonLiteral().set("error", ex.getMessage()).toJSONString());
      return;
    }

    // Stop, if key or not nullable columns get no value, see UploadMapping
    List<String> missingColumns = UploadMapping.getMissingColumns(uc, targetBs, serverValues.keySet());
    if( ! missingColumns.isEmpty() ) {
      uc.addStepResult(this.stepId, ReturnCode.ERROR, new JsonLiteral().set("error", "Mandatory columns are not mapped")
          .set("missingColumns", String.join(", ", missingColumns)).toJSONString());
      return;
    }

    // The values of the file are checked against the SubjectFilters, unconditionally right before writing,
    // as the client decides which steps are run and the target or mapping may have changed since BCD_UPLOAD_BIVALIDATE.
    // Values from the server are trusted. Rows with values the user may not write get an error in bcd_dataupload_validation and are skipped by the INSERT below
    final int notAllowedRows = new UploadSubjectFilterCheck(uc, con).run(serverValues.keySet(), this::getDowncastType, this.stepId);
    // Empty cells of mapped columns limited by SubjectFilters get the only allowed value, as for WrsServlet. It needs no trust, the check above accepts it as well
    Map<String, String> autoFillValues = UploadServerValues.getAutoFillValues(targetBs);

    // Create insert into statement for target BindingSet
    StringBuilder insSqlBuff = new StringBuilder();
    StringBuilder insListBuff = new StringBuilder();
    StringBuilder fromListBuff = new StringBuilder();
    insSqlBuff.append("#set( $target = $bindings.").append(uc.getTargetBs()).append(" )");
    insSqlBuff.append("#set( $rowCol = $bindings.bcd_dataupload_rowcol").append(" )");
    insSqlBuff.append("#set( $val = $bindings.bcd_dataupload_validation").append(" )");
    String sep = "";
    // Parameters of the SELECT list, in the order of their placeholders
    List<Object> params = new LinkedList<>();
    // Don't use aliases in INSERT INTO statement due to PostgreSQL, that is why we append '-'
    // Also, PostgreSQL requires explicit casting from VARCHAR in rolcol to type in target table
    // A column of the file for a BindingItem with a server value is not written, the server value wins
    for(int b = 0; b < uc.getImportColumnCount(); b++ ) {
      String targetBi = uc.getMappingBindingItemAttribute(b, "id");
      if(targetBi != null && ! targetBi.isEmpty() && ! serverValues.containsKey(targetBi)) {
        insListBuff.append(sep).append("$target.").append(targetBi).append("-");
        fromListBuff.append(sep);
        // The value as checked by BCD_UPLOAD_BIVALIDATE, like a DATE without the time part of an Excel date-time
        String fileValue = "CAST( " + UploadNormalization.valueExpression(uc, "$rowCol.col_" + (b+1), getDowncastType(b)) + " AS " + getDowncastType(b) + " )";
        if( autoFillValues.containsKey(targetBi) ) {
          fromListBuff.append("COALESCE( ").append(fileValue).append(", CAST( ? AS ").append(getDowncastType(b)).append(" ) )");
          params.add(autoFillValues.get(targetBi));
        }
        else
          fromListBuff.append(fileValue);
        sep = ", ";
      }
    }

    // The values from the server, a constant cast to the type of the BindingItem, or an SQL expression
    for( Map.Entry<String, UploadServerValues.Value> sv : serverValues.entrySet() ) {
      insListBuff.append(sep).append("$target.").append(sv.getKey()).append("-");
      if( sv.getValue().isSql() ) {
        fromListBuff.append(sep).append(sv.getValue().getSql());
        params.addAll(sv.getValue().getSqlParams());
      }
      else {
        try {
          fromListBuff.append(sep).append("CAST( ? AS ").append(targetBs.get(sv.getKey()).getJDBCDataTypeName()).append(" )");
        } catch (BindingException ex) {
          throw new UploadException(this.stepId, UploadException.Reason.BINDINGSET_NOT_FOUND, ex);
        }
        params.add(sv.getValue().getConstant());
      }
      sep = ", ";
    }

    // The data rows of the upload, i.e. without the header row
    StringBuilder dataRowsBuff = new StringBuilder();
    dataRowsBuff.append("    WHERE $rowCol.uploadId = ?  ");
    if( uc.hasHeaderRow() != null && uc.hasHeaderRow() )
      dataRowsBuff.append("    AND $rowCol.rowNumber > (select min(a.$rowCol.rowNumber_) from $rowCol.plainTableName as a WHERE a.$rowCol.uploadId_ = $rowCol.uploadId) ");

    insSqlBuff.append("  INSERT INTO $target.plainTableName ( ").append(insListBuff.toString()).append(" ) ");
    insSqlBuff.append("  SELECT ").append(fromListBuff).append(" FROM $rowCol ");
    insSqlBuff.append(dataRowsBuff);
    insSqlBuff.append(" AND $rowCol.rowNumber NOT IN ( SELECT $val.rowNumber FROM $val WHERE $val.uploadId = $rowCol.uploadId AND $val.severity >= ").append(UploadBindingItemValidate.Severity.ERROR.getValue()).append(" )");
    String insSql = new SQLEngine().transform(insSqlBuff.toString());

    // Number of data rows, to tell whether all of them were written. Empty rows of the file are not staged and do not count
    String countSql = new SQLEngine().transform("#set( $rowCol = $bindings.bcd_dataupload_rowcol ) SELECT COUNT(*) FROM $rowCol " + dataRowsBuff);
    final int dataRowCount = ((Number) new QueryRunner(true).query(con, countSql, new ScalarHandler<>(), uploadId)).intValue();

    params.add(uploadId);

    final int inserted =  new QueryRunner(true).update(con, insSql, params.toArray());

    // Data is in the target table now, BCD_UPLOAD_CLEANUP keeps committed uploads according to its configuration
    uc.setCommitTs(this.stepId);

    // Write back the step
    ReturnCode rc = dataRowCount == 0 || inserted < dataRowCount ? ReturnCode.INFO : ReturnCode.OK;
    uc.addStepResult(this.stepId, rc, new JsonLiteral().set("insertedRows", inserted).set("rowCount", dataRowCount).set("notAllowedRows", notAllowedRows).toJSONString());
  }

  /**
   * @return true if at least one column of the file is mapped to a BindingItem of the target
   */
  protected boolean hasMappedColumn() {
    return ! UploadMapping.getMappedBRefs(uc).isEmpty();
  }

  /**
   * determines target type to cast on database for given bindingitem
   *
   * @param bindingItemIndex - the binding item index to determine the typename for
   * @return the target type on database, the default implememtation returns type-name from binding-item, i.e. 'VARCHAR'
   */
  protected String getDowncastType(int bindingItemIndex) {
    return uc.getMappingBindingItemAttribute(bindingItemIndex, Bindings.jdbcDataTypeNameAttribute);
  }
}
