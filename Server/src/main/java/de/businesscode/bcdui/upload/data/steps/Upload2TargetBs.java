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

import org.apache.commons.dbutils.QueryRunner;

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
 * If the target BindingSet has one of the following BindingItems, they are filled with information about the origin of the row,
 * otherwise this information is dropped. They are not part of the column mapping.
 * <ul>
 *   <li>{@value #BI_UPLOAD_ID}: the upload id, i.e. the row in bcd_dataupload_control holding the file</li>
 *   <li>{@value #BI_ROW_NUMBER}: the row number in the source file (Excel row or CSV line)</li>
 * </ul>
 */
public class Upload2TargetBs implements IUploadStep {
  public static String STEP_ID = "BCD_UPLOAD_2TARGETBS";

  /** Optional BindingItem of the target BindingSet receiving the upload id */
  public static final String BI_UPLOAD_ID = "bcd_uploadId";
  /** Optional BindingItem of the target BindingSet receiving the row number in the source file */
  public static final String BI_ROW_NUMBER = "bcd_rowNumber";

  /**
   * @param bindingItemId
   * @return true if the BindingItem is reserved, i.e. filled by the upload itself (like the origin of the row) and thus not subject to the column mapping
   */
  public static boolean isReservedBindingItem(String bindingItemId) {
    return BI_UPLOAD_ID.equals(bindingItemId) || BI_ROW_NUMBER.equals(bindingItemId);
  }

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

    // Create insert into statement for target BindingSet
    StringBuilder insSqlBuff = new StringBuilder();
    StringBuilder insListBuff = new StringBuilder();
    StringBuilder fromListBuff = new StringBuilder();
    insSqlBuff.append("#set( $target = $bindings.").append(uc.getTargetBs()).append(" )");
    insSqlBuff.append("#set( $rowCol = $bindings.bcd_dataupload_rowcol").append(" )");
    insSqlBuff.append("#set( $val = $bindings.bcd_dataupload_validation").append(" )");
    String sep = "";
    // Don't use aliases in INSERT INTO statement due to PostgreSQL, that is why we append '-'
    // Also, PostgreSQL requires explicit casting from VARCHAR in rolcol to type in target table
    for(int b = 0; b < uc.getImportColumnCount(); b++ ) {
      String targetBi = uc.getMappingBindingItemAttribute(b, "id");
      if(targetBi != null && ! targetBi.isEmpty() && ! isReservedBindingItem(targetBi)) {
        insListBuff.append(sep).append("$target.").append(targetBi).append("-");
        fromListBuff.append(sep);
        fromListBuff.append("CAST( ");
        // The value as checked by BCD_UPLOAD_BIVALIDATE, like a DATE without the time part of an Excel date-time
        fromListBuff.append(UploadNormalization.valueExpression(uc, "$rowCol.col_" + (b+1), getDowncastType(b)));
        fromListBuff.append(" AS " + getDowncastType(b)).append(" )"); // CAST (.. AS)
        sep = ", ";
      }
    }

    // Origin of the row, if the target BindingSet wants it
    try {
      StandardBindingSet targetBs = Bindings.getInstance().get(uc.getTargetBs(), null);
      // No CAST, rowcol columns are already typed (VARCHAR resp. INTEGER), the database converts implicitly
      if (targetBs.hasItem(BI_UPLOAD_ID)) {
        insListBuff.append(sep).append("$target.").append(BI_UPLOAD_ID).append("-");
        fromListBuff.append(sep).append("$rowCol.uploadId");
        sep = ", ";
      }
      if (targetBs.hasItem(BI_ROW_NUMBER)) {
        insListBuff.append(sep).append("$target.").append(BI_ROW_NUMBER).append("-");
        fromListBuff.append(sep).append("$rowCol.rowNumber");
        sep = ", ";
      }
    } catch (BindingException ex) {
      throw new UploadException(this.stepId, UploadException.Reason.BINDINGSET_NOT_FOUND, ex);
    }

    List<Object> params = new LinkedList<>();
    extend(insListBuff, fromListBuff, params);

    insSqlBuff.append("  INSERT INTO $target.plainTableName ( ").append(insListBuff.toString()).append(" ) ");
    insSqlBuff.append("  SELECT ").append(fromListBuff).append(" FROM $rowCol ");
    insSqlBuff.append("    WHERE $rowCol.uploadId = ?  ");
    if( uc.hasHeaderRow() != null && uc.hasHeaderRow() )
      insSqlBuff.append("    AND $rowCol.rowNumber > (select min(a.$rowCol.rowNumber_) from $rowCol.plainTableName as a WHERE a.$rowCol.uploadId_ = $rowCol.uploadId) ");
    insSqlBuff.append(" AND $rowCol.rowNumber NOT IN ( SELECT $val.rowNumber FROM $val WHERE $val.uploadId = $rowCol.uploadId AND $val.severity >= ").append(UploadBindingItemValidate.Severity.ERROR.getValue()).append(" )");
    String insSql = new SQLEngine().transform(insSqlBuff.toString());

    params.add(uploadId);

    final int inserted =  new QueryRunner(true).update(con, insSql, params.toArray());

    // Data is in the target table now, BCD_UPLOAD_CLEANUP keeps committed uploads according to its configuration
    uc.setCommitTs(this.stepId);

    // Write back the step
    int rowCount = uc.getImportRowCount();
    ReturnCode rc = rowCount == 0 || inserted < rowCount ? ReturnCode.INFO : ReturnCode.OK;
    uc.addStepResult(this.stepId, rc, new JsonLiteral().set("insertedRows", inserted).set("rowCount", rowCount).toJSONString());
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

  /**
   * override this method to extend the INSERT / FROM lists, i.e. to inject custom data when writing to target table,
   * the list is VTL syntax, scoped bindingsets: $target = target, $rowCol = bcd_dataupload_rowcol, $val = bcd_dataupload_validation
   *
   * @param insList - must not contain aliases
   * @param fromList - may contain params placeholders
   * @param params - adjacent to fromList; must not remove params from list or change order.
   */
  protected void extend(StringBuilder insList, StringBuilder fromList, List<Object> params) {
  }
}
