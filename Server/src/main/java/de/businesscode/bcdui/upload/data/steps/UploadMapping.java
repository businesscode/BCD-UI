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
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.businesscode.bcdui.binding.BindingItem;
import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.binding.StandardBindingSet;
import de.businesscode.bcdui.binding.exc.BindingException;
import de.businesscode.bcdui.upload.data.UploadControl;
import de.businesscode.bcdui.upload.data.UploadControl.ReturnCode;
import de.businesscode.bcdui.upload.data.UploadException;
import de.businesscode.bcdui.upload.data.UploadTargets;

/**
 * Step BCD_UPLOAD_MAPPING, sets the target BindingSet and the column mapping of an existing upload as chosen by the user.
 * <p>
 * Request parameters, both optional:
 * <ul>
 *   <li>{@value #PARAM_TARGETBS}: the target BindingSet, exactly one. The user must be allowed to upload into it, see {@link UploadTargets}.
 *       Without {@value #PARAM_MAPPING}, a mapping is proposed like BCD_UPLOAD_HEURISTIC does: by header, or by position for a file without header row</li>
 *   <li>{@value #PARAM_MAPPING}: comma separated target BindingItem ids, one per column of the file in its order, empty for a column not to be written,
 *       for example "DATA_ID,,VALUE". A BindingItem must exist in the target, must be mappable (see {@link #isMappable}),
 *       must not be one the server always writes (see {@link UploadServerValues}) and may only be used once</li>
 * </ul>
 * An invalid request ends the step with ERROR and leaves target and mapping unchanged, as does an already committed upload.
 * Key and not nullable BindingItems of the target without a column and without a server value are listed in missingColumns of the step result (WARN),
 * BCD_UPLOAD_2TARGETBS does not write the upload as long as there are any. BindingItems the server fills if not mapped are listed in serverSetColumns.
 * Run BCD_UPLOAD_NORMALIZATION and BCD_UPLOAD_BIVALIDATE afterwards, the validation depends on the mapping.
 * <p>
 * The helpers are also used by BCD_UPLOAD_HEURISTIC and BCD_UPLOAD_2TARGETBS.
 * The mapping attribute {@value #ATTR_FILE_CAPTION} keeps the header of the column in the file, as caption is overwritten with the one of the mapped BindingItem
 */
public class UploadMapping implements IUploadStep {

  public static final String STEP_ID = "BCD_UPLOAD_MAPPING";

  /** Target BindingSet of the upload, the same parameter name as for a new upload, see UploadServlet */
  public static final String PARAM_TARGETBS = "bcdUploadTargetBs";
  /** Comma separated target BindingItem ids, one per file column, see class description */
  public static final String PARAM_MAPPING = "bcdUploadMapping";

  /** Mapping attribute holding the header of the column in the file */
  public static final String ATTR_FILE_CAPTION = "fileCaption";

  private final UploadControl uc;
  private final String userId;
  private String paramTargetBs = null;
  private String paramMapping = null;

  /**
   * Constructor
   * @param uc
   * @param userId
   */
  public UploadMapping(UploadControl uc, String userId) {
    this.uc = uc;
    this.userId = userId;
  }

  @Override
  public void setParams(Map<String, String[]> params) {
    paramTargetBs = first(params, PARAM_TARGETBS);
    paramMapping = first(params, PARAM_MAPPING);
  }

  private static String first(Map<String, String[]> params, String name) {
    String[] values = params == null ? null : params.get(name);
    return values == null || values.length == 0 ? null : values[0];
  }

  @Override
  public void process() throws UploadException {

    // The data is already in the target table, a changed mapping would not change it
    if(uc.getCommitTs() != null) {
      error("Upload already committed");
      return;
    }

    // The target, either given or the current one
    String targetBsId = paramTargetBs != null && ! paramTargetBs.trim().isEmpty() ? paramTargetBs.trim() : uc.getTargetBs();
    if(targetBsId == null || targetBsId.isEmpty() || targetBsId.contains(UploadHeuristic.PARAM_TARGETBS_SEPARATOR)) {
      error("Give exactly one target BindingSet in " + PARAM_TARGETBS);
      return;
    }
    StandardBindingSet targetBs;
    try {
      if(! UploadTargets.isAllowed(targetBsId)) {
        error("Upload into " + targetBsId + " is not allowed");
        return;
      }
      targetBs = Bindings.getInstance().get(targetBsId, null);
    } catch (BindingException ex) {
      throw new UploadException(STEP_ID, UploadException.Reason.BINDINGSET_NOT_FOUND, ex);
    }

    // BindingItems the server always writes, they cannot take a column of the file, see UploadServerValues
    UploadServerValues serverValues = UploadServerValues.forUpload(uc, userId);
    Set<String> serverOnly;
    Set<String> fillable;
    try {
      serverOnly = serverValues.getServerOnlyBRefs(targetBs);
      fillable = serverValues.getFillableBRefs(targetBs);
    } catch (UnsupportedOperationException ex) {
      // A write callback of the target declares BindingItems it sets but cannot provide their values for an upload
      error(ex.getMessage());
      return;
    }

    // The mapping, either given or by header
    final int colCount = uc.getImportColumnCount();
    if(paramMapping == null) {
      uc.setTargetBs(targetBsId);
      mapProposal(uc, targetBs, serverOnly);
    } else {
      String[] bRefs = paramMapping.split(",", -1);
      if(bRefs.length != colCount) {
        error("The mapping has " + bRefs.length + " entries, the file has " + colCount + " columns");
        return;
      }
      Set<String> used = new HashSet<>();
      List<BindingItem> items = new ArrayList<>();
      for(String bRef: bRefs) {
        bRef = bRef.trim();
        if(bRef.isEmpty()) {
          items.add(null);
          continue;
        }
        BindingItem bi = null;
        try {
          if(targetBs.hasItem(bRef))
            bi = targetBs.get(bRef);
        } catch (BindingException ex) {
          // Treated as unknown below
        }
        if(bi == null || ! isMappable(bi) || serverOnly.contains(bRef)) {
          error("'" + bRef + "' is no column of " + targetBsId + " which can be uploaded");
          return;
        }
        if(! used.add(bRef)) {
          error("'" + bRef + "' is mapped more than once");
          return;
        }
        items.add(bi);
      }
      uc.setTargetBs(targetBsId);
      for(int col = 0; col < colCount; col++) {
        if(items.get(col) == null)
          clearMapping(uc, col);
        else
          setMapping(uc, col, items.get(col));
      }
    }

    // Columns the server fills if not mapped do not need a column of the file, they are listed for the client in serverSetColumns
    Set<String> serverSet = fillable;
    List<String> missing = getMissingColumns(uc, targetBs, serverSet);
    uc.addStepResult(STEP_ID, missing.isEmpty() ? ReturnCode.OK : ReturnCode.WARN,
        new JsonLiteral().set("targetBs", targetBsId).set("missingColumns", String.join(", ", missing))
          .set("serverSetColumns", String.join(",", serverSet)).toJSONString());
  }

  private void error(String msg) throws UploadException {
    uc.addStepResult(STEP_ID, ReturnCode.ERROR, new JsonLiteral().set("error", msg).toJSONString());
  }

  /**
   * @param bi
   * @return true if the BindingItem can receive a column of the file: not filled by the upload itself (bcd_upload_*, see UploadServerValues) and not read-only.
   *   BindingItems the server always writes are excluded in addition by the methods taking serverOnly
   */
  public static boolean isMappable(BindingItem bi) {
    return bi != null && ! UploadServerValues.isUploadBindingItem(bi.getId()) && ! bi.isReadOnly();
  }

  /**
   * @param uc
   * @return BindingItems mapped from the file
   */
  public static Set<String> getMappedBRefs(UploadControl uc) {
    Set<String> mapped = new HashSet<>();
    for(int col = 0; col < uc.getImportColumnCount(); col++) {
      String bRef = uc.getMappingBindingItemAttribute(col, "id");
      if(! bRef.isEmpty())
        mapped.add(bRef);
    }
    return mapped;
  }

  /**
   * @param bi
   * @return true if the BindingItem needs a value: key or not nullable
   */
  public static boolean isMandatory(BindingItem bi) {
    return bi.isKey() || bi.getJDBCNullable() != null && bi.getJDBCNullable() != 1;
  }

  /**
   * @param uc
   * @param col 0-based column of the file
   * @return the header of the column in the file, empty if there is none
   */
  public static String getFileCaption(UploadControl uc, int col) {
    String fileCaption = uc.getMappingBindingItemAttribute(col, ATTR_FILE_CAPTION);
    return fileCaption.isEmpty() ? uc.getMappingBindingItemAttribute(col, Bindings.captionAttribute) : fileCaption;
  }

  /**
   * A column header matches a BindingItem if it equals its id or caption, ignoring case, blanks and underscores. An empty header matches nothing
   * @param bi
   * @param header
   * @return true if matching
   */
  public static boolean headerMatches(BindingItem bi, String header) {
    String normHeader = normalize(header);
    if(normHeader.isEmpty())
      return false;
    String normCaption = normalize(bi.getAttribute(Bindings.captionAttribute, ""));
    return normalize(bi.getId()).equals(normHeader) || normCaption.equals(normHeader);
  }

  private static String normalize(String s) {
    return s == null ? "" : s.toLowerCase().replace("_", "").replace(" ", "");
  }

  /**
   * @param uc
   * @param targetBs
   * @param serverOnly BindingItems the server always writes, they are not mapped
   * @return number of columns of the file whose header matches a mappable BindingItem of the target
   */
  public static int countHeaderMatches(UploadControl uc, StandardBindingSet targetBs, Set<String> serverOnly) {
    int matches = 0;
    for(BindingItem bi: targetBs.getBindingItems()) {
      if(! isMappable(bi) || serverOnly.contains(bi.getId()))
        continue;
      for(int col = 0; col < uc.getImportColumnCount(); col++) {
        if(headerMatches(bi, getFileCaption(uc, col))) {
          matches++;
          break;
        }
      }
    }
    return matches;
  }

  /**
   * @param uc
   * @param targetBs
   * @param filledBRefs BindingItems which get their value otherwise, like from the server
   * @return true if a mandatory mappable BindingItem of the target, which is not in filledBRefs, has no column of the file with a matching header
   */
  public static boolean hasMandatoryWithoutHeader(UploadControl uc, StandardBindingSet targetBs, Collection<String> filledBRefs) {
    for(BindingItem bi: targetBs.getBindingItems()) {
      if(! isMappable(bi) || ! isMandatory(bi) || filledBRefs.contains(bi.getId()))
        continue;
      boolean found = false;
      for(int col = 0; col < uc.getImportColumnCount() && ! found; col++)
        found = headerMatches(bi, getFileCaption(uc, col));
      if(! found)
        return true;
    }
    return false;
  }

  /**
   * Proposes a mapping for the target: by header, or for a file without header row, by position
   * @param uc
   * @param targetBs
   * @param serverOnly BindingItems the server always writes, they are not mapped
   * @return number of mapped columns
   */
  public static int mapProposal(UploadControl uc, StandardBindingSet targetBs, Set<String> serverOnly) {
    return uc.hasHeaderRow() != null && ! uc.hasHeaderRow() ? mapByPosition(uc, targetBs, serverOnly) : mapByHeader(uc, targetBs, serverOnly);
  }

  /**
   * Maps the columns of the file in their order to the mappable BindingItems of the target in theirs, for a file without header row.
   * If the file has more columns than the target, the remaining ones are not written
   * @param uc
   * @param targetBs
   * @param serverOnly BindingItems the server always writes, they are not mapped
   * @return number of mapped columns
   */
  public static int mapByPosition(UploadControl uc, StandardBindingSet targetBs, Set<String> serverOnly) {
    List<BindingItem> mappable = new ArrayList<>();
    for(BindingItem bi: targetBs.getBindingItems()) {
      if(isMappable(bi) && ! serverOnly.contains(bi.getId()))
        mappable.add(bi);
    }
    int mapped = 0;
    for(int col = 0; col < uc.getImportColumnCount(); col++) {
      if(col < mappable.size()) {
        setMapping(uc, col, mappable.get(col));
        mapped++;
      } else
        clearMapping(uc, col);
    }
    return mapped;
  }

  /**
   * Maps each column of the file whose header matches a mappable BindingItem of the target, the other columns are not written.
   * A BindingItem is only mapped once, to the first matching column
   * @param uc
   * @param targetBs
   * @param serverOnly BindingItems the server always writes, they are not mapped
   * @return number of mapped columns
   */
  public static int mapByHeader(UploadControl uc, StandardBindingSet targetBs, Set<String> serverOnly) {
    int mapped = 0;
    Set<String> used = new HashSet<>();
    for(int col = 0; col < uc.getImportColumnCount(); col++) {
      clearMapping(uc, col);
      for(BindingItem bi: targetBs.getBindingItems()) {
        if(isMappable(bi) && ! serverOnly.contains(bi.getId()) && ! used.contains(bi.getId()) && headerMatches(bi, getFileCaption(uc, col))) {
          setMapping(uc, col, bi);
          used.add(bi.getId());
          mapped++;
          break;
        }
      }
    }
    return mapped;
  }

  /**
   * Maps a column of the file to a BindingItem, taking over the information needed for validation and writing
   * @param uc
   * @param col 0-based column of the file
   * @param bi
   */
  public static void setMapping(UploadControl uc, int col, BindingItem bi) {
    rememberFileCaption(uc, col);
    uc.setMappingBindingItemAttribute(col, "id", bi.getId());
    uc.setMappingBindingItemAttribute(col, Bindings.captionAttribute, bi.getAttribute(Bindings.captionAttribute, ""));
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcDataTypeNameAttribute, bi.getJDBCDataTypeName());
    uc.setMappingBindingItemAttribute(col, Bindings.keyAttributeName, bi.isKey() ? "1" : "0");
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcNullableAttribute, String.valueOf(bi.getJDBCNullable()));
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcColumnDisplaySizeAttribute, String.valueOf(bi.getJDBCColumnDisplaySize()));
  }

  /**
   * The column of the file is not written, its caption is the header of the file again
   * @param uc
   * @param col 0-based column of the file
   */
  public static void clearMapping(UploadControl uc, int col) {
    rememberFileCaption(uc, col);
    uc.setMappingBindingItemAttribute(col, "id", "");
    uc.setMappingBindingItemAttribute(col, Bindings.captionAttribute, uc.getMappingBindingItemAttribute(col, ATTR_FILE_CAPTION));
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcDataTypeNameAttribute, "");
    uc.setMappingBindingItemAttribute(col, Bindings.keyAttributeName, "");
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcNullableAttribute, "");
    uc.setMappingBindingItemAttribute(col, Bindings.jdbcColumnDisplaySizeAttribute, "");
  }

  /** Before caption is overwritten the first time, it holds the header of the file */
  private static void rememberFileCaption(UploadControl uc, int col) {
    if(uc.getMappingBindingItemAttribute(col, ATTR_FILE_CAPTION).isEmpty())
      uc.setMappingBindingItemAttribute(col, ATTR_FILE_CAPTION, uc.getMappingBindingItemAttribute(col, Bindings.captionAttribute));
  }

  /**
   * @param uc
   * @param targetBs
   * @param filledBRefs BindingItems which get their value otherwise, like from the server
   * @return captions (or ids) of the mandatory mappable BindingItems of the target, which have no column of the file and are not in filledBRefs
   */
  public static List<String> getMissingColumns(UploadControl uc, StandardBindingSet targetBs, Collection<String> filledBRefs) {
    Set<String> mapped = new HashSet<>();
    for(int col = 0; col < uc.getImportColumnCount(); col++)
      mapped.add(uc.getMappingBindingItemAttribute(col, "id"));
    List<String> missing = new ArrayList<>();
    for(BindingItem bi: targetBs.getBindingItems()) {
      if(isMappable(bi) && isMandatory(bi) && ! mapped.contains(bi.getId()) && ! filledBRefs.contains(bi.getId()))
        missing.add(bi.getAttribute(Bindings.captionAttribute, bi.getId()));
    }
    return missing;
  }
}
