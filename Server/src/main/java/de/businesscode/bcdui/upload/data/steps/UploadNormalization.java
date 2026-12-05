package de.businesscode.bcdui.upload.data.steps;

import java.io.IOException;
import java.sql.SQLException;
import java.sql.Types;

import org.apache.commons.dbutils.QueryRunner;

import de.businesscode.bcdui.binding.BindingUtils;
import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.upload.data.UploadControl;
import de.businesscode.bcdui.upload.data.UploadException;
import de.businesscode.sqlengine.SQLEngine;

/**
 * Trims and NULL-ifies columns in rowcol table which are of type NUMERIC, DATE or TIMESTAMP according to mapping information.
 * It can be run again after the mapping changed, see BCD_UPLOAD_MAPPING, it does not change values otherwise.
 * <p>
 * For Excel uploads with full precision values ({@value UploadToRowColExcel#CONFIG_EXCEL_IMPORT_WITH_DISPLAY_FORMAT} = false, the default),
 * the time part of date-times ({@value UploadToRowColExcel#DATE_TIME_FORMAT}) is cut off for DATE columns, as the import with display format does implicitly.
 * That is not done here in the staged data, but by {@link #valueExpression}, used by BCD_UPLOAD_BIVALIDATE and BCD_UPLOAD_2TARGETBS,
 * so the time part is still there if the column is mapped to a TIMESTAMP later
 */
public class UploadNormalization implements IUploadStep {
  public static final String STEP_ID = "BCD_UPLOAD_NORMALIZATION";
  private UploadControl uc;
  private final String skipHeaderClause;

  public UploadNormalization(UploadControl uc, String userId) {
    this.uc = uc;
    // The header is the first written row, row numbers can have gaps as empty rows are not written
    this.skipHeaderClause = (uc.hasHeaderRow() != null && uc.hasHeaderRow())
        ? " AND $rowCol.rowNumber_ > (SELECT min(a.$rowCol.rowNumber_) FROM $rowCol.plainTableName a WHERE a.$rowCol.uploadId_ = ?) " : "";
  }

  /**
   * SQL expression for the value of a staged column as it is checked and written for a target BindingItem of the given type, before the CAST to it.
   * For Excel uploads with full precision values, the time part of date-times is cut off for DATE, see class description
   * @param uc
   * @param colRef the staged column, like "$rowCol.col_3"
   * @param typeName JDBC type name of the target BindingItem, like "DATE"
   * @return the expression, colRef itself if nothing is to be done
   */
  public static String valueExpression(UploadControl uc, String colRef, String typeName) {
    String sourceName = uc.getSourceName() == null ? "" : uc.getSourceName().toLowerCase();
    boolean cutTimeOfDates = (sourceName.endsWith(".xlsx") || sourceName.endsWith(".xls")) && UploadToRowColExcel.isRawValuesConfigured();
    if(! cutTimeOfDates || ! "DATE".equalsIgnoreCase(typeName))
      return colRef;
    return String.format("CASE WHEN LENGTH(TRIM( %1$s )) = 19 AND SUBSTR(TRIM( %1$s ), 11, 1) = ' ' THEN SUBSTR(TRIM( %1$s ), 1, 10) ELSE %1$s END", colRef);
  }

  @Override
  public void process() throws UploadException, SQLException, IOException {
    StringBuilder sb = new StringBuilder();
    // build update operation for col-pos
    for (int i = 0, imax = uc.getImportColumnCount(); i < imax; i++) {
      int jdbcType = getSqlType(uc.getMappingBindingItemAttribute(i, Bindings.jdbcDataTypeNameAttribute));
      if (jdbcType != Types.VARCHAR && (jdbcType == Types.DATE || jdbcType == Types.TIMESTAMP || BindingUtils.isNumeric(jdbcType))) {
        String colRef = "$rowCol.col_" + (i + 1) + "-";
        sb.append(colRef).append(String.format(" = CASE WHEN LENGTH(TRIM( %1$s )) = 0 THEN NULL ELSE TRIM( %1$s ) END ", colRef));
        sb.append(",");
      }
    }
    int rowsUpdated = 0;
    if (sb.length() > 0) { // if some columns to process
      sb.setLength(sb.length() - 1); // trim last comma

      // run update; dont use aliases due to PostgreSQL
      Object[] params = skipHeaderClause.isEmpty() ? new Object[] { uc.getUploadId() } : new Object[] { uc.getUploadId(), uc.getUploadId() };
      rowsUpdated = new QueryRunner(true).update(UploadControl.getManagedUploadConnection(STEP_ID),
          new SQLEngine().transform(
              "#set ($rowCol = $bindings.bcd_dataupload_rowcol) UPDATE $rowCol.plainTableName SET " + sb.toString() + " WHERE $rowCol.uploadId_ = ? " + this.skipHeaderClause),
          params);
    }
    uc.addStepResult(STEP_ID, UploadControl.ReturnCode.OK, new JsonLiteral().set("rowsNormalized", rowsUpdated).toJSONString());
  }

  /**
   * @param typeName
   * @return recognized type or VARCHAR
   */
  private int getSqlType(String typeName) {
    if (typeName == null || typeName.isEmpty()) {
      return Types.VARCHAR;
    }
    try {
      return Types.class.getField(typeName.toUpperCase()).getInt(null);
    } catch (NoSuchFieldException | IllegalAccessException ex) {
      return Types.VARCHAR;
    }
  }
}
