/*
  Copyright 2010-2025 BusinessCode GmbH, Germany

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
package de.businesscode.bcdui.subjectsettings;

import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.Set;
import java.util.stream.Collectors;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.shiro.SecurityUtils;
import org.apache.shiro.authc.AuthenticationInfo;
import org.apache.shiro.authz.AuthorizationInfo;
import org.apache.shiro.authz.Permission;
import org.apache.shiro.mgt.DefaultSecurityManager;
import org.apache.shiro.realm.AuthorizingRealm;
import org.apache.shiro.realm.BcdShiroHelper;
import org.apache.shiro.session.Session;
import org.apache.shiro.subject.PrincipalCollection;
import org.apache.shiro.subject.Subject;

import de.businesscode.bcdui.subjectsettings.config.Security;
import de.businesscode.bcdui.subjectsettings.config.Security.Operation;
import org.apache.shiro.web.env.WebEnvironment;
import org.apache.shiro.web.filter.mgt.FilterChainResolver;
import org.apache.shiro.web.util.WebUtils;

/**
 * helper to evaluate shiro security on {@link Security} settings
 */
public class SecurityHelper {

  private static Logger log = LogManager.getLogger(SecurityHelper.class);

  /**
   * checks current security context of the user for given operation. Security
   * is retrieved via SecurityUtils provided by shiro. Please read specification
   * in subjectsettings.xsd
   *
   * @param security
   *          to check against
   * @param forOperationName
   *          for operation name (which must be defined in security)
   * @throws SecurityException
   * @throws NoPermissionException
   */
  public static void checkSecurity(Security security, String forOperationName) throws SecurityException {
    checkSecurity(security, forOperationName, true);
  }

  /**
   * checks current security context of the user for given operation. Security
   * is retrieved via SecurityUtils provided by shiro. Please read specification
   * in subjectsettings.xsd
   *
   * @param security
   *          to check against
   * @param forOperationName
   *          for operation name
   * @param operationNameMandatory
   *          if true, and operation name is not found in security, a SecurityException is thrown, otherwise execution passes
   * @throws SecurityException
   * @throws NoPermissionException
   */
  public static void checkSecurity(Security security, String forOperationName, boolean operationNameMandatory) throws SecurityException {
    if(security == null){
      throw new SecurityException("Security configuration missing, attempted to check operation name " + forOperationName);
    }

    Subject subject = SecurityUtils.getSubject();

    if(subject == null || !subject.isAuthenticated()){
      // mark security exception as 'require login'
      throw new SecurityException("Attempted to check operation name " + forOperationName + ", but the user is not authenticated!", SecurityException.ErrorCode.REQUIRE_LOGIN);
    }

    Operation op = findOperation(security, forOperationName);
    // no operation yet is mandatory, means exception
    if(op == null){
      if(operationNameMandatory){
        throw new SecurityException("Configuration for Operation " + forOperationName + " is missing");
      } else {
        return; // operation is not secured: pass
      }
    }

    // blank permission means: pass, otherwise check each separated by ' '
    if(!op.getPermission().isEmpty()){

      // for performace' sake used detailed infos in debug mode only

      if(log.isDebugEnabled()){
        String perms[] = op.getPermission().split(" ");
        boolean result[] = subject.isPermitted(perms);
        StringBuilder sb = new StringBuilder();
        for(int i=0;i<result.length;i++){
          if(!result[i]){
            sb.append(perms[i]);
            sb.append(" ");
          }
        }
        // ok got some permission user does not have
        if(sb.length()>0){
          // format
          sb.setLength(sb.length()-1);
          // throw exception
          throw new NoPermissionException(security, forOperationName, sb.toString());
        }
      }else{
        if(!subject.isPermittedAll(op.getPermission().split(" "))){
          throw new NoPermissionException(security, forOperationName, "[available in Debug mode enabled]");
        }
      }
    }
  }

  /**
   * @return shiro's {@link Session} or null if no exits, does not create a session if there is none
   */
  public static Session getSession(){
    Subject subject = SecurityUtils.getSubject();
    if(subject !=null){
      return subject.getSession(false);
    }
    return null;
  }

  /**
   *
   * @param security
   * @param operationName
   * @return TRUE if operation definition for operationName is found in security
   */
  public static boolean hasOperation(Security security, String operationName){
    return findOperation(security, operationName)!=null;
  }

  /**
   *
   * @param security
   * @param operationName
   * @return Operation object for given operationName from Security or NULL if none found
   */
  public static Operation findOperation(Security security, String operationName){
    for(Operation op : security.getOperation()){
      if(operationName.equals(op.getName())){
        return op;
      }
    }
    return null;
  }

  /**
   * Helper to extract an object of our type PrimaryPrincipal from the Subject
   * It may not exist, of there is no session
   * or the principle is just a string for example, because BCD-UI login methods for bcd_sec_user and oAuth are not used
   * @param subject
   * @return null if no PrimaryPrincipal was found
   */
  protected static Object getPrincipal(Subject subject) throws SecurityException {
    if(subject == null || !subject.isAuthenticated()){
      return null;
    }
    PrincipalCollection pc = subject.getPrincipals();
    PrimaryPrincipal pp = pc.oneByType(PrimaryPrincipal.class);
    if(pp != null) return pp;
    if( subject.getPrincipal() != null ) return subject.getPrincipal();
    throw new SecurityException("Authenticated subject but no principal found.");
  }

  /**
   * Our internal user id
   * JdbcRealm uses bcd_sec_user.user_id, OAuthRealm will also use that or can fall back to the login name
   * Always available if we have a valid session, falls back is the login name
   * @param subject
   * @return
   */
  public static String getUserId(Subject subject) {
    Object p = getPrincipal(subject);
    if( p == null ) return null;
    if(p instanceof PrimaryPrincipal pp ) return pp.getId();
    return p.toString();
  }

  /**
   * User login name
   * Always available if we have a valid session
   * JdbcRealm will deliver bcd_user_sec.user_login, oAuth will use it's login name
   * @param subject
   * @return
   */
  public static String getUserLogin(Subject subject) {
    Object p = getPrincipal(subject);
    if( p == null ) return null;
    if(p instanceof PrimaryPrincipal pp ) return pp.getUserLogin();
    return p.toString();
  }

  /**
   * User full name if given, null otherwise
   * JdbcRealm uses bcd_sec_user.name, OAuthRealm may also use that or read it from oAuth
   * @param subject
   * @return
   */
  public static String getUserName(Subject subject) {
    Object p = getPrincipal(subject);
    if( p == null ) return null;
    if(p instanceof PrimaryPrincipal pp ) return pp.getFullName();
    return null;
  }

  /**
   * User email if given, null otherwise
   * JdbcRealm will deliver null, OAuthRealm may read it from oAuth
   * @param subject
   * @return
   */
  public static String getUserEmail(Subject subject) {
    Object p = getPrincipal(subject);
    if( p == null ) return null;
    if(p instanceof PrimaryPrincipal pp ) return pp.getEmail();
    return null;
  }

  /**
   * Returns a primary principal by sense of shiro's primary principle. When
   * using {@link JdbcRealm} this is the technical user id. If you use any other
   * realm the value returned by this method would equal to
   * {@link #getUserLogin(Subject)}
   *
   * @param authInfo
   * @return user identifier or null if either no authInfo provided or no
   *         principals found or no primary principal found
   */
  public static String getUserId(AuthenticationInfo authInfo) {
    if (authInfo == null){
      return null;
    }
    PrincipalCollection pc = authInfo.getPrincipals();
    final Object princ;
    if (pc == null) {
      return null;
    } else {
      princ = pc.getPrimaryPrincipal();
    }
    if (princ == null) {
      return null;
    }
    if (princ instanceof PrimaryPrincipal) { // may not be available when using other realm
      return ((PrimaryPrincipal) princ).getId();
    } else {
      return princ.toString();
    }
  }

  /**
   * retrieve list of permissions for given type on the subject.
   *
   * @param subject
   *          the subject must be authenticated
   * @param permissionType
   *          to retrieve permissions for or NULL in order to retrieve full permission set, in such a case
   *          the permissions are returned as they are (with full permission domain)
   * @return empty/non-empty set of permissions
   *
   * @throws SecurityException
   *           in case the subject is not authenticated
   */
  public static Set<String> getPermissions(Subject subject, String permissionType) {
    return extractFromAuthorizationInfo(subject, (ai, set) -> {
      // combine string and object permissions
      // geo:country:de, geo:country:*, foo:bar
      Collection<String> stringPerms = ai.getStringPermissions();
      {
        final Collection<Permission> objPerms = ai.getObjectPermissions();
        if(objPerms != null) { // combine to stringPerms
          if(stringPerms == null) {
            stringPerms = new LinkedList<>();
          }
          stringPerms.addAll(objPerms.stream().map(p->p.toString()).collect(Collectors.toCollection(LinkedList::new)));
        }
      }
      // empty perms-set
      if(stringPerms == null || stringPerms.isEmpty()){
        return;
      }
      if(permissionType == null) {
        set.addAll(stringPerms); // add all as they are
      } else {
        stringPerms.stream().filter(p -> p.startsWith(permissionType + ":")).forEach(p -> {
          // remove permissiontype followed by colon
          set.add(p.substring(permissionType.length() + 1));
        });
      }
    });
  }

  /**
   * retrieve list of roles on the subject.
   *
   * @param subject
   *          the subject must be authenticated
   * @return empty/non-empty set of permissions
   *
   * @throws SecurityException
   *           in case the subject is not authenticated
   */
  public static Set<String> getRoles(Subject subject) {
    return extractFromAuthorizationInfo(subject, (ai, set) -> {
      Collection<String> roles = ai.getRoles();
      if (roles != null) {
        set.addAll(ai.getRoles());
      }
    });
  }

  @FunctionalInterface
  private static interface InfoCollector {
    /**
     * collect desired information from {@link AuthorizationInfo} into set
     * @param ai
     * @param set
     */
    void collect(AuthorizationInfo ai, Set<String> set);
  }

  /**
   * general method to collect information from {@link AuthorizationInfo} on a provided subject
   * using {@link InfoCollector}. This method heavily utilizes internals of Shiro framework via reflection as Shiro do not
   * provide such an interface to retrieve collection of permissions.
   *
   * @param subject
   * @param collector
   * @return
   */
  private static Set<String> extractFromAuthorizationInfo(Subject subject, InfoCollector collector) {
    if (!subject.isAuthenticated()) {
      throw new SecurityException("subject is not authenticated");
    }
    final PrincipalCollection principals = subject.getPrincipals();
    DefaultSecurityManager dsm = (DefaultSecurityManager) SecurityUtils.getSecurityManager();

    Set<String> valueSet = new HashSet<>();

    try {
      dsm.getRealms().stream().filter(r -> r instanceof AuthorizingRealm).forEach(r -> {
        final Object queryResult = BcdShiroHelper.getAuthorizationInfo((AuthorizingRealm)r, principals);
        // no AuthorizationInfo returned
        if(queryResult == null){
          return;
        }
        if (queryResult instanceof AuthorizationInfo) {
          collector.collect( (AuthorizationInfo) queryResult, valueSet);
        } else {
          throw new RuntimeException("query-result is not of compatible type: " + queryResult.getClass().getName());
        }
      });
    } catch (Exception e) {
      throw new RuntimeException("failed to retrieve permissions", e);
    }
    return valueSet;
  }

  /**
   * Check if the user would be allowed to call GET on a certain application url
   * Since Shiro does not allow this per se, we simulate a call here
   * @return true, if the user is allowed that URL
   */
  public static boolean isUrlAllowed(String path, ServletContext servletContext) {
    // Current user context
    WebEnvironment environment = WebUtils.getRequiredWebEnvironment(servletContext);
    FilterChainResolver resolver = environment.getFilterChainResolver();
    // Dummy request and response
    HttpServletRequest stubRequest = (HttpServletRequest) Proxy.newProxyInstance(
        SecurityHelper.class.getClassLoader(),
        new Class[]{HttpServletRequest.class},
        (proxy, m, args) -> switch (m.getName()) {
          case "getRequestURI" -> path;
          case "getContextPath" -> "";
          case "getMethod" -> "GET";
          case "getServletPath" -> path;
          case "getSession" -> null;
          default -> {
            Class<?> t = m.getReturnType();
            yield (t == boolean.class) ? false : ( t.isPrimitive() ? 0 : null );
          }
        }
    );
    HttpServletRequest requestForPath = new HttpServletRequestWrapper(stubRequest) {
      @Override
      public String getRequestURI() {
        return servletContext.getContextPath() + path;
      }
      @Override
      public String getServletPath() {
        return path;
      }
    };

    HttpServletResponse stubResponse = (HttpServletResponse) Proxy.newProxyInstance(
        SecurityHelper.class.getClassLoader(),
        new Class[]{HttpServletResponse.class},
        (proxy, m, args) ->
          (m.getReturnType() == boolean.class) ? false : ( m.getReturnType().isPrimitive() ? 0 : null )
    );

    // Simulate a chain and test if Shiro let's us through
    boolean[] reachedEnd = {false};
    FilterChain terminalChain = (req, resp) -> reachedEnd[0] = true;

    FilterChain chain = resolver.getChain(requestForPath, stubResponse, terminalChain);
    if (chain == null) {
      return true; // no rule configured for this path -> not restricted
    }

    try {
      chain.doFilter(requestForPath, stubResponse);
      return reachedEnd[0];
    } catch (Exception e) {
      return false; // any exception during the chain (auth/authz failure) = not allowed
    }
  }
}