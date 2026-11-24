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

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.apache.commons.text.StringEscapeUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import de.businesscode.bcdui.binding.BindingSet;
import de.businesscode.bcdui.binding.Bindings;
import de.businesscode.bcdui.binding.StandardBindingSet;
import de.businesscode.bcdui.binding.exc.BindingException;
import de.businesscode.bcdui.subjectsettings.SecurityException;
import de.businesscode.bcdui.subjectsettings.SecurityHelper;
import de.businesscode.bcdui.upload.data.steps.UploadHeuristic;

/**
 * Allowed targets of data uploads.
 * <p>
 * A BindingSet is an upload target only if it defines the security operation 'upload':
 * <pre>
 *   &lt;SubjectSettings&gt;&lt;Security&gt;&lt;Operation name="upload" permission="myApp:upload:energy"/&gt;&lt;/Security&gt;&lt;/SubjectSettings&gt;
 * </pre>
 * Its permission is always checked, i.e. the user must be logged in and have it. An empty permission allows any logged-in user.
 * <p>
 * The BindingSets defining 'upload' are determined once on first use and again after the BindingSets were reloaded ({@link Bindings#clear()}),
 * the permission of the current user is checked on each call.
 */
public final class UploadTargets {

  private static final Logger log = LogManager.getLogger(UploadTargets.class);

  private static final String UPLOAD_OP = BindingSet.SECURITY_OPS.upload.name();

  /** BindingSets defining the upload operation, together with the Bindings instance they were read from */
  private record Cache(Bindings source, Map<String, StandardBindingSet> targets) {}

  private static volatile Cache cache = null;

  private UploadTargets() {
  }

  /**
   * @return all BindingSets defining the upload operation, by id, independent of the current user
   * @throws BindingException
   */
  private static Map<String, StandardBindingSet> getUploadEnabledBindingSets() throws BindingException {
    Bindings bindings = Bindings.getInstance();
    Cache c = cache;
    // First call or BindingSets were reloaded, Bindings.clear() leads to a new Bindings instance
    if (c == null || c.source() != bindings) {
      Map<String, StandardBindingSet> targets = new TreeMap<>();
      for (String id : bindings.getBindingSetIds()) {
        try {
          StandardBindingSet bs = bindings.get(id, null);
          if (bs.getSecurity() != null && SecurityHelper.hasOperation(bs.getSecurity(), UPLOAD_OP))
            targets.put(id, bs);
        } catch (BindingException e) {
          log.warn("BindingSet '" + id + "' is not considered as upload target", e);
        }
      }
      c = new Cache(bindings, Collections.unmodifiableMap(targets));
      cache = c;
    }
    return c.targets();
  }

  /**
   * @param bindingSetId
   * @return true if the BindingSet defines the upload operation and the current user has its permission
   * @throws BindingException
   */
  public static boolean isAllowed(String bindingSetId) throws BindingException {
    StandardBindingSet bs = getUploadEnabledBindingSets().get(bindingSetId);
    if (bs == null)
      return false;
    try {
      SecurityHelper.checkSecurity(bs.getSecurity(), UPLOAD_OP, true);
      return true;
    } catch (SecurityException e) {
      return false;
    }
  }

  /**
   * @param targetBindingSets the target BindingSet(s) of an upload, separated by {@value UploadHeuristic#PARAM_TARGETBS_SEPARATOR}
   * @return true if at least one is given and the current user may upload into each of them
   * @throws BindingException
   */
  public static boolean areAllowed(String targetBindingSets) throws BindingException {
    if (targetBindingSets == null)
      return false;
    boolean found = false;
    for (String id : targetBindingSets.split(UploadHeuristic.PARAM_TARGETBS_SEPARATOR)) {
      if (id.trim().isEmpty())
        continue;
      if (!isAllowed(id.trim()))
        return false;
      found = true;
    }
    return found;
  }

  /**
   * Same as {@link #areAllowed(String)}, but throws
   * @param targetBindingSets
   * @param stepId calling step, for error reporting
   * @throws UploadException if no target is given or the current user may not upload into one of them
   */
  public static void assureAllowed(String targetBindingSets, String stepId) throws UploadException {
    try {
      if (!areAllowed(targetBindingSets))
        throw new UploadException(stepId, UploadException.Reason.TARGET_NOT_ALLOWED);
    } catch (BindingException e) {
      throw new UploadException(stepId, UploadException.Reason.BINDINGSET_NOT_FOUND, e);
    }
  }

  /**
   * @return the BindingSets the current user may upload into, sorted by id
   * @throws BindingException
   */
  public static List<StandardBindingSet> getAllowed() throws BindingException {
    List<StandardBindingSet> allowed = new ArrayList<>();
    for (String id : getUploadEnabledBindingSets().keySet()) {
      if (isAllowed(id))
        allowed.add(getUploadEnabledBindingSets().get(id));
    }
    return allowed;
  }

  /**
   * Writes the BindingSets the current user may upload into as Wrs with the column id, followed by the BindingSet attributes
   * listed in bcdui/bnd/wrsMetaAttribute (web.xml), like for a metadata request, see {@link StandardBindingSet#getClientAttributes}.
   * An attribute becomes a column if at least one of the BindingSets has it, missing values are written as null
   * @param writer
   * @throws IOException
   * @throws BindingException
   */
  public static void writeAllowedAsWrs(Writer writer) throws IOException, BindingException {
    List<StandardBindingSet> allowed = getAllowed();
    List<String> allowedAttr = Bindings.getBndMetaWrsAttributes();

    // Columns: id and each listed attribute at least one of the BindingSets has, in the order of the list
    List<String> columns = new ArrayList<>();
    for (String attrName : allowedAttr) {
      if (StandardBindingSet.isClientAttribute(attrName, allowedAttr) && !columns.contains(attrName)
          && allowed.stream().anyMatch(bs -> bs.getClientAttributes(allowedAttr).containsKey(attrName)))
        columns.add(attrName);
    }

    writer.append("<Wrs xmlns=\"http://www.businesscode.de/schema/bcdui/wrs-1.0.0\"><Header><Columns>");
    writer.append("<C pos=\"1\" id=\"id\" type-name=\"VARCHAR\"/>");
    for (int c = 0; c < columns.size(); c++)
      writer.append("<C pos=\"").append(Integer.toString(c + 2)).append("\" id=\"").append(StringEscapeUtils.escapeXml11(columns.get(c))).append("\" type-name=\"VARCHAR\"/>");
    writer.append("</Columns></Header><Data>");

    int rowId = 1;
    for (StandardBindingSet bs : allowed) {
      Map<String, String> clientAttributes = bs.getClientAttributes(allowedAttr);
      writer.append("<R id=\"").append(Integer.toString(rowId++)).append("\">");
      writer.append("<C>").append(StringEscapeUtils.escapeXml11(bs.getName())).append("</C>");
      for (String attrName : columns) {
        String value = clientAttributes.get(attrName);
        if (value == null)
          writer.append("<C><null/></C>");
        else
          writer.append("<C>").append(StringEscapeUtils.escapeXml11(value)).append("</C>");
      }
      writer.append("</R>");
    }
    writer.append("</Data></Wrs>");
  }
}
