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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.logging.log4j.LogManager;

import de.businesscode.bcdui.binding.BindingItem;
import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.binding.StandardBindingSet;
import de.businesscode.bcdui.binding.write.SubjectFilterOnWriteCallback;
import de.businesscode.bcdui.binding.write.WriteProcessingCallback;
import de.businesscode.bcdui.binding.write.WriteProcessingCallbackFactory;
import de.businesscode.bcdui.upload.data.UploadControl;
import de.businesscode.bcdui.upload.data.UploadControl.ReturnCode;
import de.businesscode.bcdui.upload.data.UploadException;
import de.businesscode.bcdui.web.wrs.RequestOptions;
import de.businesscode.bcdui.wrs.save.DefaultColumnValueBean;

/**
 * Step BCD_UPLOAD_SERVERVALUES, the values the server writes into the target of an upload besides the columns of the file.
 * This is the only place deciding them, the other steps ask it.
 * <p>
 * Sources, in this order, a later one overwrites an earlier one:
 * <ol>
 *   <li>BindingItems starting with {@value #BI_PREFIX} if the target has them: {@value #BI_UPLOAD_ID} (the upload id) and {@value #BI_ROW_NUMBER} (the row in the file).
 *       They are never mapped from the file</li>
 *   <li>The target's write callbacks, like WrsModificationCallback, see {@link WriteProcessingCallback#getServerSetBindingItems()} and {@link WriteProcessingCallback#getServerSetValue(String)}.
 *       With isCoalesce="false" the server value is always written, with isCoalesce="true" only if the BindingItem is not mapped from the file (decided per column, not per cell).
 *       Their other logic, like endDataRow(), does not run on upload</li>
 *   <li>Auto-fill: BindingItems limited by SubjectFilters which are not mapped get the only value the user is allowed to write, if there is one, as for WrsServlet</li>
 *   <li>{@link #addValues} of a project's derived class, it has the last word and may add, replace or remove any value</li>
 * </ol>
 * A value is a constant, evaluated once per run of a step, or an SQL expression on the staged row, like the row number, see {@link Value}.
 * A BindingItem with a server value is written with it, a column of the file mapped to it is not written, and it is trusted, i.e. not checked against the SubjectFilters.
 * <p>
 * Empty cells of a mapped column limited by SubjectFilters get the only allowed value when written, see {@link #getAutoFillValues}.
 * That value needs no trust, it is the allowed one. The staged data of the file is not changed, so a later change of the mapping is not affected.
 * <p>
 * A project registers its derived class under {@value #STEP_ID} in the Steps init-param of the UploadServlet, the other steps then use it, see {@link #forUpload}.
 * Run as a step, it only lists the BindingItems the server fills in its result (serverSetColumns), a client does not need to run it
 */
public class UploadServerValues implements IUploadStep {

  public static final String STEP_ID = "BCD_UPLOAD_SERVERVALUES";

  /** BindingItems starting with this are filled by the upload, they are never mapped from the file */
  public static final String BI_PREFIX = "bcd_upload_";
  /** Optional BindingItem of the target receiving the upload id */
  public static final String BI_UPLOAD_ID = "bcd_upload_id";
  /** Optional BindingItem of the target receiving the row number in the file (Excel row or CSV line) */
  public static final String BI_ROW_NUMBER = "bcd_upload_rowNumber";

  /**
   * A value written by the server: a constant, cast to the type of the target BindingItem, or an SQL expression,
   * which can use the staged row via $rowCol (bcd_dataupload_rowcol), like "$rowCol.rowNumber" or "UPPER($rowCol.col_3)".
   * Values for an expression are given as parameters for its ? placeholders, never put them into the expression's text
   */
  public static final class Value {
    private final String constant;
    private final String sql;
    private final List<Object> sqlParams;
    private Value(String constant, String sql, List<Object> sqlParams) {
      this.constant = constant;
      this.sql = sql;
      this.sqlParams = sqlParams;
    }
    /** @param constant the value, may be null */
    public static Value of(String constant) { return new Value(constant, null, Collections.emptyList()); }
    /**
     * @param sqlExpression VTL SQL expression, $rowCol is bcd_dataupload_rowcol, may contain ? placeholders
     * @param params values for the placeholders, in their order, like "CASE WHEN $rowCol.col_2 = ? THEN 'EU' ELSE ? END" with two params
     */
    public static Value sql(String sqlExpression, Object... params) { return new Value(null, sqlExpression, Arrays.asList(params)); }
    public boolean isSql() { return sql != null; }
    public String getConstant() { return constant; }
    public String getSql() { return sql; }
    /** @return values for the ? placeholders of the SQL expression, in their order, empty for a constant */
    public List<Object> getSqlParams() { return sqlParams; }
  }

  protected final UploadControl uc;
  protected final String userId;

  /**
   * Constructor
   * @param uc
   * @param userId
   */
  public UploadServerValues(UploadControl uc, String userId) {
    this.uc = uc;
    this.userId = userId;
  }

  /**
   * @param uc
   * @param userId
   * @return the implementation configured for {@value #STEP_ID}, which may be a project's derived class, otherwise this class
   * @throws UploadException
   */
  public static UploadServerValues forUpload(UploadControl uc, String userId) throws UploadException {
    IUploadStep step = uc.createStep(STEP_ID, userId);
    return step instanceof UploadServerValues ? (UploadServerValues)step : new UploadServerValues(uc, userId);
  }

  /**
   * @param bRef
   * @return true if the BindingItem is filled by the upload itself (starts with {@value #BI_PREFIX}) and thus never mapped from the file
   */
  public static boolean isUploadBindingItem(String bRef) {
    return bRef != null && bRef.startsWith(BI_PREFIX);
  }

  /**
   * The values the server writes, see class description
   * @param targetBs
   * @param mappedBRefs BindingItems mapped from the file
   * @return bRef -> value, in the order of the sources
   * @throws UploadException
   * @throws UnsupportedOperationException if a write callback of the target declares BindingItems but cannot provide their values for an upload
   */
  public Map<String, Value> getValues(StandardBindingSet targetBs, Set<String> mappedBRefs) throws UploadException {
    Map<String, Value> values = new LinkedHashMap<>();

    // Origin of the row, no CAST, rowcol columns are already typed, the database converts implicitly
    if( targetBs.hasItem(BI_UPLOAD_ID) )
      values.put(BI_UPLOAD_ID, Value.sql("$rowCol.uploadId"));
    if( targetBs.hasItem(BI_ROW_NUMBER) )
      values.put(BI_ROW_NUMBER, Value.sql("$rowCol.rowNumber"));

    // The target's write callbacks, set up like XMLToDataBase does. Without an HTTP request the value bean has the user and time but no referer or session
    if( targetBs.getWriteProcessing() != null && targetBs.getWriteProcessing().hasCallbacks() ) {
      DefaultColumnValueBean valueBean = new DefaultColumnValueBean(new RequestOptions(-1), LogManager.getLogger(getClass()));
      for( WriteProcessingCallbackFactory cbf : targetBs.getWriteProcessing().getCallbacksRO() ) {
        WriteProcessingCallback cb = cbf.createInstance();
        cb.setValueBean(valueBean);
        cb.setBindingSet(targetBs);
        cb.initialize();
        // If several callbacks set a BindingItem, the last one wins as in XMLToDataBase
        for( Map.Entry<String, Boolean> e : cb.getServerSetBindingItems().entrySet() ) {
          boolean isCoalesce = e.getValue();
          if( ! isCoalesce || ! mappedBRefs.contains(e.getKey()) )
            values.put(e.getKey(), Value.of(cb.getServerSetValue(e.getKey())));
        }
      }
    }

    // Auto-fill of BindingItems limited by SubjectFilters which are not mapped, a value from a write callback wins
    for( Map.Entry<String, String> af : getAutoFillValues(targetBs).entrySet() ) {
      if( ! mappedBRefs.contains(af.getKey()) && ! values.containsKey(af.getKey()) )
        values.put(af.getKey(), Value.of(af.getValue()));
    }

    // The project has the last word
    addValues(targetBs, mappedBRefs, values);
    return values;
  }

  /**
   * Override this to add, replace or remove values the server writes, see class description.
   * A value for a BindingItem mapped from the file replaces the file's column, it is trusted, i.e. not checked against the SubjectFilters.
   * It is called several times per step, also with all BindingItems of the target as mappedBRefs, to find those the server always writes, see {@link #getServerOnlyBRefs}.
   * So decide only based on the parameters and do not cause side effects
   * @param targetBs
   * @param mappedBRefs BindingItems mapped from the file
   * @param values bRef -> value as determined by the library, to be modified
   * @throws UploadException
   */
  protected void addValues(StandardBindingSet targetBs, Set<String> mappedBRefs, Map<String, Value> values) throws UploadException {
  }

  /**
   * @param targetBs
   * @return BindingItems which do not need a column of the file, as the server writes a value if they are not mapped
   * @throws UploadException
   */
  public Set<String> getFillableBRefs(StandardBindingSet targetBs) throws UploadException {
    return new HashSet<>(getValues(targetBs, Collections.emptySet()).keySet());
  }

  /**
   * @param targetBs
   * @return BindingItems which never take a column of the file, as the server writes a value also if they are mapped
   * @throws UploadException
   */
  public Set<String> getServerOnlyBRefs(StandardBindingSet targetBs) throws UploadException {
    Set<String> all = new HashSet<>();
    for( BindingItem bi : targetBs.getBindingItems() )
      all.add(bi.getId());
    return new HashSet<>(getValues(targetBs, all).keySet());
  }

  /**
   * The values empty values of BindingItems limited by SubjectFilters are set to, as for writing via WrsServlet
   * @param targetBs
   * @return bRef -> the only allowed value, only for enforced BindingItems which have one and do not allow empty values (isNullAllowsAccess)
   * @throws UploadException
   */
  public static Map<String, String> getAutoFillValues(StandardBindingSet targetBs) throws UploadException {
    Map<String, String> result = new HashMap<>();
    if( targetBs.getSubjectFilters() == null || targetBs.getSubjectFilters().getConnective().getElements().isEmpty() )
      return result;
    try {
      SubjectFilterOnWriteCallback cb = new SubjectFilterOnWriteCallback(targetBs.getSubjectFilters().getConnective());
      cb.setBindingSet(targetBs);
      cb.initialize();
      // Determines the user's permissions per enforced BindingItem
      cb.endHeader(new ArrayList<>(), new ArrayList<>(), new HashSet<>());
      for( String bRef : cb.getEnforcedBiIds() ) {
        String value = cb.getAutoFillValue(bRef);
        if( value != null )
          result.put(bRef, value);
      }
    } catch (Exception ex) {
      throw new UploadException(STEP_ID, UploadException.Reason.SQL_IO_EXCEPTION, ex);
    }
    return result;
  }

  /**
   * As a step: lists the BindingItems the server fills in the step result (serverSetColumns), it does not change data
   */
  @Override
  public void process() throws UploadException {
    String targetBsId = uc.getTargetBs();
    if( targetBsId == null || targetBsId.isEmpty() || targetBsId.contains(UploadHeuristic.PARAM_TARGETBS_SEPARATOR) ) {
      uc.addStepResult(STEP_ID, ReturnCode.INFO, new JsonLiteral().set("skipped", "No target decided").toJSONString());
      return;
    }
    StandardBindingSet targetBs;
    try {
      targetBs = Bindings.getInstance().get(targetBsId, null);
    } catch (Exception ex) {
      throw new UploadException(STEP_ID, UploadException.Reason.BINDINGSET_NOT_FOUND, ex);
    }
    try {
      uc.addStepResult(STEP_ID, ReturnCode.OK, new JsonLiteral().set("serverSetColumns", String.join(",", getFillableBRefs(targetBs))).toJSONString());
    } catch (UnsupportedOperationException ex) {
      uc.addStepResult(STEP_ID, ReturnCode.ERROR, new JsonLiteral().set("error", ex.getMessage()).toJSONString());
    }
  }
}
